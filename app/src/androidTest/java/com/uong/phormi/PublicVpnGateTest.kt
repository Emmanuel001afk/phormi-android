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

/** Opt-in, best-effort test: volunteer VPNGate servers may disappear or refuse connections. */
@RunWith(AndroidJUnit4::class)
class PublicVpnGateTest {
    @Test fun aPublicProfileCanConnectAndCarryHttpsTraffic() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/phormi-public-profiles.txt")
        val candidates = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readLines() }
        assertTrue("No VPNGate profiles were supplied", candidates.isNotEmpty())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val device = UiDevice.getInstance(instrumentation)
        val prefs = context.getSharedPreferences(PhormiVpnMonitor.PREFS, Context.MODE_PRIVATE)
        var worked = false
        var attempted = 0
        ActivityScenario.launch(VpnActivity::class.java).use { scenario ->
            try {
                for (encoded in candidates) {
                    if (worked) break
                    val config = PhormiVpnSourcePolicy.profileOrNull(encoded) ?: continue
                    if (EmbeddedVpnProfilePolicy.rejection(config) != null) continue
                    attempted++
                    prefs.edit().putString(PhormiVpnMonitor.KEY_LABEL, "Public test server")
                        .putString(PhormiVpnMonitor.KEY_PROFILE, encoded).commit()
                    val outcome = AtomicReference<OpenVpnController.Outcome>()
                    scenario.onActivity { PhormiVpnMonitor.connect(context, it) { result -> outcome.set(result) } }
                    if (outcome.get() is OpenVpnController.Outcome.ConsentNeeded) {
                        assertTrue("Android consent prompt was not shown", device.wait(Until.hasObject(By.res("android", "button1")), 15_000))
                        device.findObject(By.res("android", "button1")).click()
                        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                        while (VpnService.prepare(context) != null && System.nanoTime() < until) Thread.sleep(100)
                        assertNull("VPN consent was not granted", VpnService.prepare(context))
                        scenario.onActivity { }
                    }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40)
                    while (!worked && System.nanoTime() < deadline) {
                        try {
                            val active = manager.activeNetwork
                            val caps = active?.let(manager::getNetworkCapabilities)
                            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                                val request = URL("https://example.com/").openConnection() as HttpURLConnection
                                request.connectTimeout = 4_000
                                request.readTimeout = 4_000
                                try { worked = request.responseCode == 200 } finally { request.disconnect() }
                            }
                        } catch (_: Exception) { /* public servers are not guaranteed to work */ }
                        if (!worked) Thread.sleep(250)
                    }
                    stop(context, manager)
                }
            } finally {
                stop(context, manager)
                instrumentation.runOnMainSync { PhormiVpnMonitor.clearSelection(context) }
            }
        }
        assertTrue("No HTTPS traffic through $attempted public profiles; volunteer availability is variable", worked)
    }

    private fun stop(context: Context, manager: ConnectivityManager) {
        val latch = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            PhormiVpnMonitor.disconnect(context) { latch.countDown() }
        }
        assertTrue("VPN stop did not respond", latch.await(10, TimeUnit.SECONDS))
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < until) {
            val active = manager.activeNetwork
            if (active == null || manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return
            Thread.sleep(100)
        }
        fail("VPN did not stop")
    }
}
