# Keyboard: why it looked wrong, why it was slow to show, and the floating mode rework

Date: 2026-11-29 · Baseline: `9d54819` · Scope: `PhormiKeyboardServiceV2` and the pure geometry it uses

Evidence comes from the three screenshots supplied with the report (Phormi floating over Telegram, the Gboard floating reference, Phormi docked under the app-drawer search field) and from the Android framework sources (`InputMethodService.java`, `ViewRootImpl.java`, `InsetsSource.java`, `WindowState.java` on `aosp-mirror/platform_frameworks_base`). No device or Gradle was available in this workspace, so the changes were type-checked with an offline Kotlin compiler against `android-36`, the pure geometry was executed on the JVM, and the repository audits were run; on-device behaviour still needs a pass on a phone.

## 1. Why the docked keyboard looked like that

**Symptom (screenshot 3):** the key rows are squeezed into the top of a navy block and an empty band sits under them; the rows have uneven heights and the whole thing reads as a stretched card rather than a keyboard.

**Root cause.** Two framework facts combine:

- `InputMethodService.setInputView()` always installs the view with `FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)` (`InputMethodService.java` ≈ L2577–2581), ignoring the layout params a view carries.
- The service sizes the IME window itself (`window.setLayout(width, height)`) and builds the key rows as `0dp + weight` inside a vertical `LinearLayout`.

A `WRAP_CONTENT` measure hands the `LinearLayout` an *unspecified* height, so the weighted rows collapse to the natural height of a text label (plus padding) and the parent is only as tall as that. The window, however, stays at the explicitly requested height, so the gap between the collapsed content and the window bottom is painted by the window background: the empty navy band.

**Fix.** `PhormiKeyboardWindowRoot` (new) is the root of the input view. It measures itself with `EXACTLY(window content height)` on every measure (the height is read lazily through a lambda so inset and scale changes apply without a rebuild), so the weighted rows receive the real space and the view and the window always agree. `windowTarget()` is the single place that computes the window height (docked: `Metrics.windowHeightDp` + navigation-zone inset; floating: panel + shadow margin).

## 2. Why the keyboard was slow to pop up

**Root causes, in order of cost:**

1. **Three full rebuilds on every first show.** `onCreateInputView()` built the view, `onStartInputView()` immediately replaced it (`setInputView(render())`), and the window-insets listener (which fires on the first layout, when the real navigation-bar inset arrives) posted a *third* `render()`. Each build created ~70 Material `Button`s (background `StateListDrawable`, state-list animator, min touch target enforcement) plus the toolbar, strips and overlays.
2. **Editor round-trips on the show path.** `refreshPredictionStrip()` ran synchronously while the view was being built and called `getTextBeforeCursor()` on the app's `InputConnection` — a synchronous cross-process call. A busy app (Telegram, Chrome) can hold the show for its whole main-thread backlog.
3. **Cold data on the first keystroke.** The lexicon (20,000-word list for English) and the learned-word/bigram/correction JSON tables were read and decoded on the typing thread the first time they were needed, because the IME shares the app process but nothing had touched them yet.
4. **Voice dictation re-rendered the whole keyboard** on every partial result (several per second).

**Fixes:**

- `renderSignature()` summarises everything that shapes the view (panel/page, floating, theme, width/height/text scales, input type, IME options/action label, locale, glide/suggestions/autocorrect/AI-emoji flags, voice state, pending clipboard input, emoji category…). `ensureInputView()` rebuilds only when the signature changed. The view is now built in `onStartInput()` — which has the real `EditorInfo` and always precedes the show — so a normal show (`onStartInputView`) does no view construction at all; it only relabels shift state and applies the window size.
- The insets listener no longer rebuilds; the pinned root height and the weighted rows pick the corrected inset up on the next layout (`requestLayout()`), and the window is re-sized through `applyKeyboardWindowSize()`, which is a no-op when the target has not changed (`WindowTarget` equality).
- Keys are plain `TextView`s (`KeyLabel`, accessibility class name `android.widget.Button` so TalkBack still announces them as buttons) with a `RippleDrawable` masked to the rounded key box — cheaper to build and gives Gboard-like press feedback.
- The suggestion strip is built as a placeholder (no editor access) and refreshed through a posted runnable after the first frame.
- Warm-ups run on worker threads at process start (`PhormiRepairApplication.onCreate` → `PhormiKeyboardPreferences.warm`, `PhormiKeyboardDictionary.warm`, `PhormiKeyboardTextEngine.warm`; the ghost WebView process is skipped) and again per new language in `onStartInput`. `PhormiKeyboardTextEngine` now keeps raw-JSON→parsed caches (`ParsedCache`, synchronized) so a learned-word table is decoded once, not on every keystroke.
- Voice status is a single `TextView` under the toolbar updated in place (`refreshAfterVoiceStatus()`).

## 3. Floating mode

