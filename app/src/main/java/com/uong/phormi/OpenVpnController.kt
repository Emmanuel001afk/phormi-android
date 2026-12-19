package com.uong.phormi

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.IOpenVPNServiceInternal
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VPNLaunchHelper
import de.blinkt.openvpn.core.VpnStatus
import java.io.File
import java.io.StringReader
import java.lang.ref.WeakReference

/** Connects the locally packaged ics-openvpn engine. A submitted request is not a connection. */
class OpenVpnController(private val context: Context) {
    companion object {
        const val REQ_API_PERMISSION = 9321 // Reserved for older activity results.
        const val REQ_VPN_CONSENT = 9322
        const val NO_CLIENT = "The embedded VPN engine is unavailable on this device."
        private const val STOP_TIMEOUT_MS = 8_000L
    }

    sealed interface Outcome {
        val message: String
        data class Sent(override val message: String) : Outcome
        data class ConsentNeeded(override val message: String) : Outcome
        data class Unreachable(override val message: String) : Outcome
        data class Refused(override val message: String) : Outcome
    }

    interface Listener {
        fun onEngineStatus(level: String?, state: String?, message: String?)
        fun onEngineLost()
    }

    private val main = Handler(Looper.getMainLooper())
    private var activityRef: WeakReference<Activity> = WeakReference(null)
    private var pendingConfig: String? = null
    private var listening = false
    var listener: Listener? = null

    private val statusListener = object : VpnStatus.StateListener {
        override fun updateState(state: String?, message: String?, resourceId: Int, level: ConnectionStatus?, intent: Intent?) {
            main.post { listener?.onEngineStatus(level?.name, state, message) }
        }
        override fun setConnectedVPN(uuid: String?) = Unit
    }

    val isBound: Boolean get() = listening
    val isBinding: Boolean get() = false
    val boundClient: String? get() = if (listening) "Phormi embedded OpenVPN" else null

    fun installedClients(): List<String> = if (isInstalled()) listOf("Phormi embedded OpenVPN") else emptyList()
    fun isInstalled(): Boolean {
        val directory = File(context.applicationInfo.nativeLibraryDir)
        return listOf("libovpnexec.so", "libopenvpn.so", "libovpnutil.so").all { File(directory, it).isFile }
    }

    fun bindForStatus() {
        if (listening || !isInstalled()) return
        try {
            VpnStatus.addStateListener(statusListener)
            listening = true
        } catch (_: LinkageError) {
            listener?.onEngineLost()
        }
    }

    fun unbind() {
        if (!listening) return
        VpnStatus.removeStateListener(statusListener)
        listening = false
    }

    fun releaseActivity(activity: Activity) {
        if (activityRef.get() === activity) activityRef = WeakReference(null)
    }

    fun connect(activity: Activity?, config: String, onOutcome: (Outcome) -> Unit) {
        if (!isInstalled()) { onOutcome(Outcome.Unreachable(NO_CLIENT)); return }
        if (config.isBlank()) { onOutcome(Outcome.Refused("The selected profile is empty.")); return }
        activity?.let { activityRef = WeakReference(it) }
        pendingConfig = config
        prepareAndStart(onOutcome)
    }

    fun continueAfterConsent(onOutcome: (Outcome) -> Unit) {
        if (pendingConfig == null) {
            val saved = context.getSharedPreferences(PhormiVpnMonitor.PREFS, Context.MODE_PRIVATE)
                .getString(PhormiVpnMonitor.KEY_PROFILE, null)
            pendingConfig = PhormiVpnSourcePolicy.profileOrNull(saved)
        }
        prepareAndStart(onOutcome)
    }

