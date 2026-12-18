package com.uong.phormi

import android.app.Application
import android.webkit.WebView

/** Process initialization only. Browser tabs and downloads are owned by their respective surfaces. */
class PhormiRepairApplication : Application() {
    companion object { var ghostStorageReady = false; private set }
    private val ghostProcess: Boolean get() = android.os.Build.VERSION.SDK_INT >= 28 &&
        android.app.Application.getProcessName().endsWith(":ghost")
    private val themeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "theme_mode") android.os.Handler(android.os.Looper.getMainLooper()).post { PhormiUiColors.applyTheme(this) }
    }
    override fun onCreate() {
        // Ghost mode uses its own process and must have a separate Chromium data directory.
        if (android.os.Build.VERSION.SDK_INT >= 28 &&
            android.app.Application.getProcessName().endsWith(":ghost")) {
            // The suffix is the whole of Ghost mode's isolation, and the policy owns the name
            // so the process that sets it and the session that erases it cannot drift apart.
            ghostStorageReady = runCatching {
                WebView.setDataDirectorySuffix(PhormiGhostPolicy.DATA_SUFFIX)
            }.isSuccess
        }
        super.onCreate()
        PhormiUiColors.applyTheme(this)
        // The IME shares this process (the ghost WebView process never shows a keyboard). Opening its
        // preference files and decoding the default language's word list and the learned-word tables
        // now, off the main thread, means a cold keyboard show does not start with disk reads.
        if (!ghostProcess) {
            // The VPN outlives its screen: the tunnel, the engine and the shade entry all do, so
            // the evidence is watched for as long as the process lives. The ghost process runs no
            // VPN screen and has no business holding a network callback.
            // The embedded engine does not use upstream's managed-app restrictions UI.
            // Its newer service still expects these defaults to be initialized on process start.
            de.blinkt.openvpn.core.GlobalPreferences.setInstance(false, false, false)
            PhormiVpnMonitor.start(this)
            PhormiKeyboardPreferences.warm(this)
            Thread({
                runCatching { PhormiKeyboardDictionary.warm(this, java.util.Locale.getDefault()); PhormiKeyboardTextEngine.warm(this) }
            }, "phormi-keyboard-warmup").start()
        }
        getSharedPreferences("phormi_tabs", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(themeListener)
        PhormiNotificationManager.ensureChannels(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {
                if (activity is MainActivity || activity is MenuActivity || activity is TabsOverviewActivity ||
                    activity is BookmarksActivity || activity is FavoritesActivity || activity is AccountsActivity ||
                    activity is HistoryActivity || activity is PhormiSecurityCenterActivity ||
                    activity is PhormiBrowserSettingsActivity || activity is PhormiKeyboardSettingsActivity || activity is GhostActivity)
                    PhormiWindowInsets.apply(activity)
            }
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
        // No Activity polling/reflection here. A second download listener used to replace
        // MainActivity's listener, losing its source WebView and breaking blob downloads.
        // Browser AI now has exactly one queue consumer in MainActivity.
    }
}
