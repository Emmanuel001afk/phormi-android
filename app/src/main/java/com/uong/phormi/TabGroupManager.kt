package com.uong.phormi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Tab groups persist by tab id, with colour, task note and collapsed state.
 *
 * The decisions - which group a new tab inherits, what a badge or a chip says, which tab
 * a swipe moves to, when a group has become a husk - live in [PhormiTabGroupPolicy] so they
 * can be pinned on a plain JVM. This class only stores and reads them.
 */
class TabGroupManager(context: Context) {
    data class Group(
        val id: String,
        var name: String,
        var color: Int,
        val tabIds: MutableList<Int> = mutableListOf(),
        var taskNote: String = "",
        var collapsed: Boolean = false
    )

    private val prefs = context.applicationContext.getSharedPreferences("phormi_tab_groups", Context.MODE_PRIVATE)
    private val key = "groups_v2"

    fun list(): MutableList<Group> {
        val out = mutableListOf<Group>()
        val raw = prefs.getString(key, null) ?: prefs.getString("groups_v1", "[]") ?: "[]"
        runCatching {
            val a = JSONArray(raw)
            val seen = mutableSetOf<String>()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                var id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                if (!seen.add(id)) id = UUID.randomUUID().toString().also { seen.add(it) }
                val g = Group(id, o.optString("name", "Group ${i + 1}").ifBlank { "Group ${i + 1}" },
                    o.optInt("color", i % COLOR_COUNT).coerceIn(0, COLOR_COUNT - 1),
                    taskNote = o.optString("taskNote", ""), collapsed = o.optBoolean("collapsed", false))
                o.optJSONArray("tabIds")?.let { ids ->
                    for (j in 0 until ids.length()) ids.optInt(j, 0).takeIf { it > 0 && it !in g.tabIds }?.let(g.tabIds::add)
                }
                out += g
            }
        }
        return out
    }

    /**
     * Creates a group, or returns null when the name cannot be used.
     *
     * A blank name used to be silently rewritten to "New group", which meant two groups
     * with the same name and a badge that said nothing; the reason is handed back so the
     * caller can say it instead.
     */
    fun create(name: String, color: Int? = null): Group? {
        val l = list()
        if (PhormiTabGroupPolicy.nameProblem(name, l.map { it.name }) != null) return null
        val g = Group(UUID.randomUUID().toString(), name.trim(), (color ?: l.size % COLOR_COUNT).coerceIn(0, COLOR_COUNT - 1))
        l += g; save(l); return g
    }

    /** Renames a group, or returns the reason the name cannot be used. */
    fun rename(id: String, name: String): String? {
        val l = list()
        if (l.none { it.id == id }) return "That group no longer exists."
        val problem = PhormiTabGroupPolicy.nameProblem(name, l.filter { it.id != id }.map { it.name })
        if (problem != null) return problem
        l.first { it.id == id }.name = name.trim()
        save(l)
        return null
    }

    fun setTaskNote(id: String, note: String) { list().also { it.firstOrNull { g -> g.id == id }?.taskNote = note.trim(); save(it) } }
    fun setColor(id: String, color: Int) { list().also { it.firstOrNull { g -> g.id == id }?.color = color.coerceIn(0, COLOR_COUNT - 1); save(it) } }
    fun setCollapsed(id: String, collapsed: Boolean) { list().also { it.firstOrNull { g -> g.id == id }?.collapsed = collapsed; save(it) } }
    fun delete(id: String) { save(list().filterNot { it.id == id }) }
    fun move(id: String, delta: Int) {
        val l = list(); val index = l.indexOfFirst { it.id == id }
        if (index < 0) return
        val target = (index + delta).coerceIn(0, l.lastIndex)
        if (target == index) return
        val item = l.removeAt(index); l.add(target, item); save(l)
    }

    fun assignTab(groupId: String, tabId: Int) { assignTabs(groupId, listOf(tabId)) }
    fun assignTabs(groupId: String, tabIds: Collection<Int>) {
        val ids = tabIds.filter { it > 0 }.distinct()
        if (ids.isEmpty()) return
        val groups = list()
        if (groups.none { it.id == groupId }) return
        groups.forEach { it.tabIds.removeAll(ids.toSet()) }
        groups.first { it.id == groupId }.let { group -> ids.forEach { if (it !in group.tabIds) group.tabIds.add(it) } }
        save(groups)
    }
    fun replaceMembers(groupId: String, tabIds: Collection<Int>) {
        val ids = tabIds.filter { it > 0 }.distinct().toMutableList()
        val groups = list()
        if (groups.none { it.id == groupId }) return
        groups.forEach { if (it.id != groupId) it.tabIds.removeAll(ids.toSet()) }
        groups.first { it.id == groupId }.let { it.tabIds.clear(); it.tabIds.addAll(ids) }
        save(groups)
    }
    fun unassignTab(tabId: Int) { val groups = list(); groups.forEach { it.tabIds.remove(tabId) }; save(groups) }
    fun unassignTabs(tabIds: Collection<Int>) { val ids = tabIds.toSet(); if (ids.isEmpty()) return; val groups = list(); groups.forEach { it.tabIds.removeAll(ids) }; save(groups) }

    /**
     * Drops closed tabs from every group and retires the groups that are left with
     * nothing but the name.
     *
     * Keeping the shell meant the group list, the overview's filter chips and the swipe
     * pool all advertised groups that could not show a single tab. [PhormiTabGroupPolicy.reconcile]
     * keeps the two cases that are not husks: a group that has never held a tab, and a
     * caller that knows no live tabs at all.
     */
    fun prune(knownTabIds: Collection<Int>) {
        val known = knownTabIds.toSet()
        val groups = list()
        var changed = false
        val kept = mutableListOf<Group>()
        groups.forEach { g ->
            val reconciled = PhormiTabGroupPolicy.reconcile(g.tabIds, known)
            if (reconciled.retire) { changed = true; return@forEach }
            if (reconciled.tabIds != g.tabIds.toList()) changed = true
            g.tabIds.clear(); g.tabIds.addAll(reconciled.tabIds)
            kept += g
        }
        if (changed) save(kept)
    }

    fun groupForTab(tabId: Int): Group? = list().firstOrNull { it.tabIds.contains(tabId) }
    fun groupForId(id: String): Group? = list().firstOrNull { it.id == id }

    /** A tab's group as the browser shows it. */
    data class TabGroupLabel(val groupId: String, val name: String, val colorIndex: Int)

    /**
     * Everything the browser shows about groups, from one read of the stored groups.
     *
     * The three-finger swipe used to build a [TabGroupManager] per tab inside the touch
     * handler and re-parse the stored groups each time, so the gesture did more work the
     * more tabs were open. The browser now reads once whenever membership changes and
     * serves the strip's rings, the badge and the swipe from this snapshot.
     */
    data class Snapshot(
        val labelByTab: Map<Int, TabGroupLabel> = emptyMap(),
        val tabIdsByGroup: Map<String, List<Int>> = emptyMap()
    ) {
        /** Group id by tab id, which is what the swipe policy cycles on. */
        val groupIdByTab: Map<Int, String> get() = labelByTab.mapValues { it.value.groupId }
    }

    fun snapshot(): Snapshot {
        val groups = list()
        return Snapshot(
            labelByTab = groups.flatMap { g ->
                g.tabIds.map { it to TabGroupLabel(g.id, g.name, g.color.coerceIn(0, COLOR_COUNT - 1)) }
            }.toMap(),
            tabIdsByGroup = groups.associate { it.id to it.tabIds.toList() }
        )
    }

    private fun save(groups: List<Group>) {
        val a = JSONArray()
        groups.forEach { g -> a.put(JSONObject().apply {
            put("id", g.id); put("name", g.name); put("color", g.color.coerceIn(0, COLOR_COUNT - 1))
            put("taskNote", g.taskNote); put("collapsed", g.collapsed)
            put("tabIds", JSONArray(g.tabIds.distinct()))
        }) }
        prefs.edit().putString(key, a.toString()).apply()
    }

    companion object { const val COLOR_COUNT = 6 }
}
