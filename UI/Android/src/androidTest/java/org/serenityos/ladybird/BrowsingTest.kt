package org.serenityos.ladybird

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.hasSibling
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import java.net.URLEncoder
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.not
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the browser as a person does: its own buttons through Espresso, and pages with touches and a keyboard's input. */
@RunWith(AndroidJUnit4::class)
@LargeTest
internal class BrowsingTest : BrowserTest() {
    @Test
    fun opensAndClosesTabs() = PageServer().use { server ->
        server.servePage("/first", "First page", color = "rgb(200, 30, 30)")
        server.servePage("/second", "Second page", color = "rgb(30, 30, 200)")
        browse(server.url("/first")) { scenario ->
            server.waitForReport("shown", "/first")
            waitForTabCount(scenario, 1)

            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(withId(R.id.switcher_new_tab)).perform(click())
            // Until the user taps the address bar, nothing covers the new tab page.
            onView(withId(R.id.ntp_search)).check(matches(isDisplayed()))
            onView(withId(R.id.suggestions)).check(matches(not(isDisplayed())))
            onView(withId(R.id.url_field)).perform(click(), replaceText(server.url("/second")), pressImeActionButton())
            server.waitForReport("shown", "/second")
            waitForTabCount(scenario, 2)
            waitForPageColor(scenario, Color.rgb(30, 30, 200))

            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(allOf(withId(R.id.card_title), withText("First page"))).check(matches(isDisplayed()))
            onView(allOf(withId(R.id.card_close), hasSibling(withText("Second page")))).check { view, missing ->
                if (missing != null)
                    throw missing
                val tint = (view as ImageView).imageTintList?.defaultColor
                assertEquals("The button that closes the tab doesn't have the color of icons", view.context.getColor(R.color.icon_tint), tint)
            }
            onView(allOf(withId(R.id.card_close), hasSibling(withText("Second page")))).perform(click())
            onView(allOf(withId(R.id.card_title), withText("Second page"))).check(doesNotExist())
            onView(allOf(withId(R.id.card_title), withText("First page"))).perform(click())
            waitForTabCount(scenario, 1)
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
        }
    }

    @Test
    fun keepsLongNamesOnTheNewTabPageOffTheEdge() = PageServer().use { server ->
        val title = "Results at SomeSearchEngine"
        server.servePage("/long", title, color = "rgb(200, 30, 30)")
        browse(server.url("/long")) { scenario ->
            server.waitForReport("shown", "/long")
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(withId(R.id.switcher_new_tab)).perform(click())
            onView(allOf(withId(R.id.tile_title), withText(title))).check { view, missing ->
                if (missing != null)
                    throw missing
                val position = IntArray(2).also { view.getLocationOnScreen(it) }
                val space = (position[0] + view.paddingLeft) / view.resources.displayMetrics.density
                assertTrue("The name is only $space dp from the edge of the screen", space >= 8)
                assertEquals("The name doesn't have two lines", 2, (view as TextView).lineCount)
            }
        }
    }

