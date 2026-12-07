package com.uong.phormi

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Source-level guarantee for the reported "I can't reach the menu from the tab page"
 * problem: every tab control the browser owns is reachable from the menu.
 */
class PhormiBrowserMenuTest {
    /** Gradle runs JVM tests from the module directory; walk up if it changes. */
    private fun source(relative: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        fail("cannot locate $relative")
        return ""
    }

    @Test fun `menu exposes tab overview, new tab and close tab`() {
        val menu = source("src/main/java/com/uong/phormi/MenuActivity.kt")
        for (id in listOf("menu_tabs", "menu_new_tab", "menu_close_tab", "menu_home", "menu_data_saver")) {
            assertTrue("menu must expose $id", "R.id.$id" in menu)
        }
    }

    @Test fun `browser handles every menu tab action`() {
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        for (action in listOf("ACTION_CLOSE_TAB", "ACTION_NEW_TAB", "ACTION_HOME", "ACTION_TABS_RESULT", "ACTION_DATA_SAVER")) {
            assertTrue("browser must handle $action", action in main)
        }
    }

    @Test fun `tab count opens the overview`() {
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        val marker = "findViewById<TextView>(R.id.tab_count).setOnClickListener"
        val index = main.indexOf(marker)
        assertTrue("tab count must be clickable", index >= 0)
        assertTrue("the tab counter opens the tab overview",
            "TabsOverviewActivity" in main.substring(index, (index + 400).coerceAtMost(main.length)))
    }

    @Test fun `menu layout and activity agree on ids`() {
        val layout = source("src/main/res/layout/activity_menu.xml")
        val menu = source("src/main/java/com/uong/phormi/MenuActivity.kt")
        val wired = Regex("""R\.id\.(menu_\w+)""").findAll(menu).map { it.groupValues[1] }.toSet()
        val declared = Regex("""@\+id/(menu_\w+)""").findAll(layout).map { it.groupValues[1] }.toSet()
        assertEquals("menu ids wired in code but missing from the layout", emptySet<String>(), wired - declared)
    }

    private fun state(
        blankPage: Boolean = false,
        loading: Boolean = false,
        desktopSite: Boolean = false,
        canGoForward: Boolean = false,
        page: String = "example.com",
        canToggleDesktop: Boolean = true
    ) = PhormiBrowserMenu.State(blankPage, loading, desktopSite, canGoForward, page, canToggleDesktop)

    /** The quick sheet: five page actions, a short list, and the door into the catalogue. */
    @Test fun `quick sheet leads with the page actions`() {
        val actions = PhormiBrowserMenu.pageActions(state())
        assertEquals(listOf("reload", "favorite", "ai", "home", "forward"), actions.map { it.id })
        assertEquals("\u21bb", actions.first().glyph)
        // Browser AI and Home are Phormi's own page actions and never depend on the page.
        assertTrue(actions.first { it.id == "ai" }.enabled)
        assertTrue(actions.first { it.id == "home" }.enabled)
    }

    @Test fun `page actions follow the page they act on`() {
        val loading = PhormiBrowserMenu.pageActions(state(loading = true)).first()
        assertEquals("\u00d7", loading.glyph)
        assertEquals("Stop loading", loading.label)
        val blank = PhormiBrowserMenu.pageActions(state(blankPage = true))
        assertFalse("a blank tab has nothing to reload", blank.first { it.id == "reload" }.enabled)
        assertFalse("a blank tab has nothing to favorite", blank.first { it.id == "favorite" }.enabled)
        assertFalse(PhormiBrowserMenu.pageActions(state()).first { it.id == "forward" }.enabled)
        assertTrue(PhormiBrowserMenu.pageActions(state(canGoForward = true)).first { it.id == "forward" }.enabled)
    }

    @Test fun `quick sheet stays short and ends at the full catalogue`() {
        val items = PhormiBrowserMenu.items(state())
        assertTrue("a glanceable sheet, not a second catalogue", items.size <= 12)
        assertEquals(PhormiBrowserMenu.OPEN_FULL_MENU, items.last().action)
        for (id in listOf("new_tab", "ghost", "tabs", "history", "downloads", "share", "find", "desktop", "theme"))
            assertTrue("the sheet must offer $id", items.any { it.id == id })
        assertEquals("no row may be offered twice", items.size, items.map { it.id }.distinct().size)
    }

    @Test fun `quick sheet rows speak with the catalogue's voice`() {
        val layout = source("src/main/res/layout/activity_menu.xml").replace("&amp;", "&")
        PhormiBrowserMenu.items(state()).forEach { item ->
            if (item.action == PhormiBrowserMenu.OPEN_FULL_MENU) return@forEach // the door itself is new
            val catalogueLabel = item.label.substringBefore(" \u00b7 ")
            assertTrue("'$catalogueLabel' must be the catalogue's own wording", catalogueLabel in layout)
        }
    }

