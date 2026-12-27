package org.serenityos.ladybird

import android.graphics.Color
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Starts the app on a device or emulator and loads a page in it, which takes every process of the browser: the Hub, the
 * WebContent renderer, RequestServer for the network, the GPU process for painting, and LibJS.
 *
 * The page comes from a server in the test itself, on the device's loopback address, so it doesn't need the internet.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
internal class SmokeTest : BrowserTest() {
    @Test
    fun hasTheAppsOwnId() {
        assertEquals("org.unllock.ladybird.debug", instrumentation.targetContext.packageName)
    }

    @Test
    fun showsThePageArea() {
        browse(url = null) {
            onView(withId(R.id.web_container)).check(matches(isDisplayed()))
        }
    }

    @Test
    fun loadsRunsAndPaintsAPage() = PageServer().use { server ->
        server.servePage("/", "Smoke test", color = "rgb(18, 168, 107)", head = """
            <script>
                addEventListener("load", () => {
                    let sum = 0;
                    for (let i = 1; i <= 100; i++) sum += i;
                    report("sum", sum);
                });
            </script>
        """)
        browse(server.url("/")) { scenario ->
            server.waitForReport("sum", "5050")
            waitForPageColor(scenario, Color.rgb(18, 168, 107))
        }
    }
}
