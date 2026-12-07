package com.uong.phormi

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import de.blinkt.openvpn.api.IOpenVPNAPIService
import de.blinkt.openvpn.api.IOpenVPNStatusCallback
import java.lang.ref.WeakReference

/**
 * Talks to the open-source OpenVPN for Android engine through its documented remote API.
 *
 * Phormi does not create a TUN, does not drain packets and does not own the tunnel: the engine
 * does. That makes this class a messenger, and a messenger may only report what it was told.
 * Every result here is therefore one of four things - a request was handed over, a prompt was
 * opened for the user to answer, nothing could be asked, or the engine refused - and none of
 * them means "connected". Whether a tunnel exists is decided by [PhormiVpnStatePolicy] from the
 * operating system and the engine's own status callback, not from this class's return values.
 *
 * The previous version returned `Pair<Boolean, String>` and the caller read `true` as a
 * connection. It also waited forever for a binder that never arrived, because a bind that
 * produces no interface - `onNullBinding`, `onBindingDied`, or a client that exports nothing
 * matching the action - never calls `onServiceConnected`.
 */
class OpenVpnController(private val context: Context) {

    companion object {
        const val OPENVPN_PACKAGE = "de.blinkt.openvpn"
        const val API_ACTION = "de.blinkt.openvpn.api.IOpenVPNAPIService"

        /** Consent prompts the engine opens. Shared with the activity that receives the results. */
        const val REQ_API_PERMISSION = 9321
        const val REQ_VPN_CONSENT = 9322

        /** How long a bind may take before Phormi says the engine did not answer. */
        const val BIND_TIMEOUT_MS = 8_000L

        /** Must match the `<queries>` entries in AndroidManifest.xml. */
        val API_PACKAGES = listOf(
            "de.blinkt.openvpn",
            "net.openvpn.openvpn",
            "com.openvpn.client"
        )

        const val NO_CLIENT =
            "No supported OpenVPN client is installed. Install OpenVPN for Android " +
                "(de.blinkt.openvpn) to use these profiles."
        const val NO_API =
            "An OpenVPN client is installed but does not expose the remote API Phormi drives. " +
                "OpenVPN for Android (de.blinkt.openvpn) does."
        const val BIND_TIMED_OUT = "The OpenVPN client did not answer."
        const val BINDING_DIED = "The connection to the OpenVPN client dropped."
        const val NULL_BINDING = "The OpenVPN client answered with no interface to call."
        const val NO_ACTIVITY = "Phormi has no screen to show the OpenVPN prompt on. Open the VPN screen and try again."
        const val NO_PROFILE = "No profile is waiting to be sent."
        const val NOT_PERMITTED =
            "OpenVPN has not allowed Phormi to control it. Approve the request in its own screen, then try again."
    }

    /** What asking the engine produced. None of these is a tunnel. */
    sealed interface Outcome {
        /** The engine took the profile. The tunnel is not up until the operating system says so. */
        data class Sent(override val message: String) : Outcome

        /** A prompt was opened in the engine's app or by Android; the user still has to answer. */
        data class ConsentNeeded(override val message: String) : Outcome

        /** Nothing could be asked: no client, no API, no binder, no screen. */
        data class Unreachable(override val message: String) : Outcome

        /** The engine answered, and the answer was no. */
        data class Refused(override val message: String) : Outcome

        /** What happened, in words a person can act on. */
        val message: String
    }

    /** Where the engine's own reports go. Both calls arrive on the main thread. */
    interface Listener {
        /** One `IOpenVPNStatusCallback.newStatus` push, unmapped; the policy does the mapping. */
        fun onEngineStatus(level: String?, state: String?, message: String?)

        /** The binder went away, so nothing more can be heard until the next bind. */
        fun onEngineLost()
    }

    private class Waiter(
        val onReady: (IOpenVPNAPIService) -> Unit,
        val onFailure: (Outcome) -> Unit
    )

    private val main = Handler(Looper.getMainLooper())
    private val waiters = mutableListOf<Waiter>()
    private var api: IOpenVPNAPIService? = null
    private var connection: ServiceConnection? = null
    private var boundPackage: String? = null
    private var pendingConfig: String? = null
    private var activityRef: WeakReference<Activity> = WeakReference(null)
    private var timeoutTask: Runnable? = null
    private var statusCallback: IOpenVPNStatusCallback? = null

    var listener: Listener? = null

    /** True while a binder is held, so callers can tell "asked" from "heard". */
    val isBound: Boolean get() = api != null

    /**
     * True while a bind is in flight or lingering after the service went away. Android reconnects
     * a lingering binding on its own, so a caller must not spend its own retry budget on it.
     */
    val isBinding: Boolean get() = connection != null

