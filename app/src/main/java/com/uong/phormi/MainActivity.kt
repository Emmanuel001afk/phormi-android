package com.uong.phormi

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Environment
import android.view.ContextMenu
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebSettings
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.Button
import android.widget.Space
import android.os.Looper
import android.text.Editable
import android.text.Html
import android.text.TextWatcher
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebSettingsCompat
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.URLEncoder
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

@androidx.media3.common.util.UnstableApi
class MainActivity : AppCompatActivity() {

    private data class Tab(
        val id: Int,
        var webView: WebView?,
        var title: String,
        val chipView: View,
        val isGhost: Boolean = false,
        var lastUsed: Long = System.currentTimeMillis(),
        var createdAt: Long = System.currentTimeMillis(),
        var profileName: String = DEFAULT_PROFILE_NAME,
        var searchQuery: String? = null,
        var lastSearchHtml: String? = null,
        var renderedSearchHtml: String? = null,
        val searchDocuments: PhormiSearchDocumentCache = PhormiSearchDocumentCache(),
        var deferredUrl: String? = null,
        var savedState: String? = null,
        var savedScrollY: Int = 0,
        var lastKnownUrl: String = NEW_TAB_URL,
        var documentEpoch: Long = 0,
        var hasDeviceAccess: Boolean = false,
        var discardReason: String? = null,
        /**
         * The address a suspended tab is being brought back to, for the length of the attempt.
         *
         * A resume needs a renderer and a page request, and either can be refused, so the tab
         * holds its address here until a page really arrives - see [PhormiTabResumePolicy].
         */
        var resumingUrl: String? = null,
        // Set only for Phormi's own generated error document, never a site's data URL.
        var networkErrorUrl: String? = null
    ) {
        val currentUrl: String get() = PhormiTabOverview.navigationUrl(deferredUrl, lastKnownUrl, webView?.url)
    }

    // Pull-to-refresh is created only when the user enables it; a scroll must never
    // be able to reload the page by accident.
    private var swipeRefresh: SwipeRefreshLayout? = null
    private lateinit var webViewContainer: FrameLayout
    private lateinit var tabStripContainer: LinearLayout
    private lateinit var prefs: SharedPreferences
    private lateinit var urlBar: EditText
    private lateinit var startPageContainer: View
    private lateinit var startPageSearch: EditText
    private val searchSuggestions = mutableListOf<PhormiSearchSuggestions>()
    private lateinit var tabCountView: TextView
    private lateinit var splitContainer: FrameLayout
    private lateinit var splitTopHost: FrameLayout
    private lateinit var splitBottomHost: FrameLayout
    private lateinit var splitLockButton: TextView
    private lateinit var splitDivider: View
    private lateinit var browserLockManager: BrowserLockManager
    private var browserUnlockedThisSession = false
    private var browserLockOverlay: View? = null

    private val tabs = mutableListOf<Tab>()
    private var activeTabId: Int = -1
    // The next tab is selected in the overview's snapshot, but not opened behind it. This
    // also keeps a site-lock prompt from being shown by a stopped Activity.
    private var pendingOverviewTabId: Int? = null
    private var nextTabId = 1
    private var splitMode = false
    private var splitTopTabId = -1
    private var splitBottomTabId = -1
    private var splitChromeLocked = false
    private var splitRatio = 0.5f
    private var cachedDownloadCount = 0
    private var cachedDownloadCountAt = 0L

    private val sitePermissions by lazy { PhormiSitePermissions(this,
        isActive = { it === activeWebView() },
        onAccessGranted = { view -> tabs.firstOrNull { it.webView === view }?.hasDeviceAccess = true }, locationStore = sitePermissionStore) }
    private val sitePermissionStore by lazy { PhormiSitePermissions.SharedPreferencesStore(this) }
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var fileChooserOwner: Int = -1
    private var fullscreenOwner: Int = -1
    private var contextMenuUrl: String? = null
    private var contextMenuIsImage: Boolean = false
    /**
     * The tab the context menu was opened on.
     *
     * "Open in new tab" has to know which page it came from to put the new tab in that
     * page's group; without this the menu only ever produced ungrouped tabs.
     */
    private var contextMenuTabId: Int = -1
    /**
     * The groups, read once whenever membership changes.
     *
     * The strip's rings, the group badge and the three-finger swipe all need the same
     * picture. The swipe used to build a TabGroupManager per tab inside the touch
     * handler and re-parse the stored groups each time, so the gesture did more work the
     * more tabs were open.
     */
    private var groupSnapshot = TabGroupManager.Snapshot()
    private var pendingLockedNavigationUrl: String? = null
    private var pendingLockedScopeType: String = PhormiSiteLockManager.SCOPE_TAB
    private var pendingLockedScopeId: String = ""

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenContainer: FrameLayout? = null

    companion object {
        private const val NEW_TAB_URL = "about:blank"
        private const val SEARCH_URL = "https://www.google.com/search?q="
        private const val PHORMI_SEARCH = "Phormi Search"

        /**
         * Whether Ghost mode can be offered on this device.
         *
         * Ghost mode itself refuses and says why, but the button that offers it should not lead
         * to a refusal when the answer was knowable before it was tapped.
         *
         * Only [PhormiGhostPolicy.canOffer] is askable from here. Whether the private data
         * directory was really set can be answered only inside the `:ghost` process, where it is
         * set: this flag is false in the browser process before Ghost has ever been opened, so
         * asking it here refused every Ghost button on every device and blamed Android for it.
         */
        private fun ghostModeAvailable(): Boolean =
            PhormiGhostPolicy.canOffer(android.os.Build.VERSION.SDK_INT)
        private const val KEY_SEARCH_PROVIDER = PhormiBrowserPreferences.SEARCH_PROVIDER
        // The tab session file, shared with PhormiEnvironmentManager so the two can
        // never read different keys of the same prefs.
        private const val PREFS_NAME = PhormiEnvironmentManager.TABS_PREFS
        private const val KEY_TAB_URLS = "tab_urls"
        private const val KEY_TAB_TITLES = "tab_titles"
        private const val KEY_ACTIVE_INDEX = "active_index"
        private const val KEY_TAB_LAST_USED = "tab_last_used"
        private const val KEY_TAB_CREATED_AT = "tab_created_at"
        private const val KEY_TAB_IDS = "tab_ids"
        private const val KEY_FAVORITE_CONTEXTS = "favorite_contexts"
        private const val KEY_TAB_PROFILES = PhormiEnvironmentManager.KEY_TAB_PROFILES
        private const val KEY_TAB_ENVIRONMENT = PhormiEnvironmentManager.KEY_SELECTED_ENVIRONMENT
        private const val KEY_TAB_WEBVIEW_STATES = "tab_webview_states"
        private const val KEY_TAB_SEARCH_QUERIES = "tab_search_queries"
        private const val WEBVIEW_STATE_MAX_BYTES = 512 * 1024
        private const val DEFAULT_PROFILE_NAME = PhormiEnvironmentManager.DEFAULT_ENVIRONMENT
        private const val GHOST_PROFILE_NAME = PhormiEnvironmentManager.GHOST_ENVIRONMENT
        private const val KEY_TAB_RETENTION = "tab_retention"
        private const val RETENTION_NEVER = "never"
        private const val RETENTION_1_MONTH = "1_month"
        private const val RETENTION_3_MONTHS = "3_months"
        private const val RETENTION_1_YEAR = "1_year"
        private const val KEY_NEWS_ENABLED = "news_enabled"
        private const val KEY_NEWS_PREFS = "phormi_news_preferences"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DAILY_ACCENT = "daily_accent"
        private const val KEY_WALLPAPER_URI = "wallpaper_uri"
        private const val KEY_DESKTOP_SITES = PhormiDesktopMode.KEY_DESKTOP_HOSTS
        private const val KEY_CUSTOM_SHORTCUTS = "custom_shortcuts"
        private const val KEY_PULL_TO_REFRESH = "pull_to_refresh"
        private const val KEY_TAB_VIEW_MODE = "tab_view_mode"
        private const val KEY_BROWSER_LOCK = BrowserLockManager.PREF_KEY
        private const val REQ_WALLPAPER = 1005
        private const val REQ_MEDIA_PERMISSIONS = 1001
        private const val REQ_FILE_CHOOSER = 1002
        private const val REQ_GEOLOCATION = 1006
        private const val REQ_TABS_OVERVIEW = 1004
        private const val REQ_MENU = MenuActivity.REQUEST_CODE
        private const val MENU_OPEN = 1
        private const val MENU_COPY = 2
        private const val MENU_DOWNLOAD = 3
        private const val MENU_OPEN_NEW_TAB = 4
        private const val MENU_OPEN_BACKGROUND_TAB = 5
        private const val MENU_OPEN_GHOST_TAB = 6
        private const val KEY_DESKTOP_ALL = PhormiDesktopMode.KEY_GLOBAL
        private const val KEY_DESKTOP_SITES_OFF = PhormiDesktopMode.KEY_MOBILE_HOSTS
        private const val REQ_NEWS = 1008

        // Sensitive permissions are deliberately requested at the moment a feature
        // needs them (camera/mic for WebView, location for a site prompt, media for
        // picker/notification flows), not as one alarming startup prompt. The
        // previous STARTUP_PERMISSIONS list was dead code that was never requested.
    }

    private val downloadBadgeHandler = Handler(Looper.getMainLooper())
    private val downloadBadgePoll = object : Runnable {
        override fun run() {
            updateDownloadBadge()
            if (browserAiForeground) downloadBadgeHandler.postDelayed(this, 2000L)
        }
    }
    private val tabSaveHandler = Handler(Looper.getMainLooper())
    private var tabSaveRunnable: Runnable? = null
    private var threeFingerStartX = 0f
    private var threeFingerTracking = false
    private val holdToRefresh = PhormiHoldToRefresh()
    /** Pointer origins and the drift budget for the two-finger hold. */
    private val holdStartPoints = HashMap<Int, android.graphics.PointF>()
    private val holdDriftLimitPx by lazy {
        PhormiHoldToRefresh.MAX_DRIFT_DP * resources.displayMetrics.density
    }
    /**
     * WebView whose data-saver cache preference must be restored on its next load.
     *
     * Deliberately a WeakReference: a tab can be closed or evicted between the refresh
     * and its page-start callback, and a strong field would keep a destroyed WebView
     * (with its whole document) alive until the next refresh happened to overwrite it.
     */
    private var pendingCacheRestoreFor: java.lang.ref.WeakReference<WebView>? = null
    /**
     * Removable handles for the data-saver image block, one per WebView. Mapped weakly so
     * an evicted tab and its handler can be collected; handlers for WebViews that are
     * explicitly cleared are removed eagerly.
     */
    private val imageBlockHandlers =
        java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
    /**
     * Document-start scripts that hold a desktop page at the 980px layout width. Kept per
     * WebView so switching a site back to mobile removes its script instead of leaving the
     * desktop width behind.
     */
    private val desktopViewportHandlers =
        java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
    /** One reload per gesture: set when a hold fires, cleared when the fingers lift. */
    private var holdFired = false
    /** Screen position of the finger that started the current gesture. */
    private var holdOriginRaw: android.graphics.PointF? = null
    /** Latest measured drift for the hold, in dp; recomputed on every move. */
    private var holdDriftDp = 0f
    /**
     * Fingers held perfectly still produce no MOVE events, so the hold needs its own
     * tick at the deadline. Re-armed for each new two-finger gesture.
     */
    private val holdTick = Runnable {
        if (holdStartPoints.size == 2 &&
            holdToRefresh.check(android.os.SystemClock.elapsedRealtime(), holdDriftDp)
        ) fireHoldToRefresh()
    }
    private val unifiedSearchExecutor = Executors.newFixedThreadPool(11)
    private val aiController by lazy { AiController(applicationContext) }
    private var aiTaskRunning = false
    private var browserAiForeground = false
    private var aiReviewOpen = false
    /** Tabs currently executing AI work. They stay rendered/resumed but transparent to the user. */
    private val aiBackgroundTabIds = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private val aiRunningTaskIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val mainExecutor = java.util.concurrent.Executor { command -> Handler(Looper.getMainLooper()).post(command) }
    private val unifiedSearchGeneration = AtomicInteger(0)
    private val unifiedSearchLock = Any()
    private val unifiedSearchFutures = mutableMapOf<Int, MutableList<java.util.concurrent.Future<*>>>()
    private val unifiedSearchGenerations = mutableMapOf<Int, Int>()
    private val rendererCrashCounts = mutableMapOf<Int, Int>()
    private var lastHttpErrorKey: String = ""
    private var lastHttpErrorAt: Long = 0L
    private val rendererCrashTimes = mutableMapOf<Int, Long>()

    private val keyboardPagePointer = PhormiBrowserPointer {
        if (!browserAiForeground || !::startPageContainer.isInitialized ||
            startPageContainer.visibility == View.VISIBLE || splitMode || customView != null ||
            isInPictureInPictureMode || browserLockOverlay != null) null else activeWebView()
    }
    internal fun showKeyboardPagePointer() = keyboardPagePointer.show()
    internal fun hideKeyboardPagePointer() = keyboardPagePointer.hide()
    internal fun moveKeyboardPagePointer(dx: Float, dy: Float) = keyboardPagePointer.move(dx, dy)
    internal fun clickKeyboardPagePointer() = keyboardPagePointer.click()
    internal fun dragKeyboardPagePointer(start: Boolean) = if (start) keyboardPagePointer.beginDrag() else keyboardPagePointer.endDrag()
    internal fun longClickKeyboardPagePointer() = keyboardPagePointer.longClick()
    internal fun scrollKeyboardPagePointer(dy: Float) = keyboardPagePointer.scroll(dy)

    override fun onResume() {
        super.onResume()
        browserAiForeground = true
        PhormiBrowserPointerBridge.attach(this)
        PhormiTabOverviewClose.attach(this)
        if (::prefs.isInitialized) {
            pendingOverviewTabId?.let { id ->
                pendingOverviewTabId = null
                if (tabs.any { it.id == id }) switchToTab(id)
            }
            applyStartPageAppearance()
            applyBrowserChromeAppearance()
            scheduleTabBudget()
            tabs.forEach { it.webView?.let(::applyLiveWebSettings) }
            // Groups can be edited on their own screen or in the overview, and neither
            // reports back here, so the browser re-reads them every time it comes to the
            // front: a badge or a chip ring that outlives the group it names is a lie
            // about the tab the user is looking at.
            refreshGroupLabels()
            updateHomeChromeVisibility()
            // A download left claiming to be active by a dead process is a progress bar
            // that never moves. Hand it back to the service before anything counts it.
            if (PhormiDownloadEngine.reconcileInterrupted(this) > 0) cachedDownloadCountAt = 0L
            downloadBadgeHandler.removeCallbacks(downloadBadgePoll)
            downloadBadgeHandler.post(downloadBadgePoll)
            applyKeepScreenOn(prefs.getBoolean(KEY_KEEP_SCREEN_ON, false))
            if (prefs.getBoolean(PhormiDesktopMode.KEY_POLICY_DIRTY, false)) {
                prefs.edit().putBoolean(PhormiDesktopMode.KEY_POLICY_DIRTY, false).apply()
                applyDesktopModeToAllTabs(reloadLiveSites = true)
            }
            PhormiEnvironmentManager.cleanupExpired(this, tabs.map { it.profileName }.toSet())
            pruneExpiredTabs()
            runPendingAiTask()
            updateHomeNewsVisibility()
            refreshHomeNews()
        }
    }

    private fun runPendingAiTask() {
        if (!browserAiForeground || aiTaskRunning || !::prefs.isInitialized) return
        val next = PhormiAiPendingTask.takeImmediate(applicationContext, 1).firstOrNull()
        if (next == null) {
            reviewScheduledAiTasks()
            return
        }
        runAiTask(next)
    }

    private fun reviewScheduledAiTasks() {
        if (aiReviewOpen || isFinishing || isDestroyed) return
        val task = PhormiAiPendingTask.dueForReview(this).firstOrNull() ?: return
        aiReviewOpen = true
        AlertDialog.Builder(this).setTitle("Scheduled AI task is ready")
            .setMessage("${task.instruction.take(280)}\n\nAI will inspect browser page text using your selected provider. Run it now in the open browser?")
            .setPositiveButton("Run now") { _, _ ->
                PhormiAiPendingTask.takeScheduled(this, task.id)?.let(::runAiTask)
            }
            .setNeutralButton("Later", null)
            .setNegativeButton("Cancel task") { _, _ -> PhormiAiPendingTask.cancel(this, task.id) }
            .setOnDismissListener { aiReviewOpen = false }
            .show()
    }

    private fun runAiTask(task: PhormiAiPendingTask.Task) {
        if (aiTaskRunning) return
        aiTaskRunning = true
        updateAiStatusBadge()
        PhormiNotificationManager.post(this, PhormiNotificationManager.CHANNEL_AI, 7101,
            "Phormi AI working", task.instruction.take(75), Intent(this, MainActivity::class.java),
            ongoing = true, autoCancel = false)
        lifecycleScope.launch {
            try {
                runBrowserAiTask(task)
            } catch (t: Throwable) {
                PhormiAiPendingTask.saveStatus(applicationContext,
                    "Browser task stopped: ${t.message?.take(150) ?: "unexpected error"}")
            } finally {
                aiBackgroundTabIds.clear()
                updateAiBackgroundTabVisibility()
                aiTaskRunning = false
                updateAiStatusBadge()
                PhormiNotificationManager.cancel(this@MainActivity, 7101)
                val result = PhormiAiPendingTask.lastStatus(this@MainActivity)
                PhormiNotificationManager.post(this@MainActivity, PhormiNotificationManager.CHANNEL_AI,
                    task.id.hashCode(), "Phormi AI task update", result.take(150),
                    Intent(this@MainActivity, AiActivity::class.java))
                if (browserAiForeground) {
                    Toast.makeText(this@MainActivity, "AI update: ${result.take(100)}", Toast.LENGTH_LONG).show()
                    runPendingAiTask()
                }
            }
        }
    }

    private suspend fun runBrowserAiTask(task: PhormiAiPendingTask.Task) {
        if (!aiController.isActive()) {
            PhormiAiPendingTask.saveStatus(this, "AI is inactive. Configure a provider before running tasks.")
            return
        }
        var targetId = task.target.removePrefix("tab:").toIntOrNull()
            ?: activeTabId
        if (tabs.none { it.id == targetId && !it.isGhost }) {
            PhormiAiPendingTask.saveStatus(this, "The selected normal tab is no longer available.")
            return
        }
        val goal = task.instruction + if (task.target.startsWith("tab:"))
            "\nStart in tab $targetId; you may work across other normal tabs if needed." else ""
        var previous = ""
        for (step in 1..30) {
            if (!browserAiForeground) {
                PhormiAiPendingTask.saveStatus(this, "Task paused when the browser left the foreground. Review and run it again if needed.")
                return
            }
            val tab = tabs.firstOrNull { it.id == targetId && !it.isGhost } ?: run {
                PhormiAiPendingTask.saveStatus(this, "AI tab was closed; task stopped.")
                return
            }
            aiBackgroundTabIds.clear()
            if (tab.id != activeTabId) aiBackgroundTabIds.add(tab.id)
            updateAiBackgroundTabVisibility()
            var action = aiController.planBrowserAction(goal, readAiTabCatalog(), readAiTabScreen(tab.id), previous)
            if (action == null) {
                PhormiAiPendingTask.saveStatus(this, "AI could not plan the next action. Check your connection.")
                return
            }
            var actionName = action.optString("action").lowercase(Locale.US)
            if (actionName == "open_tab") {
                val url = action.optString("url").trim()
                if (!PhormiBrowserAiSafety.allowedUrl(url)) {
                    PhormiAiPendingTask.saveStatus(this, "AI supplied an unsafe or invalid URL.")
                    return
                }
                if (tabs.count { !it.isGhost } >= 20) {
                    PhormiAiPendingTask.saveStatus(this, "AI tab limit reached (20). Close a tab and retry.")
                    return
                }
                createNewTab(url, activate = false)
                targetId = tabs.last().id
                previous = "Opened tab $targetId for ${Uri.parse(url).host.orEmpty()}."
                continue
            }
            val proposed = action.optInt("tabId", targetId)
            if (proposed != targetId && tabs.any { it.id == proposed && !it.isGhost }) {
                targetId = proposed
                // Inspect the destination before acting; a plan based on the previous tab
                // must never click or type in a different tab without seeing its page.
                action = aiController.planBrowserAction(goal, readAiTabCatalog(), readAiTabScreen(targetId), previous)
                if (action == null || action.optInt("tabId", targetId) != targetId) {
                    PhormiAiPendingTask.saveStatus(this, "AI could not safely inspect the chosen tab.")
                    return
                }
                actionName = action.optString("action").lowercase(Locale.US)
            } else if (proposed != targetId) {
                PhormiAiPendingTask.saveStatus(this, "AI requested a tab that is not available.")
                return
            }
            if (actionName == "done" || actionName == "stuck") {
                val summary = PhormiBrowserAiSafety.safeSummary(action.optString("summary",
                    if (actionName == "done") "Task completed." else "Task could not continue."))
                PhormiAiPendingTask.saveStatus(this, summary)
                return
            }
            if (actionName == "switch_tab") {
                previous = "Now inspecting tab $targetId."
                continue
            }
            if (!browserAiForeground) return
            val maySubmitForm = actionName == "click" && aiClickMaySubmit(targetId, action.optString("text"))
            if ((PhormiBrowserAiSafety.requiresConfirmation(actionName, action.optString("text")) || maySubmitForm) &&
                !confirmAiAction(targetId, actionName, action.optString("text"))) {
                PhormiAiPendingTask.saveStatus(this, "Action not approved; no further browser actions were taken.")
                return
            }
            val ok = executeAiBrowserAction(targetId, action)
            previous = (previous + "\nStep $step: $actionName on tab $targetId (${if (ok) "ok" else "failed"}).").takeLast(900)
            PhormiAiPendingTask.saveStatus(this, previous.takeLast(160))
            if (!ok) return
            kotlinx.coroutines.delay(if (actionName in setOf("navigate", "click", "press_enter")) 900L else 350L)
        }
        PhormiAiPendingTask.saveStatus(this, "AI stopped after 30 actions. Review the page before starting again.")
    }

