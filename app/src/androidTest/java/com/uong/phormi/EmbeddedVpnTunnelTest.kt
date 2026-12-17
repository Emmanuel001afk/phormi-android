package com.uong.phormi

import android.content.Context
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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
        val controller = OpenVpnController(context)
        val outcome = AtomicReference<OpenVpnController.Outcome>()
        val state = AtomicReference("")
        controller.listener = object : OpenVpnController.Listener {
            override fun onEngineStatus(level: String?, stateName: String?, message: String?) {
                state.set("${level.orEmpty()} ${stateName.orEmpty()} ${message.orEmpty()}")
            }
            override fun onEngineLost() { state.set("engine lost") }
        }
        ActivityScenario.launch(VpnActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { controller.connect(it, config) { result -> outcome.set(result) } }
                if (outcome.get() is OpenVpnController.Outcome.ConsentNeeded) {
                    assertTrue("Android VPN consent was not shown", device.wait(Until.hasObject(By.res("android", "button1")), 15_000))
                    val button = device.findObject(By.res("android", "button1"))
                    val promptText = button.text
                    val promptPackage = device.currentPackageName
                    button.click()
                    val consentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                    while (VpnService.prepare(context) != null && System.nanoTime() < consentDeadline) {
                        Thread.sleep(100)
                    }
                    assertNull("VPN consent did not become active; tapped $promptText in $promptPackage; current=${device.currentPackageName}", VpnService.prepare(context))
                    scenario.onActivity { controller.continueAfterConsent { result -> outcome.set(result) } }
                }
                assertTrue("VPN did not start: ${outcome.get()}", outcome.get() is OpenVpnController.Outcome.Sent)
                val manager = context.getSystemService(ConnectivityManager::class.java)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                var successfulRequest = false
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
                assertTrue("No traffic through controlled VPN server. Last state: ${state.get()} Log: $engineLog", successfulRequest)
            } finally {
                val stopped = CountDownLatch(1)
                instrumentation.runOnMainSync { controller.disconnect { stopped.countDown() } }
                assertTrue("VPN disconnect request did not finish", stopped.await(10, TimeUnit.SECONDS))
                instrumentation.runOnMainSync { controller.unbind() }
            }
        }
    }
}
