package com.uong.phormi

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.inputmethodservice.InputMethodService
import android.inputmethodservice.InputMethodService.Insets
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import java.util.Locale
import kotlin.math.roundToInt

/** Phormi IME. Every panel uses one fixed viewport; long content scrolls inside it. */
class PhormiKeyboardServiceV2 : InputMethodService() {
    companion object {
        private const val PREFS = "phormi_keyboard_pending"
        private const val KEY_PENDING_URI = "pending_uri"
        private const val KEY_PENDING_TEXT = "pending_text"
        /** Width a freshly undocked panel starts at (share of the available width). */
        private const val DEFAULT_FLOATING_WIDTH_SCALE = 0.78f
        private var instance: PhormiKeyboardServiceV2? = null
        fun activeInstance(): PhormiKeyboardServiceV2? = instance
        fun commitPickedContent(context: Context, uri: Uri): Boolean {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_URI, uri.toString()).remove(KEY_PENDING_TEXT)
                .putLong("picked_at", System.currentTimeMillis()).apply()
            instance?.showPendingInput()
            return false // Explicit insertion is required after returning to an editor.
        }
        fun startIntegratedVoiceRecognitionFromContext(context: Context, localeTag: String) { instance?.startIntegratedVoiceRecognition(localeTag) }
        fun commitExternalText(context: Context, text: String): Boolean {
            if (text.isBlank()) return false
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_TEXT, text.take(4000)).remove(KEY_PENDING_URI)
                .putLong("picked_at", System.currentTimeMillis()).apply()
            instance?.showPendingInput()
            return false
        }
    }
    enum class Panel { KEYBOARD, CURSOR, EMOJI, CLIPBOARD, AI_EMOJI, TOOLS, MEDIA, SETTINGS, DRAW }
    private enum class KeyboardPage { LETTERS, NUMBERS, SYMBOLS }
    /** Size/position the IME window is asked for. Compared field-wise to skip redundant relayouts. */
    private data class WindowTarget(val width: Int, val height: Int, val gravity: Int, val x: Int, val y: Int, val floating: Boolean, val panel: IntArray) {
        override fun equals(other: Any?): Boolean = other is WindowTarget && width == other.width && height == other.height &&
            gravity == other.gravity && x == other.x && y == other.y && floating == other.floating && panel.contentEquals(other.panel)
        override fun hashCode(): Int = 31 * (31 * (31 * (31 * (31 * (31 * width + height) + gravity) + x) + y) + floating.hashCode()) + panel.contentHashCode()
    }
    private var panel = Panel.KEYBOARD
    private var page = KeyboardPage.LETTERS
    private var shift = false
    private var capsLock = false
    private var autoShift = false
    private var shiftKeyView: TextView? = null
    private var renderedShiftState = -1
    private var emojiCategory = 0
    private var symbolCategory = "Common"
    private var editorInfo: EditorInfo? = null
    private var clipboardListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var cursorSelecting = false
    private var cursorByWord = false
    private var cursorPointerMode = false
    private var cursorDragging = false
    private val letterButtons = mutableListOf<Pair<TextView, String>>()
    // The built input view is reused across shows while nothing that shapes it has changed;
    // see render() / onStartInputView. Rebuilding on every show is what made the keyboard slow to appear.
    private var inputViewCache: View? = null
    private var inputViewSignature: String? = null
    private var appliedWindow: WindowTarget? = null
    /** Language whose word list has already been requested on a worker. */
    private var warmedLocale: Locale? = null
    /** Status line under the toolbar while voice typing; updated in place between renders. */
    private var voiceStatusView: TextView? = null
    /** The elevated card inside the floating window (null while docked). */
    private var floatingPanel: View? = null
    private var floatingOverlay: PhormiKeyboardResizeOverlay? = null
    /** Placement while a drag/resize gesture is in flight; cleared once the geometry is persisted. */
    private var liveFloating: PhormiKeyboardGeometry.Floating? = null
    private var hangulKeys = ""
    private fun finishHangul() {
        if (hangulKeys.isNotEmpty()) currentInputConnection?.finishComposingText()
        hangulKeys = ""
    }
    private fun insertHangul(base: String): Boolean {
        if (PhormiKeyboardTextEngine.localeFor(editorInfo).language != "ko" || !PhormiHangulComposer.accepts(base)) return false
        val connection = currentInputConnection ?: return true
        if (hangulKeys.length >= 64) finishHangul()
        hangulKeys += if (shift || capsLock) PhormiHangulComposer.shifted(base) else base
        if (!connection.setComposingText(PhormiHangulComposer.compose(hangulKeys), 1)) hangulKeys = ""
        if (!capsLock) shift = false
        autoShift = false
        refreshAfterTextKey()
        return true
    }
    private var inputSession = 0L
    private val glideWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var glideFuture: java.util.concurrent.Future<*>? = null
    private var glideGeneration = 0L
    private var glidePending = false
    private var glideCandidates = emptyList<String>()
    private var glideComposing = false
    private fun finishGlide(space: Boolean = false) {
        glideGeneration++; glideFuture?.cancel(true); glidePending = false
        if (glideComposing) {
            currentInputConnection?.finishComposingText()
            if (space) currentInputConnection?.commitText(" ", 1)
        }
        glideCandidates = emptyList(); glideComposing = false
        lastPredictionWord = ""; lastPredictionPrevious = ""
    }
    private fun canGlide(): Boolean = PhormiKeyboardPreferences.glide(this) &&
        PhormiKeyboardTextEngine.shouldUsePredictions(editorInfo) &&
        PhormiKeyboardTextEngine.localeFor(editorInfo).language in PhormiGlideDecoder.languages

    private fun decodeGlide(trace: List<PhormiGlideDecoder.Point>, keys: Map<Char, PhormiGlideDecoder.Point>) {
        if (!canGlide()) return
        finishGlide()
        val connection = currentInputConnection ?: return
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        val capital = shift || capsLock || autoShift
        val allCaps = capsLock
        val generation = ++glideGeneration
        val session = inputSession
        glidePending = true; refreshPredictionStrip()
        glideFuture = glideWorker.submit {
            val result = runCatching { PhormiGlideDecoder.decode(trace, keys,
                PhormiKeyboardDictionary.glideWords(applicationContext, locale), locale) }.getOrDefault(emptyList())
            repeatHandler.post {
                if (generation != glideGeneration || session != inputSession || !isInputViewShown || !canGlide() ||
                    locale != PhormiKeyboardTextEngine.localeFor(editorInfo)) return@post
                glidePending = false
                glideCandidates = result.map { candidate ->
                    if (allCaps) candidate.word.uppercase(locale)
                    else if (capital) candidate.word.replaceFirstChar { it.titlecase(locale) } else candidate.word
                }
                if (glideCandidates.isNotEmpty()) {
                    connection.beginBatchEdit()
                    try {
                        val previous = connection.getTextBeforeCursor(1, 0)?.lastOrNull()
                        if (previous?.isLetterOrDigit() == true) connection.commitText(" ", 1)
                        glideComposing = true
                        if (!connection.setComposingText(glideCandidates.first(), 1)) {
                            glideComposing = false; glideCandidates = emptyList()
                        }
                    } finally { connection.endBatchEdit() }
                    if (!capsLock) shift = false
                    autoShift = false; updateLetterLabels()
                } else android.widget.Toast.makeText(this, "Gesture not recognized — try again or tap the word", android.widget.Toast.LENGTH_SHORT).show()
                refreshPredictionStrip()
            }
        }
    }
    private fun showGlideCandidates(row: LinearLayout): Boolean {
        if (!glidePending && glideCandidates.isEmpty()) return false
        row.removeAllViews()
        if (glidePending) row.addView(TextView(this).apply { text = "Recognizing gesture…"; setTextColor(themeText()); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -1))
        else glideCandidates.forEach { word ->
            row.addView(pill(word) {
                if (glideComposing) currentInputConnection?.setComposingText(word, 1)
                finishGlide(); refreshPredictionStrip()
            }.apply { contentDescription = "Glide candidate $word" }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        return true
    }
    private var voiceStatus = ""
    private var voiceActive = false
    private var accentPopup: android.widget.PopupWindow? = null
    private val wallpaperWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var wallpaperUriLoaded: String? = null
    private var wallpaperUriLoading: String? = null
    private var wallpaperBitmap: android.graphics.Bitmap? = null
    private val wallpaperTargets = mutableMapOf<String, MutableList<java.lang.ref.WeakReference<View>>>()
    private var aiEmojiContext = ""
    private var confirmClearClipboard = false
    // Fixed inset the docked IME window extends behind the system navigation zone.
    // Zero in floating mode; refined from real window insets once they arrive.
    private var appliedDockedInsetPx = 0
    private var navigationBarResourcePx: Int? = null
    /** Physical display height; rotation-sensitive, dropped in onConfigurationChanged. */
    private var physicalScreenHeightPxCache = 0
    /** The docked keyboard's system-navigation inset. */
    private var dockedStripView: android.widget.FrameLayout? = null
    /** Live window rect of the floating keyboard: [x, y, width, height] in px. */
    private var floatingRect = intArrayOf(0, 0, 0, 0)
    private data class AutoCorrection(val original: String, val corrected: String, val time: Long)
    private var lastAutoCorrection: AutoCorrection? = null
    // A suggestion the user explicitly tapped must never be re-autocorrected by
    // the trailing space commit. Without this, choosing "receive" could silently
    // turn into a different dictionary word.
    private var suppressAutoCorrectOnce = false
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null
    private var predictionRow: LinearLayout? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var predictionRefreshRunnable: Runnable? = null
    private var lastPredictionWord = ""
    private var lastPredictionPrevious = ""

    override fun onCreate() {
        super.onCreate(); instance = this
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardListener = ClipboardManager.OnPrimaryClipChangedListener { PhormiKeyboardClipboardStore.capturePrimaryClipboard(this) }
        clipboardListener?.let { cm?.addPrimaryClipChangedListener(it) }
    }
    override fun onDestroy() {
        PhormiBrowserPointerBridge.hide()
        finishGlide(); finishHangul()
        glideWorker.shutdownNow()
        wallpaperWorker.shutdownNow()
        wallpaperBitmap = null
        stopVoice(false)
        stopRepeat()
        predictionRefreshRunnable?.let { repeatHandler.removeCallbacks(it) }; predictionRefreshRunnable = null
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardListener?.let { cm?.removePrimaryClipChangedListener(it) }; clipboardListener = null
        inputViewCache = null; inputViewSignature = null; appliedWindow = null
        floatingPanel = null; floatingOverlay = null; liveFloating = null
        if (instance === this) instance = null; super.onDestroy()
    }
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        if (!restarting) {
            PhormiBrowserPointerBridge.hide()
            cursorSelecting = false; cursorByWord = false; cursorPointerMode = false; cursorDragging = false
        }
        finishGlide(); finishHangul()
        stopVoice(false)
        inputSession++
        super.onStartInput(attribute, restarting); editorInfo = attribute
        if (!restarting) { page = KeyboardPage.LETTERS; capsLock = false; shift = false; panel = Panel.KEYBOARD }
        lastAutoCorrection = null; lastPredictionWord = ""; lastPredictionPrevious = ""
        confirmClearClipboard = false
        autoShift = PhormiKeyboardPreferences.autoCaps(this) && PhormiKeyboardTextEngine.autoCapitalize(currentInputConnection, attribute)
        if (!restarting) panel = Panel.KEYBOARD
        // Suggestions from the previous field must not flash in the strip of the new one. The
        // placeholder is free to build; the real suggestions arrive via the posted refresh below.
        if (!restarting) resetPredictionStrip()
        // Editor round-trips and the word list load stay off the show path: the lexicon for
        // this field's language is decoded on a worker so the first typed key finds it ready.
        val locale = PhormiKeyboardTextEngine.localeFor(attribute)
        if (!restarting && warmedLocale != locale && PhormiKeyboardTextEngine.shouldUsePredictions(attribute)) {
            warmedLocale = locale
            val app = applicationContext
            Thread({
                runCatching { PhormiKeyboardDictionary.warm(app, locale); PhormiKeyboardTextEngine.warm(app) }
            }, "phormi-keyboard-warmup").start()
        }
        // Build the input view here, where the field is already known, so the show callback itself
        // does no view construction (see onStartInputView). Identical fields reuse the cached tree.
        ensureInputView()
    }
    /** Install a freshly built input view unless the cached one already matches the current state. */
    private fun ensureInputView() {
        if (inputViewCache == null || inputViewSignature != renderSignature()) setInputView(render())
    }
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        editorInfo = info ?: editorInfo
        if (!restarting) panel = Panel.KEYBOARD
        // Keep the IME window transition-free from the moment Android starts
        // showing it. This prevents a stale/miniature copy from appearing
        // during the show/hide handoff.
        runCatching {
            getWindow().window?.setWindowAnimations(0)
            getWindow().window?.decorView?.animate()?.cancel()
        }
        applyPendingInput()
        // The view was built in onStartInput (or reused from the previous show). Only rebuild it
        // when state changed in between (e.g. the panel was reset on a non-restarting start), so a
        // normal show does no view construction at all.
        ensureInputView()
        updateLetterLabels()
        updateShiftKeyAppearance()
        applyKeyboardWindowSize()
        // Runs after the first frame; see refreshPredictionStrip for why the strip never waits on the editor.
        schedulePredictionRefresh()
    }
    override fun onUpdateSelection(oldSelStart:Int, oldSelEnd:Int, newSelStart:Int, newSelEnd:Int, candidatesStart:Int, candidatesEnd:Int) {
        super.onUpdateSelection(oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd)
        if (hangulKeys.isNotEmpty() && (candidatesStart < 0 || newSelStart != newSelEnd || newSelEnd != candidatesEnd)) finishHangul()
        if ((glidePending && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)) ||
            (glideComposing && (candidatesStart < 0 || newSelStart != newSelEnd || newSelEnd != candidatesEnd))) finishGlide()
        if(panel==Panel.KEYBOARD && page==KeyboardPage.LETTERS){
            schedulePredictionRefresh()
            if(PhormiKeyboardPreferences.autoCaps(this)){
                autoShift=PhormiKeyboardTextEngine.autoCapitalize(currentInputConnection,editorInfo)
            }
            updateShiftKeyAppearance()
        }
    }

    override fun onFinishInput() { PhormiBrowserPointerBridge.hide(); cursorDragging = false; finishGlide(); finishHangul(); inputSession++; stopVoice(false); accentPopup?.dismiss(); stopRepeat(); editorInfo = null; super.onFinishInput() }
    override fun onUnbindInput() { PhormiBrowserPointerBridge.hide(); cursorDragging = false; finishGlide(); finishHangul(); inputSession++; stopVoice(false); accentPopup?.dismiss(); stopRepeat(); editorInfo = null; super.onUnbindInput() }
    override fun onFinishInputView(finishingInput: Boolean) {
        PhormiBrowserPointerBridge.hide(); cursorDragging = false
        finishGlide(); finishHangul()
        stopVoice(false)
        accentPopup?.dismiss()
        stopRepeat()
        // Do not rebuild/reposition the input view during dismissal. Rebuilding
        // here can produce a brief duplicate/miniature keyboard flash.
        runCatching { getWindow().window?.setWindowAnimations(0) }
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowShown() {
        runCatching {
            getWindow().window?.setWindowAnimations(0)
            getWindow().window?.decorView?.animate()?.cancel()
        }
        super.onWindowShown()
        // Settings may have changed while the IME was hidden (e.g. toggling
        // suggestions/autocorrect in the standalone keyboard settings). Force
        // the reserved strip to re-read those preferences instead of showing
        // the cached result from the previous session.
        lastPredictionWord = ""
        lastPredictionPrevious = ""
        suppressAutoCorrectOnce = false
        schedulePredictionRefresh()
        // The decor view has a frame by now, so the hidden-bottom probe can correct an
        // under-estimated navigation zone before the first key press (see navigationBarProbePx).
        refreshDockedInsetProbe()
    }

    override fun onWindowHidden() {
        stopVoice(false)
        accentPopup?.dismiss()
        stopRepeat()
        runCatching {
            getWindow().window?.setWindowAnimations(0)
            getWindow().window?.decorView?.animate()?.cancel()
        }
        super.onWindowHidden()
    }
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: android.view.inputmethod.InputMethodSubtype?) {
        finishGlide(); finishHangul(); page = KeyboardPage.LETTERS
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        lastPredictionWord = ""; lastPredictionPrevious = ""
        if (isInputViewShown) setInputView(render())
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        finishGlide(); finishHangul()
        super.onConfigurationChanged(newConfig)
        physicalScreenHeightPxCache = 0
        navigationBarResourcePx = null
        applyKeyboardWindowSize()
        if (isInputViewShown) setInputView(render())
    }
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (outInsets.contentTopInsets < outInsets.visibleTopInsets) outInsets.contentTopInsets = outInsets.visibleTopInsets
        // Floating: the window is the panel plus a transparent shadow margin. Only the card
        // itself may swallow touches; the margin (and everything else on screen) passes them
        // to the app, exactly like Gboard's floating keyboard. The region is window-relative.
        val card = floatingPanel ?: return
        if (card.width <= 0 || card.height <= 0) return
        val location = IntArray(2)
        card.getLocationInWindow(location)
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(location[0], location[1], location[0] + card.width, location[1] + card.height)
    }
    override fun onEvaluateFullscreenMode(): Boolean = false
    override fun onCreateInputView(): View = render().also { applyKeyboardWindowSize() }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        // The framework's default is MATCH_PARENT × WRAP_CONTENT; our view pins its own height to
        // the target below, so re-apply the geometry the framework just reset.
        if (!isFullscreen && !isCandidatesOnly) { appliedWindow = null; applyKeyboardWindowSize(win) }
    }

    /**
     * Height of the system navigation zone. The IME window deliberately extends behind
     * this zone so the keyboard is flush with the physical bottom edge; the root
     * padding then keeps the lowest key row clear of the gesture pill / navigation bar.
     *
     * A zero estimate here was the "keyboard floats above a gap" bug: on gesture
     * navigation the `navigation_bar_height` resource reports 0, the window stopped
     * above the system zone, and the keyboard's own padding pushed the keys further up.
     */
    private fun systemNavigationBarEstimatePx(): Int {
        if (PhormiKeyboardPreferences.floating(this)) return 0
        val fromInsets = appliedDockedInsetPx
        if (fromInsets > 0) return fromInsets
        // Looked up on every measure until the real inset arrives; the resource query is not free.
        val fromResource = navigationBarResourcePx ?: runCatching {
            val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (id != 0) resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0).also { navigationBarResourcePx = it }
        // 0 means "no channel answered", not "24dp": the floor for the silent case is decided by
        // dockedInsetForWindowPx from whether the window provably reaches the physical edge.
        return fromResource
    }

    /** Physical display height, navigation zone included, on every OEM. */
    private fun physicalScreenHeightPx(): Int {
        val cached = physicalScreenHeightPxCache
        if (cached > 0) return cached
        val wm = getSystemService(android.view.WindowManager::class.java) ?: return 0
        val value = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                wm.maximumWindowMetrics.bounds.height()
            } else {
                val metrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(metrics)
                metrics.heightPixels
            }
        }.getOrDefault(0)
        if (value > 0) physicalScreenHeightPxCache = value
        return value
    }

    /**
     * The navigation zone as ordinary app windows see it: the physical edge minus the height this
     * process's configuration is given. Works on OEMs whose IME container swallows insets, visible
     * frames and the navigation_bar_height dimen alike, because app configs still shrink for bars.
     */
    private fun navigationBarMetricsDiffPx(): Int {
        if (PhormiKeyboardPreferences.floating(this)) return 0
        val physical = physicalScreenHeightPx()
        if (physical <= 0) return 0
        return (physical - resources.displayMetrics.heightPixels).coerceAtLeast(0)
    }

    /** True when our window's bottom edge sits at the physical bottom, so a bar may overlap it. */
    private fun windowReachesPhysicalBottom(): Boolean {
        val decor = getWindow()?.window?.decorView ?: return false
        if (decor.height <= 0) return false
        val physical = physicalScreenHeightPx()
        if (physical <= 0) return false
        val loc = IntArray(2)
        decor.getLocationOnScreen(loc)
        return kotlin.math.abs(physical - (loc[1] + decor.height)) <= 2
    }

    /**
     * The slice of our own window the system hides below the visible display frame: the true
     * navigation-zone overlap, measured instead of guessed. Some OEM IME containers dispatch
     * bottom insets of 0 and ship a `navigation_bar_height` of 0 while still drawing an opaque
     * bar over the window's lowest row; the visible frame still knows where it stops.
     */
    private fun navigationBarProbePx(): Int {
        if (PhormiKeyboardPreferences.floating(this)) return 0
        val decor = getWindow()?.window?.decorView ?: return 0
        if (decor.height <= 0) return 0
        val visible = android.graphics.Rect()
        runCatching { decor.getWindowVisibleDisplayFrame(visible) }
        return (decor.height - visible.bottom).coerceAtLeast(0)
    }

    private fun dockedInsetForWindowPx(): Int {
        if (PhormiKeyboardPreferences.floating(this)) return 0
        val probe = navigationBarProbePx()
        val metrics = navigationBarMetricsDiffPx()
        val resource = systemNavigationBarEstimatePx()
        val answered = maxOf(appliedDockedInsetPx, probe, metrics, resource)
        // The window always covers the system navigation zone so no gap can appear; the inset is
        // the strongest of what the OS dispatched, what hides our window's bottom, what app
        // configs shrink by and what the navigation_bar_height resource reports. When no channel
        // can name the bar yet the window provably reaches the physical edge, assume a standard
        // 48dp bar: a themed chin is cosmetic, a bar over the space row is not.
        val floor = if (answered > 0 || !windowReachesPhysicalBottom()) dp(16) else dp(48)
        return PhormiKeyboardGeometry.dockedInsetPx(appliedDockedInsetPx, probe, metrics, resource, floor, dp(120))
    }

    /**
     * Re-measure the navigation zone once the window has a frame and, when the answer moved,
     * re-pad the key rows clear of it and re-size the window. Posted: the probe needs a laid-out
     * decor view, and the insets path must stay allocation-free.
     */
    private fun refreshDockedInsetProbe() {
        if (PhormiKeyboardPreferences.floating(this)) return
        val strip = dockedStripView ?: return
        strip.post {
            if (PhormiKeyboardPreferences.floating(this)) return@post
            val inset = dockedInsetForWindowPx()
            if (strip.layoutParams.height == inset) return@post
            applyDockedInset(inset)
        }
    }

    /** Re-height the navigation-zone inset and re-size the window to match. */
    private fun applyDockedInset(inset: Int) {
        val strip = dockedStripView ?: return
        strip.layoutParams.height = inset
        strip.requestLayout()
        applyKeyboardWindowSize()
        inputViewCache?.requestLayout()
    }

    /** Reserve the system navigation zone without hiding cursor controls in the typing keys. */
    private fun navigationInsetStrip(): FrameLayout = FrameLayout(this).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun screenWidthDp(): Int = (resources.displayMetrics.widthPixels.coerceAtLeast(dp(1)) / density()).toInt().coerceAtLeast(240)
    private fun screenHeightDp(): Int = (resources.displayMetrics.heightPixels.coerceAtLeast(dp(1)) / density()).toInt().coerceAtLeast(240)
    private fun availableWidthPx(): Int = getMaxWidth().coerceAtLeast(dp(240))
    /** Transparent margin around the floating card; the drop shadow is drawn inside it. */
    private fun floatingMarginPx(): Int = dp(10)

    /**
     * The IME window we want for the current mode, plus the on-screen rect of the floating card.
     *
     * Docked: full-width panel (× width scale) at the bottom, height = keyboard content plus
     * the navigation-zone inset it extends behind, so the bottom row is never hidden.
     * Floating: the card plus margin, placed from the persisted offsets (see
     * [PhormiKeyboardGeometry]). The window is no larger than the card, so an `adjustResize` app
     * only ever gives up the strip between the card's top edge and the bottom of the screen, and
     * touches in the transparent margin fall through to it.
     */
    private fun windowTarget(): WindowTarget {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(dp(1))
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(dp(1))
        val available = availableWidthPx()
        val widthScale = PhormiKeyboardPreferences.widthScale(this)
        val heightScale = PhormiKeyboardPreferences.heightScale(this)
        if (PhormiKeyboardPreferences.floating(this)) {
            val margin = floatingMarginPx()
            val panelW = PhormiKeyboardGeometry.fitPanel((available * widthScale).roundToInt(), screenW, margin, dp(220))
            val panelH = PhormiKeyboardGeometry.fitPanel(
                dp(PhormiKeyboardMetrics.floatingHeightDp(screenWidthDp(), widthScale, heightScale)), screenH, margin, dp(200))
            val placement = PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin,
                PhormiKeyboardPreferences.offsetX(this), PhormiKeyboardPreferences.offsetY(this))
            val window = placement.window
            return WindowTarget(window[2], window[3], Gravity.TOP or Gravity.START, window[0], window[1], true, placement.panel)
        }
        val height = dp(PhormiKeyboardMetrics.windowHeightDp(screenWidthDp(), screenHeightDp(), heightScale, false)) + dockedInsetForWindowPx()
        val width = (available * widthScale).roundToInt().coerceIn(dp(220), available)
        return WindowTarget(width, height, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, false,
            intArrayOf(0, (screenH - height).coerceAtLeast(0), width, height))
    }

    /** Height the input view must measure to: the whole IME window (see PhormiKeyboardWindowRoot). */
    private fun inputViewHeightPx(): Int = liveFloating?.window?.get(3) ?: windowTarget().height

    /** Apply the window geometry, touching the WindowManager only when something actually changed. */
    private fun applyKeyboardWindowSize(win: Window? = getWindow().window) {
        val window = win ?: return
        if (liveFloating != null) return // the finger owns the window until the gesture commits
        val target = windowTarget()
        floatingRect = target.panel
        val current = window.attributes
        if (appliedWindow == target && current.width == target.width && current.height == target.height &&
            current.gravity == target.gravity && current.x == target.x && current.y == target.y) return
        val attrs = current
        // Disable the IME window transition animation so dismissing it does not briefly
        // flash a miniature/preview copy before the window disappears.
        runCatching {
            window.setWindowAnimations(0)
            window.decorView.animate().cancel()
        }
        // Floating keyboard: transparent window so the rounded, elevated card reads as a card
        // over the app and its shadow has room. Docked: the theme surface fills behind the keys.
        val background: Drawable = if (target.floating) android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            else android.graphics.drawable.ColorDrawable(themeBackground())
        if (appliedWindow?.floating != target.floating || appliedWindow == null) window.setBackgroundDrawable(background)
        attrs.gravity = target.gravity
        attrs.x = target.x
        attrs.y = target.y
        window.attributes = attrs
        window.setLayout(target.width, target.height)
        appliedWindow = target
    }

    /** Live window move/resize from the floating frame. No re-render; the window just follows. */
    private fun applyFloatingRectLive(x: Int, y: Int, width: Int, height: Int) {
        val window = getWindow().window ?: return
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(dp(1))
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(dp(1))
        val placement = PhormiKeyboardGeometry.windowForPanel(screenW, screenH, x, y, width, height, floatingMarginPx())
        val windowRect = placement.window
        val attrs = window.attributes
        attrs.gravity = Gravity.TOP or Gravity.START
        attrs.x = windowRect[0]
        attrs.y = windowRect[1]
        window.attributes = attrs
        window.setLayout(windowRect[2], windowRect[3])
        appliedWindow = null
        liveFloating = placement
        floatingRect = placement.panel
        // The pinned view height follows the live window so the card (and its keys) reshape
        // continuously instead of snapping when the finger lifts.
        inputViewCache?.requestLayout()
    }

    /** Gesture ended: persist the floating geometry once, then re-render keys with it. */
    private fun commitFloatingRect() {
        liveFloating = null
        if (floatingRect.size != 4) return
        val available = availableWidthPx().toFloat()
        val x = floatingRect[0]; val y = floatingRect[1]; val w = floatingRect[2]; val h = floatingRect[3]
        val widthScale = PhormiKeyboardGeometry.widthScaleFor(w, available.toInt(),
            PhormiKeyboardMetrics.MIN_WIDTH_SCALE, PhormiKeyboardMetrics.MAX_WIDTH_SCALE)
        PhormiKeyboardPreferences.setWidthScale(this, widthScale)
        PhormiKeyboardPreferences.setHeightScale(this,
            PhormiKeyboardMetrics.floatingHeightScaleFor(screenWidthDp(), widthScale, (h / density()).roundToInt()))
        val offsets = PhormiKeyboardGeometry.offsetsFor(
            resources.displayMetrics.widthPixels.coerceAtLeast(dp(1)),
            resources.displayMetrics.heightPixels.coerceAtLeast(dp(1)), x, y, w, h, floatingMarginPx())
        PhormiKeyboardPreferences.setOffsetX(this, offsets.first)
        PhormiKeyboardPreferences.setOffsetY(this, offsets.second)
        if (isInputViewShown) setInputView(render())
    }

    /** Apply height/width/floating preferences to the live IME window and key layout. */
    fun applySizingPreferences() {
        applyKeyboardWindowSize()
        if (isInputViewShown) setInputView(render())
    }

    /** Switch between the docked and the floating keyboard (Tools → Float/Dock, floating toolbar → Dock). */
    private fun setFloatingMode(next: Boolean) {
        PhormiKeyboardPreferences.setFloating(this, next)
        PhormiKeyboardPreferences.setOffsetX(this, 0f)
        PhormiKeyboardPreferences.setOffsetY(this, 0f)
        // Floating starts slightly narrower so it reads as a panel; docked is full width.
        PhormiKeyboardPreferences.setWidthScale(this, if (next) DEFAULT_FLOATING_WIDTH_SCALE else 1f)
        if (isInputViewShown) setInputView(render())
        applyKeyboardWindowSize()
    }

    private fun density(): Float = resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density()).roundToInt().coerceAtLeast(1)
    private fun scale(): Float = PhormiKeyboardPreferences.heightScale(this)
    private fun scaled(value: Int): Int = dp((value * scale()).roundToInt())
    private fun keyboardContentWidthDp(): Float {
        val available = getMaxWidth().coerceAtLeast(dp(240)) / density()
        return (available * PhormiKeyboardPreferences.widthScale(this) - 14f).coerceAtLeast(120f)
    }
    /** Height the key rows are laid out in for the current mode (dp). */
    private fun keyboardHeightDp(heightScale: Float): Int = if (PhormiKeyboardPreferences.floating(this))
        PhormiKeyboardMetrics.floatingHeightDp(screenWidthDp(), PhormiKeyboardPreferences.widthScale(this), heightScale)
    else PhormiKeyboardMetrics.windowHeightDp(screenWidthDp(), screenHeightDp(), heightScale, false)
    private fun keyTextSize(label: String, rowKeys: Int = 10): Float {
        val width = PhormiKeyboardMetrics.keyWidthDp(keyboardContentWidthDp(), rowKeys)
        val floating = PhormiKeyboardPreferences.floating(this)
        val height = PhormiKeyboardMetrics.keyHeightDp(keyboardHeightDp(PhormiKeyboardPreferences.heightScale(this)),
            PhormiKeyboardPreferences.heightScale(this),
            rowCount = if (floating) PhormiKeyboardMetrics.FLOATING_ROWS else 3, floating = floating)
        return PhormiKeyboardMetrics.keyTextSp(label, width, height,
            resources.configuration.fontScale * PhormiKeyboardPreferences.keyTextScale(this))
    }
    private fun theme(): Int = PhormiKeyboardPreferences.theme(this)
    private fun themeBackground(): Int = when (theme()) { 1 -> Color.rgb(20,24,29); 2 -> Color.rgb(7,24,42); 3 -> Color.rgb(242,244,247); 4 -> Color.rgb(38,45,58); 5 -> Color.rgb(17,55,42); 6 -> Color.rgb(61,28,48); 7 -> Color.rgb(69,54,38); else -> Color.rgb(25,38,83) }
    private fun themeKey(): Int = when (theme()) { 1 -> Color.rgb(48,53,61); 2 -> Color.rgb(18,52,79); 3 -> Color.WHITE; 4 -> Color.rgb(55,65,81); 5 -> Color.rgb(26,78,58); 6 -> Color.rgb(86,38,64); 7 -> Color.rgb(92,70,48); else -> Color.rgb(41,54,102) }
    private fun themePill(): Int = when (theme()) { 1 -> Color.rgb(37,42,49); 2 -> Color.rgb(15,45,69); 3 -> Color.rgb(224,228,234); 4 -> Color.rgb(47,58,73); 5 -> Color.rgb(20,63,48); 6 -> Color.rgb(70,31,53); 7 -> Color.rgb(78,59,41); else -> Color.rgb(44,59,118) }
    private fun themeText(): Int = if (theme() == 3) Color.rgb(20,27,36) else Color.rgb(255,244,216)
    private fun accent(): Int = when (theme()) { 2 -> Color.rgb(65,135,220); 3 -> Color.rgb(98,72,220); 5 -> Color.rgb(52,211,153); 6 -> Color.rgb(244,114,182); 7 -> Color.rgb(245,158,11); else -> Color.rgb(157,177,255) }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), when (theme()) { 3 -> Color.rgb(205,210,218); 0 -> Color.rgb(51,64,110); else -> Color.rgb(56,68,88) })
    }
    private fun lighter(color: Int, fraction: Float = 0.22f): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * fraction).roundToInt()
        val g = (Color.green(color) + (255 - Color.green(color)) * fraction).roundToInt()
        val b = (Color.blue(color) + (255 - Color.blue(color)) * fraction).roundToInt()
        return Color.rgb(r, g, b)
    }
    /**
     * Keys visibly react to a press: a lighter fill plus a bounded ripple that starts under the
     * finger, like Gboard. The ripple is masked to the key's rounded box so it never bleeds
     * across neighbouring keys.
     */
    private fun keyBackground(base: Int, radiusDp: Int): Drawable = RippleDrawable(
        ColorStateList.valueOf(withAlpha(themeText(), 0x3C)),
        android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(lighter(base), radiusDp))
            addState(intArrayOf(), rounded(base, radiusDp))
        },
        rounded(Color.WHITE, radiusDp)
    )
    /**
     * Key label. A framework `Button` drags in the theme's Material button style — background
     * drawable, state-list animator and minimum touch target — all of which the keyboard replaces
     * straight away. An AppCompat text view with the IME's accessibility class name is several
     * times cheaper to build, and a keyboard builds ~70 of them per render.
     */
    private class KeyLabel(context: Context) : androidx.appcompat.widget.AppCompatTextView(context) {
        override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    }
    private fun root(): LinearLayout = LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL
        val floating = PhormiKeyboardPreferences.floating(this@PhormiKeyboardServiceV2)
        // Docked keyboard keeps a bottom inset equal to the system navigation zone so the
        // lowest key row is never hidden behind it; the keyboard background fills the gap.
        // Floating keyboard has no inset at all: the card around it carries the surface.
        setPadding(dp(7), dp(1), dp(7), 0)
        if (floating) background = null else setBackgroundColor(themeBackground())
        layoutParams=LinearLayout.LayoutParams(-1,-1).apply{gravity=Gravity.CENTER_HORIZONTAL}
        minimumHeight=0
        // Refine the bottom inset once the real system insets reach the IME window.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val floatingNow = PhormiKeyboardPreferences.floating(this@PhormiKeyboardServiceV2)
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
                val target = if (floatingNow) 0 else bars.bottom
                // A dispatched 0 is "no information" on OEMs that swallow IME insets, never
                // "there is no bar": keep the previous reading and let the probe/resource decide.
                if (target > 0) appliedDockedInsetPx = target
                val inset = if (floatingNow) 0 else dockedInsetForWindowPx()
                if ((dockedStripView?.layoutParams?.height ?: inset) != inset) {
                    // The estimate used at show-time may be off; re-size the window so the
                    // keyboard stays flush with the screen edge. The weighted key rows pick the
                    // corrected height up on the next layout — no view rebuild (rebuilding here was
                    // a third full render on every first show). Posted to stay off the insets path.
                    view.post { applyDockedInset(inset) }
                }
                insets
        }
        if (floating) {
            // Every floating panel (keys, emoji, clipboard, tools) gets the move handle above its
            // content so the card can be repositioned from wherever the user is. The card around
            // this root carries the rounded surface; the rectangular wallpaper is docked-only.
            floatingHandleStrip(this)
        } else {
            applyWallpaper(this)
        }
    }
    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
    private fun applyWallpaper(root: View) {
        val value = PhormiKeyboardPreferences.wallpaperUri(this) ?: return
        fun paint(target: View, bitmap: android.graphics.Bitmap) {
            target.background = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.ColorDrawable(themeBackground()),
                BitmapDrawable(resources, bitmap).apply { alpha = 72 }
            ))
        }
        if (wallpaperUriLoaded == value) { wallpaperBitmap?.let { paint(root, it) }; return }
        wallpaperTargets.getOrPut(value) { mutableListOf() }.add(java.lang.ref.WeakReference(root))
        if (wallpaperUriLoading == value) return
        wallpaperUriLoading = value
        wallpaperWorker.execute {
            val bitmap = runCatching {
                val uri = Uri.parse(value)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val options = BitmapFactory.Options()
                while (bounds.outWidth / options.inSampleSize > 1600 || bounds.outHeight / options.inSampleSize > 1200) options.inSampleSize *= 2
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            }.getOrNull()
            repeatHandler.post {
                wallpaperUriLoading = null
                if (instance === this && bitmap != null && PhormiKeyboardPreferences.wallpaperUri(this) == value) {
                    wallpaperUriLoaded = value; wallpaperBitmap = bitmap
                    wallpaperTargets.remove(value)?.forEach { ref -> ref.get()?.let { paint(it, bitmap) } }
                } else wallpaperTargets.remove(value)
            }
        }
    }
    private fun feedback(view: View) {
        if (PhormiKeyboardPreferences.haptic(this)) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP, android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
        }
        if (PhormiKeyboardPreferences.sound(this)) {
            (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK, 1.0f)
        }
    }
    private fun pill(label:String,action:()->Unit):TextView=KeyLabel(this).apply{
        text=label;textSize=13f;setTextColor(themeText());typeface=Typeface.DEFAULT_BOLD;gravity=Gravity.CENTER
        minWidth=0;minHeight=0;minimumWidth=0;minimumHeight=0;isAllCaps=false;includeFontPadding=false
        maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        setPadding(dp(7),0,dp(7),0);background=keyBackground(themePill(),dp(13));contentDescription=label;setOnClickListener{feedback(this);action()}}
    private fun keyButton(label:String,weight:Float=1f,action:()->Unit):TextView=KeyLabel(this).apply{
        val special=PhormiKeyboardEnterKeys.isFunctionKey(label)
        text=label
        textSize=keyTextSize(label)
        setTextColor(themeText())
        typeface=if(special)Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        gravity=Gravity.CENTER
        includeFontPadding=false
        minWidth=0
        minHeight=0
        minimumWidth=0
        minimumHeight=0
        isAllCaps=false
        elevation=dp(if(special)1 else 2).toFloat()
        setPadding(dp(1),0,dp(1),0)
        background=keyBackground(if(special)themePill() else themeKey(),dp(if(special)10 else 9))
        contentDescription=label
        setOnClickListener{feedback(this);action()}
        layoutParams=LinearLayout.LayoutParams(0,scaled(42),weight).apply{setMargins(dp(2),dp(1),dp(2),dp(1))}
    }
    private fun shiftButton(action:()->Unit):TextView{val state=when{capsLock->2;shift||autoShift->1;else->0};return keyButton(if(state==0)"⇧"else"⇧A",action=action).apply{background=keyBackground(when(state){2->Color.rgb(192,57,43);1->Color.rgb(255,150,120);else->themeKey()},dp(9));setTextColor(when(state){1->Color.rgb(25,38,83);0->themeText();else->Color.WHITE});contentDescription=when(state){2->"Caps lock";1->"One-letter capitalization";else->"Shift"}}}
    private fun addResizeControls(parent: LinearLayout) {
        val floating = PhormiKeyboardPreferences.floating(this)
        parent.addView(
            pill(if (floating) "Dock keyboard" else "Float keyboard") { setFloatingMode(!floating) },
            LinearLayout.LayoutParams(-1, scaled(46)).apply { setMargins(0, dp(2), 0, dp(2)) }
        )
        parent.addView(
            pill("Reset floating position and size") {
                PhormiKeyboardPreferences.resetSize(this@PhormiKeyboardServiceV2)
                if (isInputViewShown) setInputView(render())
                applyKeyboardWindowSize()
            },
            LinearLayout.LayoutParams(-1, scaled(46)).apply { setMargins(0, dp(2), 0, dp(2)) }
        )
    }
    /**
     * One evenly distributed row of compact pills (Gboard's toolbar proportions). Docked: emoji,
     * clipboard, tools, keyboard switch, mic. Floating adds Dock (return to the bottom edge) and
     * Hide, so the panel is controllable from the panel itself.
     */
    private fun toolbar(root: LinearLayout) {
        val floating = PhormiKeyboardPreferences.floating(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
            if (floating) background = rounded(withAlpha(themeText(), 0x14), dp(12))
        }
        fun add(label: String, description: String = label, weight: Float = 1f, compactLabel: String = label, action: () -> Unit) {
            val button = pill(label, action)
            button.contentDescription = description
            if (floating) {
                // Seven pills share ~300dp in a floating card: tighter type and padding keep
                // "Tools"/"Dock"/"Hide" on one line instead of ellipsizing; longer labels get a
                // short floating spelling ("Insert picked" → "Insert") while staying announced in full.
                button.text = compactLabel
                button.textSize = 12f
                button.setPadding(dp(3), 0, dp(3), 0)
                button.typeface = Typeface.DEFAULT
            }
            row.addView(button, LinearLayout.LayoutParams(0, scaled(30), weight).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        val picked = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (floating) add("Dock", "Dock the keyboard to the bottom of the screen") { setFloatingMode(false) }
        if (picked.contains(KEY_PENDING_URI) || picked.contains(KEY_PENDING_TEXT))
            add("Insert picked", weight = 2f, compactLabel = "Insert") { insertPendingInput() }
        add("😀", "Emoji") { panel = Panel.EMOJI; setInputView(render()) }
        add("📋", "Clipboard") {
            panel = Panel.CLIPBOARD
            confirmClearClipboard = false
            PhormiKeyboardClipboardStore.capturePrimaryClipboard(this)
            setInputView(render())
        }
        add("Cursor", "Cursor controls", weight = 1.35f, compactLabel = "↖") {
            cursorPointerMode = false; cursorSelecting = false; cursorByWord = false
            panel = Panel.CURSOR; setInputView(render())
        }
        add("Tools") { panel = Panel.TOOLS; setInputView(render()) }
        if (Build.VERSION.SDK_INT >= 28 && shouldOfferSwitchingToNextInputMethod()) {
            add("🌐", "Switch to the next keyboard") { runCatching { switchToNextInputMethod(false) } }
        }
        add(if (voiceActive) "Stop mic" else "Mic", if (voiceActive) "Stop voice typing" else "Voice typing") { if (voiceActive) stopVoice(true) else launchVoice() }
        if (floating) add("Hide", "Hide the keyboard") { requestHideSelf(0) }
        root.addView(row, LinearLayout.LayoutParams(-1, scaled(38)))
        // Status line (listening state, partial results) under the toolbar; updated in place by
        // refreshAfterVoiceStatus() so dictation never re-renders the keys.
        if (voiceStatus.isNotBlank()) root.addView(TextView(this).apply {
            text = voiceStatus; textSize = 12f; setTextColor(themeText()); gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            voiceStatusView = this
        }, LinearLayout.LayoutParams(-1, scaled(28)))
    }
    /**
     * Voice partial results arrive several times a second. Re-rendering the whole keyboard for
     * each one is what made dictation visibly stutter; only the status text changes, so only the
     * status view is touched (and re-shown when it was not part of the tree).
     */
    private fun refreshAfterVoiceStatus() {
        val view = voiceStatusView
        if (view != null) {
            view.text = voiceStatus
            if (view.parent == null) setInputView(render())
        } else if (isInputViewShown && voiceStatus.isNotBlank()) setInputView(render())
    }
    /**
     * Slim grab handle above the toolbar of a floating panel. Dragging it moves the panel; the
     * rest of the handle strip is inert. It replaces the old always-on frame + corner dots, which
     * read as a debugging selection box and painted over the suggestion strip.
     */
    private fun floatingHandleStrip(root: LinearLayout) {
        val grip = View(this).apply {
            background = rounded(withAlpha(themeText(), 0x66), 3).apply { setStroke(0, Color.TRANSPARENT) }
            contentDescription = "Drag handle. Drag to move the floating keyboard."
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val strip = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(grip, FrameLayout.LayoutParams(dp(56), dp(5)).apply { gravity = Gravity.CENTER })
            setOnTouchListener { _, event ->
                val overlay = floatingOverlay ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { overlay.beginMove(event.rawX, event.rawY); true }
                    MotionEvent.ACTION_MOVE -> { overlay.moveTo(event.rawX, event.rawY); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { overlay.endMove(); performClick(); true }
                    else -> false
                }
            }
        }
        root.addView(strip, LinearLayout.LayoutParams(-1, scaled(PhormiKeyboardMetrics.FLOATING_HANDLE_DP)))
    }
    private fun predictionStrip(root:LinearLayout){
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        predictionRow=row
        root.addView(row,LinearLayout.LayoutParams(-1,scaled(36)))
        // Placeholder only. Reading the editor (getTextBeforeCursor) is a synchronous round-trip
        // into the app; doing it while the keyboard is being built let a busy app hold the show
        // hostage. The real suggestions arrive through the posted refresh (schedulePredictionRefresh).
        predictionPlaceholder(row)
        lastPredictionWord = ""; lastPredictionPrevious = ""
    }
    /** Replace the strip's content with the idle hint. No editor access. */
    private fun predictionPlaceholder(row: LinearLayout) {
        row.removeAllViews()
        val enabled = PhormiKeyboardPreferences.suggestions(this) && PhormiKeyboardTextEngine.shouldUsePredictions(editorInfo)
        row.addView(TextView(this).apply {
            val autocorrect = PhormiKeyboardPreferences.autocorrect(this@PhormiKeyboardServiceV2)
            text = if (!PhormiKeyboardPreferences.suggestions(this@PhormiKeyboardServiceV2))
                "Suggestions off"
            else if (!enabled)
                "Suggestions off · " + (PhormiKeyboardTextEngine.predictionBlocker(editorInfo) ?: "this field")
            else
                "Suggestions on · autocorrect " + (if (autocorrect) "on" else "off") + " · type a word"
            // Long-press reports the field's exact declaration, so a mysterious "off" can be
            // settled with one screenshot instead of guesswork.
            setOnLongClickListener {
                val info = editorInfo
                android.widget.Toast.makeText(this@PhormiKeyboardServiceV2,
                    "field " + (info?.packageName ?: "?") +
                        " inputType=0x" + Integer.toHexString(info?.inputType ?: 0) +
                        " imeOptions=0x" + Integer.toHexString(info?.imeOptions ?: 0) +
                        " · " + (PhormiKeyboardTextEngine.predictionBlocker(info) ?: "predictions on"),
                    android.widget.Toast.LENGTH_LONG).show()
                true
            }
            textSize = 12f
            setTextColor(when (theme()) { 3 -> Color.DKGRAY; 0 -> Color.rgb(195,202,226); else -> Color.rgb(148, 163, 184) })
            gravity = Gravity.CENTER
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, scaled(30)))
    }
    /** Drop any suggestions left over from the previous field without touching the editor. */
    private fun resetPredictionStrip() {
        val row = predictionRow ?: return
        predictionPlaceholder(row)
        lastPredictionWord = ""; lastPredictionPrevious = ""
    }
    private fun schedulePredictionRefresh() {
        predictionRefreshRunnable?.let { repeatHandler.removeCallbacks(it) }
        val task = Runnable { refreshPredictionStrip() }
        predictionRefreshRunnable = task
        repeatHandler.postDelayed(task, 70L)
    }

    fun onSpellCheckerSuggestions(word: String) {
        if (panel == Panel.KEYBOARD && page == KeyboardPage.LETTERS &&
            PhormiKeyboardTextEngine.currentWord(currentInputConnection).equals(word, true)) {
            lastPredictionWord = "" // cached dictionary results arrived; re-render in the same reserved strip
            refreshPredictionStrip()
        }
    }

    private fun refreshPredictionStrip(){
        val row=predictionRow ?: return
        if (showGlideCandidates(row)) return
        if (hangulKeys.isNotEmpty()) {
            row.removeAllViews()
            row.addView(pill(PhormiHangulComposer.compose(hangulKeys) + "  ✓") { finishHangul(); refreshPredictionStrip() }, LinearLayout.LayoutParams(-1, -1))
            return
        }
        val ic=currentInputConnection
        val eligible = PhormiKeyboardTextEngine.shouldUsePredictions(editorInfo)
        val word=if (eligible) PhormiKeyboardTextEngine.currentWord(ic) else ""
        val previous=if (eligible) PhormiKeyboardTextEngine.previousWord(ic,PhormiKeyboardTextEngine.localeFor(editorInfo)) else ""
        if (word == lastPredictionWord && previous == lastPredictionPrevious && row.childCount > 0) return
        lastPredictionWord = word
        lastPredictionPrevious = previous
        row.removeAllViews()
        val enabled = PhormiKeyboardPreferences.suggestions(this) && PhormiKeyboardTextEngine.shouldUsePredictions(editorInfo)
        val suggestions = if (!enabled) emptyList() else if (word.isNotBlank())
            PhormiKeyboardTextEngine.suggestions(this, word, PhormiKeyboardTextEngine.localeFor(editorInfo))
        else PhormiKeyboardTextEngine.nextWordSuggestions(this, previous, PhormiKeyboardTextEngine.localeFor(editorInfo))
        suggestions.take(3).forEach { value ->
            val button=pill(value,{})
            button.setOnClickListener {
                feedback(button)
                val ic = currentInputConnection
                if (ic != null) {
                    val liveWord = PhormiKeyboardTextEngine.currentWord(ic)
                    if (liveWord.isNotBlank()) {
                        ic.beginBatchEdit()
                        try {
                            ic.finishComposingText()
                            ic.deleteSurroundingText(liveWord.length, 0)
                            ic.commitText(value, 1)
                            // The tapped word is already the user's choice. Insert the
                            // trailing space without running autocorrect over it again.
                            suppressAutoCorrectOnce = true
                            commitSpace()
                        } finally {
                            ic.endBatchEdit()
                        }
                    } else {
                        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
                        if (before.isNotEmpty() && !before.last().isWhitespace()) ic.commitText(" ", 1)
                        ic.commitText(value, 1)
                        suppressAutoCorrectOnce = true
                        commitSpace()
                    }
                }
                schedulePredictionRefresh()
            }
            button.setOnLongClickListener{
                val removed=PhormiKeyboardTextEngine.forgetPersonalizedSuggestion(this,value,previous,PhormiKeyboardTextEngine.localeFor(editorInfo))
                if(removed) {
                    android.widget.Toast.makeText(this,"Removed \"$value\" from learned suggestions",android.widget.Toast.LENGTH_SHORT).show()
                    schedulePredictionRefresh()
                } else {
                    android.widget.Toast.makeText(this,"Built-in suggestion — nothing learned to remove",android.widget.Toast.LENGTH_SHORT).show()
                }
                true
            }
            button.contentDescription="$value. Tap to insert. Long press to remove it from learned suggestions."
            row.addView(button,LinearLayout.LayoutParams(0,scaled(32),1f).apply{setMargins(dp(2),0,dp(2),0)})
        }
        if (row.childCount == 0) predictionPlaceholder(row)
        // Never collapse the strip: the letter keys must not move while typing.
        row.visibility = View.VISIBLE
    }
    private fun buildKeyboard(): View {
        val root = root()
        val clazz = (editorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT) and InputType.TYPE_MASK_CLASS
        val specialized = clazz in setOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)
        // Gboard order: (floating handle, added by root()) → toolbar → suggestions → keys. The
        // toolbar at the top edge is where a thumb expects the keyboard's controls; suggestions
        // sit right above the keys.
        toolbar(root)
        if (!specialized && page == KeyboardPage.LETTERS) predictionStrip(root)
        when {
            specialized -> buildFieldKeypad(root, clazz)
            page == KeyboardPage.LETTERS -> buildLetterPage(root)
            page == KeyboardPage.NUMBERS -> buildNumberPage(root)
            else -> buildSymbolPage(root)
        }
        return root
    }

    private fun buildLetterPage(root: LinearLayout) {
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        val rows = PhormiKeyboardLayouts.rows(locale.language)
        val body = PhormiGlideLayout(this).apply {
            enabledForEditor = { canGlide() && accentPopup?.isShowing != true }
            keyGeometry = {
                val origin = IntArray(2); getLocationOnScreen(origin)
                letterButtons.mapNotNull { (button, label) ->
                    val letter = label.singleOrNull() ?: return@mapNotNull null
                    val location = IntArray(2); button.getLocationOnScreen(location)
                    PhormiGlideLayout.Key(letter, location[0] - origin[0] + button.width / 2f,
                        location[1] - origin[1] + button.height / 2f, button.width.toFloat(), button.height.toFloat())
                }
            }
            onGlide = { trace, keys -> decodeGlide(trace, keys) }
        }
        if (PhormiKeyboardPreferences.floating(this)) {
            // Gboard's floating panel always carries a number row: digits are one tap away without
            // leaving the letter page. Same weighted height as the letter rows below.
            val digits = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; layoutDirection = View.LAYOUT_DIRECTION_LTR }
            "1234567890".forEach { digit ->
                val button = keyButton(digit.toString()) { commitTextToEditor(digit.toString()) }
                button.textSize = keyTextSize(digit.toString(), 10)
                digits.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(1), dp(2), dp(1), dp(2)) })
            }
            body.addView(digits, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        rows.forEachIndexed { index, chars ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                if (index == 1) {
                    val inset = dp(PhormiKeyboardMetrics.homeInsetDp(chars.length, PhormiKeyboardMetrics.keyWidthDp(keyboardContentWidthDp(), chars.length)).roundToInt())
                    setPadding(inset, 0, inset, 0)
                }
            }
            if (index == 2) row.addView(shiftKey(1.3f), LinearLayout.LayoutParams(0, -1, 1.3f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            chars.forEach { ch ->
                val base = ch.toString()
                val button = keyButton(base) { insertLetter(base) }
                button.textSize = keyTextSize(base, chars.length)
                letterButtons.add(button to base)
                val alternatives = PhormiKeyboardLayouts.alternatives(base, locale.language)
                if (alternatives.isNotEmpty()) button.setOnLongClickListener { showAccents(button, alternatives); true }
                row.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(1), dp(2), dp(1), dp(2)) })
            }
            if (index == 2) row.addView(keyButton("⌫") { deleteBackward(); refreshAfterTextKey() }.also {
                it.contentDescription = "Backspace"
                installRepeat(it) { deleteBackward(); refreshAfterTextKey() }
            }, LinearLayout.LayoutParams(0, -1, 1.3f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            body.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        addBottomRow(root, KeyboardPage.LETTERS)
        updateLetterLabels()
    }

    private fun insertLetter(base: String) {
        finishGlide(space = true)
        if (insertHangul(base)) return
        finishHangul()
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        commitTextToEditor(if (shift || capsLock || autoShift) base.uppercase(locale) else base)
        if (!capsLock) shift = false
        autoShift = PhormiKeyboardPreferences.autoCaps(this) && PhormiKeyboardTextEngine.autoCapitalize(currentInputConnection, editorInfo)
        refreshAfterTextKey()
    }
    private fun updateLetterLabels() {
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        letterButtons.forEach { (button, base) ->
            button.text = if (locale.language == "ko") {
                if (shift || capsLock) PhormiHangulComposer.shifted(base) else base
            } else if (shift || capsLock || autoShift) base.uppercase(locale) else base
            button.contentDescription = button.text
        }
    }
    private fun showAccents(anchor: View, alternatives: List<String>) {
        accentPopup?.dismiss()
        val grid = android.widget.GridLayout(this).apply { columnCount = 6; setPadding(dp(4), dp(4), dp(4), dp(4)); setBackgroundColor(themeBackground()) }
        alternatives.forEach { value -> grid.addView(pill(if (value.firstOrNull()?.let { Character.getType(it) == Character.NON_SPACING_MARK.toInt() } == true) "◌$value" else value) {
            insertLetter(value); accentPopup?.dismiss()
        }, android.widget.GridLayout.LayoutParams().apply { width = dp(44); height = dp(48) }) }
        accentPopup = android.widget.PopupWindow(grid, minOf(getMaxWidth(), dp(280)), -2, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(themeBackground())); isOutsideTouchable = true
            showAtLocation(anchor, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, scaled(54))
        }
    }

    private fun buildNumberPage(root: LinearLayout) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        responsiveRows(body, listOf("1234567890", "@#£_&-+()/", "*\"':;!?"))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        addBottomRow(root, KeyboardPage.NUMBERS)
    }

    private fun buildFieldKeypad(root: LinearLayout, clazz: Int) {
        val type = editorInfo?.inputType ?: 0
        val phone = clazz == InputType.TYPE_CLASS_PHONE
        val date = clazz == InputType.TYPE_CLASS_DATETIME
        val signed = type and InputType.TYPE_NUMBER_FLAG_SIGNED != 0
        val decimal = type and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"),
            listOf(if (phone) "*" else if (signed || date) "-" else "", "0", if (phone) "#" else if (date) "/" else if (decimal) java.text.DecimalFormatSymbols.getInstance().decimalSeparator.toString() else ""))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { tokens ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            tokens.forEach { token -> row.addView(keyButton(token) { commitTextToEditor(token) }.apply { isEnabled = token.isNotEmpty() },
                LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
            body.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (phone || date) actions.addView(keyButton(if (phone) "+" else ":") { commitTextToEditor(if (phone) "+" else ":") })
        actions.addView(keyButton("⌫") { deleteBackward() }.also { it.contentDescription = "Backspace"; installRepeat(it) { deleteBackward() } })
        // The same rule as the letter row, so a keypad is not a second place to get it wrong.
        // A phone or date field is never multi-line, so this is the action key alone - but it
        // asks instead of assuming, and would carry both if a field ever declared both.
        PhormiKeyboardEnterKeys.cluster(
            actionText = actionLabel(),
            canPerformAction = canPerformEditorAction(),
            multiLine = isMultiLineEditor(),
            letterPage = false
        ).keys.forEach { key ->
            actions.addView(keyButton(key.label, key.weight) {
                if (key.kind == PhormiKeyboardEnterKeys.KIND_NEWLINE) commitNewline() else sendEditorAction()
            }.apply {
                contentDescription =
                    if (key.kind == PhormiKeyboardEnterKeys.KIND_NEWLINE) PhormiKeyboardEnterKeys.NEWLINE_DESCRIPTION
                    else key.label
            })
        }
        root.addView(actions, LinearLayout.LayoutParams(-1, scaled(48)))
    }

    private fun buildSymbolPage(root:LinearLayout){
        val names = PhormiKeyboardLayouts.symbolCategories.keys.toList()
        val selected = if (symbolCategory in names) symbolCategory else names[0]
        // Category chips across the top, exactly like the emoji panel's, so every symbol set is
        // one tap away and the chosen one is visibly highlighted.
        val nav = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        names.forEach { name ->
            chips.addView(pill(name) { symbolCategory = name; setInputView(render()) }.apply {
                textSize = 12f
                if (name == selected) {
                    background = rounded(accent(), dp(13))
                    setTextColor(if (theme() == 0) Color.rgb(25, 38, 83) else themeText())
                }
            }, LinearLayout.LayoutParams(dp(86), scaled(36)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        nav.addView(chips)
        root.addView(nav, LinearLayout.LayoutParams(-1, scaled(36)))
        // Three weighted rows of ten keys plus the shared bottom row: the same layout budget as
        // the number page, so the symbols page fills the keyboard instead of scrolling under it.
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        PhormiKeyboardLayouts.symbolRows(PhormiKeyboardLayouts.symbolCategories.getValue(selected)).forEach { rowKeys ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            rowKeys.forEach { symbol ->
                val button = keyButton(symbol) { commitSymbol(symbol) }
                button.textSize = keyTextSize(symbol, rowKeys.size)
                symbolAlternatives(symbol).takeIf { it.isNotEmpty() }?.let { alternatives ->
                    button.setOnLongClickListener { showSymbolAlternatives(button, alternatives); true }
                }
                row.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(1), dp(2), dp(1), dp(2)) })
            }
            body.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        addBottomRow(root,KeyboardPage.SYMBOLS)
    }

    /** Long-press variants for the symbols people most often hunt for. */
    private fun symbolAlternatives(symbol: String): List<String> = PhormiKeyboardLayouts.symbolAlternatives(symbol)

    private fun showSymbolAlternatives(anchor: View, alternatives: List<String>) {
        accentPopup?.dismiss()
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 6; setPadding(dp(4), dp(4), dp(4), dp(4)); setBackgroundColor(themeBackground())
        }
        alternatives.forEach { value ->
            grid.addView(pill(value) { commitSymbol(value); accentPopup?.dismiss() },
                android.widget.GridLayout.LayoutParams().apply { width = dp(44); height = dp(48) })
        }
        accentPopup = android.widget.PopupWindow(grid, minOf(getMaxWidth(), dp(280)), -2, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(themeBackground())); isOutsideTouchable = true
            showAtLocation(anchor, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, scaled(54))
        }
    }

    private fun commitSymbol(symbol: String) {
        finishGlide(space = true)
        finishHangul()
        commitTextToEditor(symbol)
        refreshAfterTextKey()
    }

    private fun responsiveRows(root:LinearLayout,rows:List<String>){
        rows.forEach{chars->
            val row=LinearLayout(this).apply{
                orientation=LinearLayout.HORIZONTAL
                gravity=Gravity.CENTER
                weightSum=chars.length.toFloat()
                clipChildren=true
                clipToPadding=true
                minimumWidth=0
            }
            chars.forEach{ch->
                row.addView(keyButton(ch.toString()){
                    val out=if(shift||capsLock||autoShift)ch.uppercaseChar().toString()else ch.toString()
                    commitTextToEditor(out);if(shift&&!capsLock)shift=false;autoShift=false;refreshAfterTextKey()
                }.apply{
                    // Lettering follows the actual key box instead of a fixed sp value,
                    // so narrow/reduced-width keyboards do not overflow or look cramped.
                    textSize=keyTextSize(ch.toString(), chars.length)
                    minimumWidth=0
                },LinearLayout.LayoutParams(0,scaled(44),1f).apply{setMargins(dp(1),dp(2),dp(1),dp(2));width=0})
            }
            root.addView(row,LinearLayout.LayoutParams(-1,scaled(48)).apply{width=-1})
        }
    }
    private fun shiftKey(weight: Float): TextView = keyButton("⇧", weight) {
        toggleShift()
        // Update just this key. Rebuilding the IME for a shift tap can flicker and
        // briefly displace the suggestion strip and letter keys.
        updateShiftKeyAppearance()
    }.apply {
        shiftKeyView = this
        textSize = keyTextSize("⇧", 10)
        updateShiftKeyAppearance()
    }

    private fun updateShiftKeyAppearance() {
        val key = shiftKeyView ?: return
        val state = when {
            capsLock -> 2
            shift || autoShift -> 1
            else -> 0
        }
        updateLetterLabels()
        if (renderedShiftState == state) return
        renderedShiftState = state
        // Coral = one-letter capitalization; red = caps lock.
        key.background = keyBackground(when (state) {
            2 -> Color.rgb(192, 57, 43)
            1 -> Color.rgb(255, 150, 120)
            else -> themeKey()
        }, dp(9))
        key.setTextColor(when (state) {
            1 -> Color.rgb(25, 38, 83)
            0 -> themeText()
            else -> Color.WHITE
        })
        key.contentDescription = when (state) {
            2 -> "Caps lock — all letters uppercase"
            1 -> "Shift — next letter uppercase"
            else -> "Shift — off"
        }
    }

    private fun addBottomRow(root: LinearLayout, currentPage: KeyboardPage) {
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun add(label: String, weight: Float = 1f, action: () -> Unit): TextView {
            val button = keyButton(label, weight, action)
            bottom.addView(button, LinearLayout.LayoutParams(0, -1, weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            return button
        }
        if (currentPage == KeyboardPage.LETTERS) {
            // The letter page offers Numbers and Symbols side by side, exactly like the 123
            // section offers ABC and Symbols — no hidden gesture required to reach symbols.
            add("?123", 1.25f) { page = KeyboardPage.NUMBERS; setInputView(render()) }
            add("=\\<", 1.25f) { page = KeyboardPage.SYMBOLS; setInputView(render()) }.apply {
                contentDescription = "Symbols"
            }
        }
        else {
            add("ABC", 1.3f) { page = KeyboardPage.LETTERS; setInputView(render()) }
            add(if (currentPage == KeyboardPage.NUMBERS) "=\\<" else "123", 1.2f) {
                page = if (currentPage == KeyboardPage.NUMBERS) KeyboardPage.SYMBOLS else KeyboardPage.NUMBERS; setInputView(render())
            }
        }
        val variation = (editorInfo?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION
        val punctuation = when (variation) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "@"
            InputType.TYPE_TEXT_VARIATION_URI -> "/"
            else -> ","
        }
        add(punctuation) { commitTextToEditor(punctuation); refreshAfterTextKey() }
        // What the right-hand end of this row holds is the policy's answer, not the page's:
        // a multi-line field that declares an action needs the line break *and* the action, and
        // one key doing both jobs is how a message box came to have no way to start a paragraph.
        val cluster = PhormiKeyboardEnterKeys.cluster(
            actionText = actionLabel(),
            canPerformAction = canPerformEditorAction(),
            multiLine = isMultiLineEditor(),
            letterPage = currentPage == KeyboardPage.LETTERS
        )
        add("Space", cluster.spaceWeight) { commitSpace() }
        add(".") { commitTextToEditor("."); refreshAfterTextKey() }
        if (currentPage != KeyboardPage.LETTERS) add("⌫") { deleteBackward(); refreshAfterTextKey() }.also { installRepeat(it) { deleteBackward(); refreshAfterTextKey() } }
        cluster.keys.forEach { key ->
            val button = add(key.label, key.weight) {
                if (key.kind == PhormiKeyboardEnterKeys.KIND_NEWLINE) commitNewline() else sendEditorAction()
            }
            // Spoken as what it does: "↵" on its own is not a description, and the action key
            // already says its own name.
            button.contentDescription =
                if (key.kind == PhormiKeyboardEnterKeys.KIND_NEWLINE) PhormiKeyboardEnterKeys.NEWLINE_DESCRIPTION
                else key.label
        }
        root.addView(bottom, LinearLayout.LayoutParams(-1, scaled(48)))
    }
    /** Separate cursor workspace: editor commands work in any cooperating Android editor. */
    private fun buildCursor(): View {
        val root = root()
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun headerButton(label: String, description: String, action: () -> Unit) {
            header.addView(pill(label, action).apply { contentDescription = description },
                LinearLayout.LayoutParams(0, scaled(38), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        headerButton("← Keyboard", "Back to keyboard") {
            PhormiBrowserPointerBridge.hide(); cursorDragging = false
            panel = Panel.KEYBOARD; setInputView(render())
        }
        headerButton(if (!cursorPointerMode) "✓ Text" else "Text", "Text cursor controls") {
            PhormiBrowserPointerBridge.hide(); cursorDragging = false; cursorPointerMode = false
            setInputView(render())
        }
        headerButton(if (cursorPointerMode) "✓ Pointer" else "Pointer", "Page pointer controls") {
            cursorPointerMode = true; cursorSelecting = false; cursorByWord = false; cursorDragging = false
            if (!PhormiBrowserPointerBridge.show(editorInfo?.packageName)) {
                android.widget.Toast.makeText(this, "Page pointer is available on visible Phormi browser pages", android.widget.Toast.LENGTH_SHORT).show()
            }
            setInputView(render())
        }
        root.addView(header, LinearLayout.LayoutParams(-1, scaled(40)))
        if (cursorPointerMode) buildPagePointer(root) else buildTextCursor(root)
        return root
    }

    private fun cursorRow(root: LinearLayout, items: List<Triple<String, String, () -> Unit>>, repeat: Set<String> = emptySet()) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEach { (label, description, action) ->
            val key = pill(label, action).apply {
                contentDescription = description
                isSelected = when (description) {
                    "Toggle text selection" -> cursorSelecting
                    "Toggle word movement" -> cursorByWord
                    else -> false
                }
            }
            if (description in repeat) installRepeat(key, action)
            row.addView(key, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        }
        root.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun buildTextCursor(root: LinearLayout) {
        fun key(label: String, description: String, code: Int) = Triple(label, description, { cursorKey(code) })
        val repeat = setOf("Move left", "Move right", "Move up", "Move down", "Delete forward")
        cursorRow(root, listOf(
            key("Home", "Line start", KeyEvent.KEYCODE_MOVE_HOME), key("↑", "Move up", KeyEvent.KEYCODE_DPAD_UP),
            key("End", "Line end", KeyEvent.KEYCODE_MOVE_END)), repeat)
        cursorRow(root, listOf(
            key("←", "Move left", KeyEvent.KEYCODE_DPAD_LEFT), key("↓", "Move down", KeyEvent.KEYCODE_DPAD_DOWN),
            key("→", "Move right", KeyEvent.KEYCODE_DPAD_RIGHT),
            Triple(if (cursorByWord) "✓ Word" else "Word", "Toggle word movement", {
                cursorByWord = !cursorByWord; setInputView(render())
            })), repeat)
        cursorRow(root, listOf(
            Triple(if (cursorSelecting) "✓ Select" else "Select", "Toggle text selection", {
                cursorSelecting = !cursorSelecting; setInputView(render())
            }),
            Triple("All", "Select all", { cursorEdit(android.R.id.selectAll) }),
            Triple("Cut", "Cut", { cursorEdit(android.R.id.cut) }),
            Triple("Copy", "Copy", { cursorEdit(android.R.id.copy) }),
            Triple("Paste", "Paste", { cursorEdit(android.R.id.paste) })))
        cursorRow(root, listOf(
            Triple("Undo", "Undo", { cursorEdit(android.R.id.undo) }),
            Triple("Redo", "Redo", { cursorEdit(android.R.id.redo) }),
            key("Delete", "Delete forward", KeyEvent.KEYCODE_FORWARD_DEL)), repeat)
    }

    private fun cursorKey(code: Int) {
        finishGlide(); finishHangul()
        val ic = currentInputConnection ?: return
        var meta = 0
        if (cursorSelecting && code != KeyEvent.KEYCODE_FORWARD_DEL) meta = meta or KeyEvent.META_SHIFT_ON
        if (cursorByWord && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
                code == KeyEvent.KEYCODE_MOVE_HOME || code == KeyEvent.KEYCODE_MOVE_END)) meta = meta or KeyEvent.META_CTRL_ON
        val now = android.os.SystemClock.uptimeMillis()
        // Some Android editors keep their own modifier state rather than inspecting the
        // arrow's meta bits. Send real modifier transitions as a hardware keyboard would.
        fun send(action: Int, key: Int, state: Int) {
            ic.sendKeyEvent(KeyEvent(now, android.os.SystemClock.uptimeMillis(), action, key, 0, state))
        }
        if (meta and KeyEvent.META_SHIFT_ON != 0) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON)
        if (meta and KeyEvent.META_CTRL_ON != 0) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, meta)
        send(KeyEvent.ACTION_DOWN, code, meta)
        send(KeyEvent.ACTION_UP, code, meta)
        if (meta and KeyEvent.META_CTRL_ON != 0) send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, meta and KeyEvent.META_CTRL_ON.inv())
        if (meta and KeyEvent.META_SHIFT_ON != 0) send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
    }

    private fun cursorEdit(action: Int) {
        finishGlide(); finishHangul()
        if (currentInputConnection?.performContextMenuAction(action) != true)
            android.widget.Toast.makeText(this, "This editor did not accept that action", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun buildPagePointer(root: LinearLayout) {
        fun unavailable() = android.widget.Toast.makeText(this, "Open a visible Phormi browser page and activate the pointer", android.widget.Toast.LENGTH_SHORT).show()
        val pad = TextView(this).apply {
            text = "Slide to move • tap to click"
            textSize = 14f; gravity = Gravity.CENTER; setTextColor(themeText())
            background = keyBackground(themePill(), dp(14))
            contentDescription = "Page pointer trackpad. Slide to move, tap to click. Direction buttons are below."
            isClickable = true
            setOnClickListener { if (!PhormiBrowserPointerBridge.click(editorInfo?.packageName)) unavailable() }
        }
        var lastX = 0f; var lastY = 0f; var distance = 0f
        pad.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = event.x; lastY = event.y; distance = 0f; true }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount != 1) { distance = dp(100).toFloat(); true } else {
                        val dx = event.x - lastX; val dy = event.y - lastY
                        distance += abs(dx) + abs(dy); lastX = event.x; lastY = event.y
                        PhormiBrowserPointerBridge.move(editorInfo?.packageName, dx * 1.5f, dy * 1.5f)
                        true
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> { distance = dp(100).toFloat(); true }
                MotionEvent.ACTION_UP -> { if (!cursorDragging && distance < dp(8)) view.performClick(); true }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        root.addView(pad, LinearLayout.LayoutParams(-1, 0, 2f).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) })
        fun direction(label: String, desc: String, dx: Int, dy: Int) = Triple(label, desc, {
            if (!PhormiBrowserPointerBridge.move(editorInfo?.packageName, dx * density(), dy * density())) unavailable()
        })
        cursorRow(root, listOf(direction("←", "Pointer left", -24, 0), direction("↑", "Pointer up", 0, -24),
            direction("↓", "Pointer down", 0, 24), direction("→", "Pointer right", 24, 0)),
            setOf("Pointer left", "Pointer up", "Pointer down", "Pointer right"))
        cursorRow(root, listOf(
            Triple("Click", "Pointer click", { if (!PhormiBrowserPointerBridge.click(editorInfo?.packageName)) unavailable() }),
            Triple("Long", "Pointer long press", { if (!PhormiBrowserPointerBridge.longClick(editorInfo?.packageName)) unavailable() }),
            Triple(if (cursorDragging) "Drop" else "Drag", if (cursorDragging) "Drop pointer drag" else "Start pointer drag", {
                val next = !cursorDragging
                if (PhormiBrowserPointerBridge.drag(editorInfo?.packageName, next)) { cursorDragging = next; setInputView(render()) } else unavailable()
            })))
        cursorRow(root, listOf(
            Triple("Activate", "Activate page pointer", {
                cursorDragging = false
                if (PhormiBrowserPointerBridge.show(editorInfo?.packageName)) setInputView(render()) else unavailable()
            }),
            Triple("Scroll ↑", "Scroll page up", { if (!PhormiBrowserPointerBridge.scroll(editorInfo?.packageName, -dp(180).toFloat())) unavailable() }),
            Triple("Scroll ↓", "Scroll page down", { if (!PhormiBrowserPointerBridge.scroll(editorInfo?.packageName, dp(180).toFloat())) unavailable() })))
    }

    private fun buildEmoji(): View {
        val root = root()
        val nav = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val categories = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        PhormiKeyboardEmoji.categories.keys.forEachIndexed { index, icon ->
            val name = PhormiKeyboardEmoji.categoryNames.getOrElse(index) { "Emoji" }
            categories.addView(pill(icon) { emojiCategory = index; setInputView(render()) }.apply {
                contentDescription = "$name emoji"
                if (emojiCategory == index) {
                    background = rounded(accent(), dp(13))
                    setTextColor(if (theme() == 0) Color.rgb(25, 38, 83) else themeText())
                }
            }, LinearLayout.LayoutParams(dp(46), scaled(36)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        nav.addView(categories)
        root.addView(nav, LinearLayout.LayoutParams(-1, scaled(36)))
        root.addView(TextView(this).apply {
            text = PhormiKeyboardEmoji.categoryNames.getOrElse(emojiCategory) { "Emoji" }
            textSize = 12f; setTextColor(themeText()); setPadding(dp(10), 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(-1, scaled(24)))
        if (PhormiKeyboardTextEngine.allowsAiEmoji(editorInfo) && PhormiKeyboardPreferences.aiEmoji(this)) {
            root.addView(pill("✨ Contextual AI emoji · text only") { openAiEmojiFromContext() },
                LinearLayout.LayoutParams(-1, scaled(36)).apply { setMargins(dp(2), 0, dp(2), dp(2)) })
        }
        val scroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        PhormiKeyboardEmoji.forCategory(this, emojiCategory).chunked(8).forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            group.forEach { emoji ->
                row.addView(keyButton(emoji) {
                    commitTextToEditor(emoji)
                    if (!PhormiKeyboardTextEngine.isPrivateEditor(editorInfo)) PhormiKeyboardEmoji.recordRecent(this, emoji)
                }.apply { textSize = 22f; contentDescription = "Insert $emoji" },
                    LinearLayout.LayoutParams(0, scaled(44), 1f).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
            }
            repeat(8 - group.size) { row.addView(View(this), LinearLayout.LayoutParams(0, scaled(44), 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(-1, scaled(46)))
        }
        scroll.addView(grid)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        addEmojiModeNav(root)
        return root
    }
    private fun addEmojiModeNav(root:LinearLayout){val nav=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;weightSum=3f};fun addMode(label:String,target:KeyboardPage){nav.addView(pill(label){panel=Panel.KEYBOARD;page=target;setInputView(render())},LinearLayout.LayoutParams(0,scaled(40),1f).apply{setMargins(dp(2),dp(2),dp(2),dp(2))})};addMode("ABC",KeyboardPage.LETTERS);addMode("123",KeyboardPage.NUMBERS);addMode("Symbols",KeyboardPage.SYMBOLS);root.addView(nav,LinearLayout.LayoutParams(-1,scaled(44)))}
    private fun buildClipboard():View{
        val root=root()
        addBackHeader(root,"← Keyboard"){panel=Panel.KEYBOARD;setInputView(render())}
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(4),dp(8),dp(4))}
        list.addView(pill(if (confirmClearClipboard) "Cancel clearing history" else "Clear all clipboard history") {
            confirmClearClipboard = !confirmClearClipboard
            setInputView(render())
        }, LinearLayout.LayoutParams(-1, scaled(38)).apply { bottomMargin = dp(5) })
        if (confirmClearClipboard) {
            list.addView(TextView(this).apply {
                text = "Delete saved clipboard history? This cannot be undone. The system clipboard stays unchanged."
                textSize = 12f; setTextColor(themeText()); setPadding(dp(6), dp(4), dp(6), dp(4))
            })
            list.addView(pill("Delete all saved items") {
                PhormiKeyboardClipboardStore.clear(this)
                confirmClearClipboard = false
                setInputView(render())
            }, LinearLayout.LayoutParams(-1, scaled(38)))
        }
        val scroll=ScrollView(this)
        val items=PhormiKeyboardClipboardStore.list(this)
        if(items.isEmpty()) list.addView(TextView(this).apply{text="Your copied text, screenshots and images will appear here.";setTextColor(themeText());textSize=14f;setPadding(dp(12),dp(18),dp(12),dp(18))})
        items.forEach{item->
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val label=(if (item.pinned) "📌 " else "") + item.text.take(60).ifBlank{"Copied item"}
            val clip=pill(label){
                if (!item.uri.isNullOrBlank()) {
                    if (!commitContentToEditor(Uri.parse(item.uri))) android.widget.Toast.makeText(this,"This field could not receive the image",android.widget.Toast.LENGTH_SHORT).show()
                } else commitTextToEditor(item.text)
            }
            val delete=pill("Delete") { PhormiKeyboardClipboardStore.remove(this,item);setInputView(render()) }
            delete.contentDescription = "Delete clipboard item: $label"
            row.addView(clip,LinearLayout.LayoutParams(0,scaled(44),1f).apply{setMargins(0,dp(2),dp(3),dp(2))})
            row.addView(pill(if (item.pinned) "Unpin" else "Pin") { PhormiKeyboardClipboardStore.togglePinned(this,item);setInputView(render()) },LinearLayout.LayoutParams(dp(60),scaled(44)))
            row.addView(delete,LinearLayout.LayoutParams(dp(72),scaled(44)).apply{setMargins(dp(3),dp(2),0,dp(2))})
            list.addView(row)
        }
        scroll.addView(list)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        return root
    }
    private fun insertAiEmojiExpression() {
        if (!PhormiKeyboardTextEngine.allowsAiEmoji(editorInfo)) return
        val text = PhormiKeyboardTextEngine.contextBeforeCursor(currentInputConnection)
        if (text.isBlank()) { openAiEmojiFromContext(); return }
        val emoji = PhormiKeyboardAiContext.suggestions(text).first().emoji
        commitTextToEditor(emoji)
        PhormiKeyboardEmoji.recordRecent(this, emoji)
        refreshPredictionStrip()
    }

    private fun openAiEmojiFromContext(){
        aiEmojiContext=PhormiKeyboardTextEngine.contextBeforeCursor(currentInputConnection).trim()
        panel=Panel.AI_EMOJI
        setInputView(render())
    }

    private fun buildAiEmoji(): View {
        if (!PhormiKeyboardTextEngine.allowsAiEmoji(editorInfo)) {
            panel = Panel.EMOJI
            return buildEmoji()
        }
        val root = root()
        addBackHeader(root, "← Emoji") { panel = Panel.EMOJI; setInputView(render()) }
        val scroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
        }
        list.addView(TextView(this).apply {
            text = "Emoji for what you're saying"
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(themeText())
        })
        list.addView(TextView(this).apply {
            text = "On-device context suggestions. Tap to insert real Unicode emoji characters, not an image."
            textSize = 12f
            setTextColor(when (theme()) { 3 -> Color.DKGRAY; 0 -> Color.rgb(195,202,226); else -> Color.rgb(148, 163, 184) })
            setPadding(0, dp(4), 0, dp(8))
        })
        val context = aiEmojiContext.ifBlank { PhormiKeyboardTextEngine.contextBeforeCursor(currentInputConnection) }
        list.addView(TextView(this).apply {
            text = if (context.isBlank()) "Start typing for tailored emoji, or pick one below."
                else "Context: ${context.takeLast(120)}"
            textSize = 12f; setTextColor(themeText()); setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(themePill(), dp(10))
        }, LinearLayout.LayoutParams(-1, -2))
        list.addView(pill("↻  Update from current text") {
            aiEmojiContext = PhormiKeyboardTextEngine.contextBeforeCursor(currentInputConnection)
            setInputView(render())
        }, LinearLayout.LayoutParams(-1, scaled(38)).apply { topMargin = dp(6) })
        PhormiKeyboardAiContext.suggestions(context).forEach { mood ->
            list.addView(pill("${mood.emoji}   ${mood.label}") {
                commitTextToEditor(mood.emoji)
                PhormiKeyboardEmoji.recordRecent(this, mood.emoji)
                panel = Panel.KEYBOARD
                setInputView(render())
            }, LinearLayout.LayoutParams(-1, scaled(44)).apply { topMargin = dp(3) })
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }
    private fun buildMedia():View{val root=root();addBackHeader(root,"← Keyboard"){panel=Panel.KEYBOARD;setInputView(render())};val scroll=ScrollView(this);val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(8))};list.addView(pill("Import GIF / Image"){launchMedia("gif")},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Import Sticker"){launchMedia("sticker")},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Create AI Sticker (image)"){
            startActivity(Intent(this@PhormiKeyboardServiceV2, PhormiAiEmojiActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },LinearLayout.LayoutParams(-1,scaled(46)));list.addView(TextView(this).apply{text="Images/GIFs are inserted only when the focused field accepts the requested MIME type.";setTextColor(themeText());textSize=13f;setPadding(dp(8),dp(12),dp(8),dp(12))});scroll.addView(list);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));return root}
    /**
     * Sketch & signature pad: a paper sheet inside the keyboard. Draw with the finger, then
     * Insert (commits the PNG into image-accepting fields, saves to Pictures where the field
     * cannot receive images) or Share. Undo/Clear/Pen keep it usable one-handed.
     */
    private fun buildDraw(): View {
        val root = root()
        addBackHeader(root, "← Tools") { panel = Panel.TOOLS; setInputView(render()) }
        val sketch = PhormiKeyboardSketch(this).apply {
            penWidthPx = dp(3).toFloat()
            background = rounded(PhormiKeyboardSketch.COLOR_PAPER, 10)
        }
        root.addView(sketch, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(6), dp(2), dp(6), dp(2)) })
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun add(label: String, weight: Float = 1f, action: () -> Unit) {
            bar.addView(pill(label, action), LinearLayout.LayoutParams(0, scaled(40), weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        }
        add("Undo") { sketch.undo() }
        add("Clear") { sketch.clear() }
        add("Pen") {
            val pens = PhormiKeyboardSketch.PENS
            sketch.penColor = pens[(pens.indexOf(sketch.penColor) + 1) % pens.size]
        }
        add("Insert", 1.4f) { insertSketch(sketch) }
        add("Share") { shareSketch(sketch) }
        root.addView(bar, LinearLayout.LayoutParams(-1, scaled(44)))
        return root
    }

    /** The current sketch as a cached PNG, served through the app's FileProvider. */
    private fun sketchFile(sketch: PhormiKeyboardSketch): java.io.File? {
        val bitmap = sketch.export() ?: return null
        val file = java.io.File(cacheDir, "sketch-${System.currentTimeMillis()}.png")
        return runCatching {
            file.outputStream().use { stream -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream) }
            file
        }.getOrNull()
    }

    private fun sketchUri(file: java.io.File): Uri =
        androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)

    /** Insert into the field when it accepts images; otherwise keep it in Pictures and say so. */
    private fun insertSketch(sketch: PhormiKeyboardSketch) {
        val file = sketchFile(sketch) ?: run {
            android.widget.Toast.makeText(this, "Draw something first", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        if (commitContentToEditor(sketchUri(file))) {
            android.widget.Toast.makeText(this, "Sketch inserted", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (saveSketchToPictures(file))
            android.widget.Toast.makeText(this, "This field cannot receive images - saved to Pictures instead", android.widget.Toast.LENGTH_LONG).show()
        else
            android.widget.Toast.makeText(this, "This field cannot receive images - use Share to send the sketch", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun shareSketch(sketch: PhormiKeyboardSketch) {
        val file = sketchFile(sketch) ?: run {
            android.widget.Toast.makeText(this, "Draw something first", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, sketchUri(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun saveSketchToPictures(file: java.io.File): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES)
        }
        val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return runCatching {
            contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
    }

    private fun buildTools():View{val root=root();addBackHeader(root,"← Keyboard"){panel=Panel.KEYBOARD;setInputView(render())};val scroll=ScrollView(this);val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(8))};list.addView(pill("Contextual emoji"){openAiEmojiFromContext()},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Settings"){panel=Panel.SETTINGS;setInputView(render())},LinearLayout.LayoutParams(-1,scaled(46)));addResizeControls(list);list.addView(pill("GIFs & stickers"){panel=Panel.MEDIA;setInputView(render())},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Sketch & signature"){panel=Panel.DRAW;setInputView(render())},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Voice typing"){launchVoice()},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Select all"){currentInputConnection?.performContextMenuAction(android.R.id.selectAll)},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Copy"){currentInputConnection?.performContextMenuAction(android.R.id.copy)},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Paste"){currentInputConnection?.performContextMenuAction(android.R.id.paste)},LinearLayout.LayoutParams(-1,scaled(46)));list.addView(pill("Share text"){shareSelectedText()},LinearLayout.LayoutParams(-1,scaled(46)));scroll.addView(list);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));return root}
    private fun buildSettings():View{val root=root();addBackHeader(root,"← Tools"){panel=Panel.TOOLS;setInputView(render())};val scroll=ScrollView(this).apply{overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS};val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(6),dp(10),dp(8))};list.addView(TextView(this).apply{text="Keyboard size";textSize=15f;setTextColor(themeText());setPadding(0,dp(4),0,dp(2))});list.addView(TextView(this).apply{text="Float the keyboard from Tools. In floating mode, drag the handle strip above the toolbar to move it and a corner to reshape it; Dock returns it to the bottom edge and Hide collapses it. Everything else still types normally.";textSize=12f;setTextColor(when (theme()) { 3 -> Color.DKGRAY; 0 -> Color.rgb(195,202,226); else -> Color.rgb(148,163,184) });setPadding(0,0,0,dp(6))});list.addView(pill("Reset keyboard size"){PhormiKeyboardPreferences.resetSize(this@PhormiKeyboardServiceV2);applySizingPreferences()},LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(4),0,dp(8))});list.addView(pill("Height: " + when {
            PhormiKeyboardPreferences.heightScale(this) < 0.93f -> "Compact"
            PhormiKeyboardPreferences.heightScale(this) > 1.08f -> "Large"
            else -> "Comfortable"
        }) {
            val next = when {
                PhormiKeyboardPreferences.heightScale(this) < 0.93f -> 1.0f
                PhormiKeyboardPreferences.heightScale(this) > 1.08f -> 0.90f
                else -> 1.20f
            }
            PhormiKeyboardPreferences.setHeightScale(this@PhormiKeyboardServiceV2, next)
            applySizingPreferences()
        }, LinearLayout.LayoutParams(-1, scaled(36)).apply { setMargins(0, dp(3), 0, dp(3)) })
        list.addView(pill("Key lettering: " + when {
            PhormiKeyboardPreferences.keyTextScale(this) < 0.95f -> "Small"
            PhormiKeyboardPreferences.keyTextScale(this) > 1.05f -> "Large"
            else -> "Default"
        }) {
            val next = when {
                PhormiKeyboardPreferences.keyTextScale(this) < 0.95f -> 1.0f
                PhormiKeyboardPreferences.keyTextScale(this) > 1.05f -> 0.90f
                else -> 1.15f
            }
            PhormiKeyboardPreferences.setKeyTextScale(this@PhormiKeyboardServiceV2, next)
            setInputView(render())
        }, LinearLayout.LayoutParams(-1, scaled(36)).apply { setMargins(0, dp(3), 0, dp(3)) })
        fun toggle(title:String,enabled:Boolean,action:()->Unit){list.addView(pill(if(enabled)"✓ $title"else title,action),LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(3),0,dp(3))})};toggle("Offline glide (8 dictionary languages)",PhormiKeyboardPreferences.glide(this)){PhormiKeyboardPreferences.set(this,PhormiKeyboardPreferences.KEY_GLIDE,!PhormiKeyboardPreferences.glide(this));finishGlide();setInputView(render())};toggle("Suggestions",PhormiKeyboardPreferences.suggestions(this)){PhormiKeyboardPreferences.set(this@PhormiKeyboardServiceV2,PhormiKeyboardPreferences.KEY_SUGGESTIONS,!PhormiKeyboardPreferences.suggestions(this));setInputView(render())};toggle("Autocorrect",PhormiKeyboardPreferences.autocorrect(this)){PhormiKeyboardPreferences.set(this@PhormiKeyboardServiceV2,PhormiKeyboardPreferences.KEY_AUTOCORRECT,!PhormiKeyboardPreferences.autocorrect(this));setInputView(render())};toggle("Auto-capitalization",PhormiKeyboardPreferences.autoCaps(this)){PhormiKeyboardPreferences.set(this@PhormiKeyboardServiceV2,PhormiKeyboardPreferences.KEY_AUTO_CAPS,!PhormiKeyboardPreferences.autoCaps(this));setInputView(render())};toggle("Haptic feedback",PhormiKeyboardPreferences.haptic(this)){PhormiKeyboardPreferences.set(this@PhormiKeyboardServiceV2,PhormiKeyboardPreferences.KEY_HAPTIC,!PhormiKeyboardPreferences.haptic(this));setInputView(render())};toggle("Key sounds",PhormiKeyboardPreferences.sound(this)){PhormiKeyboardPreferences.set(this@PhormiKeyboardServiceV2,PhormiKeyboardPreferences.KEY_SOUND,!PhormiKeyboardPreferences.sound(this));setInputView(render())};list.addView(pill("Theme: ${themeLabel(theme())}"){
            PhormiKeyboardPreferences.setTheme(this@PhormiKeyboardServiceV2, (theme() + 1) % 8)
            setInputView(render())
        },LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(3),0,dp(3))})
        list.addView(pill(if(PhormiKeyboardPreferences.wallpaperUri(this).isNullOrBlank())"Add wallpaper"else"Change wallpaper"){
            startActivity(Intent(this@PhormiKeyboardServiceV2, PhormiKeyboardMediaActivity::class.java).apply{addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);putExtra(PhormiKeyboardMediaActivity.EXTRA_MODE,"wallpaper")})
        },LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(3),0,dp(3))})
        if (!PhormiKeyboardPreferences.wallpaperUri(this).isNullOrBlank()) list.addView(pill("Remove wallpaper"){PhormiKeyboardPreferences.setWallpaperUri(this@PhormiKeyboardServiceV2,null);setInputView(render())},LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(3),0,dp(3))})
        list.addView(pill(if(PhormiKeyboardPreferences.pollinationsKey(this).isBlank())"Set sticker generation key"else"Sticker generation key ✓"){startActivity(Intent(this,PhormiAiEmojiActivity::class.java).apply{addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);putExtra(PhormiAiEmojiActivity.EXTRA_CONFIG_ONLY,true)})},LinearLayout.LayoutParams(-1,scaled(36)).apply{setMargins(0,dp(3),0,dp(3))});scroll.addView(list);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));return root}
    private fun themeLabel(value: Int): String = listOf("Phormi","Graphite","Ocean","Light","Slate","Forest","Berry","Sand").getOrElse(value) { "Phormi" }
    private fun addBackHeader(root:LinearLayout,label:String,action:()->Unit){root.addView(pill(label,action),LinearLayout.LayoutParams(-1,scaled(36)))}
    /**
     * Everything that changes what the input view looks like, as one comparable string. When it
     * is unchanged between two shows the built tree is reused instead of being rebuilt.
     */
    private fun renderSignature(): String {
        val info = editorInfo
        val prefs = PhormiKeyboardPreferences
        val pending = getSharedPreferences(PREFS, MODE_PRIVATE).let { it.contains(KEY_PENDING_URI) || it.contains(KEY_PENDING_TEXT) }
        return buildString {
            append(panel.name).append('/').append(page.name).append('/')
            append(cursorPointerMode).append(cursorSelecting).append(cursorByWord).append(cursorDragging).append('/')
            append(if (prefs.floating(this@PhormiKeyboardServiceV2)) 'F' else 'D').append('/')
            append(prefs.theme(this@PhormiKeyboardServiceV2)).append('/')
            append(prefs.widthScale(this@PhormiKeyboardServiceV2)).append('x')
            append(prefs.heightScale(this@PhormiKeyboardServiceV2)).append('x')
            append(prefs.keyTextScale(this@PhormiKeyboardServiceV2)).append('/')
            append(info?.inputType ?: -1).append('/').append(info?.imeOptions ?: -1).append('/').append(info?.actionLabel).append('/')
            append(PhormiKeyboardTextEngine.localeFor(info).toLanguageTag()).append('/')
            append(prefs.glide(this@PhormiKeyboardServiceV2)).append(prefs.suggestions(this@PhormiKeyboardServiceV2))
                .append(prefs.autocorrect(this@PhormiKeyboardServiceV2)).append(prefs.aiEmoji(this@PhormiKeyboardServiceV2)).append('/')
            append(voiceActive).append(voiceStatus).append('/')
            append(pending).append(emojiCategory).append(symbolCategory).append(confirmClearClipboard).append(aiEmojiContext).append('/')
            append(prefs.wallpaperUri(this@PhormiKeyboardServiceV2).orEmpty())
        }
    }

    /**
     * Build the panel for the current state and wrap it in [PhormiKeyboardWindowRoot], which
     * pins the view's height to the IME window height so the weighted key rows fill it.
     *
     * Floating: the content lives in an elevated, rounded card inset by a transparent margin;
     * the card's drop shadow renders inside that margin and only the card is touchable.
     * The resize overlay on top of the card handles the corners; the handle strip moves it.
     */
    private fun render():View{
        if (panel != Panel.KEYBOARD || page != KeyboardPage.LETTERS) { finishGlide(); finishHangul() }
        shiftKeyView = null
        voiceStatusView = null
        letterButtons.clear()
        predictionRow = null
        renderedShiftState = -1
        floatingPanel = null
        floatingOverlay = null
        liveFloating = null
        val view=when(panel){
            Panel.CURSOR->buildCursor()
            Panel.EMOJI->buildEmoji()
            Panel.CLIPBOARD->buildClipboard()
            Panel.AI_EMOJI->buildAiEmoji()
            Panel.TOOLS->buildTools()
            Panel.MEDIA->buildMedia()
            Panel.SETTINGS->buildSettings()
            Panel.DRAW->buildDraw()
            Panel.KEYBOARD->buildKeyboard()
        }
        if (!PhormiKeyboardPreferences.floating(this)) {
            val strip = navigationInsetStrip()
            dockedStripView = strip
            (view as? LinearLayout)?.addView(strip, LinearLayout.LayoutParams(-1, dockedInsetForWindowPx()))
        } else dockedStripView = null
        val floating = PhormiKeyboardPreferences.floating(this)
        val finalView = PhormiKeyboardWindowRoot(this) { inputViewHeightPx() }.apply {
            clipChildren = false
            clipToPadding = false
            if (floating) {
                setBackgroundColor(Color.TRANSPARENT)
                val card = FrameLayout(this@PhormiKeyboardServiceV2).apply {
                    elevation = dp(6).toFloat()
                    background = GradientDrawable().apply {
                        // Translucent like Gboard's panel: the app shows through faintly, while the
                        // rounded outline plus the drop shadow keep the card's edges readable.
                        setColor(withAlpha(themeBackground(), 0xE6))
                        cornerRadius = dp(22).toFloat()
                    }
                    clipToOutline = true
                    addView(view, FrameLayout.LayoutParams(-1, -1))
                    addView(PhormiKeyboardResizeOverlay(
                        this@PhormiKeyboardServiceV2,
                        startRect = { if (floatingRect.size == 4 && floatingRect[2] > 0) floatingRect else intArrayOf(0, 0, dp(300), dp(280)) },
                        onLiveRect = { x, y, w, h -> applyFloatingRectLive(x, y, w, h) },
                        onCommit = { commitFloatingRect() },
                        edgeInset = { floatingMarginPx() }
                    ).also { floatingOverlay = it }, FrameLayout.LayoutParams(-1, -1))
                }
                floatingPanel = card
                val margin = floatingMarginPx()
                addView(card, FrameLayout.LayoutParams(-1, -1).apply { setMargins(margin, margin, margin, margin) })
            } else {
                addView(view, FrameLayout.LayoutParams(-1, -1))
            }
        }
        inputViewCache = finalView
        inputViewSignature = renderSignature()
        finalView.post { applyKeyboardWindowSize() }
        return finalView
    }
    private fun refreshAfterTextKey() {
        if (panel == Panel.KEYBOARD && page == KeyboardPage.LETTERS) {
            updateShiftKeyAppearance()
            schedulePredictionRefresh()
        }
    }
    private fun launchMedia(mode:String){startActivity(Intent(this,PhormiKeyboardMediaActivity::class.java).apply{addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);putExtra(PhormiKeyboardMediaActivity.EXTRA_MODE,mode)})}
    private fun launchVoice() {
        finishGlide(); finishHangul()
        if (currentInputConnection == null) {
            android.widget.Toast.makeText(this, "No text field is active", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo).toLanguageTag()
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            PhormiKeyboardVoiceActivity.requestPermissionFromKeyboard(this, locale)
            return
        }
        startIntegratedVoiceRecognition(locale)
    }

    private fun stopVoice(refresh: Boolean, message: String = "") {
        voiceActive = false
        val recognizer = speechRecognizer
        speechRecognizer = null
        recognizer?.cancel(); recognizer?.destroy()
        voiceStatus = message
        if (refresh && isInputViewShown) setInputView(render())
    }

    fun startIntegratedVoiceRecognition(localeTag: String) {
        val connection = currentInputConnection ?: return
        if (!isInputViewShown || PhormiKeyboardTextEngine.isPrivateEditor(editorInfo)) {
            android.widget.Toast.makeText(this, "Voice typing is unavailable in a private or password field", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { stopVoice(true, "Speech recognition is unavailable on this device"); return }
        stopVoice(false)
        val session = inputSession
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        voiceActive = true
        voiceStatus = "Starting microphone…"
        fun current() = voiceActive && speechRecognizer === recognizer && session == inputSession && isInputViewShown
        fun status(text: String) { if (current()) { voiceStatus = text; refreshAfterVoiceStatus() } }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) { status("Listening — tap Stop mic to cancel") }
            override fun onBeginningOfSpeech() { status("Listening…") }
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { status("Processing speech…") }
            override fun onPartialResults(partialResults: android.os.Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { status(it.take(100)) }
            }
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onError(error: Int) {
                if (!current()) return
                val message = when(error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap Mic to try again."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice connection failed. Try again when online."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                    else -> "Voice typing stopped. Tap Mic to retry."
                }
                stopVoice(true, message)
            }
            override fun onResults(results: android.os.Bundle?) {
                if (!current()) return
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { connection.commitText(it, 1) }
                stopVoice(true)
            }
        })
        setInputView(render())
        runCatching { recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }) }.onFailure { stopVoice(true, "Unable to start voice typing") }
    }
    private fun shareSelectedText(){val text=currentInputConnection?.getSelectedText(0)?.toString().orEmpty();if(text.isBlank()){android.widget.Toast.makeText(this,"Select text first",android.widget.Toast.LENGTH_SHORT).show();return};startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_TEXT,text)},"Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
    private fun showPendingInput() {
        if (isInputViewShown) setInputView(render())
    }
    private fun applyPendingInput() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("picked_at", 0L) > 10 * 60_000L) prefs.edit().clear().apply()
    }
    private fun insertPendingInput() {
        applyPendingInput()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val uri = prefs.getString(KEY_PENDING_URI, null)
        val text = prefs.getString(KEY_PENDING_TEXT, null)
        val success = if (uri != null) commitContentToEditor(Uri.parse(uri))
            else if (text != null) currentInputConnection?.commitText(text, 1) == true else false
        if (success) prefs.edit().clear().apply()
        else android.widget.Toast.makeText(this, "This field could not receive the picked item", android.widget.Toast.LENGTH_SHORT).show()
        setInputView(render())
    }
    private fun commitTextToEditor(text: String) {
        finishGlide(); finishHangul()
        val ic = currentInputConnection ?: return
        if (text in setOf(".", ",", "!", "?", ";", ":")) autoCorrectCurrentWord(ic)
        ic.commitText(text, 1)
        if (PhormiKeyboardPreferences.autoCaps(this) && text.any { it in charArrayOf('.', '!', '?', ':', ';', '\n') }) {
            autoShift = PhormiKeyboardTextEngine.autoCapitalize(ic, editorInfo)
        }
    }

    /**
     * Apply corrections on separators without a prompt. Runs in every text field the strip
     * predicts in — search boxes, address bars, visible passwords — and only stays off where
     * [PhormiKeyboardInputRules.predictionBlockerFor] says so (masked secrets, non-text fields).
     * Nothing here is written back to the learned store unless the field allows learning.
     */
    private fun autoCorrectCurrentWord(ic: InputConnection) {
        if (suppressAutoCorrectOnce) {
            suppressAutoCorrectOnce = false
            return
        }
        if (!PhormiKeyboardPreferences.autocorrect(this) ||
            !PhormiKeyboardTextEngine.shouldUsePredictions(editorInfo)) return
        val before = ic.getTextBeforeCursor(192, 0)?.toString().orEmpty()
        val current = PhormiKeyboardInputRules.currentWord(before)
        if (current.isBlank()) return
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        if (lastAutoCorrection?.original?.equals(current, true) == true) {
            PhormiKeyboardTextEngine.ignoreCorrection(this, current, locale, editorInfo)
            lastAutoCorrection = null
            return
        }
        val correction = PhormiKeyboardTextEngine.correctionFor(this, current, locale,
            previous = PhormiKeyboardTextEngine.previousWord(before, locale),
            atSentenceStart = PhormiKeyboardInputRules.startsSentence(before)) ?: return
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            ic.deleteSurroundingText(current.length, 0)
            ic.commitText(correction, 1)
        } finally {
            ic.endBatchEdit()
        }
        lastAutoCorrection = AutoCorrection(current, correction, System.currentTimeMillis())
    }

    private fun commitSpace() {
        finishGlide(); finishHangul()
        val ic = currentInputConnection ?: return
        autoCorrectCurrentWord(ic)
        val locale = PhormiKeyboardTextEngine.localeFor(editorInfo)
        val previous = PhormiKeyboardTextEngine.previousWord(ic, locale)
        val word = PhormiKeyboardTextEngine.currentWord(ic)
        if (word.isNotBlank()) PhormiKeyboardTextEngine.learn(this, word, editorInfo)
        ic.commitText(" ", 1)
        if (previous.isNotBlank() && word.isNotBlank())
            PhormiKeyboardTextEngine.learnPair(this, previous, word, editorInfo)
        if (PhormiKeyboardPreferences.autoCaps(this))
            autoShift = PhormiKeyboardTextEngine.autoCapitalize(ic, editorInfo)
        refreshAfterTextKey()
    }

    private fun deleteBackward() {
        val ic = currentInputConnection ?: return
        if (hangulKeys.isNotEmpty()) {
            hangulKeys = hangulKeys.dropLast(1)
            if (hangulKeys.isEmpty()) { ic.commitText("", 1); ic.finishComposingText() }
            else ic.setComposingText(PhormiHangulComposer.compose(hangulKeys), 1)
            return
        }
        val deletingGlide = glideComposing
        if (deletingGlide) ic.commitText("", 1)
        finishGlide()
        if (deletingGlide) return
        val selected = ic.getSelectedText(0)?.toString()
        if (!selected.isNullOrEmpty()) { ic.commitText("", 1); return }
        val correction = lastAutoCorrection
        if (correction != null && System.currentTimeMillis() - correction.time < 15_000L &&
            ic.getTextBeforeCursor(correction.corrected.length + 1, 0)?.toString()
                ?.endsWith(correction.corrected + " ") == true) {
            ic.beginBatchEdit()
            try {
                ic.deleteSurroundingText(correction.corrected.length + 1, 0)
                ic.commitText(correction.original, 1)
            } finally { ic.endBatchEdit() }
            // Like Gboard, one backspace only reverts. lastAutoCorrection stays, so the spelling is
            // respected permanently only if the user types it again (see autoCorrectCurrentWord).
        } else {
            val before = ic.getTextBeforeCursor(256, 0)?.toString().orEmpty()
            val platformLength = if (before.isEmpty()) 0 else android.icu.text.BreakIterator.getCharacterInstance().let {
                it.setText(before)
                before.length - it.preceding(before.length).coerceAtLeast(0)
            }
            val length = maxOf(platformLength, PhormiKeyboardInputRules.deletionLength(before))
            if (length > 0) ic.deleteSurroundingText(length, 0)
            else { ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)); ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)) }
        }
    }
    private fun toggleShift() {
        when {
            capsLock -> { capsLock = false; shift = false; autoShift = false }
            shift -> { capsLock = true; shift = false; autoShift = false }
            // Automatic sentence capitalization is a suggested one-letter shift, not
            // a deliberate first tap. Tapping it turns capitalization off, not lock on.
            autoShift -> autoShift = false
            else -> shift = true
        }
    }
    private fun editorAction(): Int {
        val info = editorInfo ?: return EditorInfo.IME_ACTION_NONE
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EditorInfo.IME_ACTION_NONE
        return info.imeOptions and EditorInfo.IME_MASK_ACTION
    }
    private fun actionLabel(): String = editorInfo?.actionLabel?.toString() ?: when(editorAction()) {
        EditorInfo.IME_ACTION_GO -> "Go"; EditorInfo.IME_ACTION_SEARCH -> "Search"
        EditorInfo.IME_ACTION_SEND -> "Send"; EditorInfo.IME_ACTION_NEXT -> "Next"
        EditorInfo.IME_ACTION_DONE -> "Done"; EditorInfo.IME_ACTION_PREVIOUS -> "Previous"
        else -> PhormiKeyboardEnterKeys.NEWLINE_LABEL
    }
    /**
     * Whether an action key would actually reach the app.
     *
     * Asked separately from [actionLabel] because a label can exist without a command behind
     * it: a field that sets `IME_FLAG_NO_ENTER_ACTION` is telling the keyboard that Enter means
     * a line break, not the action, and drawing `Send` there would be a button that lies.
     */
    private fun canPerformEditorAction(): Boolean {
        val info = editorInfo ?: return false
        val noEnterAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (info.actionLabel != null && !noEnterAction) return true
        val action = editorAction()
        return action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
    }

    /** Whether the field can hold a line break at all: a single-line field strips it. */
    private fun isMultiLineEditor(): Boolean =
        ((editorInfo?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

    /**
     * A line break, and never the editor action - that is the other key's job.
     *
     * This is the paragraph key the bottom row had no room for while one key was doing both
     * jobs: in a multi-line field that declared `Send`, the only key on the keyboard sent the
     * message, so a second paragraph had to be written somewhere else and pasted in.
     */
    private fun commitNewline() {
        finishGlide(); finishHangul()
        val ic = currentInputConnection ?: return
        autoCorrectCurrentWord(ic)
        ic.commitText("\n", 1)
        refreshAfterTextKey()
    }

    /**
     * The command key: performs the field's action, or sends Enter when it declared none.
     *
     * It never commits a line break. That used to be its fallback, which is what made the two
     * jobs mutually exclusive - one key had to pick, and a multi-line field that also declared
     * `Send` picked `Send`, leaving no way to start a paragraph. The line break is
     * [commitNewline]'s, on its own key, and [PhormiKeyboardEnterKeys.cluster] decides when each
     * of them is on the row.
     */
    private fun sendEditorAction() {
        finishGlide(); finishHangul()
        val ic = currentInputConnection ?: return
        autoCorrectCurrentWord(ic)
        val info = editorInfo
        if (info?.actionLabel != null && info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
            ic.performEditorAction(info.actionId); return
        }
        val action = editorAction()
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            // No action to perform: Enter still reaches the app, as a hardware keyboard's would.
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }
    private fun installRepeat(view:View,action:()->Unit){view.setOnTouchListener{_,event->when(event.actionMasked){MotionEvent.ACTION_DOWN->{stopRepeat();feedback(view);action();repeatRunnable=object:Runnable{override fun run(){action();repeatHandler.postDelayed(this,55)}};repeatHandler.postDelayed(repeatRunnable!!,320);true};MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{stopRepeat();true};else->true}}}
    private fun stopRepeat(){repeatRunnable?.let{repeatHandler.removeCallbacks(it)};repeatRunnable=null}
    private fun commitContentToEditor(uri:Uri):Boolean{finishGlide();finishHangul();if(Build.VERSION.SDK_INT<25)return false;val ic=currentInputConnection?:return false;val info=editorInfo?:return false;val mimeTypes=info.contentMimeTypes?:emptyArray();if(mimeTypes.isEmpty()){android.widget.Toast.makeText(this,"This field does not accept images",android.widget.Toast.LENGTH_SHORT).show();return false};val wanted=contentResolver.getType(uri).orEmpty();val accepted=wanted.isNotBlank()&&mimeTypes.any{it==wanted||(it.endsWith("/*")&&wanted.startsWith(it.removeSuffix("*")))};if(!accepted){android.widget.Toast.makeText(this,"This field does not accept that media type",android.widget.Toast.LENGTH_SHORT).show();return false};return runCatching{val description=android.content.ClipDescription("Phormi media",arrayOf(wanted));val contentInfo=InputContentInfo(uri,description,null);ic.commitContent(contentInfo,InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,null)}.getOrDefault(false)}
}
