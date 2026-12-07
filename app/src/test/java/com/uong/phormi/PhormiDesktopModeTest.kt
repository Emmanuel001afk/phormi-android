package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhormiDesktopModeTest {
    private val mobileUa = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36"

    @Test
    fun `global default applies when no host override exists`() {
        assertFalse(PhormiDesktopMode.resolve("https://example.com", false, emptySet(), emptySet()))
        assertTrue(PhormiDesktopMode.resolve("https://example.com", true, emptySet(), emptySet()))
        assertTrue(PhormiDesktopMode.resolve(null, true, emptySet(), emptySet()))
        assertTrue(PhormiDesktopMode.resolve("about:blank", true, emptySet(), emptySet()))
    }

    @Test
    fun `per host overrides work in both directions`() {
        assertTrue(PhormiDesktopMode.resolve("https://example.com", false, setOf("example.com"), emptySet()))
        assertFalse(PhormiDesktopMode.resolve("https://example.com", true, emptySet(), setOf("example.com")))
        assertFalse(PhormiDesktopMode.resolve("https://example.com", true, setOf("example.com"), setOf("example.com")))
    }

    @Test
    fun `host matching ignores case and www`() {
        assertEquals("example.com", PhormiDesktopMode.normalizeHost("https://WWW.Example.com/path"))
        assertTrue(PhormiDesktopMode.resolve("https://www.example.com", false, setOf("Example.com"), emptySet()))
        assertFalse(PhormiDesktopMode.resolve("https://www.example.com", true, emptySet(), setOf("www.example.com")))
        assertNull(PhormiDesktopMode.normalizeHost("not a url"))
        assertNull(PhormiDesktopMode.normalizeHost(""))
    }

    @Test
    fun `toggle keeps mutually exclusive host sets`() {
        val (on, off) = PhormiDesktopMode.toggleHost("www.example.com", true, setOf("other.com"), setOf("example.com"))
        assertTrue("example.com" in on)
        assertFalse("example.com" in off)
        assertTrue("other.com" in on)
        val (on2, off2) = PhormiDesktopMode.toggleHost("example.com", false, on, off)
        assertFalse("example.com" in on2)
        assertTrue("example.com" in off2)
    }

    @Test
    fun `desktop user agent keeps the mobile chrome major version`() {
        val desktop = PhormiDesktopMode.userAgent(mobileUa, true)
        assertTrue(desktop.startsWith("Mozilla/5.0 (X11; Linux x86_64)"))
        assertTrue(desktop.contains("Chrome/126.0.0.0"))
        assertFalse(desktop.contains("Mobile"))
        assertEquals(mobileUa, PhormiDesktopMode.userAgent(mobileUa, false))
    }

    @Test
    fun `desktop site can only be toggled on a real website`() {
        assertTrue(PhormiDesktopMode.canToggle("https://example.com/news"))
        assertTrue(PhormiDesktopMode.canToggle("http://example.com"))
        assertFalse("a blank tab has no layout to switch", PhormiDesktopMode.canToggle("about:blank"))
        assertFalse(PhormiDesktopMode.canToggle(""))
        assertFalse(PhormiDesktopMode.canToggle(null))
        assertFalse("a local file is not a website", PhormiDesktopMode.canToggle("file:///sdcard/page.html"))
        assertFalse("Phormi Search renders its own mobile-first page",
            PhormiDesktopMode.canToggle("https://phormi.local/search?q=lagos", "phormi.local"))
        assertTrue(PhormiDesktopMode.canToggle("https://example.com", "phormi.local"))
    }

    @Test
    fun `per-site choices are listed the way the browser reads them`() {
        val rows = PhormiDesktopMode.siteExceptions(
            setOf("GitHub.com", "www.example.com"), setOf("news.site")
        )
        assertEquals(listOf("example.com", "github.com", "news.site"), rows.map { it.host })
        assertEquals(listOf(true, true, false), rows.map { it.desktop })
        // A host in both sets is one row, and it is the mobile one - the list has to show
        // what resolve() will do, not what the preferences happen to contain.
        val both = PhormiDesktopMode.siteExceptions(setOf("dup.com"), setOf("DUP.com"))
        assertEquals(1, both.size)
        assertFalse(both[0].desktop)
        assertTrue(PhormiDesktopMode.siteExceptions(emptySet(), emptySet()).isEmpty())
        assertTrue("blank stored hosts are not choices",
            PhormiDesktopMode.siteExceptions(setOf("  ", "www."), emptySet()).isEmpty())
    }

    @Test
    fun `removing a per-site choice drops it whichever way it leaned`() {
        val (on, off) = PhormiDesktopMode.removeHost(
            "www.github.com", setOf("github.com", "keep.com"), setOf("news.site")
        )
        assertEquals(setOf("keep.com"), on)
        assertEquals(setOf("news.site"), off)
        val cleared = PhormiDesktopMode.removeHost("news.site", emptySet(), setOf("NEWS.site"))
        assertTrue(cleared.first.isEmpty() && cleared.second.isEmpty())
        // and the host really does follow the default again, in both directions
        assertFalse(PhormiDesktopMode.resolve("https://github.com/x", false, on, off))
        assertTrue(PhormiDesktopMode.resolve("https://github.com/x", true, on, off))
    }

    @Test
    fun `menu label reflects current state`() {
        assertEquals("▣  Desktop site · On", PhormiDesktopMode.menuLabel(true))
        assertEquals("▣  Desktop site · Off", PhormiDesktopMode.menuLabel(false))
    }

    @Test
    fun `desktop pages are laid out at Chrome's desktop width`() {
        // This is the part that makes the toggle visible. A responsive site keeps its phone
        // layout while it believes the viewport is a phone's, whatever user agent it was sent,
        // so the desktop layout width has to be forced: Chromium switches the author's
        // viewport meta off and the page falls back to its own 980px layout. WebView has no
        // such switch, so the same width is set from a document-start script instead.
        assertEquals(980, PhormiDesktopMode.DESKTOP_LAYOUT_WIDTH)
        val script = PhormiDesktopMode.desktopViewportScript()
        assertTrue(script.contains("width=${PhormiDesktopMode.DESKTOP_LAYOUT_WIDTH}"))
        assertFalse("never the phone's own width", script.contains("screen.width"))
        assertFalse("a 1280px slab was unreadable on a 412px phone", script.contains("width=1280"))
    }

    @Test
    fun `the desktop viewport keeps zooming available`() {
        // Overview scaling fits the wide layout to the screen, which makes text small; the
        // user has to be able to zoom in even on a page that asks for a locked viewport.
        val script = PhormiDesktopMode.desktopViewportScript()
        assertTrue(script.contains("user-scalable=yes"))
        assertTrue(script.contains("maximum-scale=5"))
        assertFalse(script.contains("user-scalable=no"))
        assertFalse("the fit-to-screen scale is left to overview mode",
            script.contains("initial-scale"))
    }

    @Test
    fun `the desktop viewport survives a page that rewrites its own`() {
        val script = PhormiDesktopMode.desktopViewportScript()
        assertTrue(script.contains("MutationObserver"))
        assertTrue("a page with no viewport tag gets the desktop one",
            script.contains("createElement"))
        assertFalse("local only: never fetches anything", script.contains("http://"))
        assertFalse("local only: never fetches anything", script.contains("https://"))
    }

    @Test
    fun `Phormi's own pages stay mobile-first even with the script installed`() {
        // The script lives on the WebView, not on one navigation, so it checks the page it
        // is looking at: the local search renderer must never be laid out at desktop width.
        val guarded = PhormiDesktopMode.desktopViewportScript("phormi.local")
        assertTrue(guarded.contains("location.hostname"))
        assertTrue(guarded.contains("phormi.local"))
        assertTrue("a website is still widened",
            guarded.contains("width=${PhormiDesktopMode.DESKTOP_LAYOUT_WIDTH}"))
        assertFalse("nothing to skip when no local host is given",
            PhormiDesktopMode.desktopViewportScript().contains("location.hostname"))
    }

    @Test
    fun `platform version is reported honestly for a desktop session`() {
        // An empty platformVersion next to platform "Linux" is a combination no real desktop
        // Chrome produces, and device-detection libraries read it as a spoofed phone and
        // hand back the mobile experience anyway. The kernel version is the honest value.
        // A real Android kernel version: the first three numeric groups, as Chrome on
        // Linux reports them. "android13" in the string is a vendor tag, not a version.
        assertEquals("5.15.104", PhormiDesktopMode.platformVersion("5.15.104-android13-8-00001-g0"))
        assertEquals("4.14.186", PhormiDesktopMode.platformVersion("4.14.186-perf+"))
        assertEquals("6.1.0", PhormiDesktopMode.platformVersion("6.1"))
        assertEquals("6.0.0", PhormiDesktopMode.platformVersion("6"))
        assertEquals("", PhormiDesktopMode.platformVersion(null))
        assertEquals("", PhormiDesktopMode.platformVersion(""))
    }

    @Test
    fun `rotation reflows layouts without navigating`() {
        val script = PhormiDesktopMode.reflowScript()
        assertTrue(script.contains("resize"))
        assertFalse(script.contains("location.reload"))
        assertFalse(script.contains("http://"))
    }
}