    /** On a phone that is 360dp wide, the columns of the new tab page are as narrow as this. */
    @Test
    fun keepsNamesOnTheNewTabPageApart() = PageServer().use { server ->
        server.servePage("/page", "Page")
        browse(server.url("/page")) { scenario ->
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                val tile = activity.layoutInflater.inflate(R.layout.item_ntp_tile, activity.findViewById<ViewGroup>(R.id.web_container), false)
                val name = tile.findViewById<TextView>(R.id.tile_title).apply { text = "Results at SomeVeryLongSearchEngineName" }
                val columnWidth = (84 * density).toInt()
                tile.measure(View.MeasureSpec.makeMeasureSpec(columnWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                val space = (columnWidth - (name.measuredWidth - name.paddingLeft - name.paddingRight)) / density
                assertTrue("The names beside each other are only $space dp apart", space >= 7.5f)
            }
        }
    }

    /** Neither a tab that it opens, which the same process can show, nor one opened later becomes one for computers. */
    @Test
    fun showsTheDesktopSiteInOneTabOnly() = PageServer().use { server ->
        server.serve("/worker.js", "text/javascript", "postMessage(navigator.userAgent)".toByteArray())
        for ((path, color) in listOf("/one" to "rgb(200, 30, 30)", "/popup" to "rgb(30, 200, 30)", "/two" to "rgb(30, 30, 200)"))
            server.servePage(path, path, color, body = """
                <script>
                    const kind = userAgent => userAgent.includes("Mobile") ? "phone" : "computer";
                    new Worker("/worker.js").onmessage = event =>
                        report(location.pathname, [kind(navigator.userAgent), kind(event.data), innerWidth >= 900 ? "wide" : "narrow"].join(" "));
                    if (location.pathname === "/one")
                        onclick = () => open("/popup");
                </script>
            """)
        fun assertAskedFor(path: String, mobile: Boolean) {
            val userAgent = server.userAgentFor(path).orEmpty()
            assertEquals("$path was asked for with '$userAgent'", mobile, "Mobile" in userAgent)
        }
        browse(server.url("/one")) { scenario ->
            assertEquals("phone phone narrow", server.nextReport("/one"))
            assertAskedFor("/one", mobile = true)
            waitForPageColor(scenario, Color.rgb(200, 30, 30))

            onView(withId(R.id.menu_button)).perform(click())
            onView(withText(R.string.desktop_site)).inRoot(isPlatformPopup()).perform(click())
            assertEquals("computer computer wide", server.nextReport("/one"))
            assertAskedFor("/one", mobile = false)
            assertEquals("The tab wasn't saved as one for computers", listOf(true), BrowserStore(instrumentation.targetContext).loadTabs().first.map { it.desktopSite })

            touchPage(scenario)
            assertEquals("phone phone narrow", server.nextReport("/popup"))
            assertAskedFor("/popup", mobile = true)
            waitForTabCount(scenario, 2)

            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(withId(R.id.switcher_new_tab)).perform(click())
            onView(withId(R.id.url_field)).perform(click(), replaceText(server.url("/two")), pressImeActionButton())
            assertEquals("phone phone narrow", server.nextReport("/two"))
            assertAskedFor("/two", mobile = true)

            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(allOf(withId(R.id.card_title), withText("/one"))).perform(click())
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            onView(withId(R.id.menu_button)).perform(click())
            onView(withId(R.id.menu_reload)).inRoot(isPlatformPopup()).perform(click())
            assertEquals("computer computer wide", server.nextReport("/one"))
        }
    }

    @Test
    fun goesBackAndForward() = PageServer().use { server ->
        server.servePage("/start", "Start", color = "rgb(200, 30, 30)",
            body = """<a href="/next" style="display: block; height: 100%"></a>""")
        server.servePage("/next", "Next", color = "rgb(30, 30, 200)")
        browse(server.url("/start")) { scenario ->
            server.waitForReport("shown", "/start")
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            touchPage(scenario)
            server.waitForReport("shown", "/next")
            waitForPageColor(scenario, Color.rgb(30, 30, 200))

            pressBack()
            server.waitForReport("shown", "/start")
            waitForPageColor(scenario, Color.rgb(200, 30, 30))

            onView(withId(R.id.menu_button)).perform(click())
            onView(withId(R.id.menu_forward)).inRoot(isPlatformPopup()).perform(click())
            server.waitForReport("shown", "/next")
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
        }
    }

    /** As a game with a button to walk and one to jump has it: the first stays held, whatever a second finger does. */
    @Test
    fun holdsAButtonWhileAnotherIsTapped() = holdOneButtonAndTapAnother("div { touch-action: none }")

    /** Many games hide what overflows the box that they are in, which doesn't make it one that a finger scrolls. */
    @Test
    fun holdsAButtonInABoxThatHidesItsOverflow() = holdOneButtonAndTapAnother("html { touch-action: none } main { overflow: hidden }")

    private fun holdOneButtonAndTapAnother(style: String) = PageServer().use { server ->
        server.servePage("/buttons", "Buttons", color = "rgb(200, 30, 30)", body = """
            <style>
                main { position: relative; height: 100%; }
                div { position: absolute; top: 0; width: 50%; height: 100% }
                #jump { left: 50% }
                $style
            </style>
            <main><div id="walk"></div><div id="jump"></div></main>
            <script>
                const events = [];
                for (const type of ["pointerdown", "pointerup", "pointercancel", "contextmenu"])
                    document.addEventListener(type, event => {
                        events.push(event.target.id + " " + type);
                        if (event.target === walk && type !== "pointerdown")
                            report("events", events.join(", "));
                    });
            </script>
        """)
        browse(server.url("/buttons")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            holdLeftAndTapRight(scenario, milliseconds = 2L * ViewConfiguration.getLongPressTimeout())
            server.waitForReport("events", "walk pointerdown, jump pointerdown, jump pointerup, walk pointerup")
        }
    }

    /** Without the focus, the page's view couldn't bring the keyboard back for the field that the page has focused. */
    @Test
    fun focusesAPageThatKeepsTouchesWithATap() = PageServer().use { server ->
        server.servePage("/canvas", "Canvas", color = "rgb(200, 30, 30)", head = "<style>html { touch-action: none }</style>")
        browse(server.url("/canvas")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            onPageView(scenario) { it.clearFocus() }
            assertTrue("The page kept the focus", waitUntil { onPageView(scenario) { !it.hasFocus() } })
            touchPage(scenario)
            assertTrue("The tap didn't focus the page", waitUntil { onPageView(scenario) { it.hasFocus() } })
        }
    }

    @Test
    fun typesInAForm() = PageServer().use { server ->
        server.servePage("/form", "Form", body = """
            <form action="/sent"><input name="text" style="display: block; width: 100%; height: 100vh; box-sizing: border-box; border: none; background: rgb(200, 230, 200)"></form>
        """)
        server.servePage("/sent", "Sent", head = """<script>report("sent", new URLSearchParams(location.search).get("text"));</script>""")
        browse(server.url("/form")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("Touching the field didn't focus it", waitUntil { onPageView(scenario) { it.isFocusedEditable } })
            // As a keyboard sends a word that it's still composing, then the finished text, and at last its action key.
            onPageView(scenario) { view ->
                val connection = view.onCreateInputConnection(EditorInfo())
                assertNotNull("The page's field takes no input", connection)
                connection!!.setComposingText("Grün", 1)
                connection.commitText("Grüße, Ladybird 🐞", 1)
                connection.performEditorAction(EditorInfo.IME_ACTION_GO)
            }
            server.waitForReport("sent", "Grüße, Ladybird 🐞")
        }
    }

    /** As a keyboard with keys sends them, which type nothing with Ctrl held. */
    @Test
    fun editsWithTheKeyboardsShortcuts() = PageServer().use { server ->
        server.servePage("/field", "Field", body = """
            <input id="field" value="Vedalia" style="display: block; width: 100%; height: 100vh; box-sizing: border-box; border: none; background: rgb(200, 230, 200)">
            <script>
                field.onkeydown = event => report("key", (event.ctrlKey ? "Ctrl+" : "") + event.key);
                field.oninput = () => report("value", "[" + field.value + "]");
            </script>
        """)
        browse(server.url("/field")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("Touching the field didn't focus it", waitUntil { onPageView(scenario) { it.isFocusedEditable } })
            fun pressWithCtrl(keyCode: Int) = onPageView(scenario) { view ->
                val time = SystemClock.uptimeMillis()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
                    view.dispatchKeyEvent(KeyEvent(time, time, action, keyCode, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON))
            }
            pressWithCtrl(KeyEvent.KEYCODE_A)
            server.waitForReport("key", "Ctrl+a")
            pressWithCtrl(KeyEvent.KEYCODE_X)
            server.waitForReport("value", "[]")
            var copied: String? = null
            assertTrue("The clipboard has '$copied' after cutting", waitUntil {
                scenario.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
                copied == "Vedalia"
            })
            pressWithCtrl(KeyEvent.KEYCODE_V)
            server.waitForReport("value", "[Vedalia]")
            pressWithCtrl(KeyEvent.KEYCODE_Z)
            server.waitForReport("value", "[]")
        }
    }

    /** The other tab is on screen by the time that the link turns out to be of an app that the phone doesn't have. */
    @Test
    fun opensAnAppLinksFallbackInItsOwnTab() = PageServer().use { server ->
        val fallback = URLEncoder.encode(server.url("/fallback"), "UTF-8")
        server.servePage("/link", "Link", body = """
            <button id="link" style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)"></button>
            <script>
                link.onclick = () => {
                    window.open("/other");
                    setTimeout(() => location.href = "intent://open#Intent;scheme=vedalia-test;S.browser_fallback_url=$fallback;end", 1000);
                };
            </script>
        """)
        server.servePage("/fallback", "Fallback", color = "rgb(250, 200, 200)")
        server.servePage("/other", "Other", color = "rgb(200, 200, 250)")
        browse(server.url("/link")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            server.waitForReport("shown", "/fallback")
            waitForPageColor(scenario, Color.rgb(200, 200, 250))
        }
    }

    @Test
    fun selectsAndCopiesText() = PageServer().use { server ->
        server.servePage("/text", "Text", color = "rgb(250, 240, 200)", body = """
            <p style="margin: 0; font-size: 18vw; line-height: 100vh; text-align: center">Vedalia</p>
        """)
        browse(server.url("/text")) { scenario ->
            waitForPageColor(scenario, Color.rgb(250, 240, 200))
            val copy = instrumentation.targetContext.getString(android.R.string.copy)
            // The selection is lost if the GPU process restarts.
            assertTrue("There's no button '$copy' to press", waitUntil(timeoutSeconds = 40) {
                touchPage(scenario, milliseconds = 1500)
                pressButton(copy, timeoutSeconds = 5)
            })
            var copied: String? = null
            assertTrue("The clipboard has '$copied'", waitUntil {
                scenario.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
                copied?.trim() == "Vedalia"
            })
        }
    }

    @Test
    fun answersDialogsOfAPage() = PageServer().use { server ->
        // NB: The page waits for a touch, as the prompt to be the default browser goes first.
        server.servePage("/dialogs", "Dialogs", body = """
            <button id="ask" style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)"></button>
            <script>
                ask.onclick = () => {
                    alert("An alert");
                    report("alert", "closed");
                    report("accepted", confirm("Yes?"));
                    report("refused", confirm("No?"));
                    report("prompt", prompt("A prompt", "Grüße 🐞"));
                };
            </script>
        """)
        browse(server.url("/dialogs")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            val ok = string(android.R.string.ok)
            pressButtonUnder("An alert", ok)
            server.waitForReport("alert", "closed")
            pressButtonUnder("Yes?", ok)
            pressButtonUnder("No?", string(android.R.string.cancel))
            pressButtonUnder("A prompt", ok)
            server.waitForReport("accepted", "true")
            server.waitForReport("refused", "false")
            server.waitForReport("prompt", "Grüße 🐞")
        }
    }

    /** The frame is of another site than the page, and the other frame of none. */
    @Test
    fun namesTheSiteOfADialog() = PageServer().use { server ->
        val button = """<body style="margin: 0"><button style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)" onclick="alert('A frame')"></button>"""
        server.serve("/frame", "text/html; charset=utf-8", "<!DOCTYPE html>$button".toByteArray())
        val style = "display: block; width: 100%; height: 100%; border: none"
        val frame = server.url("/frame")
        server.servePage("/own", "Own", body = """<iframe src="/frame" style="$style"></iframe>""")
        server.servePage("/other", "Other", body = """<iframe src="$frame" style="$style"></iframe>""")
        server.servePage("/none", "None", body = """<iframe src="/frame" sandbox="allow-scripts allow-modals" style="$style"></iframe>""")
        val page = server.url("").replace("127.0.0.1", "localhost")
        browse("$page/other") { scenario ->
            for ((path, title) in listOf(
                "/other" to string(R.string.page_dialog_title).format("127.0.0.1"),
                "/own" to string(R.string.page_dialog_title).format("localhost"),
                "/none" to string(R.string.unnamed_page_dialog_title),
            )) {
                if (path != "/other")
                    onPageView(scenario) { it.loadURL("$page$path") }
                server.waitForReport("shown", path)
                waitForPageColor(scenario, Color.rgb(200, 230, 200))
                touchPage(scenario)
                assertTrue("No dialog has the title '$title'", waitUntil(timeoutSeconds = 40) { isOnScreen(title) })
                pressButtonUnder("A frame", string(android.R.string.ok))
                assertTrue("The dialog stayed open", waitUntil { !isOnScreen("A frame") })
            }
        }
    }

    @Test
    fun picksFromAMenuAndADate() = PageServer().use { server ->
        val style = "display: block; width: 100%; height: 100vh; border: none"
        server.servePage("/menu", "Menu", body = """
            <select style="$style; background: rgb(200, 230, 200)" onchange="report('picked', value)"><option>First</option><option>Second</option></select>
        """)
        server.servePage("/date", "Date", body = """
            <button style="$style; background: rgb(200, 200, 250)" onclick="date.showPicker()"></button>
            <input id="date" type="date" value="2026-12-25" onchange="report('date', '[' + value + ']')">
        """)
        browse(server.url("/menu")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("The menu didn't open", pressButton("Second", timeoutSeconds = 20))
            server.waitForReport("picked", "Second")
            onPageView(scenario) { it.loadURL(server.url("/date")) }
            waitForPageColor(scenario, Color.rgb(200, 200, 250))
            touchPage(scenario)
            assertTrue("The date picker didn't open", pressButton(string(R.string.clear), timeoutSeconds = 20))
            server.waitForReport("date", "[]")
        }
    }

    @Test
    fun picksAColor() = PageServer().use { server ->
        server.servePage("/color", "Color", body = """
            <button style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)" onclick="color.showPicker()"></button>
            <input id="color" type="color" value="#102030" oninput="report('input', value)" onchange="report('color', value)">
        """)
        browse(server.url("/color")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("The color picker didn't open", pressButton(SWATCH, timeoutSeconds = 20))
            server.waitForReport("input", SWATCH)
            assertTrue("There's no button to press", pressButton(string(android.R.string.ok), timeoutSeconds = 10))
            server.waitForReport("color", SWATCH)
        }
    }

    @Test
    fun closesTheColorPickerOfAPageThatWentAway() = PageServer().use { server ->
        server.servePage("/color", "Color", body = """
            <button style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)" onclick="color.showPicker()"
                onpointerdown="setTimeout(() => location = '/next', 4000)"></button>
            <input id="color" type="color">
        """)
        server.servePage("/next", "Next", color = "rgb(30, 30, 200)")
        browse(server.url("/color")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("The color picker didn't open", waitUntil { isOnScreen(SWATCH) })
            server.waitForReport("shown", "/next")
            assertTrue("The color picker stayed open", waitUntil { !isOnScreen(SWATCH) })
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
        }
    }

    /** As the reader view does. */
    @Test
    fun showsHtmlOfItsOwn() = PageServer().use { server ->
        server.servePage("/article", "Article", color = "rgb(200, 30, 30)")
        browse(server.url("/article")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            onPageView(scenario) { it.impl.loadHtml("<!DOCTYPE html><title>Reader</title><body style=\"background: rgb(30, 30, 200)\">") }
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
        }
    }

    /** The page goes away while its menu is open, which the next page must not get the answer of. */
    @Test
    fun closesTheMenuOfAPageThatWentAway() = PageServer().use { server ->
        server.servePage("/menu", "Menu", body = """
            <select style="display: block; width: 100%; height: 100vh; border: none; background: rgb(200, 230, 200)"
                onpointerdown="setTimeout(() => location = '/next', 4000)"><option>First</option><option>Second</option></select>
        """)
        server.servePage("/next", "Next", color = "rgb(30, 30, 200)")
        browse(server.url("/menu")) { scenario ->
            waitForPageColor(scenario, Color.rgb(200, 230, 200))
            touchPage(scenario)
            assertTrue("The menu didn't open", waitUntil { isOnScreen("Second") })
            server.waitForReport("shown", "/next")
            assertTrue("The menu stayed open", waitUntil { !isOnScreen("Second") })
            waitForPageColor(scenario, Color.rgb(30, 30, 200))
        }
    }

    @Test
    fun asksBeforeAPageGetsTheLocation() = PageServer().use { server ->
        server.servePage("/location", "Location", body = """
            <script>
                setTimeout(() => navigator.geolocation.getCurrentPosition(() => report("location", "given"), error => report("location", error.code)), 1000);
            </script>
        """)
        browse(server.url("/location")) {
            assertTrue("The app didn't ask", pressButton(string(R.string.block), timeoutSeconds = 40))
            // PERMISSION_DENIED
            server.waitForReport("location", "1")
        }
    }

    @Test
    fun blocksWhatTheFilterRulesSay() = PageServer().use { server ->
        server.serve("/advert.js", "text/javascript", ByteArray(0))
        // Loads the script over and over, as the rules apply a moment after they're set.
        server.servePage("/blocker", "Blocker", head = """
            <script>
                function load() {
                    const script = document.createElement("script");
                    script.src = "/advert.js";
                    script.onload = () => { report("script", "loaded"); setTimeout(load, 500); };
                    script.onerror = () => report("script", "blocked");
                    document.head.append(script);
                }
                load();
            </script>
        """)
        browse(server.url("/blocker")) { scenario ->
            server.waitForReport("script", "loaded")
            try {
                scenario.onActivity {
                    it.engineSettings.setCustomFilters("/advert.js")
                    // Not setContentBlockingEnabled(), which downloads filter lists.
                    it.engineSettings.set("contentBlockers.enabled", true)
                }
                server.waitForReport("script", "blocked")
            } finally {
                scenario.onActivity {
                    it.engineSettings.set("contentBlockers.enabled", false)
                    it.engineSettings.setCustomFilters("")
                }
            }
        }
    }

    @Test
    fun hidesTheScrollbarAtRestUnlessAsked() = PageServer().use { server ->
        server.servePage("/long", "Long", color = "rgb(200, 30, 30)", body = "<div style='height: 1000vh'></div>")
        browse(server.url("/long")) { scenario ->
            server.waitForReport("shown", "/long")
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
            assertTrue("The scrollbar shows at rest", waitUntil { !showsScrollbar(scenario) })
            try {
                scenario.onActivity { it.engineSettings.set("appearance.alwaysShowScrollbars", true) }
                assertTrue("The scrollbar doesn't show", waitUntil { showsScrollbar(scenario) })
            } finally {
                scenario.onActivity { it.engineSettings.set("appearance.alwaysShowScrollbars", false) }
            }
            assertTrue("The scrollbar still shows", waitUntil { !showsScrollbar(scenario) })
        }
    }

    /** Whether something other than the red page shows at its right edge, near the top, where its scrollbar starts. */
    private fun showsScrollbar(scenario: ActivityScenario<LadybirdActivity>): Boolean {
        val area = pageArea(scenario)
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return false
        try {
            val y = area.top + area.height() * 3 / 100
            return (area.right - area.width() / 25 until area.right).any { Color.red(screenshot.getPixel(it, y)) < 180 }
        } finally {
            screenshot.recycle()
        }
    }

    /** Twice, as the site's own downloads after the first need the user's permission, and the user's don't. */
    @Test
    fun downloadsALinkWithThePagesCookies() = PageServer().use { server ->
        server.serveWithCookie("/only-for-members.bin", "application/octet-stream", "member=yes", "All of the file".toByteArray())
        server.servePage("/members", "Members", body = """
            <script>document.cookie = "member=yes";</script>
            <a href="/only-for-members.bin" style="display: block; height: 100vh; background: rgb(200, 230, 200)"></a>
        """)
        val context = instrumentation.targetContext
        fun files() = Downloads(context).entries.filter { it.fileName.startsWith("only-for-members") }
        try {
            browse(server.url("/members")) { scenario ->
                waitForPageColor(scenario, Color.rgb(200, 230, 200))
                for (count in 1..2) {
                    touchPage(scenario, milliseconds = 1500)
                    assertTrue("There's no button to download the link", pressButton(string(R.string.ctx_download_link), timeoutSeconds = 20))
                    assertTrue("Only ${files().size} of $count files were downloaded", waitUntil(timeoutSeconds = 30) { files().size == count })
                    waitForPageColor(scenario, Color.rgb(200, 230, 200))
                }
            }
            for (file in files())
                assertEquals("All of the file", context.contentResolver.openInputStream(Uri.parse(file.contentUri))!!.use { it.reader().readText() })
        } finally {
            files().forEach { context.contentResolver.delete(Uri.parse(it.contentUri), null, null) }
        }
    }

    @Test
    fun goesOnDownloadingOutOfSight() = PageServer().use { server ->
        val body = ByteArray(400_000) { (it % 251).toByte() }
        server.serveSlowly("/slow.bin", seconds = 20, body)
        server.servePage("/slow", "Slow", body = """
            <a href="/slow.bin" style="display: block; height: 100vh; background: rgb(200, 230, 200)"></a>
        """)
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        fun titles() = manager.activeNotifications.map { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
        fun file() = Downloads(context).entries.find { it.fileName.startsWith("slow") }
        try {
            browse(server.url("/slow")) { scenario ->
                waitForPageColor(scenario, Color.rgb(200, 230, 200))
                touchPage(scenario, milliseconds = 1500)
                assertTrue("There's no button to download the link", pressButton(string(R.string.ctx_download_link), timeoutSeconds = 20))
                assertTrue("The service doesn't run", waitUntil { DownloadService.isRunning })
                assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
                // Android shows the notification of a short service only after 10 seconds.
                assertTrue("No notification shows the download, but ${titles()}", waitUntil { string(R.string.downloading_file).format("slow.bin") in titles() })
                assertTrue("The file wasn't downloaded", waitUntil(timeoutSeconds = 60) { file() != null })
                assertTrue("No notification tells that it's done, but ${titles()}", waitUntil { string(R.string.download_done).format("slow.bin") in titles() })
                assertTrue("The service goes on", waitUntil { !DownloadService.isRunning })
            }
            assertArrayEquals(body, context.contentResolver.openInputStream(Uri.parse(file()!!.contentUri))!!.use { it.readBytes() })
        } finally {
            manager.cancelAll()
            file()?.let { context.contentResolver.delete(Uri.parse(it.contentUri), null, null) }
        }
    }

    private fun string(id: Int) = instrumentation.targetContext.getString(id)

    /** Waits for a dialog that says [message], and presses its button [text]. */
    private fun pressButtonUnder(message: String, text: String) {
        assertTrue("There's no dialog that says '$message'", waitUntil(timeoutSeconds = 40) { isOnScreen(message) })
        assertTrue("There's no button '$text' to press", pressButton(text, timeoutSeconds = 10))
    }

    @Test
    fun switchesBetweenLightAndDark() = PageServer().use { server ->
        server.servePage("/theme", "Theme", head = """
            <style>
                html, body { background: rgb(240, 240, 200); }
                @media (prefers-color-scheme: dark) { html, body { background: rgb(20, 20, 60); } }
            </style>
            <script>
                const dark = matchMedia("(prefers-color-scheme: dark)");
                dark.addEventListener("change", () => report("theme", dark.matches ? "dark" : "light"));
            </script>
        """)
        browse(server.url("/theme")) { scenario ->
            server.waitForReport("shown", "/theme")
            chooseTheme(R.string.theme_dark)
            server.waitForReport("theme", "dark")
            waitForPageColor(scenario, Color.rgb(20, 20, 60))
            assertEquals(Configuration.UI_MODE_NIGHT_YES, nightModeOf(scenario))

            chooseTheme(R.string.theme_light)
            server.waitForReport("theme", "light")
            waitForPageColor(scenario, Color.rgb(240, 240, 200))
            assertEquals(Configuration.UI_MODE_NIGHT_NO, nightModeOf(scenario))
        }
    }

    private fun chooseTheme(theme: Int) {
        val context = instrumentation.targetContext
        onView(withId(R.id.menu_button)).perform(click())
        onView(withText(R.string.settings)).inRoot(isPlatformPopup()).perform(scrollTo(), click())
        onView(withId(R.id.list_recycler)).inRoot(isDialog())
            .perform(RecyclerViewActions.actionOnItem<RecyclerView.ViewHolder>(hasDescendant(withText(context.getString(R.string.theme))), click()))
        onView(withText(theme)).inRoot(isDialog()).perform(click())
        // The app opens the settings again in the new colors, which can be just after the old ones took the press.
        assertTrue("The settings stay open", waitUntil {
            onView(withId(R.id.list_back)).inRoot(isDialog()).perform(click())
            Thread.sleep(1000)
            instrumentation.waitForIdleSync()
            !isOnScreen(context.getString(R.string.settings))
        })
    }

    private fun nightModeOf(scenario: ActivityScenario<LadybirdActivity>): Int {
        var mode = 0
        scenario.onActivity { mode = it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
        return mode
    }

    @Test
    fun playsAVideo() = PageServer().use { server ->
        // A video of upstream's own tests, Tests/LibWeb/Assets/solid-blue-160x120.webm.
        server.serve("/video.webm", "video/webm", instrumentation.context.assets.open("solid-blue-160x120.webm").use { it.readBytes() })
        server.servePage("/video", "Video", color = "white", body = """
            <video muted loop playsinline style="display: block; width: 100%; height: 100%; object-fit: fill"></video>
            <script>
                const video = document.querySelector("video");
                video.addEventListener("error", () => report("video", "error " + video.error.code + ": " + video.error.message));
                video.addEventListener("timeupdate", () => { if (video.currentTime > 0) report("video", "plays"); });
                video.src = "/video.webm";
                video.play().catch(error => report("video", "didn't start: " + error));
            </script>
        """)
        browse(server.url("/video")) { scenario ->
            server.waitForReport("video", "plays")
            waitForPageColor(scenario, Color.rgb(28, 88, 214), tolerance = 24)
        }
    }

    /** Android's own decoder shows the picture where the phone has one, as the app has none for H.264. */
    @Test
    fun playsAnMp4WithSound() = PageServer().use { server ->
        server.serve("/video.mp4", "video/mp4", instrumentation.context.assets.open(MP4_VIDEO).use { it.readBytes() })
        server.servePage("/video", "MP4", body = """
            <video playsinline src="/video.mp4" style="display: block; width: 100%; height: 100%"></video>
            <script>
                const video = document.querySelector("video");
                video.addEventListener("error", () => report("video", "error " + video.error.code + ": " + video.error.message));
                video.addEventListener("canplay", () => report("video", "ready"), { once: true });
                // A picture that was decoded has more than one color, unlike the black of one that wasn't.
                function hasPicture() {
                    const canvas = document.createElement("canvas");
                    canvas.width = canvas.height = 32;
                    const context = canvas.getContext("2d");
                    context.drawImage(video, 0, 0, 32, 32);
                    const { data } = context.getImageData(0, 0, 32, 32);
                    return data.some((value, i) => i % 4 !== 3 && Math.abs(value - data[i % 4]) > 32);
                }
                onclick = () => {
                    video.play().catch(error => report("video", "didn't start: " + error));
                    const timer = setInterval(() => {
                        if (video.currentTime < 1 || !hasPicture())
                            return;
                        clearInterval(timer);
                        report("video", "shows " + video.videoWidth + "x" + video.videoHeight);
                    }, 250);
                };
            </script>
        """)
        browse(server.url("/video")) { scenario ->
            server.waitForReport("video", "ready")
            touchPage(scenario)
            server.waitForReport("video", "shows 320x240")
        }
    }

    /**
     * A video in full screen goes on in a small window when the user leaves the app. Players such as YouTube's stop when
     * their page gets small, or much smaller than the screen, so the page must see neither. The toolbar stays away, also
     * when the page leaves full screen there.
     */
    @Test
    fun playsAVideoInASmallWindow() = PageServer().use { server ->
        assumeTrue(instrumentation.targetContext.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        // Six seconds of a blue picture and a tone. The engine only tells the app of media with sound that lasts five or more.
        server.serve("/tone.webm", "video/webm", instrumentation.context.assets.open("tone-160x90.webm").use { it.readBytes() })
        server.servePage("/video", "Small window", color = "black", body = """
            <video loop src="/tone.webm" style="display: block; width: 100%; height: 100%"></video>
            <script>
                const video = document.querySelector("video");
                let last = "";
                function reportOnce(value) {
                    if (value !== last)
                        report("video", last = value);
                }
                video.addEventListener("canplay", () => reportOnce("ready"), { once: true });
                function onItsSide(state) {
                    if (!last.endsWith("on its side"))
                        setTimeout(() => document.exitFullscreen(), 2000);
                    reportOnce(state + ", on its side");
                }
                onclick = async () => {
                    try {
                        await video.play();
                        await video.requestFullscreen();
                    } catch (error) {
                        reportOnce("didn't start: " + error);
                        return;
                    }
                    let smallest = innerWidth;
                    addEventListener("resize", () => smallest = Math.min(smallest, innerWidth, outerWidth));
                    const upright = innerWidth;
                    const longSide = Math.max(screen.width, screen.height);
                    setInterval(() => {
                        const state = video.paused ? "paused" : document.fullscreenElement ? "full screen" : "in the page";
                        const near = (a, b) => Math.abs(a - b) <= 2;
                        if (near(innerWidth, upright))
                            reportOnce(state + ", upright");
                        else if (near(innerWidth, longSide) && near(outerWidth, screen.width) && near(outerHeight, screen.height) && smallest >= upright - 2)
                            onItsSide(state);
                        else
                            reportOnce(`${"$"}{state}, ${"$"}{innerWidth}x${"$"}{innerHeight} in ${"$"}{outerWidth}x${"$"}{outerHeight} of ${"$"}{screen.width}x${"$"}{screen.height}, once ${"$"}{smallest} wide`);
                    }, 250);
                };
            </script>
        """)
        browse(server.url("/video")) { scenario ->
            server.waitForReport("video", "ready")
            touchPage(scenario)
            server.waitForReport("video", "full screen, upright")
            assertTrue("The app doesn't know that the video plays", waitUntil { MediaPlayback.shared?.state?.playing == true })

            assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            server.waitForReport("video", "full screen, on its side")
            assertToolbarIsShown(scenario, false)

            // The page leaves full screen by itself.
            server.waitForReport("video", "in the page, on its side")
            assertToolbarIsShown(scenario, false)

            instrumentation.targetContext.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(instrumentation.targetContext, LadybirdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue("The toolbar didn't come back", waitUntil { toolbarIsShown(scenario) })
        }
    }

    private fun assertToolbarIsShown(scenario: ActivityScenario<LadybirdActivity>, shown: Boolean) =
        assertEquals("Whether the toolbar is shown", shown, toolbarIsShown(scenario))

    private fun toolbarIsShown(scenario: ActivityScenario<LadybirdActivity>): Boolean {
        var shown = false
        scenario.onActivity { shown = it.findViewById<View>(R.id.toolbar_container).visibility == View.VISIBLE }
        return shown
    }

    /**
     * The emulator's OpenGL ES isn't enough for the engine (OpenGLContext.cpp), so there the page learns that it gets no
     * WebGL, and has to go on without it. Where there is WebGL, such as on a phone, it has to draw.
     */
    @Test
    fun showsAPageWithWebGL() = PageServer().use { server ->
        server.servePage("/webgl", "WebGL", color = "rgb(230, 200, 40)", body = """
            <canvas width="64" height="64" style="display: block; width: 100%; height: 100%"></canvas>
            <script>
                function draw() {
                    const gl = document.querySelector("canvas").getContext("webgl", { antialias: false });
                    if (!gl) {
                        document.querySelector("canvas").remove();
                        return "no context";
                    }
                    const program = gl.createProgram();
                    for (const [type, source] of [
                        [gl.VERTEX_SHADER, "attribute vec2 p; void main() { gl_Position = vec4(p, 0.0, 1.0); }"],
                        [gl.FRAGMENT_SHADER, "precision mediump float; uniform vec4 c; void main() { gl_FragColor = c; }"],
                    ]) {
                        const shader = gl.createShader(type);
                        gl.shaderSource(shader, source);
                        gl.compileShader(shader);
                        if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS))
                            return "shader: " + gl.getShaderInfoLog(shader);
                        gl.attachShader(program, shader);
                    }
                    gl.linkProgram(program);
                    if (!gl.getProgramParameter(program, gl.LINK_STATUS))
                        return "program: " + gl.getProgramInfoLog(program);
                    gl.useProgram(program);
                    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
                    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
                    const position = gl.getAttribLocation(program, "p");
                    gl.enableVertexAttribArray(position);
                    gl.vertexAttribPointer(position, 2, gl.FLOAT, false, 0, 0);
                    gl.uniform4f(gl.getUniformLocation(program, "c"), 0.0, 0.6, 0.2, 1.0);
                    gl.drawArrays(gl.TRIANGLES, 0, 3);
                    const pixel = new Uint8Array(4);
                    gl.readPixels(32, 32, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, pixel);
                    return pixel.join();
                }
                report("webgl", draw());
            </script>
        """)
        browse(server.url("/webgl")) { scenario ->
            val result = server.nextReport("webgl")
            if (result == "no context") {
                Log.w("BrowsingTest", "There's no WebGL here, so only the page without it was tested")
                waitForPageColor(scenario, Color.rgb(230, 200, 40))
            } else {
                assertEquals("0,153,51,255", result)
                waitForPageColor(scenario, Color.rgb(0, 153, 51))
            }
        }
    }

    private companion object {
        /** One of the colors that the color picker offers, by the name that a screen reader gets. */
        const val SWATCH = "#4caf50"
    }
}