    /** Which client Phormi is talking to, for the diagnostics row. */
    val boundClient: String? get() = boundPackage

    fun installedClients(): List<String> = API_PACKAGES.filter { pkg ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    fun isInstalled(): Boolean = installedClients().isNotEmpty()

    /**
     * Hand a profile to the engine.
     *
     * The engine's `startVPN` parses the inline config, then either starts the tunnel or - when
     * Android's VPN consent or a password is still needed - launches its own `LaunchVPN` screen
     * and returns. A normal return is therefore not a connection, only a handover, which is why
     * the result is [Outcome.Sent] and not "connected".
     */
    fun connect(activity: Activity?, config: String, onOutcome: (Outcome) -> Unit) {
        if (config.isBlank()) {
            onOutcome(Outcome.Refused("The selected profile is empty."))
            return
        }
        pendingConfig = config
        activity?.let { activityRef = WeakReference(it) }
        val candidates = installedClients()
        if (candidates.isEmpty()) {
            onOutcome(Outcome.Unreachable(NO_CLIENT))
            return
        }
        enqueue(candidates, { service -> prepareThenStart(service, onOutcome) }, onOutcome)
    }

    /**
     * Continue after the user answered a consent prompt.
     *
     * Which prompt it was does not matter: both exist to let the next `startVPN` through.
     */
    fun continueAfterConsent(onOutcome: (Outcome) -> Unit) {
        val service = api
        if (service == null) {
            onOutcome(
                Outcome.Unreachable(
                    "The connection to the OpenVPN client was lost while you were answering its prompt."
                )
            )
            return
        }
        prepareThenStart(service, onOutcome)
    }

    /**
     * Ask the engine to stop its tunnel.
     *
     * This binds first when nothing is bound. The old version called `api?.disconnect()` on a
     * null binder, changed nothing at all, and let the screen report "Disconnected" - which is
     * how a live tunnel came to be reported as stopped.
     */
    fun disconnect(onOutcome: (Outcome) -> Unit) {
        val service = api
        if (service != null) {
            stopWith(service, onOutcome)
            return
        }
        val candidates = installedClients()
        if (candidates.isEmpty()) {
            onOutcome(
                Outcome.Unreachable(
                    "There is no OpenVPN client to stop. If a tunnel is up, another app owns it."
                )
            )
            return
        }
        enqueue(candidates, { bound -> stopWith(bound, onOutcome) }, onOutcome)
    }

    /**
     * Bind without asking for anything, so the engine's status can be heard.
     *
     * Used while a tunnel is up or a screen is open. Reports through [listener], not a callback.
     */
    fun bindForStatus() {
        if (api != null || connection != null) return
        val candidates = installedClients()
        if (candidates.isEmpty()) return
        enqueue(candidates, { service -> registerStatus(service) }, { /* nothing to report */ })
    }

    private fun stopWith(service: IOpenVPNAPIService, onOutcome: (Outcome) -> Unit) {
        try {
            service.disconnect()
            onOutcome(
                Outcome.Sent("Asked the OpenVPN client to stop its tunnel.")
            )
        } catch (e: Exception) {
            onOutcome(Outcome.Refused(describeFailure(e, "The OpenVPN client would not stop the tunnel")))
        }
    }

    private fun prepareThenStart(service: IOpenVPNAPIService, onOutcome: (Outcome) -> Unit) {
        val config = pendingConfig
        if (config.isNullOrBlank()) {
            onOutcome(Outcome.Unreachable(NO_PROFILE))
            return
        }
        val activity = activityRef.get()
        try {
            // The engine keeps its own list of apps allowed to drive it; this is that approval.
            val apiPermission = service.prepare(context.packageName)
            if (apiPermission != null) {
                if (activity == null) {
                    onOutcome(Outcome.Unreachable(NO_ACTIVITY))
                    return
                }
                activity.startActivityForResult(apiPermission, REQ_API_PERMISSION)
                onOutcome(Outcome.ConsentNeeded("OpenVPN is asking you to allow Phormi to control it."))
                return
            }
            // Android's VPN consent belongs to the engine, but asking for it here means one
            // prompt instead of two, and Phormi knows which prompt is on screen.
            val vpnConsent = service.prepareVPNService()
            if (vpnConsent != null) {
                if (activity == null) {
                    onOutcome(Outcome.Unreachable(NO_ACTIVITY))
                    return
                }
                activity.startActivityForResult(vpnConsent, REQ_VPN_CONSENT)
                onOutcome(Outcome.ConsentNeeded("Android is asking you to allow the VPN connection."))
                return
            }
            service.startVPN(config)
            onOutcome(
                Outcome.Sent(
                    "The profile is with the OpenVPN client. Nothing is protected until a tunnel is up."
                )
            )
        } catch (e: Exception) {
            onOutcome(Outcome.Refused(describeFailure(e, "The OpenVPN client would not take the profile")))
        }
    }

    private fun describeFailure(error: Exception, fallback: String): String {
        val message = error.message?.takeIf { it.isNotBlank() }
        return when {
            error is SecurityException || message?.contains("not allowed", ignoreCase = true) == true -> NOT_PERMITTED
            message != null -> "$fallback: $message"
            else -> "$fallback: ${error.javaClass.simpleName}."
        }
    }

    private fun enqueue(
        candidates: List<String>,
        onReady: (IOpenVPNAPIService) -> Unit,
        onFailure: (Outcome) -> Unit
    ) {
        api?.let { existing ->
            onReady(existing)
            return
        }
        waiters.add(Waiter(onReady, onFailure))
        if (connection != null) return // A bind is already in flight; the waiters share it.

        val engineConnection = EngineConnection()
        var bound = false
        for (pkg in candidates) {
            val intent = Intent(API_ACTION).setPackage(pkg)
            val asked = runCatching { context.bindService(intent, engineConnection, Context.BIND_AUTO_CREATE) }
                .getOrDefault(false)
            if (asked) {
                connection = engineConnection
                boundPackage = pkg
                bound = true
                break
            }
        }
        if (!bound) {
            failAll(Outcome.Unreachable(NO_API))
            return
        }
        val task = Runnable {
            timeoutTask = null
            failAll(Outcome.Unreachable("$BIND_TIMED_OUT (${boundPackage ?: "unknown client"})"))
            unbind()
        }
        timeoutTask = task
        main.postDelayed(task, BIND_TIMEOUT_MS)
    }

    private fun cancelTimeout() {
        timeoutTask?.let { main.removeCallbacks(it) }
        timeoutTask = null
    }

    private fun failAll(outcome: Outcome) {
        val waiting = waiters.toList()
        waiters.clear()
        waiting.forEach { waiter ->
            runCatching { waiter.onFailure(outcome) }
        }
    }

    private fun registerStatus(service: IOpenVPNAPIService) {
        if (statusCallback != null) return
        val callback = object : IOpenVPNStatusCallback.Stub() {
            override fun newStatus(uuid: String?, state: String?, message: String?, level: String?) {
                // Binder thread: the policy and the views are main-thread only.
                main.post { listener?.onEngineStatus(level, state, message) }
            }
        }
        // Best effort. A freshly started engine has no state to replay yet and can throw while
        // trying, so a failed registration must not fail the request that caused the bind; the
        // next bind tries again.
        val registered = runCatching {
            service.registerStatusCallback(callback)
        }.isSuccess
        if (registered) statusCallback = callback
    }

    fun unbind() {
        cancelTimeout()
        val service = api
        val callback = statusCallback
        statusCallback = null
        if (service != null && callback != null) {
            runCatching { service.unregisterStatusCallback(callback) }
        }
        connection?.let { existing -> runCatching { context.unbindService(existing) } }
        connection = null
        api = null
        boundPackage = null
        waiters.clear()
    }

    /** Forget the screen that was used for consent prompts, so it cannot be held after destroy. */
    fun releaseActivity(activity: Activity) {
        if (activityRef.get() === activity) activityRef = WeakReference(null)
    }

    private inner class EngineConnection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            cancelTimeout()
            val bound = runCatching { IOpenVPNAPIService.Stub.asInterface(service) }.getOrNull()
            if (bound == null) {
                failAll(Outcome.Unreachable(NULL_BINDING))
                return
            }
            api = bound
            registerStatus(bound)
            val waiting = waiters.toList()
            waiters.clear()
            for (waiter in waiting) {
                runCatching { waiter.onReady(bound) }.onFailure { error ->
                    runCatching {
                        waiter.onFailure(
                            Outcome.Refused(
                                describeFailure(
                                    error as? Exception ?: Exception(error),
                                    "The OpenVPN client could not be asked"
                                )
                            )
                        )
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            api = null
            statusCallback = null
            listener?.onEngineLost()
        }

        override fun onBindingDied(name: ComponentName?) {
            api = null
            statusCallback = null
            // Fail first: unbind() drops the waiters, and a request left waiting is the hang
            // this class exists to prevent.
            failAll(Outcome.Unreachable(BINDING_DIED))
            unbind()
            listener?.onEngineLost()
        }

        override fun onNullBinding(name: ComponentName?) {
            failAll(Outcome.Unreachable("$NULL_BINDING (${boundPackage ?: "unknown client"})"))
            unbind()
        }
    }
}
