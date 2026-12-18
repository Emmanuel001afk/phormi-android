package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.VpnStatus
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/** CI supplies a short-lived local OpenVPN server and a test-only certificate profile. */
@RunWith(AndroidJUnit4::class)
class EmbeddedVpnTunnelTest {
    @Test fun establishesTrafficAndDisconnectsWithoutAnExternalVpnApp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/phormi-test-client.ovpn")
        val config = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        assertTrue("Controlled-server profile missing", config.contains("remote 10.0.2.2"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(PhormiVpnMonitor.PREFS, Context.MODE_PRIVATE)
        // A second complete start/stop checks that the embedded service can be reused.
        repeat(2) { attempt ->
            prefs.edit().putString(PhormiVpnMonitor.KEY_LABEL, "CI test server")
                .putString(PhormiVpnMonitor.KEY_PROFILE, Base64.getEncoder().encodeToString(config.toByteArray()))
                .commit()
            val outcome = AtomicReference<OpenVpnController.Outcome>()
            val manager = context.getSystemService(ConnectivityManager::class.java)
            var successfulRequest = false
            ActivityScenario.launch(VpnActivity::class.java).use { scenario ->
                try {
                    // Exercise the same monitor, consent callback and controller that the screen uses.
                    scenario.onActivity { PhormiVpnMonitor.connect(context, it) { result -> outcome.set(result) } }
                    if (outcome.get() is OpenVpnController.Outcome.ConsentNeeded) {
                        assertTrue("Android VPN consent was not shown", device.wait(Until.hasObject(By.res("android", "button1")), 15_000))
                        val button = device.findObject(By.res("android", "button1"))
                        val promptText = button.text
                        val promptPackage = device.currentPackageName
                        button.click()
                        val consentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                        while (VpnService.prepare(context) != null && System.nanoTime() < consentDeadline) Thread.sleep(100)
                        assertNull("VPN consent did not become active; tapped $promptText in $promptPackage; current=${device.currentPackageName}", VpnService.prepare(context))
                        // Wait until VpnActivity's onActivityResult has had the opportunity to run.
                        scenario.onActivity { }
                    } else {
                        assertTrue("VPN did not start: ${outcome.get()}", outcome.get() is OpenVpnController.Outcome.Sent)
                    }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                    while (!successfulRequest && System.nanoTime() < deadline) {
                        try {
                            val network = manager.activeNetwork
                            val caps = if (network != null) manager.getNetworkCapabilities(network) else null
                            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                                val conn = URL("http://10.55.0.1:18080/").openConnection() as HttpURLConnection
                                conn.connectTimeout = 1_000
                                conn.readTimeout = 1_000
                                try { successfulRequest = conn.responseCode == 200 } finally { conn.disconnect() }
                            }
                        } catch (_: Exception) { /* The tunnel may still be connecting. */ }
                        if (!successfulRequest) Thread.sleep(250)
                    }
                    val engineLog = de.blinkt.openvpn.core.VpnStatus.getlogbuffer().takeLast(12)
                        .joinToString(" | ") { it.getString(context) }.takeLast(2500)
                    assertTrue("No traffic through controlled VPN server. Status: ${PhormiVpnMonitor.verdict(context).statusText()} Log: $engineLog", successfulRequest)
                    val ipv6 = URL("http://[fd55:55::1]:18081/").openConnection() as HttpURLConnection
                    ipv6.connectTimeout = 5_000
                    ipv6.readTimeout = 5_000
                    try { assertEquals("No IPv6 traffic through controlled VPN", 200, ipv6.responseCode) }
                    finally { ipv6.disconnect() }
                    val vpn = manager.activeNetwork ?: error("VPN network disappeared")
                    val properties = manager.getLinkProperties(vpn) ?: error("VPN link properties missing")
                    assertTrue("VPN DNS was not installed: ${properties.dnsServers}",
                        properties.dnsServers.any { it.hostAddress == "10.55.0.1" })
                    val resolved = InetAddress.getAllByName("vpn-test.phormi.invalid")
                    assertTrue("Synthetic name did not resolve through VPN DNS: ${resolved.toList()}",
                        resolved.any { it.hostAddress == "10.55.0.1" })
                    if (attempt == 0) {
                        val interrupted = AtomicBoolean(false)
                        val recovered = AtomicBoolean(false)
                        val listener = object : VpnStatus.StateListener {
                            override fun updateState(state: String?, message: String?, resourceId: Int,
                                level: ConnectionStatus?, intent: Intent?) {
                                if (level == ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ||
                                    level == ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ||
                                    level == ConnectionStatus.LEVEL_NONETWORK) interrupted.set(true)
                                if (interrupted.get() && level == ConnectionStatus.LEVEL_CONNECTED) recovered.set(true)
                            }
                            override fun setConnectedVPN(uuid: String?) = Unit
                        }
                        VpnStatus.addStateListener(listener)
                        try {
                            val restart = URL("http://10.55.0.1:18082/restart").openConnection() as HttpURLConnection
                            restart.connectTimeout = 5_000
                            restart.readTimeout = 5_000
                            try { assertEquals("Could not trigger test-server restart", 200, restart.responseCode) }
                            finally { restart.disconnect() }
                            val retryUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                            while (!recovered.get() && System.nanoTime() < retryUntil) Thread.sleep(250)
                            assertTrue("Engine did not report interruption and automatic reconnection", recovered.get())
                            val probe = URL("http://10.55.0.1:18080/").openConnection() as HttpURLConnection
                            probe.connectTimeout = 5_000
                            probe.readTimeout = 5_000
                            try { assertEquals("Traffic did not recover after restart", 200, probe.responseCode) }
                            finally { probe.disconnect() }
                        } finally {
                            VpnStatus.removeStateListener(listener)
                        }
                    }
                } finally {
                    val stopped = CountDownLatch(1)
                    val stopOutcome = AtomicReference<OpenVpnController.Outcome>()
                    instrumentation.runOnMainSync {
                        PhormiVpnMonitor.disconnect(context) { result -> stopOutcome.set(result); stopped.countDown() }
                    }
                    assertTrue("VPN disconnect request did not finish", stopped.await(10, TimeUnit.SECONDS))
                    if (successfulRequest) {
                        assertTrue("VPN stop failed: ${stopOutcome.get()}", stopOutcome.get() is OpenVpnController.Outcome.Sent)
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                        var vpnActive = true
                        while (vpnActive && System.nanoTime() < deadline) {
                            val active = manager.activeNetwork
                            vpnActive = active != null && manager.getNetworkCapabilities(active)
                                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                            if (vpnActive) Thread.sleep(100)
                        }
                        assertFalse("VPN remained active after disconnect", vpnActive)
                    }
                    instrumentation.runOnMainSync { PhormiVpnMonitor.clearSelection(context) }
                }
            }
            if (attempt == 0) {
                // Consent is already granted. Malformed options must fail before service launch.
                val malformed = AtomicReference<OpenVpnController.Outcome>()
                instrumentation.runOnMainSync {
                    OpenVpnController(context).connect(null, "client\ndev tun\nremote") { malformed.set(it) }
                }
                assertTrue("Malformed profile was not refused", malformed.get() is OpenVpnController.Outcome.Refused)

                // No server listens on this port: a request is not a connection and must cancel.
                val unreachable = config.replace("remote 10.0.2.2 1194", "remote 10.0.2.2 1195")
                prefs.edit().putString(PhormiVpnMonitor.KEY_PROFILE,
                    Base64.getEncoder().encodeToString(unreachable.toByteArray())).commit()
                ActivityScenario.launch(VpnActivity::class.java).use { scenario ->
                    try {
                        val outcome = AtomicReference<OpenVpnController.Outcome>()
                        scenario.onActivity { PhormiVpnMonitor.connect(context, it) { result -> outcome.set(result) } }
                        assertTrue("Failed to start unreachable-server attempt: ${outcome.get()}", outcome.get() is OpenVpnController.Outcome.Sent)
                        Thread.sleep(4_000)
                        val active = manager.activeNetwork
                        assertFalse("Unreachable server was reported as a VPN", active != null &&
                            manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
                        assertFalse("Unreachable server was reported as connected", PhormiVpnMonitor.verdict(context).connected)
                    } finally {
                        val stopped = CountDownLatch(1)
                        instrumentation.runOnMainSync { PhormiVpnMonitor.disconnect(context) { stopped.countDown() } }
                        assertTrue("Unreachable attempt did not cancel", stopped.await(10, TimeUnit.SECONDS))
                        instrumentation.runOnMainSync { PhormiVpnMonitor.clearSelection(context) }
                    }
                }
            }
        }
    }
}
