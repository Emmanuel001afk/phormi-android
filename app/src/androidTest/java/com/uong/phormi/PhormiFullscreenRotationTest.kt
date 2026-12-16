package com.uong.phormi

import android.content.Context
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.CheckBox
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhormiFullscreenRotationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences(PhormiBrowserPreferences.STORE, Context.MODE_PRIVATE)

    @Before fun reset() { prefs.edit().remove(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION).commit() }
    @After fun cleanup() { prefs.edit().remove(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION).commit() }

    private fun findCheckbox(view: View): CheckBox? {
        if (view is CheckBox && view.text.toString() == "Allow sensor rotation in fullscreen") return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findCheckbox(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test fun settingStartsOffAndPersistsBothChoices() {
        ActivityScenario.launch(PhormiBrowserSettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val checkbox = findCheckbox(activity.window.decorView)!!
                assertFalse(checkbox.isChecked)
                checkbox.performClick()
                assertTrue(prefs.getBoolean(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION, false))
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                val checkbox = findCheckbox(activity.window.decorView)!!
                assertTrue(checkbox.isChecked)
                checkbox.performClick()
                assertFalse(prefs.getBoolean(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION, true))
            }
        }
    }

    @Test fun fullscreenUsesOptInAndAlwaysRestoresPhonePreference() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val method = MainActivity::class.java.getDeclaredMethod("activeWebView").apply { isAccessible = true }
                val view = method.invoke(activity) as WebView
                val chrome = view.webChromeClient!!
                var exits = 0
                fun open() {
                    chrome.onShowCustomView(View(activity), object : WebChromeClient.CustomViewCallback {
                        override fun onCustomViewHidden() { exits++ }
                    })
                }
                // No preference: respect Android's rotation lock.
                open()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER, activity.requestedOrientation)
                chrome.onHideCustomView()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, activity.requestedOrientation)

                // Opt in to the former behaviour, then restore the browser on exit.
                prefs.edit().putBoolean(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION, true).commit()
                open()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, activity.requestedOrientation)
                chrome.onHideCustomView()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, activity.requestedOrientation)

                // Switching it off must work without restarting the browser.
                prefs.edit().putBoolean(PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION, false).commit()
                open()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER, activity.requestedOrientation)
                chrome.onHideCustomView()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, activity.requestedOrientation)
                assertEquals(3, exits)
            }
        }
    }
}
