package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

/**
 * Group rules, pinned on a plain JVM.
 *
 * The management side of groups was already complete; what was missing was any of it
 * showing up in the browser, and a gesture that only worked inside a group. These are the
 * decisions behind both, so a regression here is a caught test rather than a browser that
 * quietly stops saying which group a tab is in.
 */
class PhormiTabGroupPolicyTest {

    // --- a new tab joins the group it was born from ------------------------------------

    @Test fun `a tab opened from a page joins that page's group`() {
        val grouped = mapOf(7 to "work", 8 to "reading")
        assertEquals("work", PhormiTabGroupPolicy.inheritedGroup(7, grouped, ghost = false))
        assertEquals("reading", PhormiTabGroupPolicy.inheritedGroup(8, grouped, ghost = false))
    }

    @Test fun `a tab opened from an ungrouped page joins nothing`() {
        assertNull(PhormiTabGroupPolicy.inheritedGroup(9, mapOf(7 to "work"), ghost = false))
    }

    @Test fun `an explicit new tab has no opener and joins nothing`() {
        assertNull(PhormiTabGroupPolicy.inheritedGroup(null, mapOf(7 to "work"), ghost = false))
    }

    @Test fun `a ghost tab never joins a group that would outlive it`() {
        assertNull(PhormiTabGroupPolicy.inheritedGroup(7, mapOf(7 to "work"), ghost = true))
    }

    @Test fun `an opener id that is not a tab joins nothing`() {
        val grouped = mapOf(7 to "work")
        assertNull(PhormiTabGroupPolicy.inheritedGroup(0, grouped, ghost = false))
        assertNull(PhormiTabGroupPolicy.inheritedGroup(-1, grouped, ghost = false))
    }

    @Test fun `a blank stored group id joins nothing`() {
        assertNull(PhormiTabGroupPolicy.inheritedGroup(7, mapOf(7 to "   "), ghost = false))
    }

    // --- the badge ---------------------------------------------------------------------

    @Test fun `the badge is hidden for a tab in no group`() {
        val none = PhormiTabGroupPolicy.badge(null, 0)
        assertFalse(none.visible)
        assertEquals("", none.text)
        assertFalse(PhormiTabGroupPolicy.badge("   ", 3).visible)
    }

    @Test fun `the badge names the group`() {
        val badge = PhormiTabGroupPolicy.badge("Research", 3)
        assertTrue(badge.visible)
        assertEquals("▦ Research", badge.text)
    }

    @Test fun `the badge says how many tabs the group holds`() {
        assertTrue(PhormiTabGroupPolicy.badge("Research", 1).description.contains("1 tab"))
        assertTrue(PhormiTabGroupPolicy.badge("Research", 4).description.contains("4 tabs"))
        assertTrue(PhormiTabGroupPolicy.badge("Research", 2).description.contains("Research"))
    }

    @Test fun `a padded group name is trimmed before it is shown`() {
        assertEquals("▦ Work", PhormiTabGroupPolicy.badge("  Work  ", 2).text)
    }

    // --- the chip ----------------------------------------------------------------------

    @Test fun `an ungrouped chip keeps the plain border and says nothing extra`() {
        val plain = PhormiTabGroupPolicy.chip(null, 3)
        assertNull(plain.tintIndex)
        assertEquals("", plain.spokenSuffix)
        assertNull(PhormiTabGroupPolicy.chip("  ", 3).tintIndex)
    }

    @Test fun `a grouped chip wears its group's colour`() {
        assertEquals(4, PhormiTabGroupPolicy.chip("Research", 4).tintIndex)
    }

    @Test fun `a grouped chip speaks its group, which the ring cannot`() {
        assertEquals(", Research group", PhormiTabGroupPolicy.chip("Research", 4).spokenSuffix)
    }

    // --- the three-finger swipe --------------------------------------------------------

    private val all = listOf(1, 2, 3, 4, 5)

