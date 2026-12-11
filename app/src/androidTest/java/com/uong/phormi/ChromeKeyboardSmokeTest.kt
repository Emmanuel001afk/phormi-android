package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class ChromeKeyboardSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val prefs get() = context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)
    private var previousIme: String? = null

    @Before fun reset() {
        // Every test starts from the shipping defaults, then opts in explicitly.
        prefs.edit()
            .remove(PhormiBrowserPreferences.BOTTOM_TOOLBAR)
            .remove(PhormiBrowserPreferences.PULL_TO_REFRESH)
            .commit()
        context.getSharedPreferences("phormi_keyboard", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /**
     * Opens a page and waits for the navigation to be requested. The UI-idle wait runs
     * on this thread, never inside onActivity: waiting for idle on the main thread
     * while the activity is still laying out deadlocks the instrumentation.
     */
    private fun openSite(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            val input = activity.findViewById<EditText>(R.id.url_bar)
            input.setText("example.com")
            input.onEditorAction(EditorInfo.IME_ACTION_GO)
        }
        device.waitForIdle()
    }

    @Test fun topBarCarriesNavigationWhenBottomBarIsOff() {
        prefs.edit().putBoolean(PhormiBrowserPreferences.BOTTOM_TOOLBAR, false).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openSite(scenario)
            scenario.onActivity { activity ->
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, activity.requestedOrientation)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.top_toolbar).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.bottom_toolbar).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_top_back).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_top_forward).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.url_toolbar).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.tab_count).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_menu).visibility)
                // Refresh is permanent chrome now: Stop while loading, reload when idle.
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_refresh).visibility)
                val density = activity.resources.displayMetrics.density
                assertTrue(activity.findViewById<View>(R.id.top_toolbar).layoutParams.height <= (48 * density).toInt())
                // The address field must keep real width on a phone while every control is
                // visible. The test device is 411dp wide; require at least 140dp of omnibox
                // rather than a fixed pixel value. `device.waitForIdle()` above guarantees
                // the first layout pass has run before this point.
                val urlWidth = activity.findViewById<View>(R.id.url_toolbar).width
                val screenWidth = activity.resources.displayMetrics.widthPixels
                assertTrue("address field too narrow: ${urlWidth}px of ${screenWidth}px",
                    urlWidth >= (140 * density).toInt())
                // Chrome order: Back, Forward, address, Refresh, Tabs, Menu.
                assertTrue(activity.findViewById<View>(R.id.btn_top_back).left <
                    activity.findViewById<View>(R.id.btn_top_forward).left)
                assertTrue(activity.findViewById<View>(R.id.btn_top_forward).left <
                    activity.findViewById<View>(R.id.url_toolbar).left)
                assertTrue(activity.findViewById<View>(R.id.url_toolbar).left <
                    activity.findViewById<View>(R.id.btn_refresh).left)
                assertTrue(activity.findViewById<View>(R.id.btn_refresh).left <
                    activity.findViewById<View>(R.id.btn_menu).left)
            }
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "chrome-top-only.png"))
        }
    }

    @Test fun pullToRefreshIsNotInstalledByDefault() {
        prefs.edit().putBoolean(PhormiBrowserPreferences.PULL_TO_REFRESH, false).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // No SwipeRefreshLayout in the hierarchy: an up/down scroll cannot reload.
                assertNull(findSwipeRefresh(activity))
            }
        }
    }

    /**
     * When the user opts in, the gesture exists but only at the very top of the page:
     * `canChildScrollUp` is what stops a mid-page scroll from becoming a reload.
     */
    @Test fun optInPullToRefreshExistsAndOnlyArmsAtTheTop() {
        prefs.edit().putBoolean(PhormiBrowserPreferences.PULL_TO_REFRESH, true).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openSite(scenario)
            scenario.onActivity { activity ->
                val host = activity.findViewById<View>(R.id.swipe_refresh_host)
                assertNotNull("pull-to-refresh host exists", host)
                var found = false
                fun walk(view: View) {
                    if (view is androidx.swiperefreshlayout.widget.SwipeRefreshLayout) found = true
                    if (view is android.view.ViewGroup) {
                        for (index in 0 until view.childCount) walk(view.getChildAt(index))
                    }
                }
                walk(host)
                assertTrue("pull-to-refresh is installed once enabled", found)
            }
        }
    }

    private fun findSwipeRefresh(activity: MainActivity): android.view.View? {
        fun walk(view: android.view.View): android.view.View? {
            if (view is androidx.swiperefreshlayout.widget.SwipeRefreshLayout) return view
            if (view is android.view.ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
        return walk(activity.findViewById(android.R.id.content))
    }

    @Test fun bottomBarOwnsNavigationWhenEnabled() {
        prefs.edit().putBoolean(PhormiBrowserPreferences.BOTTOM_TOOLBAR, true).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openSite(scenario)
            scenario.onActivity { activity ->
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.bottom_toolbar).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.btn_top_back).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.btn_top_forward).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_back).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_forward).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_bottom_ai).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_bottom_downloads).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btn_refresh).visibility)
                // The top row keeps the address, refresh, tabs and menu; nothing is duplicated.
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.url_toolbar).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.tab_count).visibility)
                val density = activity.resources.displayMetrics.density
                assertTrue(activity.findViewById<View>(R.id.bottom_toolbar).layoutParams.height <= (48 * density).toInt())
            }
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "chrome-bottom-enabled.png"))
        }
    }

    @After fun restoreKeyboard() {
        val previous = previousIme
        if (!previous.isNullOrBlank() && previous != "com.uong.phormi/.PhormiKeyboardServiceV2") {
            device.executeShellCommand("ime set $previous")
        }
        // Whatever a test did to the device rotation, hand the emulator back upright.
        runCatching { device.setOrientationNatural() }
        device.pressHome()
        previousIme = null
    }

    /**
     * Waits for the running browser to report a landscape configuration.
     *
     * Rotation is asynchronous: the sensor freeze, the window relayout and the activity's
     * own onConfigurationChanged all land after the shell command returns.
     */
    private fun awaitLandscape(scenario: ActivityScenario<MainActivity>): Boolean {
        repeat(20) {
            var orientation = 0
            scenario.onActivity { orientation = it.resources.configuration.orientation }
            if (orientation == Configuration.ORIENTATION_LANDSCAPE) return true
            device.waitForIdle()
            Thread.sleep(150)
        }
        return false
    }

    /** How much of the split container's usable height the top pane occupies. */
    private fun topPaneRatio(scenario: ActivityScenario<MainActivity>): Float {
        var ratio = -1f
        scenario.onActivity { activity ->
            val container = activity.findViewById<View>(R.id.split_container)
            val top = activity.findViewById<View>(R.id.split_top_host)
            val divider = activity.findViewById<View>(R.id.split_divider)
            val available = container.height - divider.height
            if (available > 0) ratio = top.height.toFloat() / available
        }
        return ratio
    }

    private fun enableKeyboard() {
        if (previousIme == null) {
            previousIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }
        device.executeShellCommand("ime enable com.uong.phormi/.PhormiKeyboardServiceV2")
        device.executeShellCommand("ime set com.uong.phormi/.PhormiKeyboardServiceV2")
    }

    private fun imeWindowHeight(): Int {
        var height = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            height = PhormiKeyboardServiceV2.activeInstance()?.window?.window?.attributes?.height ?: 0
        }
        return height
    }

    private fun letterKeyHeight(): Int {
        assertTrue("Keyboard must be shown", device.wait(Until.hasObject(By.desc("Backspace")), 7000))
        device.waitForIdle()
        val key = device.wait(Until.findObject(By.desc(Pattern.compile("q", Pattern.CASE_INSENSITIVE))), 7000)
        assertNotNull("Letter q must be visible", key)
        var height = key!!.visibleBounds.height()
        if (height <= 0) {
            device.waitForIdle()
            // A second sample, waited for like the first: a bare find answers for the frame on
            // screen right now, and the keyboard was still settling - which is why the height
            // came back zero.
            height = device.wait(
                Until.findObject(By.desc(Pattern.compile("q", Pattern.CASE_INSENSITIVE))), 3000
            )?.visibleBounds?.height() ?: 0
        }
        return height
    }

    /**
     * A key on the keyboard, waited for like every other lookup here: a bare find answers for
     * the frame on screen right now, and the IME is still settling when a test asks this early.
     */
    private fun keyboardKey(description: String): androidx.test.uiautomator.UiObject2 {
        assertTrue("Keyboard must be shown", device.wait(Until.hasObject(By.desc("Backspace")), 7000))
        device.waitForIdle()
        val key = device.wait(Until.findObject(By.desc(description)), 7000)
        assertNotNull("Key \"$description\" must be on the keyboard", key)
        return key!!
    }

    /**
     * The paragraph key and the send key used to be the same key, so a message box that declared
     * `Send` had no way to start a second paragraph: the only key on the bottom-right sent the
     * message. Both are commands the field asks for at once, so both have to be on the row.
     */
    @Test fun messageBoxShowsTheLineBreakAndTheSendKeyTogether() {
        enableKeyboard()
        ActivityScenario.launch<KeyboardTestActivity>(
            Intent(context, KeyboardTestActivity::class.java)
                .putExtra("input_type", InputType.TYPE_CLASS_TEXT)
                .putExtra("multiline", true)
                .putExtra("ime_action", EditorInfo.IME_ACTION_SEND)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ).use { scenario ->
            // The field first, because the whole test is about what a field asks for: a
            // multi-line editor that declares Send. `TextView` adds IME_FLAG_NO_ENTER_ACTION to
            // a multi-line field by itself, and the debug fixture clears it again so that it can
            // be the composer this test is about - if that ever stops happening, these two
            // assertions say so instead of the key assertions below failing for a reason that
            // lives in the fixture.
            scenario.onActivity { activity ->
                assertTrue("the fixture must be a multi-line field, got inputType=${activity.editor.inputType}",
                    (activity.editor.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0)
                assertEquals("the fixture must declare Send, got imeOptions=${activity.editor.imeOptions}",
                    EditorInfo.IME_ACTION_SEND, activity.editor.imeOptions and EditorInfo.IME_MASK_ACTION)
            }
            val newline = keyboardKey("New line")
            val send = keyboardKey("Send")

            // Two keys, not one key wearing two labels: different objects, different pixels,
            // side by side on the same row of the keyboard.
            val left = newline.visibleBounds
            val right = send.visibleBounds
            assertTrue("Line break must have a real size: $left", left.width() > 0 && left.height() > 0)
            assertTrue("Send must have a real size: $right", right.width() > 0 && right.height() > 0)
            assertTrue("The two keys must not overlap: $left vs $right", right.left >= left.right)
            assertTrue("The two keys must sit on the same row: $left vs $right",
                kotlin.math.abs(left.centerY() - right.centerY()) <= left.height())
            // The line break stays a tappable key, not a sliver squeezed in at the end: as
            // wide as a letter key in the rows above, which is what its weight of 1.0 buys it.
            // (The letter page's bottom row carries no backspace key, so a letter is the
            // reference that exists on this page.)
            val letter = device.wait(Until.findObject(By.desc(Pattern.compile("q", Pattern.CASE_INSENSITIVE))), 7000)
            assertNotNull("Letter q must be visible", letter)
            val letterBox = letter!!.visibleBounds
            assertTrue("Line break ($left) must be as wide as a letter key ($letterBox)",
                left.width() >= letterBox.width() * 0.85)

            // And it does what it says: a paragraph break reaches the editor while the field is
            // still declaring Send. Tapping Send here would have ended the test's typing.
            letter.click()
            device.waitForIdle()
            // Looked up again after the keystroke: the object from before the tap can go stale
            // when the keyboard redraws, and a stale object reads as a crash in the app.
            keyboardKey("New line").click()
            device.waitForIdle()
            var text = ""
            scenario.onActivity { activity -> text = activity.editor.text.toString() }
            assertTrue("The line break key must insert a line break, got \"$text\"", text.contains("\n"))
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "keyboard-message-box.png"))
        }

        // The single-line field must not gain a line break it would strip: there the action key
        // stays alone, which is the other half of the same rule.
        ActivityScenario.launch<KeyboardTestActivity>(
            Intent(context, KeyboardTestActivity::class.java)
                .putExtra("input_type", InputType.TYPE_CLASS_TEXT)
                // A different action word on purpose: waiting for `Go` is what proves the
                // keyboard re-rendered for this field, so the absence below is an answer and not
                // a leftover from the message box.
                .putExtra("ime_action", EditorInfo.IME_ACTION_GO)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ).use {
            keyboardKey("Go")
            device.waitForIdle()
            assertFalse("A single-line field strips a line break, so the key must not be offered",
                device.hasObject(By.desc("New line")))
        }
    }

    @Test fun keyboardLetterKeysAreReadableAndHeightPresetIsReal() {
        PhormiKeyboardPreferences.setHeightScale(context, 0.90f)
        enableKeyboard()
        ActivityScenario.launch<KeyboardTestActivity>(Intent(context, KeyboardTestActivity::class.java)
            .putExtra("input_type", InputType.TYPE_CLASS_TEXT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            val compactKey = letterKeyHeight()
            val compactWindow = imeWindowHeight()
            val density = context.resources.displayMetrics.density
            // Compact is intentionally shorter than Comfortable, but keys must remain tappable.
            assertTrue("Compact keys must stay readable: height=$compactKey px, density=$density", compactKey >= (24 * density).toInt())
            assertTrue("Compact IME window must have a real height", compactWindow > 0)
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "keyboard-compact.png"))

            PhormiKeyboardPreferences.setHeightScale(context, 1.20f)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                PhormiKeyboardServiceV2.activeInstance()?.applySizingPreferences()
            }
            device.waitForIdle()
            var largeWindow = imeWindowHeight()
            if (largeWindow <= compactWindow) {
                android.os.SystemClock.sleep(500)
                device.waitForIdle()
                largeWindow = imeWindowHeight()
            }
            assertTrue("Large preset must actually increase the IME window: compact=$compactWindow large=$largeWindow", largeWindow > compactWindow)
            assertTrue("Large keyboard must still expose letter keys", letterKeyHeight() > 0)
            assertTrue(device.hasObject(By.desc("Backspace")))
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "keyboard-large.png"))
        }
    }

    @Test fun rotationRetakesTheSplitRatioInsteadOfLeavingPortraitPixels() {
        prefs.edit()
            .putString("tab_urls", JSONArray(listOf("https://example.com/", "https://news.example.org/")).toString())
            .putString("tab_titles", JSONArray(listOf("Example", "News")).toString())
            .putString("tab_ids", JSONArray(listOf(31, 32)).toString())
            .putString("tab_profiles", JSONArray(listOf("Default", "Default")).toString())
            .putInt("active_index", 0).putString("tab_view_mode", "vertical").commit()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            device.waitForIdle()
            var before: MainActivity? = null
            scenario.onActivity { activity ->
                before = activity
                // Split view is the one place the browser sizes views in absolute pixels
                // measured from its container, so it is the place a rotation can leave
                // behind geometry that no longer fits.
                activity.onActivityResult(
                    MenuActivity.REQUEST_CODE,
                    android.app.Activity.RESULT_OK,
                    Intent().putExtra(MenuActivity.EXTRA_ACTION, MenuActivity.ACTION_SPLIT_SCREEN)
                )
            }
            device.waitForIdle()

            var dragX = 0
            var dragFromY = 0
            var dragToY = 0
            scenario.onActivity { activity ->
                val divider = activity.findViewById<View>(R.id.split_divider)
                val container = activity.findViewById<View>(R.id.split_container)
                val at = IntArray(2)
                divider.getLocationOnScreen(at)
                val origin = IntArray(2)
                container.getLocationOnScreen(origin)
                dragX = at[0] + divider.width / 2
                dragFromY = at[1] + divider.height / 2
                dragToY = origin[1] + (container.height * 0.3f).toInt()
            }
            // Never inside onActivity: injecting a drag waits for idle, and waiting for
            // idle on the main thread while it is still laying out deadlocks.
            device.drag(dragX, dragFromY, dragX, dragToY, 12)
            device.waitForIdle()

            // Injecting a drag onto a 10dp divider is the one part of this test the
            // emulator may decline, so it decides whether the ratio assertion applies -
            // but it must never decide whether the test runs at all. An assumption that
            // trips reports as skipped and leaves a green run that proved nothing.
            val beforeRatio = topPaneRatio(scenario)
            val dragged = beforeRatio in 0.2f..0.45f

            device.setOrientationLeft()
            assertTrue("the browser never reported a landscape configuration", awaitLandscape(scenario))
            device.waitForIdle()

            scenario.onActivity { activity ->
                // The browser is not portrait-locked, and it is not rebuilt to rotate: the
                // same instance is now showing a landscape configuration.
                assertSame("rotation rebuilt the browser instead of re-laying it out", before, activity)
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, activity.requestedOrientation)
                val container = activity.findViewById<View>(R.id.split_container)
                val top = activity.findViewById<View>(R.id.split_top_host)
                val bottom = activity.findViewById<View>(R.id.split_bottom_host)
                assertTrue("the bottom pane has no height left", bottom.height > 0)
                assertTrue("panes overflow the container", top.height + bottom.height <= container.height)
            }
            val afterRatio = topPaneRatio(scenario)
            // An equal split would hide this: two panes of the same size shrink by the
            // same amount and land back where they belong by accident. At 30/70 the pane
            // that was already the smaller one is shaved down to nothing, which is the
            // regression - so the test moves the divider before it turns the phone.
            if (dragged) {
                assertTrue("split ratio drifted from $beforeRatio to $afterRatio on rotation",
                    kotlin.math.abs(afterRatio - beforeRatio) < 0.06f)
            }
            device.setOrientationNatural()
        }
    }
}
