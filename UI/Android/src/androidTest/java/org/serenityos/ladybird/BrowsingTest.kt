package org.serenityos.ladybird

import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Color
import android.util.Log
import android.view.inputmethod.EditorInfo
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
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
            onView(withId(R.id.url_field)).perform(replaceText(server.url("/second")), pressImeActionButton())
            server.waitForReport("shown", "/second")
            waitForTabCount(scenario, 2)
            waitForPageColor(scenario, Color.rgb(30, 30, 200))

            onView(withId(R.id.tab_switcher_button)).perform(click())
            onView(allOf(withId(R.id.card_title), withText("First page"))).check(matches(isDisplayed()))
            onView(allOf(withId(R.id.card_close), hasSibling(withText("Second page")))).perform(click())
            onView(allOf(withId(R.id.card_title), withText("Second page"))).check(doesNotExist())
            onView(allOf(withId(R.id.card_title), withText("First page"))).perform(click())
            waitForTabCount(scenario, 1)
            waitForPageColor(scenario, Color.rgb(200, 30, 30))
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

    @Test
    fun selectsAndCopiesText() = PageServer().use { server ->
        server.servePage("/text", "Text", color = "rgb(250, 240, 200)", body = """
            <p style="margin: 0; font-size: 18vw; line-height: 100vh; text-align: center">Vedalia</p>
        """)
        browse(server.url("/text")) { scenario ->
            waitForPageColor(scenario, Color.rgb(250, 240, 200))
            val copy = instrumentation.targetContext.getString(android.R.string.copy)
            // The selection is lost when the GPU process restarts, as it does on Android 11 (see run-emulator-tests.sh).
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
        onView(withId(R.id.list_back)).inRoot(isDialog()).perform(click())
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
}
