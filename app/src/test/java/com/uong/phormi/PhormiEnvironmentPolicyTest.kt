package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Browsing environments are a privacy feature: each one holds its own logins, so the
 * cost of a wrong answer is acting on a page under an identity the user did not mean.
 * These rules are pure, which is why they can be pinned here on a plain JVM instead of
 * being discovered on a device.
 */
class PhormiEnvironmentPolicyTest {
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val now = 1_800_000_000_000L

    // --- which environments exist -------------------------------------------------

    @Test fun `an unsupported WebView offers exactly one environment`() {
        // Offering a choice that cannot be honoured is how a user ends up believing a
        // tab is isolated when it is not.
        assertEquals(listOf("Default"), PhormiEnvironmentPolicy.environments(listOf("Work", "Personal"), supported = false))
        assertEquals(listOf("Default"), PhormiEnvironmentPolicy.environments(emptyList(), supported = false))
    }

    @Test fun `the default environment is first, whatever order the store returns`() {
        val names = PhormiEnvironmentPolicy.environments(listOf("zulu", "Alpha", "mid"), supported = true)
        assertEquals(listOf("Default", "Alpha", "mid", "zulu"), names)
    }

    @Test fun `a stored profile name is trimmed before it is offered`() {
        // The real defect: the environments screen trimmed names and the in-browser
        // chooser did not, so " Work " sorted and compared differently in each.
        val names = PhormiEnvironmentPolicy.environments(listOf("  Work ", "Work"), supported = true)
        assertEquals(listOf("Default", "Work"), names)
    }

    @Test fun `blank and null profile names collapse into the default`() {
        assertEquals(
            listOf("Default"),
            PhormiEnvironmentPolicy.environments(listOf(null, "", "   "), supported = true)
        )
    }

    @Test fun `ghost is never offered as a choice`() {
        // Ghost is what a Ghost tab uses; it is not something to switch a tab into.
        val names = PhormiEnvironmentPolicy.environments(listOf("Ghost", "ghost", "Work"), supported = true)
        assertEquals(listOf("Default", "Work"), names)
        assertTrue(PhormiEnvironmentPolicy.isGhost("Ghost"))
        assertTrue(PhormiEnvironmentPolicy.isGhost("  ghost "))
        assertFalse(PhormiEnvironmentPolicy.isGhost("Work"))
    }

    @Test fun `normalize keeps the default for anything unusable`() {
        assertEquals("Default", PhormiEnvironmentPolicy.normalize(null))
        assertEquals("Default", PhormiEnvironmentPolicy.normalize("   "))
        assertEquals("Work", PhormiEnvironmentPolicy.normalize(" Work "))
        assertTrue(PhormiEnvironmentPolicy.isDefault(null))
        assertTrue(PhormiEnvironmentPolicy.isManaged("Work"))
        assertFalse(PhormiEnvironmentPolicy.isManaged("Ghost"))
        assertFalse(PhormiEnvironmentPolicy.isManaged("Default"))
    }

    // --- what the list says about each environment --------------------------------

    private fun rows(
        names: List<String> = listOf("Default", "Work"),
        openTabs: Map<String, Int> = emptyMap(),
        lastUsed: Map<String, Long> = emptyMap(),
        launcher: String? = "Default",
        newTabs: String? = "Default"
    ) = PhormiEnvironmentPolicy.rows(names, openTabs, lastUsed, launcher, newTabs, now)

    @Test fun `a row counts the tabs that belong to its environment`() {
        val rows = rows(openTabs = mapOf("Work" to 3, "Default" to 1))
        assertEquals(3, rows.first { it.name == "Work" }.tabCount)
        assertEquals(1, rows.first { it.name == "Default" }.tabCount)
        assertTrue(rows.first { it.name == "Work" }.summary.startsWith("3 tabs"))
    }

    @Test fun `counts are matched after normalizing, so a padded key still lands`() {
        val rows = rows(openTabs = mapOf("  Work " to 2))
        assertEquals(2, rows.first { it.name == "Work" }.tabCount)
    }