    private fun prepareAndStart(onOutcome: (Outcome) -> Unit) {
        val config = pendingConfig ?: run { onOutcome(Outcome.Refused("No VPN profile is waiting.")); return }
        val rejection = EmbeddedVpnProfilePolicy.rejection(config)
        if (rejection != null) { onOutcome(Outcome.Refused(rejection)); return }
        try {
            val consent = VpnService.prepare(context)
            if (consent != null) {
                val activity = activityRef.get()
                if (activity == null || activity.isFinishing || activity.isDestroyed) {
                    onOutcome(Outcome.Unreachable("Open the VPN screen to approve Android's VPN request."))
                    return
                }
                @Suppress("DEPRECATION")
                activity.startActivityForResult(consent, REQ_VPN_CONSENT)
                onOutcome(Outcome.ConsentNeeded("Approve Android's VPN request to continue."))
                return
            }
            val parser = ConfigParser()
            parser.parseConfig(StringReader(config))
            val profile = parser.convertProfile()
            profile.mName = "Phormi VPN"
            val check = profile.checkProfile(context)
            if (check != de.blinkt.openvpn.R.string.no_error_found) {
                onOutcome(Outcome.Refused(context.getString(check)))
                return
            }
            if (profile.needUserPWInput(null, null) != 0) {
                onOutcome(Outcome.Refused("This server needs credentials Phormi cannot supply. Choose another server."))
                return
            }
            createEngineChannels()
            bindForStatus()
            ProfileManager.setTemporaryProfile(context, profile)
            VPNLaunchHelper.startOpenVpn(profile, context, "Started in Phormi", true)
            pendingConfig = null
            onOutcome(Outcome.Sent("Starting Phormi's VPN. The connection is not confirmed yet."))
        } catch (e: Exception) {
            onOutcome(Outcome.Refused("Could not start the VPN: ${e.message ?: e.javaClass.simpleName}"))
        } catch (_: LinkageError) {
            onOutcome(Outcome.Unreachable("The embedded VPN engine could not load on this device."))
        }
    }

    private fun createEngineChannels() {
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf(
            NotificationChannel(OpenVPNService.NOTIFICATION_CHANNEL_BG_ID, "VPN background", NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(OpenVPNService.NOTIFICATION_CHANNEL_NEWSTATUS_ID, "VPN connection", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(OpenVPNService.NOTIFICATION_CHANNEL_USERREQ_ID, "VPN requests", NotificationManager.IMPORTANCE_HIGH)
        ).forEach(manager::createNotificationChannel)
    }

    fun disconnect(onOutcome: (Outcome) -> Unit) {
        pendingConfig = null
        var finished = false
        var bound = false
        lateinit var connection: ServiceConnection
        lateinit var timeout: Runnable
        fun finish(outcome: Outcome) {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            if (bound) runCatching { context.unbindService(connection) }
            onOutcome(outcome)
        }
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                try {
                    val service = IOpenVPNServiceInternal.Stub.asInterface(binder)
                    if (service != null && service.stopVPN(false))
                        finish(Outcome.Sent("Asked Phormi's VPN to disconnect."))
                    else finish(Outcome.Unreachable("Phormi's VPN was not running."))
                } catch (e: Exception) {
                    finish(Outcome.Refused("Could not stop Phormi's VPN: ${e.message ?: "unknown error"}"))
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) = finish(Outcome.Unreachable("The VPN service disconnected."))
            override fun onNullBinding(name: ComponentName?) = finish(Outcome.Unreachable("The VPN service did not provide a connection."))
            override fun onBindingDied(name: ComponentName?) = finish(Outcome.Unreachable("The VPN service stopped responding."))
        }
        timeout = Runnable { finish(Outcome.Unreachable("The VPN service did not respond.")) }
        try {
            bound = context.bindService(Intent(context, OpenVPNService::class.java).setAction(OpenVPNService.START_SERVICE), connection, Context.BIND_AUTO_CREATE)
            if (!bound) finish(Outcome.Unreachable("Could not reach Phormi's VPN service."))
            else main.postDelayed(timeout, STOP_TIMEOUT_MS)
        } catch (e: Exception) {
            finish(Outcome.Refused("Could not reach Phormi's VPN service: ${e.message ?: "unknown error"}"))
        }
    }
}
