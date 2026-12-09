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
 * - **It only opens when it can actually be private.** What makes Ghost private is the
 *   separate Chromium data directory the `:ghost` process runs in: its own cookie jar, its
 *   own storage, its own cache, none of it shared with normal browsing. A device too old
 *   for a data directory suffix gives every process the *same* directory, and the version
 *   this replaced responded by wiping the default profile's cookies, storage and geolocation
 *   grants — logging the user out of everything in their normal browser and then browsing in
 *   a window labelled Ghost that was not private at all. [canRun] refuses instead, with the
 *   reason.
 * - **Two ways to be private, and the second one is not a downgrade in what it erases.**
 *   Where WebView supports multi-profile, a session gets a named profile inside that data
 *   directory and the profile is deleted on exit. Where it does not — the feature check is
 *   about the WebView provider's version, not about the device's — the session uses the data
 *   directory's own default profile, which is already separate from normal browsing, and the
 *   whole directory is erased instead: at the start of a fresh session, so it cannot inherit
 *   the last one, and again on exit. Requiring multi-profile as well turned a private window
 *   off on devices that could have had one.
 * - **The offer and the run are two different questions.** Whether the data directory suffix
 *   was actually set can only be answered inside the `:ghost` process, where it is set; in
 *   every other process that flag is false before Ghost has ever been opened. Asking it from
 *   the browser — to decide whether to offer the button — refused Ghost mode on every device
 *   and blamed Android for it. [canOffer] is what the browser may ask, [canRun] is what Ghost
 *   asks of itself once it is running.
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

    /** The suffix the `:ghost` process gives its Chromium data directory. */
    const val DATA_SUFFIX = "ghost"

    /** Where WebView keeps its data directory, below the application's own. */
    const val DATA_DIRECTORY_NAME = "app_webview"

    /** A session in its own named profile, deleted on exit. Needs WebView multi-profile. */
    const val ISOLATION_PROFILE = "profile"

    /** A session in the private data directory's own profile, with the directory erased. */
    const val ISOLATION_DATA_DIRECTORY = "data-directory"

    /** Request code for the file chooser a private page opens. */
    const val FILE_CHOOSER_REQUEST = 7042

    /** The engine a search falls back to when the chosen one cannot be opened as a page. */
    const val FALLBACK_PROVIDER = "Google"

    private const val FALLBACK_SEARCH = "https://www.google.com/search?q="

    /**
     * Whether Ghost mode may be offered, from any process.
     *
     * Deliberately narrower than [canRun]: a process that is not `:ghost` cannot know whether
     * the data directory suffix was set, because it is set in that process's own startup. All
     * it can know is whether the platform allows one at all. Asking the stronger question
     * from the browser is what made every Ghost button on every device lead to a refusal that
     * blamed Android.
     */
    fun canOffer(sdkInt: Int): Boolean = sdkInt >= MIN_SDK_FOR_ISOLATION

    /**
     * Whether Ghost mode can be honest about being private, asked of the process running it.
     *
     * `storageReady` is the data directory suffix having actually been set for this process.
     * Without it the `:ghost` process shares one Chromium data directory with the browser,
     * and a private window in that position either reads and writes the user's normal
     * browsing data or erases it.
     *
     * WebView multi-profile is *not* part of this question. It decides how the session is
     * forgotten ([isolation]), not whether it can be private: the data directory is already
     * separate from normal browsing without it.
     */
    fun canRun(sdkInt: Int, storageReady: Boolean): Boolean = canOffer(sdkInt) && storageReady

    /** How this session keeps, and then loses, its storage. */
    fun isolation(multiProfile: Boolean): String =
        if (multiProfile) ISOLATION_PROFILE else ISOLATION_DATA_DIRECTORY

    /**
     * What to tell the user when Ghost may not open, or null when it may.
     *
     * `storageReady` defaults to true because a caller outside the `:ghost` process cannot
     * know it, and guessing false is how the button came to refuse everyone. The message
     * names the consequence rather than an API number, and both refusals end the same way:
     * what the user most needs to hear is that turning Ghost mode down cost them nothing,
     * because the fallback this replaced erased their logins.
     */
    fun unavailableReason(sdkInt: Int, storageReady: Boolean = true): String? {
        if (canRun(sdkInt, storageReady)) return null
        return if (sdkInt < MIN_SDK_FOR_ISOLATION) {
            "Ghost mode needs Android 9 or newer. Before that, WebView gives every process " +
                "the same storage directory, so a private window would either share your " +
                "normal browsing's cookies and logins or erase them. Nothing was erased and " +
                "normal browsing is unchanged."
        } else {
            "Ghost mode could not open a storage directory of its own on this device, so it " +
                "would share one with your normal browsing. Nothing was erased and normal " +
                "browsing is unchanged."
        }
    }

    /**
     * The private data directory a Ghost session may erase, or null when it may not.
     *
     * This path is deleted wholesale, so it is only ever returned for the suffix this app
     * sets itself: an empty suffix means the shared default directory, and any other name
     * belongs to a process that is not Ghost. Returning null is the safe answer, and the
     * caller leaves the disk alone when it gets one.
     */
    fun privateDataDirectory(dataDir: String?, suffix: String?): String? {
        val root = dataDir?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return null
        val name = suffix?.trim() ?: return null
        if (name != DATA_SUFFIX) return null
        if (name.any { it == '/' || it == '\\' || it == '.' }) return null
        return "$root/$DATA_DIRECTORY_NAME/$name"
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
