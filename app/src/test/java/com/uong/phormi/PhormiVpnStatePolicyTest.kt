package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiVpnStatePolicyTest {
    private val policy = PhormiVpnStatePolicy
    private val label = "Japan 219.100.37.186"

    private fun facts(
        tunnel: PhormiVpnStatePolicy.Tunnel = PhormiVpnStatePolicy.Tunnel.NONE,
        engine: PhormiVpnStatePolicy.Engine = PhormiVpnStatePolicy.Engine.UNKNOWN,
        engineMessage: String? = null,
        requestPending: Boolean = false,
        requestAgeMs: Long = 0L,
        engineProgressSeen: Boolean = false,
        engineInstalled: Boolean = true,
        notificationsAllowed: Boolean = true,
        userAskedToStop: Boolean = false,
        stopReason: String? = null
    ) = PhormiVpnStatePolicy.Facts(
        tunnel = tunnel,
        engine = engine,
        engineMessage = engineMessage,
        requestPending = requestPending,
        requestAgeMs = requestAgeMs,
        engineProgressSeen = engineProgressSeen,
        engineInstalled = engineInstalled,
        notificationsAllowed = notificationsAllowed,
        userAskedToStop = userAskedToStop,
        stopReason = stopReason
    )

    @Test fun `the engine level is mapped, never guessed`() {
        assertEquals(
            PhormiVpnStatePolicy.Engine.CONNECTED,
            policy.engineFrom("LEVEL_CONNECTED", "CONNECTED")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.PAUSED,
            policy.engineFrom("LEVEL_VPNPAUSED", null)
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.STARTING,
            policy.engineFrom("LEVEL_START", "RESOLVE")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.AWAITING_INPUT,
            policy.engineFrom("LEVEL_WAITING_FOR_USER_INPUT", "USER_VPN_PASSWORD")
        )
        assertEquals(
            "a server that replied is still dialling",
            PhormiVpnStatePolicy.Engine.CONNECTING,
            policy.engineFrom("LEVEL_CONNECTING_SERVER_REPLIED", "TCP_CONNECT")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.CONNECTING,
            policy.engineFrom("LEVEL_CONNECTING_NO_SERVER_REPLY_YET", "WAIT")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.REFUSED,
            policy.engineFrom("LEVEL_AUTH_FAILED", "AUTH")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.UNREACHABLE,
            policy.engineFrom("LEVEL_NONETWORK", "CONNECTING")
        )
        assertEquals(
            "an idle engine is stopped, not failed",
            PhormiVpnStatePolicy.Engine.STOPPED,
            policy.engineFrom("LEVEL_NOTCONNECTED", "NOPROCESS")
        )
        // A level this policy does not know must not be turned into a claim about the tunnel.
        assertEquals(
            PhormiVpnStatePolicy.Engine.UNKNOWN,
            policy.engineFrom("LEVEL_SOMETHING_NEW", "SOMETHING")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.UNKNOWN,
            policy.engineFrom(null, null)
        )
        // Whitespace and case are the engine's business, not ours.
        assertEquals(
            PhormiVpnStatePolicy.Engine.CONNECTED,
            policy.engineFrom(" level_connected ", "connected")
        )
        assertEquals(
            "the log state alone can confirm a connection",
            PhormiVpnStatePolicy.Engine.CONNECTED,
            policy.engineFrom("UNKNOWN_LEVEL", "CONNECTED")
        )
        assertEquals(
            PhormiVpnStatePolicy.Engine.STOPPED,
            policy.engineFrom("UNKNOWN_LEVEL", "noprocess")
        )
    }

    @Test fun `progress and failure are separate ideas`() {
        assertTrue(
            "dialling is progress",
            PhormiVpnStatePolicy.Engine.CONNECTING.isProgress
        )
        assertTrue(
            "waiting for the user is progress",
            PhormiVpnStatePolicy.Engine.AWAITING_INPUT.isProgress
        )
        assertFalse(
            "an idle engine has made no progress",
            PhormiVpnStatePolicy.Engine.STOPPED.isProgress
        )
        assertFalse(
            "hearing nothing is not progress",
            PhormiVpnStatePolicy.Engine.UNKNOWN.isProgress
        )
        assertTrue(
            PhormiVpnStatePolicy.Engine.REFUSED.isFailure
        )
        assertTrue(
            PhormiVpnStatePolicy.Engine.UNREACHABLE.isFailure
        )
        assertFalse(
            "stopping is not a failure of the server",
            PhormiVpnStatePolicy.Engine.STOPPED.isFailure
        )
    }

    @Test fun `a tunnel the operating system can see is a connection`() {
        val verdict = policy.verdict(
            facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.CONNECTED),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTED, verdict.kind)
        assertTrue("traffic really is routed", verdict.connected)
        assertTrue("the label names the server", verdict.headline.contains(label))
        assertFalse("connecting again would be a second tunnel", verdict.connectEnabled)
        assertTrue("the tunnel must be stoppable", verdict.disconnectEnabled)
        assertEquals("Disconnect", verdict.disconnectLabel)
        val shade = verdict.notice
        assertNotNull("a live tunnel belongs in the shade", shade)
        assertTrue("a live tunnel's notification cannot be swiped away", shade!!.ongoing)
        assertEquals("Phormi VPN · Connected", shade.title)
    }

    @Test fun `a tunnel the engine cannot vouch for is reported as unconfirmed`() {
        val unconfirmed = policy.verdict(
            facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.UNKNOWN),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.TUNNEL_UNCONFIRMED, unconfirmed.kind)
        assertTrue("traffic is routed, so Disconnect must work", unconfirmed.connected)
        assertTrue(
            "the wording must not claim Phormi started it",
            unconfirmed.headline.contains("not confirmed")
        )
        assertTrue(
            "the shade entry must not say Connected",
            unconfirmed.notice!!.title.contains("not confirmed")
        )

        val paused = policy.verdict(
            facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.PAUSED),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.TUNNEL_UNCONFIRMED, paused.kind)
        assertTrue(
            "a paused engine is why the tunnel is unconfirmed",
            paused.detail!!.contains("paused")
        )
    }

    @Test fun `a request is never reported as a connection`() {
        // This is the whole reason the policy exists: the old build wrote a flag when a request
        // left the app and read it back as "connected".
        val waiting = policy.verdict(
            facts(requestPending = true, requestAgeMs = 5_000L),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTING, waiting.kind)
        assertFalse("nothing is routed yet", waiting.connected)
        assertFalse("a second request would race the first", waiting.connectEnabled)
        assertTrue("the attempt must be cancellable", waiting.disconnectEnabled)
        assertEquals("Cancel attempt", waiting.disconnectLabel)
        assertTrue(
            "the user is told plainly that nothing is protected",
            waiting.detail!!.contains("Nothing is protected")
        )
        assertFalse(
            "a connecting notification is not ongoing",
            waiting.notice!!.ongoing
        )

        val dialling = policy.verdict(
            facts(requestPending = true, requestAgeMs = 9_000L, engine = PhormiVpnStatePolicy.Engine.CONNECTING),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTING, dialling.kind)
        assertFalse(dialling.connected)
        assertTrue("dialling is said to be dialling", dialling.detail!!.contains("dialling"))

        val prompt = policy.verdict(
            facts(
                requestPending = true,
                requestAgeMs = 4_000L,
                engine = PhormiVpnStatePolicy.Engine.AWAITING_INPUT
            ),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.AWAITING_INPUT, prompt.kind)
        assertFalse(prompt.connected)
        assertTrue(
            "the prompt lives on the engine's own screen",
            prompt.headline.contains("VPN permission")
        )
    }

    @Test fun `the engine's first push about an idle tunnel is not a stopped attempt`() {
        // registerStatusCallback replays the engine's most recent state immediately, so a fresh
        // bind reports STOPPED before anything happened. Without movement, that is not news.
        val idle = policy.verdict(
            facts(requestPending = true, requestAgeMs = 1_000L, engine = PhormiVpnStatePolicy.Engine.STOPPED),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTING, idle.kind)
        assertTrue("still waiting, not stopped", idle.detail!!.contains("idle"))

        val stopped = policy.verdict(
            facts(
                requestPending = true,
                requestAgeMs = 12_000L,
                engine = PhormiVpnStatePolicy.Engine.STOPPED,
                engineProgressSeen = true
            ),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.STOPPED, stopped.kind)
        assertFalse(stopped.connected)
        assertTrue(
            "stopping lets the user try again straight away",
            stopped.connectEnabled
        )
        assertFalse("nothing is left to cancel", stopped.disconnectEnabled)
    }

    @Test fun `an unanswered request expires instead of spinning forever`() {
        val justInside = policy.verdict(
            facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS - 1L),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTING, justInside.kind)

        val expired = policy.verdict(
            facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.UNANSWERED, expired.kind)
        assertFalse(expired.connected)
        assertTrue("the user can try again", expired.connectEnabled)
        assertTrue(
            "the age is stated so the claim can be checked",
            expired.detail!!.contains("90 seconds")
        )
        assertTrue(
            "the reason is that nothing arrived",
            expired.headline.contains("No answer")
        )
        assertTrue(policy.requestExpired(facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS)))
        assertFalse(
            "no request means nothing can expire",
            policy.requestExpired(facts(requestAgeMs = policy.REQUEST_TIMEOUT_MS * 4))
        )
    }

    @Test fun `a refusal and an unreachable server are different news`() {
        val refused = policy.verdict(
            facts(engine = PhormiVpnStatePolicy.Engine.REFUSED, engineMessage = "TLS handshake failed"),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.REFUSED, refused.kind)
        assertFalse(refused.connected)
        assertTrue("the engine's own words are passed through", refused.detail!!.contains("TLS handshake failed"))

        val silent = policy.verdict(
            facts(engine = PhormiVpnStatePolicy.Engine.REFUSED),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.REFUSED, silent.kind)
        assertTrue(
            "no engine message still leaves an honest sentence",
            silent.detail!!.contains("could not authenticate")
        )

        val unreachable = policy.verdict(
            facts(engine = PhormiVpnStatePolicy.Engine.UNREACHABLE),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.UNREACHABLE, unreachable.kind)
        assertTrue(
            "public servers come and go, so say it",
            unreachable.detail!!.contains("Public servers come and go")
        )
        assertTrue(unreachable.connectEnabled)
    }

    @Test fun `an engine that claims a tunnel the device does not have is called out`() {
        val verdict = policy.verdict(
            facts(engine = PhormiVpnStatePolicy.Engine.CONNECTED, tunnel = PhormiVpnStatePolicy.Tunnel.NONE),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONTRADICTED, verdict.kind)
        assertFalse("the operating system routes the packets, so it wins", verdict.connected)
        assertTrue("the claim is quoted, not repeated", verdict.detail!!.contains(policy.CONTRADICTED))
        assertTrue("the user can ask again", verdict.connectEnabled)
        assertFalse("there is no tunnel to take down", verdict.disconnectEnabled)
    }

    @Test fun `a tunnel outranks the absence of an engine`() {
        val verdict = policy.verdict(
            facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engineInstalled = false),
            label
        )
        // Traffic really is being routed, so that is the thing to say first.
        assertEquals(PhormiVpnStatePolicy.Kind.TUNNEL_UNCONFIRMED, verdict.kind)
        assertTrue("the tunnel is up whatever is running it", verdict.connected)
        assertTrue("and it must still be stoppable", verdict.disconnectEnabled)
    }

    @Test fun `no engine installed is said before any server is picked`() {
        val verdict = policy.verdict(
            facts(
                engineInstalled = false,
                requestPending = true,
                engine = PhormiVpnStatePolicy.Engine.CONNECTED
            ),
            label
        )
        // Nothing else can be true without an engine to run the profile.
        assertEquals(PhormiVpnStatePolicy.Kind.NO_ENGINE, verdict.kind)
        assertEquals(policy.NO_ENGINE, verdict.headline)
        assertFalse(verdict.connected)
        assertTrue("a tap must still be able to explain what is missing", verdict.connectEnabled)
        assertTrue(verdict.detail!!.contains("engine files"))
        assertNull("nothing to put in the shade", verdict.notice)
        assertFalse(
            "reconnecting has nothing to run it on",
            policy.canReconnect(label, facts(engineInstalled = false))
        )
    }

    @Test fun `off is off, and says what else the device is doing`() {
        val off = policy.verdict(facts(), label)
        assertEquals(PhormiVpnStatePolicy.Kind.OFF, off.kind)
        assertFalse(off.connected)
        assertTrue(off.connectEnabled)
        assertFalse(off.disconnectEnabled)
        assertNull("an idle VPN screen does not belong in the shade", off.notice)
        assertTrue("the saved server is named", off.detail!!.contains(label))

        val stopped = policy.verdict(facts(userAskedToStop = true), label)
        assertEquals(PhormiVpnStatePolicy.Kind.OFF, stopped.kind)
        assertTrue("a disconnect the user asked for is reported as one", stopped.headline.contains("Disconnected"))
        assertTrue(
            "the report is backed by the absence of a tunnel",
            stopped.detail!!.contains("no VPN tunnel is up")
        )

        val cancelled = policy.verdict(
            facts(userAskedToStop = true, stopReason = "You cancelled the request to allow the VPN connection."),
            label
        )
        assertEquals(
            "what the user declined is said in their own terms",
            "You cancelled the request to allow the VPN connection.",
            cancelled.detail
        )
        assertTrue(cancelled.headline.contains("Disconnected"))

        val background = policy.verdict(facts(tunnel = PhormiVpnStatePolicy.Tunnel.BACKGROUND), label)
        assertEquals(PhormiVpnStatePolicy.Kind.OFF, background.kind)
        assertFalse(
            "a per-app VPN is not carrying this device's traffic",
            background.connected
        )
        assertTrue(background.detail!!.contains(policy.BACKGROUND_TUNNEL))

        val nothingSaved = policy.verdict(facts(), null)
        assertEquals(PhormiVpnStatePolicy.Kind.OFF, nothingSaved.kind)
        assertTrue(
            "with no saved server the screen invites one",
            nothingSaved.detail!!.contains("Pick a server")
        )
    }

    @Test fun `a notification that cannot be posted is not requested`() {
        val connected = policy.verdict(
            facts(
                tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE,
                engine = PhormiVpnStatePolicy.Engine.CONNECTED,
                notificationsAllowed = false
            ),
            label
        )
        assertEquals(PhormiVpnStatePolicy.Kind.CONNECTED, connected.kind)
        assertTrue("the screen still reports the truth", connected.connected)
        assertNull(
            "POST_NOTIFICATIONS was refused, so there is nothing to post",
            connected.notice
        )

        val failed = policy.verdict(
            facts(engine = PhormiVpnStatePolicy.Engine.REFUSED, notificationsAllowed = false),
            label
        )
        assertNull(failed.notice)
    }

    @Test fun `the status block prints the headline and the detail`() {
        val verdict = policy.verdict(
            facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.CONNECTED),
            label
        )
        val text = verdict.statusText()
        assertTrue("headline first", text.startsWith(verdict.headline))
        assertTrue("detail follows on its own line", text.contains("\n" + verdict.detail))

        val noDetail = policy.verdict(facts(engineInstalled = false), null).copy(detail = null)
        assertEquals("a missing detail leaves no stray newline", noDetail.headline, noDetail.statusText())
    }

    @Test fun `reconnecting is allowed exactly when a retry could do something`() {
        assertTrue(
            "a saved server and no tunnel",
            policy.canReconnect(label, facts())
        )
        assertTrue(
            "an engine that falsely claims a connection must not block a retry",
            policy.canReconnect(label, facts(engine = PhormiVpnStatePolicy.Engine.CONNECTED))
        )
        assertTrue(
            "a per-app VPN is not this device's tunnel",
            policy.canReconnect(label, facts(tunnel = PhormiVpnStatePolicy.Tunnel.BACKGROUND))
        )
        assertFalse(
            "a tunnel is already carrying traffic",
            policy.canReconnect(label, facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE))
        )
        assertFalse(
            "a request is already open",
            policy.canReconnect(label, facts(requestPending = true))
        )
        assertTrue(
            "an expired request is over, so a retry is allowed",
            policy.canReconnect(label, facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS))
        )
        assertFalse(
            "nothing is saved to reconnect to",
            policy.canReconnect("   ", facts())
        )
        assertFalse(
            "nothing is saved to reconnect to",
            policy.canReconnect(null, facts())
        )
        assertFalse(
            "no engine to run it",
            policy.canReconnect(label, facts(engineInstalled = false))
        )
    }

    @Test fun `the menu summarises a state in a few words`() {
        assertEquals(
            "Connected",
            policy.menuLabel(
                policy.verdict(
                    facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.CONNECTED),
                    label
                )
            )
        )
        assertEquals(
            "Tunnel up · unconfirmed",
            policy.menuLabel(policy.verdict(facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE), label))
        )
        assertEquals(
            "Connecting",
            policy.menuLabel(policy.verdict(facts(requestPending = true, requestAgeMs = 1_000L), label))
        )
        assertEquals(
            "Waiting for VPN permission",
            policy.menuLabel(
                policy.verdict(
                    facts(requestPending = true, engine = PhormiVpnStatePolicy.Engine.AWAITING_INPUT),
                    label
                )
            )
        )
        assertEquals(
            "VPN engine unavailable",
            policy.menuLabel(policy.verdict(facts(engineInstalled = false), label))
        )
        assertEquals(
            "a refusal is not a connection",
            "Not connected",
            policy.menuLabel(policy.verdict(facts(engine = PhormiVpnStatePolicy.Engine.REFUSED), label))
        )
        assertEquals(
            "Not connected",
            policy.menuLabel(
                policy.verdict(facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS), label)
            )
        )
        assertEquals("Off", policy.menuLabel(policy.verdict(facts(), label)))
    }

    @Test fun `the reconnect row says why before it is tapped`() {
        assertEquals("last server", policy.reconnectHint(label, facts()))
        assertEquals("no server saved", policy.reconnectHint(null, facts()))
        assertEquals("no server saved", policy.reconnectHint("  ", facts()))
        assertEquals(
            "VPN engine unavailable",
            policy.reconnectHint(label, facts(engineInstalled = false))
        )
        assertEquals(
            "a tunnel is already up",
            policy.reconnectHint(label, facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE))
        )
        assertEquals(
            "an attempt is in flight",
            policy.reconnectHint(label, facts(requestPending = true, requestAgeMs = 2_000L))
        )
        assertEquals(
            "an expired attempt is over, so the row is actionable again",
            "last server",
            policy.reconnectHint(label, facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS))
        )
    }

    @Test fun `a reconnect that cannot run explains itself`() {
        assertNull("nothing blocks it", policy.reconnectBlockedReason(label, facts()))
        assertTrue(
            "no saved server",
            policy.reconnectBlockedReason(null, facts())!!.contains("No server is saved")
        )
        assertTrue(
            "no engine",
            policy.reconnectBlockedReason(label, facts(engineInstalled = false))!!.contains(policy.NO_ENGINE)
        )
        assertTrue(
            "already tunnelled",
            policy.reconnectBlockedReason(label, facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE))!!
                .contains("already carrying this device's traffic")
        )
        assertTrue(
            "attempt in flight",
            policy.reconnectBlockedReason(label, facts(requestPending = true))!!.contains("still open")
        )
        assertNull(
            "an expired attempt does not block",
            policy.reconnectBlockedReason(label, facts(requestPending = true, requestAgeMs = policy.REQUEST_TIMEOUT_MS))
        )
    }

    @Test fun `each state carries the weight it deserves`() {
        assertEquals(
            PhormiVpnStatePolicy.Severity.GOOD,
            policy.verdict(
                facts(tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE, engine = PhormiVpnStatePolicy.Engine.CONNECTED),
                label
            ).severity
        )
        assertEquals(
            PhormiVpnStatePolicy.Severity.CAUTION,
            policy.verdict(facts(requestPending = true), label).severity
        )
        assertEquals(
            PhormiVpnStatePolicy.Severity.CAUTION,
            policy.verdict(facts(engineInstalled = false), label).severity
        )
        assertEquals(
            PhormiVpnStatePolicy.Severity.BAD,
            policy.verdict(facts(engine = PhormiVpnStatePolicy.Engine.REFUSED), label).severity
        )
        assertEquals(
            PhormiVpnStatePolicy.Severity.BAD,
            policy.verdict(facts(engine = PhormiVpnStatePolicy.Engine.CONNECTED), label).severity
        )
        assertEquals(
            PhormiVpnStatePolicy.Severity.NEUTRAL,
            policy.verdict(facts(), label).severity
        )
    }

    @Test fun `the diagnostics sheet names where each answer came from`() {
        val evidence = facts(
            tunnel = PhormiVpnStatePolicy.Tunnel.ACTIVE,
            engine = PhormiVpnStatePolicy.Engine.CONNECTED,
            engineMessage = "Connection reset by peer",
            requestPending = true,
            requestAgeMs = 12_000L,
            engineProgressSeen = true,
            notificationsAllowed = false
        )
        val text = policy.diagnostics(
            evidence,
            policy.verdict(evidence, label),
            "de.blinkt.openvpn",
            listOf("de.blinkt.openvpn")
        )
        assertTrue("the verdict leads", text.contains("Connected · $label"))
        assertTrue(text.contains("Device tunnel: active"))
        assertTrue("the engine's own words are quoted", text.contains("Connection reset by peer"))
        assertTrue(text.contains("Open request: yes, waiting 12 seconds"))
        assertTrue(text.contains("Engine showed movement: yes"))
        assertTrue(text.contains("Active engine: de.blinkt.openvpn"))
        assertTrue(text.contains("VPN engines available: de.blinkt.openvpn"))
        assertTrue(
            "a refused notification permission is visible in the diagnostics",
            text.contains("Shade notifications: not allowed for Phormi")
        )
        assertTrue(text.contains("A request expires after 90 seconds"))

        val nothing = policy.diagnostics(
            facts(),
            policy.verdict(facts(), null),
            null,
            emptyList()
        )
        assertTrue(nothing.contains("Device tunnel: none"))
        assertTrue(nothing.contains("Engine report: nothing heard from it"))
        assertTrue(nothing.contains("Open request: no"))
        assertTrue(nothing.contains("Active engine: none bound"))
        assertTrue(nothing.contains("VPN engines available: none"))
        assertTrue(nothing.contains("Shade notifications: allowed"))
    }

    @Test fun `ages are said in words a person can check`() {
        assertEquals("0 seconds", policy.ageWords(0L))
        assertEquals("1 second", policy.ageWords(999L))
        assertEquals("45 seconds", policy.ageWords(45_000L))
        assertEquals("short waits stay in seconds", "60 seconds", policy.ageWords(60_000L))
        assertEquals("90 seconds", policy.ageWords(90_000L))
        assertEquals("2 minutes", policy.ageWords(120_000L))
        assertEquals("3 minutes", policy.ageWords(180_000L))
        assertEquals("2 hours", policy.ageWords(7_200_000L))
        assertEquals("a negative age is not a thing", "0 seconds", policy.ageWords(-5_000L))
    }
    @Test fun `another application VPN is not claimed or disconnected as Phormi VPN`() {
        val result = policy.verdict(facts(tunnel = PhormiVpnStatePolicy.Tunnel.OTHER), label)
        assertEquals(PhormiVpnStatePolicy.Kind.OFF, result.kind)
        assertFalse(result.connected)
        assertFalse(result.disconnectEnabled)
        assertTrue(result.connectEnabled)
        assertTrue(result.statusText().contains("another VPN", ignoreCase = true))
    }

    @Test fun `a VPN with unknown owner is never confirmed as Phormi VPN`() {
        val result = policy.verdict(facts(tunnel = PhormiVpnStatePolicy.Tunnel.UNVERIFIED,
            engine = PhormiVpnStatePolicy.Engine.CONNECTED), label)
        assertEquals(PhormiVpnStatePolicy.Kind.TUNNEL_UNCONFIRMED, result.kind)
        assertFalse(result.connected)
        assertTrue(result.statusText().contains("ownership not confirmed"))
    }
}
