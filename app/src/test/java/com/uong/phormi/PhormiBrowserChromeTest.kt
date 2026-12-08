package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiBrowserChromeTest {
    private fun state(
        onHome: Boolean = false,
        wide: Boolean = false,
        blank: Boolean = false,
        bottom: Boolean = false,
        fullscreen: Boolean = false,
        splitLocked: Boolean = false,
        downloads: Int = 0,
        environment: String? = null,
        environmentSupported: Boolean = false,
        group: String? = null,
        groupMembers: Int = 0
    ) = PhormiBrowserChrome.State(
        onHome, wide, blank, bottom, fullscreen, splitLocked, downloads, environment, environmentSupported,
        group, groupMembers
    )

    @Test fun `phone top bar keeps Chrome order and a permanent refresh`() {
        val v = PhormiBrowserChrome.resolve(state())
        assertTrue(v.top)
        assertFalse(v.bottom)
        assertTrue(v.url)
        assertTrue(v.topBack)
        assertTrue(v.topForward)
        // The refresh control must exist on every phone screen size now.
        assertTrue(v.refresh)
        assertTrue(v.stop)
        assertTrue(v.newTab)
        assertFalse(v.topAi)
        assertFalse(v.topDownloads)
    }

    @Test fun `blank tab shows empty chrome instead of a reload arrow`() {
        val blank = PhormiBrowserChrome.resolve(state(blank = true))
        assertTrue(blank.refresh)
        assertFalse(blank.stop)
        val home = PhormiBrowserChrome.resolve(state(onHome = true))
        assertTrue(home.top)
        assertTrue(home.refresh)
        assertFalse(home.url)
    }

    @Test fun `fullscreen and split lock hide the chrome entirely`() {
        val fullscreen = PhormiBrowserChrome.resolve(state(wide = true, bottom = true, fullscreen = true))
        assertFalse(fullscreen.top)
        assertFalse(fullscreen.bottom)
        assertFalse(fullscreen.refresh)
        val locked = PhormiBrowserChrome.resolve(state(wide = true, splitLocked = true))
        assertFalse(locked.top)
        assertFalse(locked.refresh)
    }

    @Test fun `bottom bar owns back forward without removing the top row`() {
        val v = PhormiBrowserChrome.resolve(state(wide = true, bottom = true, downloads = 2))
        assertTrue(v.bottom)
        assertFalse(v.topBack)
        assertFalse(v.topForward)
        assertTrue(v.url)
        assertTrue(v.refresh)
        assertTrue(v.newTab)
        // Wide screens still get the strip and inline extras; the bottom bar only
        // owns Back/Forward, so nothing else is removed from the top row.
        assertTrue(v.tabStrip)
        assertTrue(v.topAi)
        assertTrue(v.topDownloads)
    }

    @Test fun `blank tab still exposes back forward and new tab`() {
        val v = PhormiBrowserChrome.resolve(state(blank = true))
        assertTrue(v.topBack)
        assertTrue(v.topForward)
        assertTrue(v.newTab)
        assertFalse(v.stop)
    }

    @Test fun `a cleared tab has an empty address, not the previous site`() {
        assertEquals("", PhormiBrowserChrome.addressText("about:blank", null))
        // A cleared tab is about:blank. A real URL is always shown, even if the local
        // search query was blanked - hiding a live page's address is the bug, not a fix.
        assertEquals("https://youtube.com", PhormiBrowserChrome.addressText("https://youtube.com", ""))
        // Nor may a stale local-search query outrank the live page's address.
        assertEquals("https://youtube.com", PhormiBrowserChrome.addressText("https://youtube.com", "old search"))
        assertEquals("", PhormiBrowserChrome.addressText("about:blank", ""))
        // The query is only a stand-in while there is no address to show.
        assertEquals("cats", PhormiBrowserChrome.addressText("about:blank", "cats"))
        assertEquals("cats", PhormiBrowserChrome.addressText(null, "cats"))
        assertEquals("", PhormiBrowserChrome.addressText(null, null))
        assertTrue(PhormiBrowserChrome.isBlankUrl("about:blank"))
        assertTrue(PhormiBrowserChrome.isBlankUrl(""))
        assertFalse(PhormiBrowserChrome.isBlankUrl("https://youtube.com"))
        assertEquals("example.com", PhormiBrowserChrome.tabLabel("New tab", "https://www.example.com/watch"))
        assertEquals("A video", PhormiBrowserChrome.tabLabel("A video", "https://www.example.com/watch"))
    }

    // --- the environment badge ----------------------------------------------------

    @Test fun `a named environment badges on a phone, where the tab strip does not exist`() {
        val phone = PhormiBrowserChrome.resolve(state(environment = "Work", environmentSupported = true))
        assertTrue(phone.environmentBadge)
        assertTrue("the badge must survive where the strip cannot", phone.url)
        assertFalse(phone.tabStrip)
        val wide = PhormiBrowserChrome.resolve(state(wide = true, environment = "Work", environmentSupported = true))
        assertTrue(wide.environmentBadge)
        assertTrue(wide.tabStrip)
    }

    @Test fun `the default environment does not badge`() {
        // Nearly every tab is Default; a permanent pill is noise the user learns to
        // ignore, and the moment it changes is the moment it matters.
        assertFalse(PhormiBrowserChrome.resolve(state(environment = "Default", environmentSupported = true)).environmentBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(environment = "  ", environmentSupported = true)).environmentBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(environment = null, environmentSupported = true)).environmentBadge)
        assertFalse(PhormiBrowserChrome.resolve(state()).environmentBadge)
    }

    @Test fun `an unsupported WebView never badges`() {
        // Without MULTI_PROFILE only Default can exist, so a badge would claim an
        // isolation the tab does not have.
        assertFalse(PhormiBrowserChrome.resolve(state(environment = "Work", environmentSupported = false)).environmentBadge)
    }

    @Test fun `the badge hides with the address field`() {
        val named = "Work"
        assertFalse(PhormiBrowserChrome.resolve(state(onHome = true, environment = named, environmentSupported = true)).environmentBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(fullscreen = true, environment = named, environmentSupported = true)).environmentBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(splitLocked = true, environment = named, environmentSupported = true)).environmentBadge)
    }

    @Test fun `a blank tab in a named environment still badges`() {
        // A new tab already belongs to the environment it is about to load in. Waiting
        // for the first commit would hide the identity on exactly the tab being started.
        assertTrue(PhormiBrowserChrome.resolve(state(blank = true, environment = "Work", environmentSupported = true)).environmentBadge)
    }

    @Test fun `a ghost tab badges as ghost`() {
        assertTrue(PhormiBrowserChrome.resolve(state(environment = "Ghost", environmentSupported = true)).environmentBadge)
    }

    // --- the group badge and the row both identities share -------------------------

    @Test fun `a grouped tab badges on a phone, where the tab strip does not exist`() {
        // A grouped tab and an ungrouped tab were pixel-identical in the browser: the only
        // thing that behaved differently was a three-finger swipe.
        val phone = PhormiBrowserChrome.resolve(state(group = "Research", groupMembers = 3))
        assertTrue(phone.groupBadge)
        assertFalse(phone.tabStrip)
        assertTrue(PhormiBrowserChrome.resolve(state(wide = true, group = "Research", groupMembers = 3)).groupBadge)
    }

    @Test fun `a tab in no group does not badge`() {
        assertFalse(PhormiBrowserChrome.resolve(state()).groupBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(group = null, groupMembers = 2)).groupBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(group = "   ", groupMembers = 2)).groupBadge)
    }

    @Test fun `the group badge hides with the address field`() {
        assertFalse(PhormiBrowserChrome.resolve(state(onHome = true, group = "Research", groupMembers = 2)).groupBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(fullscreen = true, group = "Research", groupMembers = 2)).groupBadge)
        assertFalse(PhormiBrowserChrome.resolve(state(splitLocked = true, group = "Research", groupMembers = 2)).groupBadge)
    }

    @Test fun `the identity row exists only while one identity has something to say`() {
        // Both badges are hidden in their ordinary case, so the row they share disappears
        // and the browser looks exactly as it did before either feature existed.
        assertFalse(PhormiBrowserChrome.resolve(state()).identityRow)
        assertTrue(PhormiBrowserChrome.resolve(state(environment = "Work", environmentSupported = true)).identityRow)
        assertTrue(PhormiBrowserChrome.resolve(state(group = "Research", groupMembers = 1)).identityRow)
        assertTrue(
            PhormiBrowserChrome.resolve(
                state(environment = "Work", environmentSupported = true, group = "Research", groupMembers = 1)
            ).identityRow
        )
        assertFalse(PhormiBrowserChrome.resolve(state(onHome = true, group = "Research", groupMembers = 1)).identityRow)
    }

    @Test fun `the group badge agrees with the policy that writes its text`() {
        val badge = PhormiTabGroupPolicy.badge("Research", 2)
        val visibility = PhormiBrowserChrome.resolve(state(group = "Research", groupMembers = 2))
        assertEquals(badge.visible, visibility.groupBadge)
        assertEquals("▦ Research", badge.text)
    }

    @Test fun `the badge agrees with the policy that writes its text`() {
        // One rule, read twice: the chrome decides visibility, the badge supplies the
        // words. They must not be able to disagree.
        val badge = PhormiEnvironmentPolicy.badge("Work", supported = true)
        val visibility = PhormiBrowserChrome.resolve(state(environment = "Work", environmentSupported = true))
        assertEquals(badge.visible, visibility.environmentBadge)
        assertEquals("◎ Work", badge.text)
    }

    @Test fun `the start page grid is chunked by the width it is being built for`() {
        // Rotation rebuilds the grid, and the count has to come from the new width: kept
        // from before the rotation it leaves eight tiles across a narrow screen.
        assertEquals(6, PhormiBrowserChrome.quickAccessColumns(480))
        assertEquals(7, PhormiBrowserChrome.quickAccessColumns(600))
        assertEquals(7, PhormiBrowserChrome.quickAccessColumns(899))
        assertEquals(8, PhormiBrowserChrome.quickAccessColumns(900))
        assertEquals(8, PhormiBrowserChrome.quickAccessColumns(2400))
    }

    @Test fun `desktop user agent never reports Mobile`() {
        val ua = PhormiBrowserChrome.sanitizeDesktopUserAgent(
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"
        )
        assertFalse(ua.contains("Mobile"))
        assertTrue(ua.contains("Chrome/141"))
    }
}
