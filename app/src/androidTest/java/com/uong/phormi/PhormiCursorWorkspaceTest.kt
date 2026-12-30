package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.MotionEvent
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhormiCursorWorkspaceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun enableKeyboard() {
        context.getSharedPreferences("phormi_keyboard", Context.MODE_PRIVATE).edit().clear().commit()
        device.executeShellCommand("ime enable com.uong.phormi/.PhormiKeyboardServiceV2")
        device.executeShellCommand("ime set com.uong.phormi/.PhormiKeyboardServiceV2")
    }

    private fun click(description: String) {
        val button = device.wait(Until.findObject(By.desc(description)), 8000)
        assertNotNull("Missing $description", button)
        button!!.click()
        device.waitForIdle()
    }

    @Test fun cursorPanelNavigatesSelectsAndCopiesWithoutChangingTheTypingKeyboard() {
        val intent = Intent(context, KeyboardTestActivity::class.java)
            .putExtra("input_type", InputType.TYPE_CLASS_TEXT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<KeyboardTestActivity>(intent).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("Cursor controls")), 8000))
            scenario.onActivity { it.editor.setText("hello world"); it.editor.setSelection(5) }
            click("Cursor controls")
            assertTrue(device.wait(Until.hasObject(By.desc("Text cursor controls")), 3000))
            click("Move left")
            scenario.onActivity { assertEquals("caret after left", 4, it.editor.selectionStart); assertEquals("caret end after left", 4, it.editor.selectionEnd) }
            click("Toggle text selection")
            click("Move left")
            scenario.onActivity {
                assertEquals("selection start", 3, minOf(it.editor.selectionStart, it.editor.selectionEnd))
                assertEquals("selection end", 4, maxOf(it.editor.selectionStart, it.editor.selectionEnd))
            }
            click("Copy")
            scenario.onActivity { it.editor.setSelection(it.editor.length()) }
            click("Paste")
            scenario.onActivity { assertEquals("hello worldl", it.editor.text.toString()) }
            click("Toggle text selection")
            scenario.onActivity { it.editor.setText("hello world"); it.editor.setSelection(11) }
            click("Toggle word movement")
            click("Move left")
            scenario.onActivity { assertEquals("word-left", 6, it.editor.selectionStart) }
            click("Toggle text selection")
            click("Move left")
            scenario.onActivity {
                assertEquals("word selection start", 0, minOf(it.editor.selectionStart, it.editor.selectionEnd))
                assertEquals("word selection end", 6, maxOf(it.editor.selectionStart, it.editor.selectionEnd))
            }
            click("Back to keyboard")
            assertTrue(device.wait(Until.hasObject(By.desc("Space")), 3000))
        }
    }

    @Test fun dockedKeyboardKeepsTheSpaceKeyVisibleWithoutAnExtraCursorRow() {
        ActivityScenario.launch(KeyboardTestActivity::class.java).use {
            val space = device.wait(Until.findObject(By.desc("Space")), 8000)
            assertNotNull("Space key must be visible", space)
            device.waitForIdle()
            var bottom = 0
            var visibleBottom = 0
            var stripHeight = -1
            var density = 1f
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val service = PhormiKeyboardServiceV2.activeInstance()!!
                val decor = service.window.window!!.decorView
                val location = IntArray(2)
                decor.getLocationOnScreen(location)
                bottom = location[1] + decor.height
                val frame = android.graphics.Rect()
                decor.getWindowVisibleDisplayFrame(frame)
                visibleBottom = frame.bottom
                density = service.resources.displayMetrics.density
                val field = PhormiKeyboardServiceV2::class.java.getDeclaredField("dockedStripView")
                field.isAccessible = true
                stripHeight = (field.get(service) as android.view.View).height
            }
            val bounds = space!!.visibleBounds
            assertTrue("Space key must have a usable size: $bounds", bounds.width() > 0 && bounds.height() > 0)
            assertTrue("The bottom row must fit in the keyboard window", bounds.bottom <= bottom)
            if (visibleBottom > 0) {
                assertTrue("The bottom row must not be hidden by the system navigation area",
                    bounds.bottom <= visibleBottom + (2 * density).toInt())
            }
            assertTrue("Bottom inset must not be a cursor control row: $stripHeight",
                stripHeight >= 0 && stripHeight <= (120 * density + 1).toInt())
        }
    }

    @Test fun pointerIsConfinedToActiveViewAndCancelsAnInterruptedDrag() {
        class RecordingView(context: Context) : WebView(context) {
            val events = mutableListOf<Int>()
            var lastX = 0f
            var lastY = 0f
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                events += event.actionMasked; lastX = event.x; lastY = event.y; return true
            }
        }
        ActivityScenario.launch(KeyboardTestActivity::class.java).use { scenario ->
            lateinit var first: RecordingView
            lateinit var second: RecordingView
            lateinit var pointer: PhormiBrowserPointer
            var active: WebView? = null
            scenario.onActivity { activity ->
                first = RecordingView(activity); second = RecordingView(activity)
                activity.setContentView(FrameLayout(activity).apply { addView(first, FrameLayout.LayoutParams(-1, -1)) })
                active = first
                pointer = PhormiBrowserPointer { active }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                assertTrue(pointer.show())
                assertTrue(pointer.click())
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), first.events.takeLast(2))
                assertTrue(pointer.move(10000f, 10000f))
                first.layout(first.left, first.top, first.left + first.width / 2, first.top + first.height / 2)
                assertTrue(pointer.click())
                assertTrue("resized page clips pointer X", first.lastX < first.width)
                assertTrue("resized page clips pointer Y", first.lastY < first.height)
                assertTrue(pointer.beginDrag())
                assertTrue(pointer.move(30f, 10f))
                active = second
                assertFalse(pointer.move(10f, 0f))
                assertEquals(MotionEvent.ACTION_CANCEL, first.events.last())
                assertTrue(second.events.isEmpty())
                pointer.hide(); first.destroy(); second.destroy()
            }
        }
    }
    @Test fun pointerClickActivatesARealWebPageButton() {
        val loaded = java.util.concurrent.CountDownLatch(1)
        val clicked = java.util.concurrent.CountDownLatch(1)
        lateinit var pointer: PhormiBrowserPointer
        lateinit var web: WebView
        ActivityScenario.launch(KeyboardTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                web = WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) { loaded.countDown() }
                    }
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (title == "pointer clicked") clicked.countDown()
                        }
                    }
                }
                activity.setContentView(FrameLayout(activity).apply { addView(web, FrameLayout.LayoutParams(-1, -1)) })
                pointer = PhormiBrowserPointer { web }
                web.loadDataWithBaseURL("https://example.test/", """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="margin:0"><button style="width:100vw;height:100vh" onclick="document.title='pointer clicked'">Click</button></body></html>""", "text/html", "UTF-8", null)
            }
            assertTrue("page loaded", loaded.await(15, java.util.concurrent.TimeUnit.SECONDS))
            scenario.onActivity { assertTrue(pointer.show()); assertTrue(pointer.click()) }
            assertTrue("touch reaches the web page", clicked.await(8, java.util.concurrent.TimeUnit.SECONDS))
            scenario.onActivity { pointer.hide(); web.destroy() }
        }
    }

    @Test fun pointerScrollMovesARealWebPage() {
        val loaded = java.util.concurrent.CountDownLatch(1)
        val checked = java.util.concurrent.CountDownLatch(1)
        var scroll = 0
        lateinit var pointer: PhormiBrowserPointer
        lateinit var web: WebView
        ActivityScenario.launch(KeyboardTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                web = WebView(activity).apply {
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) { loaded.countDown() }
                    }
                }
                activity.setContentView(FrameLayout(activity).apply { addView(web, FrameLayout.LayoutParams(-1, -1)) })
                pointer = PhormiBrowserPointer { web }
                web.loadDataWithBaseURL("https://example.test/", "<html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='height:4000px'>Scroll fixture</body></html>", "text/html", "UTF-8", null)
            }
            assertTrue(loaded.await(15, java.util.concurrent.TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(pointer.show())
                assertTrue(pointer.scroll(250 * web.resources.displayMetrics.density))
                web.postDelayed({ scroll = web.scrollY; checked.countDown() }, 1000)
            }
            assertTrue(checked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("scroll should move the page", scroll > 0)
            scenario.onActivity { pointer.hide(); web.destroy() }
        }
    }

    @Test fun keyboardPointerControlsTheVisibleBrowserPageOnly() {
        val loaded = java.util.concurrent.CountDownLatch(1)
        val clicked = java.util.concurrent.CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val method = MainActivity::class.java.getDeclaredMethod("activeWebView").apply { isAccessible = true }
                val web = method.invoke(activity) as WebView
                activity.findViewById<android.view.View>(R.id.start_page_container).visibility = android.view.View.GONE
                activity.findViewById<android.view.View>(R.id.url_toolbar).visibility = android.view.View.VISIBLE
                web.visibility = android.view.View.VISIBLE
                web.settings.javaScriptEnabled = true
                web.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) { loaded.countDown() }
                }
                web.webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onReceivedTitle(view: WebView?, title: String?) {
                        if (title == "browser pointer clicked") clicked.countDown()
                    }
                }
                web.loadDataWithBaseURL("https://example.test/", """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="margin:0"><button style="width:100vw;height:100vh" onclick="document.title='browser pointer clicked'">Click</button></body></html>""", "text/html", "UTF-8", null)
            }
            assertTrue(loaded.await(15, java.util.concurrent.TimeUnit.SECONDS))
            scenario.onActivity { activity ->
                assertFalse("other apps cannot activate the browser pointer", PhormiBrowserPointerBridge.show("another.app"))
                val bar = activity.findViewById<android.widget.EditText>(R.id.url_bar)
                bar.requestFocus()
                (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(bar, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
            click("Cursor controls")
            click("Page pointer controls")
            click("Pointer click")
            assertTrue("keyboard controls the browser page", clicked.await(8, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test fun cursorControlsRemainReachableOnNarrowFloatingKeyboard() {
        PhormiKeyboardPreferences.setFloating(context, true)
        PhormiKeyboardPreferences.setWidthScale(context, 0.55f)
        ActivityScenario.launch(KeyboardTestActivity::class.java).use { scenario ->
            scenario.onActivity { it.editor.setText("abc"); it.editor.setSelection(2) }
            click("Cursor controls")
            click("Move left")
            scenario.onActivity { assertEquals(1, it.editor.selectionStart) }
            for (label in listOf("Toggle text selection", "Select all", "Cut", "Copy", "Paste", "Back to keyboard")) {
                assertTrue("$label remains reachable", device.wait(Until.hasObject(By.desc(label)), 3000))
            }
            click("Back to keyboard")
        }
    }

}