**Symptoms (screenshot 1):** an opaque navy slab with a bright 1.5dp outline and corner dots always visible, a grab bar painted over the suggestion text, a 350dp-tall panel for a 320dp-wide card (pill-shaped keys), and no number row.

**What Gboard does (screenshot 2 + teardowns):** a translucent light panel with ~22dp corners and a soft shadow; a slim toolbar; a suggestion strip; a number row above three letter rows; nothing drawn until a drag starts, then a thin outline and corner handles; a bottom drag handle to move, re-docks at the bottom edge; `Dock`/hide controls on the panel itself.

**Fixes:**

- The IME window is the card plus a transparent 10dp margin (`PhormiKeyboardGeometry.floating()`), with a transparent window background. Inside, the content lives in an elevated card (`elevation` 6dp, `cornerRadius` 22dp, surface at 90% opacity, `clipToOutline`), so the shadow renders inside the margin and the app shows through faintly. `onComputeInsets` reports `TOUCHABLE_INSETS_REGION` with the card's window-relative rect (`card.getLocationInWindow()`), so touches in the margin and around the card go to the app.
- Height follows width, not the docked base: `Metrics.floatingHeightDp()` = chrome strips + `FLOATING_ROWS` (4) rows at `FLOATING_KEY_ASPECT` (1.3) × the key width implied by the width scale, scaled by the height preset. At 411dp wide and the default 0.78 width scale that is a 306×289dp card with ~35dp keys, versus 320×350dp before.
- Floating mode always has a number row (`1234567890`) as a fourth weighted row above the letters.
- Order inside the card: move-handle strip (a 56×5dp grip, inert strip) → toolbar → suggestions → keys, on every panel. The toolbar is an evenly weighted pill row; floating adds `Dock` and `Hide`, pills tighten their type so labels do not ellipsize.
- `PhormiKeyboardResizeOverlay` draws nothing at rest; during a move/resize it draws a thin accent outline and four small dots. Only four 14dp corner zones are intercepted for resize; everything else falls through to the keys. Moving uses the handle strip. Every change is applied live to the window (`applyFloatingRectLive` → `Geometry.windowForPanel`) without rebuilding, and persisted once on release (`commitFloatingRect` → width scale, height preset and offsets through `Geometry.offsetsFor`, the exact inverse of the placement mapping, so a released card reappears where it was left).
- Switching to floating starts at a 0.78 width scale and the bottom-centre position (`setFloatingMode`).

**Known limitation, verified in the framework sources.** On Android 11 and later the IME inset delivered to the app is the intersection of the IME *window frame* with the app frame (`InsetsSource.calculateInsets` → `Insets.of(0, 0, 0, intersection.height())`). Because the floating window sits where the card is, an `adjustResize` app gives up the strip from the card's top edge to the bottom of the screen — the same as the previous implementation, and much less than a docked keyboard, but not the zero-inset behaviour of a Gboard panel in a separate window. The margin around the card and everything beside it still pass touches through to the app.

## 4. Other Android IME issues checked against the web

- Repeated `setInputView()` on every show (kudkeys#22, LatinIME practice) — fixed by the signature cache.
- `getTextBeforeCursor()`/database I/O on the main thread while showing (StackOverflow 33998573) — removed from the show path.
- Floating IMEs via a transparent full-size window with a touchable region (Dianne Hackborn, StackOverflow 36137987; LatinIME/HackersKeyboard insets recipes) — implemented with `TOUCHABLE_INSETS_REGION`.
- `setWindowAnimations(0)` plus `decorView.animate().cancel()` at show time to avoid the miniature-copy flash on dismiss — kept.
- `window.setSoftInputMode()` from an IME is meaningless (the soft-input mode belongs to the app's window) — not used.

## 5. Verification

- `PhormiKeyboard*.kt`, `PhormiGlide*.kt`, `PhormiHangul*.kt`, `PhormiUiColors.kt` type-check with K2 (Kotlin 2.1 language level) against `android-36`'s `android.jar` (offline toolchain; no Gradle available here).
- New JVM tests: `PhormiKeyboardGeometryTest` (default placement, edge clamping, `floating`↔`offsetsFor` round trip within 0.01, drag clamping, oversized-card clamping, width-scale mapping) and an added `PhormiKeyboardMetricsTest` case (floating height shorter than the docked base, monotonic in width/height scale, key aspect, `floatingHeightScaleFor` round trip, docked/floating chrome difference). The same assertions were executed against the real sources on a JVM and pass.
- `tools/audit_*.py` all PASS; the Chrome instrumentation smoke test keeps its API surface (`activeInstance()`, `applySizingPreferences()`, `window.attributes.height`, `By.desc("Backspace")`, `By.text("Done")`, `setHeightScale`).

## 6. Still worth a device pass

- Translucency of the card over bright and dark apps (surface alpha 0xE6) and shadow visibility with the transparent IME window.
- Corner resize zones (14dp) versus tapping "?123"/"Enter" at the very corner.
- The first-show latency after a cold process start, with and without a wallpaper configured.
