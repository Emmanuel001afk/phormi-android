package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Ghost mode promises, decided in pure Kotlin.
 *
 * A private window that is not private is worse than no private window, because the user
 * acted on the label. These rules are the whole of that promise - whether it can open, what
 * it cleans up, which engine it searches with, which tabs survive a close - so they run on a
 * plain JVM and a regression is caught before it reaches a device.
 */
class PhormiGhostPolicyTest {

    // --- whether it can be private at all ----------------------------------------------

    @Test
    fun `ghost runs where the platform can give it its own data directory`() {
        assertTrue(PhormiGhostPolicy.canRun(28, storageReady = true))
        assertTrue(PhormiGhostPolicy.canRun(36, storageReady = true))
        assertFalse("a separate Chromium data directory needs API 28",
            PhormiGhostPolicy.canRun(26, storageReady = true))
        assertFalse("the suffix has to have been set for the process that is running",
            PhormiGhostPolicy.canRun(36, storageReady = false))
        assertEquals(28, PhormiGhostPolicy.MIN_SDK_FOR_ISOLATION)
    }

    @Test
    fun `multi profile decides how a session is forgotten, not whether it can be private`() {
        // The regression this pins: requiring the feature turned Ghost mode off on devices
        // whose WebView provider lacks it, even though the data directory the :ghost process
        // runs in was already separate from normal browsing.
        assertEquals(PhormiGhostPolicy.ISOLATION_PROFILE, PhormiGhostPolicy.isolation(true))
        assertEquals(PhormiGhostPolicy.ISOLATION_DATA_DIRECTORY, PhormiGhostPolicy.isolation(false))
        assertTrue("a device without the feature can still run Ghost",
            PhormiGhostPolicy.canRun(36, storageReady = true))
    }

    @Test
    fun `the offer is a weaker question than the run, because it is asked from another process`() {
        // Whether the suffix was really set can only be answered inside :ghost, where it is
        // set. In the browser process that flag is false before Ghost has ever been opened,
        // so asking the stronger question there refused every Ghost button on every device.
        assertTrue(PhormiGhostPolicy.canOffer(28))
        assertTrue(PhormiGhostPolicy.canOffer(36))
        assertFalse(PhormiGhostPolicy.canOffer(27))
        assertNull("the offer does not need to know about storage readiness",
            PhormiGhostPolicy.unavailableReason(36))
    }

    @Test
    fun `a refusal says what is missing and promises nothing was erased`() {
        assertNull("a device that can be private is simply allowed in",
            PhormiGhostPolicy.unavailableReason(36, storageReady = true))
        val old = PhormiGhostPolicy.unavailableReason(26)
        assertNotNull(old)
        assertTrue("it names the platform, not an api number", old!!.contains("Android 9 or newer"))
        assertTrue("and says what sharing one directory would cost", old.contains("same storage directory"))
        val storage = PhormiGhostPolicy.unavailableReason(36, storageReady = false)
        assertNotNull(storage)
        assertTrue("it names the directory that could not be opened",
            storage!!.contains("storage directory of its own"))
        // The point of refusing: the fallback it replaced erased the normal browser instead.
        for (reason in listOf(old, storage)) {
            assertTrue("the user has to hear that nothing of theirs was touched",
                reason!!.contains("Nothing was erased"))
        }
    }

