package com.uong.phormi

import java.net.URI
import java.util.Locale

/**
 * Pure chrome organisation rules shared by MainActivity, settings copy and regression tests.
 *
 * The layout follows the way Chrome organises a phone address bar, because that is
 * what people already know how to use:
 *
 * ```
 * ‹ ›   [ 🔒 example.com ]   ↻   [2]   ⋮
 *       ◎ Work   ▦ Research
 *  Tabs · Overview · Close · New tab            (from the menu)
 * ```
 *
 * - Back, Forward, the address field, Refresh, the tab count and Menu are always in
 *   one row.
 * - The identity row sits under it and says who this tab is: the environment it
 *   browses as and the group it belongs to. Both are on a phone-visible surface
 *   because the tab strip is wide-screen only, and both are hidden in their ordinary
 *   case - Default, and no group - so the row disappears entirely and the browser
 *   looks exactly as it did before either feature existed.
 * - The identities are not inside the address field. On a 360dp phone the top row's
 *   fixed buttons take 244dp, which leaves the field about 112dp: a pill in there
 *   competes with the URL for the one space the URL needs.
 * - Refresh is permanent: it turns into Stop while a page loads and reloads when it
 *   is idle. It is never hidden just because the screen is narrow.
 * - Refresh shows "empty chrome" instead of a reload arrow on a blank new tab.
 * - The bottom bar is optional and owns Back/Forward when it is enabled; everything
 *   else stays in the top row so nothing is duplicated.
 */
object PhormiBrowserChrome {
    data class State(
        val onHome: Boolean,
        val wide: Boolean,
        /** True when the active tab is blank: about:blank, or every URL cleared. */
        val blankPage: Boolean = onHome,
        val bottomEnabled: Boolean = false,
        val fullscreen: Boolean = false,
        val splitLocked: Boolean = false,
        val activeDownloads: Int = 0,
        /** Environment the active tab is really using; null when there is no tab. */
        val environment: String? = null,
        val environmentSupported: Boolean = false,
        /** Group the active tab belongs to; null when it belongs to none. */
        val group: String? = null,
        /** How many open tabs that group holds, so the badge can say "3 tabs". */
        val groupMembers: Int = 0
    ) {
        /**
         * Whether there is a page to act on at all.
         *
         * Every menu that offers a page action - the quick sheet, the catalogue, the toolbar -
         * asks this one property, so they cannot disagree about whether one is open.
         */
        val hasPage: Boolean get() = !blankPage
    }

    data class Visibility(
        val top: Boolean,
        val bottom: Boolean,
        val url: Boolean,
        val refresh: Boolean,
        val stop: Boolean,
        val favorite: Boolean,
        val newTab: Boolean,
        val tabStrip: Boolean,
        val topBack: Boolean,
        val topForward: Boolean,
        val topAi: Boolean,
        val topDownloads: Boolean,
        val environmentBadge: Boolean,
        val groupBadge: Boolean,
        /** The row both identities live on; gone when neither has anything to say. */
        val identityRow: Boolean
    )

    fun resolve(state: State): Visibility {
        val chrome = !state.fullscreen && !state.splitLocked
        val browsing = chrome && !state.onHome
        val bottom = browsing && state.bottomEnabled
        // Back/Forward live in the top row on phones. When the optional bottom bar
        // takes ownership of them, the address field gets that width back.
        val navInTop = chrome && !state.bottomEnabled
        // The refresh control is permanent chrome. On a blank tab it is inert.
        val reloadable = browsing && !state.blankPage
        // Both identities are hidden in their ordinary case - Default, and no group -
        // so the row they share disappears entirely and the browser looks exactly as it
        // did before either feature existed. They sit on a row of their own rather than
        // inside the address field: the tab strip is wide-screen only, so a phone needs
        // a surface that is always there, and on a 360dp phone the top row's fixed
        // buttons leave the field about 112dp, which the URL needs more than a pill does.
        val environment = PhormiEnvironmentPolicy.badge(state.environment, state.environmentSupported)
        val group = PhormiTabGroupPolicy.badge(state.group, state.groupMembers)
        return Visibility(
            top = chrome,
            bottom = bottom,
            url = browsing,
            refresh = chrome,
            stop = reloadable,
            favorite = browsing && state.wide && state.bottomEnabled,
            newTab = chrome,
            tabStrip = chrome && state.wide,
            topBack = navInTop,
            topForward = navInTop,
            // Wide screens also show AI and active downloads inline; the bottom bar does
            // not remove them (it only owns Back/Forward on phones).
            topAi = browsing && state.wide,
            topDownloads = browsing && state.wide && state.activeDownloads > 0,
            environmentBadge = browsing && environment.visible,
            groupBadge = browsing && group.visible,
            identityRow = browsing && (environment.visible || group.visible)
        )
    }

