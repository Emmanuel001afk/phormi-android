package com.uong.phormi

/**
 * Pure decisions about what Phormi is allowed to claim about a VPN.
 *
 * Phormi runs its embedded OpenVPN engine as an Android VPN service. "Did it connect" is a
 * question Phormi can only answer from evidence:
 *
 * - the operating system, which knows whether a VPN transport is carrying this device's
 *   traffic ([Tunnel]); and
 * - the engine's own status callback, which reports the attempt it is making ([Engine]).
 *
 * An earlier build answered from neither. It stored `vpn_requested = true` the moment a request
 * left the app and read that flag back as a connection, so a request that was cancelled inside
 * the other app - or a volunteer server that simply did not answer - left Phormi claiming a
 * tunnel forever: Connect stayed disabled with no disabled styling, an unswipeable notification
 * said "Connected", and the reconnect shortcut refused to run because it believed a tunnel was
 * already up. A request is not a connection, and nothing here reports one from a request alone.
 */
object PhormiVpnStatePolicy {

    /**
     * How long an unanswered connect request may keep the word "connecting".
     *
     * The engine can hand the attempt to its own screen, where the user may walk away without
     * any result coming back to Phormi. Rather than spin forever, the request expires and the
     * screen says what is true: nothing arrived.
     */
    const val REQUEST_TIMEOUT_MS = 90_000L

    /** What the screen says when no supported engine is installed. */
    const val NO_ENGINE = "Embedded VPN engine unavailable"

    /** Why an expired request is not a failure of the server. */
    const val UNANSWERED = "Phormi asked the OpenVPN engine to connect and no tunnel appeared."

    /** The engine claims a tunnel the operating system cannot see. */
    const val CONTRADICTED = "The engine reported a connection, but this device has no VPN tunnel."

    /** A VPN network exists that is not carrying the device's traffic. */
    const val BACKGROUND_TUNNEL = "Another VPN network exists on this device, but it is not carrying its traffic."

    /** A VPN transport is carrying the device's traffic and the engine confirms it started it. */
    enum class Tunnel {
        /** No VPN network at all. */
        NONE,

        /** The default network is a VPN, so this device's traffic goes through the tunnel. */
        ACTIVE,

        /** Another application owns the default VPN. */
        OTHER,

        /** Android did not provide the default VPN owner. */
        UNVERIFIED,

        /** A VPN network exists but is not the default, so it carries only the apps it was given. */
        BACKGROUND
    }

    /**
     * The engine's report, normalised from the `ConnectionStatus` level and log state it sends
     * through `IOpenVPNStatusCallback.newStatus`.
     */
    enum class Engine {
        /** Nothing has been heard from the engine, or it sent a state this policy does not map. */
        UNKNOWN,

        /** The engine accepted the request and is preparing to dial. */
        STARTING,

        /** The engine is dialling the server. */
        CONNECTING,

        /** The engine is waiting for the user to answer a prompt on its own screen. */
        AWAITING_INPUT,

        /** The engine's tunnel is up. */
        CONNECTED,

        /** The engine paused a tunnel it had established. */
        PAUSED,

        /** The server rejected the credentials or the handshake. */
        REFUSED,

        /** The server could not be reached, including because there is no network to reach it on. */
        UNREACHABLE,

        /** The engine stopped, or was never running an attempt. */
        STOPPED;

        /** True when the attempt visibly got off the ground, so a later stop is news. */
        val isProgress: Boolean
            get() = this == STARTING || this == CONNECTING || this == AWAITING_INPUT ||
                this == CONNECTED || this == PAUSED

        /** True when the engine reported an end it did not choose. */
        val isFailure: Boolean
            get() = this == REFUSED || this == UNREACHABLE
    }

