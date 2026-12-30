package com.uong.phormi

import android.content.Context

/** Browser appearance and gesture settings shared by the chrome and settings screen. */
object PhormiBrowserPreferences {
    const val STORE = "phormi_tabs"
    const val TEXT_ZOOM = "browser_text_zoom"
    const val BOTTOM_TOOLBAR = "browser_bottom_toolbar"
    const val PULL_TO_REFRESH = "pull_to_refresh"
    /** Optional sensor override for fullscreen websites in the normal browser. */
    const val FULLSCREEN_SENSOR_ROTATION = "fullscreen_sensor_rotation"
    const val TAB_RETENTION = "tab_retention"
    /** The engine the omnibox and a Ghost window both search with: one key, one choice. */
    const val SEARCH_PROVIDER = "search_provider"
    const val DEFAULT_SEARCH_PROVIDER = "Google"
    /** Online completions send partial search text to the selected provider. */
    const val ONLINE_SEARCH_SUGGESTIONS = "online_search_suggestions"
    /** Turning JavaScript off is a security choice that follows the user into a private window. */
    const val JAVASCRIPT = "security_javascript"

    fun liveTabBudget(context: Context): Int {
        val memory = (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getInt("live_tab_budget", if (memory >= 256) 6 else 3).coerceIn(2, 8)
    }

    fun textZoom(context: Context): Int = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getInt(TEXT_ZOOM, 100).coerceIn(80, 200)

    // One chrome layer by default. The bottom bar remains available as an opt-in
    // setting; showing both permanently duplicated back/forward/AI/downloads.
    fun showBottomToolbar(context: Context): Boolean = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getBoolean(BOTTOM_TOOLBAR, false)

    fun searchProvider(context: Context): String = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getString(SEARCH_PROVIDER, DEFAULT_SEARCH_PROVIDER) ?: DEFAULT_SEARCH_PROVIDER

    fun javaScriptEnabled(context: Context): Boolean = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getBoolean(JAVASCRIPT, true)

    fun fullscreenSensorRotation(context: Context): Boolean = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getBoolean(FULLSCREEN_SENSOR_ROTATION, false)

    // An accidental swipe on a long page should not reload and discard form state.
    fun pullToRefresh(context: Context): Boolean = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        .getBoolean(PULL_TO_REFRESH, false)
}
