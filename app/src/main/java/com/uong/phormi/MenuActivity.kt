package com.uong.phormi

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import android.view.View
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.appcompat.app.AppCompatActivity

/** Browser menu. Returns one explicit action to MainActivity; no duplicate command-bus dispatch. */
class MenuActivity : AppCompatActivity() {
    companion object {
        /** Request code MainActivity uses for the browser menu result. */
        const val REQUEST_CODE = 1007
        const val EXTRA_ACTION = "menu_action"
        const val EXTRA_PAGE_URL = "menu_page_url"
        const val EXTRA_DESKTOP_ENABLED = "menu_desktop_enabled"
        const val EXTRA_CAN_GO_BACK = "menu_can_go_back"
        const val EXTRA_CAN_GO_FORWARD = "menu_can_go_forward"
        const val ACTION_NEW_TAB = "new_tab"
        const val ACTION_GHOST = "ghost"
        const val ACTION_BROWSER_LOCK = "browser_lock"
        const val ACTION_THEME = "theme"
        const val ACTION_SETTINGS = "settings"
        const val ACTION_TAB_RETENTION = "tab_retention"
        const val ACTION_PULL_TO_REFRESH = "pull_to_refresh"
        const val ACTION_SPLIT_SCREEN = "split_screen"
        const val ACTION_BOOKMARKS = "bookmarks"
        const val ACTION_HISTORY = "history"
        const val ACTION_ACCOUNTS = "accounts"
        const val ACTION_DESKTOP_MODE = "desktop_mode"
        const val ACTION_INSTALL_SITE = "install_site"
        const val ACTION_FAVORITE = "favorite"
        const val ACTION_FIND = "find"
        const val ACTION_HELP = "help"
        const val ACTION_KEEP_SCREEN_ON = "keep_screen_on"
        const val ACTION_NAVIGATION_LENS = "navigation_lens"
        const val ACTION_NOTIFICATIONS = "notifications"
        const val ACTION_OBJECT_ANCHORS = "object_anchors"
        const val ACTION_SAME_PAGE_SPLIT = "same_page_split"
        const val ACTION_SECURITY = "security"
        const val ACTION_SHARE = "share"
        const val ACTION_SITE_LOCK = "site_lock"
        const val ACTION_TAB_ENVIRONMENT = "tab_environment"
        const val ACTION_KEYBOARD = "keyboard"
        const val ACTION_DEFAULT_BROWSER = "default_browser"
        const val ACTION_TAB_GROUPS = "tab_groups"
        const val ACTION_TABS_RESULT = "tabs_result"
        const val ACTION_HOME = "home"
        const val ACTION_BACK = "back"
        const val ACTION_FORWARD = "forward"
        const val ACTION_REFRESH = "refresh"
        const val ACTION_SAVE_PDF = "save_pdf"
        const val ACTION_CLOSE_TAB = "close_tab"
        const val ACTION_DATA_SAVER = "data_saver"
        private const val REQ_NESTED = 2100
        private const val REQ_TABS = 2101
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_menu)
        val tabs = intArrayOf(R.id.menu_tab_browse, R.id.menu_tab_features, R.id.menu_tab_settings)
        tabs.forEachIndexed { index, id -> findViewById<TextView>(id).setOnClickListener { showPage(index) } }
        showPage(savedInstanceState?.getInt("menu_page", 0) ?: 0)
        val desktopEnabled = intent.getBooleanExtra(EXTRA_DESKTOP_ENABLED, false)
        findViewById<TextView>(R.id.menu_desktop_mode)?.apply {
            text = PhormiDesktopMode.menuLabel(desktopEnabled)
            contentDescription = if (desktopEnabled) "Desktop site is on for this page. Tap to use the mobile site."
            else "Desktop site is off for this page. Tap to use the desktop site."
            isSelected = desktopEnabled
        }
        findViewById<TextView>(R.id.menu_back)?.apply {
            val enabled = intent.getBooleanExtra(EXTRA_CAN_GO_BACK, false)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }
        findViewById<TextView>(R.id.menu_forward)?.apply {
            val enabled = intent.getBooleanExtra(EXTRA_CAN_GO_FORWARD, false)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }
        // The VPN rows summarise what the monitor derived from evidence, so neither row invites a
        // tap that cannot do its job. One says whether a tunnel is up; the other says whether
        // there is a saved server to reconnect to, which is the question that used to be answered
        // by a flag a failed attempt could leave set forever.
        val vpnFacts = PhormiVpnMonitor.facts(this)
        val vpnLabel = PhormiVpnMonitor.savedLabel(this)
        findViewById<TextView>(R.id.menu_vpn)?.apply {
            val state = PhormiVpnStatePolicy.menuLabel(PhormiVpnStatePolicy.verdict(vpnFacts, vpnLabel))
            text = "\u21C4  VPN \u00B7 $state"
            contentDescription = "VPN: $state. Open the VPN screen for the evidence behind this."
        }
        findViewById<TextView>(R.id.menu_vpn_quick)?.apply {
            val hint = PhormiVpnStatePolicy.reconnectHint(vpnLabel, vpnFacts)
            text = "\u26A1  Reconnect \u00B7 $hint"
            contentDescription = "Reconnect the last VPN server: $hint. The VPN screen explains in full."
        }
        wire(R.id.menu_browser_settings) { startActivity(Intent(this, PhormiBrowserSettingsActivity::class.java)) }
        wire(R.id.menu_home) { finishWith(ACTION_HOME) }
        wire(R.id.menu_back) { finishWith(ACTION_BACK) }
        wire(R.id.menu_forward) { finishWith(ACTION_FORWARD) }
        wire(R.id.menu_refresh) { finishWith(ACTION_REFRESH) }
        wire(R.id.menu_save_pdf) { finishWith(ACTION_SAVE_PDF) }
        wire(R.id.menu_close_tab) { finishWith(ACTION_CLOSE_TAB) }
        wire(R.id.menu_new_tab) { finishWith(ACTION_NEW_TAB) }
        wire(R.id.menu_ghost) { finishWith(ACTION_GHOST) }
        wire(R.id.menu_tabs) { startActivityForResult(Intent(this, TabsOverviewActivity::class.java), REQ_TABS) }
        wire(R.id.menu_groups) { startActivityForResult(Intent(this, TabGroupsActivity::class.java), REQ_TABS) }
        wire(R.id.menu_tab_environment) { startActivity(Intent(this, TabEnvironmentActivity::class.java)) }
        wire(R.id.menu_downloads) { startActivity(Intent(this, DownloadsActivity::class.java)) }
        wire(R.id.menu_bookmarks) { startActivityForResult(Intent(this, BookmarksActivity::class.java), REQ_NESTED) }
        wire(R.id.menu_history) { startActivityForResult(Intent(this, HistoryActivity::class.java), REQ_NESTED) }
        wire(R.id.menu_favorites) { startActivityForResult(Intent(this, FavoritesActivity::class.java), REQ_NESTED) }
        wire(R.id.menu_vpn) { startActivity(Intent(this, VpnActivity::class.java)) }
        wire(R.id.menu_vpn_quick) {
            startActivity(Intent(this, VpnActivity::class.java).putExtra(VpnActivity.EXTRA_AUTO_CONNECT, true))
        }
        wire(R.id.menu_data_saver) { finishWith(ACTION_DATA_SAVER) }
        wire(R.id.menu_ai) {
            val prefs = getSharedPreferences("phormi_tabs", MODE_PRIVATE)
            val ids = runCatching { org.json.JSONArray(prefs.getString("tab_ids", "[]")) }.getOrNull()
            val activeId = ids?.optInt(prefs.getInt("active_index", 0), -1) ?: -1
            startActivity(Intent(this, AiActivity::class.java).putExtra("target_tab_id", activeId))
            finish() // Return to the browser when the queued AI command is submitted.
        }
        wire(R.id.menu_disposable_email) { startActivity(Intent(this, PhormiDisposableEmailActivity::class.java)) }
        wire(R.id.menu_news) { startActivity(Intent(this, NewsActivity::class.java)) }
        wire(R.id.menu_stickers) { startActivity(Intent(this, PhormiKeyboardStickerActivity::class.java)) }
        wire(R.id.menu_keyboard) { startActivity(Intent(this, PhormiKeyboardSettingsActivity::class.java)) }
        wire(R.id.menu_capsule) { startActivity(Intent(this, PhormiCapsuleActivity::class.java)) }
        wire(R.id.menu_default_browser) { PhormiDefaultBrowserController.request(this) }
        wire(R.id.menu_browser_lock) { finishWith(ACTION_BROWSER_LOCK) }
        wire(R.id.menu_security) { startActivity(Intent(this, PhormiSecurityCenterActivity::class.java)) }
        wire(R.id.menu_site_lock) { finishWith(ACTION_SITE_LOCK) }
        wire(R.id.menu_notifications) {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            runCatching { startActivity(i) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
        wire(R.id.menu_find) { finishWith(ACTION_FIND) }
        wire(R.id.menu_share) { finishWith(ACTION_SHARE) }
        wire(R.id.menu_navigation_lens) { finishWith(ACTION_NAVIGATION_LENS) }
        wire(R.id.menu_object_anchors) { finishWith(ACTION_OBJECT_ANCHORS) }
        wire(R.id.menu_same_page_split) { finishWith(ACTION_SAME_PAGE_SPLIT) }
        wire(R.id.menu_desktop_mode) { finishWith(ACTION_DESKTOP_MODE) }
        wire(R.id.menu_install_site) { finishWith(ACTION_INSTALL_SITE) }
        wire(R.id.menu_favorite) { finishWith(ACTION_FAVORITE) }
        wire(R.id.menu_keep_screen_on) { finishWith(ACTION_KEEP_SCREEN_ON) }
        wire(R.id.menu_help) { startActivity(Intent(this, HelpActivity::class.java)) }
        wire(R.id.menu_pull_to_refresh) { finishWith(ACTION_PULL_TO_REFRESH) }
        wire(R.id.menu_split_screen) { finishWith(ACTION_SPLIT_SCREEN) }
        wire(R.id.menu_tab_retention) { finishWith(ACTION_TAB_RETENTION) }
        wire(R.id.menu_theme) { finishWith(ACTION_THEME) }
        wire(R.id.menu_settings) { startActivity(Intent(this, AccountsActivity::class.java)) }
        wire(R.id.menu_close) { finish() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_TABS) {
            setResult(RESULT_OK, Intent(data).putExtra(EXTRA_ACTION, ACTION_TABS_RESULT))
            finish()
            return
        }
        val openUrl = data.getStringExtra("open_url") ?: data.getStringExtra(AccountsActivity.EXTRA_OPEN_URL)
        if (!openUrl.isNullOrBlank()) {
            setResult(RESULT_OK, Intent().putExtra("open_url", openUrl))
            finish()
        }
    }

    private var activePage = 0

    private fun showPage(index: Int) {
        activePage = index.coerceIn(0, 2)
        val buttons = intArrayOf(R.id.menu_tab_browse, R.id.menu_tab_features, R.id.menu_tab_settings)
        val pages = intArrayOf(R.id.menu_browse_page, R.id.menu_features_page, R.id.menu_settings_page)
        pages.forEachIndexed { i, id -> findViewById<View>(id).visibility = if (i == activePage) View.VISIBLE else View.GONE }
        buttons.forEachIndexed { i, id ->
            findViewById<TextView>(id).apply {
                setTextColor(if (i == activePage) PhormiUiColors.onAccent(this@MenuActivity) else PhormiUiColors.secondary(this@MenuActivity))
                background = GradientDrawable().apply {
                    setColor(if (i == activePage) PhormiUiColors.accent(this@MenuActivity) else Color.TRANSPARENT)
                    cornerRadius = 18f * resources.displayMetrics.density
                }
                isSelected = i == activePage
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("menu_page", activePage)
        super.onSaveInstanceState(outState)
    }

    private fun finishWith(action: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_ACTION, action))
        finish()
    }

    private fun wire(id: Int, action: () -> Unit) {
        findViewById<TextView>(id)?.apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
    }
}