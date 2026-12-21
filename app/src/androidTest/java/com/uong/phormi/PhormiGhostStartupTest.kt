package com.uong.phormi

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Launch the real activity in its separate :ghost process, not an in-process fake WebView. */
@RunWith(AndroidJUnit4::class)
class PhormiGhostStartupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun open() {
        context.startActivity(Intent(context, GhostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test fun realGhostProcessOpensAndCanBeClosedAndReopened() {
        open()
        assertTrue("Ghost should open without an app-not-responding dialog",
            device.wait(Until.hasObject(By.desc("Close Ghost mode")), 45000))
        assertFalse(device.hasObject(By.textContains("isn't responding")))
        device.findObject(By.desc("Close Ghost mode")).click()
        assertTrue(device.wait(Until.gone(By.desc("Close Ghost mode")), 10000))
        open()
        assertTrue("Ghost should reopen", device.wait(Until.hasObject(By.desc("Close Ghost mode")), 45000))
        device.findObject(By.desc("Close Ghost mode")).click()
    }
}