    @Test
    fun `only the private data directory may be erased, and only by its own name`() {
        // This path is deleted wholesale, so the guard is the whole of the safety: an empty
        // suffix is the shared default directory, and any other name belongs to a process
        // that is not Ghost.
        assertEquals("/data/data/com.uong.phormi/app_webview/ghost",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi", "ghost"))
        assertEquals("/data/data/com.uong.phormi/app_webview/ghost",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi/", " ghost "))
        assertNull("no suffix means the directory every process shares",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi", ""))
        assertNull("a blank suffix is the same answer",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi", null))
        assertNull("another process's directory is not Ghost's to erase",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi", "work"))
        assertNull("a traversal is not a suffix",
            PhormiGhostPolicy.privateDataDirectory("/data/data/com.uong.phormi", "../"))
        assertNull(PhormiGhostPolicy.privateDataDirectory(null, "ghost"))
        assertNull(PhormiGhostPolicy.privateDataDirectory("   ", "ghost"))
    }

    @Test
    fun `the suffix the process sets and the directory the session erases are the same name`() {
        assertEquals("ghost", PhormiGhostPolicy.DATA_SUFFIX)
        assertEquals("app_webview", PhormiGhostPolicy.DATA_DIRECTORY_NAME)
    }

    // --- what it leaves behind ---------------------------------------------------------

    @Test
    fun `a profile name is private, prefixed and never reused`() {
        val name = PhormiGhostPolicy.newProfileName("3f2b9c1a-7d4e-4f60-9a11-2c5d8e0f1a2b")
        assertTrue(name.startsWith(PhormiGhostPolicy.PROFILE_PREFIX))
        assertEquals(PhormiGhostPolicy.PROFILE_PREFIX.length + PhormiGhostPolicy.PROFILE_ID_LENGTH,
            name.length)
        assertFalse("dashes would make the name a different shape from the environments'",
            name.contains("-"))
        assertEquals("the same seed names the same profile", name,
            PhormiGhostPolicy.newProfileName("3f2b9c1a-7d4e-4f60-9a11-2c5d8e0f1a2b"))
        assertTrue("two sessions get two profiles",
            name != PhormiGhostPolicy.newProfileName("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))
        try {
            PhormiGhostPolicy.newProfileName("---")
            throw AssertionError("a name needs a random seed")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("random seed"))
        }
    }

    @Test
    fun `stale ghost profiles are cleaned up and nothing else is`() {
        val live = "PhormiGhost_live"
        val existing = listOf(
            live,
            "PhormiGhost_killedsession",
            "phormighost_uppercase",
            "Work",
            "Shopping",
            "",
        )
        val stale = PhormiGhostPolicy.staleProfiles(existing, live)
        assertEquals("a session that ended leaves its profile behind, and it goes",
            listOf("PhormiGhost_killedsession", "phormighost_uppercase"), stale)
        assertEquals("the profile this session restored is not stale",
            listOf("PhormiGhost_killedsession", "phormighost_uppercase"),
            PhormiGhostPolicy.staleProfiles(existing, live))
        assertTrue("a first session has nothing restored and still keeps its own name out of it",
            "PhormiGhost_killedsession" in PhormiGhostPolicy.staleProfiles(existing, null))
        // A named browsing environment is the user's data. It is never a Ghost profile.
        for (environment in listOf("Work", "Shopping")) {
            assertFalse("$environment belongs to the user, not to a private session",
                environment in PhormiGhostPolicy.staleProfiles(existing, null))
        }
        assertEquals(PhormiGhostPolicy.staleProfiles(emptyList(), live), emptyList<String>())
    }

    // --- whose engine it searches with -------------------------------------------------

    @Test
    fun `a search goes to the engine the user chose`() {
        assertTrue(PhormiGhostPolicy.searchDestination("DuckDuckGo", "kotlin").startsWith(
            "https://duckduckgo.com/?q=kotlin"))
        assertTrue(PhormiGhostPolicy.searchDestination("Yandex", "kotlin").startsWith(
            "https://yandex.com/search/?text=kotlin"))
        assertTrue(PhormiGhostPolicy.searchDestination("Bing", "kotlin").startsWith(
            "https://www.bing.com/search?q=kotlin"))
        // A private window is the last place to send a query somewhere the user did not pick.
        assertFalse("the engine is not hard-coded here",
            PhormiGhostPolicy.searchDestination("DuckDuckGo", "kotlin").contains("google.com"))
    }

    @Test
    fun `an engine only the browser can render falls back to the default`() {
        val fallback = PhormiGhostPolicy.FALLBACK_PROVIDER
        assertEquals("Google", fallback)
        // Phormi Search is the browser's own multi-engine results page; a Ghost window has no
        // renderer, so it uses the same destination the browser's table gives that engine.
        for (unknown in listOf("Phormi Search", "", "NoSuchEngine")) {
            assertEquals("https://www.google.com/search?q=kotlin",
                PhormiGhostPolicy.searchDestination(unknown, "kotlin"))
        }
        // The chooser offers a video engine, so it has to be openable as a page too.
        assertTrue(PhormiGhostPolicy.searchDestination("YouTube", "kotlin").startsWith(
            "https://www.youtube.com/results?search_query=kotlin"))
        assertTrue("every offered engine can be opened somewhere",
            PhormiSearchProviders.offeredNames.containsAll(
                PhormiSearchProviders.all.map { it.name } + "YouTube"))
    }

    @Test
    fun `a query is encoded and an empty one goes nowhere`() {
        assertEquals("https://duckduckgo.com/?q=kotlin+%26+android",
            PhormiGhostPolicy.searchDestination("DuckDuckGo", "kotlin & android"))
        assertEquals("nothing to search, nothing opened", "",
            PhormiGhostPolicy.searchDestination("DuckDuckGo", "   "))
    }

    // --- what it will open -------------------------------------------------------------

    @Test
    fun `only an ordinary web address is carried into a private window`() {
        assertEquals("https://example.com/a", PhormiGhostPolicy.incomingUrl("https://example.com/a"))
        assertEquals("http://192.168.1.20:8080", PhormiGhostPolicy.incomingUrl("http://192.168.1.20:8080"))
        assertEquals("trimmed before it is judged", "https://example.com",
            PhormiGhostPolicy.incomingUrl("  https://example.com  "))
        for (refused in listOf(null, "", "example.com", "file:///sdcard/a.html",
            "javascript:alert(1)", "content://media/1", "about:blank")) {
            assertNull("$refused is not a page a private window was opened for",
                PhormiGhostPolicy.incomingUrl(refused))
        }
    }

    // --- what its tabs say -------------------------------------------------------------

    @Test
    fun `a chip names the page, then the site, then itself`() {
        assertEquals("Example page",
            PhormiGhostPolicy.tabLabel("Example page", "https://example.com/a", 1))
        assertEquals("a titleless tab falls back to the site", "example.com",
            PhormiGhostPolicy.tabLabel("", "https://www.example.com/a", 1))
        assertEquals("a blank tab has nothing to name yet", "Ghost tab 3",
            PhormiGhostPolicy.tabLabel("", "about:blank", 3))
        assertEquals("a url the page has not reached yet is not a name", "Ghost tab 2",
            PhormiGhostPolicy.tabLabel("about:blank", "", 2))
        assertEquals("the same host rule the browser's chips use",
            PhormiBrowserChrome.host("https://www.example.com/a"),
            PhormiGhostPolicy.tabLabel("", "https://www.example.com/a", 1))
    }

    @Test
    fun `a chip says out loud which page it stands for`() {
        assertEquals("News — https://example.com/news",
            PhormiGhostPolicy.tabDescription("News", "https://example.com/news"))
        assertEquals("an empty tab still describes itself", "Ghost tab 1 — new tab",
            PhormiGhostPolicy.tabDescription("Ghost tab 1", "  "))
    }

    @Test
    fun `the counter speaks how many private tabs are open`() {
        assertEquals("Ghost tabs: 3 open. Tap for the tab list.",
            PhormiGhostPolicy.countDescription(3))
        assertEquals("Ghost tabs: 1 open. Tap for the tab list.",
            PhormiGhostPolicy.countDescription(1))
    }

    // --- what a close leaves selected --------------------------------------------------

    @Test
    fun `closing a tab selects the neighbour before it`() {
        assertEquals("closing the last of four lands on the third", 2,
            PhormiGhostPolicy.nextActiveIndex(3, 3))
        assertEquals("closing the first lands on the new first", 0,
            PhormiGhostPolicy.nextActiveIndex(0, 2))
        assertEquals("closing a middle tab lands on the one before it", 1,
            PhormiGhostPolicy.nextActiveIndex(2, 3))
        assertEquals("an index past the end is clamped, not crashed on", 1,
            PhormiGhostPolicy.nextActiveIndex(9, 2))
        assertEquals("the last tab closing leaves nothing to select", -1,
            PhormiGhostPolicy.nextActiveIndex(0, 0))
        assertEquals("a negative index cannot select a tab", 0,
            PhormiGhostPolicy.nextActiveIndex(-1, 2))
    }

    @Test
    fun `the bulk controls say what tapping them will do`() {
        assertEquals("All", PhormiGhostPolicy.selectAllLabel(0, 3))
        assertEquals("selecting everything offers to undo it", "None",
            PhormiGhostPolicy.selectAllLabel(3, 3))
        assertEquals("some selected is not all", "All", PhormiGhostPolicy.selectAllLabel(2, 3))
        assertEquals("no tabs, nothing to select", "All", PhormiGhostPolicy.selectAllLabel(0, 0))
        assertEquals("Close (2)", PhormiGhostPolicy.closeSelectedLabel(2))
        assertEquals("the count is always stated, even at zero", "Close (0)",
            PhormiGhostPolicy.closeSelectedLabel(0))
    }

    @Test
    fun `the request code the file chooser answers on is the one it is sent with`() {
        assertEquals(7042, PhormiGhostPolicy.FILE_CHOOSER_REQUEST)
    }
}
