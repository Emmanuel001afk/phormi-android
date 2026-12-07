package com.uong.phormi

/**
 * Pure decision rules for tab groups.
 *
 * Groups already had a complete manager behind them - name, task note, six colours, a
 * member picker, reorder, open, close, collapse, filter, site-lock scope - and almost no
 * presence in the browser. Exactly one behaviour consulted them: a three-finger swipe
 * cycled the group's tabs instead of all tabs. So a grouped tab and an ungrouped tab were
 * pixel-identical, a tab opened from inside a group landed outside it (a group could only
 * ever shrink), the gesture re-read and re-parsed the stored groups once per tab in the
 * middle of the swipe and then stopped dead at the last member, and a group whose tabs had
 * all been closed stayed in every list forever.
 *
 * These rules are the parts that decide something, so they can be pinned on a plain JVM:
 * which group a new tab joins ([inheritedGroup]), what the browser says about the group the
 * open tab is in ([badge]), how a chip shows its group ([chip]), which tab a swipe moves to
 * ([swipeTarget], [pool]), when a group has become a husk ([reconcile]), and what tapping
 * the group badge offers ([actions]).
 */
object PhormiTabGroupPolicy {
    /** Same glyph as the menu entry, so the badge reads as the feature it belongs to. */
    const val BADGE_GLYPH = "▦"

    /** How far a swipe has to travel before it counts, in pixels of raw touch delta. */
    const val SWIPE_THRESHOLD_PX = 120f

