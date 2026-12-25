/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import kotlin.math.abs

/**
 * Gathers what a developer needs to look into a crash, for the user to read and share (CrashReportActivity.kt). Nothing
 * is sent by itself.
 *
 * A report leaves out what the user did: the engine keeps the site of a crashed page in a file next to its report, which
 * isn't read here, and addresses are taken out of everything else. This runs in the report's own process as well, so it
 * mustn't use the engine.
 */
object CrashReports {
    enum class Kind { Page, App, Start }

    /** An end of the app that the user saw and that wasn't theirs. */
    class Crash(val time: Long, val duringStart: Boolean)

    /** A start that took longer than this, until something else ended it, hung. */
    private const val HANG_MS = 15_000L
    private const val SAME_CRASH_MS = 10_000L
    /** Android ends the app only once the user closes its message about an exception. */
    private const val EXCEPTION_MESSAGE_MS = 3_600_000L
    private const val MAX_FRAMES = 60
    private const val MAX_LOG_LINES = 40
    private const val NEW_ISSUE = "https://github.com/kleops9/ladybird-android/issues/new"
    /** GitHub refuses longer addresses. */
    private const val MAX_ISSUE_ADDRESS = 8000

    private fun startMarker(context: Context) = File(context.noBackupFilesDir, "starting")
    private fun javaCrashFile(context: Context) = File(context.noBackupFilesDir, "java-crash.txt")
    /** How the Hub ended, which HubConnection.cpp writes. */
    private fun hubExitFile(context: Context) = File(context.cacheDir, "hub-exit.txt")
    private fun engineLog(context: Context) = File(context.cacheDir, "ladybird.log")
    private fun engineReports(context: Context) = File(context.filesDir, "data/Ladybird/CrashReports")

    private var isWatching = false

