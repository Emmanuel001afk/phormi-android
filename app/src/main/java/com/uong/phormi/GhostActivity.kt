package com.uong.phormi

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import java.util.concurrent.Executors

/**
 * Separate private-browsing task with session-only tabs.
 *
 * Every colour here is set explicitly. The previous version left the toolbar,
 * tab strip and chips without backgrounds, so their text inherited the dark
 * window background and became unreadable on several WebView/theme combinations.
 * Tabs now also keep their own address/title instead of sharing one URL bar
 * value across the whole window.
 */
class GhostActivity : Activity() {
    private data class GhostTab(
        val id: Int,
        val webView: WebView,
        val chip: LinearLayout,
        val label: TextView,
        val close: TextView,
        var address: String = "",
        var title: String = ""
    )

    private val tabs = mutableListOf<GhostTab>()
    private var nextId = 1
    private var activeId = -1
    private lateinit var host: FrameLayout
    private lateinit var strip: LinearLayout
    private lateinit var stripScroll: HorizontalScrollView
    private lateinit var url: EditText
    private lateinit var count: TextView
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectAllButton: TextView
    private lateinit var closeSelectedButton: TextView
    private var ghostProfileName: String? = null
    private var pendingRestore: Bundle? = null
    private var startupComplete = false

    /**
     * How this session is kept apart from normal browsing, and therefore how it is forgotten.
     *
     * [PhormiGhostPolicy.ISOLATION_PROFILE] where WebView supports multi-profile: a named
     * private profile inside this process's own data directory, deleted on exit. Otherwise
     * [PhormiGhostPolicy.ISOLATION_DATA_DIRECTORY]: the data directory this process already
     * runs in is itself the private part - it is not shared with the browser - so the session
     * uses its default profile and the directory is erased instead. Multi-profile is a
     * property of the installed WebView rather than of the device, and requiring it turned
     * Ghost mode off on devices that could have had a perfectly private one.
     */
    private var isolation: String = PhormiGhostPolicy.ISOLATION_PROFILE
    private val pendingHttpWarnings = mutableSetOf<String>()

    /**
     * HTTP hosts the user accepted *in this session*.
     *
     * Deliberately not the shared preference the normal browser writes. This activity runs in
     * the `:ghost` process, where a SharedPreferences write is invisible to the main process
     * and can race it, and a private session has no business leaving a permanent exception
     * behind: the prompt comes back next session, which is what a private window should do.
     */
    private val sessionTrustedHosts = mutableSetOf<String>()
    private val browserPrefs by lazy {
        getSharedPreferences(PhormiBrowserPreferences.STORE, MODE_PRIVATE)
    }
    /**
     * Permission prompts for this private session.
     *
     * Deliberately no `locationStore`: the browser's store is a shared preference file, and a
     * private session has no business writing a permanent "always allow this site" into it -
     * least of all from the `:ghost` process, where such a write is invisible to the main
     * process and can race it. So a site that asks for a location is asked again next session,
     * which is what a private window should do, and media grants stay one-shot as they already
     * were.
     */
    private val sitePermissions by lazy {
        PhormiSitePermissions(this, isActive = { it === active() }, locationStore = null)
    }
    private var fileCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null
    private var fullscreen: View? = null
    private var fullscreenCallback: android.webkit.WebChromeClient.CustomViewCallback? = null

    private var selectionMode = false
    private val selectedIds = mutableSetOf<Int>()

