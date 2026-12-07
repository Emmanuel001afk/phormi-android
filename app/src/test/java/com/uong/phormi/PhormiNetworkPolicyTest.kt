package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiNetworkPolicyTest {
    @Test fun `https is always allowed`() {
        assertTrue(PhormiNetworkPolicy.reach("https://example.com/a").allowed)
        assertTrue(PhormiNetworkPolicy.reach("about:blank").allowed)
    }

    @Test fun `a LAN transfer server opens over plain http`() {
        // The real case: a phone-to-PC transfer page on the local network.
        for (url in listOf(
            "http://192.168.1.20:8080/transfer",
            "http://10.0.0.5",
            "http://172.16.4.9:9000",
            "http://localhost:3000",
            "http://127.0.0.1:8080",
            "http://files.local",
            "http://nas:5000"
        )) {
            assertTrue(url, PhormiNetworkPolicy.reach(url).allowed)
        }
    }

    @Test fun `a public http site is a warning the user can accept`() {
        val reach = PhormiNetworkPolicy.reach("http://example.com")
        assertFalse(reach.allowed)
        assertTrue(reach.reason.contains("HTTP"))
        assertTrue(PhormiNetworkPolicy.warningMessage("http://example.com").contains("not encrypted"))
    }

    @Test fun `permission remembered for a host and its port`() {
        val trusted = PhormiNetworkPolicy.withTrustedHost(emptySet(), "http://example.com:8080/page")
        assertEquals(setOf("example.com"), trusted)
        assertTrue(PhormiNetworkPolicy.reach("http://example.com/other", trusted).allowed)
        // A different host is not grandfathered in.
        assertFalse(PhormiNetworkPolicy.reach("http://other.com", trusted).allowed)
    }

    @Test fun `local network preference changes only the label not reachability`() {
        val flagged = PhormiNetworkPolicy.reach("http://192.168.1.2", allowLan = true)
        val unflagged = PhormiNetworkPolicy.reach("http://192.168.1.2", allowLan = false)
        assertTrue(flagged.allowed)
        assertTrue(unflagged.allowed)
        assertTrue(flagged.reason.contains("Local network"))
        assertFalse(unflagged.reason.contains("Local network page"))
        assertFalse(PhormiNetworkPolicy.reach("http://example.com", allowLan = false).allowed)
    }

    @Test fun `only web schemes are reachable`() {
        for (url in listOf("file:///sdcard/a.html", "javascript:alert(1)", "intent://x", "")) {
            assertFalse(url, PhormiNetworkPolicy.reach(url).allowed)
        }
    }

    @Test fun `web addresses reject missing hosts and embedded credentials`() {
        assertFalse(PhormiNetworkPolicy.reach("https:example.com").allowed)
        assertFalse(PhormiNetworkPolicy.reach("https://user:pass@example.com").allowed)
    }

    // --- what typed or pasted text becomes ----------------------------------------

    @Test fun `a public host gains https`() {
        assertEquals("https://example.com", PhormiNetworkPolicy.launchTarget("example.com"))
        assertEquals("https://www.example.com/a?b=1", PhormiNetworkPolicy.launchTarget("www.example.com/a?b=1"))
        assertEquals("https://8.8.8.8", PhormiNetworkPolicy.launchTarget("8.8.8.8"))
    }

    @Test fun `a LAN address keeps plain http`() {
        // The real case this screen existed for: a phone-to-PC page, a router, a dev
        // server. Forcing https on these asked a box that only speaks http for TLS.
        assertEquals("http://192.168.1.20:8080", PhormiNetworkPolicy.launchTarget("192.168.1.20:8080"))
        assertEquals("http://10.0.0.5/admin", PhormiNetworkPolicy.launchTarget("10.0.0.5/admin"))
        assertEquals("http://localhost:3000", PhormiNetworkPolicy.launchTarget("localhost:3000"))
        assertEquals("http://nas:8080", PhormiNetworkPolicy.launchTarget("nas:8080"))
        assertEquals("http://printer.local", PhormiNetworkPolicy.launchTarget("printer.local"))
        assertEquals("http://[::1]:8080", PhormiNetworkPolicy.launchTarget("[::1]:8080"))
    }

    @Test fun `an uppercase scheme is lowercased, not dropped`() {
        // Callers test for a lowercase prefix, so passing this through unchanged meant
        // the address was silently thrown away.
        assertEquals("http://example.com", PhormiNetworkPolicy.launchTarget("HTTP://example.com"))
        assertEquals("https://example.com", PhormiNetworkPolicy.launchTarget("HTTPS://Example.com"))
    }

    @Test fun `the host is lowercased but the path is not`() {
        // Two spellings of one host must not become two entries in history, bookmarks
        // and site settings, while a case-sensitive path must survive untouched.
        assertEquals("https://example.com/Path?Q=1", PhormiNetworkPolicy.launchTarget("HTTPS://Example.com/Path?Q=1"))
        assertEquals("https://example.com/A", PhormiNetworkPolicy.launchTarget("Example.com/A"))
        assertEquals("http://192.168.1.20:8080/Files", PhormiNetworkPolicy.launchTarget("192.168.1.20:8080/Files"))
        assertEquals("example.com/a", PhormiNetworkPolicy.withLowerAuthority("Example.com/a"))
        assertEquals("example.com", PhormiNetworkPolicy.withLowerAuthority("Example.com"))
    }

    @Test fun `a scheme with no slashes is repaired`() {
        assertEquals("https://example.com", PhormiNetworkPolicy.launchTarget("https:example.com"))
        assertEquals("http://example.com", PhormiNetworkPolicy.launchTarget("http:/example.com"))
    }

    @Test fun `an already complete address is returned as it is`() {
        assertEquals("https://example.com/a//b", PhormiNetworkPolicy.launchTarget("  https://example.com/a//b  "))
        assertEquals("http://192.168.1.20", PhormiNetworkPolicy.launchTarget("http://192.168.1.20"))
    }

    @Test fun `a phrase becomes a search instead of a dead host`() {
        val target = PhormiNetworkPolicy.launchTarget("kotlin tutorial")
        assertTrue(target, target.startsWith("https://phormi.local/search?q="))
        assertTrue(target, target.contains("kotlin"))
        // A single word is a search too: "kotlin" as a hostname resolves nowhere.
        assertTrue(PhormiNetworkPolicy.launchTarget("kotlin").contains("/search?q=kotlin"))
        assertFalse(PhormiNetworkPolicy.looksLikeHost("kotlin"))
        assertTrue(PhormiNetworkPolicy.looksLikeHost("kotlin.dev"))
    }

    @Test fun `a single label is a device only when it is addressed like one`() {
        // Nothing else can tell `nas` (a query) from `nas:8080` (a box on the network).
        assertTrue(PhormiNetworkPolicy.looksLikeHost("nas:8080"))
        assertTrue(PhormiNetworkPolicy.looksLikeHost("localhost"))
        assertFalse(PhormiNetworkPolicy.looksLikeHost("nas"))
        assertEquals("http://localhost", PhormiNetworkPolicy.launchTarget("localhost"))
    }

    @Test fun `a scheme this browser does not open is refused, not guessed at`() {
        for (value in listOf("file:///sdcard/a.html", "about:blank", "data:text/html,x", "javascript:alert(1)", "intent://x", "mailto:a@b.c")) {
            assertEquals(value, "", PhormiNetworkPolicy.launchTarget(value))
        }
    }

    @Test fun `nothing typed opens nothing`() {
        assertEquals("", PhormiNetworkPolicy.launchTarget(null))
        assertEquals("", PhormiNetworkPolicy.launchTarget("   "))
        assertEquals("", PhormiNetworkPolicy.launchTarget("https://"))
        assertEquals("", PhormiNetworkPolicy.launchTarget("http:///"))
        assertEquals("", PhormiNetworkPolicy.launchTarget(":"))
    }

    @Test fun `a bare authority yields its host, port and brackets aside`() {
        assertEquals("nas", PhormiNetworkPolicy.hostOf("nas:8080"))
        assertEquals("nas", PhormiNetworkPolicy.hostOf("nas"))
        assertEquals("::1", PhormiNetworkPolicy.hostOf("[::1]:8080"))
        assertEquals("::1", PhormiNetworkPolicy.hostOf("[::1]"))
        assertEquals("::1", PhormiNetworkPolicy.hostOf("::1"))
        assertEquals("example.com", PhormiNetworkPolicy.hostOf("example.com:443"))
    }

    @Test fun `a host and a scheme are told apart`() {
        // `localhost:8080` is a host and a port; treating "localhost" as a scheme is
        // the classic way this goes wrong.
        assertNull(PhormiNetworkPolicy.schemeOf("localhost:8080"))
        assertNull(PhormiNetworkPolicy.schemeOf("nas:8080"))
        assertEquals("https", PhormiNetworkPolicy.schemeOf("HTTPS://example.com"))
        assertEquals("file", PhormiNetworkPolicy.schemeOf("file:///a"))
        assertNull(PhormiNetworkPolicy.schemeOf("example.com"))
    }

    @Test fun `private ranges are recognised without catching public addresses`() {
        assertTrue(PhormiNetworkPolicy.isPrivateHost("192.168.0.10"))
        assertTrue(PhormiNetworkPolicy.isPrivateHost("172.31.0.1"))
        assertTrue(PhormiNetworkPolicy.isPrivateHost("169.254.1.1"))
        assertFalse(PhormiNetworkPolicy.isPrivateHost("172.32.0.1"))
        assertFalse(PhormiNetworkPolicy.isPrivateHost("8.8.8.8"))
        assertFalse(PhormiNetworkPolicy.isPrivateHost("example.com"))
    }
}
