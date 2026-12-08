package com.uong.phormi

import android.content.Context
import android.content.Intent
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full catalogue, on a device, for the page it was told about.
 *
 * The catalogue used to be handed the page it was opened for and never read it, so on a blank
 * tab it offered rows that cannot work - and three of them did nothing at all when tapped.
 * `PhormiBrowserMenuTest` pins the rule as data; this pins what the rule looks like once it
 * has reached real views, which is the part a JVM test cannot see.
 */
@RunWith(AndroidJUnit4::class)
class MenuContractSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** The row that carries each page action, named the way the catalogue names it. */
    private fun rowId(action: String): Int = when (action) {
        "share" -> R.id.menu_share
        "find" -> R.id.menu_find
        "save_pdf" -> R.id.menu_save_pdf
        "install_site" -> R.id.menu_install_site
        "site_lock" -> R.id.menu_site_lock
        "favorite" -> R.id.menu_favorite
        "desktop_mode" -> R.id.menu_desktop_mode
        else -> throw AssertionError("the catalogue has no row for '$action'")
    }

    private fun launch(pageBlank: Boolean): ActivityScenario<MenuActivity> =
        ActivityScenario.launch(
            Intent(context, MenuActivity::class.java)
                .putExtra(MenuActivity.EXTRA_PAGE_BLANK, pageBlank)
        )

    @Test
    fun catalogueDressesTheRowsThatNeedAPage() {
        launch(pageBlank = true).use { scenario ->
            scenario.onActivity { activity ->
                PhormiBrowserMenu.pageRows.forEach { action ->
                    val row = activity.findViewById<TextView>(rowId(action))
                    assertNotNull("the catalogue must have a row for '$action'", row)
                    row!!
                    assertFalse("with no page open, '$action' reads as inert", row.isEnabled)
                    assertTrue("an inert row is dimmed, not left looking tappable", row.alpha < 1f)
                    // The point of the whole fix: a tap on an inert row still answers.
                    assertTrue("'$action' must still answer a tap with the reason", row.isClickable)
                    assertEquals("and it says why, in the shared wording",
                        PhormiBrowserMenu.pageRowHint(action), row.contentDescription)
                }
                // Only the page rows give up. Everything else still works on a blank tab, and
                // dimming it would strand the user with no way to open a page at all.
                for (id in listOf(R.id.menu_ghost, R.id.menu_new_tab, R.id.menu_home, R.id.menu_tabs)) {
                    val row = activity.findViewById<TextView>(id)
                    assertNotNull(row)
                    assertTrue("'$id' does not need a page", row!!.isEnabled)
                    assertTrue("'$id' is not dimmed", row.alpha > 0.99f)
                }
            }
        }
    }

    @Test
    fun catalogueLeavesEveryRowLiveWhenThereIsAPage() {
        launch(pageBlank = false).use { scenario ->
            scenario.onActivity { activity ->
                PhormiBrowserMenu.pageRows.forEach { action ->
                    val row = activity.findViewById<TextView>(rowId(action))
                    assertNotNull(row)
                    row!!
                    assertTrue("with a page open, '$action' works", row.isEnabled)
                    assertTrue("and it is not dressed as inert", row.alpha > 0.99f)
                }
            }
        }
    }
}
