package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.text.InputType
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserKeyboardSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Before fun enableKeyboard() {
        context.getSharedPreferences("phormi_keyboard", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("phormi_keyboard_pending", Context.MODE_PRIVATE).edit().clear().commit()
        device.executeShellCommand("ime enable com.uong.phormi/.PhormiKeyboardServiceV2")
        device.executeShellCommand("ime set com.uong.phormi/.PhormiKeyboardServiceV2")
    }
    private fun editor(type: Int): ActivityScenario<KeyboardTestActivity> = ActivityScenario.launch(
        Intent(context, KeyboardTestActivity::class.java).putExtra("input_type", type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /**
     * Wait for a control, then tap it, retrying a node that went stale.
     *
     * Every tap in this suite goes through here. `device.findObject` answers for the frame on
     * screen right now, and both the IME and the overview replace their accessibility nodes a
     * frame later - so a bare find-and-click reports a crash in the app when all that happened
     * is that the control had not been laid out yet. That is exactly how
     * `TabOverviewSmokeTest` failed on a green build.
     */
    private fun clickSelector(selector: BySelector, what: String) {
        repeat(3) {
            device.waitForIdle()
            val target = device.wait(Until.findObject(selector), 8000) ?: return@repeat
            try {
                target.click()
                return
            } catch (_: StaleObjectException) {
                // The IME may replace its accessibility nodes while its suggestion strip updates.
                device.waitForIdle()
            }
        }
        fail("Could not click $what: it never appeared")
    }

    private fun clickFreshDescription(description: String) =
        clickSelector(By.desc(description), "the refreshed target described '$description'")

    private fun clickDescription(description: String) =
        clickSelector(By.desc(description), "the key described '$description'")

    private fun clickText(label: String) =
        clickSelector(By.text(label), "the control labelled '$label'")

    private fun clickResource(resourceName: String, inPackage: String = context.packageName) =
        clickSelector(By.res(inPackage, resourceName), "the '$resourceName' control")

    @Test fun phoneAndDateEditorsHaveBackspaceAndDone() {
        for (type in listOf(InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) {
            editor(type).use { scenario ->
                val reachable = device.wait(Until.hasObject(By.desc("Backspace")), 10000)
                if (!reachable) {
                    var state = ""
                    InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        val service = PhormiKeyboardServiceV2.activeInstance()
                        state = "type=$type shown=${service?.isInputViewShown} editor=${service?.currentInputEditorInfo?.inputType}"
                    }
                    val controls = device.findObjects(By.clazz("android.widget.Button")).takeLast(20).joinToString { "${it.text}/${it.contentDescription}/${it.visibleBounds}" }
                    fail("Backspace must be reachable: $state; controls=$controls")
                }
                assertTrue("Done must be reachable", device.wait(Until.hasObject(By.text("Done")), 2000))
                clickText("1")
                clickDescription("Backspace")
                scenario.onActivity { assertEquals("", it.editor.text.toString()) }
            }
        }
    }
    @Test fun backspaceDeletesWholeEmojiCluster() {
        editor(InputType.TYPE_CLASS_TEXT).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("Backspace")), 7000))
            scenario.onActivity { it.editor.setText("A👍🏽"); it.editor.setSelection(it.editor.length()) }
            clickFreshDescription("Backspace")
            scenario.onActivity { assertEquals("A", it.editor.text.toString()) }
        }
    }
    @Test fun imageClipboardNeverPastesItsLabel() {
        context.getSharedPreferences("phormi_keyboard_clipboard", Context.MODE_PRIVATE).edit().clear().commit()
        PhormiKeyboardClipboardStore.recordUri(context, android.net.Uri.parse("content://com.uong.phormi.fileprovider/test.png"), "image/png", "Image fixture")
        editor(InputType.TYPE_CLASS_TEXT).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.text("📋")), 7000))
            clickText("📋")
            assertTrue(device.wait(Until.hasObject(By.text("Image fixture")), 3000))
            clickText("Image fixture")
            scenario.onActivity { assertEquals("", it.editor.text.toString()) }
        }
    }
    @Test fun continuousGlideProducesAComposingWordAndBackspaceUndoesIt() {
        editor(InputType.TYPE_CLASS_TEXT).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("Backspace")), 7000))
            val points = "helo".map { letter ->
                val key = device.wait(Until.findObject(
                    By.desc(java.util.regex.Pattern.compile(letter.toString(), java.util.regex.Pattern.CASE_INSENSITIVE))
                ), 8000)
                assertNotNull("Letter $letter is visible", key)
                val bounds = key.visibleBounds
                android.graphics.Point(bounds.centerX(), bounds.centerY())
            }.toTypedArray()
            assertTrue(device.swipe(points, 12))
            val recognized = device.wait(Until.hasObject(By.desc("Glide candidate hello")), 10000)
            if (!recognized) {
                var text = ""
                scenario.onActivity { text = it.editor.text.toString() }
                val choices = device.findObjects(By.clazz("android.widget.Button")).take(6).joinToString { it.contentDescription.orEmpty() }
                fail("Glide expected hello; editor=$text; candidates=$choices")
            }
            scenario.onActivity { assertEquals("hello", it.editor.text.toString()) }
            clickDescription("Backspace")
            scenario.onActivity { assertEquals("", it.editor.text.toString()) }
        }
    }
    @Test fun koreanKeysComposeSyllablesAndBackspaceReversesOneJamo() {
        PhormiKeyboardPreferences.setLanguage(context, "ko")
        editor(InputType.TYPE_CLASS_TEXT).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("ㅎ")), 7000))
            for (letter in "ㅎㅏㄴㄱㅡㄹ") clickDescription(letter.toString())
            scenario.onActivity { assertEquals("한글", it.editor.text.toString()) }
            clickDescription("Backspace")
            scenario.onActivity { assertEquals("한그", it.editor.text.toString()) }
            clickDescription("Backspace")
            scenario.onActivity { assertEquals("한ㄱ", it.editor.text.toString()) }
            // Moving the cursor ends composition: typing must not replace the previous word.
            scenario.onActivity { it.editor.setSelection(0) }
            device.waitForIdle()
            clickDescription("ㅁ")
            scenario.onActivity { assertEquals("ㅁ한ㄱ", it.editor.text.toString()) }
        }
    }
    @Test fun keyboardSettingsOpensWithCompatibleTheme() {
        ActivityScenario.launch(PhormiKeyboardSettingsActivity::class.java).use {
            assertTrue(device.wait(Until.hasObject(By.text("Phormi Keyboard")), 7000))
        }
    }
    @Test fun pinnedClipboardSurvivesExpiry() {
        val old = System.currentTimeMillis() - 2 * 24 * 60 * 60_000L
        context.getSharedPreferences("phormi_keyboard_clipboard", Context.MODE_PRIVATE).edit().putString("items_v3",
            """[{"text":"Keep me","pinned":true,"createdAt":$old},{"text":"Expire me","pinned":false,"createdAt":$old}]""").commit()
        assertEquals(listOf("Keep me"), PhormiKeyboardClipboardStore.list(context).map { it.text })
    }
    @Test fun bulkTabSelectionClosesInPlace() {
        context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE).edit().clear()
            .putString("tab_urls", "[\"about:blank\",\"about:blank\"]")
            .putString("tab_titles", "[\"First\",\"Second\"]")
            .putString("tab_ids", "[11,12]").putString("tab_view_mode", "vertical").commit()
        ActivityScenario.launchActivityForResult<TabsOverviewActivity>(Intent(context, TabsOverviewActivity::class.java)).use { scenario ->
            // Waiting for each control before tapping it: the bar that entering selection
            // mode produces arrives in a later frame, and a bare findObject answers for the
            // frame on screen right now. TabOverviewSmokeTest flaked on exactly this.
            clickResource("btn_select_tabs")
            clickResource("btn_select_all_tabs")
            assertTrue(device.wait(Until.hasObject(By.text("Close (2)")), 3000))
            clickResource("btn_close_selected")
            clickResource("button1", "android")
            scenario.onActivity { assertFalse("Bulk close must stay in the overview", it.isFinishing) }
            val ids = org.json.JSONArray(context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)
                .getString("tab_ids", "[]"))
            assertEquals(1, ids.length())
            assertFalse(ids.getInt(0) in listOf(11, 12))
        }
    }
    @Test fun tabGroupingControlIsActuallyAttached() {
        context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE).edit()
            .putString("tab_urls", "[\"https://example.com\"]").putString("tab_titles", "[\"Fixture tab\"]")
            .putString("tab_ids", "[1]").putString("tab_view_mode", "vertical").commit()
        ActivityScenario.launch(TabsOverviewActivity::class.java).use {
            val group = device.wait(Until.findObject(By.desc("Group Fixture tab")), 8000)
            assertNotNull("the group control was never laid out", group)
            assertTrue(group!!.visibleBounds.height() > 0)
            val open = device.wait(Until.findObject(By.desc("Open Fixture tab")), 8000)
            assertNotNull("the open control was never laid out", open)
            assertTrue(open!!.visibleBounds.height() > 0)
        }
    }
}