    @Test fun `an environment with no tabs counts zero, not missing`() {
        val row = rows().first { it.name == "Work" }
        assertEquals(0, row.tabCount)
        assertTrue(row.summary.startsWith("0 tabs"))
    }

    @Test fun `a row says when the launcher opens in it, and nothing else claims that mark`() {
        val chosen = rows(launcher = "Work").first { it.name == "Work" }
        val other = rows(launcher = "Work").first { it.name == "Default" }
        assertTrue(chosen.launcherTarget)
        assertTrue("the launcher target must say so on the row",
            chosen.summary.endsWith("the launcher opens here"))
        assertFalse(other.launcherTarget)
        assertFalse(other.summary.contains("launcher"))
    }

    @Test fun `a row says when every new tab uses it, which is the louder of the two choices`() {
        val standing = rows(newTabs = "Work").first { it.name == "Work" }
        assertTrue(standing.newTabTarget)
        // Named first: it is the choice that changes what the browser does with this screen
        // closed, so it is the one the row has to be read as.
        assertTrue(standing.summary.contains("new tabs open here"))
        assertFalse("the launcher target is a different choice with a different mark",
            standing.summary.contains("the launcher opens here"))
    }

    @Test fun `default cannot be the standing new tab choice, so it never claims the mark`() {
        // "New tabs open in Default" is the absence of a choice. Saying it on the row would
        // read as something the user had set.
        assertFalse(rows(newTabs = "Default").first { it.name == "Default" }.newTabTarget)
        assertFalse(rows(newTabs = "Default").first { it.name == "Default" }.summary.contains("new tabs"))
    }

    @Test fun `a row chosen for both says both, and neither mark hides the other`() {
        val both = rows(launcher = "Work", newTabs = "Work").first { it.name == "Work" }
        assertTrue(both.launcherTarget && both.newTabTarget)
        assertTrue(both.summary.contains("new tabs open here"))
        assertTrue(both.summary.contains("the launcher opens here"))
    }

    // --- which environment a new tab is born into ----------------------------------

    @Test fun `a new tab opens in default unless something specific was asked for`() {
        // The regression this pins: the launcher target used to be that "something", so one
        // tap on the environments screen decided the identity of every tab the browser
        // opened afterwards.
        assertEquals("Default", PhormiEnvironmentPolicy.newTabEnvironment(null, null, null))
        assertEquals("Default", PhormiEnvironmentPolicy.newTabEnvironment("", "", ""))
    }

    @Test fun `an explicit request wins, because it names this tab`() {
        assertEquals("Work", PhormiEnvironmentPolicy.newTabEnvironment("Work", "Home", "Shop"))
        assertEquals("Work", PhormiEnvironmentPolicy.newTabEnvironment("  Work  ", null, null))
    }

    @Test fun `a standing choice the user made beats what the opener was doing`() {
        assertEquals("Work", PhormiEnvironmentPolicy.newTabEnvironment(null, "Work", "Shop"))
    }

    @Test fun `a tab born from a page keeps that page's identity`() {
        // A link opened from a signed-in page has to arrive signed in, or the feature that
        // separates identities breaks the flow it exists for.
        assertEquals("Shop", PhormiEnvironmentPolicy.newTabEnvironment(null, null, "Shop"))
        assertEquals("Default", PhormiEnvironmentPolicy.newTabEnvironment(null, null, "Default"))
    }

    @Test fun `ghost is not a choice anyone can make for a tab`() {
        assertEquals("Ghost", PhormiEnvironmentPolicy.newTabEnvironment("Work", "Work", "Work", ghost = true))
    }

    @Test fun `default and ghost are not standing choices, only named environments are`() {
        // Otherwise "new tabs open in Default" would be stored as a choice and survive the
        // environment it was meant to describe.
        assertEquals("Shop", PhormiEnvironmentPolicy.newTabEnvironment(null, "Default", "Shop"))
        assertEquals("Shop", PhormiEnvironmentPolicy.newTabEnvironment(null, "Ghost", "Shop"))
    }