    private val windowBgColor by lazy { PhormiUiColors.background(this) }
    private val toolbarColor by lazy { PhormiUiColors.surface(this) }
    private val stripColor by lazy { PhormiUiColors.background(this) }
    private val surfaceColor by lazy { PhormiUiColors.surfaceSoft(this) }
    private val activeColor by lazy { PhormiUiColors.accent(this) }
    private val selectedColor by lazy { PhormiUiColors.coral(this) }
    private val textColor by lazy { PhormiUiColors.text(this) }
    private val mutedTextColor by lazy { PhormiUiColors.secondary(this) }
    private val hintColor by lazy { PhormiUiColors.secondary(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Ghost mode opens only when it can actually be private. What makes it private is the
        // separate Chromium data directory this process runs in: without one there is no
        // separate cookie jar, and the fallback this replaces responded by wiping the *default*
        // profile's cookies, storage and geolocation grants - logging the user out of everything
        // in their normal browser - and then browsed in a window labelled Ghost that shared
        // storage with it. Refusing, and saying why, is the honest option.
        val unavailable = PhormiGhostPolicy.unavailableReason(
            android.os.Build.VERSION.SDK_INT,
            PhormiRepairApplication.ghostStorageReady
        )
        if (unavailable != null) {
            refuse(unavailable)
            return
        }
        // Draw a cancellable surface before touching WebView. Native/provider initialization
        // is asynchronous where supported rather than blocking Activity.onCreate.
        pendingRestore = savedInstanceState?.takeUnless { it.getBoolean(KEY_STARTUP_FRESH, false) }?.let(::Bundle)
        showStartup()
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val activity = java.lang.ref.WeakReference(this)
        val config = WebViewStartUpConfig.Builder(startupExecutor).build()
        runCatching {
            WebViewCompat.startUpWebView(applicationContext, config,
                object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
                    override fun onResult(result: WebViewStartUpResult) {
                        val owner = activity.get() ?: return
                        if (owner.isFinishing || owner.isDestroyed) return
                        android.util.Log.i("PhormiGhostStartup", "WebView startup completed in ${android.os.SystemClock.elapsedRealtime() - startedAt} ms")
                        owner.finishStartup()
                    }
                    override fun onError(error: WebViewStartupException) {
                        val owner = activity.get() ?: return
                        if (!owner.isFinishing && !owner.isDestroyed) owner.refuse(
                            "Ghost mode could not start the system WebView. Update Android System WebView and try again. Normal browsing data was not changed.")
                    }
                })
        }.onFailure {
            refuse("Ghost mode could not start the system WebView. Update Android System WebView and try again. Normal browsing data was not changed.")
        }
    }