    @Test fun `an ungrouped tab cycles every tab`() {
        assertEquals(all, PhormiTabGroupPolicy.pool(all, emptyMap(), 3))
    }

    @Test fun `a grouped tab cycles its own group, in tab order`() {
        val grouped = mapOf(1 to "work", 3 to "work", 5 to "work", 2 to "reading")
        assertEquals(listOf(1, 3, 5), PhormiTabGroupPolicy.pool(all, grouped, 3))
    }

    @Test fun `a group holding only the active tab falls back to every tab`() {
        // Cycling a pool of one is the dead gesture this replaces.
        val grouped = mapOf(1 to "solo", 2 to "work", 3 to "work")
        assertEquals(all, PhormiTabGroupPolicy.pool(all, grouped, 1))
    }

    @Test fun `a swipe walks forward through the group`() {
        val grouped = mapOf(1 to "work", 3 to "work", 5 to "work")
        assertEquals(3, PhormiTabGroupPolicy.swipeTarget(all, grouped, 1, forward = true))
        assertEquals(5, PhormiTabGroupPolicy.swipeTarget(all, grouped, 3, forward = true))
    }

    @Test fun `a swipe walks back through the group`() {
        val grouped = mapOf(1 to "work", 3 to "work", 5 to "work")
        assertEquals(3, PhormiTabGroupPolicy.swipeTarget(all, grouped, 5, forward = false))
        assertEquals(1, PhormiTabGroupPolicy.swipeTarget(all, grouped, 3, forward = false))
    }

    @Test fun `a swipe wraps instead of stopping dead at the last member`() {
        val grouped = mapOf(1 to "work", 3 to "work", 5 to "work")
        assertEquals(1, PhormiTabGroupPolicy.swipeTarget(all, grouped, 5, forward = true))
        assertEquals(5, PhormiTabGroupPolicy.swipeTarget(all, grouped, 1, forward = false))
    }

    @Test fun `an ungrouped swipe wraps through every tab`() {
        assertEquals(1, PhormiTabGroupPolicy.swipeTarget(all, emptyMap(), 5, forward = true))
        assertEquals(5, PhormiTabGroupPolicy.swipeTarget(all, emptyMap(), 1, forward = false))
    }

    @Test fun `a swipe has nowhere to go with one tab, or with a tab that is not open`() {
        assertNull(PhormiTabGroupPolicy.swipeTarget(listOf(1), emptyMap(), 1, forward = true))
        assertNull(PhormiTabGroupPolicy.swipeTarget(all, emptyMap(), 99, forward = true))
        assertNull(PhormiTabGroupPolicy.swipeTarget(emptyList(), emptyMap(), 1, forward = false))
    }

    @Test fun `the swipe threshold is a real distance, not a tap`() {
        assertTrue(PhormiTabGroupPolicy.SWIPE_THRESHOLD_PX > 0f)
    }

    // --- pruning and retirement --------------------------------------------------------

    @Test fun `pruning drops the tabs that closed`() {
        val kept = PhormiTabGroupPolicy.reconcile(listOf(1, 2, 3), setOf(1, 3, 9))
        assertEquals(listOf(1, 3), kept.tabIds)
        assertFalse(kept.retire)
    }

    @Test fun `a group whose last tab closed is retired`() {
        val husk = PhormiTabGroupPolicy.reconcile(listOf(2), setOf(1, 3))
        assertEquals(emptyList<Int>(), husk.tabIds)
        assertTrue(husk.retire)
    }

    @Test fun `a group that never held a tab is kept, because that is how one is built`() {
        val fresh = PhormiTabGroupPolicy.reconcile(emptyList(), setOf(1, 3))
        assertFalse(fresh.retire)
        assertEquals(emptyList<Int>(), fresh.tabIds)
    }

