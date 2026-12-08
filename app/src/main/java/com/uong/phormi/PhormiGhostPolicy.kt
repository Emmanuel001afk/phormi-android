package com.uong.phormi

import java.net.URLEncoder
import java.util.Locale

/**
 * What Ghost mode is, what it needs in order to exist, and what it may not touch.
 *
 * Ghost mode is a separate private-browsing task: its own process, its own Chromium data
 * directory and its own WebView profile, all of it thrown away when the session ends. Every
 * decision that follows from that promise lives here as pure Kotlin, so it runs on a plain
 * JVM and the private surface can be tested without a device:
 *
 * - **It only opens when it can actually be private.** Without WebView multi-profile
 *   support there is no separate cookie jar, and the previous version responded by wiping
 *   the *default* profile's cookies, storage and geolocation grants — logging the user out
 *   of everything in their normal browser and then browsing in a window labelled Ghost
 *   that was not private at all. [isSupported] refuses instead, with the reason.
 * - **A private session leaves no mark on shared storage.** `WebView.clearCache` is
 *   per-application, so calling it from a Ghost tab wiped the normal browser's cache; the
 *   trusted-HTTP list is a shared preference file, and this activity runs in the `:ghost`
 *   process where a write is invisible to the main process and can race it. Neither is
 *   written any more: the profile store is deleted on exit, and an HTTP exception lasts
 *   only as long as the session.
 * - **It follows the user's choices.** The search engine they picked, their text zoom and
 *   their JavaScript setting all apply here exactly as they do in the normal browser. A
 *   private window is not a reason to send queries somewhere the user did not choose, or
 *   to render text at a size they cannot read.
 * - **Windows a page opens are Ghost tabs.** Without multi-window support a site's
 *   `window.open()` and its `target="_blank"` links were simply dropped, so sign-in flows
 *   that open a popup died silently in Ghost mode and worked everywhere else.
 */
object PhormiGhostPolicy {

    /** Every private profile is named with this prefix, so stale ones can be recognised. */
    const val PROFILE_PREFIX = "PhormiGhost_"

    /** Random characters in a fresh profile name: enough that two sessions never collide. */
    const val PROFILE_ID_LENGTH = 12

    /** `WebView.setDataDirectorySuffix` — the separate Chromium data directory — needs API 28. */
    const val MIN_SDK_FOR_ISOLATION = 28

    /** Request code for the file chooser a private page opens. */
    const val FILE_CHOOSER_REQUEST = 7042

    /** The engine a search falls back to when the chosen one cannot be opened as a page. */
    const val FALLBACK_PROVIDER = "Google"

    private const val FALLBACK_SEARCH = "https://www.google.com/search?q="

    /**
     * Whether Ghost mode can be honest about being private on this device.
     *
     * All three are needed: the API level for a separate data directory, that the suffix was
     * actually set for this process, and WebView multi-profile support for a separate cookie
     * jar. Missing any one of them means Ghost would share storage with normal browsing.
     */
    fun isSupported(sdkInt: Int, multiProfile: Boolean, storageReady: Boolean): Boolean =
        sdkInt >= MIN_SDK_FOR_ISOLATION && storageReady && multiProfile

    /**
     * What to tell the user when [isSupported] is false, or null when Ghost may open.
     *
     * The message names the consequence rather than the API level: what matters is that
     * nothing was erased and normal browsing is untouched.
     */
    fun unavailableReason(sdkInt: Int, multiProfile: Boolean, storageReady: Boolean): String? {
        if (isSupported(sdkInt, multiProfile, storageReady)) return null
        val oldAndroid = sdkInt < MIN_SDK_FOR_ISOLATION || !storageReady
        // Both refusals end the same way. What the user most needs to hear is that turning
        // Ghost mode down cost them nothing: the fallback this replaced erased their logins.
        return if (oldAndroid) {
            "This Android version cannot provide the separate private WebView storage " +
                "required by Ghost mode. Nothing was erased and normal browsing is unchanged."
        } else {
            "This device's WebView cannot keep a separate private cookie jar, so Ghost mode " +
                "would either leave traces in your normal browsing or erase them. Nothing was " +
                "erased and normal browsing is unchanged."
        }
    }