    private fun showStartup() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24)); setBackgroundColor(windowBgColor)
        }
        root.addView(android.widget.ProgressBar(this), LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(TextView(this).apply {
            text = "Opening Ghost mode…"; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(textColor); setPadding(0, dp(16), 0, dp(8))
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = "Setting up the private browser. This may take a moment on first use."
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(mutedTextColor)
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(android.widget.Button(this).apply {
            text = "Cancel"; isAllCaps = false; setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        setContentView(root)
    }

    private fun finishStartup() {
        if (isFinishing || isDestroyed || startupComplete) return
        val savedInstanceState = pendingRestore
        isolation = PhormiGhostPolicy.isolation(
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )
        val savedProfile = savedInstanceState?.getString(KEY_PROFILE)?.takeIf { it.isNotBlank() }
        if (isolation == PhormiGhostPolicy.ISOLATION_PROFILE) {
            runCatching {
                // A Ghost profile is session-only, so one still on disk belongs to a session that
                // ended - including one the system killed before it could clean up after itself.
                PhormiGhostPolicy.staleProfiles(ProfileStore.getInstance().getAllProfileNames(), savedProfile)
                    .forEach { ProfileStore.getInstance().deleteProfile(it) }
            }
            ghostProfileName = savedProfile
                ?: PhormiGhostPolicy.newProfileName(java.util.UUID.randomUUID().toString())
        } else if (savedInstanceState == null && !forgetPrivateStorage()) {
            // A session that is continuing keeps its storage: erasing it mid-session would log
            // the user out of the private window they are still in, and in this mode there is
            // no profile name in the saved state to tell a continuation from a fresh start. A
            // fresh session may not inherit what an earlier one left, because that is the one
            // promise the label makes.
            refuse(
                "Ghost mode could not erase the private storage an earlier session left " +
                    "behind, so it cannot promise this one starts clean. Nothing was erased " +
                    "and normal browsing is unchanged."
            )
            return
        }
        buildUi()
        val savedUrls = savedInstanceState?.getStringArrayList(KEY_URLS).orEmpty()
        val savedActive = savedInstanceState?.getInt(KEY_ACTIVE, 0) ?: 0
        selectionMode = savedInstanceState?.getBoolean(KEY_SELECTION, false) == true
        savedInstanceState?.getIntArray(KEY_SELECTED)?.forEach { selectedIds.add(it) }
        if (savedUrls.isEmpty()) {
            createTab(PhormiGhostPolicy.incomingUrl(intent?.dataString) ?: BLANK)
        } else {
            savedUrls.forEach { createTab(it.ifBlank { BLANK }) }
            tabs.getOrNull(savedActive.coerceIn(0, tabs.lastIndex))?.let { switchTo(it.id) }
        }
        startupComplete = true
        pendingRestore = null
    }

    /** Say why Ghost will not open, and open nothing. */
    private fun refuse(reason: String) {
        android.app.AlertDialog.Builder(this).setTitle("Ghost mode unavailable")
            .setMessage(reason)
            .setPositiveButton("Close") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }

    /**
     * Erase the private data directory: the whole of this session's storage when there is no
     * profile inside it to delete.
     *
     * Only the directory the policy names for this process's own suffix is touched, and only
     * when the suffix was really set and the directory is really there. The default profile's
     * cookies, storage and geolocation grants live in a different directory and are not this
     * screen's to erase - that was the old fallback, and it destroyed the user's normal session
     * to clean up a private one.
     *
     * @return true when nothing private is left on disk, including when there never was any.
     */
    private fun forgetPrivateStorage(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < PhormiGhostPolicy.MIN_SDK_FOR_ISOLATION) return false
        // The suffix is write-only in the public API - WebView has a setter and no getter - so
        // the name comes from the policy this process read when it set the suffix, and the proof
        // that it was really set comes from the process that set it. Without both, the path would
        // be a guess, and a guess is not a licence to delete a directory tree.
        if (!PhormiRepairApplication.ghostStorageReady) return false
        val path = PhormiGhostPolicy.privateDataDirectory(
            applicationInfo.dataDir,
            PhormiGhostPolicy.DATA_SUFFIX
        ) ?: return false
        val directory = java.io.File(path)
        if (!directory.exists()) return true
        if (!directory.isDirectory) return false
        directory.deleteRecursively()
        return !directory.exists()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(windowBgColor)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(toolbarColor)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        fun button(label: String, description: String): TextView = TextView(this).apply {
            text = label
            contentDescription = description
            gravity = Gravity.CENTER
            setTextColor(textColor)
            textSize = 18f
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(surfaceColor)
                cornerRadius = dp(10).toFloat()
            }
        }

        val back = button("‹", "Back")
        val forward = button("›", "Forward")
        val reload = button("↻", "Refresh")
        val plus = button("+", "New Ghost tab")
        val close = button("×", "Close Ghost mode")
        count = button("0", "Ghost tabs: open tab list")

        url = EditText(this).apply {
            hint = "Ghost search or address"
            setSingleLine(true)
            setTextColor(textColor)
            setHintTextColor(hintColor)
            textSize = 14f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                setColor(surfaceColor)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), PhormiUiColors.border(this@GhostActivity))
            }
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }

        toolbar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(4) })
        toolbar.addView(url, LinearLayout.LayoutParams(0, dp(48), 1f))
        forward.visibility = View.GONE
        reload.visibility = View.GONE
        toolbar.addView(forward, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
        toolbar.addView(reload, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
        toolbar.addView(count, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
        toolbar.addView(plus, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
        toolbar.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })

        // Bulk-close bar. Hidden unless the user explicitly long-presses a tab.
        selectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(PhormiUiColors.surfaceSoft(this@GhostActivity))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            visibility = View.GONE
        }
        selectAllButton = TextView(this).apply {
            text = "All"
            setTextColor(textColor)
            textSize = 13f
            gravity = Gravity.CENTER
            isClickable = true
        }
        closeSelectedButton = TextView(this).apply {
            text = "Close (0)"
            setTextColor(PhormiUiColors.danger(this@GhostActivity))
            textSize = 13f
            gravity = Gravity.CENTER
            isClickable = true
        }
        val cancelSelection = TextView(this).apply {
            text = "Cancel"
            setTextColor(mutedTextColor)
            textSize = 13f
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { endSelection() }
        }
        selectionBar.addView(selectAllButton, LinearLayout.LayoutParams(0, dp(38), 1f))
        selectionBar.addView(closeSelectedButton, LinearLayout.LayoutParams(0, dp(38), 1f))
        selectionBar.addView(cancelSelection, LinearLayout.LayoutParams(0, dp(38), 1f))
        selectAllButton.setOnClickListener {
            if (selectedIds.size == tabs.size) selectedIds.clear()
            else tabs.forEach { selectedIds.add(it.id) }
            refreshChips()
        }
        closeSelectedButton.setOnClickListener { confirmCloseSelected() }

        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(stripColor)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        stripScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(stripColor)
            isHorizontalScrollBarEnabled = false
        }
        stripScroll.addView(strip, FrameLayout.LayoutParams(-2, -1))
        host = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }

        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        root.addView(selectionBar, LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(stripScroll, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(host, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        back.setOnClickListener { active()?.let { if (it.canGoBack()) it.goBack() } }
        forward.setOnClickListener { active()?.let { if (it.canGoForward()) it.goForward() } }
        reload.setOnClickListener { active()?.reload() }
        plus.setOnClickListener { createTab(BLANK) }
        close.setOnClickListener { finishAndClear() }
        count.setOnClickListener { showTabList() }
        url.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE) {
                navigate()
                true
            } else false
        }
    }

    /**
     * Open one private tab and return it.
     *
     * Null means isolation failed and this session is closing. A page that opens a window
     * needs the new tab's WebView to hand back to it, which is why this returns the tab
     * rather than nothing.
     */
    private fun createTab(initial: String): GhostTab? {
        val id = nextId++
        val webView = object : WebView(this) {
            override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? {
                val connection = super.onCreateInputConnection(outAttrs)
                outAttrs.imeOptions = outAttrs.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                return connection
            }
            init { setBackgroundColor(Color.WHITE) }
        }
        if (ghostProfileName != null) {
            if (runCatching { WebViewCompat.setProfile(webView, ghostProfileName!!) }.isFailure) {
                webView.destroy()
                Toast.makeText(this, "Ghost isolation failed. No page was opened.", Toast.LENGTH_LONG).show()
                finish()
                return null
            }
        }
        webView.settings.apply {
            allowFileAccess = false
            // The user's choices follow them into a private window. Ignoring the text size
            // they picked makes the page unreadable, and quietly re-enabling JavaScript they
            // turned off is not doing what they asked.
            javaScriptEnabled = PhormiBrowserPreferences.javaScriptEnabled(this@GhostActivity)
            textZoom = PhormiBrowserPreferences.textZoom(this@GhostActivity)
            domStorageEnabled = true
            // Stricter than the normal browser's own setting, on purpose: a private session has
            // no reason to pull insecure subresources into a page.
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            // Without this pair onCreateWindow is never called, so a site's window.open() and
            // its target="_blank" links were simply dropped here - sign-in flows that open a
            // popup died silently in Ghost mode while working everywhere else in the browser.
            setSupportMultipleWindows(true)
            if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        webView.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                val tab = tabs.firstOrNull { it.id == id } ?: return
                tab.title = title.orEmpty().takeIf { it != BLANK }.orEmpty()
                refreshChipLabel(tab)
            }

            /** A window a page opens becomes a Ghost tab, in the same private profile. */
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val opened = createTab(BLANK) ?: return false
                transport.webView = opened.webView
                resultMsg.sendToTarget()
                return true
            }

            override fun onPermissionRequest(request: android.webkit.PermissionRequest) { sitePermissions.requestMedia(webView, request) }
            override fun onPermissionRequestCanceled(request: android.webkit.PermissionRequest) { sitePermissions.cancelled(request) }
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: android.webkit.GeolocationPermissions.Callback?) { sitePermissions.requestLocation(webView, origin, callback) }
            override fun onGeolocationPermissionsHidePrompt() { sitePermissions.cancel(webView) }
            override fun onShowFileChooser(view: WebView?, callback: android.webkit.ValueCallback<Array<android.net.Uri>>?, params: FileChooserParams?): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    startActivityForResult(params?.createIntent() ?: throw IllegalArgumentException(), FILE_CHOOSER_REQUEST)
                    true
                } catch (_: Exception) { fileCallback = null; false }
            }
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || fullscreen != null) { callback?.onCustomViewHidden(); return }
                fullscreen = view; fullscreenCallback = callback
                addContentView(view, android.view.ViewGroup.LayoutParams(-1, -1))
            }
            override fun onHideCustomView() { closeFullscreen() }
        }
        // Downloading outlives a private session, so make that consequence explicit.
        webView.setDownloadListener { target, _, _, _, _ ->
            android.app.AlertDialog.Builder(this).setTitle("Download outside Ghost mode?")
                .setMessage("This link will open in the normal browser and may remain in its history and downloads. Private cookies will not be transferred.")
                .setNegativeButton("Cancel", null).setPositiveButton("Open normally") { _, _ ->
                    if (target.startsWith("https://") || target.startsWith("http://")) startActivity(android.content.Intent(this, MainActivity::class.java).putExtra("open_url", target))
                    else Toast.makeText(this, "This private download cannot be transferred safely.", Toast.LENGTH_LONG).show()
                }.show()
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): android.webkit.WebResourceResponse? {
                val target = request?.takeIf { it.isForMainFrame }?.url?.toString()
                if (!target.isNullOrBlank() && PhormiNetworkPolicy.isCleartext(target) && !networkReach(target).allowed) {
                    val blockedView = view
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && blockedView != null && tabs.any { it.webView === blockedView }) {
                            requestLoadUrl(blockedView, target)
                        }
                    }
                    return android.webkit.WebResourceResponse(
                        "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean {
                val targetUri = request?.url ?: return false
                val target = targetUri.toString()
                val scheme = targetUri.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
                if (request?.isForMainFrame == true && scheme == "http" && !networkReach(target).allowed) {
                    if (view != null) requestLoadUrl(view, target)
                    return true
                }
                if (scheme == "file" || scheme == "javascript") return true
                if (scheme in setOf("http", "https", "data", "blob")) return false
                return try {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, targetUri)
                        .addCategory(android.content.Intent.CATEGORY_BROWSABLE))
                    true
                } catch (_: Exception) {
                    Toast.makeText(this@GhostActivity, "No app can open this link", Toast.LENGTH_SHORT).show()
                    true
                }
            }

            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                sitePermissions.cancel(webView)
                val tab = tabs.firstOrNull { it.id == id } ?: return
                tab.address = pageUrl.orEmpty().takeIf { it != BLANK }.orEmpty()
                if (id == activeId && !url.hasFocus()) showActiveAddress()
                refreshChipLabel(tab)
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                val tab = tabs.firstOrNull { it.id == id } ?: return
                tab.address = pageUrl.orEmpty().takeIf { it != BLANK }.orEmpty()
                tab.title = view?.title.orEmpty().takeIf { it.isNotBlank() && it != BLANK }.orEmpty()
                if (id == activeId && !url.hasFocus()) showActiveAddress()
                refreshChipLabel(tab)
                super.onPageFinished(view, pageUrl)
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)

        val label = TextView(this).apply {
            text = "New tab"
            setTextColor(mutedTextColor)
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }
        val close = TextView(this).apply {
            text = "×"
            contentDescription = "Close this Ghost tab"
            setTextColor(textColor)
            textSize = 16f
            gravity = Gravity.CENTER
        }
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isLongClickable = true
            setPadding(dp(4), 0, dp(4), 0)
        }
        chip.addView(label, LinearLayout.LayoutParams(0, dp(38), 1f))
        chip.addView(close, LinearLayout.LayoutParams(dp(26), dp(38)))
        chip.setOnClickListener {
            if (selectionMode) toggleSelection(id) else switchTo(id)
        }
        chip.setOnLongClickListener {
            if (!selectionMode) {
                selectionMode = true
                selectedIds.add(id)
            } else toggleSelection(id)
            refreshChips()
            true
        }
        close.setOnClickListener { closeTab(id) }

        val tab = GhostTab(id, webView, chip, label, close, address = initial.takeIf { it != BLANK }.orEmpty())
        tabs += tab
        strip.addView(chip, LinearLayout.LayoutParams(dp(150), dp(38)).apply {
            leftMargin = dp(3); rightMargin = dp(3)
        })
        host.addView(webView, FrameLayout.LayoutParams(-1, -1))
        refreshChipLabel(tab)
        switchTo(id)
        if (initial != BLANK) navigateTopLevel(webView, initial)
        return tab
    }

    private fun refreshChipLabel(tab: GhostTab) {
        val label = PhormiGhostPolicy.tabLabel(tab.title, tab.address, tab.id)
        tab.label.text = label
        tab.label.contentDescription = PhormiGhostPolicy.tabDescription(label, tab.address)
    }

    private fun showActiveAddress() {
        val address = tabs.firstOrNull { it.id == activeId }?.address.orEmpty()
        url.setText(address)
        url.setSelection(url.text.length)
    }

    private fun switchTo(id: Int) {
        sitePermissions.cancel()
        activeId = id
        tabs.forEach {
            val shown = it.id == id
            it.webView.visibility = if (shown) View.VISIBLE else View.GONE
            // Hiding a WebView does not pause it: audio, video and timers carry on behind the
            // tab the user can see, so each one is told explicitly which side it is on.
            if (shown) it.webView.onResume() else it.webView.onPause()
        }
        // Always overwrite the omnibox. The earlier version only updated it when
        // the incoming tab had a non-null URL, so a new blank tab inherited the
        // previous tab's address and looked like a shared/"unified" tab.
        showActiveAddress()
        refreshChips()
        stripScroll.post {
            val chip = tabs.firstOrNull { it.id == id }?.chip ?: return@post
            stripScroll.smoothScrollTo(chip.left, 0)
        }
    }

    private fun refreshChips() {
        count.text = tabs.size.toString()
        count.contentDescription = PhormiGhostPolicy.countDescription(tabs.size)
        selectionBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
        closeSelectedButton.text = PhormiGhostPolicy.closeSelectedLabel(selectedIds.size)
        closeSelectedButton.alpha = if (selectedIds.isEmpty()) 0.5f else 1f
        selectAllButton.text = PhormiGhostPolicy.selectAllLabel(selectedIds.size, tabs.size)
        tabs.forEach { tab ->
            val selected = selectionMode && tab.id in selectedIds
            val active = tab.id == activeId
            val color = when {
                selected -> selectedColor
                active -> activeColor
                else -> surfaceColor
            }
            tab.chip.background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(10).toFloat()
                if (selected || active) setStroke(dp(2), if (selected) PhormiUiColors.onCoral(this@GhostActivity) else PhormiUiColors.onAccent(this@GhostActivity))
            }
            tab.label.setTextColor(
                when {
                    selected -> PhormiUiColors.onCoral(this@GhostActivity)
                    active -> PhormiUiColors.onAccent(this@GhostActivity)
                    else -> mutedTextColor
                }
            )
            tab.close.setTextColor(when { selected -> PhormiUiColors.onCoral(this@GhostActivity); active -> PhormiUiColors.onAccent(this@GhostActivity); else -> textColor })
            tab.chip.alpha = if (active || selected || selectionMode) 1f else 0.85f
        }
    }

    private fun toggleSelection(id: Int) {
        if (id in selectedIds) selectedIds.remove(id) else selectedIds.add(id)
        if (selectedIds.isEmpty()) endSelection() else refreshChips()
    }

    private fun endSelection() {
        selectionMode = false
        selectedIds.clear()
        refreshChips()
    }

    private fun confirmCloseSelected() {
        if (selectedIds.isEmpty()) return
        val amount = selectedIds.size
        AlertDialog.Builder(this)
            .setTitle("Close $amount tab${if (amount == 1) "" else "s"}?")
            .setMessage("Selected Ghost tabs and their session data will be discarded.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Close $amount") { _, _ ->
                val ids = selectedIds.toList()
                endSelection()
                ids.forEach { closeTab(it) }
            }.show()
    }

    private fun closeTab(id: Int) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index == -1) return
        val tab = tabs[index]
        sitePermissions.cancel(tab.webView)
        tab.webView.stopLoading()
        tab.webView.clearHistory()
        // No clearCache here. WebView's cache is per-application, so clearing it from a private
        // tab wiped the normal browser's cache as well - a private session degrading the one it
        // is supposed to leave alone. The profile's own store goes when the profile is deleted.
        dropHttpWarningsFor(tab.webView)
        host.removeView(tab.webView)
        tab.webView.destroy()
        strip.removeView(tab.chip)
        tabs.removeAt(index)
        selectedIds.remove(id)
        if (tabs.isEmpty()) {
            createTab(BLANK)
        } else if (activeId == id) {
            val next = PhormiGhostPolicy.nextActiveIndex(index, tabs.size)
            if (next >= 0) switchTo(tabs[next].id) else refreshChips()
        } else {
            refreshChips()
        }
    }

    /** Forget a closed tab's pending HTTP prompts: their key names a WebView that no longer exists. */
    private fun dropHttpWarningsFor(webView: WebView) {
        val prefix = "${System.identityHashCode(webView)}|"
        pendingHttpWarnings.removeAll { it.startsWith(prefix) }
    }

    private fun showTabList() {
        if (tabs.isEmpty()) return
        val labels = tabs.map { tab ->
            val title = tab.title.ifBlank { tab.label.text.toString() }
            val address = tab.address.ifBlank { "New tab" }
            "$title\n$address"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Ghost tabs (${tabs.size})")
            .setItems(labels) { _, which -> tabs.getOrNull(which)?.let { switchTo(it.id) } }
            .setNeutralButton("Select tabs") { _, _ ->
                selectionMode = true
                refreshChips()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun active(): WebView? = tabs.firstOrNull { it.id == activeId }?.webView

    private fun networkReach(target: String): PhormiNetworkPolicy.Reach = PhormiNetworkPolicy.reach(
        target,
        // What the user trusted in the normal browser, plus what they accepted in this session.
        browserPrefs.getStringSet(PhormiNetworkPolicy.KEY_CLEARTEXT_HOSTS, emptySet()).orEmpty() +
            sessionTrustedHosts,
        browserPrefs.getBoolean(PhormiNetworkPolicy.KEY_ALLOW_LAN_HTTP, true)
    )

    /** Trust this host for the rest of the private session, and no longer. */
    private fun trustForSession(target: String) {
        sessionTrustedHosts.addAll(PhormiNetworkPolicy.withTrustedHost(emptySet(), target))
    }

    private fun requestLoadUrl(webView: WebView, target: String): Boolean {
        val reach = networkReach(target)
        if (reach.allowed) {
            webView.loadUrl(target)
            return true
        }
        if (!PhormiNetworkPolicy.isCleartext(target) ||
            !reach.reason.startsWith("This address uses HTTP", ignoreCase = true)) {
            Toast.makeText(this, reach.reason, Toast.LENGTH_SHORT).show()
            return false
        }
        val key = "${System.identityHashCode(webView)}|$target"
        if (!pendingHttpWarnings.add(key)) return false
        try {
            AlertDialog.Builder(this)
                .setTitle("Open this address over HTTP?")
                .setMessage(PhormiNetworkPolicy.warningMessage(target))
                .setNegativeButton("Cancel") { _, _ -> pendingHttpWarnings.remove(key) }
                .setPositiveButton("Continue") { _, _ ->
                    pendingHttpWarnings.remove(key)
                    trustForSession(target)
                    webView.loadUrl(target)
                }
                .setOnCancelListener { pendingHttpWarnings.remove(key) }
                .show()
        } catch (_: Exception) {
            pendingHttpWarnings.remove(key)
            return false
        }
        return false
    }

    private fun navigateTopLevel(webView: WebView, rawTarget: String): Boolean {
        val target = rawTarget.trim()
        val scheme = runCatching { android.net.Uri.parse(target).scheme?.lowercase(java.util.Locale.ROOT) }.getOrNull().orEmpty()
        return when (scheme) {
            "http", "https" -> requestLoadUrl(webView, target)
            "about" -> if (target.equals(BLANK, true)) { webView.loadUrl(target); true } else false
            "data", "blob" -> { webView.loadUrl(target); true }
            "file", "javascript", "" -> {
                Toast.makeText(this, "Blocked unsafe or invalid address", Toast.LENGTH_SHORT).show()
                false
            }
            else -> try {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(target))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE))
                true
            } catch (_: Exception) {
                Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    private fun navigate() {
        val raw = url.text.toString().trim()
        val target = PhormiNavigation.resolve(raw) ?: return
        val destination = if (target.kind == PhormiNavigation.Kind.SEARCH) {
            // The engine the user chose, not a hard-coded one. A private window is the last
            // place to send a query somewhere the user did not pick.
            PhormiGhostPolicy.searchDestination(
                PhormiBrowserPreferences.searchProvider(this),
                target.value
            )
        } else target.value
        if (destination.isBlank()) return
        active()?.let { navigateTopLevel(it, destination) }
    }

    /**
     * Pause the visible page when Ghost is not the screen the user is on.
     *
     * A private tab that keeps playing audio behind another app is as much a leak of the
     * session as a notification would be, and it is the same rule the hidden tabs follow.
     */
    override fun onPause() {
        active()?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        active()?.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!startupComplete) {
            if (pendingRestore == null) outState.putBoolean(KEY_STARTUP_FRESH, true)
            else pendingRestore?.let(outState::putAll)
            super.onSaveInstanceState(outState)
            return
        }
        outState.putStringArrayList(KEY_URLS, ArrayList(tabs.map { it.address.ifBlank { BLANK } }))
        outState.putInt(KEY_ACTIVE, tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0))
        outState.putBoolean(KEY_SELECTION, selectionMode)
        outState.putIntArray(KEY_SELECTED, selectedIds.toIntArray())
        ghostProfileName?.let { outState.putString(KEY_PROFILE, it) }
        super.onSaveInstanceState(outState)
    }

    private fun finishAndClear() {
        tabs.forEach {
            it.webView.stopLoading()
            it.webView.clearHistory()
        }
        // A WebView has to leave the view tree before it is destroyed, and neither view exists
        // at all when Ghost refused to open, so both are checked rather than assumed.
        if (::host.isInitialized) host.removeAllViews()
        tabs.forEach { runCatching { it.webView.destroy() } }
        tabs.clear()
        pendingHttpWarnings.clear()
        if (::strip.isInitialized) strip.removeAllViews()
        forgetSession()
        finish()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingSuperCall")
    override fun onBackPressed() {
        if (fullscreen != null) { closeFullscreen(); return }
        if (selectionMode) {
            endSelection()
            return
        }
        if (active()?.canGoBack() == true) active()?.goBack() else finishAndClear()
    }

    /**
     * Forget this session's private storage, which is the whole of what it wrote.
     *
     * There is nothing to forget when Ghost never opened. A session that had a profile deletes
     * it; one that did not erases the private data directory it was using, and says so if that
     * fails rather than leaving the user to assume a private window cleaned up after itself.
     */
    private fun forgetSession() {
        val name = ghostProfileName
        ghostProfileName = null
        if (name != null) runCatching { ProfileStore.getInstance().deleteProfile(name) }
        if (isolation == PhormiGhostPolicy.ISOLATION_DATA_DIRECTORY && !forgetPrivateStorage()) {
            Toast.makeText(
                applicationContext,
                "Ghost mode could not erase its private storage. The next Ghost session erases " +
                    "it before it opens.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun closeFullscreen() {
        fullscreen?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        fullscreen = null; fullscreenCallback?.onCustomViewHidden(); fullscreenCallback = null
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        sitePermissions.onResult(code)
    }
    override fun onActivityResult(code: Int, result: Int, data: android.content.Intent?) {
        super.onActivityResult(code, result, data)
        if (code == FILE_CHOOSER_REQUEST) {
            fileCallback?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(result, data))
            fileCallback = null
        }
    }
    override fun onDestroy() {
        sitePermissions.cancel()
        closeFullscreen()
        fileCallback?.onReceiveValue(null); fileCallback = null
        if (::host.isInitialized) host.removeAllViews()
        tabs.forEach { runCatching { it.webView.destroy() } }
        tabs.clear()
        pendingHttpWarnings.clear()
        if (!isChangingConfigurations) forgetSession()
        super.onDestroy()
    }

    private companion object {
        val startupExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "phormi-ghost-webview-startup").apply { isDaemon = true }
        }
        const val KEY_STARTUP_FRESH = "ghost_startup_fresh"
        const val KEY_PROFILE = "ghost_profile"
        const val KEY_URLS = "ghost_urls"
        const val KEY_ACTIVE = "ghost_active"
        const val KEY_SELECTION = "ghost_selection_mode"
        const val KEY_SELECTED = "ghost_selected_ids"
        const val BLANK = "about:blank"
        const val FILE_CHOOSER_REQUEST = 7042
    }
}