    // --- what may be deleted ------------------------------------------------------

    @Test fun `delete is refused while tabs are open, and the refusal names the count`() {
        // WebView only refuses while a live WebView holds the profile. With the browser
        // backgrounded the tabs are merely persisted, and they would be restored into
        // the environment that was just deleted.
        val refusal = PhormiEnvironmentPolicy.refusal("Work", 2)
        assertEquals("Close 2 tabs in Work first, then delete it.", refusal)
        assertEquals("Close 1 tab in Work first, then delete it.", PhormiEnvironmentPolicy.refusal("Work", 1))
        assertTrue(rows(openTabs = mapOf("Work" to 1)).first { it.name == "Work" }.let { !it.deletable })
    }

    @Test fun `a delete that only tabs are blocking offers the action that unblocks it`() {
        // The refusal above is the rule; this is what the screen does with it. Telling the
        // user to close tabs from a screen that cannot see them - while the browser kept
        // opening new ones in the same environment - made deleting impossible in practice.
        val plan = PhormiEnvironmentPolicy.deletePlan("Work", 2)
        assertNull(plan.refusal)
        assertEquals(2, plan.tabsToClose)
        assertEquals("Close 2 tabs and delete", plan.action)
        assertTrue("the confirmation has to say the tabs go too", plan.warning.contains("close with it"))
        assertTrue(plan.warning.contains("cookies"))
        assertTrue(plan.warning.contains("saved logins"))
    }

    @Test fun `a delete with nothing open just deletes`() {
        val plan = PhormiEnvironmentPolicy.deletePlan("Work", 0)
        assertNull(plan.refusal)
        assertEquals(0, plan.tabsToClose)
        assertEquals("Delete", plan.action)
        assertFalse(plan.warning.contains("close with it"))
    }

    @Test fun `default and ghost have no action to offer, only the reason`() {
        for (name in listOf("Default", "Ghost")) {
            val plan = PhormiEnvironmentPolicy.deletePlan(name, 3)
            assertNotNull(plan.refusal)
            assertNull("nothing can be offered for an environment that cannot be deleted", plan.action)
            assertEquals("an unblockable delete must not claim it will close tabs", 0, plan.tabsToClose)
        }
    }

    @Test fun `the platform refusing is worded as the platform, not as this browser's rule`() {
        val held = PhormiEnvironmentPolicy.platformFailure("Work", supported = true)
        assertTrue("it names whose refusal this is", held.contains("Android's WebView"))
        assertFalse("and does not send the user to close tabs that are already closed",
            held.contains("Close"))
        val unsupported = PhormiEnvironmentPolicy.platformFailure("Work", supported = false)
        assertTrue(unsupported.contains("cannot hold separate environments"))
    }

    @Test fun `an idle named environment may be deleted`() {
        assertNull(PhormiEnvironmentPolicy.refusal("Work", 0))
        val row = rows().first { it.name == "Work" }
        assertTrue(row.deletable)
        assertNull(row.refusal)
    }

    @Test fun `default and ghost are never deletable, however idle they are`() {
        assertTrue(PhormiEnvironmentPolicy.refusal("Default", 0)!!.contains("cannot be deleted"))
        assertTrue(PhormiEnvironmentPolicy.refusal("Ghost", 0)!!.contains("forgotten when they close"))
        assertTrue(rows().first { it.name == "Default" }.let { !it.deletable })
    }

    // --- last used ----------------------------------------------------------------

    @Test fun `last used reads as an age, not a timestamp`() {
        assertEquals("never used", PhormiEnvironmentPolicy.lastUsedLabel(null, now))
        assertEquals("never used", PhormiEnvironmentPolicy.lastUsedLabel(0L, now))
        assertEquals("used just now", PhormiEnvironmentPolicy.lastUsedLabel(now - 5_000L, now))
        assertEquals("used 1 minute ago", PhormiEnvironmentPolicy.lastUsedLabel(now - minute, now))
        assertEquals("used 5 minutes ago", PhormiEnvironmentPolicy.lastUsedLabel(now - 5 * minute, now))
        assertEquals("used 1 hour ago", PhormiEnvironmentPolicy.lastUsedLabel(now - hour, now))
        assertEquals("used 3 days ago", PhormiEnvironmentPolicy.lastUsedLabel(now - 3 * day, now))
    }

