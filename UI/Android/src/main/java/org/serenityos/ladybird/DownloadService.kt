/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * The downloads that run now, and their notification. The Hub runs them, and [DownloadService] keeps it running meanwhile.
 * Everything here is for the main thread.
 */
object ActiveDownloads {
    /** [total] is 0 if the server doesn't tell it. */
    class Download(val fileName: String, val downloaded: Long, val total: Long, val isPrivate: Boolean)

    private const val TAG = "Ladybird"
    private const val CHANNEL_ID = "downloads"
    private const val ENDED_TAG = "ended-download"
    /** Android drops updates of a notification that come much faster. */
    private const val UPDATE_INTERVAL_MS = 1000L

    private val downloads = linkedMapOf<Long, Download>()
    private val handler = Handler(Looper.getMainLooper())
    private var lastRefresh = 0L
    private var isRefreshPosted = false
    private var nextEndedId = 1

    /** Android didn't let the service run, or ended its time. It isn't asked again for the downloads that run now. */
    var isServiceRefused = false

    val isEmpty get() = downloads.isEmpty()

    fun update(context: Context, id: Long, download: Download) {
        val isNew = downloads.put(id, download) == null
        refreshSoon(context.applicationContext, now = isNew)
    }

    fun remove(context: Context, id: Long) {
        if (downloads.remove(id) != null)
            refreshSoon(context.applicationContext, now = true)
    }

    fun cancelAll() = downloads.keys.toList().forEach { LadybirdActivity.cancelDownload(it) }

    private fun refreshSoon(context: Context, now: Boolean) {
        if (isRefreshPosted && !now)
            return
        handler.removeCallbacksAndMessages(null)
        isRefreshPosted = true
        // Even what's shown now waits for what else happens in this turn: a file that is done is saved next.
        val delay = if (now) 0 else (lastRefresh + UPDATE_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        handler.postDelayed({
            isRefreshPosted = false
            lastRefresh = SystemClock.elapsedRealtime()
            if (isEmpty)
                isServiceRefused = false
            DownloadService.refresh(context)
        }, delay)
    }

    private fun createChannel(context: Context) {
        // Made again each time, as in IncognitoTabs.
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL_ID, context.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, LadybirdActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The notification of the downloads that run now. It doesn't name those of incognito tabs. */
    fun notification(context: Context): Notification? {
        if (isEmpty)
            return null
        createChannel(context)
        val names = downloads.values.filter { !it.isPrivate }.map { it.fileName }
        val downloaded = downloads.values.sumOf { it.downloaded }
        // Without a size of each, there's no telling how far all of them are.
        val total = if (downloads.values.all { it.total > 0 }) downloads.values.sumOf { it.total } else 0
        val progress = if (total > 0)
            context.getString(R.string.download_progress, Downloads.formatBytes(downloaded), Downloads.formatBytes(total))
        else
            Downloads.formatBytes(downloaded)
        val cancel = PendingIntent.getService(
            context, 0, Intent(context, DownloadService::class.java).putExtra(DownloadService.EXTRA_CANCEL, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (downloads.size == 1 && names.size == 1) context.getString(R.string.downloading_file, names.single()) else context.getString(R.string.downloads))
            .setContentText(progress)
            .apply { if (downloads.size > 1 && names.isNotEmpty()) setSubText(names.joinToString(", ")) }
            .setProgress(1000, if (total > 0) (downloaded * 1000.0 / total).toInt().coerceIn(0, 1000) else 0, total <= 0)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_close), context.getString(android.R.string.cancel), cancel).build())
            .build()
    }

    /** Tells of a download that ended while the app was out of sight. A tap does what [intent] does, or opens the app. */
    fun notifyEnded(context: Context, text: String, intent: Intent?) {
        createChannel(context)
        val id = nextEndedId++
        val open = intent?.let { PendingIntent.getActivity(context, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(text)
            .setContentIntent(open ?: openApp(context))
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ENDED_TAG, id, notification) }
            .onFailure { Log.w(TAG, "Couldn't tell of a download: ${it.message}") }
    }
}

/**
 * Keeps the app, and with it the Hub, running while it downloads, and shows how far the downloads are. Android 15 lets
 * such a service run for 6 hours a day. After that, downloads go on for as long as Android lets the app.
 */
class DownloadService : Service() {
    private var isForeground = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_CANCEL, false) == true)
            ActiveDownloads.cancelAll()
        show()
        return START_NOT_STICKY
    }

    private fun show() {
        val notification = ActiveDownloads.notification(this)
        if (notification == null) {
            end()
            return
        }
        if (isForeground) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
            return
        }
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            isForeground = true
            // The phone sleeps with the screen off otherwise, and the download with it.
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ladybird:downloads")
                .apply { acquire(MAXIMUM_TIME_MS) }
        } catch (e: Exception) {
            Log.w(TAG, "Can't keep downloading in the background: ${e.message}")
            ActiveDownloads.isServiceRefused = true
            end()
        }
    }

    private fun end() {
        // The next download starts another one, as this may take a moment to go.
        if (instance === this)
            instance = null
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        isForeground = false
        stopSelf()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    // Android 15 and later call this when the service ran for as long as it may, and end the app if it goes on.
    override fun onTimeout(startId: Int, fgsType: Int) {
        ActiveDownloads.isServiceRefused = true
        end()
    }

    override fun onDestroy() {
        if (instance === this)
            instance = null
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Ladybird"
        private const val NOTIFICATION_ID = 0x646f776e
        private const val MAXIMUM_TIME_MS = 6 * 60 * 60 * 1000L
        internal const val EXTRA_CANCEL = "org.serenityos.ladybird.CANCEL_DOWNLOADS"

        private var instance: DownloadService? = null

        /** Whether the service runs, for tests. */
        internal val isRunning get() = instance?.isForeground == true

        fun refresh(context: Context) {
            instance?.let {
                it.show()
                return
            }
            if (ActiveDownloads.isEmpty || ActiveDownloads.isServiceRefused)
                return
            try {
                // Not startForegroundService(), which ends the app if the service can't come to the foreground after all.
                context.startService(Intent(context, DownloadService::class.java))
            } catch (e: Exception) {
                // Android refuses while the app is out of sight.
                Log.w(TAG, "Can't keep downloading in the background: ${e.message}")
                ActiveDownloads.isServiceRefused = true
            }
        }
    }
}