    @Test fun `nothing is retired when the caller knows no live tabs at all`() {
        // An empty live set means "not loaded yet", not "every tab closed"; acting on the
        // second reading would delete every group at once.
        val unknown = PhormiTabGroupPolicy.reconcile(listOf(1, 2), emptySet())
        assertEquals(listOf(1, 2), unknown.tabIds)
        assertFalse(unknown.retire)
    }

    @Test fun `pruning does not duplicate a tab that was stored twice`() {
        assertEquals(listOf(1), PhormiTabGroupPolicy.reconcile(listOf(1, 1, 1), setOf(1)).tabIds)
    }

    @Test fun `a group with nothing left is unchanged rather than retired twice`() {
        assertFalse(PhormiTabGroupPolicy.reconcile(emptyList(), emptySet()).retire)
    }

    // --- what the badge offers ---------------------------------------------------------

    @Test fun `a tab in no group can be added to one`() {
        val actions = PhormiTabGroupPolicy.actions(null, 0).map { it.id }
        assertEquals(listOf(PhormiTabGroupPolicy.ACTION_ADD_TAB, PhormiTabGroupPolicy.ACTION_MANAGE), actions)
    }

    @Test fun `a grouped tab can move, leave, or take the group with it`() {
        val actions = PhormiTabGroupPolicy.actions("Research", 3).map { it.id }
        assertEquals(
            listOf(
                PhormiTabGroupPolicy.ACTION_MOVE_TAB,
                PhormiTabGroupPolicy.ACTION_REMOVE_TAB,
                PhormiTabGroupPolicy.ACTION_CLOSE_GROUP,
                PhormiTabGroupPolicy.ACTION_MANAGE
            ),
            actions
        )
    }

    @Test fun `the actions name the group they act on`() {
        val labels = PhormiTabGroupPolicy.actions("Research", 3).map { it.label }
        assertTrue(labels.any { it.contains("Remove this tab from Research") })
        assertTrue(labels.any { it.contains("Close Research's 3 tabs") })
    }

    @Test fun `managing groups is always offered, and always last`() {
        assertEquals(PhormiTabGroupPolicy.ACTION_MANAGE, PhormiTabGroupPolicy.actions(null, 0).last().id)
        assertEquals(PhormiTabGroupPolicy.ACTION_MANAGE, PhormiTabGroupPolicy.actions("Work", 1).last().id)
    }

    @Test fun `every action id is distinct so a tap cannot run the wrong one`() {
        val ids = PhormiTabGroupPolicy.actions("Work", 2).map { it.id }
        assertEquals(ids.size, ids.distinct().size)
    }

    // --- names -------------------------------------------------------------------------

    @Test fun `a blank name is refused with the reason`() {
        assertEquals("Enter a name for the group.", PhormiTabGroupPolicy.nameProblem("", emptyList()))
        assertEquals("Enter a name for the group.", PhormiTabGroupPolicy.nameProblem("   ", emptyList()))
        assertEquals("Enter a name for the group.", PhormiTabGroupPolicy.nameProblem(null, emptyList()))
    }

    @Test fun `a name that cannot fit a phone badge is refused`() {
        val long = "a".repeat(PhormiTabGroupPolicy.MAX_NAME_LENGTH + 1)
        assertTrue(PhormiTabGroupPolicy.nameProblem(long, emptyList())!!.contains("40 characters"))
        assertNull(PhormiTabGroupPolicy.nameProblem("a".repeat(PhormiTabGroupPolicy.MAX_NAME_LENGTH), emptyList()))
    }

    @Test fun `a name that already exists is refused, whatever its case`() {
        val existing = listOf("Work", "Reading")
        assertEquals("A group named Work already exists.", PhormiTabGroupPolicy.nameProblem("work", existing))
        assertEquals("A group named Reading already exists.", PhormiTabGroupPolicy.nameProblem("READING ", existing))
    }

    @Test fun `a usable name is accepted`() {
        assertNull(PhormiTabGroupPolicy.nameProblem("House hunting", listOf("Work")))
    }
}