    @Test fun `a stamp in the future is just now, not a negative age`() {
        // The clock can move backwards; "-4 days ago" would be shown to the user.
        assertEquals("used just now", PhormiEnvironmentPolicy.lastUsedLabel(now + 2 * day, now))
    }

    @Test fun `the summary joins the count and the age`() {
        assertEquals("2 tabs · used 3 days ago", PhormiEnvironmentPolicy.summary(2, now - 3 * day, now))
        assertEquals("0 tabs · never used", PhormiEnvironmentPolicy.summary(0, null, now))
    }

    // --- what the browser chrome says ---------------------------------------------

    @Test fun `the badge names the environment the tab is really using`() {
        val badge = PhormiEnvironmentPolicy.badge("Work", supported = true)
        assertTrue(badge.visible)
        assertEquals("◎ Work", badge.text)
        assertTrue(badge.description.contains("Work"))
        assertTrue("the badge must say it is tappable", badge.description.contains("Tap"))
    }

    @Test fun `the badge is hidden for the default environment`() {
        // Nearly every tab is Default; a permanent pill would be noise the user learns
        // to ignore, and the moment it changes is the moment it matters.
        val hidden = PhormiEnvironmentPolicy.badge("Default", supported = true)
        assertFalse(hidden.visible)
        assertEquals("", hidden.text)
        assertFalse(PhormiEnvironmentPolicy.badge(null, supported = true).visible)
        assertFalse(PhormiEnvironmentPolicy.badge("   ", supported = true).visible)
    }

    @Test fun `the badge is hidden when environments cannot exist at all`() {
        assertFalse(PhormiEnvironmentPolicy.badge("Work", supported = false).visible)
    }

    @Test fun `a padded profile name still badges`() {
        assertEquals("◎ Work", PhormiEnvironmentPolicy.badge("  Work ", supported = true).text)
    }

    @Test fun `ghost tabs badge too, because they are the identity that matters most`() {
        val badge = PhormiEnvironmentPolicy.badge("Ghost", supported = true)
        assertTrue(badge.visible)
        assertEquals("◎ Ghost", badge.text)
    }

    // --- which names may be created -----------------------------------------------

    @Test fun `a usable name has no problem`() {
        assertNull(PhormiEnvironmentPolicy.nameProblem("Work", listOf("Default", "Personal")))
        assertNull(PhormiEnvironmentPolicy.nameProblem("  Client A  ", listOf("Default")))
        assertNull(PhormiEnvironmentPolicy.nameProblem("client-2.example", listOf("Default")))
    }

    @Test fun `reserved, blank and overlong names are refused with a reason`() {
        assertTrue(PhormiEnvironmentPolicy.nameProblem("   ", listOf("Default"))!!.contains("Enter a name"))
        assertTrue(PhormiEnvironmentPolicy.nameProblem("Default", listOf())!!.contains("every tab starts"))
        assertTrue(PhormiEnvironmentPolicy.nameProblem("ghost", listOf())!!.contains("forgotten when they close"))
        val long = "e".repeat(PhormiEnvironmentPolicy.MAX_NAME_LENGTH + 1)
        assertTrue(PhormiEnvironmentPolicy.nameProblem(long, listOf())!!.contains("characters or fewer"))
        // Exactly at the limit is fine.
        assertNull(PhormiEnvironmentPolicy.nameProblem("e".repeat(PhormiEnvironmentPolicy.MAX_NAME_LENGTH), listOf()))
    }

    @Test fun `a name that only differs in case is refused`() {
        // WebView profile names are case-sensitive, so "work" beside "Work" would be
        // two environments no user can tell apart in a list.
        val problem = PhormiEnvironmentPolicy.nameProblem("work", listOf("Default", "Work"))
        assertEquals("An environment named Work already exists.", problem)
    }

