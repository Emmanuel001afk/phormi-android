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

    private fun waitForOutcome(): Boolean {
        val end = android.os.SystemClock.uptimeMillis() + 45000
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (device.hasObject(By.desc("Close Ghost mode")) || device.hasObject(By.text("Ghost mode unavailable"))) return true
            device.waitForIdle(200)
            Thread.sleep(100)
        }
        return false
    }

    private fun waitForReadyOrSafeRefusal() {
        assertTrue("Ghost should either open or explain why private profiles are unavailable",
            waitForOutcome())
        assertFalse(device.hasObject(By.textContains("isn't responding")))
        if (device.hasObject(By.text("Ghost mode unavailable"))) {
            assertTrue(device.hasObject(By.textContains("private profile support")))
            val close = device.wait(Until.findObject(By.res("android:id/button1")), 5000)
            assertNotNull("The refusal dialog must have a close button", close)
            close.click()
            assertTrue(device.wait(Until.gone(By.text("Ghost mode unavailable")), 10000))
        } else {
            val close = device.wait(Until.findObject(By.desc("Close Ghost mode")), 5000)
            assertNotNull("The Ghost toolbar must have a close button", close)
            close.click()
            assertTrue(device.wait(Until.gone(By.desc("Close Ghost mode")), 10000))
        }
    }

    @Test fun realGhostProcessStartsAndCanBeClosedAndReopened() {
        open()
        waitForReadyOrSafeRefusal()
        open()
        waitForReadyOrSafeRefusal()
    }
}