    /**
     * Called as the app starts, before anything that may crash. Keeps the stack of an exception that nothing catches,
     * which Android doesn't, and returns how the app ended last time if that was a crash the user wasn't told of yet.
     */
    fun onStart(context: Context, store: BrowserStore): Crash? {
        // Android makes the activity again in the same process, too.
        if (isWatching)
            return null
        isWatching = true
        val app = context.applicationContext
        val androidsHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, exception ->
            runCatching { javaCrashFile(app).writeText(describe(exception)) }
            androidsHandler?.uncaughtException(thread, exception)
        }
        val marker = startMarker(app)
        val startedAt = marker.lastModified()
        marker.delete()
        val exit = lastExit(app)?.takeIf { it.timestamp > store.crashSeen } ?: return null
        val duringStart = startedAt in 1..exit.timestamp
        // Someone who sees only the start screen swipes the app away, often before Android says that it doesn't respond.
        val hung = duringStart && exit.timestamp - startedAt > HANG_MS
        if (!isCrash(exit) && !hung)
            return null
        if (duringStart)
            SafeStart.onFailedStart(store)
        return Crash(exit.timestamp, duringStart)
    }

    /** The app starts now, and what ends it before [onStarted] keeps it from starting. */
    fun onStarting(context: Context) {
        runCatching {
            startMarker(context).writeText("")
            startMarker(context).setLastModified(System.currentTimeMillis())
        }
    }

    /** The app has run for a while, so a crash from now on doesn't keep it from starting. */
    fun onStarted(context: Context, store: BrowserStore) {
        startMarker(context).delete()
        SafeStart.onStarted(store)
    }

    /** Shows the report. With [browserIsClosed], its screen offers to open the browser. */
    fun open(context: Context, kind: Kind, time: Long, browserIsClosed: Boolean = false) {
        val store = BrowserStore(context)
        context.startActivity(Intent(context, CrashReportActivity::class.java)
            .putExtra(CrashReportActivity.EXTRA_KIND, kind.name)
            .putExtra(CrashReportActivity.EXTRA_TIME, time)
            .putExtra(CrashReportActivity.EXTRA_BROWSER_IS_CLOSED, browserIsClosed)
            .putExtra(CrashReportActivity.EXTRA_OFFERS_SAFE_START, browserIsClosed && SafeStart.isOffered(store))
            .putExtra(CrashReportActivity.EXTRA_SETTINGS, describe(store)))
    }

    /** The settings that matter to a crash. The report's process can't read them, as it may know older ones. */
    private fun describe(store: BrowserStore) = buildString {
        append("Settings: sandbox ${onOff(store.sandbox)}, drawing without the GPU ${onOff(store.cpuPainting)}, ")
        append("JIT ${onOff(!store.forbidNewCode)}\n")
        if (store.failedStarts > 0) {
            val safeStart = if (store.safeStart == SafeStart.DID_NOT_HELP) ", also without the GPU" else ""
            append("Failed starts in a row: ${store.failedStarts}$safeStart\n")
        }
    }

    /** How the process of the browser's own screens ended last. Its helpers are processes of the same app. */
    private fun lastExit(context: Context) = runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0)
            .filter { it.processName == context.packageName }
            .maxByOrNull { it.timestamp }
    }.getOrNull()

    private fun isCrash(exit: ApplicationExitInfo): Boolean {
        // Out of sight, Android ends the app and its helpers as it likes.
        if (exit.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE)
            return false
        return when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
            // 9 and 15 are how others end a process.
            ApplicationExitInfo.REASON_SIGNALED -> exit.status != 9 && exit.status != 15
            // The app ends itself this way when the Hub is gone (HubConnection::die()).
            ApplicationExitInfo.REASON_EXIT_SELF -> exit.status == 1
            else -> false
        }
    }

    /** The text of the report, for developers and so in English. [time] is when it happened. */
    fun write(context: Context, kind: Kind, time: Long, settings: String): String = buildString {
        append("Vedalia crash report\n\n")
        append("What: ").append(when (kind) {
            Kind.Page -> "a page crashed"
            Kind.App -> "the app stopped"
            Kind.Start -> "the app couldn't start its browser process"
        }).append('\n')
        append("When: ").append(Instant.ofEpochMilli(time)).append('\n')
        append("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
        append("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})\n")
        append("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}\n")
        append("Kernel: ${System.getProperty("os.version")}\n")
        val chip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ", ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""
        append("Processor: ${Build.SUPPORTED_ABIS.firstOrNull()}$chip\n")
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        append("Memory: ${memory.totalMem / (1024 * 1024)} MiB\n")
        append(settings)

        val exit = if (kind == Kind.App) exitAt(context, time) else null
        // The app's own crash isn't one of the engine's processes, though it takes them along.
        val isEngineCrash = exit == null || exit.reason == ApplicationExitInfo.REASON_EXIT_SELF
        if (kind != Kind.Page && isEngineCrash) {
            hubExitFile(context).takeIf { isOf(it, time) }?.let { append("Browser process: ").append(withoutAddresses(it.readText().trim())).append('\n') }
        }
        if (exit != null)
            appendExit(context, exit)
        if (kind == Kind.Start)
            appendLog(context)
        if (isEngineCrash)
            append("\nEngine's report:\n").append(engineReport(context, kind, time) ?: "none\n")
    }

    /**
     * The address of GitHub's form for a new issue with the [report] filled in, which the user sends there. A report too
     * long for an address loses its end, the far end of a stack.
     */
    fun issueAddress(report: String): String {
        fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        val lines = report.trimEnd().lines()
        val title = encode("Crash report: " + (lines.firstOrNull { it.startsWith("What: ") }?.removePrefix("What: ") ?: "Vedalia"))
        fun address(count: Int): String {
            val text = lines.take(count).joinToString("\n") + if (count < lines.size) "\n[The rest didn't fit]" else ""
            return "$NEW_ISSUE?title=$title&body=" + encode("What I was doing: \n\n```\n$text\n```\n")
        }
        // Without a login, GitHub puts the address into that of its login page, which encodes it again.
        fun fits(address: String) = encode(address).length <= MAX_ISSUE_ADDRESS
        return address((lines.size downTo 1).firstOrNull { fits(address(it)) } ?: 0)
    }

    private fun onOff(value: Boolean) = if (value) "on" else "off"

    private fun isOf(file: File, time: Long) = file.exists() && abs(file.lastModified() - time) < SAME_CRASH_MS

    private fun StringBuilder.appendExit(context: Context, exit: ApplicationExitInfo) {
        append("Android's record: ${reasonName(exit.reason)}, status ${exit.status}")
        exit.description?.ifBlank { null }?.let { append(", ").append(withoutAddresses(it)) }
        append('\n')
        when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH -> javaCrashFile(context).takeIf { exit.timestamp - it.lastModified() in 0..EXCEPTION_MESSAGE_MS }
                ?.let { append("\nException:\n").append(it.readText()) }
            ApplicationExitInfo.REASON_ANR -> mainThread(exit)?.let { append("\nMain thread:\n").append(withoutAddresses(INSTALL_PATH.replace(it, ""))).append('\n') }
            ApplicationExitInfo.REASON_CRASH_NATIVE -> nativeCrash(exit)?.let { append("\nNative crash:\n").append(withoutAddresses(it)) }
        }
    }

    private fun exitAt(context: Context, time: Long) = runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0)
            .firstOrNull { it.processName == context.packageName && it.timestamp == time }
    }.getOrNull()

    private fun reasonName(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "exception"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_SIGNALED -> "ended by a signal"
        ApplicationExitInfo.REASON_EXIT_SELF -> "ended itself"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
        else -> "reason $reason"
    }

    /** The app's main thread in the threads that Android wrote down as the app didn't respond. */
    private fun mainThread(exit: ApplicationExitInfo) = runCatching {
        exit.traceInputStream?.bufferedReader()?.useLines { lines ->
            lines.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(MAX_FRAMES).joinToString("\n")
        }?.ifEmpty { null }
    }.getOrNull()

    /**
     * The signal and the stack in the record that Android 12 and later keep of a native crash. The rest of it, which has
     * pieces of memory and of the log, stays out of the report.
     */
    private fun nativeCrash(exit: ApplicationExitInfo): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
            return null
        return runCatching {
            val bytes = exit.traceInputStream?.use { it.readBytes() } ?: return null
            Tombstone.describe(bytes, MAX_FRAMES)
        }.getOrNull()
    }

    /** What the engine's processes wrote during the start that failed. The Hub empties the log as it starts. */
    private fun StringBuilder.appendLog(context: Context) {
        val lines = runCatching { engineLog(context).useLines { it.take(MAX_LOG_LINES).toList() } }.getOrNull().orEmpty()
        if (lines.isEmpty())
            return
        append("\nLog of the start:\n")
        for (line in lines)
            append(withoutHosts(withoutAddresses(line.take(300)))).append('\n')
    }

    private val REPORT_NAMES = mapOf(
        Kind.Page to Regex(""".*Z-ladybird-render-\w{6}\.txt"""),
        Kind.App to Regex(""".*Z-ladybird-\w{6}\.txt"""),
        Kind.Start to Regex(""".*Z-ladybird-\w{6}\.txt"""),
    )

    /** Lines that say how the engine was built, which the app's version tells, too. */
    private val BUILD_LINES = listOf("Browser: ", "Version: ", "Platform: ", "Build ", "Git commit: ", "Tracked source state: ",
        "C++ ", "Install method: ", "Platform facts: ")

    /** The engine's own report of the crash (CrashReport.cpp), whose file has the time of the crash. */
    private fun engineReport(context: Context, kind: Kind, time: Long): String? = runCatching {
        engineReports(context).listFiles().orEmpty()
            .filter { REPORT_NAMES.getValue(kind).matches(it.name) && isOf(it, time) }
            .maxByOrNull { it.lastModified() }
            ?.useLines { lines ->
                lines.filter { line -> BUILD_LINES.none { line.startsWith(it) } }.joinToString("") { withoutAddresses(it) + "\n" }
            }
    }.getOrNull()

    /**
     * The stack of an exception and of what caused it. A message can quote what the user typed or opened, so only those
     * that Android or Java write about the app's code are kept.
     */
    fun describe(exception: Throwable): String = buildString {
        var cause: Throwable? = exception
        repeat(5) {
            val current = cause ?: return@buildString
            append(if (current === exception) "" else "Caused by: ").append(current.javaClass.name)
            if (current is NullPointerException || current is LinkageError || current is ReflectiveOperationException
                || current is IndexOutOfBoundsException || current is OutOfMemoryError || current is Resources.NotFoundException)
                current.message?.let { append(": ").append(withoutAddresses(it)) }
            append('\n')
            for (frame in current.stackTrace.take(MAX_FRAMES))
                append("  at ").append(frame).append('\n')
            cause = current.cause
        }
    }

    /** Where the app's libraries are, which differs with each install. */
    private val INSTALL_PATH = Regex("""/data/app/\S*/""")
    private val ADDRESS = Regex("""\b[a-z][a-z0-9+.-]*://\S+|\b(?:data|blob|javascript|mailto|tel|sms|geo):[^\s:]\S*""", RegexOption.IGNORE_CASE)
    private val HOST = Regex("""(?:[\p{L}\p{M}\p{N}_-]+\.)+[\p{L}\p{M}\p{N}-]+""")
    private val FILE_ENDINGS = setOf("so", "cpp", "h", "rs", "c", "cc", "kt", "java", "json", "pem", "txt", "db", "cnf", "log", "ladybird")

    fun withoutAddresses(text: String) = ADDRESS.replace(text, "[address]")

    /** Also takes out the names of servers without a scheme before them, and IP addresses. */
    fun withoutHosts(text: String) = HOST.replace(text) { if (it.value.substringAfterLast('.') in FILE_ENDINGS) it.value else "[name]" }
}
