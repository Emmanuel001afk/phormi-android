package com.uong.phormi

/**
 * What the browser's ⋮ button offers, and how tall that offer is allowed to be.
 *
 * Phormi keeps its own identity here. The rows use the labels and glyphs the full menu
 * catalogue already uses — "＋  New tab", "◌  Ghost mode", "▣  Tab overview" — and the
 * page-action row leads with Browser AI and Home, which are Phormi's, not another
 * browser's icon set. What is borrowed from the way phone browsers are meant to behave is
 * the *shape* of the interaction, and only the shape:
 *
 * - the sheet is anchored to the button that summoned it, so it appears where the thumb
 *   already is instead of replacing the page;
 * - it is short enough to read in one glance (five page actions plus twelve rows);
 * - it closes on an outside tap or Back, and the page stays visible behind it;
 * - everything it leaves out is one tap further in, in the full catalogue (`MenuActivity`),
 *   which still owns all 46 rows.
 *
 * Content and geometry are pure data so both are unit-testable without a device.
 */
object PhormiBrowserMenu {

    /** What the sheet needs to know about the page it is acting on. */
    data class State(
        /** about:blank or a cleared tab: nothing to reload, favourite or ask about. */
        val blankPage: Boolean,
        /** A page still loading turns Reload into Stop. */
        val loading: Boolean,
        val desktopSite: Boolean,
        val canGoForward: Boolean,
        /** Compact page label for the sheet's header ("example.com", or "New tab"). */
        val pageLabel: String,
        /** False on a blank tab or a local page, where "Desktop site" has nothing to act on. */
        val canToggleDesktop: Boolean = true
    )

    /** A round button in the page-action row across the top of the sheet. */
    data class PageAction(val id: String, val glyph: String, val label: String, val enabled: Boolean)

    /**
     * A row in the sheet's list. [action] is either a `MenuActivity.ACTION_*` value — which
     * runs through the same dispatcher the full catalogue uses — or one of the `OPEN_*`
     * screens below.
     */
    data class Item(
        val id: String,
        val label: String,
        val action: String,
        /** A row that cannot act on this page is dimmed and inert rather than a dead tap. */
        val enabled: Boolean = true,
        /** What TalkBack says when the row is inert, so "why not?" is answered out loud. */
        val hint: String? = null
    )

    /** Actions that open a screen of their own instead of running through the dispatcher. */
    const val OPEN_TAB_OVERVIEW = "open_tab_overview"
    const val OPEN_HISTORY = "open_history"
    const val OPEN_DOWNLOADS = "open_downloads"
    const val OPEN_FULL_MENU = "open_full_menu"

    val screenActions = setOf(OPEN_TAB_OVERVIEW, OPEN_HISTORY, OPEN_DOWNLOADS, OPEN_FULL_MENU)

    /**
     * Catalogue rows that act on *the page*, by their `MenuActivity.ACTION_*` value.
     *
     * With no page open these cannot do their job, and three of them used to do nothing at
     * all when tapped: site lock and favorite returned without a word, and share offered a
     * chooser for an empty string. The sheet has always dimmed its own inert rows and said
     * why out loud; the catalogue was handed the page it was opened for and never read it.
     * Both menus now ask this one list, so a row cannot be live in one and dead in the other.
     */
    val pageRows = listOf(
        "share", "find", "save_pdf", "install_site", "site_lock", "favorite", "desktop_mode"
    )

    /** Whether a catalogue row can act: everything except [pageRows] works with no page open. */
    fun rowEnabled(action: String, hasPage: Boolean): Boolean = hasPage || action !in pageRows

    /**
     * Why a page row is inert - the label, then what to do instead.
     *
     * One string serves both as the row's spoken description and as the browser's own toast
     * when the same action arrives from somewhere a menu cannot dim, such as the toolbar's
     * favorite button, so an explanation can never disagree with itself.
     */
    fun pageRowHint(action: String): String? = when (action) {
        "share" -> "Share page. Open a website first, then share it."
        "find" -> "Find in page. Open a website first, then search its text."
        "save_pdf" -> "Print or save PDF. Open a page first, then save it."
        "install_site" -> "Add to home screen. Open a website first, then add it."
        "site_lock" -> "Site lock. Open a website first, then choose what it may keep."
        "favorite" -> "Favorite current page. Open a website first, then favorite it."
        "desktop_mode" -> "Desktop site. Open a website first, then switch it between desktop and mobile."
        else -> null
    }

    /** Page-action row ids, so the browser and the tests name the same five buttons. */
    const val PAGE_RELOAD = "reload"
    const val PAGE_FAVORITE = "favorite"
    const val PAGE_AI = "ai"
    const val PAGE_HOME = "home"
    const val PAGE_FORWARD = "forward"

