/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.Executor

/**
 * An isolated process for one helper of the engine, such as the one that runs a site's pages. Android gives each
 * isolated process a user ID of its own, with no permissions and no access to the app's files, so a helper that a page
 * takes over can't read the app's cookies, passwords or the other sites' pages. The app gives the process a connection
 * to the Hub, and its launcher (IsolatedLauncher.cpp) starts the helper the Hub asks for on it.
 */
class IsolatedHelperService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_START)
                return super.onTransact(code, data, reply, flags)
            // Only the app itself can bind this service, as it isn't exported.
            val connection = data.readFileDescriptor() ?: return false
            val pool = data.readStrongBinder() ?: return false
            val fd = connection.detachFd()
            Thread({ nativeRunLauncher(fd, LauncherListener(pool)) }, "Launcher").start()
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    companion object {
        private const val TAG = "LadybirdIsolated"
        private const val TRANSACTION_START = IBinder.FIRST_CALL_TRANSACTION
        private const val TRANSACTION_TAKEN = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val TRANSACTION_BACKGROUND_CHANGED = IBinder.FIRST_CALL_TRANSACTION + 2

        init {
            System.loadLibrary("ladybird_launcher")
        }

        @JvmStatic private external fun nativeRunLauncher(fd: Int, listener: LauncherListener)
    }

    /** Passes on what the launcher hears from the Hub to the app's [Pool]. The native code calls it by these names. */
    private class LauncherListener(private val pool: IBinder) {
        /** The Hub asks for a helper, which hasn't started yet. */
        fun onTaken() = tell(TRANSACTION_TAKEN) {}

        /** The helper's pages went to the background, or came back from it. */
        fun onBackgroundChanged(inBackground: Boolean) =
            tell(TRANSACTION_BACKGROUND_CHANGED) { it.writeInt(if (inBackground) 1 else 0) }

        private fun tell(code: Int, write: (Parcel) -> Unit) {
            val data = Parcel.obtain()
            try {
                write(data)
                pool.transact(code, data, null, IBinder.FLAG_ONEWAY)
            } catch (e: Exception) {
                Log.w(TAG, "Could not tell the app about an isolated process: $e")
            } finally {
                data.recycle()
            }
        }
    }

    /**
     * The isolated processes kept ready for the Hub, which outlive the activity as the Hub does. Each serves one helper,
     * and the process ends with it. All of its work is done on a thread of its own: the UI thread may be waiting for
     * the Hub while the Hub waits for a process, so the connections must reach the Hub without the UI thread.
     */
    class Pool(private val context: Context, private val giveToHub: (Int) -> Unit) {
        private val handler = Handler(HandlerThread("IsolatedPool").apply { start() }.looper)
        private val executor = Executor { handler.post(it) }
        private var nextInstance = 0L
        private var starting = 0
        /** Processes whose connection the Hub has and hasn't used yet. */
        private val ready = mutableSetOf<ServiceConnection>()
        private val connections = mutableSetOf<ServiceConnection>()

        /**
         * Has Android schedule an isolated process with the app on screen, on the phone's fast cores, where a plain
         * binding leaves it among the other processes in the foreground. The helper, a child of the process, only keeps
         * the speed for as long as the boost lasts. A helper whose pages are in the background does without: Android
         * would value every tab as much as the app itself when memory runs out.
         */
        private inner class Boost(private val instance: String) : ServiceConnection {
            private var bound = false
            private var ended = false

            fun bind() {
                if (bound || ended)
                    return
                // NB: The process runs already, but since Android 16, a binding without BIND_AUTO_CREATE doesn't have
                //     Android look at how important a running process is, and a tab that is shown again would stay slow.
                bound = try {
                    context.bindIsolatedService(
                        Intent(context, IsolatedHelperService::class.java),
                        Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                        instance,
                        executor,
                        this,
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Could not boost an isolated process: $e")
                    false
                }
                // NB: A connection has to be unbound after a bind that failed, too.
                if (!bound)
                    runCatching { context.unbindService(this) }
            }

            fun release() {
                if (!bound)
                    return
                bound = false
                runCatching { context.unbindService(this) }
            }

            /** Releases it for good, as the process has ended. */
            fun end() {
                ended = true
                release()
            }

            override fun onServiceConnected(name: ComponentName, service: IBinder) {}
            override fun onServiceDisconnected(name: ComponentName) = end()
            override fun onBindingDied(name: ComponentName) = end()
        }

        /**
         * Whether the app is on screen. Android ends processes that wait to be used when it needs memory, mostly while
         * the app is in the background. Making others there would only have it end those too, so they wait until the user
         * is back.
         */
        private var onScreen = true

        fun setOnScreen(value: Boolean) {
            handler.post {
                onScreen = value
                if (value)
                    fillNow()
            }
        }

        /**
         * Makes processes ready until [SPARE] are, and [extra] more. The Hub takes some while it starts, when the UI
         * thread waits for it and can't be told to make others.
         */
        fun fill(extra: Int = 0) {
            handler.post { fillNow(SPARE + extra) }
        }

        /** The Hub took a process, which may have ended by then. */
        fun taken() {
            handler.post { fillNow() }
        }

        /**
         * What a process tells: that the Hub takes it, and whether its pages are in the background. The Hub tells of the
         * first too, but through the UI thread, which may be waiting for the Hub while the Hub waits for another process.
         */
        private inner class ProcessListener(private val connection: ServiceConnection, private val boost: Boost) : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                when (code) {
                    TRANSACTION_TAKEN -> handler.post {
                        if (ready.remove(connection))
                            fillNow()
                    }
                    TRANSACTION_BACKGROUND_CHANGED -> {
                        val inBackground = data.readInt() != 0
                        handler.post { if (inBackground) boost.release() else boost.bind() }
                    }
                    else -> return super.onTransact(code, data, reply, flags)
                }
                return true
            }
        }

        private fun fillNow(count: Int = SPARE) {
            while (ready.size + starting < count) {
                if (!startOne())
                    break
            }
        }

        private fun startOne(): Boolean {
            val (hubEnd, launcherEnd) = try {
                ParcelFileDescriptor.createSocketPair().let { it[0] to it[1] }
            } catch (e: Exception) {
                Log.w(TAG, "Could not make a connection for an isolated process: $e")
                return false
            }
            starting++
            val instance = "helper${nextInstance++}"
            val boost = Boost(instance)
            val connection = object : ServiceConnection {
                var started = false

                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (started)
                        return
                    started = true
                    starting--
                    val data = Parcel.obtain()
                    try {
                        data.writeFileDescriptor(launcherEnd.fileDescriptor)
                        data.writeStrongBinder(ProcessListener(this, boost))
                        service.transact(TRANSACTION_START, data, null, 0)
                        giveToHub(hubEnd.detachFd())
                        ready.add(this)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not start an isolated process: $e")
                        hubEnd.close()
                        unbind(this)
                    } finally {
                        data.recycle()
                        launcherEnd.close()
                    }
                }

                // The process ends with its helper, or when the Hub doesn't take it. It isn't started again.
                override fun onServiceDisconnected(name: ComponentName) = unbind(this)
                override fun onBindingDied(name: ComponentName) = unbind(this)
                override fun onNullBinding(name: ComponentName) = unbind(this)

                private fun unbind(connection: ServiceConnection) {
                    if (!started) {
                        started = true
                        starting--
                        hubEnd.close()
                        launcherEnd.close()
                    }
                    boost.end()
                    if (connections.remove(connection))
                        runCatching { context.unbindService(connection) }
                    if (ready.remove(connection) && onScreen)
                        fillNow()
                }
            }
            val bound = try {
                context.bindIsolatedService(
                    Intent(context, IsolatedHelperService::class.java),
                    Context.BIND_AUTO_CREATE,
                    instance,
                    executor,
                    connection,
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not bind an isolated process: $e")
                false
            }
            if (bound) {
                connections.add(connection)
                boost.bind()
            } else {
                starting--
                hubEnd.close()
                launcherEnd.close()
            }
            return bound
        }

        companion object {
            /** Enough for a new tab's page and its image decoder. */
            const val SPARE = 2
        }
    }
}