    /**
     * Map one engine status push onto [Engine].
     *
     * The level is the engine's `ConnectionStatus` name; the state is its log state, used only
     * for the cases the level leaves ambiguous. Unknown values stay [Engine.UNKNOWN] instead of
     * being guessed at, because a wrong guess is what this policy exists to prevent.
     */
    fun engineFrom(level: String?, state: String?): Engine {
        val normalisedState = state?.trim()?.uppercase()?.replace(' ', '_').orEmpty()
        return when (level?.trim()?.uppercase()) {
            "LEVEL_CONNECTED" -> Engine.CONNECTED
            "LEVEL_VPNPAUSED" -> Engine.PAUSED
            "LEVEL_START" -> Engine.STARTING
            "LEVEL_WAITING_FOR_USER_INPUT" -> Engine.AWAITING_INPUT
            "LEVEL_CONNECTING_SERVER_REPLIED", "LEVEL_CONNECTING_NO_SERVER_REPLY_YET" -> Engine.CONNECTING
            "LEVEL_AUTH_FAILED" -> Engine.REFUSED
            "LEVEL_NONETWORK" -> Engine.UNREACHABLE
            "LEVEL_NOTCONNECTED" -> when (normalisedState) {
                "CONNECTED" -> Engine.CONNECTED
                else -> Engine.STOPPED
            }
            "UNKNOWN_LEVEL" -> when (normalisedState) {
                "CONNECTED" -> Engine.CONNECTED
                "NOPROCESS" -> Engine.STOPPED
                else -> Engine.UNKNOWN
            }
            else -> when (normalisedState) {
                "CONNECTED" -> Engine.CONNECTED
                "NOPROCESS" -> Engine.STOPPED
                else -> Engine.UNKNOWN
            }
        }
    }

    /**
     * Everything this policy is allowed to know.
     *
     * @param tunnel what the operating system reports about VPN networks
     * @param engine the last state the engine sent, or [Engine.UNKNOWN] if it sent none
     * @param engineMessage the engine's own words for that state, when it sent any
     * @param requestPending a connect request was sent and has not been resolved
     * @param requestAgeMs how long that request has been waiting; 0 when none is pending
     * @param engineProgressSeen the engine reported real movement after the request was sent,
     *   which is what separates "it stopped" from "the first push was only its history"
     * @param engineInstalled a supported OpenVPN client is present on the device
     * @param notificationsAllowed Phormi may post to the shade, so a status can be shown there
     * @param userAskedToStop the last thing the user did was ask for the tunnel to come down
     * @param stopReason what the user declined or asked for, in words, when Phormi knows it
     */
    data class Facts(
        val tunnel: Tunnel,
        val engine: Engine,
        val engineMessage: String? = null,
        val requestPending: Boolean = false,
        val requestAgeMs: Long = 0L,
        val engineProgressSeen: Boolean = false,
        val engineInstalled: Boolean = true,
        val notificationsAllowed: Boolean = true,
        val userAskedToStop: Boolean = false,
        val stopReason: String? = null
    )

    /** A shade entry, or nothing. Absence means "cancel whatever is there". */
    data class Notice(val title: String, val text: String, val ongoing: Boolean)

    /** Which honest statement the evidence supports. */
    enum class Kind {
        NO_ENGINE,
        CONNECTED,
        TUNNEL_UNCONFIRMED,
        CONNECTING,
        AWAITING_INPUT,
        STOPPED,
        UNANSWERED,
        REFUSED,
        UNREACHABLE,
        CONTRADICTED,
        OFF
    }

    /** How strongly the screen should colour a state. Kept here so the ranking is testable. */
    enum class Severity { GOOD, CAUTION, BAD, NEUTRAL }