    /** One list row: a 48dp touch target plus the 4dp gap the catalogue puts between rows. */
    const val ROW_TARGET_DP = 48
    const val ROW_GAP_DP = 4
    const val ROW_DP = ROW_TARGET_DP + ROW_GAP_DP
    const val ICON_ROW_DP = 56
    const val HEADER_DP = 30
    const val PADDING_DP = 10
    const val WIDTH_DP = 300
    /** Never squeeze the list below three readable rows; scroll instead. */
    const val MIN_VISIBLE_ROWS = 3

    /**
     * The five page actions across the top: what to do with *this* page, before the list of
     * places to go. Reload mirrors the toolbar button — Stop while a page loads, inert on a
     * blank tab — so the two never disagree.
     */
    fun pageActions(state: State): List<PageAction> = listOf(
        PageAction(
            PAGE_RELOAD,
            if (state.loading) "×" else "↻",
            when {
                state.blankPage -> "Nothing to refresh on a blank tab"
                state.loading -> "Stop loading"
                else -> "Refresh page"
            },
            enabled = !state.blankPage
        ),
        PageAction(PAGE_FAVORITE, "★", "Favorite current page", enabled = !state.blankPage),
        // Browser AI is Phormi's own page action, so it sits in the row, not in the list.
        PageAction(PAGE_AI, "✦", "Browser AI · tasks & updates", enabled = true),
        PageAction(PAGE_HOME, "⌂", "Home", enabled = true),
        PageAction(PAGE_FORWARD, "›", "Forward", enabled = state.canGoForward)
    )

    /**
     * The short list under the page actions: the tools people actually reach for, in Phormi's
     * own words, ending with the door into the full catalogue.
     */
    fun items(state: State): List<Item> = listOf(
        Item("new_tab", "＋  New tab", "new_tab"),
        Item("close_tab", "×  Close current tab", "close_tab"),
        Item("ghost", "◌  Ghost mode", "ghost"),
        Item("tabs", "▣  Tab overview", OPEN_TAB_OVERVIEW),
        Item("history", "◴  History", OPEN_HISTORY),
        Item("downloads", "⇩  Downloads", OPEN_DOWNLOADS),
        Item("share", "↗  Share page", "share"),
        Item("find", "⌕  Find in page", "find"),
        // The catalogue's own label, so the sheet and the full menu never disagree about
        // whether desktop mode is on for this page. On a blank tab there is no page state to
        // show, so the row drops the "· On/Off" suffix and says why it is inert instead of
        // reporting the global default as if it belonged to this page.
        if (state.canToggleDesktop) Item("desktop", PhormiDesktopMode.menuLabel(state.desktopSite), "desktop_mode")
        else Item(
            "desktop", "▣  Desktop site", "desktop_mode", enabled = false,
            // The same sentence the catalogue speaks for the same inert row.
            hint = pageRowHint("desktop_mode")
        ),
        Item("pdf", "▤  Print / save PDF", "save_pdf"),
        Item("theme", "◐  Theme & wallpaper", "theme"),
        Item("more", "☰  All browser tools", OPEN_FULL_MENU)
    )

    private val summaryState = State(
        blankPage = false, loading = false, desktopSite = false, canGoForward = false,
        pageLabel = "", canToggleDesktop = true
    )

    /**
     * One line naming the sheet's rows, for the settings copy that explains the controls.
     * Derived from [items] so the description can never drift from the sheet itself; the glyph
     * prefix and the desktop-mode state suffix are dropped.
     */
    fun quickSummary(): String = items(summaryState)
        .joinToString(" · ") { it.label.substringAfter("  ").substringBefore(" · ") }

    /** The same for the page-action row: "↻ Refresh page · ★ Favorite current page · …". */
    fun pageActionSummary(): String = pageActions(summaryState)
        .joinToString(" · ") { it.glyph + " " + it.label.substringBefore(" · ") }

    /**
     * Height the list may take, in dp. [availableDp] is the room left under the ⋮ button;
     * the sheet's header, page-action row and padding come off it first, and whatever is
     * left caps the list — which then scrolls rather than running off the screen.
     */
    fun listHeightDp(itemCount: Int, availableDp: Int): Int {
        val natural = itemCount * ROW_DP
        val overhead = HEADER_DP + ICON_ROW_DP + PADDING_DP * 2
        val budget = availableDp - overhead
        val floor = MIN_VISIBLE_ROWS * ROW_DP
        return if (budget < floor) floor else minOf(natural, budget)
    }

    /** Where the sheet's right edge sits, in px from the left of the screen. */
    fun sheetLeftPx(anchorRightPx: Int, sheetWidthPx: Int, marginPx: Int): Int =
        (anchorRightPx - sheetWidthPx).coerceAtLeast(marginPx)
}
