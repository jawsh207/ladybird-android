package org.serenityos.ladybird

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Leaves tabs open and looks for them after a restart. Ending the app ends the test too, so these are two, which
 * run-emulator-tests.sh runs in this order, and stops the app in between. Run in one go, the second finds the tabs that
 * the first saved, but the engine kept running.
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

    private companion object {
        /** The saved tabs have the address of the pages, so both steps serve them on the same port. */
        const val PORT = 47123
    }
}
