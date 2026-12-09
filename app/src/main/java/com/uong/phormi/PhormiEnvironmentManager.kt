package com.uong.phormi

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Owns named browser environments; each is an isolated WebView browsing session with
 * its own cookies, storage and site logins.
 *
 * This object is the only place that talks to the WebView profile store or to the
 * stored tab session. The *decisions* - which environments exist, which one the
 * address bar names, what may be deleted, what has gone idle - live in
 * [PhormiEnvironmentPolicy] so they can be tested on a plain JVM.
 */
object PhormiEnvironmentManager {
    const val DEFAULT_ENVIRONMENT = PhormiEnvironmentPolicy.DEFAULT
    const val GHOST_ENVIRONMENT = PhormiEnvironmentPolicy.GHOST

    /** The persisted tab session, written by the browser and read here for counts. */
    const val TABS_PREFS = "phormi_tabs"
    const val KEY_SELECTED_ENVIRONMENT = "tab_environment"

    /**
     * The environment every new tab opens in, when the user chose one on purpose.
     *
     * A separate key from [KEY_SELECTED_ENVIRONMENT] because they answer different
     * questions: that one is where this screen's address launcher opens, this one is what
     * the browser does when this screen is not open. One key for both is how a tap on the
     * environments screen came to decide the identity of every tab the browser opened
     * afterwards.
     */
    const val KEY_NEW_TAB_ENVIRONMENT = "new_tab_environment"
    const val KEY_TAB_PROFILES = "tab_profiles"

    private const val META_PREFS = "phormi_environment_meta"
    private const val LAST_USED = "last_used"
    private const val CLEANUP_CHECKED = "cleanup_checked"
    private const val EXPIRY_DAYS = PhormiEnvironmentPolicy.EXPIRY_DAYS

    fun isSupported(): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun normalize(name: String?): String = PhormiEnvironmentPolicy.normalize(name)

    /** Every environment this browser offers, Default first. See [PhormiEnvironmentPolicy.environments]. */
    fun list(): List<String> = PhormiEnvironmentPolicy.environments(platformNames(), isSupported())

    private fun platformNames(): List<String> =
        if (!isSupported()) emptyList()
        else runCatching { ProfileStore.getInstance().getAllProfileNames() }.getOrDefault(emptyList())

    /**
     * Creates or reopens the profile behind an environment.
     *
     * The context is optional but should be passed: it dates the environment, and an
     * undated one can never satisfy the "inactive environments are removed after 30
     * days" promise the screen makes.
     */
    fun ensure(name: String, context: Context? = null): Boolean {
        val normalized = normalize(name)
        if (normalized == DEFAULT_ENVIRONMENT) return true
        if (!isSupported()) return false
        val created = runCatching {
            ProfileStore.getInstance().getOrCreateProfile(normalized)
            true
        }.getOrDefault(false)
        if (created) touch(context, normalized)
        return created
    }

    fun apply(webView: WebView, name: String): Boolean {
        val normalized = normalize(name)
        if (normalized == DEFAULT_ENVIRONMENT) return true
        if (!ensure(normalized, webView.context)) return false
        return runCatching {
            WebViewCompat.setProfile(webView, normalized)
            touch(webView.context, normalized)
            true
        }.getOrDefault(false)
    }

    fun touch(context: Context?, name: String) {
        val normalized = normalize(name)
        if (context == null || normalized == DEFAULT_ENVIRONMENT || normalized == GHOST_ENVIRONMENT) return
        val stamps = stamps(context).toMutableMap()
        stamps[normalized] = System.currentTimeMillis()
        writeStamps(context, stamps)
    }

    /** Which environment this screen's address launcher opens in. */
    fun selectedEnvironment(context: Context): String = normalize(
        tabsPrefs(context).getString(KEY_SELECTED_ENVIRONMENT, DEFAULT_ENVIRONMENT)
    )

    /** Chooses where this screen's address launcher opens, and dates it. */
    fun selectEnvironment(context: Context, name: String) {
        val normalized = normalize(name)
        tabsPrefs(context).edit().putString(KEY_SELECTED_ENVIRONMENT, normalized).apply()
        touch(context, normalized)
    }

    /**
     * Which environment the browser's new tabs open in.
     *
     * [PhormiEnvironmentPolicy.DEFAULT] unless the user set one on the environments screen:
     * a new tab is not put in an environment nobody chose for it. See
     * [PhormiEnvironmentPolicy.newTabEnvironment] for the whole rule, which also covers the
     * tab a new one was born from.
     */
    fun newTabEnvironment(context: Context): String = normalize(
        tabsPrefs(context).getString(KEY_NEW_TAB_ENVIRONMENT, DEFAULT_ENVIRONMENT)
    )