    /** A fresh private profile name. [seed] is random per session, so sessions never share storage. */
    fun newProfileName(seed: String): String {
        val body = seed.filter { it.isLetterOrDigit() }.take(PROFILE_ID_LENGTH)
        require(body.isNotBlank()) { "a Ghost profile name needs a random seed" }
        return PROFILE_PREFIX + body
    }

    /**
     * Profiles left on disk by sessions that are over.
     *
     * A Ghost profile is session-only, so any Ghost profile that is not the one this session
     * restored belongs to a session that ended — including one the system killed before it
     * could clean up — and is deleted at start-up. Names that are not Ghost profiles are
     * never touched: those are the user's named browsing environments.
     */
    fun staleProfiles(existing: Collection<String>, restored: String?): List<String> {
        val keep = restored?.trim().orEmpty()
        return existing.filter { name ->
            name.startsWith(PROFILE_PREFIX, ignoreCase = true) &&
                !name.equals(keep, ignoreCase = true)
        }
    }

    /**
     * Where a search typed in Ghost mode goes.
     *
     * The engine the user chose, never a hard-coded one — a private window is the last place
     * to send a query somewhere the user did not pick. Phormi Search is the browser's own
     * multi-engine results page, which a Ghost window does not have, so an engine that cannot
     * be opened as an ordinary page falls back to [FALLBACK_PROVIDER] — the same destination
     * the browser's own table gives that engine.
     */
    fun searchDestination(provider: String?, query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        if (encoded.isBlank()) return ""
        return PhormiSearchProviders.browseUrl(provider?.trim().orEmpty(), query)
            ?: PhormiSearchProviders.browseUrl(FALLBACK_PROVIDER, query)
            ?: FALLBACK_SEARCH + encoded
    }

    /** Only an ordinary web address is carried into a new Ghost window; anything else is ignored. */
    fun incomingUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (!value.contains("://")) return null
        val scheme = value.substringBefore("://").lowercase(Locale.ROOT)
        return if (scheme == "http" || scheme == "https") value else null
    }

    /** What a tab chip says: the page title, then its host, then a plain placeholder. */
    fun tabLabel(title: String, address: String, id: Int): String {
        val cleaned = title.trim()
        if (cleaned.isNotBlank() && !PhormiBrowserChrome.isBlankUrl(cleaned)) return cleaned
        val host = hostOf(address)
        return if (host.isNotBlank()) host else "Ghost tab $id"
    }

    /** What a chip says out loud: the label plus the address it stands for. */
    fun tabDescription(label: String, address: String): String =
        label + " — " + address.trim().ifBlank { "new tab" }

    /**
     * Which tab takes over when one closes: the neighbour before it, else the first.
     *
     * [closedIndex] is the index the tab held *before* it was removed and [remaining] the
     * number of tabs left after. -1 means nothing is left to select.
     */
    fun nextActiveIndex(closedIndex: Int, remaining: Int): Int = when {
        remaining <= 0 -> -1
        closedIndex <= 0 -> 0
        else -> minOf(closedIndex - 1, remaining - 1)
    }

    /** The select-all control reads as what tapping it will do next. */
    fun selectAllLabel(selectedCount: Int, tabCount: Int): String =
        if (tabCount > 0 && selectedCount == tabCount) "None" else "All"

    /** The bulk-close control always counts what it is about to close. */
    fun closeSelectedLabel(selectedCount: Int): String = "Close ($selectedCount)"

    /** How many tabs the toolbar counter speaks. */
    fun countDescription(tabCount: Int): String =
        "Ghost tabs: $tabCount open. Tap for the tab list."

    /**
     * The same host rule the browser's tab chips use, so a Ghost chip and a normal chip
     * name the same site the same way (`www.example.com/path` -> `example.com`).
     */
    private fun hostOf(address: String): String {
        val value = address.trim()
        if (value.isBlank() || PhormiBrowserChrome.isBlankUrl(value)) return ""
        return PhormiBrowserChrome.host(value)
    }
}
