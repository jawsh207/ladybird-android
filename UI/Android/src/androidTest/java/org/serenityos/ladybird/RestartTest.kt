package org.serenityos.ladybird

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import java.io.File
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Leaves tabs open, and a download half copied, and looks for them after a restart. Ending the app ends the test too, so
 * these are pairs, which run-emulator-tests.sh runs in this order, and stops the app in between. Run in one go, the second
 * finds the tabs that the first saved, but the engine kept running, and the last fails.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
internal class RestartTest : BrowserTest() {
    private fun servePages() = PageServer(PORT).apply {
        servePage("/first", "First page", color = "rgb(200, 30, 30)")
        servePage("/second", "Second page", color = "rgb(30, 30, 200)")
    }

    @Test
    fun step1LeavesTabsOpen() = servePages().use { server ->
        // ActivityScenario loses track of the app once it opened another link, and would wait 45 s for it to close.
        browse(server.url("/first"), closes = false) { scenario ->
            server.waitForReport("shown", "/first")
            openLink(server.url("/second"))
            server.waitForReport("shown", "/second")
            waitForTabCount(scenario, 2)
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
            assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            assertTrue("The tabs weren't saved", waitUntil { BrowserStore(instrumentation.targetContext).loadTabs().first.size == 2 })
        }
    }

    @Test
    fun step2ShowsThemAgain() = servePages().use { server ->
        browse(url = null) { scenario ->
            waitForTabCount(scenario, 2)
            server.waitForReport("shown", "/second")
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(allOf(withId(R.id.card_title), withText("First page"))).perform(click())
            server.waitForReport("shown", "/first")
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
        }
    }

    @Test
    fun step3LeavesADownloadHalfCopied() {
        val context = instrumentation.targetContext
        val source = File(File(context.cacheDir, "downloads").apply { mkdirs() }, DOWNLOAD).apply { writeText(DOWNLOAD_TEXT) }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, DOWNLOAD)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val half = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(half)!!.use { it.write(DOWNLOAD_TEXT.toByteArray(), 0, 5) }
        UnfinishedImports(File(context.filesDir, Downloads.UNFINISHED_IMPORTS_FILE))
            .add(UnfinishedImports.Import(source, "https://download.example/", isPrivate = false, half.toString()))
    }

    @Test
    fun step4CopiesItAgain() = browse(url = null) { _ ->
        val context = instrumentation.targetContext
        assertTrue("The app forgot the download", waitUntil { Downloads(context).entries.any { it.fileName == DOWNLOAD } })
        val entry = Downloads(context).entries.single { it.fileName == DOWNLOAD }
        val copy = Uri.parse(entry.contentUri)
        assertEquals(DOWNLOAD_TEXT, context.contentResolver.openInputStream(copy)!!.use { it.reader().readText() })
        assertFalse("The app kept its own file", File(context.cacheDir, "downloads/$DOWNLOAD").exists())
        context.contentResolver.delete(copy, null, null)
    }

    private companion object {
        const val DOWNLOAD = "left-half-copied.txt"
        const val DOWNLOAD_TEXT = "All of the download"

        /** The saved tabs have the address of the pages, so both steps serve them on the same port. */
        const val PORT = 47123
    }
}