    /**
     * What the screen, the buttons and the shade are allowed to say.
     *
     * @param connected a tunnel is up, so Disconnect is the live control and the notification is
     *   ongoing
     * @param notice the shade entry for this state, or null when this state deserves none
     */
    data class Verdict(
        val kind: Kind,
        val headline: String,
        val detail: String?,
        val connected: Boolean,
        val connectEnabled: Boolean,
        val disconnectEnabled: Boolean,
        val disconnectLabel: String,
        val notice: Notice?
    ) {
        /** How strongly this state should be coloured. */
        val severity: Severity
            get() = when (kind) {
                Kind.CONNECTED -> Severity.GOOD
                Kind.TUNNEL_UNCONFIRMED, Kind.CONNECTING, Kind.AWAITING_INPUT, Kind.NO_ENGINE ->
                    Severity.CAUTION
                Kind.STOPPED, Kind.UNANSWERED, Kind.REFUSED, Kind.UNREACHABLE, Kind.CONTRADICTED ->
                    Severity.BAD
                Kind.OFF -> Severity.NEUTRAL
            }

        /** The status block as printed: headline, then the detail on its own line. */
        fun statusText(): String =
            listOf(headline.trim(), detail?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private const val DISCONNECT = "Disconnect"
    private const val CANCEL = "Cancel attempt"

    private fun named(label: String?): String {
        val trimmed = label?.trim().orEmpty()
        return if (trimmed.isEmpty()) "the saved server" else trimmed
    }

    /**
     * "45 seconds", "3 minutes" - the age of a request, in words a person can check.
     *
     * Rounded to the nearest second and kept in seconds for the first two minutes, because the
     * interesting waits here are short: [REQUEST_TIMEOUT_MS] has to read as 90 seconds rather
     * than as a rounded minute the user cannot match to anything.
     */
    fun ageWords(ageMs: Long): String {
        val seconds = (ageMs.coerceAtLeast(0L) + 500L) / 1000L
        return when {
            seconds < 120L -> "$seconds second${if (seconds == 1L) "" else "s"}"
            seconds < 3_600L -> {
                val minutes = seconds / 60L
                "$minutes minute${if (minutes == 1L) "" else "s"}"
            }
            else -> {
                val hours = seconds / 3_600L
                "$hours hour${if (hours == 1L) "" else "s"}"
            }
        }
    }

    /** A request that has waited longer than [REQUEST_TIMEOUT_MS] is no longer "connecting". */
    fun requestExpired(facts: Facts): Boolean =
        facts.requestPending && facts.requestAgeMs >= REQUEST_TIMEOUT_MS

    /**
     * The one statement the evidence supports.
     *
     * Precedence, from strongest evidence to weakest:
     *
     * 1. the operating system sees a VPN carrying the device's traffic - a tunnel is up, whether
     *    or not the engine agrees or even exists, because traffic really is being routed;
     * 2. no engine at all - nothing can be claimed, and Connect stays tappable so a tap can say
     *    what is missing;
     * 3. the engine's own report of a refusal or an unreachable server;
     * 4. a request still inside its timeout - "connecting", never "connected";
     * 5. an expired request, or an attempt the engine visibly stopped;
     * 6. off, with whatever the OS knows about a background VPN appended.
     *
     * The engine reporting CONNECTED while the OS sees no tunnel is called out rather than
     * believed: that is the stale claim this policy exists to break.
     */
    fun verdict(facts: Facts, label: String?): Verdict {
        val server = named(label)
        if (facts.tunnel == Tunnel.ACTIVE) {
            val confirmed = facts.engine == Engine.CONNECTED
            val detail = when {
                confirmed -> "This device's traffic is routed through the tunnel the OpenVPN engine is running."
                facts.engine == Engine.PAUSED ->
                    "Traffic is still routed through a VPN, but the engine has paused the tunnel it started."
                facts.engine == Engine.UNKNOWN ->
                    "Traffic is routed through a VPN, and Phormi has heard nothing from the engine to confirm " +
                        "it started that tunnel."
                else ->
                    "Traffic is routed through a VPN, but the engine reports ${describe(facts.engine)}, " +
                        "so Phormi cannot confirm this is the tunnel it asked for."
            }
            val title = if (confirmed) "Phormi VPN · Connected" else "VPN tunnel up · not confirmed"
            return Verdict(
                kind = if (confirmed) Kind.CONNECTED else Kind.TUNNEL_UNCONFIRMED,
                headline = if (confirmed) "Connected · $server" else "A VPN tunnel is up · not confirmed as Phormi's",
                detail = detail,
                connected = true,
                connectEnabled = false,
                disconnectEnabled = true,
                disconnectLabel = DISCONNECT,
                notice = notice(facts, title, if (confirmed) "$server · traffic is routed through the tunnel" else detail, ongoing = true)
            )
        }
        if (facts.tunnel == Tunnel.UNVERIFIED) {
            return Verdict(
                kind = Kind.TUNNEL_UNCONFIRMED,
                headline = "A VPN is active · ownership not confirmed",
                detail = "Android did not identify the VPN owner. Phormi cannot confirm which app owns this tunnel.",
                connected = false,
                connectEnabled = true,
                disconnectEnabled = facts.engine == Engine.CONNECTED || facts.requestPending,
                disconnectLabel = DISCONNECT,
                notice = null
            )
        }
        if (!facts.engineInstalled) {
            // Nothing can be claimed without an engine to run a profile, and Connect stays
            // tappable so a tap can say what is missing rather than leaving a dead button.
            return Verdict(
                kind = Kind.NO_ENGINE,
                headline = NO_ENGINE,
                detail = "This build does not contain the required VPN engine files for this device.",
                connected = false,
                connectEnabled = true,
                disconnectEnabled = false,
                disconnectLabel = DISCONNECT,
                notice = null
            )
        }
        if (facts.engine == Engine.REFUSED) {
            return failure(
                facts,
                kind = Kind.REFUSED,
                headline = "The server refused the connection",
                detail = facts.engineMessage?.takeIf { it.isNotBlank() }
                    ?: "The OpenVPN engine could not authenticate with $server.",
                noticeTitle = "Phormi VPN · not connected",
                noticeText = "$server refused the connection"
            )
        }
        if (facts.engine == Engine.UNREACHABLE) {
            return failure(
                facts,
                kind = Kind.UNREACHABLE,
                headline = "The server could not be reached",
                detail = facts.engineMessage?.takeIf { it.isNotBlank() }
                    ?: "The OpenVPN engine got no answer from $server. Public servers come and go; try another.",
                noticeTitle = "Phormi VPN · not connected",
                noticeText = "$server could not be reached"
            )
        }
        if (facts.engine == Engine.CONNECTED) {
            // The engine says it is up and the operating system says no VPN carries this device.
            // Believe the operating system: it is the one that routes packets.
            return failure(
                facts,
                kind = Kind.CONTRADICTED,
                headline = "No tunnel, whatever the engine reported",
                detail = CONTRADICTED + " Phormi will not claim a connection it cannot see.",
                noticeTitle = "Phormi VPN · not connected",
                noticeText = CONTRADICTED
            )
        }
        if (facts.requestPending) {
            if (requestExpired(facts)) {
                return failure(
                    facts,
                    kind = Kind.UNANSWERED,
                    headline = "No answer from the OpenVPN engine",
                    detail = "$server · " + UNANSWERED + " It has been ${ageWords(facts.requestAgeMs)}. " +
                        "Nothing is protected; try again or pick another server.",
                    noticeTitle = "Phormi VPN · not connected",
                    noticeText = UNANSWERED
                )
            }
            if (facts.engine == Engine.AWAITING_INPUT) {
                return Verdict(
                    kind = Kind.AWAITING_INPUT,
                    headline = "Waiting for VPN permission",
                    detail = "The VPN engine needs an answer before it can dial $server. " +
                        "Nothing is protected until the tunnel is up.",
                    connected = false,
                    connectEnabled = false,
                    disconnectEnabled = true,
                    disconnectLabel = CANCEL,
                    notice = notice(facts, "Phormi VPN · waiting for you", "Answer the VPN permission prompt", ongoing = false)
                )
            }
            if (facts.engine == Engine.STOPPED && facts.engineProgressSeen) {
                return failure(
                    facts,
                    kind = Kind.STOPPED,
                    headline = "The attempt was stopped",
                    detail = facts.engineMessage?.takeIf { it.isNotBlank() }
                        ?: "The OpenVPN engine started on $server and then stopped before a tunnel came up.",
                    noticeTitle = "Phormi VPN · not connected",
                    noticeText = "The attempt to reach $server stopped"
                )
            }
            val detail = when (facts.engine) {
                Engine.CONNECTING -> "The engine is dialling $server. Nothing is protected until the tunnel is up."
                Engine.STARTING -> "The engine accepted the profile for $server and is preparing to dial."
                Engine.STOPPED -> "The engine is idle while the request to $server is still open. " +
                    "Nothing is protected until the tunnel is up."
                else -> "Phormi handed the profile for $server to the engine and is waiting. " +
                    "Nothing is protected until the tunnel is up."
            }
            return Verdict(
                kind = Kind.CONNECTING,
                headline = "Connecting · $server",
                detail = detail,
                connected = false,
                connectEnabled = false,
                disconnectEnabled = true,
                disconnectLabel = CANCEL,
                notice = notice(facts, "Phormi VPN · connecting", "$server · not connected yet", ongoing = false)
            )
        }
        val offDetail = buildString {
            when {
                facts.userAskedToStop -> append(
                    facts.stopReason?.takeIf { it.isNotBlank() }
                        ?: "You asked the engine to stop, and no VPN tunnel is up."
                )
                facts.engine == Engine.PAUSED -> append("The engine has paused its tunnel and no VPN is carrying this device's traffic.")
                label.isNullOrBlank() -> append("Pick a server, then tap Connect. Nothing is routed through a tunnel.")
                else -> append("$server is saved. Nothing is routed through a tunnel.")
            }
            if (facts.tunnel == Tunnel.OTHER) {
                append(" Another app owns the active VPN; starting Phormi VPN will replace it.")
            }
            if (facts.tunnel == Tunnel.BACKGROUND) {
                if (isNotEmpty()) append(" ")
                append(BACKGROUND_TUNNEL)
            }
        }.trim()
        return Verdict(
            kind = Kind.OFF,
            headline = if (facts.tunnel == Tunnel.OTHER) "Phormi VPN off · another VPN is active"
                else if (facts.userAskedToStop) "Disconnected · no tunnel is up" else "Off · no tunnel is up",
            detail = offDetail,
            connected = false,
            connectEnabled = true,
            disconnectEnabled = false,
            disconnectLabel = DISCONNECT,
            notice = null
        )
    }

    private fun failure(
        facts: Facts,
        kind: Kind,
        headline: String,
        detail: String,
        noticeTitle: String,
        noticeText: String
    ): Verdict = Verdict(
        kind = kind,
        headline = headline,
        detail = detail,
        connected = false,
        connectEnabled = true,
        disconnectEnabled = false,
        disconnectLabel = DISCONNECT,
        notice = notice(facts, noticeTitle, noticeText, ongoing = false)
    )

    /**
     * Notifications are gated on `POST_NOTIFICATIONS` from API 33, so a state that should be
     * visible in the shade may not be. Asking for a notification that cannot be posted is what
     * produced a shade entry nobody could see; return null and let the screen say it instead.
     */
    private fun notice(facts: Facts, title: String, text: String, ongoing: Boolean): Notice? =
        if (facts.notificationsAllowed) Notice(title, text, ongoing) else null

    /** One word-ish answer about the device's VPN networks, for the diagnostics sheet. */
    fun tunnelWords(tunnel: Tunnel): String = when (tunnel) {
        Tunnel.NONE -> "none - no VPN network on this device"
        Tunnel.ACTIVE -> "active - Android identifies Phormi as the VPN owner"
        Tunnel.OTHER -> "active - owned by another app"
        Tunnel.UNVERIFIED -> "active - Android did not identify the VPN owner"
        Tunnel.BACKGROUND -> "background - a VPN network exists but is not carrying this device's traffic"
    }

    /** The engine's report in words, for the diagnostics sheet. */
    fun engineWords(engine: Engine): String = when (engine) {
        Engine.UNKNOWN -> "nothing heard from it"
        Engine.STARTING -> "starting"
        Engine.CONNECTING -> "dialling the server"
        Engine.AWAITING_INPUT -> "waiting for the user on its own screen"
        Engine.CONNECTED -> "reports its tunnel is up"
        Engine.PAUSED -> "reports a paused tunnel"
        Engine.REFUSED -> "reports the server refused it"
        Engine.UNREACHABLE -> "reports it could not reach the server"
        Engine.STOPPED -> "reports it is not running an attempt"
    }

    /**
     * The evidence behind the current verdict, for the diagnostics sheet.
     *
     * Every line names where the answer came from, so a claim on this screen can be checked
     * against the thing that produced it instead of taken on trust.
     */
    fun diagnostics(
        facts: Facts,
        verdict: Verdict,
        boundClient: String?,
        installedClients: List<String>
    ): String = buildString {
        append("Right now\n")
        append(verdict.statusText())
        append("\n\nWhat that is based on\n")
        append("Device tunnel: ").append(tunnelWords(facts.tunnel)).append('\n')
        append("Engine report: ").append(engineWords(facts.engine))
        facts.engineMessage?.takeIf { it.isNotBlank() }?.let { append(" - ").append(it) }
        append('\n')
        append(
            "Open request: " +
                if (facts.requestPending) "yes, waiting ${ageWords(facts.requestAgeMs)}" else "no"
        ).append('\n')
        append("Engine showed movement: ").append(if (facts.engineProgressSeen) "yes" else "no").append('\n')
        append("Active engine: ").append(boundClient ?: "none bound").append('\n')
        append("VPN engines available: ")
            .append(if (installedClients.isEmpty()) "none" else installedClients.joinToString())
            .append('\n')
        append("Shade notifications: ")
            .append(if (facts.notificationsAllowed) "allowed" else "not allowed for Phormi")
            .append('\n')
        append("A request expires after ").append(ageWords(REQUEST_TIMEOUT_MS)).append('.')
    }

    private fun describe(engine: Engine): String = when (engine) {
        Engine.UNKNOWN -> "nothing"
        Engine.STARTING -> "that it is starting"
        Engine.CONNECTING -> "that it is still dialling"
        Engine.AWAITING_INPUT -> "that it is waiting for input"
        Engine.CONNECTED -> "a connection"
        Engine.PAUSED -> "a paused tunnel"
        Engine.REFUSED -> "a refused connection"
        Engine.UNREACHABLE -> "an unreachable server"
        Engine.STOPPED -> "that it stopped"
    }

    /**
     * Whether the reconnect shortcut has something to do.
     *
     * It used to refuse whenever the stored request flag was set, which is exactly the flag that
     * could stick - so the shortcut died permanently after one unanswered attempt. The real
     * question is whether a profile is saved, an engine exists to run it, no tunnel is carrying
     * this device's traffic, and no request is already open.
     *
     * An engine that claims CONNECTED while no tunnel exists does not block a retry: its claim is
     * the thing [verdict] already refused to believe, and the user asking for a tunnel is the
     * stronger evidence. Neither does a request that has already expired - that one is over, and
     * refusing to try again is how the shortcut came to be permanently dead.
     */
    fun canReconnect(label: String?, facts: Facts): Boolean =
        reconnectBlockedReason(label, facts) == null

    /**
     * The state the browser menu prints next to "VPN".
     *
     * Short on purpose: the menu row is a summary, and the VPN screen is where the evidence is
     * spelled out.
     */
    fun menuLabel(verdict: Verdict): String = when (verdict.kind) {
        Kind.CONNECTED -> "Connected"
        Kind.TUNNEL_UNCONFIRMED -> "Tunnel up · unconfirmed"
        Kind.CONNECTING -> "Connecting"
        Kind.AWAITING_INPUT -> "Waiting for VPN permission"
        Kind.NO_ENGINE -> "VPN engine unavailable"
        Kind.STOPPED, Kind.UNANSWERED, Kind.REFUSED, Kind.UNREACHABLE, Kind.CONTRADICTED -> "Not connected"
        Kind.OFF -> "Off"
    }

    /**
     * The reconnect row's own summary, so the reason it cannot run is visible before it is tapped.
     *
     * The row stays tappable: tapping opens the VPN screen, which says the same thing in full.
     * An inert row that explains nothing is the failure mode this policy is here to end.
     */
    fun reconnectHint(label: String?, facts: Facts): String = when {
        label.isNullOrBlank() -> "no server saved"
        !facts.engineInstalled -> "VPN engine unavailable"
        facts.tunnel == Tunnel.ACTIVE -> "a tunnel is already up"
        facts.requestPending && !requestExpired(facts) -> "an attempt is in flight"
        else -> "last server"
    }

    /**
     * Why a reconnect cannot run, or null when it can.
     *
     * The shortcut used to return quietly whenever the stored request flag was set, which is the
     * flag that could stick, so a menu row turned into a no-op with nothing to explain it. A row
     * that cannot do its job says why.
     */
    fun reconnectBlockedReason(label: String?, facts: Facts): String? = when {
        label.isNullOrBlank() -> "No server is saved yet. Open the VPN screen and pick one first."
        !facts.engineInstalled ->
            "$NO_ENGINE, so there is nothing to reconnect with in this build."
        facts.tunnel == Tunnel.ACTIVE ->
            "A VPN tunnel is already carrying this device's traffic."
        facts.requestPending && !requestExpired(facts) ->
            "A connection attempt is still open. Wait for it, or cancel it first."
        else -> null
    }
}