    /**
     * Which group a new tab joins, or null when it joins none.
     *
     * A tab born from a page - `window.open`, `target=_blank`, or a link opened in a new
     * or background tab - names the tab it came from and joins that tab's group, which is
     * how a group grows instead of only shrinking. An explicit New tab names no opener
     * and stays out of every group: it is a fresh start, and dragging every new tab into
     * whatever group happened to be active would make groups meaningless. A Ghost tab
     * never joins one, because it is forgotten when it closes and a group outlives it.
     *
     * `groupIdByTab` is the browser's cached group map, so this costs no storage read.
     */
    fun inheritedGroup(openerTabId: Int?, groupIdByTab: Map<Int, String>, ghost: Boolean): String? {
        if (ghost) return null
        val opener = openerTabId?.takeIf { it > 0 } ?: return null
        return groupIdByTab[opener]?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** What the browser says about the group the open tab is in. */
    data class Badge(val text: String, val description: String, val visible: Boolean)

    private val HIDDEN_BADGE = Badge("", "", false)

    /**
     * The badge names the active tab's group and stays hidden when it has none.
     *
     * As with environments, an absent badge means the ordinary case, so it appears only
     * when it says something.
     */
    fun badge(groupName: String?, memberCount: Int): Badge {
        val name = groupName?.trim().orEmpty()
        if (name.isEmpty()) return HIDDEN_BADGE
        return Badge(
            text = "$BADGE_GLYPH $name",
            description = "$name group, ${PhormiTabOverview.countLabel(memberCount)}. Tap for group actions.",
            visible = true
        )
    }

    /** How a tab chip shows its group: a ring colour, and what a screen reader adds. */
    data class Chip(val tintIndex: Int?, val spokenSuffix: String)

    private val PLAIN_CHIP = Chip(null, "")

    /**
     * A ring in the group's colour, because a chip is 30dp tall and already carries an
     * icon, a title and a close button: there is no room for a group name, and a shared
     * colour is enough to see which chips belong together. Ungrouped tabs keep the plain
     * border, so the ring means something.
     *
     * The spoken suffix is the part that does not fit visually - without it a screen
     * reader user gets no group at all.
     */
    fun chip(groupName: String?, colorIndex: Int): Chip {
        val name = groupName?.trim().orEmpty()
        if (name.isEmpty()) return PLAIN_CHIP
        return Chip(colorIndex, ", $name group")
    }

    /**
     * The tabs a swipe cycles: the active tab's group when it has one, every tab
     * otherwise.
     *
     * A group holding only the active tab falls back to every tab. Cycling a pool of one
     * is the dead gesture this replaces, and leaving the group's scope is more useful
     * than doing nothing - the badge still says which group the tab belongs to.
     */
    fun pool(tabIds: List<Int>, groupIdByTab: Map<Int, String>, activeTabId: Int): List<Int> {
        val active = groupIdByTab[activeTabId]?.trim().orEmpty()
        if (active.isEmpty()) return tabIds
        val members = tabIds.filter { groupIdByTab[it]?.trim() == active }
        return if (members.size < 2) tabIds else members
    }

    /**
     * Which tab a three-finger swipe moves to, or null when there is nowhere to go.
     *
     * It wraps. The old code indexed one past the end of the pool and silently did
     * nothing, so a swipe at the last tab of a group was a gesture that appeared broken
     * rather than one that came back round to the first.
     */
    fun swipeTarget(tabIds: List<Int>, groupIdByTab: Map<Int, String>, activeTabId: Int, forward: Boolean): Int? {
        val cycle = pool(tabIds, groupIdByTab, activeTabId)
        val current = cycle.indexOf(activeTabId)
        if (current < 0 || cycle.size < 2) return null
        val next = if (forward) (current + 1) % cycle.size else (current - 1 + cycle.size) % cycle.size
        return cycle[next]
    }

    /** What pruning a group against the live tabs leaves behind. */
    data class Reconciliation(val tabIds: List<Int>, val retire: Boolean)

    /**
     * Drops closed tabs from a group and decides whether what is left is a husk.
     *
     * A group whose last tab closed is retired, the way a group disappears with its last
     * tab elsewhere: otherwise the list fills with names that filter to nothing and the
     * overview offers chips for groups with no tabs in them.
     *
     * Two cases are deliberately kept. A group that was created and has never held a tab
     * stays, because creating one and then adding tabs is the normal way to build a
     * group, and retiring it would make that impossible. And nothing is retired when the
     * caller knows no live tabs at all: an empty live set means "not loaded yet", not
     * "every tab closed", and acting on that reading would delete every group at once.
     */
    fun reconcile(storedTabIds: List<Int>, liveTabIds: Set<Int>): Reconciliation {
        // Nothing is known about live tabs, so nothing is known about these members:
        // filtering against an empty set would empty every group in the browser at once.
        if (liveTabIds.isEmpty()) return Reconciliation(storedTabIds.distinct(), false)
        val kept = storedTabIds.filter { liveTabIds.contains(it) }.distinct()
        return Reconciliation(kept, retire = storedTabIds.isNotEmpty() && kept.isEmpty())
    }

    /** Group actions the badge offers, by id. */
    const val ACTION_ADD_TAB = "add_tab"
    const val ACTION_MOVE_TAB = "move_tab"
    const val ACTION_REMOVE_TAB = "remove_tab"
    const val ACTION_CLOSE_GROUP = "close_group"
    const val ACTION_MANAGE = "manage_groups"

    data class Action(val id: String, val label: String)

    /**
     * What tapping the group badge offers.
     *
     * Only actions that are true of this tab: a tab in a group can be moved out of it or
     * taken with the group, a tab in none can be added to one. Managing groups - the
     * colours, the note, the member picker, the order - stays on the group screen, which
     * already does it properly, rather than being copied into a dialog.
     */
    fun actions(groupName: String?, memberCount: Int): List<Action> {
        val name = groupName?.trim().orEmpty()
        if (name.isEmpty()) {
            return listOf(
                Action(ACTION_ADD_TAB, "Add this tab to a group"),
                Action(ACTION_MANAGE, "Manage groups")
            )
        }
        val count = PhormiTabOverview.countLabel(memberCount)
        return listOf(
            Action(ACTION_MOVE_TAB, "Move this tab to another group"),
            Action(ACTION_REMOVE_TAB, "Remove this tab from $name"),
            Action(ACTION_CLOSE_GROUP, "Close $name's $count"),
            Action(ACTION_MANAGE, "Manage groups")
        )
    }

    /**
     * A group name as the user typed it, or null when it cannot be used.
     *
     * Blank is refused rather than silently renamed: a group called "New group" that the
     * user never named is indistinguishable from the next one, and the badge would say so
     * in the address bar of every tab in it.
     */
    fun nameProblem(proposed: String?, existing: Collection<String>): String? {
        val name = proposed?.trim().orEmpty()
        if (name.isEmpty()) return "Enter a name for the group."
        if (name.length > MAX_NAME_LENGTH) return "Use $MAX_NAME_LENGTH characters or fewer."
        val clash = existing.firstOrNull { it.equals(name, ignoreCase = true) }
        if (clash != null) return "A group named $clash already exists."
        return null
    }

    /** Long enough for a real task name, short enough to survive a phone-width badge. */
    const val MAX_NAME_LENGTH = 40
}
