package com.uong.phormi

import android.content.Context
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhormiTabCloseBehaviorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun seed() {
        PhormiSiteLockManager.clearAll(context)
        prefs.edit().clear()
            .putString("tab_urls", JSONArray(listOf("https://alpha.test/", "https://bravo.test/", "https://charlie.test/")).toString())
            .putString("tab_titles", JSONArray(listOf("alpha.test", "bravo.test", "charlie.test")).toString())
            .putString("tab_ids", JSONArray(listOf(11, 12, 13)).toString())
            .putString("tab_profiles", JSONArray(listOf("Default", "Default", "Default")).toString())
            .putInt("active_index", 1).putString("tab_view_mode", "vertical").commit()
        context.getSharedPreferences("phormi_tab_groups", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun click(selector: BySelector) {
        val target = device.wait(Until.findObject(selector), 10000)
        assertNotNull("Control never appeared: $selector", target)
        target.click()
    }

    private fun savedIds(): List<Int> = JSONArray(prefs.getString("tab_ids", "[]"))
        .let { values -> (0 until values.length()).map(values::getInt) }

    private fun activeId(): Int = savedIds().getOrElse(prefs.getInt("active_index", 0)) { -1 }

    @Test fun closingCurrentAndBackgroundTabsKeepsLiveOverviewOpen() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.tab_count).performClick() }
            assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "search_tabs")), 10000))
            // Current Bravo closes, the adjacent Charlie becomes active behind the overview.
            click(By.desc("Close bravo.test"))
            assertTrue(device.hasObject(By.res(context.packageName, "search_tabs")))
            assertEquals(listOf(11, 13), savedIds())
            assertEquals(13, activeId())
            // Closing a background tab must not switch away from Charlie either.
            click(By.desc("Close alpha.test"))
            assertTrue(device.hasObject(By.res(context.packageName, "search_tabs")))
            assertEquals(listOf(13), savedIds())
            assertEquals(13, activeId())
            // The last close leaves the user in the overview with a fresh replacement tab.
            click(By.desc("Close charlie.test"))
            assertTrue(device.hasObject(By.res(context.packageName, "search_tabs")))
            assertEquals(1, savedIds().size)
            assertFalse(savedIds().contains(13))
            click(By.desc("Close tab overview"))
            assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "btn_menu")), 10000))
            scenario.onActivity { assertEquals(1, it.tabMemoryDiagnostics().getInt("total")) }
        }
    }

    @Test fun selectingAnotherTabAfterClosingCurrentOverridesTheSuggestedNextTab() {
        // Closing the current tab must not launch a lock prompt behind the overview.
        PhormiSiteLockManager.lock(context, "charlie.test", Long.MAX_VALUE,
            PhormiSiteLockManager.SCOPE_TAB, "13")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.findViewById<View>(R.id.tab_count).performClick() }
                click(By.desc("Close bravo.test"))
                assertTrue(device.hasObject(By.res(context.packageName, "search_tabs")))
                assertEquals(13, activeId())
                assertFalse(device.hasObject(By.textContains("Unlock charlie.test")))
                click(By.desc("Open alpha.test"))
                scenario.onActivity { activity ->
                    val active = MainActivity::class.java.getDeclaredField("activeTabId").apply { isAccessible = true }
                    assertEquals("Explicit choice must beat the automatic next tab", 11, active.getInt(activity))
                }
            }
        } finally { PhormiSiteLockManager.clearAll(context) }
    }

    @Test fun closeCurrentFromBrowserMenuOpensAdjacentTab() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun closeCurrent() {
                scenario.onActivity { it.findViewById<View>(R.id.btn_menu).performClick() }
                click(By.desc("Close current tab"))
            }
            closeCurrent()
            scenario.onActivity { activity ->
                val active = MainActivity::class.java.getDeclaredField("activeTabId").apply { isAccessible = true }
                assertEquals(13, active.getInt(activity))
                assertEquals(2, activity.tabMemoryDiagnostics().getInt("total"))
            }
            closeCurrent()
            scenario.onActivity { activity ->
                val active = MainActivity::class.java.getDeclaredField("activeTabId").apply { isAccessible = true }
                assertEquals(11, active.getInt(activity))
            }
            closeCurrent()
            scenario.onActivity { assertEquals(1, it.tabMemoryDiagnostics().getInt("total")) }
        }
    }

    @Test fun filteredGroupCloseStaysInOverviewAndClosesTheWholeGroup() {
        val group = TabGroupManager(context).create("Work")!!
        TabGroupManager(context).assignTabs(group.id, listOf(11, 13))
        ActivityScenario.launch(TabsOverviewActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<android.widget.EditText>(R.id.search_tabs).setText("alpha") }
            click(By.desc("Manage group Work"))
            click(By.text("Close group tabs"))
            assertTrue("The confirmation must count hidden group members too",
                device.wait(Until.hasObject(By.text("Close 2 tabs in Work?")), 5000))
            click(By.res("android:id/button1"))
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertEquals("alpha", activity.findViewById<android.widget.EditText>(R.id.search_tabs).text.toString())
            }
            assertEquals(listOf(12), savedIds())
            assertNull(TabGroupManager(context).groupForId(group.id))
        }
    }

    @Test fun closingWithoutLiveBrowserPreservesParallelSnapshotData() {
        prefs.edit()
            .putString("tab_last_used", "[100,200,300]")
            .putString("tab_created_at", "[1,2,3]")
            .putString("tab_webview_states", "[\"first-state\",\"second-state\",\"third-state\"]")
            .putString("tab_scroll_positions", "[5,6,7]")
            .putString("tab_search_queries", "[\"first-query\",\"second-query\",\"third-query\"]")
            .commit()
        val group = TabGroupManager(context).create("Work")!!
        TabGroupManager(context).assignTabs(group.id, listOf(12, 13))
        assertTrue(PhormiTabOverviewClose.close(context, listOf(12)))
        assertEquals(listOf(11, 13), savedIds())
        assertEquals(13, activeId())
        assertEquals(listOf("first-state", "third-state"), JSONArray(prefs.getString("tab_webview_states", "[]"))
            .let { a -> (0 until a.length()).map(a::getString) })
        assertEquals(listOf(5, 7), JSONArray(prefs.getString("tab_scroll_positions", "[]"))
            .let { a -> (0 until a.length()).map(a::getInt) })
        assertEquals(listOf("first-query", "third-query"), JSONArray(prefs.getString("tab_search_queries", "[]"))
            .let { a -> (0 until a.length()).map(a::getString) })
        assertEquals(listOf(13), TabGroupManager(context).groupForId(group.id)!!.tabIds)
        assertTrue(PhormiTabOverviewClose.close(context, listOf(11, 13)))
        assertEquals(1, savedIds().size)
        assertFalse(savedIds().any { it == 11 || it == 13 })
        assertNull(TabGroupManager(context).groupForId(group.id))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { assertEquals("A fresh tab is retained after closing the last snapshot tab", 1, it.tabMemoryDiagnostics().getInt("total")) }
        }
    }
}
