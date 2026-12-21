package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TabOverviewSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val prefs get() = context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)

    @Before fun reset() {
        prefs.edit().clear().commit()
        context.getSharedPreferences("phormi_tab_groups", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /**
     * Hands the emulator back upright.
     *
     * Freezing the rotation is device-wide state, so a test that fails or assumes its way
     * out halfway through would otherwise leave every test after it running sideways.
     */
    @After fun restoreRotation() {
        runCatching { device.setOrientationNatural() }
    }

    private fun seedTabs() {
        prefs.edit()
            .putString("tab_urls", JSONArray(listOf("https://github.com/", "https://example.com/", "about:blank", "https://news.example.org/")).toString())
            .putString("tab_titles", JSONArray(listOf("New Tab", "Example", "New tab", "News")).toString())
            .putString("tab_ids", JSONArray(listOf(11, 12, 13, 14)).toString())
            .putString("tab_profiles", JSONArray(listOf("Default", "Default", "Default", "Default")).toString())
            .putInt("active_index", 0).putString("tab_view_mode", "vertical").commit()
        val group = TabGroupManager(context).create("Work")!!
        TabGroupManager(context).assignTab(group.id, 14)
    }

    /** Waits for the running overview to report a landscape configuration. */
    private fun awaitLandscape(scenario: ActivityScenario<TabsOverviewActivity>): Boolean {
        repeat(20) {
            var orientation = 0
            scenario.onActivity { orientation = it.resources.configuration.orientation }
            if (orientation == Configuration.ORIENTATION_LANDSCAPE) return true
            device.waitForIdle()
            Thread.sleep(150)
        }
        return false
    }

    private fun summaryOf(scenario: ActivityScenario<TabsOverviewActivity>): String {
        var text = ""
        scenario.onActivity { text = it.findViewById<TextView>(R.id.selection_summary).text.toString() }
        return text
    }

    /**
     * Wait for a control, then tap it.
     *
     * `device.findObject` answers for the frame on screen right now, and the control a tap
     * produces - a selection bar, a dialog button, the next layout's switcher - arrives in a
     * later one. Tapping without waiting makes this suite fail on timing instead of on
     * behaviour: `btn_select_all_tabs` came back null the instant entering selection mode had
     * not laid its bar out yet, and the failure read as a crash in the app. Waiting first, and
     * retrying a stale object, means a failure says the control never appeared - which is the
     * thing worth knowing.
     */
    private fun clickSelector(selector: BySelector, what: String) {
        repeat(3) {
            // Longer than any single wait this suite used to do by hand: the first control
            // after a cold launch is the slow one, and a helper that is stricter than the
            // code it replaced would trade one flake for another.
            val target = device.wait(Until.findObject(selector), 8000) ?: return@repeat
            try {
                target.click()
                return
            } catch (_: StaleObjectException) {
                device.waitForIdle()
            }
        }
        fail("Could not click $what: it never appeared")
    }

    private fun clickResource(resourceName: String, inPackage: String = context.packageName) =
        clickSelector(By.res(inPackage, resourceName), "the '$resourceName' control")

    private fun clickDescription(description: String) =
        clickSelector(By.desc(description), "the control described '$description'")

    private fun tagged(root: View, tag: String): List<View> {
        val out = mutableListOf<View>()
        if (root.tag == tag) out += root
        if (root is ViewGroup) for (i in 0 until root.childCount) out += tagged(root.getChildAt(i), tag)
        return out
    }

    @Test fun overviewHasOrderedSectionsAndRepairsStaleTitle() {
        seedTabs()
        ActivityScenario.launch(TabsOverviewActivity::class.java).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.text("Current tab")), 7000))
            assertTrue(device.hasObject(By.text("github.com")))
            assertTrue(device.hasObject(By.text("Work")))
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(R.id.tabs_vertical)
                assertEquals(listOf("current", "group:", "websites", "new"),
                    (0 until root.childCount).mapNotNull { root.getChildAt(it).tag as? String }
                        .filter { it == "current" || it.startsWith("group:") || it == "websites" || it == "new" }
                        .map { if (it.startsWith("group:")) "group:" else it })
                assertEquals(4, tagged(root, "tab-card").size)
                assertEquals("github.com", activity.findViewById<View>(R.id.tabs_vertical).let { firstCardTitle(it) })
                device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "tab-overview-list.png"))
            }
        }
    }

    private fun firstCardTitle(root: View): String {
        if (root.tag == "tab-card") return root.findViewById<TextView>(R.id.tab_card_title).text.toString()
        if (root is ViewGroup) for (i in 0 until root.childCount) {
            val found = runCatching { firstCardTitle(root.getChildAt(i)) }.getOrNull()
            if (found != null) return found
        }
        error("No tab card")
    }

    @Test fun selectAllAppliesOnlyToSearchResults() {
        seedTabs()
        ActivityScenario.launchActivityForResult<TabsOverviewActivity>(Intent(context, TabsOverviewActivity::class.java)).use { scenario ->
            val search = device.wait(Until.findObject(By.res(context.packageName, "search_tabs")), 7000)
            assertNotNull("the search field never appeared", search)
            search!!.text = "example"
            assertTrue(device.wait(Until.hasObject(By.text("2 of 4 tabs match")), 3000))
            clickResource("btn_select_tabs")
            clickResource("btn_select_all_tabs")
            assertTrue(device.wait(Until.hasObject(By.text("Close (2)")), 3000))
            clickResource("btn_close_selected")
            clickResource("button1", "android")
            scenario.onActivity { assertFalse("Bulk close must leave the overview open", it.isFinishing) }
            assertEquals(listOf(11, 13), JSONArray(prefs.getString("tab_ids", "[]")).let { a -> (0 until a.length()).map(a::getInt) })
            assertEquals("example", device.wait(Until.findObject(By.res(context.packageName, "search_tabs")), 5000).text)
        }
    }

    @Test fun gridChoicePersistsAndCardsRemainReachable() {
        seedTabs()
        ActivityScenario.launch(TabsOverviewActivity::class.java).use { scenario ->
            clickDescription("Grid layout")
            assertEquals("grid", prefs.getString("tab_view_mode", null))
            assertTrue(device.hasObject(By.desc("Group News")) || device.hasObject(By.desc("Group github.com")))
            scenario.onActivity { activity ->
                val grid = activity.findViewById<ViewGroup>(R.id.tabs_grid)
                assertEquals(4, tagged(grid, "tab-card").size)
                assertTrue(tagged(grid, "tab-card").all { it.getTag(R.id.overview_tab_card) == "tab-card:grid" })
            }
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "tab-overview-grid.png"))
            clickDescription("Horizontal card layout")
            assertEquals("horizontal", prefs.getString("tab_view_mode", null))
            scenario.onActivity { activity ->
                val cards = activity.findViewById<ViewGroup>(R.id.tabs_horizontal)
                assertEquals(4, tagged(cards, "tab-card").size)
                assertTrue(tagged(cards, "tab-card").all { it.getTag(R.id.overview_tab_card) == "tab-card:cards" })
            }
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "tab-overview-cards.png"))
            clickDescription("List layout")
            scenario.onActivity { activity ->
                val list = activity.findViewById<ViewGroup>(R.id.tabs_vertical)
                assertTrue(tagged(list, "tab-card").all { it.getTag(R.id.overview_tab_card) == "tab-card:list" })
            }
        }
    }

    @Test fun groupCollapseAndBulkGroupActionAreReal() {
        seedTabs()
        ActivityScenario.launchActivityForResult<TabsOverviewActivity>(Intent(context, TabsOverviewActivity::class.java)).use { scenario ->
            clickDescription("Collapse group Work")
            assertTrue(device.wait(Until.hasObject(By.desc("Expand group Work")), 3000))
            assertTrue(TabGroupManager(context).list().first { it.name == "Work" }.collapsed)
            clickDescription("Expand group Work")
            assertTrue(device.wait(Until.hasObject(By.desc("Collapse group Work")), 3000))
            clickResource("btn_select_tabs")
            clickResource("btn_select_all_tabs")
            clickResource("btn_group_selected")
            clickDescription("Group choice Work")
            val result = scenario.result
            assertEquals("assign_group_many", result.resultData?.getStringExtra("action"))
            assertArrayEquals(intArrayOf(11, 12, 13, 14), result.resultData?.getIntArrayExtra("tab_ids")?.sortedArray())
        }
    }

    @Test fun groupManagerPersistsColorOrderMembershipAndPrunesClosedTabs() {
        val manager = TabGroupManager(context)
        val work = manager.create("Work", 2)!!
        val read = manager.create("Reading", 4)!!
        manager.assignTabs(work.id, listOf(11, 12))
        manager.assignTabs(read.id, listOf(12, 13))
        assertEquals(listOf(11), manager.groupForId(work.id)!!.tabIds)
        assertEquals(listOf(12, 13), manager.groupForId(read.id)!!.tabIds)
        manager.replaceMembers(work.id, listOf(11, 14))
        assertEquals(listOf(11, 14), manager.groupForId(work.id)!!.tabIds)
        // Replacing Work's membership only steals the new ids from other groups;
        // it does not remove Reading's existing member 12.
        assertEquals(listOf(12, 13), manager.groupForId(read.id)!!.tabIds)
        manager.setColor(work.id, 5)
        manager.setCollapsed(work.id, true)
        manager.move(work.id, 1)
        val saved = manager.list()
        assertEquals(listOf("Reading", "Work"), saved.map { it.name })
        assertEquals(5, saved.first { it.id == work.id }.color)
        assertTrue(saved.first { it.id == work.id }.collapsed)
        // Pruning drops the closed ids, and a group whose last tab closed is retired:
        // an empty group is a filter that matches nothing and a badge nobody can reach.
        manager.prune(listOf(14))
        assertEquals(listOf(14), manager.groupForId(work.id)!!.tabIds)
        assertNull(manager.groupForId(read.id))
        assertEquals(listOf("Work"), manager.list().map { it.name })
        // A group that has never held a tab is not a husk - it is waiting for its first
        // member, which is the normal way to build a group.
        val fresh = manager.create("Someday")!!
        manager.prune(listOf(14))
        assertEquals(listOf("Work", "Someday"), manager.list().map { it.name })
        assertTrue(manager.groupForId(fresh.id)!!.tabIds.isEmpty())
        // A name that cannot be used is refused with the reason, not silently rewritten
        // into a second indistinguishable group.
        assertNull(manager.create("Work"))
        assertEquals("A group named Work already exists.", PhormiTabGroupPolicy.nameProblem("work", manager.list().map { it.name }))
        assertEquals("Enter a name for the group.", PhormiTabGroupPolicy.nameProblem("   ", emptyList()))
    }

    @Test fun browserNamesTheGroupOfTheTabItIsShowing() {
        prefs.edit()
            .putString("tab_urls", JSONArray(listOf("https://github.com/", "https://example.com/")).toString())
            .putString("tab_titles", JSONArray(listOf("GitHub", "Example")).toString())
            .putString("tab_ids", JSONArray(listOf(21, 22)).toString())
            .putString("tab_profiles", JSONArray(listOf("Default", "Default")).toString())
            .putInt("active_index", 0).putString("tab_view_mode", "vertical").commit()
        val manager = TabGroupManager(context)
        manager.assignTab(manager.create("Research", 3)!!.id, 21)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // The browser says which group the open tab is in, on a surface a phone
                // actually shows: the tab strip is wide-screen only, so a grouped tab and
                // an ungrouped tab used to be pixel-identical here.
                val row = activity.findViewById<View>(R.id.identity_row)
                val badge = activity.findViewById<TextView>(R.id.group_badge)
                assertEquals(View.VISIBLE, row.visibility)
                assertEquals(View.VISIBLE, badge.visibility)
                assertTrue(badge.text.toString().endsWith("Research"))
                assertTrue(badge.contentDescription.toString().contains("1 tab"))
                assertTrue(badge.hasOnClickListeners())
                // The identity row is a sibling of the top toolbar, not a pill inside the
                // address field: on a 360dp phone the fixed buttons leave the field about
                // 112dp, and the URL needs that width more than a badge does.
                val field = activity.findViewById<View>(R.id.url_toolbar)
                assertTrue((0 until (field as android.view.ViewGroup).childCount)
                    .none { field.getChildAt(it).id == R.id.group_badge })
            }
        }
    }

    @Test fun typedUrlSurvivesImmediateSnapshotAndHomeClearsTheAddress() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val input = activity.findViewById<EditText>(R.id.url_bar)
                input.setText("example.com")
                input.onEditorAction(EditorInfo.IME_ACTION_GO)
                val urls = JSONArray(prefs.getString("tab_urls", "[]"))
                val titles = JSONArray(prefs.getString("tab_titles", "[]"))
                assertEquals("https://example.com", urls.optString(urls.length() - 1))
                assertEquals("example.com", titles.optString(titles.length() - 1))
                // Home now lives in the ⋮ menu, so the test drives the same browser
                // path the menu result uses. Coming back Home must clear the address
                // and the tab destination - the "stuck YouTube URL" regression.
                activity.onActivityResult(
                    MenuActivity.REQUEST_CODE,
                    android.app.Activity.RESULT_OK,
                    android.content.Intent().putExtra(MenuActivity.EXTRA_ACTION, MenuActivity.ACTION_HOME)
                )
                assertEquals("", activity.findViewById<EditText>(R.id.url_bar).text.toString())
                assertEquals("", activity.findViewById<android.widget.TextView>(R.id.btn_refresh).text.toString())
                val density = activity.resources.displayMetrics.density
                assertTrue(activity.findViewById<View>(R.id.top_toolbar).layoutParams.height <= (48 * density).toInt())
                assertEquals(View.GONE, activity.findViewById<View>(R.id.bottom_toolbar).visibility)
            }
        }
    }

    @Test fun overviewSurvivesRotationWithItsSelection() {
        seedTabs()
        ActivityScenario.launch(TabsOverviewActivity::class.java).use { scenario ->
            device.waitForIdle()
            var before: TabsOverviewActivity? = null
            scenario.onActivity { before = it }
            // A multi-selection is the expensive thing on this screen: it lives in a plain
            // field, so a rebuild starts it again from nothing and the user has to tap
            // every card a second time.
            clickResource("btn_select_tabs")
            clickResource("btn_select_all_tabs")
            val chosen = summaryOf(scenario)
            assertNotEquals("0 selected", chosen)
            assertTrue(chosen.endsWith("selected"))

            device.setOrientationLeft()
            // An assertion, not an assumption: a test that assumes its way out reports as
            // skipped, and a green run that proved nothing is worse than a red one.
            assertTrue("the overview never reported a landscape configuration", awaitLandscape(scenario))
            device.waitForIdle()

            scenario.onActivity { activity ->
                assertSame("rotation rebuilt the overview instead of re-laying it out", before, activity)
                // The cards are still rendered, at the geometry the new width asks for.
                val rendered = activity.findViewById<ViewGroup>(R.id.tabs_vertical).childCount +
                    activity.findViewById<ViewGroup>(R.id.tabs_grid).childCount +
                    activity.findViewById<ViewGroup>(R.id.tabs_horizontal).childCount
                assertTrue("rotation emptied the tab list", rendered > 0)
            }
            assertEquals(chosen, summaryOf(scenario))
        }
    }
}
