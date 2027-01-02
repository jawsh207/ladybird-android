package org.serenityos.ladybird

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingRootException
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertTrue

/** What the tests that use the browser share: starting it, touching a page and looking at the screen. */
internal abstract class BrowserTest {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()!!

    /**
     * Starts the app with [url], or as its icon does without one, and leaves a screenshot behind if [test] fails. Unless
     * it [closes], the app is left as it is after the test.
     */
    protected fun browse(url: String?, closes: Boolean = true, test: (ActivityScenario<LadybirdActivity>) -> Unit) {
        val scenario = ActivityScenario.launch<LadybirdActivity>(intentFor(url))
        try {
            dismissDefaultBrowserPrompt()
            test(scenario)
        } catch (failure: Throwable) {
            runCatching { saveScreenshot() }
            throw failure
        } finally {
            if (closes)
                scenario.close()
        }
    }

    /** Opens [url] as a link in another app does, in a new tab. */
    protected fun openLink(url: String) =
        instrumentation.targetContext.startActivity(intentFor(url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun intentFor(url: String?) = (if (url != null) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else Intent(Intent.ACTION_MAIN))
        .setClass(instrumentation.targetContext, LadybirdActivity::class.java)

    /**
     * Every start of the app asks to be the default browser, until it is, in a dialog that covers the page. The first
     * start after an update from a version before the rename tells of it instead. The buttons are found by their
     * strings, which are in the app's language.
     */
    protected fun dismissDefaultBrowserPrompt() {
        for (button in listOf(R.string.not_now, android.R.string.ok)) {
            try {
                onView(withText(button)).inRoot(isDialog()).perform(click())
                return
            } catch (_: NoMatchingRootException) {
            } catch (_: NoMatchingViewException) {
            }
        }
    }

    /** Waits until the toolbar counts [count] tabs. */
    protected fun waitForTabCount(scenario: ActivityScenario<LadybirdActivity>, count: Int) {
        var shown = ""
        assertTrue("The toolbar doesn't count $count tabs, but $shown", waitUntil {
            scenario.onActivity { shown = it.findViewById<TextView>(R.id.tab_count).text.toString() }
            shown == count.toString()
        })
    }

    /** The view of the page on screen. */
    protected fun <T> onPageView(scenario: ActivityScenario<LadybirdActivity>, action: (WebView) -> T): T {
        var result: Result<T>? = null
        scenario.onActivity { activity ->
            val container = activity.findViewById<ViewGroup>(R.id.web_container)
            val view = (0 until container.childCount).map { container.getChildAt(it) }.filterIsInstance<WebView>().first { it.visibility == View.VISIBLE }
            result = runCatching { action(view) }
        }
        return result!!.getOrThrow()
    }

    /** Touches the middle of the page with a finger, for as long as [milliseconds]. */
    protected fun touchPage(scenario: ActivityScenario<LadybirdActivity>, milliseconds: Long = 50) {
        val area = pageArea(scenario)
        val downTime = SystemClock.uptimeMillis()
        fun inject(action: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, area.exactCenterX(), area.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("The touch didn't reach the app", instrumentation.uiAutomation.injectInputEvent(event, true))
            event.recycle()
        }
        inject(MotionEvent.ACTION_DOWN)
        SystemClock.sleep(milliseconds)
        inject(MotionEvent.ACTION_UP)
    }

    /**
     * Holds a finger on the left half of the page for [milliseconds], and taps the right half with another one before the
     * first lifts.
     */
    protected fun holdLeftAndTapRight(scenario: ActivityScenario<LadybirdActivity>, milliseconds: Long) {
        val area = pageArea(scenario)
        val downTime = SystemClock.uptimeMillis()
        fun inject(action: Int, fingers: Int) {
            val properties = Array(fingers) { finger ->
                MotionEvent.PointerProperties().apply { id = finger; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val positions = Array(fingers) { finger ->
                MotionEvent.PointerCoords().apply {
                    x = area.left + area.width() * (if (finger == 0) 0.25f else 0.75f)
                    y = area.exactCenterY()
                    pressure = 1f
                    size = 1f
                }
            }
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, fingers, properties, positions,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            assertTrue("The touch didn't reach the app", instrumentation.uiAutomation.injectInputEvent(event, true))
            event.recycle()
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        inject(MotionEvent.ACTION_DOWN, 1)
        SystemClock.sleep(milliseconds)
        inject(MotionEvent.ACTION_POINTER_DOWN or second, 2)
        SystemClock.sleep(50)
        inject(MotionEvent.ACTION_POINTER_UP or second, 2)
        SystemClock.sleep(50)
        inject(MotionEvent.ACTION_UP, 1)
    }

    protected fun pageArea(scenario: ActivityScenario<LadybirdActivity>): Rect {
        val area = Rect()
        scenario.onActivity { it.findViewById<View>(R.id.web_container).getGlobalVisibleRect(area) }
        assertTrue("The page area is empty", !area.isEmpty)
        return area
    }

    /**
     * Presses the button that shows [text], in whichever window has it, such as the toolbar over selected text. Returns
     * whether there was one within [timeoutSeconds].
     */
    protected fun pressButton(text: String, timeoutSeconds: Long): Boolean {
        return waitUntil(timeoutSeconds) {
            nodesThatShow(text).any { node -> generateSequence(node) { it.parent }.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
        }
    }

    /** Whether the app itself, rather than a page, shows [text] in one of the windows. */
    protected fun isOnScreen(text: String) = nodesThatShow(text).isNotEmpty()

    private fun nodesThatShow(text: String): List<AccessibilityNodeInfo> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        return automation.windows.mapNotNull { it.root }.flatMap { it.findAccessibilityNodeInfosByText(text) }
            .filter { it.text?.toString() == text || it.contentDescription?.toString() == text }
    }

    /** Waits until the page area shows [color], and nearly nothing else. */
    protected fun waitForPageColor(scenario: ActivityScenario<LadybirdActivity>, color: Int, tolerance: Int = 16) {
        val area = pageArea(scenario)
        assertTrue("The page area didn't turn #%06X".format(color and 0xFFFFFF), waitUntil { colorCovers(area, color, tolerance) })
    }

    /** Whether nearly all of a grid of points in [area] have [color]. */
    private fun colorCovers(area: Rect, color: Int, tolerance: Int): Boolean {
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return false
        try {
            var matching = 0
            var total = 0
            for (i in 1..9) for (j in 1..9) {
                val x = area.left + area.width() * i / 10
                val y = area.top + area.height() * j / 10
                if (x !in 0 until screenshot.width || y !in 0 until screenshot.height)
                    continue
                total++
                val pixel = screenshot.getPixel(x, y)
                if (abs(Color.red(pixel) - Color.red(color)) < tolerance && abs(Color.green(pixel) - Color.green(color)) < tolerance &&
                    abs(Color.blue(pixel) - Color.blue(color)) < tolerance)
                    matching++
            }
            return total > 0 && matching * 10 >= total * 9
        } finally {
            screenshot.recycle()
        }
    }

    protected fun waitUntil(timeoutSeconds: Long = 20, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (System.nanoTime() < deadline) {
            if (condition())
                return true
            Thread.sleep(250)
        }
        return condition()
    }

    /** run-emulator-tests.sh picks the screenshot up. */
    private fun saveScreenshot() {
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(instrumentation.targetContext.cacheDir, "failed-test.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
    }

    protected companion object {
        /**
         * H.264 video with AAC sound, as most sites' videos have. It's
         * media-source/mp4/test-av-384k-44100Hz-1ch-320x240-30fps-10kfr.mp4 of the web platform tests.
         */
        const val MP4_VIDEO = "h264-aac-320x240.mp4"
    }
}