    /** Sets, or with [PhormiEnvironmentPolicy.DEFAULT] clears, the environment new tabs use. */
    fun setNewTabEnvironment(context: Context, name: String) {
        val normalized = normalize(name)
        tabsPrefs(context).edit().putString(KEY_NEW_TAB_ENVIRONMENT, normalized).apply()
        touch(context, normalized)
    }

    /**
     * How many persisted tabs belong to each environment.
     *
     * Read from the saved session rather than from live WebViews, because the browser
     * is usually in the background when this screen is open - and a tab that is only
     * persisted still belongs to its environment and would be restored into it.
     * Ghost tabs are not in the saved session, so they are never counted here.
     */
    fun openProfiles(context: Context): Map<String, Int> {
        val raw = runCatching {
            org.json.JSONArray(tabsPrefs(context).getString(KEY_TAB_PROFILES, "[]") ?: "[]")
        }.getOrElse { org.json.JSONArray() }
        val counts = linkedMapOf<String, Int>()
        for (index in 0 until raw.length()) {
            val name = normalize(raw.optString(index))
            counts[name] = (counts[name] ?: 0) + 1
        }
        return counts
    }

    /** Last-used stamp per environment; absent means it has never been dated. */
    fun lastUsed(context: Context): Map<String, Long> = stamps(context)

    /**
     * Deletes named environments that have not been used for 30 days.
     *
     * Environments open in a tab are protected, because a WebView profile must not be
     * deleted from under a live or restorable WebView. An environment that has never
     * been dated is adopted here instead of deleted, so the rule cannot retire
     * something merely for being new.
     */
    fun cleanupExpired(context: Context, activeProfiles: Set<String> = emptySet()) {
        if (!isSupported()) return
        val prefs = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(CLEANUP_CHECKED, 0L)
        if (now - lastCheck < 60_000L) return
        prefs.edit().putLong(CLEANUP_CHECKED, now).apply()
        retireLegacyGhostProfile()

        val names = list()
        val stored = stamps(context)
        val stamps = PhormiEnvironmentPolicy.adoptMissing(names, stored, now).toMutableMap()
        val expired = PhormiEnvironmentPolicy.expired(names, stamps, activeProfiles, now, EXPIRY_DAYS)
        // Nothing adopted and nothing retired: leave the stored stamps alone.
        if (expired.isEmpty() && stamps == stored) return
        expired.forEach { name -> if (delete(name)) stamps.remove(name) }
        writeStamps(context, stamps)
    }

    /**
     * Retires the profile earlier builds created for Ghost mode in the browser's own directory.
     *
     * Ghost mode runs in its own process with its own Chromium data directory, so a profile
     * named `Ghost` here was never used by a WebView: the browser created it at start-up, tried
     * to delete it when the last Ghost tab closed, was refused by the rule that protects the
     * name, and left the user with storage listed nowhere - the environments screen excludes
     * Ghost - and impossible to remove. Creating and deleting it are both gone; this removes
     * what an upgrade left behind, once, and touches nothing else. A profile a live WebView is
     * using would refuse to be deleted, and this one never is.
     */
    private fun retireLegacyGhostProfile() {
        val store = runCatching { ProfileStore.getInstance() }.getOrNull() ?: return
        val legacy = runCatching { store.allProfileNames }.getOrDefault(emptyList())
            .firstOrNull { it.equals(GHOST_ENVIRONMENT, ignoreCase = true) } ?: return
        runCatching { store.deleteProfile(legacy) }
    }

    /**
     * Removes an environment and everything logged in inside it.
     *
     * Callers must check [PhormiEnvironmentPolicy.refusal] with a fresh tab count
     * first: this only reports whether the WebView let go of the profile.
     */
    fun delete(name: String): Boolean {
        val normalized = normalize(name)
        if (normalized == DEFAULT_ENVIRONMENT || normalized == GHOST_ENVIRONMENT || !isSupported()) return false
        return runCatching { ProfileStore.getInstance().deleteProfile(normalized) }.getOrDefault(false)
    }

    private fun tabsPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(TABS_PREFS, Context.MODE_PRIVATE)

    private fun stamps(context: Context): Map<String, Long> {
        val raw = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE).getString(LAST_USED, "{}") ?: "{}"
        val obj = runCatching { org.json.JSONObject(raw) }.getOrElse { org.json.JSONObject() }
        val stamps = linkedMapOf<String, Long>()
        obj.keys().forEach { key -> stamps[normalize(key)] = obj.optLong(key, 0L) }
        return stamps
    }

    private fun writeStamps(context: Context, stamps: Map<String, Long>) {
        val obj = org.json.JSONObject()
        stamps.forEach { (name, millis) -> obj.put(name, millis) }
        context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit().putString(LAST_USED, obj.toString()).apply()
    }
}
