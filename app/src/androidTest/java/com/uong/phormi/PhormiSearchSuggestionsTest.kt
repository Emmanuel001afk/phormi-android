package com.uong.phormi

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhormiSearchSuggestionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val prefs get() = context.getSharedPreferences(PhormiBrowserPreferences.STORE, Context.MODE_PRIVATE)

    @Before fun setup() {
        prefs.edit().clear().putBoolean(PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS, false).commit()
        HistoryActivity.clearAll(context)
        HistoryActivity.record(context, "Unique Hummingbird History", "https://hummingbird-fixture.invalid/history")
        PhormiFavorites.add(context, "Unique Lark Favorite", "https://lark-fixture.invalid/favorite")
    }
    @After fun cleanup() {
        HistoryActivity.clearAll(context)
        PhormiFavorites.remove(context, "https://lark-fixture.invalid/favorite")
        prefs.edit().remove(PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS).commit()
    }

    @Test fun bothBrowserInputsShowLocalMatchesAndTapNavigates() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val search = activity.findViewById<EditText>(R.id.start_page_search)
                search.requestFocus()
                search.setText("hummingbird")
            }
            assertTrue("start-page history suggestion", device.wait(Until.hasObject(By.text("Unique Hummingbird History")), 8000))
            scenario.onActivity { activity ->
                val search = activity.findViewById<EditText>(R.id.start_page_search)
                search.setText("nothingmatchesfixture")
            }
            assertTrue("stale suggestions disappear", device.wait(Until.gone(By.text("Unique Hummingbird History")), 3000))
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.start_page_search).setText("hummingbird")
            }
            device.wait(Until.findObject(By.text("Unique Hummingbird History")), 8000)!!.click()
            assertTrue("address bar appears after opening history", device.wait(Until.hasObject(By.res(context.packageName, "url_bar")), 8000))
            scenario.onActivity { activity ->
                val bar = activity.findViewById<EditText>(R.id.url_bar)
                assertTrue(bar.requestFocus())
                bar.setText("lark")
            }
            val favorite = device.wait(Until.findObject(By.text("Unique Lark Favorite")), 8000)
            assertNotNull("address bar favorite suggestion", favorite)
            favorite!!.click()
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<EditText>(R.id.url_bar).text.toString().contains("lark-fixture.invalid"))
            }
        }
    }

    private fun checkbox(view: View): CheckBox? {
        if (view is CheckBox && view.text.toString() == "Online search suggestions") return view
        if (view is ViewGroup) for (i in 0 until view.childCount) checkbox(view.getChildAt(i))?.let { return it }
        return null
    }
    @Test fun onlineSuggestionsSettingPersists() {
        ActivityScenario.launch(PhormiBrowserSettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val box = checkbox(activity.window.decorView)!!
                assertFalse(box.isChecked)
                box.performClick()
                assertTrue(prefs.getBoolean(PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS, false))
            }
            scenario.recreate()
            scenario.onActivity { activity -> assertTrue(checkbox(activity.window.decorView)!!.isChecked) }
        }
    }
}