    @Test fun `characters that would land in a profile directory are refused`() {
        for (name in listOf("../escape", "a/b", "a\\b", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b", "a\u0000b")) {
            val problem = PhormiEnvironmentPolicy.nameProblem(name, listOf("Default"))
            assertTrue("expected a refusal for $name", problem != null && problem.contains("Avoid"))
        }
    }

    // --- what the 30 day cleanup may retire ---------------------------------------

    private val names = listOf("Default", "Ghost", "Work", "Personal")

    @Test fun `only a dated, idle, unprotected environment is retired`() {
        val old = now - 40 * day
        val recent = now - 2 * day
        val expired = PhormiEnvironmentPolicy.expired(
            names = names,
            lastUsedMillis = mapOf("Work" to old, "Personal" to recent),
            protectedNames = emptySet(),
            now = now
        )
        assertEquals(listOf("Work"), expired)
    }

    @Test fun `an environment open in a tab is never retired, however old it is`() {
        val expired = PhormiEnvironmentPolicy.expired(
            names = names,
            lastUsedMillis = mapOf("Work" to now - 400 * day),
            protectedNames = listOf("Work"),
            now = now
        )
        assertEquals(emptyList<String>(), expired)
    }

    @Test fun `default and ghost are never retired even when ancient`() {
        val ancient = now - 900 * day
        val expired = PhormiEnvironmentPolicy.expired(
            names = names,
            lastUsedMillis = mapOf("Default" to ancient, "Ghost" to ancient),
            protectedNames = emptySet(),
            now = now
        )
        assertEquals(emptyList<String>(), expired)
    }

    @Test fun `protection is matched after normalizing`() {
        val expired = PhormiEnvironmentPolicy.expired(
            names = names,
            lastUsedMillis = mapOf("Work" to now - 400 * day),
            protectedNames = listOf("  Work "),
            now = now
        )
        assertEquals(emptyList<String>(), expired)
    }

    @Test fun `an undated environment is adopted, not retired on the spot`() {
        // The screen promises retirement after 30 days of inactivity. An environment
        // with no stamp could never satisfy that promise, so it is dated from the first
        // time it is seen instead of being deleted for being new.
        val adopted = PhormiEnvironmentPolicy.adoptMissing(names, mapOf("Personal" to now - day), now)
        assertEquals(now, adopted["Work"])
        assertEquals(now - day, adopted["Personal"])
        // Default and Ghost are not managed, so they are left alone.
        assertNull(adopted["Default"])
        assertNull(adopted["Ghost"])
        val expired = PhormiEnvironmentPolicy.expired(names, adopted, emptySet(), now)
        assertEquals(emptyList<String>(), expired)
        // Eligible only after a full idle period measured from the adoption, and not
        // one day early.
        assertEquals(emptyList<String>(), PhormiEnvironmentPolicy.expired(names, adopted, emptySet(), now + 29 * day))
        assertEquals(listOf("Work", "Personal"), PhormiEnvironmentPolicy.expired(names, adopted, emptySet(), now + 31 * day))
    }

    @Test fun `adoption keeps an existing stamp`() {
        val stamps = mapOf("Work" to now - 10 * day, "Personal" to now - day)
        assertEquals(stamps, PhormiEnvironmentPolicy.adoptMissing(names, stamps, now))
    }

    @Test fun `the expiry window is 30 days`() {
        assertEquals(30L, PhormiEnvironmentPolicy.EXPIRY_DAYS)
        val justInside = now - 29 * day
        val justOutside = now - 31 * day
        assertEquals(
            emptyList<String>(),
            PhormiEnvironmentPolicy.expired(names, mapOf("Work" to justInside), emptySet(), now)
        )
        assertEquals(
            listOf("Work"),
            PhormiEnvironmentPolicy.expired(names, mapOf("Work" to justOutside), emptySet(), now)
        )
    }
}
