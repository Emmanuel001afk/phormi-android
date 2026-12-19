package com.uong.phormi

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Browsing preferences are separate from page actions and optional features. */
class PhormiBrowserSettingsActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences(PhormiBrowserPreferences.STORE, MODE_PRIVATE) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PhormiUiColors.surface(this@PhormiBrowserSettingsActivity))
        }
        val header = TextView(this).apply {
            text = "‹    Browser settings"
            textSize = 21f
            setTextColor(PhormiUiColors.text(this@PhormiBrowserSettingsActivity))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            setOnClickListener { finish() }
            contentDescription = "Back to browser menu"
        }
        root.addView(header, LinearLayout.LayoutParams(-1, dp(54)))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(24))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        section(content, "Reading")
        val zoomLabel = description(content, "Website text size · ${PhormiBrowserPreferences.textZoom(this)}%")
        val preview = TextView(this).apply {
            text = "A more comfortable way to read the web."
            setTextColor(PhormiUiColors.text(this@PhormiBrowserSettingsActivity))
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(PhormiUiColors.surface(this@PhormiBrowserSettingsActivity)); cornerRadius = dp(16).toFloat()
            }
        }
        val slider = SeekBar(this).apply {
            max = 24
            progress = ((PhormiBrowserPreferences.textZoom(this@PhormiBrowserSettingsActivity) - 80) / 5)
            contentDescription = "Website text size from 80 to 200 percent"
        }
        fun updateZoom(progress: Int) {
            val zoom = 80 + progress * 5
            prefs.edit().putInt(PhormiBrowserPreferences.TEXT_ZOOM, zoom).apply()
            zoomLabel.text = "Website text size · $zoom%"
            preview.textSize = 16f * zoom / 100f
        }
        updateZoom(slider.progress)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) updateZoom(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        content.addView(slider)
        content.addView(preview, LinearLayout.LayoutParams(-1, -2))
        description(content, "Applies to normal browser tabs when you return. Some websites set fixed-size text that cannot be enlarged by WebView.")
        button(content, "Reset text size") { slider.progress = 4; updateZoom(4) }

        section(content, "Controls")
        option(content, "Show bottom navigation bar", "When enabled, the bottom bar owns Back and Forward; the address, refresh, tabs and menu stay in the top row. When hidden, Back and Forward sit at the start of the top row, Chrome-style.",
            PhormiBrowserPreferences.BOTTOM_TOOLBAR, false)
        option(content, "Pull to refresh", "Off by default so an ordinary up/down scroll never reloads a page. The top-bar ↻ button is the normal way to refresh; when this is on, use a long deliberate pull at the very top of a page. Holding two fingers still on a page always refreshes, with or without this setting.",
            PhormiBrowserPreferences.PULL_TO_REFRESH, false)
        option(content, "Allow sensor rotation in fullscreen", "Off: fullscreen websites follow your phone's auto-rotate setting. On: fullscreen websites can follow all four sensor orientations even when your phone's rotation lock is on. This does not force landscape. Applies to normal browser tabs, not Ghost or the separate media player; takes effect the next time fullscreen opens.",
            PhormiBrowserPreferences.FULLSCREEN_SENSOR_ROTATION, false)
        description(content, "Top bar: ${PhormiBrowserChrome.topSummary()}. Refresh is always visible: it shows × while a page loads (tap to stop) and ↻ when the page is idle. On a blank tab it is empty, exactly like Chrome. In the menu: ${PhormiBrowserChrome.menuHomeSummary()}.")
        description(content, "Menu: tapping \u22ee opens a sheet anchored to the button, so the page stays visible behind it and a tap outside — or Back — closes it. Page actions across the top: ${PhormiBrowserMenu.pageActionSummary()}. Below them: ${PhormiBrowserMenu.quickSummary()}. The full catalogue of browser tools stays one tap further in, under All browser tools.")

        section(content, "Search suggestions")
        option(content, "Online search suggestions", "On by default. As you type search words, Phormi sends them to your selected supported provider (Google, Bing, DuckDuckGo or YouTube) to request suggestions. Address-like text is not sent. Turn this off for local history and favorites only. Ghost browsing does not use these suggestions.",
            PhormiBrowserPreferences.ONLINE_SEARCH_SUGGESTIONS, true)

        section(content, "Networks and data")
        option(content, "Flag local-network HTTP pages", "LAN addresses such as a transfer server, router or NAS at 192.168.1.20:8080 plus .local names always open. This controls whether they are labelled 'local network' in site information. Public sites always keep the 'continue over HTTP' warning.",
            PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
        // One implementation, owned by the browser. The old copy here wrote the pref and
        // called recreate(), which left every open tab on the previous settings because
        // nothing applied them to a live WebView. The current mode is shown read-only so
        // there is no second code path to drift.
        description(content, "Data saver: ${PhormiDataSaver.label(dataSaverMode())}. ${PhormiDataSaver.description(dataSaverMode())} Change it from the ⋮ menu: Features → Data saver.")
        button(content, "Allow again: HTTP sites I blocked") {
            prefs.edit().remove(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS).apply()
            AlertDialog.Builder(this)
                .setMessage("Cleared. A public HTTP address will ask for permission again before opening.")
                .setPositiveButton("OK", null)
                .show()
        }

        section(content, "Website layout")
        content.addView(CheckBox(this).apply {
            text = "Use desktop sites by default"
            textSize = 16f
            minHeight = dp(48)
            setTextColor(PhormiUiColors.text(this@PhormiBrowserSettingsActivity))
            isChecked = prefs.getBoolean(PhormiDesktopMode.KEY_GLOBAL, false)
            setOnCheckedChangeListener { _, value ->
                prefs.edit()
                    .putBoolean(PhormiDesktopMode.KEY_GLOBAL, value)
                    .putStringSet(PhormiDesktopMode.KEY_DESKTOP_HOSTS, emptySet())
                    .putStringSet(PhormiDesktopMode.KEY_MOBILE_HOSTS, emptySet())
                    .putBoolean(PhormiDesktopMode.KEY_POLICY_DIRTY, true)
                    .apply()
            }
        })
        description(content, "The Desktop site menu item switches the current website between desktop and mobile. A desktop page is laid out at its full desktop width and scaled to fit the screen, so Website text size above is what makes it comfortable to read. Changing this default clears per-site choices and reloads open websites when you return to the browser.")
        button(content, siteChoicesLabel()) { showSiteChoices() }
        description(content, "A website you switched with the Desktop site menu item keeps that layout until you let it follow the default again.")

        section(content, "Tabs and sessions")
        button(content, "Live page budget · ${PhormiBrowserPreferences.liveTabBudget(this)}") {
            val choices = intArrayOf(2, 3, 4, 6, 8)
            AlertDialog.Builder(this).setTitle("Live page budget")
                .setItems(choices.map { "$it live pages" }.toTypedArray()) { _, index ->
                    prefs.edit().putInt("live_tab_budget", choices[index]).apply()
                    recreate()
                }.show()
        }
        description(content, "Inactive pages are saved and their WebViews destroyed to release memory. Switching back recreates the page and its navigation history. Active/split tabs, AI tasks, device access, playing media and unsaved edits are protected; these may temporarily exceed the budget. Everything stays on this device.")
        button(content, "Tab retention · ${retentionLabel()}") { showRetentionChooser() }
        description(content, "Normal tabs have independent pages and navigation. Sign-ins are shared across tabs in the same browsing environment, as in other browsers. Use a separate environment for another account.")
        button(content, "Separate account environments") {
            startActivity(android.content.Intent(this, TabEnvironmentActivity::class.java))
        }
        button(content, "Accounts and sign-in") {
            startActivity(android.content.Intent(this, AccountsActivity::class.java))
        }
    }

    private fun dataSaverMode(): String =
        prefs.getString(PhormiDataSaver.KEY_MODE, PhormiDataSaver.OFF) ?: PhormiDataSaver.OFF

    private fun section(root: LinearLayout, title: String) {
        root.addView(TextView(this).apply {
            text = title
            setTextColor(PhormiUiColors.accent(this@PhormiBrowserSettingsActivity))
            textSize = 17f
            setPadding(0, dp(18), 0, dp(8))
        })
    }

    private fun description(root: LinearLayout, value: String): TextView = TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(PhormiUiColors.secondary(this@PhormiBrowserSettingsActivity))
        setPadding(dp(4), dp(6), dp(4), dp(8))
        root.addView(this)
    }

    /**
     * The websites that keep their own layout. The toggle in the browser menu writes these
     * sets; this screen is where they can be seen and undone, because a choice that outlives
     * the tab it was made in should not be invisible.
     */
    private fun siteChoices(): List<PhormiDesktopMode.SiteException> = PhormiDesktopMode.siteExceptions(
        prefs.getStringSet(PhormiDesktopMode.KEY_DESKTOP_HOSTS, emptySet()).orEmpty(),
        prefs.getStringSet(PhormiDesktopMode.KEY_MOBILE_HOSTS, emptySet()).orEmpty()
    )

    private fun siteChoicesLabel(): String {
        val count = siteChoices().size
        return if (count == 0) "Per-site choices · None" else "Per-site choices · $count"
    }

    /** Store both sets and let open tabs re-resolve when the browser is resumed. */
    private fun writeSiteChoices(desktop: Set<String>, mobile: Set<String>) {
        prefs.edit()
            .putStringSet(PhormiDesktopMode.KEY_DESKTOP_HOSTS, desktop)
            .putStringSet(PhormiDesktopMode.KEY_MOBILE_HOSTS, mobile)
            .putBoolean(PhormiDesktopMode.KEY_POLICY_DIRTY, true)
            .apply()
        recreate()
    }

    private fun showSiteChoices() {
        val choices = siteChoices()
        val builder = AlertDialog.Builder(this).setTitle("Per-site choices")
        if (choices.isEmpty()) {
            builder.setMessage("No website is excepted yet. Switch one with the Desktop site item in the browser menu and it will be listed here.")
                .setPositiveButton("OK", null)
        } else {
            builder.setMessage("These websites keep their own layout instead of the default above. Tap one to let it follow the default again.")
                .setItems(choices.map {
                    "${it.host} · ${if (it.desktop) "Desktop site" else "Mobile site"}"
                }.toTypedArray()) { _, index ->
                    val host = choices[index].host
                    val (desktop, mobile) = PhormiDesktopMode.removeHost(
                        host,
                        prefs.getStringSet(PhormiDesktopMode.KEY_DESKTOP_HOSTS, emptySet()).orEmpty(),
                        prefs.getStringSet(PhormiDesktopMode.KEY_MOBILE_HOSTS, emptySet()).orEmpty()
                    )
                    android.widget.Toast.makeText(
                        this, "$host follows the default again", android.widget.Toast.LENGTH_SHORT
                    ).show()
                    writeSiteChoices(desktop, mobile)
                }
                .setNegativeButton("Clear all") { _, _ -> writeSiteChoices(emptySet(), emptySet()) }
        }
        builder.show()
    }

    private fun button(root: LinearLayout, label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label; isAllCaps = false; setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
    }

    private fun option(root: LinearLayout, title: String, summary: String, key: String, default: Boolean) {
        root.addView(CheckBox(this).apply {
            text = title
            textSize = 16f
            minHeight = dp(48)
            setTextColor(PhormiUiColors.text(this@PhormiBrowserSettingsActivity))
            isChecked = prefs.getBoolean(key, default)
            setOnCheckedChangeListener { _, value -> prefs.edit().putBoolean(key, value).apply() }
        })
        description(root, summary)
    }

    private fun retentionLabel(): String = when (prefs.getString(PhormiBrowserPreferences.TAB_RETENTION, "never")) {
        "1_month" -> "1 month"; "3_months" -> "3 months"; "1_year" -> "1 year"; else -> "never"
    }

    private fun showRetentionChooser() {
        val labels = arrayOf("Never", "1 month", "3 months", "1 year")
        val values = arrayOf("never", "1_month", "3_months", "1_year")
        AlertDialog.Builder(this).setTitle("Automatically close inactive tabs")
            .setSingleChoiceItems(labels, values.indexOf(prefs.getString(PhormiBrowserPreferences.TAB_RETENTION, "never")).coerceAtLeast(0)) { dialog, index ->
                prefs.edit().putString(PhormiBrowserPreferences.TAB_RETENTION, values[index]).apply()
                dialog.dismiss()
                recreate()
            }.setNegativeButton("Cancel", null).show()
    }
}