    /** A harmless-looking button label may still submit a payment, message or account form. */
    private suspend fun aiClickMaySubmit(tabId: Int, label: String): Boolean {
        val view = tabs.firstOrNull { it.id == tabId && !it.isGhost }?.webView ?: return true
        val quoted = JSONObject.quote(label.trim().take(160))
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            view.evaluateJavascript("""(function(){var q=$quoted.toLowerCase();
                var es=Array.from(document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit],label'))
                    .filter(function(e){return e.getClientRects().length && !e.disabled});
                function text(e){return ((e.innerText||e.value||e.getAttribute('aria-label')||e.title||'')+'').trim().toLowerCase()}
                var e=es.find(function(x){return text(x)===q})||es.find(function(x){return text(x).includes(q)&&q.length>=3});
                return !e || !!e.closest('form') || e.type==='submit' || e.getAttribute('role')==='button' && !!e.closest('[role=dialog]')})()""") { raw ->
                if (continuation.isActive) continuation.resume(raw != "false") {}
            }
        }
    }

    private suspend fun confirmAiAction(tabId: Int, action: String, label: String): Boolean =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val title = tabs.firstOrNull { it.id == tabId }?.title.orEmpty().take(45)
            val dialog = AlertDialog.Builder(this)
                .setTitle("Allow AI to ${action.replace('_', ' ')}?")
                .setMessage("Tab: $title\nControl: ${label.take(100).ifBlank { "focused field / form" }}\n\nSensitive actions require your approval each time.")
                .setPositiveButton("Allow once") { _, _ -> if (continuation.isActive) continuation.resume(true) {} }
                .setNegativeButton("Stop task") { _, _ -> if (continuation.isActive) continuation.resume(false) {} }
                .setOnCancelListener { if (continuation.isActive) continuation.resume(false) {} }
                .create()
            continuation.invokeOnCancellation { dialog.dismiss() }
            dialog.show()
        }

    private fun readAiTabCatalog(): String = tabs.filterNot { it.isGhost }.take(20).joinToString("\n") { tab ->
        // Keep other tabs' page contents and URL query tokens out of the planner prompt.
        val host = Uri.parse(tab.currentUrl).host.orEmpty()
        "TAB ${tab.id} | title=${tab.title.take(90)} | host=$host"
    }

    private fun redactAiPagePayload(page: JSONObject): JSONObject {
        fun redactFields(target: JSONObject, fields: List<String>) {
            fields.forEach { key ->
                if (target.has(key)) {
                    target.put(key, PhormiSensitiveFieldPolicy.redactLikelyPaymentCardNumbers(target.optString(key)))
                }
            }
        }
        redactFields(page, listOf("title", "url", "text"))
        page.optJSONArray("controls")?.let { controls ->
            for (i in 0 until controls.length()) controls.optJSONObject(i)?.let { control ->
                redactFields(control, listOf("text", "label"))
            }
        }
        page.optJSONArray("links")?.let { links ->
            for (i in 0 until links.length()) links.optJSONObject(i)?.let { link ->
                redactFields(link, listOf("text", "href"))
            }
        }
        return page
    }

    private suspend fun readAiTabScreen(tabId: Int): String {
        val tab = tabs.firstOrNull { it.id == tabId && !it.isGhost } ?: return "TAB_NOT_FOUND"
        if (tab.deferredUrl != null) { resumeDeferredTab(tab); return "TAB_LOADING: retry reading after the page has loaded" }
        val view = tab.webView ?: return "TAB_LOADING"
        val sensitivePattern = JSONObject.quote(PhormiSensitiveFieldPolicy.javascriptPattern)
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            view.onResume()
            view.evaluateJavascript(
                """(function(){
                    var sensitive=new RegExp($sensitivePattern,'i');
                    function privateField(e){
                      var hint=((e.type||'')+' '+(e.name||'')+' '+(e.autocomplete||'')+' '+
                        (e.placeholder||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.id||'')+' '+(e.getAttribute('inputmode')||''));
                      hint=hint.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();
                      return sensitive.test(hint);
                    }
                    var text=(document.body&&document.body.innerText||'').slice(0,12000);
                    return JSON.stringify({title:document.title||'',url:location.href.split(/[?#]/)[0],text:text,
                      controls:Array.from(document.querySelectorAll('input,textarea,button,a,select,[role=button],[contenteditable=true]'))
                        .filter(function(e){return !privateField(e)})
                        .slice(0,120).map(function(e){return {tag:e.tagName,
                          text:(e.tagName==='INPUT'||e.tagName==='TEXTAREA'?'':e.innerText||'').trim().slice(0,100),
                          label:(e.getAttribute('aria-label')||e.getAttribute('placeholder')||e.name||'').slice(0,100),
                          editable:!!(e.isContentEditable||e.tagName==='INPUT'||e.tagName==='TEXTAREA')}})})
                })()""".trimIndent()
            ) { raw ->
                val decoded = runCatching {
                    redactAiPagePayload(JSONObject(org.json.JSONTokener(raw).nextValue().toString())).toString()
                }.getOrDefault(raw)
                if (continuation.isActive) continuation.resume(decoded) {}
            }
        }
    }

    private suspend fun executeAiBrowserAction(tabId: Int, action: JSONObject): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId && !it.isGhost } ?: return false
        if (tab.deferredUrl != null) { resumeDeferredTab(tab); return false }
        val view = tab.webView ?: return false
        val sensitivePattern = JSONObject.quote(PhormiSensitiveFieldPolicy.javascriptPattern)
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val script = when (action.optString("action").lowercase(Locale.US)) {
                "navigate" -> {
                    val url = action.optString("url").trim()
                    if (!PhormiBrowserAiSafety.allowedUrl(url)) {
                        continuation.resume(false) {}; return@suspendCancellableCoroutine
                    }
                    val navigated = navigateTopLevel(view, url)
                    // A cleartext consent dialog is asynchronous; stop this plan rather than
                    // letting it continue against a page that has not loaded yet.
                    continuation.resume(navigated) {}; return@suspendCancellableCoroutine
                }
                "click" -> {
                    val label = JSONObject.quote(action.optString("text").trim().take(160))
                    """(function(){var q=$label.toLowerCase();if(!q)return false;
                       var sensitive=new RegExp($sensitivePattern,'i');
                       function privateField(x){var hint=((x.type||'')+' '+(x.name||'')+' '+(x.autocomplete||'')+' '+
                         (x.placeholder||'')+' '+(x.getAttribute('aria-label')||'')+' '+(x.id||'')+' '+(x.getAttribute('inputmode')||''));
                         hint=hint.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();return sensitive.test(hint)}
                       var es=Array.from(document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit],label'))
                         .filter(function(e){return e.getClientRects().length && !e.disabled});
                       function text(e){return ((e.innerText||e.value||e.getAttribute('aria-label')||e.title||'')+'').trim().toLowerCase()}
                       var e=es.find(function(x){return text(x)===q})||es.find(function(x){return text(x).includes(q)&&q.length>=3});
                       var form=e&&e.closest('form');
                       if(!e||privateField(e)||form&&Array.from(form.querySelectorAll('input,textarea,select')).some(privateField))return false;
                       e.click();return true})()""".trimIndent()
                }
                "type" -> {
                    val value = JSONObject.quote(action.optString("text").take(3000))
                    val field = JSONObject.quote(action.optString("field").trim().take(100))
                    """(function(){var name=$field.toLowerCase();var es=Array.from(document.querySelectorAll('textarea,input,[contenteditable=true]'));
                       var e=name?es.find(function(x){return ((x.getAttribute('aria-label')||'')+' '+(x.placeholder||'')+' '+(x.name||'')).toLowerCase().includes(name)}):document.activeElement;
                       if(!e||!es.includes(e))e=es.find(function(x){return x.getClientRects().length&&!x.disabled});
                       if(!e||!e.getClientRects().length||e.disabled||e.readOnly)return false;
                       var sensitive=new RegExp($sensitivePattern,'i');
                       var hint=((e.type||'')+' '+(e.name||'')+' '+(e.autocomplete||'')+' '+(e.placeholder||'')+' '+
                         (e.getAttribute('aria-label')||'')+' '+(e.id||'')+' '+(e.getAttribute('inputmode')||''));
                       hint=hint.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();
                       if(sensitive.test(hint))return false;
                       e.focus();var v=$value;
                       if(e.isContentEditable){e.textContent=v}else{var setter=Object.getOwnPropertyDescriptor(e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value');
                         if(setter&&setter.set)setter.set.call(e,v);else e.value=v}
                       e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return true})()""".trimIndent()
                }
                "press_enter" -> """(function(){var e=document.activeElement;if(!e)return false;
                    var sensitive=new RegExp($sensitivePattern,'i');
                    function privateField(x){var hint=((x.type||'')+' '+(x.name||'')+' '+(x.autocomplete||'')+' '+
                      (x.placeholder||'')+' '+(x.getAttribute('aria-label')||'')+' '+(x.id||'')+' '+(x.getAttribute('inputmode')||''));
                      hint=hint.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();return sensitive.test(hint)}
                    if(privateField(e)||e.form&&Array.from(e.form.querySelectorAll('input,textarea,select')).some(privateField))return false;
                    if(e.form){if(e.form.requestSubmit)e.form.requestSubmit();else e.form.submit();return true}
                    e.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',bubbles:true}));return true})()"""
                "scroll" -> if (action.optString("direction", "down").equals("up", true))
                    "window.scrollBy(0,-650);true" else "window.scrollBy(0,650);true"
                "back" -> {
                    if (view.canGoBack()) view.goBack() else { continuation.resume(false) {}; return@suspendCancellableCoroutine }
                    continuation.resume(true) {}; return@suspendCancellableCoroutine
                }
                "wait" -> { continuation.resume(true) {}; return@suspendCancellableCoroutine }
                else -> { continuation.resume(false) {}; return@suspendCancellableCoroutine }
            }
            view.onResume()
            view.evaluateJavascript(script) { raw ->
                if (continuation.isActive) continuation.resume(raw == "true" || raw == "1") {}
            }
        }
    }

    private fun updateAiStatusBadge() {
        if (!::prefs.isInitialized) return
        findViewById<TextView>(R.id.btn_bottom_ai)?.apply {
            text = if (aiTaskRunning) "✦•" else "✦"
            contentDescription = if (aiTaskRunning) "Browser AI working · tap for task status" else "Ask Phormi AI"
        }
        findViewById<TextView>(R.id.btn_top_ai)?.apply {
            text = if (aiTaskRunning) "✦•" else "✦"
            contentDescription = if (aiTaskRunning) "Browser AI working · tap for task status" else "Ask Phormi AI"
        }
    }

    private fun updateAiBackgroundTabVisibility() {
        if (!::webViewContainer.isInitialized) return
        val visible = if (splitMode) setOf(activeTabId, splitTopTabId, splitBottomTabId) else setOf(activeTabId)
        tabs.forEach { tab ->
            val background = tab.id in aiBackgroundTabIds && tab.id !in visible
            val live = tab.id in visible || background
            if (live) resumeDeferredTab(tab)
            val view = tab.webView ?: return@forEach
            view.visibility = if (live) View.VISIBLE else View.GONE
            view.alpha = if (background) 0f else 1f
            view.isClickable = !background
            view.isFocusable = tab.id == activeTabId
            if (live) view.onResume() else view.onPause()
        }
        // An invisible background WebView must never cover the user's current tab.
        activeWebView()?.takeIf { it.parent === webViewContainer }?.bringToFront()
    }

    override fun onStart() {
        super.onStart()
        if (::prefs.isInitialized && browserLockManager.isEnabled(prefs) &&
            !browserUnlockedThisSession && !browserLockManager.isPromptInProgress()) {
            if (browserLockManager.method(prefs) == BrowserLockManager.METHOD_PIN && browserLockManager.isPinConfigured(prefs)) {
                showBrowserLockOverlay()
            } else authenticateBrowserLock()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The menu sheet was measured and anchored for the old orientation: close it instead of
        // leaving it floating in the wrong place. One tap on ⋮ brings it back.
        menuPopup?.dismiss()
        menuPopup = null
        updateResponsiveChrome()
        if (::startPageContainer.isInitialized) updateHomeChromeVisibility()
        if (::prefs.isInitialized) {
            // Chrome's behaviour: turning the phone re-lays-out the page, it does not
            // reload it. State, form values and media playback survive the rotation.
            tabs.forEach { tab -> tab.webView?.let(::reflowWebView) }
        }
        // The two split panes are sized in absolute pixels measured from the container, so
        // a rotation that shrinks it - portrait to landscape is the common case - leaves
        // the top pane taller than the space that is left and pushes the bottom pane off
        // the screen. Re-take the ratio once the container has its new height.
        if (splitMode && ::splitContainer.isInitialized) splitContainer.post { applySplitRatio() }
        // The start page's quick-access grid is chunked by a column count read from the
        // screen width in pixels, so it keeps the old orientation's chunking until it is
        // rebuilt: eight tiles across a portrait phone, or six across a landscape tablet.
        if (::prefs.isInitialized && ::startPageContainer.isInitialized &&
            startPageContainer.visibility == View.VISIBLE
        ) {
            loadQuickAccessRows()
        }
        updateRefreshButton()
        syncOmnibox()
        if (::prefs.isInitialized) applyRefreshGestureLook()
    }

    /** Re-run layout at the new width without a navigation. */
    private fun reflowWebView(webView: WebView) {
        runCatching { webView.evaluateJavascript(PhormiDesktopMode.reflowScript(), null) }
        reapplyDesktopViewport(webView)
    }

    /**
     * Force the desktop layout width after load.
     *
     * This is the fallback path only. Where WebView supports a document-start script the
     * width is already held for the whole life of the document - including a rotation and
     * including pages that rewrite their own viewport later - so re-running it here would
     * only re-layout a page that is already correct.
     */
    private fun reapplyDesktopViewport(webView: WebView) {
        if (desktopViewportHandlers.containsKey(webView)) return
        val url = webView.url.orEmpty()
        if (!url.startsWith("http", true)) return
        if (desktopHost(url) == PhormiSearchHistory.HOST || !isDesktopModeFor(url)) return
        runCatching {
            webView.evaluateJavascript(
                PhormiDesktopMode.desktopViewportScript(PhormiSearchHistory.HOST), null
            )
        }
    }

    /** Install the desktop layout script once per WebView, before the document is parsed. */
    private fun registerDesktopViewport(webView: WebView) {
        if (desktopViewportHandlers.containsKey(webView)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            desktopViewportHandlers[webView] = WebViewCompat.addDocumentStartJavaScript(
                webView, PhormiDesktopMode.desktopViewportScript(PhormiSearchHistory.HOST),
                setOf("*")
            )
        }
    }

    /** Undo it, so a page switched back to mobile really gets its own viewport again. */
    private fun unregisterDesktopViewport(webView: WebView) {
        val handler = desktopViewportHandlers.remove(webView) ?: return
        runCatching { handler.remove() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // No Ghost profile is created here. Ghost mode runs in its own process with its own
        // Chromium data directory, so a profile named Ghost in *this* directory was storage
        // nothing used, listed nowhere - the environments screen excludes Ghost - and
        // impossible to delete, because the policy protects the name. It only took up space.
        CookieManager.getInstance().setAcceptCookie(true)
        PhormiNotificationManager.ensureChannels(this)

        webViewContainer = findViewById(R.id.webview_container)
        tabStripContainer = findViewById<View>(R.id.tab_strip).findViewById(R.id.tab_strip_container)
        urlBar = findViewById(R.id.url_bar)
        urlBar.setSelectAllOnFocus(true)
        findViewById<View>(R.id.btn_site_info).setOnClickListener { showSiteInfo() }
        // The identity row says who the open page is: the environment it browses as and
        // the group it belongs to. Tapping either acts on this tab, because that is what
        // it is describing.
        findViewById<View>(R.id.environment_badge).setOnClickListener { showEnvironmentSwitcher() }
        findViewById<View>(R.id.group_badge).setOnClickListener { showGroupActions() }
        refreshGroupLabels()
        startPageContainer = findViewById(R.id.start_page_container)
        startPageSearch = findViewById(R.id.start_page_search)
        configureSearchSuggestions()
        tabCountView = findViewById(R.id.tab_count)
        splitContainer = findViewById(R.id.split_container)
        splitTopHost = findViewById(R.id.split_top_host)
        splitBottomHost = findViewById(R.id.split_bottom_host)
        splitLockButton = findViewById(R.id.split_lock_button)
        splitDivider = findViewById(R.id.split_divider)
        browserLockManager = BrowserLockManager(this, mainExecutor)
        findViewById<FrameLayout>(R.id.browser_lock_overlay_host)?.apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        updateResponsiveChrome()
        // Pull-to-refresh is created only when the user has enabled it. Deferred so a
        // restored startup does not rebuild the page host mid-restore.
        findViewById<View>(R.id.main_root)?.post { installPullToRefresh() }

        // Appearance, wallpaper, and Browser Lock are menu features.
        applyStartPageAppearance()
        applyBrowserChromeAppearance()

        val selectedProvider = prefs.getString(KEY_SEARCH_PROVIDER, "Google") ?: "Google"
        findViewById<TextView>(R.id.start_page_engine).text = "$selectedProvider  ▾"



        findViewById<TextView>(R.id.btn_menu).setOnClickListener { showBrowserMenu(it) }

        findViewById<TextView>(R.id.btn_back).setOnClickListener {
            activeWebView()?.let { navigateBack(it) }
        }

        findViewById<TextView>(R.id.btn_forward).setOnClickListener {
            activeWebView()?.let { navigateForward(it) }
        }
        findViewById<TextView>(R.id.btn_top_back).setOnClickListener {
            activeWebView()?.let { navigateBack(it) }
        }
        findViewById<TextView>(R.id.btn_top_forward).setOnClickListener {
            activeWebView()?.let { navigateForward(it) }
        }
        findViewById<TextView>(R.id.btn_top_ai).setOnClickListener { openAiFromBottom(it) }
        findViewById<TextView>(R.id.btn_top_downloads).setOnClickListener { openDownloadsFromBottom(it) }
        findViewById<TextView>(R.id.download_status_chip).setOnClickListener { openDownloadsFromBottom(it) }
        updateNavButtons()

        startPageSearch.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                navigateFromStartPage()
                true
            } else false
        }
        findViewById<TextView>(R.id.start_page_go).setOnClickListener {
            navigateFromStartPage()
        }

        findViewById<TextView>(R.id.start_page_ai).setOnClickListener {
            startActivity(Intent(this, AiActivity::class.java).putExtra("target_tab_id", activeTabId))
        }

        findViewById<TextView>(R.id.start_page_action_tabs).setOnClickListener {
            openTabOverview()
        }
        findViewById<TextView>(R.id.start_page_action_bookmarks).setOnClickListener {
            startActivityForResult(Intent(this, BookmarksActivity::class.java), REQ_MENU)
        }
        findViewById<TextView>(R.id.start_page_action_downloads).setOnClickListener { openDownloadsFromBottom(it) }
        findViewById<TextView>(R.id.start_page_action_ai).setOnClickListener { openAiFromBottom(it) }

        findViewById<TextView>(R.id.start_page_engine).setOnClickListener {
            showSearchProviderChooser()
        }
        findViewById<TextView>(R.id.start_page_news)?.setOnClickListener {
            val enabled = !prefs.getBoolean(KEY_NEWS_ENABLED, true)
            prefs.edit().putBoolean(KEY_NEWS_ENABLED, enabled).apply()
            updateHomeNewsVisibility()
            if (enabled) refreshHomeNews()
        }

        // Quick access is rendered as responsive rows. Fixed services are not removable;
        // Personal Quick Access contains only user-created shortcuts; Favorites and Most Visited stay in their own sections.
        loadQuickAccessRows()
        updateHomeChromeVisibility()

        // + = new tab; tabs button = circular tab overview
        findViewById<TextView>(R.id.btn_new_tab).setOnClickListener {
            createNewTab(NEW_TAB_URL)
            focusNewTabSearch()
        }
        // The circular count is the single combined Tab Overview + Counter control.
        findViewById<TextView>(R.id.tab_count).setOnClickListener {
            openTabOverview()
        }

        findViewById<TextView>(R.id.btn_refresh).setOnClickListener {
            val page = activeWebView()
            if (page != null && page.progress < 100) { page.stopLoading(); updatePageProgress(page, 100) } else refreshActivePage()
        }
        findViewById<TextView>(R.id.btn_favorite).setOnClickListener { addCurrentPageToBookmarks() }
        splitLockButton.setOnClickListener { setSplitChromeLocked(!splitChromeLocked) }
        installSplitDividerResize()
        urlBar.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                navigateFromUrlBar()
                true
            } else false
        }

        // Pull-to-refresh was installed at startup only if the user enabled it. A long,
        // deliberate pull at the very top of a page may then refresh; ordinary
        // scrolling never triggers a reload.

        // Sensitive permissions are requested only when a site actually needs them.

        // Keep WebView sessions (including website cookies/sign-ins) persisted across
        // Activity pauses and app restarts. This is the browser-style "sign in once"
        // behavior the app needs; each website still controls its own authentication.
        CookieManager.getInstance().flush()

        val startupAction = intent?.getStringExtra("action").orEmpty()
        val startupTabId = intent?.getIntExtra("tab_id", -1) ?: -1
        val incomingUrl = intent?.getStringExtra("open_url")?.trim().takeIf { !it.isNullOrBlank() }
            ?: intent?.dataString?.trim()
        val incomingProfile = intent?.getStringExtra("open_profile")?.trim().takeIf { !it.isNullOrBlank() }
        restoreTabs()
        PhormiTabOverviewClose.attach(this)

        // Handle browser-routing intents here as well as in onNewIntent(). This matters
        // when MainActivity has been recreated rather than receiving an existing-instance intent.
        when (startupAction) {
            "new_tab" -> createNewTab(NEW_TAB_URL, requestedProfile = incomingProfile)
            "select" -> if (startupTabId > 0) tabs.firstOrNull { it.id == startupTabId }?.let { switchToTab(it.id) }
            "close" -> if (startupTabId > 0) tabs.firstOrNull { it.id == startupTabId }?.let { closeTab(it.id) }
            "open_group" -> openGroupById(intent?.getStringExtra("group_id").orEmpty())
            "close_group" -> closeGroupById(intent?.getStringExtra("group_id").orEmpty())
            "close_environment" -> closeEnvironment(intent?.getStringExtra("environment"))
        }
        if (incomingUrl != null && (incomingUrl.startsWith("http://") || incomingUrl.startsWith("https://"))) {
            createNewTab(incomingUrl, requestedProfile = incomingProfile)
        }
    }

    private fun showTabRetentionChooser() {
        val values = arrayOf(RETENTION_1_MONTH, RETENTION_3_MONTHS, RETENTION_1_YEAR, RETENTION_NEVER)
        val labels = arrayOf("1 month", "3 months", "1 year", "Off / Never")
        val current = prefs.getString(KEY_TAB_RETENTION, RETENTION_NEVER) ?: RETENTION_NEVER
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        content.addView(TextView(this).apply {
            text = "Automatically close normal tabs after they have been inactive for the selected period. Opening a tab resets its inactivity clock."
            setTextColor(PhormiUiColors.secondary(this@MainActivity))
            setPadding(0, 0, 0, 12)
        })
        val dialog = AlertDialog.Builder(this).setTitle("Tab retention").setView(content).create()
        labels.forEachIndexed { index, label ->
            val button = Button(this).apply {
                text = if (values[index] == current) "✓ " + label else label
                isAllCaps = false
                setOnClickListener {
                    prefs.edit().putString(KEY_TAB_RETENTION, values[index]).apply()
                    pruneExpiredTabs()
                    dialog.dismiss()
                    Toast.makeText(this@MainActivity, "Tab retention: " + label, Toast.LENGTH_SHORT).show()
                }
            }
            content.addView(button, LinearLayout.LayoutParams(-1, 52).apply { topMargin = 4; bottomMargin = 4 })
        }
        dialog.show()
    }

    private fun showPullToRefreshChooser() {
        val labels = arrayOf("Arrow refresh only", "Arrow + pull down to refresh")
        val current = if (PhormiBrowserPreferences.pullToRefresh(this)) 1 else 0
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Refresh gesture")
            .setMessage("The ↻ button and a two-finger hold (about one second) always work. " +
                "Pull-to-refresh is the optional extra below.")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                val enabled = which == 1
                prefs.edit().putBoolean(KEY_PULL_TO_REFRESH, enabled).apply()
                installPullToRefresh()
                updateHomeChromeVisibility()
                dialog.dismiss()
                Toast.makeText(this, if (enabled) "Pull-to-refresh enabled" else "Arrow refresh only", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /**
     * Data saver that states what it really does, and applies it.
     *
     * A mode change is not free: the cache, autoplay and image-block settings only take
     * effect in a fresh renderer, because Android cannot un-register a document-start
     * script. The page therefore reloads on the same URL, and the dialog says so before
     * the user picks instead of leaving them to notice a jump.
     */
    private fun showDataSaverChooser() {
        val current = dataSaverMode()
        val labels = PhormiDataSaver.modes.map { PhormiDataSaver.label(it) }.toTypedArray()
        val checked = PhormiDataSaver.modes.indexOf(current).coerceAtLeast(0)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        content.addView(TextView(this).apply {
            text = "Data saver works inside the browser only: cached copies, no media " +
                "autoplay, and an optional image block. It is not a compression proxy, so " +
                "there is no invented percentage. Switching mode reloads the current page, " +
                "because WebView can only apply cache and image rules to a new document."
            setTextColor(PhormiUiColors.secondary(this@MainActivity))
            setPadding(0, 0, 0, 8)
        })
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Data saver").setView(content).create()
        PhormiDataSaver.modes.forEachIndexed { index, mode ->
            val button = Button(this).apply {
                text = if (index == checked) "✓ " + labels[index] else labels[index]
                isAllCaps = false
                setOnClickListener {
                    setDataSaverMode(mode)
                    dialog.dismiss()
                }
            }
            content.addView(button, LinearLayout.LayoutParams(-1, 52).apply { topMargin = 4; bottomMargin = 4 })
        }
        dialog.show()
    }

    /**
     * Persist the mode, apply it to every live tab, and reload only when the new mode
     * actually changes what the renderer must do.
     */
    private fun setDataSaverMode(mode: String) {
        val previous = dataSaverMode()
        prefs.edit().putString(PhormiDataSaver.KEY_MODE, mode).apply()
        val reload = PhormiDataSaver.requiresReload(previous, mode)
        tabs.forEach { tab ->
            val view = tab.webView ?: return@forEach
            applyLiveWebSettings(view)
            // The start page has no document to re-render, and an in-flight navigation
            // should finish rather than be restarted by a settings change.
            if (reload && view.url.orEmpty().startsWith("http", true)) {
                runCatching { view.reload() }
            }
        }
        Toast.makeText(this, "Data saver: " + PhormiDataSaver.label(mode), Toast.LENGTH_SHORT).show()
    }

    private fun showAppearanceChooser() {
        val modes = arrayOf("System", "Light", "Dark")
        val current = prefs.getString(KEY_THEME_MODE, "System") ?: "System"
        val checked = modes.indexOf(current).coerceAtLeast(0)
        val daily = prefs.getBoolean(KEY_DAILY_ACCENT, false)
        val labels = modes.map { mode ->
            if (mode == current && daily) "$mode  • Daily accent" else mode
        }.toTypedArray()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Phormi appearance")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                prefs.edit().putString(KEY_THEME_MODE, modes[which]).apply()
                applyStartPageAppearance()
                applyBrowserChromeAppearance()
                dialog.dismiss()
            }
            .setPositiveButton(if (daily) "Turn daily accent off" else "Turn daily accent on") { _, _ ->
                prefs.edit().putBoolean(KEY_DAILY_ACCENT, !daily).apply()
                applyStartPageAppearance()
                applyBrowserChromeAppearance()
            }
            .setNeutralButton("Choose wallpaper") { _, _ -> chooseWallpaper() }
            .setNegativeButton("Clear wallpaper") { _, _ -> clearStartPageWallpaper() }
            .show()
    }

    private fun chooseWallpaper() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQ_WALLPAPER)
        } catch (_: Exception) {
            Toast.makeText(this, "No image picker is available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearStartPageWallpaper() {
        prefs.edit().remove(KEY_WALLPAPER_URI).apply()
        findViewById<View>(R.id.start_page_wallpaper_image)?.let {
            it.visibility = View.GONE
        }
        applyStartPageAppearance()
    }

    private fun dailyAccent(): Int {
        val accents = intArrayOf(
            PhormiUiColors.accent(this),
            PhormiUiColors.coralText(this),
            PhormiUiColors.success(this),
            PhormiUiColors.warning(this)
        )
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        return accents[(day - 1) % accents.size]
    }

    private fun applyStartPageAppearance() {
        val root = findViewById<View>(R.id.start_page_container) ?: return
        val wallpaper = findViewById<View>(R.id.start_page_wallpaper_image)
        val dark = when (prefs.getString(KEY_THEME_MODE, "System")) {
            "Dark" -> true
            "Light" -> false
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        val background = PhormiUiColors.background(this)
        val primary = PhormiUiColors.text(this)
        val secondary = PhormiUiColors.secondary(this)
        val accent = if (prefs.getBoolean(KEY_DAILY_ACCENT, false)) dailyAccent() else PhormiUiColors.accent(this)

        root.setBackgroundColor(background)
        findViewById<TextView>(R.id.start_page_title)?.setTextColor(primary)
        findViewById<TextView>(R.id.start_page_subtitle)?.setTextColor(secondary)
        findViewById<TextView>(R.id.start_page_quick_access)?.setTextColor(secondary)
        findViewById<TextView>(R.id.start_page_ai)?.setTextColor(primary)
        findViewById<TextView>(R.id.start_page_engine)?.setTextColor(secondary)
        findViewById<EditText>(R.id.start_page_search)?.setTextColor(primary)
        findViewById<EditText>(R.id.start_page_search)?.setHintTextColor(secondary)

        val surface = PhormiUiColors.surface(this)
        val surfaceSoft = PhormiUiColors.surfaceSoft(this)
        val outline = PhormiUiColors.border(this)
        styleSurface(findViewById(R.id.start_page_search_box), surface, outline, 28)
        styleSurface(findViewById(R.id.start_page_ai), surfaceSoft, outline, 22)
        listOf(R.id.start_page_action_tabs, R.id.start_page_action_bookmarks,
            R.id.start_page_action_downloads, R.id.start_page_action_ai).forEach { id ->
            styleSurface(findViewById(id), surfaceSoft, outline, 16)
            findViewById<TextView>(id)?.setTextColor(if (id == R.id.start_page_action_ai) accent else primary)
        }

        val uri = prefs.getString(KEY_WALLPAPER_URI, null)
        if (!uri.isNullOrBlank()) {
            try {
                val image = findViewById<android.widget.ImageView>(R.id.start_page_wallpaper_image)
                image.setImageURI(Uri.parse(uri))
                image.alpha = if (dark) 0.30f else 0.48f
                image.visibility = View.VISIBLE
            } catch (_: Exception) {
                prefs.edit().remove(KEY_WALLPAPER_URI).apply()
                wallpaper.visibility = View.GONE
            }
        } else {
            wallpaper.visibility = View.GONE
        }
    }

    private fun applyBrowserChromeAppearance() {
        val background = PhormiUiColors.background(this)
        val toolbar = PhormiUiColors.surface(this)
        val text = PhormiUiColors.text(this)
        val secondary = PhormiUiColors.secondary(this)
        findViewById<View>(R.id.main_root)?.setBackgroundColor(background)
        findViewById<View>(R.id.top_toolbar)?.setBackgroundColor(toolbar)
        findViewById<View>(R.id.tab_strip)?.setBackgroundColor(background)
        // The omnibox keeps its rounded field shape; only its fill follows the theme.
        (findViewById<View>(R.id.url_toolbar)?.background as? android.graphics.drawable.GradientDrawable)?.let { field ->
            field.setColor(PhormiUiColors.surfaceSoft(this))
            field.cornerRadius = 20 * resources.displayMetrics.density
        }
        findViewById<View>(R.id.bottom_toolbar)?.setBackgroundColor(toolbar)
        val accent = if (prefs.getBoolean(KEY_DAILY_ACCENT, false)) dailyAccent() else PhormiUiColors.accent(this)
        // Both download buttons, not just the bottom one: a colour the user chose has to reach
        // every icon it is meant to theme, whichever chrome layer is showing. The top one was
        // missing, so on the top toolbar it sat unthemed beside its own twins.
        listOf(R.id.btn_new_tab, R.id.btn_menu, R.id.btn_refresh,
            R.id.btn_back, R.id.btn_forward, R.id.btn_top_back, R.id.btn_top_forward,
            R.id.btn_top_ai, R.id.btn_bottom_ai, R.id.btn_top_downloads, R.id.btn_bottom_downloads)
            .forEach { id ->
            findViewById<TextView>(id)?.setTextColor(if (id == R.id.btn_new_tab || id == R.id.btn_bottom_ai || id == R.id.btn_top_ai)
                accent else text)
        }
        findViewById<TextView>(R.id.tab_count)?.setTextColor(accent)
        findViewById<EditText>(R.id.url_bar)?.apply {
            setTextColor(text)
            setHintTextColor(secondary)
        }
        updateSiteSecurityIndicator()
        updateRefreshButton()
    }

    private fun cssColor(color: Int): String = String.format(java.util.Locale.ROOT, "#%06X", 0xFFFFFF and color)

    private fun styleSurface(view: View?, fill: Int, stroke: Int, radiusDp: Int) {
        if (view == null) return
        val density = resources.displayMetrics.density
        val drawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(fill)
            setStroke((density).toInt().coerceAtLeast(1), stroke)
            cornerRadius = radiusDp * density
        }
        view.background = drawable
    }

    /**
     * Where a typed search goes, for the engine the user chose.
     *
     * The table lives in [PhormiSearchProviders] rather than here, because the omnibox is not
     * the only surface that turns a query into a page: a Ghost window does the same thing and
     * has no results renderer of its own. Two copies of one table is how a browser ends up
     * searching somewhere the user did not choose. Phormi Search is the exception - it renders
     * its own results page inside this browser - so it keeps its own destination.
     */
    private fun searchUrlForProvider(query: String): String {
        val provider = prefs.getString(KEY_SEARCH_PROVIDER, PhormiBrowserPreferences.DEFAULT_SEARCH_PROVIDER)
        if (provider == PHORMI_SEARCH) return SEARCH_URL + URLEncoder.encode(query, "UTF-8")
        return PhormiSearchProviders.browseUrl(provider.orEmpty(), query)
            ?: (SEARCH_URL + URLEncoder.encode(query, "UTF-8"))
    }

    private data class QuickSite(val name: String, val url: String, val tag: String, val removable: Boolean, val tabId: Int? = null)

    private fun loadQuickAccessRows() {
        val rows = findViewById<LinearLayout>(R.id.quick_access_rows) ?: return
        rows.removeAllViews()

        // Quick Access is intentionally user-controlled. Do not inject Favorites,
        // Most Visited, browsing history, or a fixed list of websites here.
        // Entries come only from the user's saved/pinned shortcuts plus the Add action.
        val personal = mutableListOf<QuickSite>()
        val custom = runCatching {
            JSONArray(prefs.getString(KEY_CUSTOM_SHORTCUTS, "[]") ?: "[]")
        }.getOrElse { JSONArray() }

        for (i in custom.length() - 1 downTo 0) {
            val item = custom.optJSONObject(i) ?: continue
            val name = item.optString("name").trim()
            val url = item.optString("url").trim()
            if (name.isNotBlank() && url.isNotBlank() &&
                personal.none { it.url.equals(url, ignoreCase = true) }) {
                personal += QuickSite(name, url, "⌂", true)
            }
        }

        val all = personal.take(18) + QuickSite("Add", "", "+", false)
        val columns = PhormiBrowserChrome.quickAccessColumns(resources.displayMetrics.widthPixels)

        all.chunked(columns).forEach { batch ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    60.dp()
                )
            }
            batch.forEach { site ->
                row.addView(
                    makeQuickSiteView(site),
                    LinearLayout.LayoutParams(0, 56.dp(), 1f).apply {
                        leftMargin = 2.dp()
                        rightMargin = 2.dp()
                    }
                )
            }
            repeat(columns - batch.size) {
                row.addView(Space(this), LinearLayout.LayoutParams(0, 56.dp(), 1f))
            }
            rows.addView(row)
        }
    }

    private fun makeQuickSiteView(site: QuickSite): TextView {
        val surfaceSoft = PhormiUiColors.surfaceSoft(this)
        val outline = PhormiUiColors.border(this)
        return TextView(this).apply {
            gravity = android.view.Gravity.CENTER
            text = if (site.tag.isNotBlank()) site.tag + "\n" + site.name.take(9) else site.name.take(9)
            setTextColor(if (site.tag == "+") PhormiUiColors.accent(this@MainActivity) else PhormiUiColors.text(this@MainActivity))
            textSize = 8.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setBackgroundResource(R.drawable.bg_shortcut)
            isClickable = true
            isFocusable = true
            contentDescription = if (site.tag == "+") "Add a website shortcut" else "Open ${site.name}"
            setOnClickListener {
                if (site.url.isBlank()) showAddShortcutDialog()
                else if (site.tabId != null && tabs.any { it.id == site.tabId }) switchToTab(site.tabId)
                else openShortcut(site.url)
            }
            if (site.removable) setOnLongClickListener { confirmQuickSiteRemoval(site); true }
            if (site.url.isNotBlank()) loadFaviconInto(this, site.url)
            styleSurface(this, surfaceSoft, outline, 28)
        }
    }

    private fun confirmQuickSiteRemoval(site: QuickSite) {
        AlertDialog.Builder(this).setTitle("Remove from Quick access?").setMessage(site.name)
            .setNegativeButton("Cancel", null).setPositiveButton("Remove") { _, _ ->
                when (site.tag) {
                    "◇" -> PhormiQuickAccessState.hideFavorite(this, site.url)
                    "•" -> HistoryActivity.removeUrl(this, site.url)
                    else -> {
                        val list = runCatching { JSONArray(prefs.getString(KEY_CUSTOM_SHORTCUTS, "[]") ?: "[]") }.getOrElse { JSONArray() }
                        val kept = JSONArray()
                        for (i in 0 until list.length()) { val item = list.optJSONObject(i) ?: continue; if (item.optString("url") != site.url) kept.put(item) }
                        prefs.edit().putString(KEY_CUSTOM_SHORTCUTS, kept.toString()).apply()
                    }
                }
                loadQuickAccessRows()
            }.show()
    }


    private fun showAddShortcutDialog() {
        val nameInput = EditText(this).apply {
            hint = "Name"
            setSingleLine()
        }
        val urlInput = EditText(this).apply {
            hint = "https://example.com"
            setSingleLine()
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(nameInput)
            addView(urlInput)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Add shortcut")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = nameInput.text.toString().trim()
                var url = urlInput.text.toString().trim()
                if (name.isBlank() || url.isBlank()) return@setPositiveButton
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    url = "https://$url"
                }
                val list = runCatching {
                    JSONArray(prefs.getString(KEY_CUSTOM_SHORTCUTS, "[]") ?: "[]")
                }.getOrElse { JSONArray() }
                val kept = JSONArray()
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    if (!item.optString("url").trim().equals(url, ignoreCase = true)) kept.put(item)
                }
                // Store the newest shortcut last; the renderer intentionally reads custom
                // shortcuts newest-first so this one appears immediately.
                kept.put(JSONObject().put("name", name).put("url", url))
                prefs.edit().putString(KEY_CUSTOM_SHORTCUTS, kept.toString()).apply()
                loadQuickAccessRows()
            }
            .show()
    }

    private fun loadPersonalQuickAccess() = loadQuickAccessRows()

    private fun loadFaviconInto(view: TextView, url: String) {
        Thread {
            try {
                val host = URL(url).host
                // Fetch the icon only from the site itself. Sending every shortcut host
                // to Google's s2 favicon service leaked browsing interests to a third
                // party; there is no reason a browser needs a favicon proxy.
                val candidates = listOf("https://$host/favicon.ico")
                var bitmap: Bitmap? = null
                for (iconUrl in candidates) {
                    try {
                        val connection = (URL(iconUrl).openConnection() as HttpURLConnection).apply { connectTimeout = 3500; readTimeout = 3500; useCaches = true }
                        bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                        connection.disconnect()
                        if (bitmap != null) break
                    } catch (_: Exception) { }
                }
                if (bitmap != null) runOnUiThread {
                    val drawable = BitmapDrawable(resources, bitmap)
                    val size = 20.dp(); drawable.setBounds(0, 0, size, size)
                    view.setCompoundDrawables(null, drawable, null, null)
                    view.compoundDrawablePadding = 1.dp()
                }
            } catch (_: Exception) { }
        }.start()
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun showSearchProviderChooser() {
        val options = arrayOf(
            PHORMI_SEARCH,
            "Google",
            "Bing",
            "DuckDuckGo",
            "Brave",
            "Yahoo",
            "Ecosia",
            "Mojeek",
            "Startpage",
            "Qwant",
            "Yandex",
            "Swisscows",
            "YouTube"
        )
        val current = prefs.getString(KEY_SEARCH_PROVIDER, "Google") ?: "Google"
        val checked = options.indexOf(current).coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Search")
            .setSingleChoiceItems(options, checked) { dialog, which ->
                prefs.edit().putString(KEY_SEARCH_PROVIDER, options[which]).apply()
                findViewById<TextView>(R.id.start_page_engine).text = options[which] + "  ▾"
                dialog.dismiss()
            }
            .show()
    }

    private fun runUnifiedSearch(query: String) {
        if (!prefs.getBoolean("multi_engine_consent_v1", false)) {
            AlertDialog.Builder(this).setTitle("Use multi-engine search?")
                .setMessage("Phormi Search sends your query to ${PhormiSearchProviders.all.size} providers, including Google, Bing and DuckDuckGo. This uses more data and providers may block automated results. You can change engines from the home search selector.")
                .setNegativeButton("Use Google") { _, _ ->
                    prefs.edit().putString(KEY_SEARCH_PROVIDER, "Google").apply()
                    findViewById<TextView>(R.id.start_page_engine).text = "Google  ▾"
                    urlBar.setText(query); navigateFromUrlBar()
                }
                .setPositiveButton("Use Phormi Search") { _, _ -> prefs.edit().putBoolean("multi_engine_consent_v1", true).apply(); runUnifiedSearch(query) }.show()
            return
        }
        if (activeWebView() == null) createNewTab(NEW_TAB_URL)
        val tab = tabs.firstOrNull { it.id == activeTabId } ?: return
        resumeDeferredTab(tab)
        val webView = tab.webView ?: return
        tab.searchQuery = query
        val generation = unifiedSearchGeneration.incrementAndGet()
        // Each tab owns its own search and results. Starting another search in a new tab
        // must not cancel the first tab's work or overwrite its address bar.
        synchronized(unifiedSearchLock) {
            unifiedSearchFutures.remove(tab.id)?.forEach { it.cancel(true) }
            unifiedSearchGenerations[tab.id] = generation
        }
        startPageContainer.visibility = View.GONE
        startPageContainer.isClickable = false
        webView.visibility = View.VISIBLE
        webView.isClickable = true
        urlBar.setText(query)
        hideKeyboard()
        urlBar.clearFocus()

        val providers = PhormiSearchProviders.all

        val searchUrl = PhormiSearchHistory.searchUrl(query)
        val loadingHtml = unifiedSearchHtml(query, emptyList(), true, 0, providers.size)
        tab.searchDocuments.put(searchUrl, loadingHtml)
        tab.lastSearchHtml = loadingHtml
        recordTabNavigation(tab, searchUrl)
        updateHomeChromeVisibility()
        saveTabsImmediate(false)
        // A real local history URL lets Back/Forward restore this exact search entry.
        // The document itself is served from the per-tab cache by shouldInterceptRequest;
        // phormi.local is never resolved on the network.
        if (webView.url == searchUrl) webView.reload() else webView.loadUrl(searchUrl)

        val remaining = AtomicInteger(providers.size)
        val all = java.util.Collections.synchronizedList(mutableListOf<PhormiSearchResult>())
        val successfulEngines = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val finishedEngines = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        // The old code reloaded the whole document after every provider finished (up to
        // 11 times), resetting scroll position and in-page state each time. Render one
        // interim result set as soon as anything arrives, then once at the end.
        val renderedInterim = java.util.concurrent.atomic.AtomicBoolean(false)

        providers.forEach { provider ->
            val future = unifiedSearchExecutor.submit {
                val results = fetchProviderResults(provider, query)
                synchronized(unifiedSearchLock) {
                    all.addAll(results)
                    finishedEngines.add(provider.name)
                    if (results.isNotEmpty()) successfulEngines.add(provider.name)
                }
                val done = providers.size - remaining.decrementAndGet()
                val snapshot = synchronized(unifiedSearchLock) { all.toList() }
                val successfulSnapshot = synchronized(unifiedSearchLock) { successfulEngines.toList() }
                val finishedSnapshot = synchronized(unifiedSearchLock) { finishedEngines.toList() }
                val mergedSnapshot = mergePhormiSearchResults(snapshot, query)
                runOnUiThread {
                    if (unifiedSearchGenerations[tab.id] != generation || tabs.none { it.webView === webView } || tab.searchQuery != query) return@runOnUiThread
                    val finalPass = done == providers.size
                    val firstResults = mergedSnapshot.isNotEmpty() && renderedInterim.compareAndSet(false, true)
                    if (!finalPass && !firstResults) return@runOnUiThread
                    val html = unifiedSearchHtml(
                        query, mergedSnapshot, !finalPass, done, providers.size,
                        successfulSnapshot, finishedSnapshot
                    )
                    tab.searchDocuments.put(searchUrl, html)
                    tab.lastSearchHtml = html
                    // Reload the same history entry instead of pushing a new one for
                    // every interim/final render. If the reader already opened a result,
                    // keep the cache warm for Back without stealing the current page.
                    if (webView.url == searchUrl && tab.searchQuery == query) webView.reload()
                    if (finalPass && mergedSnapshot.isNotEmpty() && aiController.isActive()) {
                        lifecycleScope.launch {
                            val evidence = mergedSnapshot.take(12).joinToString("\n") {
                                "${it.title}\n${it.url}\n${it.snippet}\nSources: ${it.source}"
                            }
                            val answer = aiController.synthesizeSearchAnswer(query, evidence)
                            if (unifiedSearchGenerations[tab.id] != generation || tabs.none { it.webView === webView } || tab.searchQuery != query) return@launch
                            if (answer != null) {
                                val aiHtml = unifiedSearchHtml(query, mergedSnapshot, false, providers.size, providers.size, successfulSnapshot, finishedSnapshot, answer)
                                tab.searchDocuments.put(searchUrl, aiHtml)
                                tab.lastSearchHtml = aiHtml
                                webView.evaluateJavascript("""
                                    (function(){var section=document.getElementById('ai-answer');var text=document.getElementById('ai-answer-text');if(section&&text){text.textContent=${JSONObject.quote(answer)};section.hidden=false;}})();
                                """.trimIndent(), null)
                            }
                        }
                    }
                }
            }
            synchronized(unifiedSearchLock) { unifiedSearchFutures.getOrPut(tab.id) { mutableListOf() }.add(future) }
        }
    }

    private fun fetchProviderResults(provider: PhormiSearchProvider, query: String): List<PhormiSearchResult> {
        return try {
            val connection = (URL(provider.fetchUrl(query)).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "en-US,en;q=0.8")
            }
            connection.connect()
            if (Thread.currentThread().isInterrupted) {
                connection.disconnect()
                return emptyList()
            }
            if (connection.responseCode !in 200..399) {
                connection.disconnect()
                return emptyList()
            }
            // Keep a provider from consuming excessive memory if an endpoint returns a
            // very large page. Search result pages do not need the whole document.
            val html = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(8192)
                val out = StringBuilder()
                while (out.length < 2_000_000) {
                    if (Thread.currentThread().isInterrupted) return@use out.toString()
                    val count = reader.read(buffer)
                    if (count < 0) break
                    out.append(buffer, 0, count)
                }
                out.toString()
            }
            connection.disconnect()
            if (html.isBlank()) return emptyList()
            parseSearchHtml(provider.name, html).take(8)
        } catch (_: Exception) {
            // Every engine is queried independently and continuously. A failed response contributes no results,
            // but it does not cancel or replace the other engines. Phormi still waits for every engine task to finish.
            emptyList()
        }
    }

    private fun parseSearchHtml(source: String, html: String): List<PhormiSearchResult> {
        return when (source) {
            "DuckDuckGo" -> parseDuckDuckGo(html, source)
            "Bing" -> parseBing(html, source)
            "Brave" -> parseBrave(html, source)
            "Yahoo" -> parseYahoo(html, source)
            "Ecosia" -> parseGenericSearch(html, source)
            "Mojeek" -> parseGenericSearch(html, source)
            "Startpage" -> parseGenericSearch(html, source)
            "Qwant" -> parseGenericSearch(html, source)
            "Yandex" -> parseGenericSearch(html, source)
            "Swisscows" -> parseGenericSearch(html, source)
            "Google" -> parseGoogle(html, source)
            else -> parseGenericSearch(html, source)
        }
    }

    private fun parseDuckDuckGo(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val pattern = Regex("""(?is)<a[^>]+class=["']result__a["'][^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""")
        val snippetPattern = Regex("""(?is)<(?:a|div|p)[^>]+class=["'][^"']*result__snippet[^"']*["'][^>]*>(.*?)</(?:a|div|p)>""")
        pattern.findAll(html).take(12).forEachIndexed { index, match ->
            val url = normalizeSearchUrl(match.groupValues[1])
            val title = cleanHtmlText(match.groupValues[2])
            if (isUsableSearchResult(url, title, source, results)) {
                val tail = html.substring(match.range.last + 1, (match.range.last + 1800).coerceAtMost(html.length))
                val snippet = PhormiSearchText.cleanSnippet(
                    cleanHtmlText(snippetPattern.find(tail)?.groupValues?.get(1).orEmpty()), title
                )
                results += PhormiSearchResult(title, url, snippet, source, index)
            }
        }
        return results
    }

    private fun parseBing(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val blockPattern = Regex("""(?is)<li[^>]+class=["'][^"']*b_algo[^"']*["'][^>]*>(.*?)</li>""")
        val titlePattern = Regex("""(?is)<h2[^>]*>\s*<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""")
        blockPattern.findAll(html).take(12).forEachIndexed { index, block ->
            val m = titlePattern.find(block.groupValues[1]) ?: return@forEachIndexed
            val url = normalizeSearchUrl(m.groupValues[1])
            val title = cleanHtmlText(m.groupValues[2])
            val snippet = PhormiSearchText.cleanSnippet(
                cleanHtmlText(Regex("""(?is)<p[^>]*>(.*?)</p>""").find(block.groupValues[1])?.groupValues?.get(1).orEmpty()),
                title
            )
            if (isUsableSearchResult(url, title, source, results)) results += PhormiSearchResult(title, url, snippet, source, index)
        }
        return results
    }

    private fun parseBrave(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val pattern = Regex("""(?is)<a[^>]+href=["']([^"']+)["'][^>]*class=["'][^"']*(?:result-header|snippet-title)[^"']*["'][^>]*>(.*?)</a>""")
        val snippetPattern = Regex("""(?is)<(?:div|p|span)[^>]+class=["'][^"']*(?:snippet-description|snippet-content)[^"']*["'][^>]*>(.*?)</(?:div|p|span)>""")
        pattern.findAll(html).take(12).forEachIndexed { index, match ->
            val url = normalizeSearchUrl(match.groupValues[1])
            val title = cleanHtmlText(match.groupValues[2])
            if (isUsableSearchResult(url, title, source, results)) {
                val tail = html.substring(match.range.last + 1, (match.range.last + 2200).coerceAtMost(html.length))
                val snippet = PhormiSearchText.cleanSnippet(
                    cleanHtmlText(snippetPattern.find(tail)?.groupValues?.get(1).orEmpty()), title
                )
                results += PhormiSearchResult(title, url, snippet, source, index)
            }
        }
        return results.ifEmpty { parseGenericSearch(html, source) }
    }

    private fun parseYahoo(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val pattern = Regex("""(?is)<h3[^>]*>\s*<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""")
        val snippetPattern = Regex("""(?is)<(?:div|p|span)[^>]+class=["'][^"']*(?:compText|c-line-clamp)[^"']*["'][^>]*>(.*?)</(?:div|p|span)>""")
        pattern.findAll(html).take(12).forEachIndexed { index, match ->
            val url = normalizeSearchUrl(match.groupValues[1])
            val title = cleanHtmlText(match.groupValues[2])
            if (isUsableSearchResult(url, title, source, results)) {
                val tail = html.substring(match.range.last + 1, (match.range.last + 2200).coerceAtMost(html.length))
                val snippet = PhormiSearchText.cleanSnippet(
                    cleanHtmlText(snippetPattern.find(tail)?.groupValues?.get(1).orEmpty()), title
                )
                results += PhormiSearchResult(title, url, snippet, source, index)
            }
        }
        return results.ifEmpty { parseGenericSearch(html, source) }
    }

    private fun parseGoogle(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val pattern = Regex("""(?is)<a[^>]+href=["'](/url\?q=[^"']+|https?://[^"']+)["'][^>]*>(.*?)</a>""")
        pattern.findAll(html).take(30).forEach { match ->
            val url = normalizeSearchUrl(match.groupValues[1])
            val title = cleanHtmlText(match.groupValues[2])
            if (isUsableSearchResult(url, title, source, results)) {
                val snippet = extractNearbySnippet(html, match.range.last + 1, title)
                results += PhormiSearchResult(title, url, snippet, source, results.size)
            }
        }
        return results
    }

    private fun parseGenericSearch(html: String, source: String): List<PhormiSearchResult> {
        val results = mutableListOf<PhormiSearchResult>()
        val anchorRegex = Regex("""(?is)<a\b[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""")
        for (match in anchorRegex.findAll(html)) {
            if (results.size >= 12) break
            val rawUrl = Html.fromHtml(match.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString().trim()
            val title = cleanHtmlText(match.groupValues[2])
            val url = normalizeSearchUrl(rawUrl)
            if (isUsableSearchResult(url, title, source, results)) {
                val snippet = extractNearbySnippet(html, match.range.last + 1, title)
                results += PhormiSearchResult(title, url, snippet, source, results.size)
            }
        }
        return results
    }

    private fun isUsableSearchResult(
        url: String,
        title: String,
        source: String,
        existing: List<PhormiSearchResult>
    ): Boolean {
        val safeUrl = PhormiSearchUrls.webUrlOrNull(url) ?: return false
        if (PhormiSearchText.isNavigationTitle(title)) return false
        if (PhormiSearchUrls.isProviderNavigation(safeUrl)) return false
        if (existing.any { PhormiSearchUrls.canonical(it.url) == PhormiSearchUrls.canonical(safeUrl) }) return false
        return true
    }

    private fun canonicalUrl(raw: String): String = PhormiSearchUrls.canonical(raw)

    private fun cleanHtmlText(value: String): String =
        PhormiSearchText.collapseWhitespace(Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString())

    private fun normalizeSearchUrl(raw: String): String {
        var value = Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim()
        if (value.startsWith("//")) value = "https:$value"
        if (value.startsWith("/url?")) {
            val target = value.substringAfter("q=", "").substringBefore('&')
            if (target.isNotBlank()) value = try { java.net.URLDecoder.decode(target, "UTF-8") } catch (_: Exception) { value }
        }
        if (value.contains("uddg=")) {
            val part = value.substringAfter("uddg=").substringBefore('&')
            value = try { java.net.URLDecoder.decode(part, "UTF-8") } catch (_: Exception) { value }
        }
        return value.substringBefore('#')
    }

    /** Extract a short description after a result anchor without swallowing the next result. */
    private fun extractNearbySnippet(html: String, position: Int, title: String): String {
        if (position >= html.length) return ""
        val end = (position + 1400).coerceAtMost(html.length)
        var tail = html.substring(position, end)
        val nextResult = Regex("""(?is)<(?:a\b[^>]+href|h[1-3]\b)""").find(tail)
        if (nextResult != null && nextResult.range.first > 0) tail = tail.substring(0, nextResult.range.first)
        tail = tail.replace(Regex("""(?is)<(script|style|noscript|template|svg)\b[^>]*>.*?</\1>"""), " ")
        return PhormiSearchText.cleanSnippet(cleanHtmlText(tail), title)
    }

    private fun mergePhormiSearchResults(raw: List<PhormiSearchResult>, query: String): List<PhormiSearchResult> =
        PhormiSearchRanking.merge(raw, query)

    private val searchAssets by lazy {
        PhormiSearchAssets(
            template = assets.open("search/results.html").bufferedReader(Charsets.UTF_8).use { it.readText() },
            css = assets.open("search/results.css").bufferedReader(Charsets.UTF_8).use { it.readText() },
            script = assets.open("search/results.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        )
    }

    private fun searchPalette(): PhormiSearchPalette = PhormiSearchPalette(
        background = cssColor(PhormiUiColors.background(this)),
        surface = cssColor(PhormiUiColors.surface(this)),
        surfaceSoft = cssColor(PhormiUiColors.surfaceSoft(this)),
        text = cssColor(PhormiUiColors.text(this)),
        secondary = cssColor(PhormiUiColors.secondary(this)),
        accent = cssColor(PhormiUiColors.accent(this)),
        accentSoft = cssColor(PhormiUiColors.accentSoft(this)),
        onAccent = cssColor(PhormiUiColors.onAccent(this)),
        coral = cssColor(PhormiUiColors.coral(this)),
        border = cssColor(PhormiUiColors.border(this))
    )

    private fun unifiedSearchHtml(
        query: String,
        results: List<PhormiSearchResult>,
        loading: Boolean,
        completed: Int,
        total: Int,
        successfulEngines: List<String> = emptyList(),
        finishedEngines: List<String> = emptyList(),
        aiAnswer: String? = null
    ): String = PhormiSearchRenderer.render(
        PhormiSearchRenderState(
            query = query,
            results = results,
            loading = loading,
            completed = completed,
            total = total,
            successfulEngines = successfulEngines,
            finishedEngines = finishedEngines,
            aiAnswer = aiAnswer
        ),
        searchPalette(),
        searchAssets
    )

    private fun openShortcut(url: String) {
        createNewTab(url)
    }

    private fun navigateFromStartPage() {
        val raw = startPageSearch.text?.toString()?.trim().orEmpty()
        if (raw.isBlank()) return
        urlBar.setText(raw)
        navigateFromUrlBar()
    }

    /** Keep the browser chrome to one horizontal layer. Phones use the tab overview button;
     * wide screens may expose the compact tab strip inside that same layer. */
    private fun updateResponsiveChrome() {
        val tabStrip = findViewById<View>(R.id.tab_strip) ?: return
        val wide = resources.configuration.screenWidthDp >= 900
        val chromeVisible = customView == null && !isInPictureInPictureMode && !splitChromeLocked
        tabStrip.visibility = if (wide && chromeVisible) View.VISIBLE else View.GONE
    }

    private fun showStartPage() {
        tabs.firstOrNull { it.id == activeTabId }?.let { tab ->
            tab.searchQuery = null
            tab.lastSearchHtml = null
            tab.lastKnownUrl = NEW_TAB_URL
            tab.networkErrorUrl = null
            tab.deferredUrl = null
            tab.resumingUrl = null
            tab.savedState = null
            tab.title = getString(R.string.new_tab)
            refreshTabIdentity(tab)
        }
        if (splitMode) setSplitMode(false)
        activeWebView()?.loadUrl(NEW_TAB_URL)
        startPageContainer.visibility = View.VISIBLE
        activeWebView()?.visibility = View.GONE
        urlBar.setText("")
        startPageSearch.clearFocus()
        hideKeyboard()
        updateHomeChromeVisibility()
        updateRefreshButton()
        syncOmnibox()
        loadQuickAccessRows()
        saveTabsImmediate(false)
    }

    private fun currentChromeState(): PhormiBrowserChrome.State {
        val onHome = startPageContainer.visibility == View.VISIBLE && !splitMode
        val wide = resources.configuration.screenWidthDp >= 900
        val fullscreen = customView != null || isInPictureInPictureMode
        // Download history can be large and this runs on every chrome update, so it is
        // measured once per short interval instead of on each keystroke/animation tick.
        val now = System.currentTimeMillis()
        if (now - cachedDownloadCountAt > 2_000L) {
            cachedDownloadCount = if (::prefs.isInitialized) runCatching {
                PhormiDownloadEngine.items(this).count {
                    it.state == PhormiDownloadEngine.State.RUNNING || it.state == PhormiDownloadEngine.State.QUEUED
                }
            }.getOrDefault(0) else 0
            cachedDownloadCountAt = now
        }
        val activeDownloads = cachedDownloadCount
        // A blank active tab (or every tab cleared) is the "empty chrome" state: the
        // refresh control reads as empty and the address field truly is empty.
        val activeUrl = tabs.firstOrNull { it.id == activeTabId }?.currentUrl ?: activeWebView()?.url
        val activeGroup = groupSnapshot.labelByTab[activeTabId]
        return PhormiBrowserChrome.State(
            onHome = onHome,
            wide = wide,
            blankPage = PhormiBrowserChrome.isBlankUrl(activeUrl),
            bottomEnabled = PhormiBrowserPreferences.showBottomToolbar(this),
            fullscreen = fullscreen,
            splitLocked = splitChromeLocked,
            activeDownloads = activeDownloads,
            environment = activeEnvironmentName(),
            environmentSupported = isMultiProfileSupported(),
            group = activeGroup?.name,
            groupMembers = liveGroupMembers(activeGroup)
        )
    }

    private fun updateHomeChromeVisibility() {
        val state = currentChromeState()
        val visibility = PhormiBrowserChrome.resolve(state)
        findViewById<View>(R.id.home_toolbar_spacer)?.visibility =
            if (state.onHome && visibility.top && visibility.newTab) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_new_tab)?.visibility = if (visibility.newTab) View.VISIBLE else View.GONE
        findViewById<View>(R.id.top_toolbar)?.visibility = if (visibility.top) View.VISIBLE else View.GONE
        findViewById<View>(R.id.url_toolbar)?.visibility = if (visibility.url) View.VISIBLE else View.GONE
        // Home is a row in the ⋮ menu (Chrome keeps it inside the overflow on phones);
        // no inline button means the address field gets the whole row width.
        findViewById<View>(R.id.btn_refresh)?.visibility = if (visibility.refresh) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_refresh)?.isEnabled = visibility.stop
        findViewById<View>(R.id.btn_favorite)?.visibility = if (visibility.favorite) View.VISIBLE else View.GONE
        findViewById<View>(R.id.bottom_toolbar)?.visibility = if (visibility.bottom) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tab_strip)?.visibility = if (visibility.tabStrip) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_top_ai)?.visibility = if (visibility.topAi) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_top_back)?.visibility = if (visibility.topBack) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_top_forward)?.visibility = if (visibility.topForward) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_top_downloads)?.visibility = if (visibility.topDownloads) View.VISIBLE else View.GONE
        updateDownloadBadge()
        updateEnvironmentBadge(visibility)
        updateGroupBadge(visibility)
        findViewById<View>(R.id.identity_row)?.visibility = if (visibility.identityRow) View.VISIBLE else View.GONE
        // `visibility.stop` is true exactly when there is a real page to reload:
        // pulling is pointless on the start page and while a load is already running.
        swipeRefresh?.isEnabled = !state.onHome && visibility.stop
        updateRefreshButton()
        syncOmnibox()
    }

    private fun updateStartPageVisibility() {
        val url = tabs.firstOrNull { it.id == activeTabId }?.currentUrl ?: activeWebView()?.url
        if (tabs.firstOrNull { it.id == activeTabId }?.searchQuery != null) {
            startPageContainer.visibility = View.GONE
            startPageContainer.isClickable = false
            activeWebView()?.visibility = View.VISIBLE
            activeWebView()?.isClickable = true
        } else if (url.isNullOrBlank() || url == NEW_TAB_URL) {
            startPageContainer.visibility = View.VISIBLE
            startPageContainer.isClickable = true
            activeWebView()?.visibility = View.GONE
        } else {
            startPageContainer.visibility = View.GONE
            startPageContainer.isClickable = false
            activeWebView()?.visibility = View.VISIBLE
            activeWebView()?.isClickable = true
        }
        updateHomeChromeVisibility()
    }

    private fun refreshActivePage() {
        val tab = tabs.firstOrNull { it.id == activeTabId }
        val page = activeWebView()
        // A stored query is only refreshable as a search when the tab is actually on
        // that search page. Otherwise a leftover query would replace a real website
        // with search results, which is the same class of bug as a stale address.
        val onSearchPage = page?.url?.let { PhormiSearchHistory.isSearchUrl(it) } == true
        val query = tab?.searchQuery?.takeIf { onSearchPage }
        if (tab?.networkErrorUrl != null && page != null) {
            // Reloading the local error document just redraws the error. Retry the site.
            navigateTopLevel(page, tab.networkErrorUrl!!)
        } else if (query != null) {
            // Reloading the cached result document keeps the user's scroll position
            // and avoids firing the whole provider fan-out again for a simple refresh.
            // The in-page "Refresh results" link explicitly requests new network data.
            val cached = tab.lastSearchHtml
            if (cached != null && page != null) {
                val searchUrl = PhormiSearchHistory.searchUrl(query)
                tab.searchDocuments.put(searchUrl, cached)
                if (page.url == searchUrl) page.reload() else page.loadUrl(searchUrl)
            } else runUnifiedSearch(query)
        } else {
            if (page == null || PhormiBrowserChrome.isBlankUrl(page.url ?: tab?.currentUrl)) {
                // Chrome's refresh is a no-op on a blank tab: no spinner, no stray reload.
                swipeRefresh?.isRefreshing = false
                updateRefreshButton()
            } else reloadBypassingCache(page)
        }
        syncOmnibox()
    }

    /**
     * Reload with a fresh copy, then put the data-saver cache preference back.
     *
     * Under Standard/Text only the cache mode is LOAD_CACHE_ELSE_NETWORK, which will
     * happily re-serve an expired page. A user who taps ↻ is asking to replace that
     * copy, so the reload runs with LOAD_DEFAULT and the saving setting is restored on
     * the next page start, leaving the preference untouched on disk.
     */
    private fun reloadBypassingCache(page: WebView) {
        applyDataSaverTo(page, userAskedForFreshCopy = true)
        page.reload()
        // Restoring before the new document commits would defeat the bypass, so it
        // happens on the next page-start instead of immediately.
        pendingCacheRestoreFor = java.lang.ref.WeakReference(page)
    }

    /**
     * Refresh is always visible. It reads as Stop while the active page loads and as
     * a reload arrow otherwise; on a blank tab it is empty chrome and inert.
     */
    private fun updateRefreshButton() {
        val button = findViewById<TextView>(R.id.btn_refresh) ?: return
        val state = currentChromeState()
        val visibility = PhormiBrowserChrome.resolve(state)
        val loading = visibility.stop && (activeWebView()?.progress ?: 100) in 1..99
        button.text = when {
            state.blankPage || !visibility.stop -> ""
            loading -> "×"
            else -> "↻"
        }
        button.contentDescription = when {
            state.blankPage -> "Nothing to refresh on a blank tab"
            !visibility.stop -> "Refresh page"
            loading -> "Stop loading"
            else -> "Refresh page"
        }
    }

    /**
     * The address field always mirrors the active tab. Clearing every tab resets it,
     * and a tab whose page has not committed keeps the address the user asked for
     * instead of silently showing an old website.
     */
    private fun syncOmnibox() {
        if (!::urlBar.isInitialized || urlBar.hasFocus()) return
        val tab = tabs.firstOrNull { it.id == activeTabId }
        val desired = PhormiBrowserChrome.addressText(tab?.currentUrl ?: activeWebView()?.url, tab?.searchQuery)
        if (urlBar.text?.toString().orEmpty() != desired) urlBar.setText(desired)
        updateSiteSecurityIndicator()
    }

    /**
     * Builds the pull-to-refresh gesture only when it is enabled. The default browser
     * has no SwipeRefreshLayout at all, so swiping up/down while reading a long page
     * scrolls the page and never reloads it.
     */
    private fun installPullToRefresh() {
        val host = findViewById<FrameLayout>(R.id.swipe_refresh_host) ?: return
        val wanted = PhormiBrowserPreferences.pullToRefresh(this)
        if (!wanted) {
            swipeRefresh?.let { existing ->
                (existing.parent as? android.view.ViewGroup)?.removeView(existing)
                if (webViewContainer.parent !== host) {
                    (webViewContainer.parent as? android.view.ViewGroup)?.removeView(webViewContainer)
                    host.addView(webViewContainer, FrameLayout.LayoutParams(-1, -1))
                }
            }
            swipeRefresh = null
            return
        }
        if (swipeRefresh != null) return
        val layout = SwipeRefreshLayout(this).apply {
            setOnRefreshListener { refreshActivePage() }
            setDistanceToTriggerSync(160.dp())
            // A pull may only refresh when the active page is already at its very top.
            // An up/down scroll inside a page therefore can never become a reload.
            setOnChildScrollUpCallback { _, _ -> activeWebView()?.canScrollVertically(-1) != false }
        }
        (webViewContainer.parent as? android.view.ViewGroup)?.removeView(webViewContainer)
        layout.addView(webViewContainer, FrameLayout.LayoutParams(-1, -1))
        host.addView(layout, FrameLayout.LayoutParams(-1, -1))
        swipeRefresh = layout
        applyRefreshGestureLook()
    }

    /** The pull indicator uses the theme accent, matching the rest of the chrome. */
    private fun applyRefreshGestureLook() {
        val accent = if (prefs.getBoolean(KEY_DAILY_ACCENT, false)) dailyAccent() else PhormiUiColors.accent(this)
        val surface = PhormiUiColors.surface(this)
        swipeRefresh?.setColorSchemeColors(accent)
        swipeRefresh?.setProgressBackgroundColorSchemeColor(surface)
    }

    private fun updateTabCount() {
        tabCountView.text = tabs.size.toString()
    }

    private fun saveCurrentPageAsPdf() {
        val page = activeWebView()
        if (page == null || startPageContainer.visibility == View.VISIBLE || page.url.isNullOrBlank()) {
            explainNoPage(MenuActivity.ACTION_SAVE_PDF)
            return
        }
        // Android's native print UI offers Save as PDF without copying the page or
        // granting Phormi storage access. The active tab remains where it is.
        val title = page.title.orEmpty().ifBlank { "Phormi page" }.take(60)
        runCatching {
            val printManager = getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
            val adapter = page.createPrintDocumentAdapter(title)
            printManager.print(title, adapter, android.print.PrintAttributes.Builder().build())
        }.onFailure {
            Toast.makeText(this, "PDF export is unavailable on this device", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateDownloadBadge() {
        if (!::prefs.isInitialized) return
        val active = PhormiDownloadEngine.items(this).filter {
            it.state == PhormiDownloadEngine.State.RUNNING || it.state == PhormiDownloadEngine.State.QUEUED
        }
        val count = active.size
        findViewById<TextView>(R.id.btn_bottom_downloads)?.apply {
            text = if (count == 0) "↓" else "↓ $count"
            contentDescription = if (count == 0) "Downloads" else "$count downloads in progress"
            setTextColor(if (count == 0) PhormiUiColors.text(this@MainActivity) else PhormiUiColors.accent(this@MainActivity))
        }
        findViewById<TextView>(R.id.btn_top_downloads)?.apply {
            visibility = if (PhormiBrowserChrome.resolve(currentChromeState()).topDownloads) View.VISIBLE else View.GONE
            contentDescription = "$count downloads in progress"
        }
        findViewById<TextView>(R.id.download_status_chip)?.apply {
            visibility = if (count > 0 && customView == null && !isInPictureInPictureMode &&
                !splitChromeLocked) View.VISIBLE else View.GONE
            (active.firstOrNull { it.state == PhormiDownloadEngine.State.RUNNING }
                ?: active.firstOrNull())?.let { item ->
                val progress = when {
                    item.total > 0L -> "${(item.downloaded * 100.0 / item.total).toInt().coerceIn(0, 100)}%"
                    item.downloaded > 0L -> "${item.downloaded / 1024} KB"
                    else -> "starting"
                }
                text = "↓ ${item.title.ifBlank { "Download" }.take(22)} · $progress" +
                    if (count > 1) "  +${count - 1}" else ""
                contentDescription = "${item.title}, $progress; $count downloads in progress. Open downloads"
            }
        }
    }

    private fun updateFavoriteButton() {
        val button = findViewById<TextView>(R.id.btn_favorite) ?: return
        // The URL the chrome state reads - the tab's recorded address - rather than the live
        // WebView's, so the toolbar icon and the menu sheet cannot disagree about the same tab.
        val url = tabs.firstOrNull { it.id == activeTabId }?.currentUrl ?: activeWebView()?.url.orEmpty()
        // The same blank-page rule the chrome state is built from, rather than the old
        // "does it start with http", so the toolbar icon and the menu sheet cannot disagree
        // about the tab the user is looking at. This runs on every chrome update, including
        // progress ticks, so it asks the rule and not the whole state.
        val favorite = !PhormiBrowserChrome.isBlankUrl(url) && url.startsWith("http") &&
            PhormiFavorites.contains(this, url)
        val icon = button.compoundDrawables.getOrNull(1)?.mutate()
        if (icon != null) {
            icon.setTint(if (favorite) PhormiUiColors.accent(this) else PhormiUiColors.secondary(this))
            button.setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null)
        }
        button.alpha = if (favorite) 1f else 0.72f
        button.contentDescription = if (favorite) "Remove current page from favorites" else "Add current page to favorites"
    }

    private fun updateNavButtons() {
        val webView = activeWebView()
        val back = findViewById<TextView>(R.id.btn_back) ?: return
        val forward = findViewById<TextView>(R.id.btn_forward) ?: return
        back.isEnabled = webView?.canGoBack() == true
        forward.isEnabled = webView?.canGoForward() == true
        back.alpha = if (back.isEnabled) 1f else 0.35f
        forward.alpha = if (forward.isEnabled) 1f else 0.35f
        findViewById<TextView>(R.id.btn_top_back)?.apply { isEnabled = back.isEnabled; alpha = back.alpha }
        findViewById<TextView>(R.id.btn_top_forward)?.apply { isEnabled = forward.isEnabled; alpha = forward.alpha }
    }


    private fun configureSearchSuggestions() {
        fun attach(input: EditText, anchor: View) {
            searchSuggestions += PhormiSearchSuggestions(this, input, anchor) { choice ->
                searchSuggestions.forEach { it.dismissAndCancel() }
                input.clearFocus()
                urlBar.setText(choice.value)
                navigateFromUrlBar(forceSearch = choice.kind == PhormiSuggestionPolicy.Kind.ONLINE ||
                    choice.kind == PhormiSuggestionPolicy.Kind.SEARCH_HISTORY)
            }
        }
        attach(urlBar, findViewById(R.id.url_bar))
        attach(startPageSearch, findViewById(R.id.start_page_search_box))
    }

    private fun updatePageProgress(view: WebView?, progress: Int) {
        if (view !== activeWebView()) return
        findViewById<android.widget.ProgressBar>(R.id.page_progress)?.apply {
            this.progress = progress
            visibility = if (progress in 1..99 && startPageContainer.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        }
        updateRefreshButton()
    }
    private fun trustedCleartextHosts(): Set<String> =
        prefs.getStringSet(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS, emptySet()).orEmpty()

    private fun trustCleartextHost(url: String) {
        val next = PhormiNetworkPolicy.withTrustedHost(trustedCleartextHosts(), url)
        prefs.edit().putStringSet(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS, next).apply()
    }

    private val pendingHttpWarnings = mutableSetOf<String>()

    private fun restoreCancelledHttpNavigation(webView: WebView, blockedUrl: String) {
        val tab = tabs.firstOrNull { it.webView === webView } ?: return
        when (val refusal = PhormiTabResumePolicy.afterRefusal(tab.resumingUrl, blockedUrl)) {
            is PhormiTabResumePolicy.Refusal.KeepSuspended ->
                // The tab was suspended when this resume began, and a suspended tab holds
                // metadata only: the renderer built for a page that never arrived goes too.
                keepTabSuspended(tab, refusal.address, webView, builtHere = true)
            // A navigation that was never a resume has no page behind it, so the tab becomes
            // a New tab - what the browser has always done here.
            PhormiTabResumePolicy.Refusal.NewTab ->
                if (tab.lastKnownUrl.equals(blockedUrl, ignoreCase = true)) {
                    tab.deferredUrl = null
                    tab.savedState = null
                    tab.lastKnownUrl = NEW_TAB_URL
                    tab.title = getString(R.string.new_tab)
                    tab.searchQuery = null
                    tab.lastSearchHtml = null
                    refreshTabIdentity(tab)
                    if (tab.id == activeTabId) updateStartPageVisibility()
                    saveTabs()
                }
        }
        if (webView === activeWebView()) syncOmnibox()
    }

    /**
     * Whether this address is held as cleartext, which is the same test `shouldInterceptRequest`
     * uses to answer a main-frame request with an empty local response while the user decides.
     * A page start for such an address is not a page.
     */
    private fun awaitingCleartextDecision(url: String?): Boolean {
        val target = url?.trim().orEmpty()
        if (target.isBlank()) return false
        return PhormiNetworkPolicy.isCleartext(target) && !networkReach(target).allowed
    }

    private fun networkReach(url: String): PhormiNetworkPolicy.Reach = PhormiNetworkPolicy.reach(
        url,
        trustedCleartextHosts(),
        prefs.getBoolean(PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
    )

    /** Gate public cleartext before a top-level WebView request or download transfer. */
    private fun requestLoadUrl(
        webView: WebView,
        url: String,
        onAllowed: () -> Unit = { webView.loadUrl(url) },
        onCancelled: () -> Unit = {}
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { requestLoadUrl(webView, url, onAllowed, onCancelled) }
            return false
        }
        val reach = networkReach(url)
        if (reach.allowed) {
            onAllowed()
            return true
        }
        if (!PhormiNetworkPolicy.isCleartext(url) ||
            !reach.reason.startsWith("This address uses HTTP", ignoreCase = true)) {
            Toast.makeText(this, reach.reason, Toast.LENGTH_SHORT).show()
            onCancelled()
            return false
        }

        val key = "${System.identityHashCode(webView)}|$url"
        if (!pendingHttpWarnings.add(key)) return false
        try {
            AlertDialog.Builder(this)
                .setTitle("Open this address over HTTP?")
                .setMessage(PhormiNetworkPolicy.warningMessage(url))
                .setNegativeButton("Cancel") { _, _ ->
                    pendingHttpWarnings.remove(key)
                    onCancelled()
                }
                .setPositiveButton("Continue") { _, _ ->
                    pendingHttpWarnings.remove(key)
                    trustCleartextHost(url)
                    onAllowed()
                }
                .setOnCancelListener {
                    pendingHttpWarnings.remove(key)
                    onCancelled()
                }
                .show()
        } catch (_: Exception) {
            pendingHttpWarnings.remove(key)
            onCancelled()
            return false
        }
        return false
    }

    private fun handleBlockedMainFrameRequest(webView: WebView, target: String) {
        if (isFinishing || isDestroyed || tabs.none { it.webView === webView }) return
        val tabId = tabs.firstOrNull { it.webView === webView }?.id ?: activeTabId
        val host = PhormiSiteLockManager.normalizeHost(target)
        val lock = if (host == null) null else firstSiteLock(target, tabId)
        if (host != null && lock != null) {
            pendingLockedNavigationUrl = target
            pendingLockedScopeType = lock.scopeType
            pendingLockedScopeId = lock.scopeId
            showSiteUnlockDialog(host) {
                restoreCancelledHttpNavigation(webView, target)
            }
        } else {
            requestLoadUrl(webView, target, onCancelled = {
                restoreCancelledHttpNavigation(webView, target)
            })
        }
    }

    /** App-originated navigation is subject to the same HTTP warning as user clicks. */
    private fun navigateTopLevel(
        webView: WebView,
        rawUrl: String,
        onCancelled: () -> Unit = {}
    ): Boolean {
        val url = rawUrl.trim()
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return when (scheme) {
            "http", "https" -> requestLoadUrl(webView, url, onAllowed = {
                tabs.firstOrNull { it.webView === webView }?.networkErrorUrl = null
                webView.loadUrl(url)
            }, onCancelled = onCancelled)
            "about" -> if (url.equals(NEW_TAB_URL, ignoreCase = true)) {
                webView.loadUrl(url); true
            } else false
            "data", "blob" -> { webView.loadUrl(url); true }
            "file", "javascript", "" -> {
                Toast.makeText(this, "Blocked unsafe or invalid address", Toast.LENGTH_SHORT).show()
                onCancelled()
                false
            }
            else -> try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                true
            } catch (_: Exception) {
                Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    private fun navigateFromUrlBar(forceSearch: Boolean = false) {
        searchSuggestions.forEach { it.dismissAndCancel() }
        if (::startPageSearch.isInitialized) startPageSearch.clearFocus()
        val raw = urlBar.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return
        val direct = if (forceSearch) null else PhormiNavigationInput.webUrl(raw)
        if (direct == null && (prefs.getString(KEY_SEARCH_PROVIDER, "Google") == PHORMI_SEARCH)) {
            runUnifiedSearch(raw)
            return
        }
        val url = direct ?: searchUrlForProvider(raw)
        val webView = activeWebView()
        val targetTab = tabs.firstOrNull { it.id == activeTabId }
        if (webView != null) {
            val beginNavigation = {
                // Desktop/normal mode resolved before load to prevent flicker/reload loop.
                val desktopBefore = isDesktopModeFor(url)
                if (webView.settings.userAgentString != desktopUserAgent(desktopBefore)) applyDesktopMode(webView, desktopBefore)
                targetTab?.let { tab ->
                    tab.searchQuery = null
                    tab.lastSearchHtml = null
                    tab.networkErrorUrl = null
                    recordTabNavigation(tab, url)
                }
                startPageContainer.visibility = View.GONE
                startPageContainer.isClickable = false
                webView.visibility = View.VISIBLE
                webView.isClickable = true
                webView.loadUrl(url)
                updateHomeChromeVisibility()
                saveTabsImmediate(false)
            }
            requestLoadUrl(webView, url, onAllowed = beginNavigation, onCancelled = { syncOmnibox() })
        } else {
            createNewTab(url)
        }
        hideKeyboard()
        urlBar.clearFocus()
        updateRefreshButton()
    }

    private fun focusNewTabSearch() {
        urlBar.setText("")
        startPageSearch.setText("")
        val input = if (startPageContainer.visibility == View.VISIBLE) startPageSearch else urlBar
        input.requestFocus()
        input.post { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun showKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(urlBar, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    private fun applyKeepScreenOn(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() {
        if (::prefs.isInitialized) {
            saveTabsImmediate(true)
            // A biometric/device-credential prompt can temporarily move the
            // Activity through the stopped state. Do not relock during that
            // authentication transaction; relock only after a real exit to
            // another app/home screen.
            if (browserLockManager.isEnabled(prefs) &&
                !browserLockManager.isPromptInProgress()) {
                browserUnlockedThisSession = false
            }
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val action = intent?.getStringExtra("action").orEmpty()
        val openUrl = intent?.getStringExtra("open_url")?.trim().orEmpty()
        val profile = intent?.getStringExtra("open_profile")?.trim().takeIf { !it.isNullOrBlank() }
        when (action) {
            "new_tab" -> createNewTab(NEW_TAB_URL, requestedProfile = profile)
            "select" -> intent?.getIntExtra("tab_id", -1)?.let { id -> tabs.firstOrNull { it.id == id }?.let { switchToTab(it.id) } }
            "close" -> intent?.getIntExtra("tab_id", -1)?.let { id -> if (id > 0) closeTab(id) }
            "open_group" -> openGroupById(intent?.getStringExtra("group_id").orEmpty())
            "close_group" -> closeGroupById(intent?.getStringExtra("group_id").orEmpty())
            "close_environment" -> closeEnvironment(intent?.getStringExtra("environment"))
        }
        if (openUrl.startsWith("http://") || openUrl.startsWith("https://")) createNewTab(openUrl, requestedProfile = profile)
        else intent?.dataString?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { createNewTab(it, requestedProfile = profile) }
    }

    private fun setActiveSplitPane(tabId: Int) {
        if (!splitMode || tabs.none { it.id == tabId }) return
        activeTabId = tabId
        tabs.find { it.id == tabId }?.lastUsed = System.currentTimeMillis()
        updateNavButtons()
        updateFavoriteButton()
        syncOmnibox()
        updateRefreshButton()
        tabs.forEach { it.chipView.alpha = if (it.id == tabId) 1f else 0.55f }
    }

    private fun installSplitDividerResize() {
        splitDivider.setOnTouchListener { _, event ->
            if (!splitMode || splitChromeLocked) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val loc = IntArray(2)
                    splitContainer.getLocationOnScreen(loc)
                    val h = splitContainer.height.coerceAtLeast(1)
                    val rawRatio = (event.rawY - loc[1]).toFloat() / h
                    splitRatio = rawRatio.coerceIn(0.25f, 0.75f)
                    applySplitRatio()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun applySplitRatio() {
        if (!splitMode) return
        val total = splitContainer.height
        if (total <= 0) return
        val dividerHeight = splitDivider.height.coerceAtLeast(1)
        val available = (total - dividerHeight).coerceAtLeast(2)
        val top = (available * splitRatio).toInt().coerceAtLeast(1)
        val bottom = (available - top).coerceAtLeast(1)
        splitTopHost.layoutParams = splitTopHost.layoutParams.apply { height = top; width = ViewGroup.LayoutParams.MATCH_PARENT }
        splitBottomHost.layoutParams = splitBottomHost.layoutParams.apply { height = bottom; width = ViewGroup.LayoutParams.MATCH_PARENT }
        splitTopHost.requestLayout()
        splitBottomHost.requestLayout()
    }

    private fun setSplitMode(enabled: Boolean) {
        hideKeyboardPagePointer()
        if (enabled == splitMode) return
        if (enabled && tabs.size < 2) createNewTab(NEW_TAB_URL)
        if (enabled) {
            splitMode = true
            if (tabs.none { it.id == splitTopTabId }) splitTopTabId = activeTabId
            if (tabs.none { it.id == splitBottomTabId } || splitBottomTabId == splitTopTabId) {
                splitBottomTabId = tabs.firstOrNull { it.id != splitTopTabId }?.id ?: -1
            }
            if (splitTopTabId == -1 || splitBottomTabId == -1 || splitBottomTabId == splitTopTabId) { splitMode = false; return }
            moveTabWebViewToHost(splitTopTabId, splitTopHost)
            moveTabWebViewToHost(splitBottomTabId, splitBottomHost)
            tabs.filter { it.id == splitTopTabId || it.id == splitBottomTabId }.forEach { it.webView?.onResume() }
            setActiveSplitPane(splitTopTabId)
            splitContainer.visibility = View.VISIBLE
            startPageContainer.visibility = View.GONE
            setSplitChromeLocked(false)
            splitRatio = 0.5f
            splitContainer.post { applySplitRatio() }
        } else {
            splitMode = false
            listOf(splitTopTabId, splitBottomTabId).filter { it >= 0 }.forEach { moveTabWebViewToHost(it, webViewContainer) }
            splitTopTabId = -1; splitBottomTabId = -1
            tabs.filter { it.id != activeTabId }.forEach { it.webView?.apply { onPause(); visibility = View.GONE } }
            splitRatio = 0.5f
            splitContainer.visibility = View.GONE
            updateStartPageVisibility()
            setSplitChromeLocked(false)
        }
        updateHomeChromeVisibility()
    }

    private fun reassignTabEnvironment(tabId: Int, requestedProfile: String?) {
        val tab = tabs.find { it.id == tabId } ?: return
        val target = requestedProfile?.trim().takeIf { !it.isNullOrBlank() } ?: return
        if (tab.isGhost || target == GHOST_PROFILE_NAME) {
            Toast.makeText(this, "Ghost tabs use the Ghost environment", Toast.LENGTH_SHORT).show()
            return
        }
        if (!isMultiProfileSupported()) {
            Toast.makeText(this, "Named environments are unavailable on this WebView", Toast.LENGTH_LONG).show()
            return
        }
        val old = tab.webView
        val url = tab.currentUrl
        old?.let { sitePermissions.cancel(it) }
        val newWebView = WebView(this)
        if (!PhormiEnvironmentManager.apply(newWebView, target)) {
            newWebView.destroy()
            Toast.makeText(this, "Environment could not be applied", Toast.LENGTH_LONG).show()
            return
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(
            newWebView,
            prefs.getBoolean("security_third_party_cookies", true)
        )
        configureWebView(newWebView)
        newWebView.isClickable = true
        newWebView.isFocusable = true
        newWebView.isFocusableInTouchMode = true
        newWebView.setBackgroundColor(Color.WHITE)
        registerForContextMenu(newWebView)
        val parent = old?.parent as? ViewGroup ?: webViewContainer
        old?.let { parent.removeView(it) }
        parent.addView(newWebView, 0, FrameLayout.LayoutParams(-1, -1))
        old?.destroy()
        tab.webView = newWebView
        tab.savedState = null
        tab.deferredUrl = null
        tab.hasDeviceAccess = false
        tab.documentEpoch++
        newWebView.webChromeClient = buildChromeClient(newWebView) { title ->
            tab.title = PhormiTabOverview.displayTitle(title.orEmpty().ifBlank { tab.title }, tab.currentUrl)
            refreshTabIdentity(tab)
            saveTabs()
        }
        tab.profileName = target
        tab.lastKnownUrl = url
        refreshTabIdentity(tab)
        if (url.isBlank() || url == NEW_TAB_URL) updateStartPageVisibility() else navigateTopLevel(newWebView, url)
        saveTabs()
        if (tab.id == activeTabId) {
            updateNavButtons()
            updateStartPageVisibility()
        }
    }

    private fun moveTabWebViewToHost(tabId: Int, host: FrameLayout) {
        tabs.firstOrNull { it.id == tabId }?.let { resumeDeferredTab(it) }
        val webView = tabs.find { it.id == tabId }?.webView ?: return
        (webView.parent as? ViewGroup)?.removeView(webView)
        if (host !== webViewContainer) host.removeAllViews()
        host.addView(webView, FrameLayout.LayoutParams(-1, -1))
        webView.visibility = View.VISIBLE
    }

    private fun setSplitChromeLocked(locked: Boolean) {
        splitChromeLocked = locked
        if (splitMode) {
            findViewById<View>(R.id.top_toolbar)?.visibility = if (locked) View.GONE else View.VISIBLE
            findViewById<View>(R.id.bottom_toolbar)?.visibility =
                if (locked || !PhormiBrowserPreferences.showBottomToolbar(this)) View.GONE else View.VISIBLE
            splitLockButton.visibility = View.VISIBLE
            splitLockButton.text = if (locked) "🔓" else "🔒"
            splitLockButton.contentDescription = if (locked) "Show browser controls" else "Hide browser controls"
        } else {
            splitLockButton.visibility = View.GONE
        }
        updateDownloadBadge()
    }

    private fun activeWebView(): WebView? = tabs.find { it.id == activeTabId }?.webView

    private fun createNewTab(url: String, requestedProfile: String? = null, forceGhost: Boolean = false, requestedId: Int? = null, requestedCreatedAt: Long? = null, restoredStateBase64: String? = null, activate: Boolean = true, deferLoad: Boolean = false, inheritedFrom: Int? = null) {
        val ghostRequested = forceGhost || prefs.getBoolean("ghost_next_tab", false)
        if (ghostRequested) { prefs.edit().putBoolean("ghost_next_tab", false).apply(); createGhostTab(url); return }
        val id = requestedId?.takeIf { it > 0 } ?: nextTabId++
        if (id >= nextTabId) nextTabId = id + 1
        // Which identity this tab is born into. The rule is the policy's, and the sticky
        // environment this screen's launcher uses is deliberately not part of it: choosing
        // where that launcher opens an address used to decide where every new tab in the
        // browser went, so a tab landed in an environment nobody had chosen for it - and the
        // environment could then not be deleted, because "close its tabs first" was answered
        // by the browser opening another one in it.
        val requested = PhormiEnvironmentPolicy.newTabEnvironment(
            requested = requestedProfile?.trim().takeIf { !it.isNullOrBlank() },
            standing = if (isMultiProfileSupported()) {
                PhormiEnvironmentManager.newTabEnvironment(this)
            } else null,
            opener = inheritedFrom?.let { id -> tabs.firstOrNull { it.id == id }?.profileName },
            ghost = ghostRequested
        )
        val chip = LayoutInflater.from(this).inflate(R.layout.tab_chip, tabStripContainer, false)
        val tab = Tab(id, null, PhormiTabOverview.displayTitle(getString(R.string.new_tab), url), chip,
            isGhost = ghostRequested, createdAt = requestedCreatedAt ?: System.currentTimeMillis(),
            profileName = if (isMultiProfileSupported()) requested else DEFAULT_PROFILE_NAME,
            deferredUrl = url, savedState = restoredStateBase64, lastKnownUrl = url)
        tabs.add(tab); tabStripContainer.addView(chip)
        // A tab born from a page joins the group of the page it came from, which is how a
        // group grows instead of only ever shrinking. An explicit New tab names no opener
        // and stays out of every group.
        val inheritedGroup = PhormiTabGroupPolicy.inheritedGroup(inheritedFrom, groupSnapshot.groupIdByTab, tab.isGhost)
        if (inheritedGroup != null) {
            TabGroupManager(this).assignTab(inheritedGroup, id)
            // Reads the groups back once, which rings the new chip and every other tab
            // that shares the group, and refreshes the badge if this tab is the active one.
            refreshGroupLabels()
        } else {
            refreshTabIdentity(tab)
        }
        chip.setOnClickListener { switchToTab(id) }
        chip.findViewById<TextView>(R.id.tab_chip_close).setOnClickListener { closeTab(id) }
        if (activate) switchToTab(id) else if (!deferLoad) {
            resumeDeferredTab(tab)
            tab.webView?.apply { visibility = View.GONE; onPause() }
        }
        updateTabCount(); saveTabs(); scheduleTabBudget()
    }

    /** Record the requested destination before WebView commits it, so pausing or
     * opening the overview cannot turn an in-flight website into a blank New Tab. */
    private fun recordTabNavigation(tab: Tab, url: String) {
        tab.lastKnownUrl = url.trim().ifBlank { NEW_TAB_URL }
        tab.title = PhormiTabOverview.displayTitle(null, tab.lastKnownUrl)
        refreshTabIdentity(tab)
    }

    private fun refreshTabIdentity(tab: Tab) {
        tab.title = PhormiTabOverview.displayTitle(tab.title, tab.currentUrl)
        // A chip that only says "New tab" on a phone gives no way to tell tabs apart.
        // Show the page title, or the host once the title is still pending, the way a
        // Chrome tab strip does.
        tab.chipView.findViewById<TextView>(R.id.tab_chip_title)?.text =
            PhormiBrowserChrome.tabLabel(tab.title, tab.currentUrl)
        val label = groupSnapshot.labelByTab[tab.id]
        val chip = PhormiTabGroupPolicy.chip(label?.name, label?.colorIndex ?: 0)
        applyChipRing(tab.chipView, chip.tintIndex)
        // The ring is the visible half; this is the half a screen reader gets.
        tab.chipView.contentDescription =
            "${tab.title}, ${PhormiTabOverview.address(tab.currentUrl)}${chip.spokenSuffix}"
    }

    /**
     * Rings a tab chip in its group's colour.
     *
     * A chip is 30dp tall and already carries an icon, a title and a close button, so
     * there is no room for a group name in it - but a shared colour is enough to see
     * which chips belong together, and it is the same colour the group's tabs wear in
     * the overview and its badge wears in the identity row. Ungrouped chips keep the
     * plain border, which is what makes the ring mean something.
     */
    private fun applyChipRing(chip: View, colorIndex: Int?) {
        val ring = chip.background?.mutate() as? GradientDrawable ?: return
        val width = (2 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        ring.setStroke(width, if (colorIndex == null) PhormiUiColors.border(this) else PhormiUiColors.groupColor(this, colorIndex))
    }

    /** Recreate an evicted renderer on demand; dormant tabs contain metadata only. */
    private fun resumeDeferredTab(tab: Tab) {
        if (tab.webView != null && tab.deferredUrl == null) return
        val target = tab.deferredUrl ?: NEW_TAB_URL
        val builtHere = tab.webView == null
        val view = tab.webView ?: WebView(this).also { created ->
            if (tab.profileName != DEFAULT_PROFILE_NAME && !PhormiEnvironmentManager.apply(created, tab.profileName)) {
                created.destroy()
                Toast.makeText(this, "Could not restore this browsing environment. Tab kept suspended.", Toast.LENGTH_LONG).show()
                return
            }
            tab.webView = created
            configureWebView(created)
            applyLiveWebSettings(created)
            created.isClickable = true; created.isFocusable = true; created.isFocusableInTouchMode = true
            created.setBackgroundColor(Color.WHITE)
            registerForContextMenu(created)
            webViewContainer.addView(created, FrameLayout.LayoutParams(-1, -1))
            created.webChromeClient = buildChromeClient(created) { title ->
                if (tab.webView !== created) return@buildChromeClient
                tab.title = PhormiTabOverview.displayTitle(title.orEmpty().ifBlank { tab.title }, tab.currentUrl)
                refreshTabIdentity(tab)
                saveTabs()
            }
        }
        tab.deferredUrl = null; tab.discardReason = null; tab.lastKnownUrl = target
        // Set before the page request and before the snapshot restore: a restored page is
        // requested again by WebView, and that request can be blocked too.
        tab.resumingUrl = target
        applyDesktopMode(view, isDesktopModeFor(target))
        val restored = tab.savedState?.let { restoreWebViewState(view, it) } == true
        if (!restored && target != NEW_TAB_URL) navigateTopLevel(view, target) {
            keepTabSuspended(tab, target, view, builtHere)
        }
        refreshTabIdentity(tab)
    }

    /**
     * A resume that was refused - the user cancelled the cleartext warning, or the network
     * policy will not route the address - leaves the tab suspended with everything it had.
     *
     * Blanking it instead was the old behaviour and it cost the page twice over: the address
     * and title became a New tab's, the search and its rendered results were dropped, and
     * because the tab then looked live and empty the next save captured that emptiness over the
     * navigation snapshot. Refusing a page is not closing a tab, and asking again needs an
     * address to ask about.
     *
     * @param builtHere whether this attempt created the renderer. A dormant tab holds metadata
     *   only, so a renderer built for a page that never arrived is taken down again.
     */
    private fun keepTabSuspended(tab: Tab, address: String, view: WebView?, builtHere: Boolean) {
        tab.resumingUrl = null
        tab.deferredUrl = address
        tab.lastKnownUrl = address
        tab.discardReason = PhormiTabResumePolicy.REASON_REFUSED
        if (builtHere && view != null && tab.webView === view) {
            // The teardown the memory budget uses: detach ownership before stop/destroy.
            tab.webView = null
            (view.parent as? ViewGroup)?.removeView(view)
            unregisterForContextMenu(view)
            if (pendingCacheRestoreFor?.get() === view) pendingCacheRestoreFor = null
            imageBlockHandlers.remove(view)
            desktopViewportHandlers.remove(view)
            view.stopLoading(); view.destroy()
        }
        refreshTabIdentity(tab)
        if (tab.id == activeTabId) {
            updateStartPageVisibility()
            updateNavButtons()
            updateFavoriteButton()
            updateRefreshButton()
            syncOmnibox()
        }
        Toast.makeText(this, PhormiTabResumePolicy.MESSAGE_REFUSED, Toast.LENGTH_LONG).show()
        saveTabs()
    }

    private val memoryHandler = Handler(Looper.getMainLooper())
    private val discardChecks = mutableSetOf<Int>()
    private var budgetWork: Runnable? = null
    private fun protectedTabIds(): Set<Int> = setOf(activeTabId, splitTopTabId, splitBottomTabId,
        if (filePathCallback != null) fileChooserOwner else -1,
        if (customView != null) fullscreenOwner else -1) + aiBackgroundTabIds
    private fun scheduleTabBudget() {
        budgetWork?.let(memoryHandler::removeCallbacks)
        budgetWork = Runnable { enforceTabBudget() }.also { memoryHandler.postDelayed(it, 800) }
    }
    /**
     * @param honourGrace false for real memory pressure (`onTrimMemory`), true for the
     *   normal background budget pass where keeping a recently used page warm matters
     */
    private fun enforceTabBudget(
        limit: Int = PhormiBrowserPreferences.liveTabBudget(this),
        honourGrace: Boolean = true
    ) {
        val keep = protectedTabIds()
        val candidates = PhormiTabMemoryPolicy.candidates(tabs.map {
            PhormiTabMemoryPolicy.Entry(it.id, it.webView != null, it.lastUsed,
                it.id in keep || it.hasDeviceAccess || it.isGhost || it.searchQuery != null)
        }, limit, now = System.currentTimeMillis(),
            graceMillis = PhormiTabMemoryPolicy.DEFAULT_GRACE_MILLIS,
            honourGrace = honourGrace)
        candidates.forEach { id ->
            val tab = tabs.firstOrNull { it.id == id } ?: return@forEach
            val view = tab.webView ?: return@forEach
            if (!discardChecks.add(id)) return@forEach
            val epoch = tab.documentEpoch
            fun finish(safe: Boolean) {
                discardChecks.remove(id)
                if (tabs.none { it === tab } || tab.webView !== view || tab.documentEpoch != epoch || id in protectedTabIds() || tab.hasDeviceAccess) return
                if (!safe) { tab.discardReason = "Protected: loading, playing media or unsaved edits"; return }
                if (tabs.count { it.webView != null } <= limit) return
                val target = tab.currentUrl
                val errorDocument = tab.networkErrorUrl != null
                val snapshot = if (errorDocument) null else saveWebViewState(view)
                if (snapshot == null && target != NEW_TAB_URL && !errorDocument) { tab.discardReason = "Protected: navigation snapshot unavailable"; return }
                tab.savedState = snapshot; tab.savedScrollY = view.scrollY; tab.deferredUrl = target
                tab.networkErrorUrl = null
                tab.resumingUrl = null
                sitePermissions.cancel(view)
                tab.webView = null // Detach ownership before callbacks from stop/destroy.
                (view.parent as? ViewGroup)?.removeView(view)
                unregisterForContextMenu(view)
                if (pendingCacheRestoreFor?.get() === view) pendingCacheRestoreFor = null
                imageBlockHandlers.remove(view)
                desktopViewportHandlers.remove(view)
                view.stopLoading(); view.destroy()
                tab.discardReason = "Suspended to release page memory"
                saveTabs()
            }
            if (tab.currentUrl == NEW_TAB_URL) finish(true)
            else view.evaluateJavascript(PhormiTabMemoryPolicy.CAN_DISCARD_SCRIPT) { finish(it == "true") }
        }
    }

    fun tabMemoryDiagnostics(): JSONObject = JSONObject()
        .put("total", tabs.size).put("live", tabs.count { it.webView != null })
        .put("budget", PhormiBrowserPreferences.liveTabBudget(this))
        .put("tabs", JSONArray().apply { tabs.forEach { put(JSONObject().put("id", it.id).put("live", it.webView != null).put("reason", it.discardReason.orEmpty())) } })

    /**
     * Offer a private window only on a device that can give it one.
     *
     * Ghost mode erases everything when it closes, so on a device whose WebView cannot keep a
     * separate cookie jar there is no private window to offer - only a button that leads to an
     * apology. Saying so here keeps the tap honest, and it covers all four ways in: the menu,
     * the start page, a restored "open Ghost next" request and the page's own JavaScript bridge.
     */
    private fun createGhostTab(url: String = NEW_TAB_URL) {
        if (!ghostModeAvailable()) {
            Toast.makeText(
                this,
                PhormiGhostPolicy.unavailableReason(android.os.Build.VERSION.SDK_INT)
                    ?: "Ghost mode is not available on this device.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val intent = Intent(this, GhostActivity::class.java)
        if (url != NEW_TAB_URL) intent.data = Uri.parse(url)
        startActivity(intent)
    }

    private fun switchToTab(id: Int) {
        hideKeyboardPagePointer()
        val candidate = tabs.find { it.id == id }
        if (candidate != null && candidate.id != activeTabId && isSiteLocked(candidate.currentUrl, candidate.id)) {
            requestSiteUnlock((candidate.currentUrl).orEmpty()) { switchToTabUnlocked(id) }
            return
        }
        switchToTabUnlocked(id)
    }

    private fun switchToTabUnlocked(id: Int) {
        if (id != activeTabId) sitePermissions.cancel()
        activeTabId = id
        tabs.find { it.id == id }?.lastUsed = System.currentTimeMillis()
        val liveIds = if (splitMode) setOf(splitTopTabId, splitBottomTabId) else setOf(id)
        tabs.forEach { tab ->
            val isActive = tab.id == id
            val isBackgroundAi = tab.id in aiBackgroundTabIds && !isActive
            val isLive = tab.id in liveIds || isBackgroundAi
            if (isLive) resumeDeferredTab(tab)
            val view = tab.webView
            if (view != null) {
            view.visibility = if (isLive) View.VISIBLE else View.GONE
            if (isBackgroundAi) {
                view.alpha = 0f
                view.isClickable = false
                view.isFocusable = false
                view.onResume()
            } else {
                view.alpha = 1f
                view.isClickable = true
                view.isFocusable = isActive
                if (isLive) view.onResume() else view.onPause()
            }
            }
            tab.chipView.alpha = if (isActive) 1f else 0.55f
        }
        if (!splitMode) activeWebView()?.let { webViewContainer.bringChildToFront(it) }
        updateStartPageVisibility()
        updateTabCount()
        updateNavButtons()
        updateFavoriteButton()
        scheduleTabBudget()
        updateSiteSecurityIndicator()
        updatePageProgress(activeWebView(), activeWebView()?.progress ?: 100)
        syncOmnibox()
        updateRefreshButton()
        saveTabs()
        val searchTab = tabs.firstOrNull { it.id == id }
        val restoredSearchUrl = searchTab?.searchQuery?.let(PhormiSearchHistory::searchUrl)
        if (searchTab?.searchQuery != null && restoredSearchUrl != null) {
            val currentSearchUrl = searchTab.webView?.url ?: NEW_TAB_URL
            val needsRestore = currentSearchUrl == NEW_TAB_URL ||
                (currentSearchUrl == restoredSearchUrl && searchTab.searchDocuments.get(restoredSearchUrl) == null)
            if (needsRestore) runUnifiedSearch(searchTab.searchQuery.orEmpty())
        }
    }

    private fun siteLockScopesForTab(tabId: Int): List<Pair<String, String>> {
        val out = mutableListOf(PhormiSiteLockManager.SCOPE_TAB to tabId.toString())
        val group = TabGroupManager(this).groupForTab(tabId)
        if (group != null) out += PhormiSiteLockManager.SCOPE_GROUP to group.id
        val profile = tabs.firstOrNull { it.id == tabId }?.profileName
        if (!profile.isNullOrBlank()) {
            out += PhormiSiteLockManager.SCOPE_ENVIRONMENT to profile
        }
        return out
    }

    private fun isSiteLocked(url: String?, tabId: Int = activeTabId): Boolean =
        siteLockScopesForTab(tabId).any { (type, id) -> PhormiSiteLockManager.isLocked(this, url, type, id) }

    private fun firstSiteLock(url: String?, tabId: Int): PhormiSiteLockManager.LockState? =
        siteLockScopesForTab(tabId).asSequence().mapNotNull { (type, id) ->
            PhormiSiteLockManager.normalizeHost(url)?.let { host -> PhormiSiteLockManager.get(this, host, type, id) }
        }.firstOrNull()

    private fun requestSiteUnlock(url: String, onSuccess: () -> Unit) {
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("protected site")
        if (browserLockManager.method(prefs) == BrowserLockManager.METHOD_PIN && browserLockManager.isPinConfigured(prefs)) {
            val input = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD }
            AlertDialog.Builder(this).setTitle("Unlock $host").setView(input)
                .setPositiveButton("Unlock") { _, _ ->
                    if (browserLockManager.verifyPin(prefs, input.text.toString())) onSuccess()
                    else Toast.makeText(this, browserLockManager.pinFailureMessage(prefs), Toast.LENGTH_SHORT).show()
                }.setNegativeButton("Cancel", null).show()
        } else {
            browserLockManager.authenticate(onSuccess) { }
        }
    }

    private fun closeTab(id: Int, deferOverviewActivation: Boolean = false) {
        val selectedId = pendingOverviewTabId ?: activeTabId
        hideKeyboardPagePointer()
        tabs.firstOrNull { it.id == id }?.webView?.let { sitePermissions.cancel(it) }
        if (splitMode && (id == splitTopTabId || id == splitBottomTabId)) setSplitMode(false)
        val index = tabs.indexOfFirst { it.id == id }
        if (index == -1) return
        val tab = tabs[index]
        synchronized(unifiedSearchLock) {
            unifiedSearchFutures.remove(tab.id)?.forEach { it.cancel(true) }
            unifiedSearchGenerations.remove(tab.id)
        }
        tab.webView?.let { view ->
            unregisterForContextMenu(view)
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        tabStripContainer.removeView(tab.chipView)
        PhormiBrowserPerformance.clear(tab.id)
        tabs.removeAt(index)

        if (tabs.isEmpty()) {
            if (deferOverviewActivation) {
                // Keep the replacement unloaded until the browser is visible again.
                createNewTab(NEW_TAB_URL, activate = false, deferLoad = true)
                pendingOverviewTabId = tabs.lastOrNull()?.id
                activeTabId = -1
            } else {
                createNewTab(NEW_TAB_URL)
                // Every URL cleared: the address and the refresh state reset with it.
                urlBar.setText("")
                updateRefreshButton()
            }
        } else if (selectedId == id) {
            // Prefer the tab to the right, falling back to the previous tab at the end.
            val nextId = (tabs.getOrNull(index) ?: tabs.last()).id
            if (deferOverviewActivation) {
                activeTabId = -1
                pendingOverviewTabId = nextId
            } else switchToTab(nextId)
        }
        updateTabCount()
        saveTabs()
        // Dropping the closed tab can empty its group, which retires it: a group with no
        // tabs left is a filter that matches nothing and a badge that cannot be reached.
        TabGroupManager(this).prune(tabs.map { it.id })
        refreshGroupLabels()
    }

    /** Invoked by the overview while this Activity remains behind it. */
    internal fun closeTabsFromOverview(ids: Collection<Int>): Boolean {
        val targets = ids.distinct()
        if (targets.any { id -> tabs.none { it.id == id } }) return false
        targets.forEach { closeTab(it, deferOverviewActivation = true) }
        // The overview reloads immediately and a stopped Activity can be killed at any time.
        saveTabsImmediate(false)
        return true
    }

    private fun saveTabs() {
        tabSaveRunnable?.let { tabSaveHandler.removeCallbacks(it) }
        val runnable = Runnable { saveTabsImmediate(false) }
        tabSaveRunnable = runnable
        tabSaveHandler.postDelayed(runnable, 250L)
    }

    private fun saveTabsImmediate(captureWebViewState: Boolean = false) {
        tabSaveRunnable?.let { tabSaveHandler.removeCallbacks(it) }
        tabSaveRunnable = null
        val persistTabs = tabs.filterNot { it.isGhost }
        val urls = JSONArray()
        val titles = JSONArray()
        val lastUsed = JSONArray()
        val createdAt = JSONArray()
        val profiles = JSONArray()
        val ids = JSONArray()
        val webViewStates = JSONArray()
        val scrollPositions = JSONArray()
        val searchQueries = JSONArray()
        persistTabs.forEach { tab ->
            val u = if (tab.searchQuery != null) PhormiSearchHistory.searchUrl(tab.searchQuery.orEmpty()) else tab.currentUrl
            urls.put(u)
            titles.put(PhormiTabOverview.displayTitle(tab.title, u))
            lastUsed.put(tab.lastUsed)
            createdAt.put(tab.createdAt)
            profiles.put(tab.profileName)
            ids.put(tab.id)
            if (tab.networkErrorUrl != null) {
                // Restoring an error document can resurrect its synthetic data: URL.
                tab.savedState = null
            } else if (captureWebViewState && tab.deferredUrl == null) {
                tab.webView?.let(::saveWebViewState)?.let { tab.savedState = it }
            }
            webViewStates.put(tab.savedState.orEmpty())
            scrollPositions.put(tab.webView?.scrollY ?: tab.savedScrollY)
            searchQueries.put(tab.searchQuery.orEmpty())
        }
        if (urls.length() == 0) {
            urls.put(NEW_TAB_URL); titles.put(getString(R.string.new_tab)); lastUsed.put(System.currentTimeMillis()); createdAt.put(System.currentTimeMillis()); profiles.put(DEFAULT_PROFILE_NAME); ids.put(nextTabId++); webViewStates.put(""); searchQueries.put("")
        }
        val selectedId = pendingOverviewTabId ?: activeTabId
        val activeIndex = persistTabs.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        prefs.edit()
            .putString(KEY_TAB_URLS, urls.toString())
            .putString(KEY_TAB_TITLES, titles.toString())
            .putString(KEY_TAB_LAST_USED, lastUsed.toString())
            .putString(KEY_TAB_CREATED_AT, createdAt.toString())
            .putString(KEY_TAB_PROFILES, profiles.toString())
            .putString(KEY_TAB_IDS, ids.toString())
            .putString(KEY_TAB_WEBVIEW_STATES, webViewStates.toString())
            .putString("tab_scroll_positions", scrollPositions.toString())
            .putString(KEY_TAB_SEARCH_QUERIES, searchQueries.toString())
            .putString(KEY_TAB_RETENTION, prefs.getString(KEY_TAB_RETENTION, RETENTION_NEVER) ?: RETENTION_NEVER)
            // Read through the manager, which owns the key: two readers of one setting is
            // how the browser and the environments screen come to disagree about it.
            .putString(KEY_TAB_ENVIRONMENT, PhormiEnvironmentManager.selectedEnvironment(this))
            .putInt(KEY_ACTIVE_INDEX, activeIndex)
            .apply()
    }

    /**
     * The WebView provider cannot change inside a process (an update kills the app),
     * so this is asked once instead of on every chrome update.
     */
    private val multiProfileSupported: Boolean by lazy { PhormiEnvironmentManager.isSupported() }

    private fun isMultiProfileSupported(): Boolean = multiProfileSupported

    /** The active tab's environment, or what a new tab would use when there is none. */
    private fun activeEnvironmentName(): String =
        tabs.firstOrNull { it.id == activeTabId }?.profileName
            ?: PhormiEnvironmentManager.newTabEnvironment(this)

    /**
     * Names the environment the *active tab* is really using, not the setting for
     * future tabs. The mistake this prevents is acting on a page that is already open
     * under another identity - posting, paying or replying from the wrong account.
     */
    private fun updateEnvironmentBadge(visibility: PhormiBrowserChrome.Visibility) {
        val badge = findViewById<TextView>(R.id.environment_badge) ?: return
        val decision = PhormiEnvironmentPolicy.badge(activeEnvironmentName(), isMultiProfileSupported())
        val shown = visibility.environmentBadge && decision.visible
        badge.text = decision.text
        badge.contentDescription = if (shown) decision.description else null
        badge.visibility = if (shown) View.VISIBLE else View.GONE
    }

    /** How many *open* tabs a group holds, so a badge cannot count tabs that are gone. */
    private fun liveGroupMembers(label: TabGroupManager.TabGroupLabel?): Int {
        val groupId = label?.groupId ?: return 0
        return groupSnapshot.tabIdsByGroup[groupId]?.count { id -> tabs.any { it.id == id } } ?: 0
    }

    /**
     * Reads the groups once and refreshes every surface that shows one.
     *
     * Called wherever membership changes - a tab created inside a group, assigned,
     * removed, closed, a group created, deleted or emptied - so no surface can go stale
     * and claim a tab is in a group it has left.
     */
    private fun refreshGroupLabels() {
        groupSnapshot = TabGroupManager(this).snapshot()
        tabs.forEach { refreshTabIdentity(it) }
    }

    /**
     * Names the group the *active tab* belongs to, next to the environment it browses as.
     *
     * Before this, a grouped tab and an ungrouped tab were pixel-identical in the
     * browser: the only thing that behaved differently was a three-finger swipe. Hidden
     * when the tab is in no group, which is the ordinary case.
     */
    private fun updateGroupBadge(visibility: PhormiBrowserChrome.Visibility) {
        val badge = findViewById<TextView>(R.id.group_badge) ?: return
        val label = groupSnapshot.labelByTab[activeTabId]
        val decision = PhormiTabGroupPolicy.badge(label?.name, liveGroupMembers(label))
        val shown = visibility.groupBadge && decision.visible
        badge.text = decision.text
        badge.contentDescription = if (shown) decision.description else null
        badge.visibility = if (shown) View.VISIBLE else View.GONE
        // One colour per group, the same one the strip's rings and the overview's bands
        // use, so the badge reads as the group it names rather than as decoration.
        val tint = if (shown && label != null) PhormiUiColors.groupColor(this, label.colorIndex) else PhormiUiColors.secondary(this)
        badge.setTextColor(tint)
        (badge.background?.mutate() as? GradientDrawable)?.setStroke(
            (resources.displayMetrics.density).toInt().coerceAtLeast(1), tint
        )
    }

    /**
     * Tapping the group badge acts on this tab, because that is what it is describing.
     *
     * The colours, the task note, the member picker and the order stay on the group
     * screen, which already does them properly; this links to it instead of growing a
     * second, weaker copy of it inside the browser.
     */
    private fun showGroupActions() {
        val tab = tabs.firstOrNull { it.id == activeTabId }
        if (tab == null) {
            Toast.makeText(this, "Open a tab to group it.", Toast.LENGTH_SHORT).show()
            return
        }
        if (tab.isGhost) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Ghost tab")
                .setMessage("A Ghost tab is forgotten when it closes, so it stays out of every group.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Manage groups") { _, _ -> openGroupScreen() }
                .show()
            return
        }
        val label = groupSnapshot.labelByTab[tab.id]
        val actions = PhormiTabGroupPolicy.actions(label?.name, liveGroupMembers(label))
        val note = label?.let { TabGroupManager(this).groupForId(it.groupId)?.taskNote?.trim().orEmpty() }.orEmpty()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (label == null) "Tab groups" else "${label.name} group")
            .setMessage(
                if (label == null) "This tab is in no group. Groups keep a task's tabs together: the three-finger swipe cycles them, the overview collects them and a site lock can cover the whole group."
                else if (note.isEmpty()) "This tab is one of ${liveGroupMembers(label)} in ${label.name}."
                else "This tab is one of ${liveGroupMembers(label)} in ${label.name}. $note"
            )
            .setItems(actions.map { it.label }.toTypedArray()) { _, which -> runGroupAction(actions[which].id, tab.id, label?.groupId) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runGroupAction(action: String, tabId: Int, groupId: String?) {
        when (action) {
            PhormiTabGroupPolicy.ACTION_ADD_TAB, PhormiTabGroupPolicy.ACTION_MOVE_TAB -> showGroupChooserForTab(tabId)
            PhormiTabGroupPolicy.ACTION_REMOVE_TAB -> {
                TabGroupManager(this).unassignTab(tabId)
                refreshGroupLabels(); updateHomeChromeVisibility()
                Toast.makeText(this, "Removed from its group. The tab stays open.", Toast.LENGTH_SHORT).show()
            }
            PhormiTabGroupPolicy.ACTION_CLOSE_GROUP -> if (groupId != null) confirmCloseGroup(groupId)
            PhormiTabGroupPolicy.ACTION_MANAGE -> openGroupScreen()
        }
    }

    private fun openGroupScreen() {
        startActivity(Intent(this, TabGroupsActivity::class.java))
    }

    /**
     * Counts the tabs before it closes them.
     *
     * Closing a group from a badge tap is destructive and the group screen already asks
     * first; a dialog that names what is about to go is the difference between a shortcut
     * and a trap. The group itself is retired with its last tab.
     */
    private fun confirmCloseGroup(groupId: String) {
        val group = TabGroupManager(this).groupForId(groupId) ?: return
        val live = group.tabIds.filter { id -> tabs.any { it.id == id } }.distinct()
        if (live.isEmpty()) {
            Toast.makeText(this, "${group.name} has no open tabs.", Toast.LENGTH_SHORT).show()
            return
        }
        val count = PhormiTabOverview.countLabel(live.size)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Close all tabs in ${group.name}?")
            .setMessage("$count will be closed. The group goes with them.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Close $count") { _, _ -> closeGroupById(groupId) }
            .show()
    }

    /**
     * Picks the group this tab joins.
     *
     * The same choices the overview offers, in the browser, so putting the open tab into
     * a group does not mean leaving the page to find the overview first.
     */
    private fun showGroupChooserForTab(tabId: Int) {
        val manager = TabGroupManager(this)
        val groups = manager.list()
        if (groups.isEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("No groups yet")
                .setMessage("Create one and this tab will be its first member.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create a group") { _, _ -> promptNewGroupFor(tabId) }
                .show()
            return
        }
        val current = groupSnapshot.labelByTab[tabId]?.groupId
        val labels = groups.map { if (it.id == current) "\u2713  ${it.name}" else it.name }.toMutableList()
        labels.add("+  Create a group")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Move this tab to a group")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == groups.size) promptNewGroupFor(tabId)
                else {
                    manager.assignTab(groups[which].id, tabId)
                    refreshGroupLabels(); updateHomeChromeVisibility()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptNewGroupFor(tabId: Int) {
        val density = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "Group name"; setSingleLine()
            setPadding((4 * density).toInt(), (12 * density).toInt(), (4 * density).toInt(), (12 * density).toInt())
        }
        val box = LinearLayout(this).apply {
            setPadding((20 * density).toInt(), 0, (20 * density).toInt(), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("New group").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create and add") { _, _ ->
                val manager = TabGroupManager(this)
                val group = manager.create(input.text.toString())
                if (group == null) {
                    // A blank or duplicated name is refused with the reason instead of
                    // being silently rewritten into a second "New group".
                    val reason = PhormiTabGroupPolicy.nameProblem(input.text.toString(), manager.list().map { it.name })
                    Toast.makeText(this, reason ?: "That name cannot be used.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                manager.assignTab(group.id, tabId)
                refreshGroupLabels(); updateHomeChromeVisibility()
            }.show()
    }

    /**
     * Tapping the badge acts on this tab, because that is what it is describing.
     *
     * Managing environments - creating one, deleting one, seeing how many tabs and
     * which logins each holds - is the environments screen. This links to it instead
     * of growing a second, weaker copy of it inside the browser.
     */
    private fun showEnvironmentSwitcher() {
        if (!isMultiProfileSupported()) {
            Toast.makeText(this, "Separate browsing environments are not supported by this WebView.", Toast.LENGTH_LONG).show()
            return
        }
        val tab = tabs.firstOrNull { it.id == activeTabId }
        if (tab == null || tab.isGhost) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(if (tab == null) "Browsing environment" else "Ghost environment")
                .setMessage(
                    if (tab == null) "Open a tab to choose its browsing environment."
                    else "A Ghost tab is forgotten when it closes, so it stays in the Ghost environment and cannot be moved."
                )
                .setNegativeButton("Close", null)
                .setPositiveButton("Manage environments") { _, _ -> openEnvironmentScreen() }
                .show()
            return
        }
        val current = PhormiEnvironmentManager.normalize(tab.profileName)
        val names = PhormiEnvironmentManager.list().toMutableList()
        if (!names.contains(current)) names.add(current)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Browsing environment")
            .setMessage("This tab is browsing as $current. Moving it reloads the page inside the other environment's cookies, storage and logins.")
            .setSingleChoiceItems(names.toTypedArray(), names.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                dialog.dismiss()
                // Rebuilding the WebView for the environment it is already in would
                // reload the page and lose the scroll position for nothing.
                if (names[which] != current) reassignTabEnvironment(tab.id, names[which])
            }
            .setNeutralButton("Manage environments") { _, _ -> openEnvironmentScreen() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openEnvironmentScreen() {
        startActivity(Intent(this, TabEnvironmentActivity::class.java))
    }

    /**
     * Close every tab in an environment, then delete it.
     *
     * This is what the environments screen asks for when a delete is refused only because
     * tabs are still open in the environment. It cannot do it itself: the tabs are WebViews
     * in this process and the session file that records them belongs to this process, and a
     * profile deleted from under a live WebView is a platform failure the user cannot act
     * on. So the tabs go first, the profile second, in the one place that owns both - and
     * the choices that pointed at the environment go with it, because leaving one behind
     * would send the next new tab to a profile that no longer exists.
     */
    private fun closeEnvironment(name: String?) {
        val target = PhormiEnvironmentManager.normalize(name)
        if (!PhormiEnvironmentPolicy.isManaged(target)) {
            Toast.makeText(
                this,
                PhormiEnvironmentPolicy.refusal(target, 0) ?: "$target cannot be deleted.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val victims = tabs.filter { PhormiEnvironmentManager.normalize(it.profileName) == target }
            .map { it.id }
        victims.forEach { closeTab(it) }
        if (PhormiEnvironmentManager.delete(target)) {
            if (PhormiEnvironmentManager.selectedEnvironment(this) == target) {
                PhormiEnvironmentManager.selectEnvironment(this, PhormiEnvironmentPolicy.DEFAULT)
            }
            if (PhormiEnvironmentManager.newTabEnvironment(this) == target) {
                PhormiEnvironmentManager.setNewTabEnvironment(this, PhormiEnvironmentPolicy.DEFAULT)
            }
            Toast.makeText(
                this,
                "$target deleted, with ${PhormiTabOverview.countLabel(victims.size)} closed",
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(
                this,
                PhormiEnvironmentPolicy.platformFailure(target, isMultiProfileSupported()),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun restoreTabs() {
        val json = prefs.getString(KEY_TAB_URLS, null)
        if (json.isNullOrBlank()) {
            createNewTab(NEW_TAB_URL)
            return
        }
        try {
            val arr = JSONArray(json)
            if (arr.length() == 0) {
                createNewTab(NEW_TAB_URL)
                return
            }
            val titles = runCatching {
                JSONArray(prefs.getString(KEY_TAB_TITLES, "[]") ?: "[]")
            }.getOrElse { JSONArray() }
            val lastUsed = runCatching {
                JSONArray(prefs.getString(KEY_TAB_LAST_USED, "[]") ?: "[]")
            }.getOrElse { JSONArray() }
            val profiles = runCatching { JSONArray(prefs.getString(KEY_TAB_PROFILES, "[]") ?: "[]") }.getOrElse { JSONArray() }
            val createdAt = runCatching { JSONArray(prefs.getString(KEY_TAB_CREATED_AT, "[]") ?: "[]") }.getOrElse { JSONArray() }
            val ids = runCatching { JSONArray(prefs.getString(KEY_TAB_IDS, "[]") ?: "[]") }.getOrElse { JSONArray() }
            val webViewStates = runCatching { JSONArray(prefs.getString(KEY_TAB_WEBVIEW_STATES, "[]") ?: "[]") }.getOrElse { JSONArray() }
            val searchQueries = runCatching { JSONArray(prefs.getString(KEY_TAB_SEARCH_QUERIES, "[]") ?: "[]") }.getOrElse { JSONArray() }
            val scrollPositions = runCatching { JSONArray(prefs.getString("tab_scroll_positions", "[]")) }.getOrElse { JSONArray() }
            val count = arr.length()
            val activeIndex = prefs.getInt(KEY_ACTIVE_INDEX, 0).coerceIn(0, (count - 1).coerceAtLeast(0))
            for (i in 0 until count) {
                val restoredUrl = arr.optString(i, NEW_TAB_URL).trim().ifBlank { NEW_TAB_URL }
                val restoredProfile = profiles.optString(i, DEFAULT_PROFILE_NAME).trim().ifBlank { DEFAULT_PROFILE_NAME }
                val restoredId = ids.optInt(i, 0).takeIf { it > 0 }
                val restoredCreatedAt = createdAt.optLong(i, 0L).takeIf { it > 0L } ?: lastUsed.optLong(i, System.currentTimeMillis()).takeIf { it > 0L }
                val restoredState = webViewStates.optString(i, "").trim().takeIf { it.isNotBlank() }
                createNewTab(restoredUrl, restoredProfile, requestedId = restoredId, requestedCreatedAt = restoredCreatedAt, restoredStateBase64 = restoredState, activate = false, deferLoad = true)
                tabs.getOrNull(i)?.savedScrollY = scrollPositions.optInt(i, 0)
                tabs.getOrNull(i)?.searchQuery = searchQueries.optString(i).takeIf { it.isNotBlank() }
                if (i < tabs.size && i < lastUsed.length()) tabs[i].lastUsed = lastUsed.optLong(i, System.currentTimeMillis())
                val restoredTitle = titles.optString(i).trim()
                if (restoredTitle.isNotBlank() && i < tabs.size) {
                    tabs[i].title = PhormiTabOverview.displayTitle(restoredTitle, tabs[i].currentUrl)
                    refreshTabIdentity(tabs[i])
                }
            }
            if (tabs.isNotEmpty()) {
                switchToTab((tabs.getOrNull(activeIndex) ?: tabs.first()).id)
            }
        } catch (_: Exception) {
            createNewTab(NEW_TAB_URL)
        }
    }


    // PHORMI_ROUND5_STATE_RESTORE_V1
    // WebViewCompat.saveState() preserves the navigation stack and page state while
    // enforcing a hard size limit. The serialized Bundle is stored per tab so the
    // browser can rebuild WebViews after process death instead of only reloading URLs.
    private fun saveWebViewState(webView: WebView): String? {
        return runCatching {
            val state = Bundle()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.SAVE_STATE)) WebViewCompat.saveState(webView, state, WEBVIEW_STATE_MAX_BYTES, false)
            else webView.saveState(state) ?: return null
            val parcel = android.os.Parcel.obtain()
            try {
                state.writeToParcel(parcel, 0)
                val bytes = parcel.marshall()
                if (bytes.size > WEBVIEW_STATE_MAX_BYTES) return null
                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            } finally {
                parcel.recycle()
            }
        }.getOrNull()
    }

    private fun restoreWebViewState(webView: WebView, encoded: String): Boolean {
        if (encoded.isBlank()) return false
        return runCatching {
            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
            val parcel = android.os.Parcel.obtain()
            try {
                parcel.unmarshall(bytes, 0, bytes.size)
                parcel.setDataPosition(0)
                val state = Bundle.CREATOR.createFromParcel(parcel)
                state.classLoader = MainActivity::class.java.classLoader
                val history = webView.restoreState(state)
                history != null && history.size > 0
            } finally {
                parcel.recycle()
            }
        }.getOrDefault(false)
    }

    private fun retentionAgeMillis(): Long? = when (prefs.getString(KEY_TAB_RETENTION, RETENTION_NEVER)) {
        RETENTION_1_MONTH -> 30L * 24 * 60 * 60 * 1000
        RETENTION_3_MONTHS -> 90L * 24 * 60 * 60 * 1000
        RETENTION_1_YEAR -> 365L * 24 * 60 * 60 * 1000
        else -> null
    }

    private fun pruneExpiredTabs() {
        val age = retentionAgeMillis() ?: return
        val cutoff = System.currentTimeMillis() - age
        val expired = tabs.filter { !it.isGhost && it.lastUsed <= cutoff }.map { it.id }
        expired.forEach { closeTab(it) }
    }

    private data class HomeStory(val title: String, val url: String, val source: String, val category: String)

    private fun updateHomeNewsVisibility() {
        val row = findViewById<View>(R.id.start_page_news_row) ?: return
        val enabled = prefs.getBoolean(KEY_NEWS_ENABLED, true)
        row.visibility = if (enabled) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.start_page_news)?.text = if (enabled) "News · On" else "News · Off"
        findViewById<TextView>(R.id.start_page_news)?.contentDescription = if (enabled) "Turn news off" else "Turn news on"
    }

    private fun refreshHomeNews() {
        if (!prefs.getBoolean(KEY_NEWS_ENABLED, true)) return
        val container = findViewById<LinearLayout>(R.id.start_page_news_container) ?: return
        Thread {
            val country = Locale.getDefault().country.uppercase(Locale.US).ifBlank { "US" }
            val localFeed = "https://news.google.com/rss?hl=en-$country&gl=$country&ceid=$country:en"
            val feeds = listOf(
                Triple(localFeed, "Local", "local"),
                Triple("https://feeds.bbci.co.uk/news/world/rss.xml", "BBC World", "world"),
                Triple("https://feeds.bbci.co.uk/news/africa/rss.xml", "BBC Africa", "africa"),
                Triple("https://feeds.bbci.co.uk/news/technology/rss.xml", "BBC Technology", "technology"),
                Triple("https://feeds.bbci.co.uk/news/business/rss.xml", "BBC Business", "business"),
                Triple("https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml", "BBC Arts", "culture"),
                Triple("https://feeds.bbci.co.uk/sport/rss.xml", "BBC Sport", "sport")
            )
            val stories = mutableListOf<HomeStory>()
            feeds.forEach { (feed, source, category) -> stories += fetchHomeFeed(feed, source, category) }
            val weights = runCatching { JSONObject(prefs.getString(KEY_NEWS_PREFS, "{}") ?: "{}") }.getOrElse { JSONObject() }
            val ranked = stories.distinctBy { canonicalUrl(it.url) }
                .sortedByDescending {
                    val preference = weights.optInt(it.category, 0)
                    val scopeBonus = when (it.category) { "local" -> 80; "world", "africa" -> 50; else -> 0 }
                    preference * 1000 + scopeBonus + (it.title.length.coerceAtMost(120))
                }
                .take(12)
            runOnUiThread { renderHomeNews(container, ranked) }
        }.start()
    }

    private fun fetchHomeFeed(feedUrl: String, source: String, category: String): List<HomeStory> {
        return try {
            val connection = URL(feedUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 7000
            connection.setRequestProperty("User-Agent", "Phormi/1.0")
            val parser = android.util.Xml.newPullParser()
            val out = mutableListOf<HomeStory>()
            connection.inputStream.use { stream ->
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                var title = ""
                var link = ""
                var inItem = false
                while (event != XmlPullParser.END_DOCUMENT && out.size < 12) {
                    when (event) {
                        XmlPullParser.START_TAG -> when {
                            parser.name.equals("item", true) || parser.name.equals("entry", true) -> inItem = true
                            inItem && parser.name.equals("title", true) -> title = parser.nextText().trim()
                            inItem && parser.name.equals("link", true) -> {
                                val href = parser.getAttributeValue(null, "href")
                                link = href?.takeIf { it.isNotBlank() } ?: parser.nextText().trim()
                            }
                        }
                        XmlPullParser.END_TAG -> if (parser.name.equals("item", true) || parser.name.equals("entry", true)) {
                            if (title.isNotBlank() && link.startsWith("http")) out += HomeStory(title, link, source, category)
                            title = ""; link = ""; inItem = false
                        }
                    }
                    event = parser.next()
                }
            }
            connection.disconnect()
            out
        } catch (_: Exception) { emptyList() }
    }

    private fun renderHomeNews(container: LinearLayout, stories: List<HomeStory>) {
        container.removeAllViews()
        stories.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, 76.dp())
            }
            pair.forEach { story ->
                val card = TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 72.dp(), 1f).apply { leftMargin = 4.dp(); rightMargin = 4.dp() }
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(10.dp(), 8.dp(), 10.dp(), 8.dp())
                    text = "${story.title}\n${story.source} · ${story.category}"
                    setTextColor(PhormiUiColors.text(this@MainActivity))
                    textSize = 11f
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setBackgroundResource(R.drawable.bg_shortcut)
                    setOnClickListener {
                        val prefsJson = runCatching { JSONObject(prefs.getString(KEY_NEWS_PREFS, "{}") ?: "{}") }.getOrElse { JSONObject() }
                        prefsJson.put(story.category, prefsJson.optInt(story.category, 0) + 1)
                        prefs.edit().putString(KEY_NEWS_PREFS, prefsJson.toString()).apply()
                        createNewTab(story.url)
                    }
                }
                row.addView(card)
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 72.dp(), 1f))
            container.addView(row)
        }
        if (stories.isEmpty()) container.addView(TextView(this).apply {
            text = "News unavailable right now"; setTextColor(PhormiUiColors.secondary(this@MainActivity)); textSize = 9f; setPadding(8.dp(),8.dp(),8.dp(),8.dp())
        })
    }

    /**
     * Entry point for the download engine, which has no HTTP transport for blob: or data:
     * and hands those back here. Internal rather than reached by reflection: the reflective
     * lookup used a three-argument signature that this function's defaults never produced.
     */
    internal fun startLocalDownload(url: String, contentDisposition: String?, mimeType: String?) {
        startDownload(url, contentDisposition, mimeType)
    }

    private fun startDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        userAgentOverride: String? = null,
        sourceWebView: WebView? = null,
        contentLength: Long = -1L
    ) {
        if (url.isBlank()) {
            Toast.makeText(this, "Cannot download this link", Toast.LENGTH_SHORT).show()
            return
        }

        val webView = sourceWebView ?: activeWebView()

        if (url.startsWith("blob:", ignoreCase = true)) {
            downloadBlobUrl(url, contentDisposition, mimeType, webView)
            return
        }

        if (url.startsWith("data:", ignoreCase = true)) {
            downloadDataUrl(url, contentDisposition, mimeType)
            return
        }
        if (webView == null) {
            Toast.makeText(this, "No active browser tab", Toast.LENGTH_SHORT).show()
            return
        }

        if (!PhormiDownloadRequestPolicy.isHttpUrl(url)) {
            Toast.makeText(this, "Cannot download this link safely", Toast.LENGTH_SHORT).show()
            return
        }
        val queueDownload = {
            val outcome = PhormiDownloadEngine.enqueue(
                context = this,
                webView = webView,
                url = url,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                userAgentOverride = userAgentOverride,
                contentLength = contentLength
            )
            updateDownloadBadge()
            // Say what actually happened. A refused address or a file already on its way
            // used to be announced as "Download queued", which reads as a download that
            // never arrives. Written as a statement, not a trailing `?.let`: a safe call
            // would make this lambda Function0<Unit?> and requestLoadUrl takes
            // Function0<Unit>.
            val message = PhormiDownloadQueuePolicy.message(outcome)
            if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        // Public HTTP downloads use the same explicit consent as HTTP page loads.
        requestLoadUrl(webView, url, onAllowed = queueDownload)
    }

    private val blobDownloads = mutableSetOf<PhormiBlobDownload>()

    private fun downloadBlobUrl(url: String, contentDisposition: String?, mimeType: String?, sourceWebView: WebView?) {
        val webView = sourceWebView ?: run {
            Toast.makeText(this, "No active page", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Preparing download…", Toast.LENGTH_SHORT).show()
        lateinit var transfer: PhormiBlobDownload
        transfer = PhormiBlobDownload(this, webView, url, contentDisposition, mimeType) { error ->
            blobDownloads.remove(transfer)
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, if (error == null) "Download complete" else "Download failed: $error", Toast.LENGTH_LONG).show()
                updateDownloadBadge()
            }
        }
        blobDownloads.add(transfer)
        transfer.start()
    }

    private fun downloadDataUrl(url: String, contentDisposition: String?, mimeType: String?) {
        saveDataUrl(url, contentDisposition, mimeType, url)
    }

    private fun saveDataUrl(dataUrl: String, contentDisposition: String?, mimeType: String?, sourceUrl: String = dataUrl) {
        try {
            val comma = dataUrl.indexOf(',')
            if (comma <= 0) throw IllegalArgumentException("Invalid data URL")

            val metadata = dataUrl.substring(5, comma)
            val payload = dataUrl.substring(comma + 1)
            val baseMime = metadata.substringBefore(';').ifBlank {
                mimeType ?: "application/octet-stream"
            }
            val bytes = if (metadata.contains(";base64", ignoreCase = true)) {
                android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            } else {
                Uri.decode(payload).toByteArray(Charsets.UTF_8)
            }

            val extension = android.webkit.MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(baseMime)
            val suggestedName = URLUtil.guessFileName(
                "https://phormi.local/download" +
                    if (!extension.isNullOrBlank()) ".${extension}" else "",
                contentDisposition,
                baseMime
            )
            var fileName = suggestedName
            if (fileName.isBlank() || fileName == "downloadfile") {
                fileName = "phormi_download" +
                    if (!extension.isNullOrBlank()) ".${extension}" else ""
            }

            var savedUri: String? = null

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, baseMime)
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
                ) ?: throw IllegalStateException("Could not create download")
                savedUri = uri.toString()

                try {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: throw IllegalStateException("Could not open download")
                    values.clear()
                    values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val downloads = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                )
                if (!downloads.exists()) downloads.mkdirs()
                var target = java.io.File(downloads, fileName)
                var n = 1
                while (target.exists()) {
                    val dot = fileName.lastIndexOf('.')
                    val base = if (dot > 0) fileName.substring(0, dot) else fileName
                    val ext = if (dot > 0) fileName.substring(dot) else ""
                    target = java.io.File(downloads, "$base ($n)$ext")
                    n++
                }
                target.outputStream().use { it.write(bytes) }
                savedUri = target.toURI().toString()
                android.media.MediaScannerConnection.scanFile(
                    this, arrayOf(target.absolutePath), arrayOf(baseMime), null
                )
            }

            val completedUri = savedUri ?: throw IllegalStateException("Download location was not created")
            PhormiDownloadEngine.recordExternalCompleted(
                context = this,
                sourceUrl = sourceUrl,
                title = fileName,
                mimeType = baseMime,
                category = PhormiDownloadSupport.category(fileName, baseMime),
                localUri = completedUri,
                total = bytes.size.toLong()
            )

            Toast.makeText(this, "Download complete: $fileName", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateContextMenu(
        menu: ContextMenu, v: View, menuInfo: ContextMenu.ContextMenuInfo?
    ) {
        super.onCreateContextMenu(menu, v, menuInfo)
        // Cleared before the WebView check, so a menu that belongs to something else
        // cannot reuse the tab the previous menu was opened on.
        contextMenuTabId = -1
        if (v !is WebView) return
        val result = v.hitTestResult
        contextMenuUrl = null
        contextMenuIsImage = false
        // Remember the page the menu belongs to: "Open in new tab" puts the new tab in
        // that page's group, and a menu that did not know its own tab could not.
        contextMenuTabId = tabs.firstOrNull { it.webView === v }?.id ?: -1
        when (result.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                contextMenuUrl = result.extra
                menu.setHeaderTitle(contextMenuUrl?.take(50) ?: "Link")
                menu.add(0, MENU_OPEN, 0, "Open here")
                menu.add(0, MENU_OPEN_NEW_TAB, 1, "Open in new tab")
                menu.add(0, MENU_OPEN_BACKGROUND_TAB, 2, "Open in background tab")
                menu.add(0, MENU_OPEN_GHOST_TAB, 3, "Open in Ghost tab")
                menu.add(0, MENU_COPY, 4, "Copy link")
                menu.add(0, MENU_DOWNLOAD, 5, "Download link")
            }
            WebView.HitTestResult.IMAGE_TYPE -> {
                contextMenuUrl = result.extra
                contextMenuIsImage = true
                menu.setHeaderTitle("Image")
                menu.add(0, MENU_OPEN, 0, "Open image here")
                menu.add(0, MENU_OPEN_NEW_TAB, 1, "Open image in new tab")
                menu.add(0, MENU_OPEN_BACKGROUND_TAB, 2, "Open image in background tab")
                menu.add(0, MENU_OPEN_GHOST_TAB, 3, "Open image in Ghost tab")
                menu.add(0, MENU_COPY, 4, "Copy image URL")
                menu.add(0, MENU_DOWNLOAD, 5, "Download image")
            }
        }
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        val url = contextMenuUrl ?: return super.onContextItemSelected(item)
        when (item.itemId) {
            MENU_OPEN -> {
                activeWebView()?.let { navigateTopLevel(it, url) }
                return true
            }
            MENU_OPEN_NEW_TAB -> {
                createNewTab(url, inheritedFrom = contextMenuTabId)
                return true
            }
            MENU_OPEN_BACKGROUND_TAB -> {
                createNewTab(url, activate = false, inheritedFrom = contextMenuTabId)
                Toast.makeText(this, "Opened in a background tab", Toast.LENGTH_SHORT).show()
                return true
            }
            MENU_OPEN_GHOST_TAB -> {
                createGhostTab(url)
                return true
            }
            MENU_COPY -> {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("url", url))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                return true
            }
            MENU_DOWNLOAD -> {
                startDownload(url, null, if (contextMenuIsImage) "image/*" else null)
                return true
            }
        }
        return super.onContextItemSelected(item)
    }

    private fun updateBrowserLockLabel(view: TextView) {
        val enabled = ::prefs.isInitialized && prefs.getBoolean(KEY_BROWSER_LOCK, false)
        view.text = if (enabled) "🔒 Browser Lock: On" else "🔓 Browser Lock: Off"
    }

    private fun toggleBrowserLock(view: TextView) {
        val enabled = prefs.getBoolean(KEY_BROWSER_LOCK, false)
        if (enabled) {
            prefs.edit().putBoolean(KEY_BROWSER_LOCK, false).apply()
            browserUnlockedThisSession = true
            updateBrowserLockLabel(view)
            Toast.makeText(this, "Browser Lock disabled", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit().putBoolean(KEY_BROWSER_LOCK, true).apply()
        updateBrowserLockLabel(view)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Browser Lock method")
            .setItems(arrayOf("Device security / biometrics", "Create a Phormi PIN")) { _, which ->
                if (which == 0) {
                    prefs.edit().putString(BrowserLockManager.PREF_METHOD, BrowserLockManager.METHOD_DEVICE).apply()
                    authenticateBrowserLock()
                } else {
                    promptCreatePin()
                }
            }
            .setOnCancelListener {
                prefs.edit().putBoolean(KEY_BROWSER_LOCK, false).apply()
                updateBrowserLockLabel(view)
            }
            .show()
    }

    private fun authenticateBrowserLock() {
        browserLockManager.authenticate(
            onSuccess = {
                browserUnlockedThisSession = true
                runOnUiThread { removeBrowserLockOverlay() }
            },
            onFailure = {
                browserUnlockedThisSession = false
                runOnUiThread { showBrowserLockOverlay() }
            }
        )
    }

    private fun showBrowserLockOverlay() {
        hideKeyboardPagePointer()
        if (browserLockOverlay != null || isFinishing) return
        val root = findViewById<FrameLayout>(R.id.browser_lock_overlay_host) ?: return
        root.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root.isClickable = true
        root.isFocusable = true
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(36.dp(), 36.dp(), 36.dp(), 36.dp())
            setBackgroundColor(PhormiUiColors.background(this@MainActivity))
        }
        val title = TextView(this).apply {
            text = "Phormi is locked"
            setTextColor(PhormiUiColors.text(this@MainActivity))
            textSize = 24f
            gravity = android.view.Gravity.CENTER
        }
        val message = TextView(this).apply {
            text = "Authenticate with your device security to continue."
            setTextColor(PhormiUiColors.secondary(this@MainActivity))
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 12.dp(), 0, 24.dp())
        }
        val retry = TextView(this).apply {
            text = "Unlock with device security"
            gravity = android.view.Gravity.CENTER
            setTextColor(PhormiUiColors.onAccent(this@MainActivity))
            textSize = 16f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(PhormiUiColors.accent(this@MainActivity))
                cornerRadius = 24.dp().toFloat()
            }
            setPadding(24.dp(), 14.dp(), 24.dp(), 14.dp())
            setOnClickListener { authenticateBrowserLock() }
        }
        val pin = TextView(this).apply {
            text = "Unlock with Phormi PIN"
            gravity = android.view.Gravity.CENTER
            setTextColor(PhormiUiColors.accent(this@MainActivity))
            textSize = 14f
            setPadding(24.dp(), 18.dp(), 24.dp(), 10.dp())
            setOnClickListener { promptPinUnlock() }
        }
        overlay.addView(title, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(message, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(retry, LinearLayout.LayoutParams(-2, -2))
        overlay.addView(pin, LinearLayout.LayoutParams(-2, -2))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        browserLockOverlay = overlay
    }

    private fun promptPinUnlock() {
        if (!browserLockManager.isPinConfigured(prefs)) {
            promptCreatePin()
            return
        }
        val input = EditText(this).apply {
            hint = "Phormi PIN"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setSingleLine(true)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Unlock Phormi")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unlock") { _, _ ->
                if (browserLockManager.verifyPin(prefs, input.text.toString())) {
                    browserUnlockedThisSession = true
                    removeBrowserLockOverlay()
                } else Toast.makeText(this, browserLockManager.pinFailureMessage(prefs), Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun promptCreatePin() {
        val input = EditText(this).apply {
            hint = "8–64 digit PIN"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(android.text.InputFilter.LengthFilter(PhormiPinVerifier.MAX_PIN_LENGTH))
            setSingleLine(true)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Create Phormi PIN")
            .setMessage("Use 8–64 digits. Phormi stores a salted, slow verifier and temporarily delays repeated guesses. Device security remains available as the recovery method.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                if (browserLockManager.setPin(prefs, input.text.toString())) {
                    browserUnlockedThisSession = true
                    removeBrowserLockOverlay()
                    Toast.makeText(this, "Phormi PIN enabled", Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this, "Use 8–64 digits", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun removeBrowserLockOverlay() {
        val root = findViewById<FrameLayout>(R.id.browser_lock_overlay_host) ?: return
        browserLockOverlay?.let { root.removeView(it) }
        browserLockOverlay = null
        root.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root.isClickable = false
        root.isFocusable = false
    }

    override fun onPause() {
        PhormiBrowserPointerBridge.detach(this)
        searchSuggestions.forEach { it.dismissAndCancel() }
        // A sheet left open behind another window would leak it on return.
        menuPopup?.dismiss()
        menuPopup = null
        browserAiForeground = false
        downloadBadgeHandler.removeCallbacks(downloadBadgePoll)
        // Persist both browser state and website sessions when the app leaves the foreground.
        saveTabsImmediate(true)
        CookieManager.getInstance().flush()
        super.onPause()
    }


    override fun onSaveInstanceState(outState: Bundle) {
        saveTabsImmediate(true)
        super.onSaveInstanceState(outState)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT >= 26 && customView != null && !isInPictureInPictureMode) {
            runCatching { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            findViewById<View>(R.id.top_toolbar)?.visibility = View.GONE
            findViewById<View>(R.id.bottom_toolbar)?.visibility = View.GONE
            updateDownloadBadge()
        } else if (customView == null && !splitChromeLocked) {
            findViewById<View>(R.id.top_toolbar)?.visibility = View.VISIBLE
            updateHomeChromeVisibility()
        }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Real pressure outranks the warm-page grace window: free memory now.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            enforceTabBudget(1, honourGrace = false)
        }
    }

    override fun onDestroy() {
        PhormiTabOverviewClose.detach(this)
        searchSuggestions.forEach { it.dismissAndCancel() }
        blobDownloads.toList().forEach { it.abort("Download interrupted") }
        blobDownloads.clear()
        budgetWork?.let(memoryHandler::removeCallbacks)
        discardChecks.clear()
        tabSaveRunnable?.let(tabSaveHandler::removeCallbacks)
        tabSaveRunnable = null
        synchronized(unifiedSearchLock) {
            unifiedSearchGeneration.incrementAndGet()
            unifiedSearchFutures.values.flatten().forEach { it.cancel(true) }
            unifiedSearchFutures.clear()
            unifiedSearchGenerations.clear()
        }
        unifiedSearchExecutor.shutdownNow()
        rendererCrashCounts.clear()
        rendererCrashTimes.clear()
        sitePermissions.cancel()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        runCatching { exitFullscreenVideo() }
        tabs.toList().forEach { tab ->
            tab.webView?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                runCatching { unregisterForContextMenu(view); view.stopLoading(); view.destroy() }
            }
        }
        tabs.clear()
        PhormiBrowserPerformance.clearAll()
        CookieManager.getInstance().flush()
        super.onDestroy()
    }

    private fun dataSaverMode(): String = prefs.getString(PhormiDataSaver.KEY_MODE, PhormiDataSaver.OFF) ?: PhormiDataSaver.OFF

    /**
     * Applies the data-saver settings to one WebView. Called on creation and on resume,
     * so a mode change reaches every tab without a restart.
     */
    @Suppress("DEPRECATION")
    private fun applyDataSaverTo(webView: WebView, userAskedForFreshCopy: Boolean = false) {
        val saver = PhormiDataSaver.settings(dataSaverMode())
        // A stale-but-usable copy beats a blank page when the network is poor, but never
        // when the user just asked for a fresh one.
        val cacheMode = if (PhormiDataSaver.preferCache(saver, userAskedForFreshCopy)) {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        } else {
            WebSettings.LOAD_DEFAULT
        }
        webView.settings.apply {
            this.cacheMode = cacheMode
            mediaPlaybackRequiresUserGesture = saver.mediaGestureRequired
        }
        // The image block is a document-start script, so it must be removable: without
        // ScriptHandler.remove() a WebView that once had the block would keep hiding
        // images after the user switched back to Off or Standard. register() and
        // unregister() are symmetric so that cannot happen.
        if (saver.blockImages) registerImageBlock(webView) else unregisterImageBlock(webView)
    }

    /** Install the image-block script once per WebView, keeping its handler. */
    private fun registerImageBlock(webView: WebView) {
        if (imageBlockHandlers.containsKey(webView)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            val handler = WebViewCompat.addDocumentStartJavaScript(
                webView, PhormiDataSaver.imageBlockScript(), setOf("*")
            )
            imageBlockHandlers[webView] = handler
        }
    }

    /** Undo the block, so switching the saver off really stops hiding images. */
    private fun unregisterImageBlock(webView: WebView) {
        val handler = imageBlockHandlers.remove(webView) ?: return
        runCatching { handler.remove() }
    }

    /**
     * A valid 1x1 transparent PNG. Returning real image bytes instead of a generic error
     * keeps pages from rendering a broken-image icon and from retrying the request.
     */
    private fun blockedImageResponse(): android.webkit.WebResourceResponse {
        val onePixel = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
            0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
            0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00, 0x05,
            0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
        )
        return android.webkit.WebResourceResponse(
            "image/png", null, java.io.ByteArrayInputStream(onePixel)
        )
    }

    private fun applyLiveWebSettings(webView: WebView) {
        webView.settings.apply {
            textZoom = PhormiBrowserPreferences.textZoom(this@MainActivity)
            javaScriptEnabled = prefs.getBoolean(PhormiBrowserPreferences.JAVASCRIPT, true)
            mixedContentMode = if (prefs.getBoolean("security_mixed_content", false))
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE else WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        applyDataSaverTo(webView)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, prefs.getBoolean("security_third_party_cookies", true))
    }

    @SuppressLint("WrongConstant")
    private fun configureWebView(webView: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, PhormiTabMemoryPolicy.INSTALL_DIRTY_TRACKER, setOf("*"))
        }
        // Data saver (cache mode, autoplay, image block) lives in one helper so the live
        // path and the creation path cannot drift apart again.
        applyDataSaverTo(webView)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            webView.setRendererPriorityPolicy(
                WebView.RENDERER_PRIORITY_IMPORTANT,
                true
            )
        }
        // Resolved once, outside the settings block: the same answer decides the user
        // agent, the layout algorithm and whether the desktop layout script is installed.
        val desktop = isDesktopModeFor(webView.url.orEmpty())
        webView.settings.apply {
            javaScriptEnabled = prefs.getBoolean(PhormiBrowserPreferences.JAVASCRIPT, true)
            domStorageEnabled = true
            databaseEnabled = true
            if (WebViewFeature.isFeatureSupported(WebViewFeature.COOKIE_INTERCEPT)) {
                runCatching { WebSettingsCompat.setCookiesIncludedInShouldInterceptRequest(this, true) }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
                runCatching { WebSettingsCompat.setBackForwardCacheEnabled(this, true) }
            }
            setGeolocationEnabled(true)
            textZoom = PhormiBrowserPreferences.textZoom(this@MainActivity)
            mixedContentMode = if (prefs.getBoolean("security_mixed_content", false)) {
                android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            } else {
                android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            // Let sites that use target="_blank" behave like a real browser tab.
            setSupportMultipleWindows(true)
            setAllowFileAccess(false)
            setAllowContentAccess(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = desktopUserAgent(desktop)
            // Wide viewport plus overview scaling for every page: a desktop layout fits the
            // screen instead of needing immediate horizontal scrolling, and a mobile page's
            // own device-width viewport is unaffected by it. applyDesktopMode() keeps the
            // same pair, so the two paths cannot drift apart.
            useWideViewPort = true
            loadWithOverviewMode = true
            layoutAlgorithm = if (desktop) WebSettings.LayoutAlgorithm.NORMAL
            else WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            applyDesktopUserAgentMetadata(this, desktop)
        }
        if (desktop) registerDesktopViewport(webView)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): android.webkit.WebResourceResponse? {
                val mainFrameUrl = request?.takeIf { it.isForMainFrame }?.url?.toString()
                if (!mainFrameUrl.isNullOrBlank() && PhormiNetworkPolicy.isCleartext(mainFrameUrl) &&
                    !networkReach(mainFrameUrl).allowed) {
                    val blockedView = view
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && blockedView != null && tabs.any { it.webView === blockedView }) {
                            handleBlockedMainFrameRequest(blockedView, mainFrameUrl)
                        }
                    }
                    // This callback runs before WebView opens the socket. Return a local empty
                    // response while the user decides; redirects are checked here too.
                    return android.webkit.WebResourceResponse(
                        "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                val localSearch = request?.takeIf { it.isForMainFrame }?.url?.takeIf {
                    PhormiSearchHistory.isLocalSearchUrl(it.toString())
                }
                if (localSearch != null) {
                    val localUrl = localSearch.toString()
                    val owner = tabs.firstOrNull { it.webView === view }
                    val cached = owner?.searchDocuments?.get(localUrl)
                    if (cached != null) {
                        owner?.renderedSearchHtml = cached
                        return android.webkit.WebResourceResponse(
                            "text/html", "UTF-8",
                            java.io.ByteArrayInputStream(cached.toByteArray(Charsets.UTF_8))
                        )
                    }
                    val q = PhormiSearchHistory.queryFromUrl(localUrl)
                    if (!q.isNullOrBlank()) {
                        // Process death or LRU eviction can leave a restorable history URL
                        // without its in-memory document. Reconstruct it locally; never
                        // resolve phormi.local on the network.
                        val loading = unifiedSearchHtml(q, emptyList(), true, 0, PhormiSearchProviders.all.size)
                        owner?.searchDocuments?.put(PhormiSearchHistory.searchUrl(q), loading)
                        owner?.renderedSearchHtml = loading
                        runOnUiThread {
                            if (view != null && tabs.any { it.webView === view } && view == activeWebView()) runUnifiedSearch(q)
                        }
                        return android.webkit.WebResourceResponse(
                            "text/html", "UTF-8",
                            java.io.ByteArrayInputStream(loading.toByteArray(Charsets.UTF_8))
                        )
                    }
                    return android.webkit.WebResourceResponse(
                        "text/html", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                // Text only must refuse image requests before they are downloaded.
                // blockNetworkImage is deprecated and inert since API 30, so relying on
                // it hid the images while still paying for the bytes.
                if (request != null && PhormiDataSaver.blocksImageRequest(
                        dataSaverMode(), request.url?.toString(), request.isForMainFrame
                    )
                ) return blockedImageResponse()
                request?.url?.toString()?.let {
                    PhormiDownloadEngine.rememberWebRequestHeaders(it, request.requestHeaders)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                val targetUri = request?.url ?: return false
                val target = targetUri.toString()
                if (target.isBlank()) return false
                val scheme = targetUri.scheme?.lowercase(Locale.US).orEmpty()
                // The generated Phormi Search document uses a local origin. A "Refresh
                // results" link is an explicit request for fresh provider data; it must
                // not be handed to WebView as a real (and non-existent) navigation.
                if (PhormiSearchHistory.isLocalSearchUrl(target)) {
                    val q = PhormiSearchHistory.queryFromUrl(target)
                    // An explicit Refresh link always asks for fresh provider data.
                    // A gestured /search navigation is a new/refined search. A non-gestured
                    // /search navigation is Back/Forward or a restored history entry: let
                    // shouldInterceptRequest serve the cached document instead of refetching.
                    if (!q.isNullOrBlank() && (PhormiSearchHistory.isRefreshUrl(target) || request?.hasGesture() == true)) {
                        runUnifiedSearch(q)
                        return true
                    }
                    return false
                }
                // Reconcile desktop/mobile before an ordinary link navigation commits.
                // Omnibox/new-tab paths already do this; link clicks and cross-host
                // redirects must not inherit the previous site's UA/viewport by accident.
                if (view != null && request?.isForMainFrame == true && (scheme == "http" || scheme == "https")) {
                    ensureDesktopModeFor(view, target)
                }
                val host = PhormiSiteLockManager.normalizeHost(target)
                if (host != null) {
                    val sourceTabId = tabs.firstOrNull { it.webView === view }?.id ?: activeTabId
                    firstSiteLock(target, sourceTabId)?.let { lock ->
                        pendingLockedNavigationUrl = target
                        pendingLockedScopeType = lock.scopeType
                        pendingLockedScopeId = lock.scopeId
                        showSiteUnlockDialog(host)
                        return true
                    }
                }
                // Site-lock challenges take precedence; consent reloads are app-initiated
                // and would otherwise skip the subsequent WebView navigation callback.
                if (request?.isForMainFrame == true && scheme == "http" && !networkReach(target).allowed) {
                    if (view != null) requestLoadUrl(view, target)
                    return true
                }
                // File access is disabled in WebSettings, so allowing file: navigation
                // was contradictory. javascript: navigation is never a legitimate page
                // URL. data:/blob: are kept because web apps use them for downloads.
                if (scheme == "javascript" || scheme == "file") {
                    Toast.makeText(this@MainActivity, "Blocked unsafe $scheme link", Toast.LENGTH_SHORT).show()
                    return true
                }
                if (scheme.isBlank() || scheme == "http" || scheme == "https" ||
                    scheme == "data" || scheme == "blob") {
                    if (request?.isForMainFrame == true) tabs.firstOrNull { it.webView === view }?.networkErrorUrl = null
                    return false
                }

                // Browser schemes such as mailto:, tel:, geo:, intent:, and custom
                // app links belong to Android's external intent system, not WebView.
                return try {
                    val external = if (scheme == "intent") {
                        Intent.parseUri(target, Intent.URI_INTENT_SCHEME).apply {
                            addCategory(Intent.CATEGORY_BROWSABLE)
                        }
                    } else {
                        Intent(Intent.ACTION_VIEW, targetUri).apply { addCategory(Intent.CATEGORY_BROWSABLE) }
                    }
                    startActivity(external)
                    true
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No app can open this link.", Toast.LENGTH_SHORT).show()
                    true
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && view != null && tabs.any { it.webView === view }) {
                    if (view == activeWebView()) swipeRefresh?.isRefreshing = false
                    val description = error?.description?.toString()?.trim().orEmpty()
                    val failedUrl = request.url?.toString().orEmpty()
                    if (failedUrl.startsWith("http", true)) {
                        // A full-page error surface with a retry action, not a toast
                        // over a blank white screen.
                        showNetworkErrorPage(view, failedUrl, description.ifBlank { "The page could not be loaded." })
                    }
                    updateNavButtons()
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: android.webkit.WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && view != null && view == activeWebView()) {
                    swipeRefresh?.isRefreshing = false
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) {
                        val pageUrl = request?.url?.toString().orEmpty()
                        val key = "$pageUrl|$code"
                        val now = System.currentTimeMillis()
                        if (key != lastHttpErrorKey || now - lastHttpErrorAt > 30_000L) {
                            lastHttpErrorKey = key
                            lastHttpErrorAt = now
                            val message = when (code) {
                                400 -> "The server rejected this page request (HTTP 400 Bad Request)."
                                401 -> "This page requires authentication (HTTP 401 Unauthorized)."
                                403 -> "The server refused this page request (HTTP 403 Forbidden)."
                                404 -> "This page was not found (HTTP 404 Not Found)."
                                408 -> "The server timed out (HTTP 408 Request Timeout)."
                                429 -> "The server is rate-limiting this page (HTTP 429 Too Many Requests)."
                                500 -> "The website reported an internal server error (HTTP 500)."
                                502 -> "The website's gateway reported an error (HTTP 502 Bad Gateway)."
                                503 -> "The website is temporarily unavailable (HTTP 503 Service Unavailable)."
                                504 -> "The website's gateway timed out (HTTP 504 Gateway Timeout)."
                                else -> "The page request failed (HTTP $code)."
                            }
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                // Never carry a held pointer gesture across a navigation in the same WebView.
                if (view === activeWebView()) hideKeyboardPagePointer()
                val owner = tabs.firstOrNull { it.webView === view }
                if (owner?.deferredUrl != null) return
                val errorDocument = PhormiTabErrorPolicy.isErrorCallback(owner?.networkErrorUrl, url)
                if (!errorDocument && !url.isNullOrBlank()) owner?.networkErrorUrl = null
                // A blocked main-frame request is answered with an empty local response, so that
                // start is not a page: it must neither end the resume in progress nor drop the
                // snapshot that is the way back to the page.
                val awaitingDecision = awaitingCleartextDecision(url)
                if (owner != null &&
                    PhormiTabResumePolicy.endsTheResume(owner.resumingUrl, awaitingDecision)
                ) owner.resumingUrl = null
                if (!awaitingDecision) owner?.savedState = null
                if (!errorDocument && !url.isNullOrBlank()) owner?.let { started ->
                    started.lastKnownUrl = url
                    if (started.searchQuery == null) started.title = PhormiTabOverview.displayTitle(null, url)
                    refreshTabIdentity(started)
                }
                owner?.documentEpoch = (owner?.documentEpoch ?: 0) + 1
                owner?.hasDeviceAccess = false
                view?.let { sitePermissions.cancel(it) }
                if (!errorDocument && view === activeWebView() && !urlBar.hasFocus() && url != NEW_TAB_URL && !url.orEmpty().startsWith("https://phormi.local/")) urlBar.setText(url.orEmpty())
                tabs.find { it.webView === view }?.let { PhormiBrowserPerformance.start(it.id) }
                if (view != null && view === pendingCacheRestoreFor?.get()) {
                    pendingCacheRestoreFor = null
                    applyDataSaverTo(view)
                }
                super.onPageStarted(view, url, favicon)
                if (view == activeWebView()) updateSiteSecurityIndicator()
                val target = url.orEmpty()
                val startedTab = tabs.firstOrNull { it.webView === view }
                if (PhormiSearchHistory.isSearchUrl(target)) {
                    val restoredQuery = PhormiSearchHistory.queryFromUrl(target)
                    startedTab?.searchQuery = restoredQuery
                    startedTab?.lastSearchHtml = startedTab?.searchDocuments?.get(PhormiSearchHistory.searchUrl(restoredQuery.orEmpty()))
                    if (view === activeWebView() && !urlBar.hasFocus() && restoredQuery != null) urlBar.setText(restoredQuery)
                } else if (view != null && target.startsWith("http", true) &&
                    !target.startsWith("https://phormi.local/")) {
                    startedTab?.searchQuery = null
                } else if (target == NEW_TAB_URL || target == "about:blank") {
                    startedTab?.searchQuery = null
                }
                // Flicker fix: desktop mode now applied *before* loadUrl (navigate/createNewTab),
                // not mid-navigation. Changing UA/textZoom here caused a re-layout flash on every URL.
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                error: android.net.http.SslError?
            ) {
                handler?.cancel()
                if (view == activeWebView()) AlertDialog.Builder(this@MainActivity)
                    .setTitle("Connection blocked")
                    .setMessage("The certificate for ${error?.url ?: view?.url.orEmpty()} could not be verified. No insecure exception was allowed. Check the address and your device clock, or contact the website owner.")
                    .setPositiveButton("Close", null).show()
            }

            // SafeBrowsingResponse and the threat constants arrived in API 27,
            // while the app still supports API 26. WebView only invokes this
            // callback on 27+, so the guard makes the older platform safe and
            // the annotation tells lint the API-27 references are intentional.
            @SuppressLint("NewApi")
            override fun onSafeBrowsingHit(
                view: WebView?,
                request: WebResourceRequest?,
                threatType: Int,
                callback: android.webkit.SafeBrowsingResponse?
            ) {
                if (android.os.Build.VERSION.SDK_INT < 27) return
                // Take the safe action immediately, then explain it with real detail
                // instead of a transient toast.
                if (android.os.Build.VERSION.SDK_INT >= 27) callback?.backToSafety(true)
                else view?.stopLoading()
                val threat = when (threatType) {
                    WebViewClient.SAFE_BROWSING_THREAT_MALWARE -> "malware"
                    WebViewClient.SAFE_BROWSING_THREAT_PHISHING -> "phishing"
                    WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE -> "unwanted software"
                    else -> "an unsafe site"
                }
                runOnUiThread {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Unsafe page blocked")
                        .setMessage("Google Safe Browsing reports $threat on this page, so Phormi returned you to safety.\n\n${request?.url?.toString().orEmpty()}")
                        .setPositiveButton("OK", null)
                        .setCancelable(false)
                        .show()
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                if (view == null) return true
                val tab = tabs.firstOrNull { it.webView === view } ?: return true
                val tabId = tab.id
                val oldUrl = tab.currentUrl.takeIf { it.isNotBlank() && it != NEW_TAB_URL }
                val profile = tab.profileName
                val ghost = tab.isGhost
                val created = tab.createdAt
                val index = tabs.indexOf(tab)
                val previousActiveId = activeTabId
                val now = System.currentTimeMillis()
                val previousCrash = rendererCrashTimes[tabId] ?: 0L
                val crashCount = if (detail?.didCrash() == true && now - previousCrash < 60_000L) {
                    (rendererCrashCounts[tabId] ?: 0) + 1
                } else 1
                rendererCrashTimes[tabId] = now
                rendererCrashCounts[tabId] = crashCount

                val wasInSplit = splitMode && (splitTopTabId == tabId || splitBottomTabId == tabId)
                if (wasInSplit) {
                    splitMode = false
                    splitTopTabId = -1
                    splitBottomTabId = -1
                    splitContainer.visibility = View.GONE
                    moveTabWebViewToHost(previousActiveId, webViewContainer)
                }
                (view.parent as? ViewGroup)?.removeView(view)
                runCatching { unregisterForContextMenu(view) }
                runCatching { view.stopLoading(); view.destroy() }
                tabStripContainer.removeView(tab.chipView)
                tabs.remove(tab)
                PhormiBrowserPerformance.clear(tabId)

                // Android explicitly warns against immediately reloading a page that
                // just crashed a renderer. After repeated crashes, keep the tab alive
                // but fall back to a blank page instead of creating a crash loop.
                val safeRecoveryUrl = if (detail?.didCrash() == true && crashCount >= 2) NEW_TAB_URL else (oldUrl ?: NEW_TAB_URL)
                createNewTab(safeRecoveryUrl, profile, forceGhost = ghost, requestedId = tabId, requestedCreatedAt = created)
                val replacement = tabs.lastOrNull { it.id == tabId }
                if (replacement != null) {
                    tabs.remove(replacement)
                    tabs.add(index.coerceIn(0, tabs.size), replacement)
                }
                if (previousActiveId != tabId && tabs.any { it.id == previousActiveId }) switchToTab(previousActiveId)
                if (safeRecoveryUrl == NEW_TAB_URL && oldUrl != null) {
                    Toast.makeText(this@MainActivity, "The page renderer crashed repeatedly; the tab was reset safely.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "A page renderer stopped unexpectedly; the tab was recovered.", Toast.LENGTH_LONG).show()
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                    if (tabs.firstOrNull { it.webView === view }?.deferredUrl != null) return
                    val t = view?.title ?: ""
                    val u = view?.url ?: url ?: ""
                    val tab = tabs.find { it.webView === view }
                    val errorDocument = PhormiTabErrorPolicy.isErrorCallback(tab?.networkErrorUrl, url) ||
                        PhormiTabErrorPolicy.isErrorCallback(tab?.networkErrorUrl, u)
                    if (!errorDocument && tab != null && !tab.isGhost && tab.searchQuery == null &&
                        (u.startsWith("https://") || u.startsWith("http://"))) {
                        HistoryActivity.record(this@MainActivity, t, u)
                    }

                if (view != null) reapplyDesktopViewport(view)
                // A provider may finish while the initial local search navigation is still
                // committing. If the served document is older than the latest render, reload
                // the same history entry once instead of pushing a new one.
                if (tab != null && PhormiSearchHistory.isSearchUrl(u) && tab.searchQuery != null) {
                    val latest = tab.lastSearchHtml
                    if (latest != null && latest != tab.renderedSearchHtml) {
                        tab.searchDocuments.put(PhormiSearchHistory.searchUrl(tab.searchQuery.orEmpty()), latest)
                        view?.reload()
                    }
                }
                super.onPageFinished(view, url)
                if (view == activeWebView()) {
                    swipeRefresh?.isRefreshing = false
                    updateStartPageVisibility()
                    // Do not let an old/current page completion overwrite text while
                    // the user is actively editing the unified URL/search field. WebView can
                    // finish a previous navigation after the user has already started typing;
                    // replacing the field here made it look as if Phormi jumped back to an old tab.
                    if (!urlBar.hasFocus()) {
                        val query = tabs.firstOrNull { it.webView === view }?.searchQuery
                        if (query != null) urlBar.setText(query)
                        else urlBar.setText(tabs.firstOrNull { it.webView === view }?.currentUrl
                            ?.takeIf { address -> address != NEW_TAB_URL }.orEmpty())
                    }
                    updateNavButtons()
                    updateFavoriteButton()
                    updateSiteSecurityIndicator()
                }
                tabs.find { it.webView === view }?.let { finished ->
                    if (!errorDocument && u.isNotBlank()) finished.lastKnownUrl = u
                    if (!errorDocument) finished.title = PhormiTabOverview.displayTitle(t.ifBlank { finished.title }, finished.currentUrl)
                    refreshTabIdentity(finished)
                    PhormiBrowserPerformance.finish(finished.id, u)
                    view?.evaluateJavascript(PhormiTabMemoryPolicy.INSTALL_DIRTY_TRACKER, null)
                    if (finished.savedScrollY > 0) {
                        val y = finished.savedScrollY; finished.savedScrollY = 0
                        view?.post { view.scrollTo(0, y) }
                    }
                }
                saveTabs(); scheduleTabBudget()
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            startDownload(url, contentDisposition, mimeType, userAgent, webView, contentLength)
        }
    }

    private fun buildChromeClient(source: WebView, onTitleChanged: (String?) -> Unit): WebChromeClient {
        return object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) { updatePageProgress(view, newProgress) }
            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                val tab = tabs.firstOrNull { it.webView === view }
                if (tab?.networkErrorUrl == null) onTitleChanged(title)
            }

            /** Thin horizontal load indicator under the omnibox. */

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val sourceTabId = tabs.firstOrNull { it.webView === view }?.id ?: activeTabId
                val wasSplit = splitMode
                val targetPane = when {
                    wasSplit && sourceTabId == splitTopTabId -> splitTopHost
                    wasSplit && sourceTabId == splitBottomTabId -> splitBottomHost
                    else -> null
                }
                val oldPaneTabId = when {
                    wasSplit && sourceTabId == splitTopTabId -> splitTopTabId
                    wasSplit && sourceTabId == splitBottomTabId -> splitBottomTabId
                    else -> -1
                }

                // Popup/new-window requests become normal Phormi tabs. In split view,
                // the new tab replaces the requesting pane rather than being created
                // invisibly in the normal host or stealing the other pane.
                createNewTab(
                    NEW_TAB_URL,
                    requestedProfile = tabs.firstOrNull { it.id == sourceTabId }?.profileName,
                    // A page that opens a window is doing more of the same task, so the
                    // new tab joins the group the requesting page is in.
                    inheritedFrom = sourceTabId
                )
                val newTab = tabs.lastOrNull() ?: return false
                resumeDeferredTab(newTab)
                val newWebView = newTab.webView ?: return false

                if (wasSplit && targetPane != null && oldPaneTabId > 0) {
                    val oldPaneWebView = tabs.firstOrNull { it.id == oldPaneTabId }?.webView
                    oldPaneWebView?.let { old ->
                        (old.parent as? ViewGroup)?.removeView(old)
                        if (webViewContainer.indexOfChild(old) < 0) {
                            webViewContainer.addView(old, FrameLayout.LayoutParams(-1, -1))
                            old.visibility = View.GONE
                        }
                    }
                    if (sourceTabId == splitTopTabId) splitTopTabId = newTab.id
                    if (sourceTabId == splitBottomTabId) splitBottomTabId = newTab.id
                    moveTabWebViewToHost(newTab.id, targetPane)
                    activeTabId = newTab.id
                    setActiveSplitPane(newTab.id)
                }

                transport.webView = newWebView
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                fullscreenOwner = tabs.firstOrNull { it.webView === source }?.id ?: -1
                customView = view
                customViewCallback = callback

                val container = FrameLayout(this@MainActivity).apply {
                    setBackgroundColor(Color.BLACK)
                    addView(
                        view,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                }
                fullscreenContainer = container
                (window.decorView as ViewGroup).addView(
                    container,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                // All fullscreen website content follows the user's rotation setting by
                // default. Only an explicit opt-in overrides the phone's rotation lock.
                requestedOrientation = if (PhormiBrowserPreferences.fullscreenSensorRotation(this@MainActivity)) {
                    ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                } else {
                    // USER respects rotation lock and the device's normal orientation
                    // policy; FULL_USER would explicitly enable all four directions.
                    ActivityInfo.SCREEN_ORIENTATION_USER
                }
                findViewById<View>(R.id.top_toolbar)?.visibility = View.GONE
                findViewById<View>(R.id.bottom_toolbar)?.visibility = View.GONE
                swipeRefresh?.visibility = View.GONE
            }

            override fun onHideCustomView() {
                if (customView != null) exitFullscreenVideo()
            }

            override fun getDefaultVideoPoster(): Bitmap? {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                sitePermissions.requestMedia(source, request)
            }
            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                sitePermissions.cancelled(request)
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: android.webkit.GeolocationPermissions.Callback?) {
                sitePermissions.requestLocation(source, origin, callback)
            }
            override fun onGeolocationPermissionsHidePrompt() { sitePermissions.cancel(source) }

            override fun onShowFileChooser(
                webViewParam: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                fileChooserOwner = tabs.firstOrNull { it.webView === source }?.id ?: -1
                val params = fileChooserParams ?: run {
                    this@MainActivity.filePathCallback = null
                    return false
                }
                val intent = try {
                    params.createIntent().apply {
                        if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    return false
                }
                return try {
                    startActivityForResult(intent, REQ_FILE_CHOOSER)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        sitePermissions.onResult(requestCode)
    }

    /**
     * Public, not protected: instrumentation drives the real menu-result path instead
     * of a re-implementation, so the test cannot drift away from production.
     */
    public override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_WALLPAPER) {
            if (resultCode == Activity.RESULT_OK && data?.data != null) {
                val uri = data.data!!
                try {
                    val takeFlags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    //noinspection WrongConstant
                    if (takeFlags != 0) contentResolver.takePersistableUriPermission(uri, takeFlags)
                } catch (_: SecurityException) { }
                prefs.edit().putString(KEY_WALLPAPER_URI, uri.toString()).apply()
                applyStartPageAppearance()
            }
            return
        }
        if (requestCode == REQ_FILE_CHOOSER) {
            val results = if (resultCode == Activity.RESULT_OK && data != null) {
                val uris = mutableListOf<Uri>()
                data.data?.let { uris.add(it) }
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { if (!uris.contains(it)) uris.add(it) }
                    }
                }
                uris.takeIf { it.isNotEmpty() }?.toTypedArray()
            } else null
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
            return
        }
        if (requestCode == REQ_TABS_OVERVIEW && resultCode == RESULT_OK && data != null) {
            handleTabsOverviewResult(data)
            return
        }

        if (requestCode == REQ_MENU && resultCode == RESULT_OK) {
            handleMenuAction(data?.getStringExtra(MenuActivity.EXTRA_ACTION), data)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    /**
     * Run one browser-menu action.
     *
     * Both menus share this: the full catalogue (`MenuActivity`, which returns the action it
     * was given) and the quick sheet anchored to ⋮. An action therefore behaves the same
     * whichever menu offered it, and neither menu needs its own copy of the dispatch.
     *
     * Only actions a menu can actually emit are listed. The catalogue opens its own screens
     * (help, security, keyboard, environments, groups, settings, notifications, default
     * browser), so a branch here for one of those was unreachable - and an unreachable copy of
     * a live route is how the two drift. `tools/audit_menu.py` checks both directions: every
     * emitted action has a branch, and every branch has an emitter.
     */
    private fun handleMenuAction(action: String?, data: Intent?) {
        when (action) {
            MenuActivity.ACTION_NEW_TAB -> {
                createNewTab(NEW_TAB_URL)
                focusNewTabSearch()
            }
            MenuActivity.ACTION_GHOST -> {
                createGhostTab()
            }
            MenuActivity.ACTION_BROWSER_LOCK -> {
                val enabled = prefs.getBoolean(KEY_BROWSER_LOCK, false)
                prefs.edit().putBoolean(KEY_BROWSER_LOCK, !enabled).apply()
                browserUnlockedThisSession = !enabled
                Toast.makeText(
                    this,
                    if (!enabled) "Browser Lock on" else "Browser Lock off",
                    Toast.LENGTH_SHORT
                ).show()
                if (!enabled) authenticateBrowserLock()
            }
            MenuActivity.ACTION_TABS_RESULT -> data?.let(::handleTabsOverviewResult)
            MenuActivity.ACTION_HOME -> showStartPage()
            MenuActivity.ACTION_BACK -> activeWebView()?.let { navigateBack(it) }
            MenuActivity.ACTION_FORWARD -> activeWebView()?.let { navigateForward(it) }
            MenuActivity.ACTION_REFRESH -> refreshActivePage()
            MenuActivity.ACTION_SAVE_PDF -> saveCurrentPageAsPdf()
            MenuActivity.ACTION_SPLIT_SCREEN -> setSplitMode(!splitMode)
            MenuActivity.ACTION_SITE_LOCK -> showSiteLockDialog()
            MenuActivity.ACTION_FIND -> showFindInPage()
            MenuActivity.ACTION_SHARE -> shareCurrentPage()
            MenuActivity.ACTION_NAVIGATION_LENS -> showNavigationLens()
            MenuActivity.ACTION_OBJECT_ANCHORS -> showObjectAnchors()
            MenuActivity.ACTION_SAME_PAGE_SPLIT -> openSamePageSplit()
            MenuActivity.ACTION_DESKTOP_MODE -> toggleDesktopMode()
            MenuActivity.ACTION_INSTALL_SITE -> addCurrentSiteToHomeScreen()
            MenuActivity.ACTION_FAVORITE -> addCurrentPageToBookmarks()
            MenuActivity.ACTION_KEEP_SCREEN_ON -> {
                val enabled = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
                prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, !enabled).apply()
                applyKeepScreenOn(!enabled)
                Toast.makeText(
                    this,
                    if (!enabled) "Keep screen on: on" else "Keep screen on: off",
                    Toast.LENGTH_SHORT
                ).show()
            }
            MenuActivity.ACTION_THEME -> showAppearanceChooser()
            MenuActivity.ACTION_CLOSE_TAB -> closeTab(activeTabId)
            MenuActivity.ACTION_DATA_SAVER -> showDataSaverChooser()
            MenuActivity.ACTION_TAB_RETENTION -> showTabRetentionChooser()
            MenuActivity.ACTION_PULL_TO_REFRESH -> showPullToRefreshChooser()
            else -> {
                val openUrl = data?.getStringExtra("open_url")
                if (!openUrl.isNullOrBlank()) createNewTab(openUrl)
            }
        }
    }

    private var menuPopup: android.widget.PopupWindow? = null

    /**
     * Open the browser menu as a sheet anchored to the ⋮ button.
     *
     * The full catalogue is a screen of its own: it costs a transition, hides the page behind
     * an opaque background, and getting back out means finding its "Close menu" row. This sheet
     * appears where the thumb already is, keeps the page visible, closes on an outside tap or
     * Back, and leaves the long tail one tap further in ("☰  All browser tools").
     */
    private fun showBrowserMenu(anchor: View) {
        menuPopup?.dismiss()
        val page = activeWebView()
        val url = page?.url.orEmpty()
        val state = PhormiBrowserMenu.State(
            blankPage = currentChromeState().blankPage,
            loading = (page?.progress ?: 100) in 1..99,
            desktopSite = isDesktopModeFor(url),
            canGoForward = page?.canGoForward() == true,
            pageLabel = PhormiBrowserChrome.tabLabel(page?.title, url),
            // The same predicate the toggle itself uses, so the row never offers a switch
            // that tapping it would refuse.
            canToggleDesktop = PhormiDesktopMode.canToggle(url, PhormiSearchHistory.HOST)
        )
        val pageActions = PhormiBrowserMenu.pageActions(state)
        val items = PhormiBrowserMenu.items(state)
        val density = resources.displayMetrics.density
        val onScreen = IntArray(2); anchor.getLocationOnScreen(onScreen)
        val inWindow = IntArray(2); anchor.getLocationInWindow(inWindow)
        // Room left under the button, so the sheet never runs into the navigation bar.
        val availableDp = ((resources.displayMetrics.heightPixels - onScreen[1] - anchor.height - 12 * density) / density).toInt()
        val sheetWidth = minOf(PhormiBrowserMenu.WIDTH_DP.dp(), resources.displayMetrics.widthPixels - 16.dp())
        // The sheet wears the same accent the rest of the chrome does, daily accent included.
        val accent = if (prefs.getBoolean(KEY_DAILY_ACCENT, false)) dailyAccent() else PhormiUiColors.accent(this)

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = PhormiBrowserMenu.PADDING_DP.dp()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(PhormiUiColors.surface(this@MainActivity))
                cornerRadius = 18 * density
                setStroke(1.dp().coerceAtLeast(1), PhormiUiColors.border(this@MainActivity))
            }
        }
        // Header: the sheet says which page it is about to act on.
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_phormi_logo)
                contentDescription = "Phormi"
            }, LinearLayout.LayoutParams(18.dp(), 18.dp()))
            addView(TextView(this@MainActivity).apply {
                text = state.pageLabel
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(PhormiUiColors.secondary(this@MainActivity))
                setPadding(8.dp(), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PhormiBrowserMenu.HEADER_DP.dp()))
        // Page actions first, in round buttons: what to do with this page before where to go.
        val iconRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        pageActions.forEach { action ->
            val button = TextView(this).apply {
                text = action.glyph
                textSize = 17f
                gravity = android.view.Gravity.CENTER
                includeFontPadding = false
                setTextColor(PhormiUiColors.text(this@MainActivity))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(PhormiUiColors.accentSoft(this@MainActivity))
                }
                contentDescription = action.label
                isEnabled = action.enabled
                alpha = if (action.enabled) 1f else 0.4f
                isClickable = true
                isFocusable = true
                setOnClickListener { menuPopup?.dismiss(); runPageAction(action.id) }
            }
            // A square cell keeps the round background a circle rather than an ellipse.
            iconRow.addView(button, LinearLayout.LayoutParams(44.dp(), 44.dp()).apply { setMargins(6.dp(), 0, 6.dp(), 0) })
        }
        sheet.addView(iconRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PhormiBrowserMenu.ICON_ROW_DP.dp()))
        sheet.addView(View(this).apply { setBackgroundColor(PhormiUiColors.border(this@MainActivity)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dp()).apply { setMargins(4.dp(), 4.dp(), 4.dp(), 6.dp()) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.forEach { item ->
            list.addView(TextView(this).apply {
                text = item.label
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = android.view.Gravity.CENTER_VERTICAL
                setTextColor(if (item.action == PhormiBrowserMenu.OPEN_FULL_MENU) accent
                    else PhormiUiColors.text(this@MainActivity))
                // The same row dressing the catalogue uses, so both menus read as one product.
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_menu_item)
                // An inert row still answers "why not?" when TalkBack reads it.
                contentDescription = item.hint ?: item.label.replaceFirst(Regex("^\\S+\\s+"), "")
                isEnabled = item.enabled
                alpha = if (item.enabled) 1f else 0.45f
                isClickable = true
                isFocusable = true
                setOnClickListener { menuPopup?.dismiss(); runMenuAction(item.action) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PhormiBrowserMenu.ROW_TARGET_DP.dp())
                .apply { topMargin = PhormiBrowserMenu.ROW_GAP_DP.dp() })
        }
        val scroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(list)
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            PhormiBrowserMenu.listHeightDp(items.size, availableDp).dp()))

        val popup = android.widget.PopupWindow(sheet, sheetWidth, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            isFocusable = true
            inputMethodMode = android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED
            elevation = 8.dp().toFloat()
            // A background drawable is what lets an outside tap dismiss the sheet.
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        menuPopup = popup
        val left = PhormiBrowserMenu.sheetLeftPx(inWindow[0] + anchor.width, sheetWidth, 8.dp())
        popup.showAsDropDown(anchor, left - inWindow[0], 4.dp())
    }

    /**
     * Say why a page action cannot run, in the same words the menus use for the inert row.
     *
     * The menus dim these rows, but they are not the only way in: the toolbar's favorite
     * button and a returned menu result can both arrive with no page open, and a tap that
     * quietly does nothing reads as a broken browser.
     */
    private fun explainNoPage(action: String) {
        Toast.makeText(
            this,
            PhormiBrowserMenu.pageRowHint(action) ?: "Open a website first.",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun openTabOverview() {
        // Capture the current list before the overview reads it, including from the quick menu.
        saveTabsImmediate(true)
        PhormiTabOverviewClose.attach(this)
        startActivityForResult(Intent(this, TabsOverviewActivity::class.java), REQ_TABS_OVERVIEW)
    }

    /** Route one quick-sheet row: three open a screen of their own, the rest run the dispatcher. */
    private fun runMenuAction(action: String) {
        when (action) {
            PhormiBrowserMenu.OPEN_TAB_OVERVIEW -> openTabOverview()
            // Same request code the catalogue used, so a tapped history row still opens in a tab.
            PhormiBrowserMenu.OPEN_HISTORY ->
                startActivityForResult(Intent(this, HistoryActivity::class.java), REQ_MENU)
            PhormiBrowserMenu.OPEN_DOWNLOADS -> startActivity(Intent(this, DownloadsActivity::class.java))
            PhormiBrowserMenu.OPEN_FULL_MENU -> openFullMenu()
            else -> handleMenuAction(action, null)
        }
    }

    /** The five page actions across the top of the sheet. */
    private fun runPageAction(id: String) {
        when (id) {
            PhormiBrowserMenu.PAGE_RELOAD -> {
                val page = activeWebView()
                if (page != null && page.progress < 100) { page.stopLoading(); updatePageProgress(page, 100) }
                else refreshActivePage()
            }
            PhormiBrowserMenu.PAGE_FAVORITE -> addCurrentPageToBookmarks()
            PhormiBrowserMenu.PAGE_AI ->
                startActivity(Intent(this, AiActivity::class.java).putExtra("target_tab_id", activeTabId))
            PhormiBrowserMenu.PAGE_HOME -> showStartPage()
            PhormiBrowserMenu.PAGE_FORWARD -> activeWebView()?.let { navigateForward(it) }
        }
    }

    /** The full catalogue: every browser tool the quick sheet leaves out. */
    private fun openFullMenu() {
        val menuPage = activeWebView()
        val menuUrl = menuPage?.url.orEmpty()
        startActivityForResult(Intent(this, MenuActivity::class.java).apply {
            // The same predicate the quick sheet dims its rows by, so a row is never live in
            // one menu and a dead tap in the other.
            putExtra(MenuActivity.EXTRA_PAGE_BLANK, currentChromeState().blankPage)
            putExtra(MenuActivity.EXTRA_DESKTOP_ENABLED, isDesktopModeFor(menuUrl))
            putExtra(MenuActivity.EXTRA_CAN_GO_BACK, menuPage?.canGoBack() == true)
            putExtra(MenuActivity.EXTRA_CAN_GO_FORWARD, menuPage?.canGoForward() == true)
        }, REQ_MENU)
    }

    private fun handleTabsOverviewResult(data: Intent) {
            when (data.getStringExtra("action")) {
                "new_tab" -> {
                    pendingOverviewTabId = null
                    createNewTab(NEW_TAB_URL)
                    focusNewTabSearch()
                }
                "select" -> {
                    val tabId = data.getIntExtra("tab_id", -1)
                    tabs.firstOrNull { it.id == tabId }?.let {
                        if (pendingOverviewTabId != null) pendingOverviewTabId = it.id
                        else switchToTab(it.id)
                    }
                }
                "close" -> {
                    val tabId = data.getIntExtra("tab_id", -1)
                    tabs.firstOrNull { it.id == tabId }?.let { closeTab(it.id) }
                }
                "close_many" -> {
                    // Resolve each id at the moment it is closed: closeTab() mutates
                    // the list and can spawn a replacement tab when it empties.
                    val ids = data.getIntArrayExtra("tab_ids") ?: intArrayOf()
                    ids.distinct().forEach { id ->
                        if (tabs.any { it.id == id }) closeTab(id)
                    }
                }
                "toggle_split" -> setSplitMode(!splitMode)
                "assign_group" -> {
                    val groupId = data.getStringExtra("group_id").orEmpty()
                    val tabId = data.getIntExtra("tab_id", -1)
                    if (groupId.isNotBlank() && tabId > 0) {
                        TabGroupManager(this).assignTab(groupId, tabId)
                        refreshGroupLabels(); updateHomeChromeVisibility()
                    }
                }
                "unassign_group" -> {
                    val tabId = data.getIntExtra("tab_id", -1)
                    if (tabId > 0) {
                        TabGroupManager(this).unassignTab(tabId)
                        refreshGroupLabels(); updateHomeChromeVisibility()
                    }
                }
                "assign_group_many" -> {
                    val groupId = data.getStringExtra("group_id").orEmpty()
                    val ids = (data.getIntArrayExtra("tab_ids") ?: intArrayOf()).filter { id -> tabs.any { it.id == id } }
                    if (groupId.isNotBlank() && ids.isNotEmpty()) {
                        TabGroupManager(this).assignTabs(groupId, ids)
                        refreshGroupLabels(); updateHomeChromeVisibility()
                    }
                }
                "unassign_group_many" -> {
                    val ids = (data.getIntArrayExtra("tab_ids") ?: intArrayOf()).filter { id -> tabs.any { it.id == id } }
                    if (ids.isNotEmpty()) {
                        TabGroupManager(this).unassignTabs(ids)
                        refreshGroupLabels(); updateHomeChromeVisibility()
                    }
                }
                "open_group" -> openGroupById(data.getStringExtra("group_id").orEmpty())
                "close_group" -> closeGroupById(data.getStringExtra("group_id").orEmpty())
                "reassign_env" -> {
                    val tabId = data.getIntExtra("tab_id", -1)
                    val profile = data.getStringExtra("profile").orEmpty()
                    if (tabId > 0 && profile.isNotBlank()) reassignTabEnvironment(tabId, profile)
                }
            }
    }

    private fun openGroupById(groupId: String) {
        if (groupId.isBlank()) return
        val group = TabGroupManager(this).groupForId(groupId) ?: return
        val target = group.tabIds.firstOrNull { id -> tabs.any { it.id == id } }
        if (target != null) switchToTab(target)
        else Toast.makeText(this, "${group.name} has no open tabs.", Toast.LENGTH_SHORT).show()
    }

    private fun closeGroupById(groupId: String) {
        if (groupId.isBlank()) return
        val group = TabGroupManager(this).groupForId(groupId) ?: return
        group.tabIds.filter { id -> tabs.any { it.id == id } }.distinct().forEach { id -> closeTab(id) }
        TabGroupManager(this).prune(tabs.map { it.id })
        // The group is empty now, so pruning retires it; every surface has to agree.
        refreshGroupLabels(); updateHomeChromeVisibility()
    }

    fun openAiFromBottom(view: View) {
        startActivity(Intent(this, AiActivity::class.java).putExtra("target_tab_id", activeTabId))
    }

    fun openDownloadsFromBottom(view: View) {
        startActivity(Intent(this, DownloadsActivity::class.java))
    }

    private fun exitFullscreenVideo() {
        val container = fullscreenContainer
        if (container != null) (window.decorView as ViewGroup).removeView(container)
        fullscreenContainer = null
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        // Back to following the phone's own rotation preference. Restoring a captured
        // `unspecified` value used to leave the browser stuck in the video orientation.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        swipeRefresh?.visibility = View.VISIBLE
        if (!isInPictureInPictureMode && !splitChromeLocked) {
            findViewById<View>(R.id.top_toolbar)?.visibility = View.VISIBLE
            updateHomeChromeVisibility()
        }
    }

    override fun onBackPressed() {
        if (customView != null) {
            exitFullscreenVideo()
            return
        }
        val webView = activeWebView()
        if (webView != null) navigateBack(webView)
        else super.onBackPressed()
    }

    /**
     * Two-finger hold to refresh: a deliberate alternative to pull-to-refresh that an
     * ordinary scroll can never trigger, because it needs exactly two still fingers.
     * Nothing is consumed, so pinching a page keeps zooming and a two-finger scroll
     * keeps scrolling.
     */
    private fun trackHoldToRefresh(ev: android.view.MotionEvent) {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                resetHoldGesture()
                holdOriginRaw = android.graphics.PointF(ev.rawX, ev.rawY)
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                val index = ev.actionIndex
                holdStartPoints[ev.getPointerId(index)] =
                    android.graphics.PointF(ev.getX(index), ev.getY(index))
                if (ev.pointerCount == 2 && holdStartedOnPage(ev)) {
                    holdDriftDp = 0f
                    holdToRefresh.begin(android.os.SystemClock.elapsedRealtime())
                    // Fingers held perfectly still send no MOVE events, so the deadline
                    // needs its own tick; re-armed here for each new two-finger hold.
                    tabSaveHandler.removeCallbacks(holdTick)
                    tabSaveHandler.postDelayed(holdTick, PhormiHoldToRefresh.MIN_HOLD_MILLIS)
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!holdToRefresh.tracking) return
                var drift = 0f
                for (i in 0 until ev.pointerCount) {
                    val origin = holdStartPoints[ev.getPointerId(i)] ?: continue
                    drift = maxOf(
                        drift,
                        kotlin.math.hypot(ev.getX(i) - origin.x, ev.getY(i) - origin.y)
                    )
                }
                holdDriftDp = drift / resources.displayMetrics.density
                if (holdToRefresh.check(android.os.SystemClock.elapsedRealtime(), holdDriftDp)) {
                    fireHoldToRefresh()
                }
            }
            android.view.MotionEvent.ACTION_POINTER_UP -> {
                // The hold is over as soon as one of the two fingers leaves.
                if (ev.pointerCount <= 2) resetHoldGesture()
            }
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> resetHoldGesture()
        }
    }

    /**
     * The gesture belongs to the page, not to the toolbar. Screen-space comparison,
     * because `MotionEvent.getX()` is window-relative while a visible rect is global.
     */
    private fun holdStartedOnPage(ev: android.view.MotionEvent): Boolean {
        val host = findViewById<View>(R.id.webview_container) ?: return false
        if (host.width == 0 || host.height == 0) return false
        val bounds = android.graphics.Rect()
        if (!host.getGlobalVisibleRect(bounds)) return false
        // The finger that started the gesture plus the one that just landed.
        val first = holdOriginRaw ?: return false
        if (!bounds.contains(first.x.toInt(), first.y.toInt())) return false
        return bounds.contains(ev.rawX.toInt(), ev.rawY.toInt())
    }

    private fun resetHoldGesture() {
        tabSaveHandler.removeCallbacks(holdTick)
        holdToRefresh.cancel()
        holdStartPoints.clear()
        holdDriftDp = 0f
        holdFired = false
        holdOriginRaw = null
    }

    /** Reload the active page, never the start page or a blank tab. */
    private fun fireHoldToRefresh() {
        if (holdFired) return
        holdFired = true
        // Only a real page can be reloaded; the start page and a blank tab cannot.
        val state = currentChromeState()
        if (state.onHome || state.blankPage || state.fullscreen) return
        refreshActivePage()
        Toast.makeText(this, "Refreshing", Toast.LENGTH_SHORT).show()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        trackHoldToRefresh(ev)
        if (splitMode && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val topLoc = IntArray(2)
            val bottomLoc = IntArray(2)
            splitTopHost.getLocationOnScreen(topLoc)
            splitBottomHost.getLocationOnScreen(bottomLoc)
            when {
                ev.rawY >= topLoc[1] && ev.rawY < topLoc[1] + splitTopHost.height -> setActiveSplitPane(splitTopTabId)
                ev.rawY >= bottomLoc[1] && ev.rawY < bottomLoc[1] + splitBottomHost.height -> setActiveSplitPane(splitBottomTabId)
            }
        }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 3 && customView == null) {
                    threeFingerTracking = true
                    threeFingerStartX = ev.getX(0)
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (threeFingerTracking && ev.pointerCount >= 3) {
                    val dx = ev.getX(0) - threeFingerStartX
                    if (kotlin.math.abs(dx) >= PhormiTabGroupPolicy.SWIPE_THRESHOLD_PX && customView == null) {
                        // Swipe left walks forward through the group, swipe right walks
                        // back, and both wrap: stopping dead at the last member read as a
                        // broken gesture rather than a finished one. The groups come from
                        // the snapshot the browser already holds, so the gesture no longer
                        // re-parses the stored groups once per tab while a finger moves.
                        val target = PhormiTabGroupPolicy.swipeTarget(
                            tabs.map { it.id },
                            groupSnapshot.groupIdByTab,
                            activeTabId,
                            forward = dx < 0
                        )
                        if (target != null) switchToTab(target)
                        threeFingerTracking = false
                    }
                }
            }
            android.view.MotionEvent.ACTION_POINTER_UP,
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> threeFingerTracking = false
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showNavigationLens() {
        val view = activeWebView() ?: return
        PhormiNavigationLens.inspect(view) { objects ->
            runOnUiThread {
                if (objects.isEmpty()) {
                    Toast.makeText(this, "Navigation Lens found no navigable objects.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = objects.map { "${it.kind}: ${it.label.ifBlank { "(unnamed)" }}" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Navigation Lens")
                    .setItems(labels) { _, which ->
                        val selected = objects[which]
                        PhormiNavigationLens.focus(view, selected.locator)
                        AlertDialog.Builder(this)
                            .setTitle(selected.label.ifBlank { "Anchored object" })
                            .setMessage("${selected.kind}\n${selected.href.ifBlank { "Current page" }}")
                            .setPositiveButton("Anchor") { _, _ ->
                                val url = view.url.orEmpty()
                                if (url.isNotBlank()) {
                                    PhormiObjectAnchorStore.add(this, selected.label, url, selected.locator, selected.kind, tabs.find { it.webView === view }?.profileName ?: DEFAULT_PROFILE_NAME)
                                    Toast.makeText(this, "Object anchored", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    }.show()
            }
        }
    }

    private fun showObjectAnchors() {
        val anchors = PhormiObjectAnchorStore.list(this)
        if (anchors.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Object Anchors").setMessage("No anchors saved yet. Open Navigation Lens and anchor a page object.").setPositiveButton("Close", null).show()
            return
        }
        val labels = anchors.map { "${it.label}\n${it.url}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Object Anchors").setItems(labels) { _, which ->
            val anchor = anchors[which]
            createNewTab(anchor.url, anchor.profileName, inheritedFrom = activeTabId)
            val anchorWebView = activeWebView()
            anchorWebView?.postDelayed({
                fun retry(remaining: Int) {
                    if (anchorWebView.url == anchor.url) {
                        PhormiNavigationLens.focus(anchorWebView, anchor.locator) { found ->
                            if (!found && remaining > 0) anchorWebView.postDelayed({ retry(remaining - 1) }, 500)
                            else if (!found) Toast.makeText(this, "This page object has changed or is no longer available.", Toast.LENGTH_SHORT).show()
                        }
                    } else if (remaining > 0) {
                        anchorWebView.postDelayed({ retry(remaining - 1) }, 500)
                    }
                }
                retry(8)
            }, 500)
        }.setNegativeButton("Close", null).show()
    }

    private fun openSamePageSplit() {
        if (splitMode) {
            Toast.makeText(this, "Already in split view", Toast.LENGTH_SHORT).show()
            return
        }
        val source = tabs.find { it.id == activeTabId } ?: return
        val currentUrl = source.currentUrl.takeIf { it.startsWith("http") } ?: return
        val originalId = source.id
        // The same page in a second pane is the same task, so it stays in the group.
        createNewTab(currentUrl, source.profileName, forceGhost = false, inheritedFrom = source.id)
        val duplicateId = activeTabId
        if (duplicateId == originalId || tabs.none { it.id == duplicateId }) return
        splitTopTabId = originalId
        splitBottomTabId = duplicateId
        setSplitMode(true)
    }

    private fun showSiteLockDialog() {
        val tab = tabs.firstOrNull { it.id == activeTabId }
        val view = tab?.webView
        val url = view?.url.orEmpty()
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        if (tab == null || view == null || !url.startsWith("http") || host.isBlank()) {
            explainNoPage(MenuActivity.ACTION_SITE_LOCK)
            return
        }
        val group = TabGroupManager(this).groupForTab(tab.id)
        val scopes = mutableListOf(PhormiSiteLockManager.SCOPE_TAB to "Current tab")
        if (group != null) scopes += PhormiSiteLockManager.SCOPE_GROUP to "Group: ${group.name}"
        if (!tab.profileName.equals(DEFAULT_PROFILE_NAME, ignoreCase = true)) scopes += PhormiSiteLockManager.SCOPE_ENVIRONMENT to "Environment: ${tab.profileName}"

        AlertDialog.Builder(this).setTitle("Site protection for $host")
            .setItems(scopes.map { it.second }.toTypedArray()) { _, which ->
                val scopeType = scopes[which].first
                val scopeId = when (scopeType) {
                    PhormiSiteLockManager.SCOPE_TAB -> tab.id.toString()
                    PhormiSiteLockManager.SCOPE_GROUP -> group?.id.orEmpty()
                    else -> tab.profileName
                }
                val existing = PhormiSiteLockManager.get(this, host, scopeType, scopeId)
                val actions = mutableListOf("15 minutes", "1 hour", "Until removed")
                if (existing != null) actions += "Turn off"
                AlertDialog.Builder(this).setTitle("$host • ${scopes[which].second}")
                    .setItems(actions.toTypedArray()) { _, action ->
                        if (actions[action] == "Turn off") {
                            PhormiSiteLockManager.unlock(this, host, scopeType, scopeId)
                            Toast.makeText(this, "Site protection off", Toast.LENGTH_SHORT).show()
                        } else {
                            val expiry = when (actions[action]) {
                                "15 minutes" -> System.currentTimeMillis() + 15 * 60 * 1000L
                                "1 hour" -> System.currentTimeMillis() + 60 * 60 * 1000L
                                else -> Long.MAX_VALUE
                            }
                            PhormiSiteLockManager.lock(this, host, expiry, scopeType, scopeId)
                            Toast.makeText(this, "Site protection enabled", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
            }.show()
    }

    private fun showSiteUnlockDialog(host: String, onCancelled: () -> Unit = {}) {
        val continueOnce = {
            val url = pendingLockedNavigationUrl
            pendingLockedNavigationUrl = null
            pendingLockedScopeType = PhormiSiteLockManager.SCOPE_TAB
            pendingLockedScopeId = ""
            if (!url.isNullOrBlank()) activeWebView()?.let { navigateTopLevel(it, url, onCancelled) }
        }
        val cancel = {
            pendingLockedNavigationUrl = null
            pendingLockedScopeType = PhormiSiteLockManager.SCOPE_TAB
            pendingLockedScopeId = ""
            onCancelled()
        }
        if (browserLockManager.isPinConfigured(prefs)) {
            val input = EditText(this).apply {
                hint = "Phormi PIN"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
                setSingleLine(true)
            }
            AlertDialog.Builder(this)
                .setTitle("Site protected")
                .setMessage("$host is protected. Unlocking here is one-time; protection stays on.")
                .setView(input)
                .setNegativeButton("Cancel") { _, _ -> cancel() }
                .setOnCancelListener { cancel() }
                .setPositiveButton("Unlock once") { _, _ ->
                    if (browserLockManager.verifyPin(prefs, input.text.toString())) continueOnce()
                    else { cancel(); Toast.makeText(this, browserLockManager.pinFailureMessage(prefs), Toast.LENGTH_SHORT).show() }
                }.show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Site protected")
                .setMessage("$host is protected. Authenticate to continue once.")
                .setNegativeButton("Cancel") { _, _ -> cancel() }
                .setOnCancelListener { cancel() }
                .setPositiveButton("Authenticate") { _, _ -> browserLockManager.authenticate(continueOnce) { cancel() } }
                .show()
        }
    }

    /** Full-page network error surface with a real retry action. */
    private fun showNetworkErrorPage(view: WebView, url: String, detail: String) {
        val safeUrl = Html.escapeHtml(url).replace("'", "&#39;")
        val safeDetail = Html.escapeHtml(detail)
        val bg = cssColor(PhormiUiColors.background(this))
        val text = cssColor(PhormiUiColors.text(this))
        val muted = cssColor(PhormiUiColors.secondary(this))
        val accent = cssColor(PhormiUiColors.accent(this))
        val onAccent = cssColor(PhormiUiColors.onAccent(this))
        val page = """
            <!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>
            <style>body{margin:0;background:$bg;color:$text;font-family:sans-serif;padding:28px}
            h1{font-size:20px;color:$text}p{font-size:14px;line-height:1.5;color:$text}
            .url{font-size:12px;color:$muted;word-break:break-all;margin:12px 0}
            a{display:inline-block;margin-top:18px;padding:11px 16px;border-radius:12px;background:$accent;color:$onAccent;text-decoration:none;font-size:14px}</style>
            </head><body><h1>This page isn't available</h1><p>$safeDetail</p>
            <div class='url'>$safeUrl</div><p>Check your connection, then try again.</p>
            <a href='$safeUrl'>Try again</a></body></html>
        """.trimIndent()
        val tab = tabs.firstOrNull { it.webView === view }
        tab?.networkErrorUrl = url
        tab?.lastKnownUrl = url
        tab?.savedState = null
        // A null base gives the local document an opaque origin; the failed address is
        // only its history URL, not an origin under which injected content can execute.
        view.loadDataWithBaseURL(null, page, "text/html", "UTF-8", url)
    }

    private fun updateSiteSecurityIndicator() {
        val indicator = findViewById<TextView>(R.id.btn_site_info) ?: return
        val page = activeWebView()
        val url = page?.url.orEmpty()
        when {
            url.startsWith("https://phormi.local/") -> {
                indicator.text = "⌕"
                indicator.contentDescription = "Phormi Search results"
                indicator.setTextColor(PhormiUiColors.accent(this))
            }
            url.startsWith("https://") && page?.certificate != null -> {
                indicator.text = "🔒"
                indicator.contentDescription = "Secure HTTPS connection. Tap for site information."
                indicator.setTextColor(PhormiUiColors.success(this))
            }
            url.startsWith("http://") -> {
                // Chrome wording for a real page served without encryption. A LAN page
                // and an internet page both get this honest state.
                indicator.text = "! "
                indicator.contentDescription = "Not secure. This page uses HTTP without encryption. Tap for site information."
                indicator.setTextColor(PhormiUiColors.warning(this))
            }
            else -> {
                indicator.text = "ⓘ"
                indicator.contentDescription = "Site information and connection security"
                indicator.setTextColor(PhormiUiColors.secondary(this@MainActivity))
            }
        }
    }

    /** Chrome-style site information: URL, connection security and per-site choices. */
    private fun showSiteInfo() {
        val view = activeWebView()
        val url = view?.url.orEmpty()
        val secure = url.startsWith("https://") && view?.certificate != null
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().ifBlank { "New tab" }
        val origin = PhormiSitePermissions.secureOrigin(url) ?: PhormiSitePermissions.normalizeOrigin(url)
        val geo = PhormiSitePermissions.decision(sitePermissionStore.read(origin))
        val geoLabel = when (geo) { true -> "Allowed"; false -> "Blocked"; else -> "Ask every time" }
        val message = buildString {
            if (url.startsWith("https://phormi.local/")) {
                append("Phormi Search results are generated on this device from public search-provider pages.")
                append("\n\nConnection: Local results page (no remote site certificate)")
            } else {
                append(if (url.isBlank()) "No page loaded." else url)
                append("\n\nConnection: ")
                val localNetworkLabel = url.startsWith("http://", true) &&
                    PhormiNetworkPolicy.isPrivateHost(host) &&
                    prefs.getBoolean(PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
                append(when {
                    url.isBlank() -> "—"
                    secure -> "HTTPS (encrypted)"
                    localNetworkLabel -> "HTTP (not encrypted; local network)"
                    url.startsWith("http://", true) -> "Not secure (HTTP)"
                    else -> "Not secure (local content or no certificate)"
                })
            }
            append("\nLocation for this site: ").append(geoLabel)
            append("\n\nSite permission decisions are stored on this device only.")
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Site information · $host")
            .setMessage(message)
            .setPositiveButton("Close", null)
            .setNegativeButton("Reload / end access") { _, _ -> sitePermissions.cancel(); view?.reload() }
            .setNeutralButton("Reset site permissions") { _, _ ->
                if (origin.isNotBlank()) {
                    PhormiSitePermissions.forget(origin, sitePermissionStore)
                    sitePermissions.cancel(); view?.reload()
                    Toast.makeText(this, "Site permissions reset for $host", Toast.LENGTH_SHORT).show()
                    updateSiteSecurityIndicator()
                }
            }
        if (url.startsWith("http://") && view != null) {
            builder.setNeutralButton("Always allow this site") { _, _ ->
                trustCleartextHost(url)
                view.reload()
                Toast.makeText(this, "HTTP allowed for $host on this device", Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    private fun showFindInPage() {
        val view = activeWebView()
        // A find panel over a blank tab is a text field that can never match anything, and
        // opening it told the user nothing about why.
        if (view == null || !currentChromeState().hasPage) {
            explainNoPage(MenuActivity.ACTION_FIND)
            return
        }
        val input = EditText(this).apply { hint = "Find text"; setSingleLine(true) }
        val counter = TextView(this).apply {
            text = "Enter text to search this page"
            setPadding(24, 8, 24, 8)
            setTextColor(PhormiUiColors.secondary(this@MainActivity))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(counter)
        }
        view.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            counter.text = if (numberOfMatches == 0) "No matches"
            else "${activeMatchOrdinal + 1} of $numberOfMatches matches"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Find in page")
            .setView(panel)
            .setPositiveButton("Find") { _, _ ->
                val q = input.text.toString()
                if (q.isNotBlank()) view.findAllAsync(q)
            }
            .setNegativeButton("Close") { _, _ -> view.clearMatches(); view.setFindListener(null) }
            .setNeutralButton("Next", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val q = input.text.toString()
                if (q.isNotBlank()) view.findNext(true)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val q = input.text.toString()
                if (q.isNotBlank()) view.findAllAsync(q)
            }
        }
        dialog.show()
    }

    private fun shareCurrentPage() {
        val view = activeWebView()
        if (view == null || !currentChromeState().hasPage) {
            explainNoPage(MenuActivity.ACTION_SHARE)
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, view.url.orEmpty())
            putExtra(Intent.EXTRA_TITLE, view.title.orEmpty())
        }
        startActivity(Intent.createChooser(send, "Share page"))
    }

    private fun addCurrentPageToBookmarks() {
        val view = activeWebView()
        val url = view?.url.orEmpty()
        if (view == null || !url.startsWith("http")) {
            explainNoPage(MenuActivity.ACTION_FAVORITE)
            return
        }
        val added = PhormiFavorites.toggle(this, view.title.orEmpty(), url)
        Toast.makeText(
            this,
            if (added) "Added to favorites" else "Removed from favorites",
            Toast.LENGTH_SHORT
        ).show()
        loadQuickAccessRows()
        updateFavoriteButton()
    }

    private fun desktopUserAgent(enabled: Boolean): String =
        PhormiDesktopMode.userAgent(WebSettings.getDefaultUserAgent(this), enabled)

    private fun desktopHost(url: String): String? = PhormiDesktopMode.normalizeHost(url)

    /**
     * Desktop mode is no longer restricted to a hand-picked site list. There is a
     * global default plus explicit per-host overrides in both directions, so a
     * site can opt out of a global desktop setting (or opt in on its own).
     * Phormi Search's local results renderer is always mobile-first.
     */
    private fun isDesktopModeFor(url: String): Boolean {
        if (desktopHost(url) == PhormiSearchHistory.HOST) return false
        return PhormiDesktopMode.resolve(
            url,
            prefs.getBoolean(KEY_DESKTOP_ALL, false),
            prefs.getStringSet(KEY_DESKTOP_SITES, emptySet()).orEmpty(),
            prefs.getStringSet(KEY_DESKTOP_SITES_OFF, emptySet()).orEmpty()
        )
    }

    private fun setDesktopModeForHost(host: String, enabled: Boolean) {
        val (on, off) = PhormiDesktopMode.toggleHost(
            host,
            enabled,
            prefs.getStringSet(KEY_DESKTOP_SITES, emptySet()).orEmpty(),
            prefs.getStringSet(KEY_DESKTOP_SITES_OFF, emptySet()).orEmpty()
        )
        prefs.edit()
            .putStringSet(KEY_DESKTOP_SITES, on)
            .putStringSet(KEY_DESKTOP_SITES_OFF, off)
            .apply()
    }

    /** Apply the resolved mode before a navigation when the target host differs. */
    private fun ensureDesktopModeFor(webView: WebView, url: String) {
        val enabled = isDesktopModeFor(url)
        if (webView.settings.userAgentString != desktopUserAgent(enabled)) {
            applyDesktopMode(webView, enabled)
        }
    }

    private fun navigateBack(webView: WebView) {
        if (!webView.canGoBack()) return
        val history = webView.copyBackForwardList()
        val target = history.getItemAtIndex(history.currentIndex - 1)?.url
        if (target != null) ensureDesktopModeFor(webView, target)
        webView.goBack()
    }

    private fun navigateForward(webView: WebView) {
        if (!webView.canGoForward()) return
        val history = webView.copyBackForwardList()
        val target = history.getItemAtIndex(history.currentIndex + 1)?.url
        if (target != null) ensureDesktopModeFor(webView, target)
        webView.goForward()
    }

    private fun setDesktopModeForAll(enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_DESKTOP_ALL, enabled)
            .putStringSet(KEY_DESKTOP_SITES, emptySet())
            .putStringSet(KEY_DESKTOP_SITES_OFF, emptySet())
            .putBoolean(PhormiDesktopMode.KEY_POLICY_DIRTY, true)
            .apply()
    }

    /** Push the UA/viewport setting to every open tab. Live website tabs are reloaded
     * so a global change is visible immediately; dormant tabs apply it on resume. */
    private fun applyDesktopModeToAllTabs(reloadLiveSites: Boolean = false) {
        tabs.forEach { tab ->
            val view = tab.webView ?: return@forEach
            val url = tab.currentUrl
            runCatching {
                applyDesktopMode(view, isDesktopModeFor(url))
                if (reloadLiveSites && tab.deferredUrl == null &&
                    (url.startsWith("https://") || url.startsWith("http://")) &&
                    desktopHost(url) != PhormiSearchHistory.HOST) {
                    view.reload()
                }
            }
        }
    }

    private fun applyDesktopUserAgentMetadata(settings: WebSettings, enabled: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        runCatching {
            val major = Regex("Chrome/(\\d+)").find(WebSettings.getDefaultUserAgent(this))
                ?.groupValues?.getOrNull(1) ?: "120"
            val builder = androidx.webkit.UserAgentMetadata.Builder()
                .setMobile(!enabled)
                .setPlatform(if (enabled) "Linux" else "Android")
                .setPlatformVersion(PhormiDesktopMode.platformVersion(System.getProperty("os.version")))
                .setArchitecture(if (enabled) "x86" else "")
                .setBitness(if (enabled) 64 else androidx.webkit.UserAgentMetadata.BITNESS_DEFAULT)
                .setModel("")
                .setBrandVersionList(
                    listOf(
                        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                            .setBrand("Chromium").setMajorVersion(major).setFullVersion("$major.0.0.0").build(),
                        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                            .setBrand("Not.A/Brand").setMajorVersion("99").setFullVersion("99.0.0.0").build(),
                        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                            .setBrand("Google Chrome").setMajorVersion(major).setFullVersion("$major.0.0.0").build()
                    )
                )
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)) {
                builder.setFormFactors(
                    listOf(
                        if (enabled) androidx.webkit.UserAgentMetadata.FORM_FACTOR_DESKTOP
                        else androidx.webkit.UserAgentMetadata.FORM_FACTOR_MOBILE
                    )
                )
            }
            WebSettingsCompat.setUserAgentMetadata(settings, builder.build())
        }
    }

    private fun applyDesktopMode(webView: WebView, enabled: Boolean) {
        val settings = webView.settings
        settings.userAgentString = desktopUserAgent(enabled)
        settings.useWideViewPort = true
        // Overview scaling fits the wide desktop layout to the screen; pinch zoom
        // remains available. Mobile pages still use their device-width viewport.
        settings.loadWithOverviewMode = true
        settings.textZoom = PhormiBrowserPreferences.textZoom(this)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.layoutAlgorithm = if (enabled) WebSettings.LayoutAlgorithm.NORMAL
        else WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
        webView.setInitialScale(0)
        applyDesktopUserAgentMetadata(settings, enabled)
        // The layout follows the mode: a desktop page is held at the desktop width from
        // document start, a mobile page keeps the viewport it asked for.
        if (enabled) registerDesktopViewport(webView) else unregisterDesktopViewport(webView)
    }

    private fun addCurrentSiteToHomeScreen() {
        val view = activeWebView() ?: return
        val pageUrl = view.url.orEmpty()
        if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) {
            explainNoPage(MenuActivity.ACTION_INSTALL_SITE)
            return
        }
        val titleFallback = view.title.orEmpty().ifBlank {
            Uri.parse(pageUrl).host.orEmpty().ifBlank { "Phormi site" }
        }
        // An ordinary Android home-screen shortcut can still borrow the useful PWA
        // metadata that is available locally: the page title and its declared site icon.
        // It remains a shortcut into Phormi; it is deliberately not presented as a WebAPK.
        view.evaluateJavascript("(document.title || '')") { rawTitle ->
            val title = runCatching {
                org.json.JSONTokener(rawTitle).nextValue() as? String
            }.getOrNull().orEmpty().ifBlank { titleFallback }

            Thread {
                val icon = fetchSiteIcon(pageUrl)
                runOnUiThread {
                    val id = "site_" + Integer.toHexString(pageUrl.hashCode())
                    val intent = Intent(this, MainActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(pageUrl)
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    val shortcut = ShortcutInfo.Builder(this, id)
                        .setShortLabel(title.take(25))
                        .setLongLabel("Open $title in Phormi")
                        .setActivity(ComponentName(this, MainActivity::class.java))
                        .setIcon(icon?.let { Icon.createWithBitmap(it) }
                            ?: Icon.createWithResource(this, R.mipmap.ic_launcher))
                        .setIntent(intent)
                        .build()

                    val manager = getSystemService(ShortcutManager::class.java)
                    if (manager.isRequestPinShortcutSupported) {
                        manager.requestPinShortcut(shortcut, null)
                        Toast.makeText(this, "Choose where to add the site shortcut.", Toast.LENGTH_SHORT).show()
                    } else {
                        manager.dynamicShortcuts = (manager.dynamicShortcuts + shortcut)
                            .take(manager.maxShortcutCountPerActivity.coerceAtLeast(1))
                        Toast.makeText(this, "Site shortcut added to Phormi shortcuts.", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
    }

    private fun fetchSiteIcon(pageUrl: String): Bitmap? {
        fun loadBitmap(iconUrl: String): Bitmap? = runCatching {
            val connection = (URL(iconUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(this@MainActivity))
            }
            connection.inputStream.use { BitmapFactory.decodeStream(it) }.also { connection.disconnect() }
        }.getOrNull()

        val base = URL(pageUrl)
        val candidates = mutableListOf<String>()
        // Prefer the site's declared icon instead of assuming /favicon.ico. This covers
        // platforms that use a manifest/icon path or a non-root favicon.
        runCatching {
            val connection = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(this@MainActivity))
                setRequestProperty("Accept", "text/html,*/*;q=0.8")
            }
            val html = connection.inputStream.bufferedReader().use { it.readText().take(1_000_000) }.also { connection.disconnect() }
            val iconMatches = Regex("""<link[^>]+rel=["'][^"']*icon[^"']*["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .findAll(html).map { it.groupValues[1] }.toList()
            iconMatches.forEach { href -> candidates += URL(base, href).toString() }
        }
        candidates += URL(base, "/favicon.ico").toString()
        candidates += "https://www.google.com/s2/favicons?sz=128&domain_url=${URLEncoder.encode(pageUrl, "UTF-8")}"
        return candidates.distinct().asSequence().mapNotNull(::loadBitmap).firstOrNull()
    }

    private fun fetchWebManifest(pageUrl: String, manifestHref: String): JSONObject? {
        val candidates = mutableListOf<String>()
        if (manifestHref.isNotBlank()) {
            candidates += runCatching { URL(URL(pageUrl), manifestHref).toString() }.getOrDefault(manifestHref)
        }
        val base = URL(pageUrl)
        candidates += URL(base, "/manifest.json").toString()
        candidates += URL(base, "/site.webmanifest").toString()
        return candidates.distinct().asSequence().mapNotNull { url ->
            runCatching {
                val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/manifest+json,application/json,*/*")
                    setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(this@MainActivity))
                }
                val body = connection.inputStream.bufferedReader().use { it.readText().take(1_000_000) }
                    .also { connection.disconnect() }
                JSONObject(body)
            }.getOrNull()
        }.firstOrNull()
    }

    private fun fetchBitmap(iconUrl: String): Bitmap? = runCatching {
        val connection = (URL(iconUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(this@MainActivity))
        }
        connection.inputStream.use { BitmapFactory.decodeStream(it) }.also { connection.disconnect() }
    }.getOrNull()

    /**
     * One-tap desktop-site toggle for the current website. This intentionally does
     * not open a scope chooser: the menu row is the switch. The global default lives
     * in Browser settings so the common action stays immediate and predictable.
     */
    private fun toggleDesktopMode() {
        val view = activeWebView() ?: return
        val currentUrl = view.url.orEmpty()
        val host = desktopHost(currentUrl)
        // One predicate, shared with the menu row that offers this action: a blank tab, a
        // local page and Phormi Search's own renderer have no desktop/mobile choice to make.
        if (host == null || !PhormiDesktopMode.canToggle(currentUrl, PhormiSearchHistory.HOST)) {
            Toast.makeText(this, "Open a website first, then use Desktop site.", Toast.LENGTH_SHORT).show()
            return
        }
        val next = !isDesktopModeFor(currentUrl)
        setDesktopModeForHost(host, next)
        tabs.forEach { tab ->
            val target = tab.webView ?: return@forEach
            if (target === view || desktopHost(tab.currentUrl) == host) {
                applyDesktopMode(target, next)
                if (tab.deferredUrl == null &&
                    (tab.currentUrl.startsWith("https://") || tab.currentUrl.startsWith("http://"))) {
                    target.reload()
                }
            }
        }
        val state = if (next) "on" else "off"
        Toast.makeText(this, "Desktop site $state for $host", Toast.LENGTH_SHORT).show()
    }

    fun handleCentralHubCommand(command: JSONObject): JSONObject {
        return try {
            when (command.optString("command")) {
                "memory_state" -> tabMemoryDiagnostics().put("ok", true)
                "state" -> JSONObject().put("ok", true)
                    .put("tabs", tabs.size)
                    .put("ghostTabs", tabs.count { it.isGhost })
                    .put("activeUrl", activeWebView()?.url ?: "")
                    .put("title", tabs.find { it.id == activeTabId }?.title ?: "")
                    .put("profile", tabs.find { it.id == activeTabId }?.profileName ?: DEFAULT_PROFILE_NAME)
                "open_url" -> {
                    val url = command.optString("url").trim()
                    if (url.startsWith("http")) { createNewTab(url, inheritedFrom = activeTabId); JSONObject().put("ok", true) }
                    else JSONObject().put("ok", false).put("error", "bad_url")
                }
                "new_tab" -> { createNewTab(NEW_TAB_URL); JSONObject().put("ok", true) }
                "ghost_tab" -> { createGhostTab(command.optString("url", NEW_TAB_URL)); JSONObject().put("ok", true) }
                "back" -> { activeWebView()?.let { navigateBack(it) }; JSONObject().put("ok", true) }
                "forward" -> { activeWebView()?.let { navigateForward(it) }; JSONObject().put("ok", true) }
                "reload" -> { activeWebView()?.reload(); JSONObject().put("ok", true) }
                "read_page" -> {
                    val view = activeWebView() ?: return JSONObject().put("ok", false).put("error", "no_active_tab")
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var payload = JSONObject().put("ok", false).put("error", "read_timeout")
                    view.evaluateJavascript("JSON.stringify({title:document.title,url:location.href.split(/[?#]/)[0],text:(document.body?.innerText||'').slice(0,20000),links:Array.from(document.querySelectorAll('a[href]')).slice(0,120).map(a=>({text:(a.innerText||'').trim().slice(0,120),href:a.href.split(/[?#]/)[0]}))})") { raw ->
                        val page = runCatching {
                            redactAiPagePayload(JSONObject(org.json.JSONTokener(raw).nextValue().toString()))
                        }.getOrElse { JSONObject() }
                        payload = page.put("ok", true)
                        latch.countDown()
                    }
                    latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    payload
                }
                "click_text" -> {
                    val text = JSONObject.quote(command.optString("text"))
                    val sensitivePattern = JSONObject.quote(PhormiSensitiveFieldPolicy.javascriptPattern)
                    activeWebView()?.evaluateJavascript("""(function(){var t=$text;var sensitive=new RegExp($sensitivePattern,'i');
                        function privateField(x){var h=((x.type||'')+' '+(x.name||'')+' '+(x.autocomplete||'')+' '+(x.placeholder||'')+' '+(x.getAttribute('aria-label')||'')+' '+(x.id||'')+' '+(x.getAttribute('inputmode')||''));
                          h=h.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();return sensitive.test(h)}
                        var e=Array.from(document.querySelectorAll('button,a,[role=button],input[type=submit]'))
                          .find(x=>(x.innerText||x.value||x.getAttribute('aria-label')||'').includes(t));
                        var f=e&&e.closest('form');if(!e||privateField(e)||f&&Array.from(f.querySelectorAll('input,textarea,select')).some(privateField))return false;
                        e.click();return true})()""") { }
                    JSONObject().put("ok", true)
                }
                "type_text" -> {
                    val text = JSONObject.quote(command.optString("text"))
                    val selector = command.optString("selector").trim()
                    val selectorExpr = if (selector.isBlank()) "document.activeElement" else "document.querySelector(${JSONObject.quote(selector)})"
                    val sensitivePattern = JSONObject.quote(PhormiSensitiveFieldPolicy.javascriptPattern)
                    val script = """(function(){var e=$selectorExpr;if(!e||!(e.isContentEditable||e.tagName==='INPUT'||e.tagName==='TEXTAREA')||e.disabled||e.readOnly)return false;
                        var sensitive=new RegExp($sensitivePattern,'i');
                        function privateField(x){var h=((x.type||'')+' '+(x.name||'')+' '+(x.autocomplete||'')+' '+(x.placeholder||'')+' '+(x.getAttribute('aria-label')||'')+' '+(x.id||'')+' '+(x.getAttribute('inputmode')||''));
                          h=h.replace(/([A-Z]+)([A-Z][a-z])/g,function(_,a,b){return a+' '+b;}).replace(/([a-z])([A-Z])/g,function(_,a,b){return a+' '+b;}).toLowerCase();return sensitive.test(h)}
                        var f=e.closest('form');if(privateField(e)||f&&Array.from(f.querySelectorAll('input,textarea,select')).some(privateField))return false;
                        e.focus();var v=$text;if(e.isContentEditable)e.textContent=v;else{var p=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                          var d=Object.getOwnPropertyDescriptor(p,'value');if(d&&d.set)d.set.call(e,v);else e.value=v}
                        e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return true})()""".trimIndent()
                    activeWebView()?.evaluateJavascript(script) { }
                    JSONObject().put("ok", true)
                }
                "scroll" -> {
                    val dy = command.optInt("dy", 600)
                    activeWebView()?.evaluateJavascript("window.scrollBy(0,$dy);true") { }
                    JSONObject().put("ok", true)
                }
                "screenshot", "frame" -> {
                    val view = activeWebView() ?: return JSONObject().put("ok", false).put("error", "no_active_tab")
                    JSONObject().put("ok", true).put("image", PhormiViewportCapture.toBase64Jpeg(view, 1280, 62))
                }
                "webgpu_diagnostics" -> {
                    val view = activeWebView() ?: return JSONObject().put("ok", false).put("error", "no_active_tab")
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var result = JSONObject().put("ok", false).put("error", "diagnostics_timeout")
                    PhormiWebGpuDiagnostics.run(view) { json -> result = json; latch.countDown() }
                    latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    result
                }
                else -> JSONObject().put("ok", false).put("error", "unknown_command")
            }
        } catch (e: Exception) { JSONObject().put("ok", false).put("error", e.message ?: "error") }
    }

} 
