package com.uong.phormi

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The process-scoped owner of what Phormi knows about its VPN.
 *
 * A VPN screen that closes must not take the truth with it. The tunnel outlives the activity, the
 * engine outlives it too, and a notification that claims a connection has to be able to stop
 * claiming it at three in the morning when the server dies. So the evidence lives here, for as
 * long as the process does:
 *
 * - the operating system's default-network callback, which is the only source that cannot lie
 *   about whether this device's traffic is inside a tunnel;
 * - the engine's own status callback, which says what the attempt is doing;
 * - one persisted timestamp for "a request is open", which expires instead of sticking.
 *
 * There is deliberately no persisted "connected" flag. An earlier build stored exactly that,
 * wrote it when a request left the app, and then read it back as a connection: Connect stayed
 * disabled with no disabled styling, an unswipeable notification said Connected, Disconnect
 * claimed success without ever reaching the engine, and the reconnect shortcut refused to run
 * because it believed the lie. Everything here is derived from evidence instead, and the derived
 * answer is computed by [PhormiVpnStatePolicy] so it can be tested without a device.
 */
object PhormiVpnMonitor : OpenVpnController.Listener {

    const val PREFS = "phormi_vpn"
    const val KEY_LABEL = "selected_label"
    const val KEY_PROFILE = "selected_ovpn"
    const val KEY_IP = "selected_ip"
    const val KEY_SOURCE = "selected_source"

    /** When the current connect request was sent, or 0 when none is open. */
    const val KEY_PENDING_SINCE = "pending_since"

    /** Set when the last thing the user did was ask for the tunnel to come down. */
    const val KEY_STOPPED_BY_USER = "stopped_by_user"

    /** How often a bind may be retried after the engine drops before giving up until the next change. */
    private const val MAX_BIND_ATTEMPTS = 3
    private const val REBIND_DELAY_MS = 3_000L
    private const val INSTALL_CACHE_MS = 30_000L

    /** Called on the main thread whenever the honest answer changes. */
    interface Listener {
        fun onVpnState(verdict: PhormiVpnStatePolicy.Verdict, facts: PhormiVpnStatePolicy.Facts)
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private var appContext: Context? = null
    private var controller: OpenVpnController? = null
    private var activityRef: WeakReference<Activity> = WeakReference(null)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var timeoutTask: Runnable? = null
    private var rebindTask: Runnable? = null
    private var bindAttempts = 0
    private var screenOpen = false
    private var lastVerdict: PhormiVpnStatePolicy.Verdict? = null
    private var installedCache = false
    private var installedCheckedAt = 0L

    @Volatile
    private var tunnel = PhormiVpnStatePolicy.Tunnel.NONE

    @Volatile
    private var engine = PhormiVpnStatePolicy.Engine.UNKNOWN

    @Volatile
    private var engineMessage: String? = null

    @Volatile
    private var progressSeen = false

    /** What the user declined, in words, when the last thing they did was stop an attempt. */
    @Volatile
    private var stopReason: String? = null

    /**
     * Whether a supported client is installed, checked at most once every
     * [INSTALL_CACHE_MS]. The package manager is asked again whenever the VPN screen opens, so
     * installing a client is noticed without waiting.
     */
    private fun engineInstalled(context: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - installedCheckedAt > INSTALL_CACHE_MS) {
            installedCache = engineController(context).isInstalled()
            installedCheckedAt = now
        }
        return installedCache
    }