    @Test fun `every quick action is one the browser already handles`() {
        val menu = source("src/main/java/com/uong/phormi/MenuActivity.kt")
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        val names = Regex("""const val (ACTION_\w+) = "([^"]+)"""").findAll(menu)
            .associate { it.groupValues[2] to it.groupValues[1] }
        PhormiBrowserMenu.items(state()).forEach { item ->
            if (item.action in PhormiBrowserMenu.screenActions) return@forEach
            val name = names[item.action]
            if (name == null) { fail("no catalogue action is named '${item.action}'"); return@forEach }
            assertTrue("the browser must handle $name", Regex("MenuActivity\\.$name\\s*->").containsMatchIn(main))
        }
    }

    @Test fun `browser routes every page action`() {
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        for (id in listOf("PAGE_RELOAD", "PAGE_FAVORITE", "PAGE_AI", "PAGE_HOME", "PAGE_FORWARD"))
            assertTrue("the browser must route PhormiBrowserMenu.$id", "PhormiBrowserMenu.$id ->" in main)
    }

    @Test fun `menu button opens an anchored sheet and the catalogue stays reachable`() {
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        assertTrue("\u22ee must open the sheet",
            "findViewById<TextView>(R.id.btn_menu).setOnClickListener { showBrowserMenu(it) }" in main)
        assertTrue("the sheet must be anchored to the button that summoned it", "popup.showAsDropDown(anchor" in main)
        assertTrue("an outside tap must close the sheet", "isOutsideTouchable = true" in main)
        assertTrue("the sheet must take focus so Back and TalkBack can leave it", "isFocusable = true" in main)
        assertTrue("the full catalogue must still open", "startActivityForResult(Intent(this, MenuActivity::class.java)" in main)
        assertTrue("both menus must share one dispatcher", "private fun handleMenuAction(action: String?, data: Intent?)" in main)
        assertTrue("a sheet left open must not leak its window", "menuPopup?.dismiss()" in main)
    }

    @Test fun `screen rows are routed to their own screens`() {
        // These four open a screen instead of running through the shared dispatcher, so the
        // browser has to name each of them explicitly.
        assertEquals(setOf("open_tab_overview", "open_history", "open_downloads", "open_full_menu"),
            PhormiBrowserMenu.screenActions)
        val main = source("src/main/java/com/uong/phormi/MainActivity.kt")
        for (name in listOf("OPEN_TAB_OVERVIEW", "OPEN_HISTORY", "OPEN_DOWNLOADS", "OPEN_FULL_MENU"))
            assertTrue("the browser must route PhormiBrowserMenu.$name", "PhormiBrowserMenu.$name ->" in main)
        assertTrue("the catalogue door must open MenuActivity", "openFullMenu()" in main)
    }

    @Test fun `desktop row is inert when there is no website to switch`() {
        val live = PhormiBrowserMenu.items(state()).first { it.id == "desktop" }
        assertTrue("a real page can switch layout", live.enabled)
        assertNull(live.hint)
        assertTrue("the row states this page's own mode", live.label.endsWith("Off"))
        assertTrue(PhormiBrowserMenu.items(state(desktopSite = true)).first { it.id == "desktop" }.label.endsWith("On"))
        val blank = PhormiBrowserMenu.items(
            state(blankPage = true, desktopSite = true, canToggleDesktop = false)
        ).first { it.id == "desktop" }
        assertFalse("no page, no switch", blank.enabled)
        assertFalse("the global default must not be shown as this page's state", blank.label.contains("\u00b7"))
        assertNotNull("TalkBack must hear why the row is inert", blank.hint)
        // Only that one row gives up: New tab, Ghost mode and the catalogue still work.
        assertEquals(1, PhormiBrowserMenu.items(state(canToggleDesktop = false)).count { !it.enabled })
    }

    @Test fun `settings copy is derived from the sheet, not written by hand`() {
        val summary = PhormiBrowserMenu.quickSummary()
        assertTrue("the first row leads the copy", summary.startsWith("New tab"))
        assertTrue("the catalogue door closes the copy", summary.endsWith("All browser tools"))
        assertFalse("glyphs stay out of the copy", "\uff0b" in summary)
        assertFalse("the desktop state suffix stays out of the copy", "\u00b7 Off" in summary)
        val pageActions = PhormiBrowserMenu.pageActionSummary()
        assertTrue("Phormi's own page action must be named", pageActions.contains("Browser AI"))
        assertTrue(pageActions.contains("Home"))
        val settings = source("src/main/java/com/uong/phormi/PhormiBrowserSettingsActivity.kt")
        assertTrue("settings must quote the sheet's own summaries",
            "PhormiBrowserMenu.quickSummary()" in settings && "PhormiBrowserMenu.pageActionSummary()" in settings)
    }

    @Test fun `sheet height fits the room left under the button`() {
        val count = PhormiBrowserMenu.items(state()).size
        val natural = count * PhormiBrowserMenu.ROW_DP
        assertEquals("roomy screen shows the whole list", natural, PhormiBrowserMenu.listHeightDp(count, 900))
        val overhead = PhormiBrowserMenu.HEADER_DP + PhormiBrowserMenu.ICON_ROW_DP + PhormiBrowserMenu.PADDING_DP * 2
        assertEquals("tight screen gives the list what is left", 300 - overhead, PhormiBrowserMenu.listHeightDp(count, 300))
        assertEquals("never fewer than three readable rows",
            PhormiBrowserMenu.MIN_VISIBLE_ROWS * PhormiBrowserMenu.ROW_DP, PhormiBrowserMenu.listHeightDp(count, 40))
    }

    @Test fun `sheet stays on screen and right-aligned to the button`() {
        assertEquals(100, PhormiBrowserMenu.sheetLeftPx(400, 300, 8))
        assertEquals("a narrow screen clamps the sheet to the margin", 8, PhormiBrowserMenu.sheetLeftPx(200, 300, 8))
    }
}
