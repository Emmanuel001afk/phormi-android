package com.uong.phormi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/** Close tabs in their live owner without dismissing the overview. */
internal object PhormiTabOverviewClose {
    private var browser = WeakReference<MainActivity>(null)

    fun attach(activity: MainActivity) { browser = WeakReference(activity) }
    fun detach(activity: MainActivity) {
        if (browser.get() === activity) browser.clear()
    }

    fun close(context: Context, ids: Collection<Int>): Boolean {
        val requested = ids.filter { it > 0 }.distinct()
        if (requested.isEmpty()) return true
        val owner = browser.get()
        if (owner != null && !owner.isFinishing && !owner.isDestroyed) {
            return owner.closeTabsFromOverview(requested)
        }
        // Android can destroy the stopped browser while this Activity remains on screen. In
        // that case there are no live WebViews to close: remove IDs from the persisted snapshot
        // atomically, preserving every parallel field, so the tabs cannot reappear on restore.
        return closeFromSnapshot(context, requested)
    }

    private fun closeFromSnapshot(context: Context, requested: List<Int>): Boolean = runCatching {
        val prefs = context.getSharedPreferences("phormi_tabs", Context.MODE_PRIVATE)
        val ids = JSONArray(prefs.getString("tab_ids", "[]") ?: "[]")
        val urls = JSONArray(prefs.getString("tab_urls", "[]") ?: "[]")
        if (ids.length() != urls.length()) return@runCatching false
        val live = (0 until ids.length()).map { ids.optInt(it, -1) }.toMutableList()
        if (live.any { it <= 0 } || live.distinct().size != live.size) return@runCatching false
        var active = live.getOrNull(prefs.getInt("active_index", 0)) ?: live.firstOrNull()
        for (id in requested) {
            val index = live.indexOf(id)
            if (index < 0) continue
            live.removeAt(index)
            if (active == id) active = live.getOrNull(index) ?: live.lastOrNull()
        }
        val keep = live.toSet()
        // Like the live browser, keep one fresh tab after the last close. Without it a
        // recreated browser would create a blank tab and then a second one when the user
        // presses + New tab in the overview.
        val replacementId = if (live.isEmpty() && ids.length() > 0) {
            // Do not reuse a stale group member's ID: that would make the blank tab
            // appear in a group it was never assigned to.
            val reserved = (0 until ids.length()).map { ids.optInt(it, 0) }.toSet() +
                TabGroupManager(context).list().flatMap { it.tabIds }
            val maxId = reserved.maxOrNull() ?: 0
            if (maxId < Int.MAX_VALUE) maxId + 1 else {
                var candidate = 1
                while (candidate in reserved && candidate < Int.MAX_VALUE) candidate++
                if (candidate in reserved) return@runCatching false
                candidate
            }
        } else null
        if (replacementId != null) {
            live.add(replacementId)
            active = replacementId
        }
        val keys = mapOf(
            "tab_urls" to "about:blank", "tab_ids" to 0,
            "tab_titles" to "New tab", "tab_profiles" to "Default",
            "tab_last_used" to 0L, "tab_created_at" to 0L,
            "tab_webview_states" to "", "tab_scroll_positions" to 0,
            "tab_search_queries" to ""
        )
        val edit = prefs.edit()
        keys.forEach { (key, defaultValue) ->
            if (key != "tab_urls" && key != "tab_ids" && !prefs.contains(key)) return@forEach
            // Malformed stored data must not cause an unrelated tab's metadata to move.
            val input = JSONArray(prefs.getString(key, "[]") ?: "[]")
            val output = JSONArray()
            for (i in 0 until ids.length()) {
                if (ids.optInt(i, -1) in keep) {
                    val value = input.opt(i)
                    output.put(if (value == null || value == JSONObject.NULL) defaultValue else value)
                }
            }
            if (replacementId != null) {
                output.put(when (key) {
                    "tab_ids" -> replacementId
                    "tab_last_used", "tab_created_at" -> System.currentTimeMillis()
                    else -> defaultValue
                })
            }
            edit.putString(key, output.toString())
        }
        edit.putInt("active_index", live.indexOf(active).coerceAtLeast(0))
        if (!edit.commit()) return@runCatching false
        // The fresh ID does not collide with any group; the nonempty live list lets
        // prune retire groups whose last member was closed.
        TabGroupManager(context).prune(live)
        true
    }.getOrDefault(false)
}
