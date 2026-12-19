package com.uong.phormi

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.blinkt.openvpn.core.OpenVPNService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmbeddedVpnEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun nativeEngineIsPackagedAndVpnServiceIsProtected() {
        assertFalse("Embedded engine defaults were not initialized", de.blinkt.openvpn.core.GlobalPreferences.getForceConnected())
        val controller = OpenVpnController(context)
        assertTrue("Embedded OpenVPN binaries are missing for this ABI", controller.isInstalled())
        val service = context.packageManager.getServiceInfo(ComponentName(context, OpenVPNService::class.java), 0)
        assertEquals("android.permission.BIND_VPN_SERVICE", service.permission)
        assertEquals(context.applicationInfo.uid, service.applicationInfo.uid)
        val keeper = context.packageManager.getServiceInfo(
            ComponentName(context, de.blinkt.openvpn.core.keepVPNAlive::class.java), 0)
        assertEquals("android.permission.BIND_JOB_SERVICE", keeper.permission)
    }

    @Test fun unsafeProfileIsRefusedBeforeStartingTheVpn() {
        val controller = OpenVpnController(context)
        var outcome: OpenVpnController.Outcome? = null
        controller.connect(null, "dev tun\nremote 1.2.3.4 1194\nup /data/local/tmp/payload") { outcome = it }
        assertTrue("Unsafe profile was not refused: $outcome", outcome is OpenVpnController.Outcome.Refused)
    }
}