    /**
     * Start watching. Idempotent, main-thread safe, and cheap: one default-network callback and
     * no binder until something actually needs the engine.
     */
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        // An older build persisted `vpn_requested` and read it back as "connected". Nothing reads
        // it now; removing it stops a leftover true from confusing anyone who inspects the file.
        prefs(app).edit().remove("vpn_requested").apply()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            tunnel = readTunnel(app)
            registerNetworkCallback(app)
            recompute()
        } else {
            main.post { start(app) }
        }
    }

    private fun registerNetworkCallback(context: Context) {
        if (networkCallback != null) return
        val manager = connectivity(context) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetworkChanged(context)
            override fun onLost(network: Network) = onNetworkChanged(context)
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                onNetworkChanged(context)

            override fun onUnavailable() = onNetworkChanged(context)
        }
        val registered = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        if (registered) networkCallback = callback
    }

    private fun onNetworkChanged(context: Context) {
        main.post {
            tunnel = readTunnel(context)
            if (tunnel == PhormiVpnStatePolicy.Tunnel.ACTIVE) {
                // The strongest evidence there is: whatever the request was, it is over.
                clearPending(context)
                setStoppedByUser(context, false)
            }
            recompute()
        }
    }

    /**
     * What the operating system says about VPN networks.
     *
     * [PhormiVpnStatePolicy.Tunnel.ACTIVE] means the default network is a VPN, so this device's
     * traffic really is inside a tunnel. A VPN network that is not the default carries only the
     * apps it was given, which is not the same claim and must not be reported as one.
     */
    private fun readTunnel(context: Context): PhormiVpnStatePolicy.Tunnel {
        val manager = connectivity(context) ?: return PhormiVpnStatePolicy.Tunnel.NONE
        return try {
            val active = manager.activeNetwork
            val activeCaps = if (active == null) null else manager.getNetworkCapabilities(active)
            if (activeCaps != null && activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S)
                    return PhormiVpnStatePolicy.Tunnel.UNVERIFIED
                val owner = activeCaps.ownerUid
                return when (owner) {
                    android.os.Process.myUid() -> PhormiVpnStatePolicy.Tunnel.ACTIVE
                    -1 -> PhormiVpnStatePolicy.Tunnel.UNVERIFIED
                    else -> PhormiVpnStatePolicy.Tunnel.OTHER
                }
            }
            val anyVpn = manager.allNetworks.any { network ->
                manager.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            if (anyVpn) PhormiVpnStatePolicy.Tunnel.BACKGROUND else PhormiVpnStatePolicy.Tunnel.NONE
        } catch (_: Exception) {
            // Without an answer, claim nothing.
            PhormiVpnStatePolicy.Tunnel.NONE
        }
    }

    private fun connectivity(context: Context): ConnectivityManager? =
        runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The saved selection, which both this screen and the reconnect shortcut read. */
    fun savedLabel(context: Context): String? = prefs(context).getString(KEY_LABEL, null)

    fun saveSelection(context: Context, server: PhormiVpnSourcePolicy.Server) {
        prefs(context).edit()
            .putString(KEY_LABEL, "${server.country} ${server.ip.ifBlank { server.host }}")
            .putString(KEY_PROFILE, server.ovpnBase64)
            .putString(KEY_IP, server.ip)
            .putString(KEY_SOURCE, server.sources.joinToString(" + "))
            .apply()
        recompute()
    }

    fun clearSelection(context: Context) {
        prefs(context).edit()
            .remove(KEY_LABEL).remove(KEY_PROFILE).remove(KEY_IP).remove(KEY_SOURCE)
            .apply()
        recompute()
    }

    private fun pendingSince(context: Context): Long = prefs(context).getLong(KEY_PENDING_SINCE, 0L)

    private fun isPending(context: Context): Boolean = pendingSince(context) > 0L

    private fun clearPending(context: Context) {
        if (!isPending(context)) return
        prefs(context).edit().putLong(KEY_PENDING_SINCE, 0L).apply()
        cancelTimeout()
    }

    private fun setStoppedByUser(context: Context, value: Boolean) {
        if (prefs(context).getBoolean(KEY_STOPPED_BY_USER, false) == value) return
        prefs(context).edit().putBoolean(KEY_STOPPED_BY_USER, value).apply()
    }

    /** Everything the policy is allowed to know, assembled from evidence. */
    fun facts(context: Context): PhormiVpnStatePolicy.Facts {
        val app = context.applicationContext
        val since = pendingSince(app)
        val pending = since > 0L
        return PhormiVpnStatePolicy.Facts(
            tunnel = tunnel,
            engine = engine,
            engineMessage = engineMessage,
            requestPending = pending,
            requestAgeMs = if (pending) (System.currentTimeMillis() - since).coerceAtLeast(0L) else 0L,
            engineProgressSeen = progressSeen,
            engineInstalled = engineInstalled(app),
            notificationsAllowed = PhormiNotificationManager.canPost(app),
            userAskedToStop = prefs(app).getBoolean(KEY_STOPPED_BY_USER, false),
            stopReason = stopReason
        )
    }

    /** The current honest answer. Cheap enough for a menu row to ask. */
    fun verdict(context: Context): PhormiVpnStatePolicy.Verdict =
        PhormiVpnStatePolicy.verdict(facts(context), savedLabel(context.applicationContext))

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** The VPN screen is in front of the user, so it wants the engine bound while it is open. */
    fun screenOpened(activity: Activity) {
        appContext = activity.applicationContext
        screenOpen = true
        // A client may have been installed since the last look; the screen is where it matters.
        installedCheckedAt = 0L
        activityRef = WeakReference(activity)
        tunnel = readTunnel(activity)
        registerNetworkCallback(activity.applicationContext)
        updateBinding()
        recompute()
    }

    /**
     * The screen went away. The reference is deliberately kept until [screenDestroyed]: a consent
     * prompt in the engine's own app stops this screen while it is still needed to receive the
     * result, and both holders keep it weakly, so nothing is retained that can be collected.
     */
    fun screenClosed(activity: Activity) {
        screenOpen = false
        updateBinding()
        recompute()
    }

    /** The screen is gone for good: forget it, so a prompt cannot be aimed at a dead activity. */
    fun screenDestroyed(activity: Activity) {
        if (activityRef.get() === activity) activityRef = WeakReference(null)
        controller?.releaseActivity(activity)
    }

    /** Which client Phormi is talking to, for the diagnostics row. */
    fun boundClient(): String? = controller?.boundClient

    /** Which supported clients are installed, for the diagnostics row. */
    fun installedClients(): List<String> {
        val context = appContext ?: return emptyList()
        return engineController(context).installedClients()
    }

    /**
     * Ask the engine to run the saved profile.
     *
     * The report is what the engine said about being *asked*, never about being connected; the
     * verdict that follows comes from the evidence, and it is what the screen prints.
     */
    fun connect(
        context: Context,
        activity: Activity?,
        onReport: (OpenVpnController.Outcome) -> Unit
    ) {
        val app = context.applicationContext
        appContext = app
        activity?.let { activityRef = WeakReference(it) }
        val saved = prefs(app).getString(KEY_PROFILE, null)
        val config = PhormiVpnSourcePolicy.profileOrNull(saved)
        if (config == null) {
            onReport(
                OpenVpnController.Outcome.Refused(
                    if (saved.isNullOrBlank()) "No server is saved yet."
                    else "The saved profile is not a usable OpenVPN config."
                )
            )
            return
        }
        if (!engineController(app).isInstalled()) {
            onReport(OpenVpnController.Outcome.Unreachable(OpenVpnController.NO_CLIENT))
            return
        }
        stopReason = null
        markPending(app)
        engineController(app).connect(activity, config) { outcome ->
            if (outcome is OpenVpnController.Outcome.Unreachable ||
                outcome is OpenVpnController.Outcome.Refused
            ) {
                // Nothing is in flight, so do not leave a request open behind the failure.
                clearPending(app)
            }
            onReport(outcome)
            recompute()
        }
    }

    private fun markPending(context: Context) {
        engine = PhormiVpnStatePolicy.Engine.UNKNOWN
        engineMessage = null
        progressSeen = false
        prefs(context).edit()
            .putLong(KEY_PENDING_SINCE, System.currentTimeMillis())
            .putBoolean(KEY_STOPPED_BY_USER, false)
            .apply()
        updateBinding()
        scheduleTimeout(context)
    }

    /**
     * Ask the engine to stop its tunnel.
     *
     * The report says whether the engine was reached. "Disconnected" is only printed once the
     * operating system agrees that no tunnel is carrying traffic.
     */
    fun disconnect(
        context: Context,
        onReport: (OpenVpnController.Outcome) -> Unit
    ) {
        val app = context.applicationContext
        clearPending(app)
        setStoppedByUser(app, true)
        stopReason = null
        engineController(app).disconnect { outcome ->
            onReport(outcome)
            recompute()
        }
    }

    /** A consent prompt came back. Which one it was does not change what happens next. */
    fun consentAnswered(context: Context, approved: Boolean) {
        val app = context.applicationContext
        if (!approved) {
            clearPending(app)
            setStoppedByUser(app, true)
            stopReason = "You cancelled the request to allow the VPN connection."
            engine = PhormiVpnStatePolicy.Engine.STOPPED
            progressSeen = false
            recompute()
            return
        }
        // A consent result can arrive after the user cancelled the pending request.
        if (!isPending(app)) return
        stopReason = null
        engineController(app).continueAfterConsent { outcome ->
            if (outcome is OpenVpnController.Outcome.Unreachable ||
                outcome is OpenVpnController.Outcome.Refused
            ) {
                clearPending(app)
            }
            recompute()
        }
    }

    override fun onEngineStatus(level: String?, state: String?, message: String?) {
        val context = appContext ?: return
        main.post {
            bindAttempts = 0
            val reported = PhormiVpnStatePolicy.engineFrom(level, state)
            if (reported.isProgress) progressSeen = true
            engine = reported
            engineMessage = message?.takeIf { it.isNotBlank() }
            // A refusal or an attempt that visibly stopped ends the request: there is nothing
            // left to wait for. A CONNECTED report does not - the tunnel has to appear first,
            // and if it never does, saying so is the whole point.
            if (reported.isFailure || (reported == PhormiVpnStatePolicy.Engine.STOPPED && progressSeen)) {
                clearPending(context)
            }
            recompute()
        }
    }

    override fun onEngineLost() {
        val context = appContext ?: return
        main.post {
            engine = PhormiVpnStatePolicy.Engine.UNKNOWN
            engineMessage = null
            progressSeen = false
            recompute()
            // The engine going away while a tunnel is up is worth asking again about, but not
            // in a tight loop: the operating system's answer is already the one that counts.
            rebindTask?.let { main.removeCallbacks(it) }
            val task = Runnable {
                rebindTask = null
                updateBinding()
            }
            rebindTask = task
            main.postDelayed(task, REBIND_DELAY_MS)
        }
    }

    private fun engineController(context: Context): OpenVpnController {
        val existing = controller
        if (existing != null) return existing
        val created = OpenVpnController(context.applicationContext).apply { listener = this@PhormiVpnMonitor }
        controller = created
        return created
    }

    /**
     * Hold the engine only while there is something to hear.
     *
     * Binding with `BIND_AUTO_CREATE` keeps a process alive in someone else's app, so it is not
     * held for decoration: a screen is open, a request is in flight, or a tunnel is up and
     * Phormi should be able to say what it is doing.
     */
    private fun updateBinding() {
        val context = appContext ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { updateBinding() }
            return
        }
        val client = engineController(context)
        val wanted = screenOpen || tunnel == PhormiVpnStatePolicy.Tunnel.ACTIVE || isPending(context)
        if (wanted) {
            // A bind already in flight - or one Android is reconnecting by itself - must not cost
            // a retry, or three of them would be spent asking for what is already happening.
            if (client.isBound || client.isBinding || bindAttempts >= MAX_BIND_ATTEMPTS) return
            bindAttempts++
            client.bindForStatus()
        } else if (client.isBound) {
            client.unbind()
            engine = PhormiVpnStatePolicy.Engine.UNKNOWN
            engineMessage = null
            progressSeen = false
            // Nothing can be heard any more, so the published answer has to change with it.
            main.post { recompute() }
        }
    }

    /** Publish the verdict, update the shade, and arm the request's expiry. */
    private fun recompute() {
        val context = appContext ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { recompute() }
            return
        }
        tunnel = readTunnel(context)
        val facts = facts(context)
        val verdict = PhormiVpnStatePolicy.verdict(facts, savedLabel(context))
        if (verdict != lastVerdict) {
            lastVerdict = verdict
            PhormiVpnNotification.update(context, verdict)
            for (listener in listeners) {
                runCatching { listener.onVpnState(verdict, facts) }
            }
        }
        scheduleTimeout(context)
        updateBinding()
    }

    /**
     * Arm the expiry of an open request.
     *
     * Without it, a prompt the user walked away from inside the engine's own app - which never
     * returns a result to Phormi - would leave the screen saying "connecting" forever.
     */
    private fun scheduleTimeout(context: Context) {
        cancelTimeout()
        val since = pendingSince(context)
        if (since <= 0L) return
        val remaining = PhormiVpnStatePolicy.REQUEST_TIMEOUT_MS - (System.currentTimeMillis() - since)
        val task = Runnable {
            timeoutTask = null
            recompute()
        }
        timeoutTask = task
        main.postDelayed(task, remaining.coerceAtLeast(0L))
    }

    private fun cancelTimeout() {
        timeoutTask?.let { main.removeCallbacks(it) }
        timeoutTask = null
    }
}
