package org.serenityos.ladybird

import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks what Android says of the engine's processes while a page is open: that those that read what a site sends are
 * isolated from the app, and that the sandbox is on in every helper. Without either, pages look the same as ever.
 *
 * The app can't look at isolated processes, so this asks as the shell, which can.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
internal class IsolationTest : BrowserTest() {
    /** One of the engine's processes. [status] is what /proc/<pid>/status says. */
    private class Helper(val name: String, val uid: Int, val label: String, val status: Map<String, String>) {
        /**
         * Whether the engine's own filter of system calls is on. Android gives every app one too, but without
         * no_new_privs, which only a process sets that adds its own.
         */
        val isSandboxed get() = status["NoNewPrivs"] == "1" && status["Seccomp"] == "2"

        /** Null before Linux 5.9, such as on Android 11. */
        val filterCount get() = status["Seccomp_filters"]?.toInt()

        override fun toString() = "$name (user $uid, $label, no_new_privs ${status["NoNewPrivs"]}, seccomp ${status["Seccomp"]}, filters $filterCount)"
    }

    @Test
    fun isolatesWhatReadsPages() = withPage { helpers ->
        for (name in listOf(RENDERER, IMAGE_DECODER)) {
            val found = helpers().filter { it.name == name }
            assertTrue("There's no $name", found.isNotEmpty())
            for (helper in found) {
                assertTrue("Not a user of its own: $helper", helper.uid in ISOLATED_UIDS)
                assertTrue("Not in the domain of isolated apps: $helper", helper.label.startsWith("u:r:isolated_app"))
            }
        }
        // Android gives each isolated process another user, so one can't reach into another either.
        val uids = helpers().filter { it.name == RENDERER || it.name == IMAGE_DECODER }.map { it.uid }
        assertEquals("Isolated processes share a user", uids.distinct(), uids)
    }

    @Test
    fun sandboxesEveryHelper() = withPage { helpers ->
        // The Hub starts the others and has no sandbox. A helper may have started only now, so this gives it time.
        var unprotected = emptyList<Helper>()
        waitUntil {
            unprotected = helpers().filter { it.name != HUB && !it.isSandboxed }
            unprotected.isEmpty()
        }
        assertTrue("Without a sandbox: $unprotected", unprotected.isEmpty())
        // The ban on new executable memory is a filter of its own, which sets no_new_privs too. With only that, there's
        // one filter more than the app has. The sandbox adds two.
        val appFilters = statusOf(Process.myPid())["Seccomp_filters"]?.toInt() ?: return@withPage
        for (helper in helpers().filter { it.name == RENDERER || it.name == IMAGE_DECODER })
            assertTrue("Too few filters, where the app has $appFilters: $helper", helper.filterCount!! >= appFilters + 2)
    }

    /** Opens a page with an image, and runs [check] with a function that lists the engine's processes. */
    private fun withPage(check: (() -> List<Helper>) -> Unit) = PageServer().use { server ->
        server.servePage("/", "Isolation", body = """<img src="$IMAGE" onload='report("image", "shown")'>""")
        browse(server.url("/")) {
            server.waitForReport("image", "shown")
            val names = helpers().map { it.name }
            assertTrue("Only found $names", names.containsAll(listOf(HUB, RENDERER, IMAGE_DECODER)))
            check(::helpers)
        }
    }

    private fun helpers(): List<Helper> = shell("ps -A -o PID,UID,LABEL,NAME").lines().mapNotNull { line ->
        val (pid, uid, label, name) = line.trim().split(Regex("\\s+"), limit = 4).takeIf { it.size == 4 } ?: return@mapNotNull null
        if (!name.startsWith(HELPER_PREFIX))
            return@mapNotNull null
        // A process that ended meanwhile has no status.
        val status = statusOf(pid.toInt()).ifEmpty { return@mapNotNull null }
        Helper(name, uid.toInt(), label, status)
    }

    private fun statusOf(pid: Int): Map<String, String> = shell("cat /proc/$pid/status").lines()
        .filter { ':' in it }.associate { it.substringBefore(':') to it.substringAfter(':').trim() }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    private companion object {
        const val HELPER_PREFIX = "libladybird-"
        const val HUB = "libladybird-hub.so"
        const val RENDERER = "libladybird-render.so"
        const val IMAGE_DECODER = "libladybird-image.so"
        /** Android's Process.FIRST_APP_ZYGOTE_ISOLATED_UID to LAST_ISOLATED_UID, for the device's first user. */
        val ISOLATED_UIDS = 90000..99999
        /** A PNG of one pixel. */
        const val IMAGE = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    }
}