    /**
     * What the omnibox shows for the active tab.
     *
     * A live page's address always wins. A local search query is only a stand-in for a
     * page that has no address yet (a unified search that has not committed, or a
     * cleared tab); letting a leftover query outrank a real URL is how the field ends
     * up showing something that is not the page the user is on.
     */
    fun addressText(url: String?, searchQuery: String?): String {
        val value = url?.trim().orEmpty()
        if (!isBlankUrl(value)) return value
        if (!searchQuery.isNullOrBlank()) return searchQuery
        return ""
    }

    /**
     * An address field that still says "https://youtube.com" after the page was
     * cleared is the "stuck URL" bug. A blank page is about:blank, a local new-tab
     * placeholder, or an empty string.
     */
    fun isBlankUrl(url: String?): Boolean = when (url?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "about:blank", "about:newtab", "chrome://newtab" -> true
        else -> false
    }

    /** Compact host label for tab chips: `www.example.com/path` -> `example.com`. */
    fun tabLabel(title: String?, url: String?): String {
        val name = title?.trim().orEmpty()
        if (name.isNotEmpty() && !name.equals("New tab", true)) return name
        if (isBlankUrl(url)) return "New tab"
        return host(url).ifBlank { name.ifBlank { "New tab" } }
    }

    fun host(url: String?): String = runCatching {
        URI(url.orEmpty()).host.orEmpty()
    }.getOrDefault("").lowercase(Locale.ROOT).removePrefix("www.")

    /**
     * `Chrome/141.0.0.0 Mobile` -> `Chrome/141.0.0.0`. Without this the same WebView
     * reports itself as both `Chrome` and `Mobile` in one UA string, which makes some
     * streaming/site-detection code fall over in desktop mode.
     */
    fun sanitizeDesktopUserAgent(userAgent: String): String {
        val cleaned = userAgent
            .replace("Mobile", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (Regex("Chrome/\\d+").containsMatchIn(cleaned)) cleaned
        else cleaned.ifBlank { "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36" }
    }

    /**
     * How many quick-access tiles fit on a row of the start page.
     *
     * A rule rather than a magic number inline in the loader, because the start page is
     * rebuilt on rotation and the count it rebuilds to has to come from the *new* width:
     * chunked for portrait and left alone, the grid keeps eight tiles across a landscape
     * tablet or squeezes six into a portrait phone that has room for more.
     *
     * The thresholds are raw pixels, matching the tiles' fixed pixel geometry.
     */
    fun quickAccessColumns(widthPixels: Int): Int = when {
        widthPixels >= 900 -> 8
        widthPixels >= 600 -> 7
        else -> 6
    }

    fun bottomSummary(): String = "Back · Forward"

    fun topSummary(): String = "Back · Forward · Address · Refresh · Tabs · Menu"

    /** Where the remaining page/tab actions live on a phone. */
    fun menuHomeSummary(): String = "Home · New tab · Close tab · Tab overview · Desktop site"

    fun menuSummary(): String = "Tabs · Tab overview · New tab · Close tab"
}
