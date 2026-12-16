# Browser chrome, refresh, rotation and keyboard sizing

## One 48dp top row, ordered like Chrome

Phone, bottom bar off (the default):

```
‹   ›   [ 🔒  address / search ]   ↻   (2)   ⋮
Back Fwd                          Refresh Tabs Menu
```

Widths at 360dp: back 40 + forward 40 + refresh 36 + tabs 40 + menu 48 = 204dp of
controls, leaving 156dp for the omnibox (176dp at 380dp, 207dp at 411dp).

- **Back · Forward · address · Refresh · Menu** — the order people already know from Chrome.
- **Refresh is permanent.** It reads `×` (Stop) while the page loads and `↻` (reload)
  when it is idle. On a blank tab it renders as empty chrome and does nothing, so a
  refresh can never turn into a stray navigation.
- **Tabs (2)** is the tab-count circle. It opens the tab overview, where tabs are
  listed, searched, grouped and closed. **⋮** opens the menu, which starts with
  **New tab · Close current tab · Tab overview · Tab groups**, then THIS PAGE with
  **Back · Forward · Refresh · Find · Share · Desktop site · Home** — the controls
  Chrome keeps one tap from the tab strip. The menu is reachable from any page, so
  no function depends on a tab-strip that a phone does not show.
- **Home** is a menu row (Chrome keeps it in the overflow on phones), so no inline button
  steals address width. Every tab/page action is listed at the top of the menu.
- Wide screens (≥ 900dp) additionally show the tab strip, AI and active downloads inline.
- A visible **↻** never appears/disappears with screen width any more; that was the
  "refresh button appears and disappears" complaint.

### Bottom bar on (opt-in)

Top row keeps the address, Refresh, Tabs and Menu. The bottom bar owns **Back and
Forward only** plus AI and Downloads. No control is duplicated and the page keeps its
height.

## Refresh and the scroll problem

- The browser no longer wraps the WebView in a `SwipeRefreshLayout` by default. An
  up/down scroll (including scrolling back to the top of a long page) can only move
  the page — it cannot reload it.
- **Pull-to-refresh** is opt-in: Browser settings → Controls. When enabled, the layout
  is created on demand with a long pull distance and a child-scroll guard, so a pull
  only refreshes at the very top of a page.
- **Two-finger hold to refresh** is always available and needs no setting: put two
  fingers on the page and hold them still for about a second. It never competes with
  scrolling (the page is not dragged), never competes with pinch-zoom (any real
  movement over 12dp cancels it), and fires once per hold. `PhormiHoldToRefresh`
  owns the timing so a MOVE-less still hold still fires via a scheduled tick.

## Address field, cleared tabs and blank pages

- `PhormiBrowserChrome.addressText()` is the single source for what the omnibox shows:
  the search query while a local search is displayed, otherwise the tab's real URL,
  otherwise nothing.
- Going Home, closing the last tab, or clearing a tab resets the address field *and*
  the tab chip. The stale `https://youtube.com` left in the field after a page was
  cleared is gone.
- A tab that has not committed yet keeps the address the user asked for
  (`PhormiTabOverview.navigationUrl`), so it never falls back to an old site.
- Tab chips show the page title, or the host while the title is still pending.

## Rotation and fullscreen video

Nothing in Phormi is locked to portrait. Every screen either declares `fullUser` — it
follows the phone's own rotation setting — or declares nothing at all and follows the
system's choice. Android WebView does not reliably support a page's Screen Orientation
`lock()` request, so a page asking for landscape is not guaranteed to be obeyed. There is no
rotate button and no force-rotate option for ordinary browsing: rotation is the device's decision, and the
app's job is only to survive it without losing what the user was doing.

**The browser.** `MainActivity` declares its configuration changes, so turning the phone
re-lays-out the screen instead of rebuilding it. On rotation it:

- **reflows** each page (`PhormiDesktopMode.reflowScript()`): a resize event, no reload,
  so form values, scroll state and video playback survive;
- **re-takes the split ratio** (`applySplitRatio()`). The two panes are sized in absolute
  pixels measured from their container, so a rotation that shrinks the container —
  portrait to landscape is the common case — would otherwise leave the top pane taller
  than the space remaining and push the bottom pane off the screen;
- **rebuilds the start page's quick-access grid** (`loadQuickAccessRows()`), whose row
  length comes from `PhormiBrowserChrome.quickAccessColumns()` and the screen width in
  pixels. Left alone it keeps the old orientation's chunking: eight tiles across a
  portrait phone, six across a landscape tablet that has room for more;
- **dismisses the menu popup**, which was measured and anchored for the old orientation.
  One tap on ⋮ brings it back in the right place.

Fullscreen in normal browser tabs follows the phone's auto-rotate setting and normal device
orientation policy (`user`) by default, instead of explicitly enabling every orientation. Under Browser settings → Controls, **Allow sensor rotation in fullscreen** is an
opt-in: it switches fullscreen content to `fullSensor`, allowing four orientations even if
Android's rotation lock is on. The setting applies to all fullscreen website content, not
only video; it does not force landscape and takes effect on the next fullscreen entry.
The device may still allow upside-down rotation when auto-rotate is on; this setting is not
an orientation lock. Device and multi-window restrictions apply. Leaving fullscreen always returns to `fullUser`. Ghost fullscreen follows
the phone's setting and the separate media viewer retains its own sensor behavior.

**Screens that hold something the user is doing** declare the same changes and re-layout
instead of being destroyed: the tab overview (a rebuild used to empty the
multi-selection and the search text), the media player (a rebuild restarted playback
from zero and dropped picture-in-picture), the disposable mailbox (a rebuild refetched
the inbox), the Ghost browser (a rebuild reloaded the private page), and the archive and
code viewers. Their `onConfigurationChanged` re-renders what the new width changes —
the overview's column count and carousel card width, the player's surface — and leaves
the rest of the state alone.

**Screens that are cheap to rebuild deliberately still are.** Settings, lists and
history/bookmark/download screens re-read from preferences or storage in `onCreate`,
hold nothing unsaved, and have no landscape-specific layout to lose, so a rebuild costs
the user nothing and keeps their code honest about where state lives.

**The document viewer is the one screen that re-renders on purpose.** Its pages are
bitmaps the width of the screen, so a landscape page must be rendered at landscape
width — keeping the old bitmaps would stretch them. It is recreated like the settings
screens, but stores the reading position as a *fraction of the document height*
(`PhormiPdfViewerActivity.KEY_READING_POSITION`) and scrolls back to it, because the old
pixel offset means nothing at the new width and dropping the reader back on page one is
what made rotation feel broken.

**The menu sheet must not ask for an orientation.** `MenuActivity` is translucent
(`Theme.Phormi.Translucent` sets `windowIsTranslucent`), and on API 26 — this app's
`minSdk` — a translucent activity that requests an orientation throws
`Only fullscreen opaque activities can request orientation`. It declared `fullUser`, so
opening the menu and turning the phone either crashed the sheet or pinned the browser
underneath it in the old orientation. A translucent window inherits its orientation from
what is behind it, which is exactly right for a sheet over the browser.

`tools/audit_chrome_keyboard.py` guards all of this: no activity may declare a portrait
orientation, no translucent or floating theme may declare an orientation, every screen
that overrides `onConfigurationChanged` must declare the changes in the manifest (or the
override is dead code), the seven content screens must keep them, and rotation must
re-take the split ratio and the quick-access grid.

## Tab memory (blank-tab regression)

- `PhormiTabMemoryPolicy` only discards pages that are **outside a 10-minute grace
  window** and not protected (active, split, AI, device access, private, search, media,
  unsaved edits). A tab used recently keeps its page instead of coming back empty.
- Every reuse restores scroll position and the saved navigation snapshot.

## Keyboard sizing

- Base height adapts to landscape, phone and tablet sizes; presets Compact / Comfortable / Large.
- Key lettering follows the actual key box, so narrow keyboards shrink text rather than overflow.
- **Docked keyboards are flush with the bottom edge.** The IME window extends behind
  the system navigation zone and the root padding keeps the lowest row clear of the
  gesture pill. Gesture navigation reports a zero `navigation_bar_height`, so the
  inset falls back to a real 24dp estimate instead of 0 — the "keyboard floats above
  a gap" bug.
- Floating keyboard stays a free Gboard-style panel that never resizes the app.

### The bottom-right of the keyboard: a line break and an action are two keys

One key used to do both jobs. It showed the action the field declared — `Send`, `Go`,
`Search`, `Done` — and performed it, and it committed a line break *only* when there was no
action to perform. So the one field that needs both, a multi-line message box that also
declares `Send`, had no paragraph key: the only key on the bottom-right sent the message,
and a second paragraph had to be written somewhere else and pasted in.

`PhormiKeyboardEnterKeys.cluster(actionText, canPerformAction, multiLine, letterPage)` is
the whole rule now, and both layouts that show it — the letter page's bottom row and the
phone/date keypad — ask it instead of guessing:

| The field | The keys on the row |
| --- | --- |
| multi-line **and** an action it can perform | `↵` *and* `Send` — the case that used to be impossible |
| an action, single-line | the action key alone: a line break here commits a character the field strips |
| multi-line, no action | `↵` alone, committing `"\n"` |
| neither | `↵` sending `KEYCODE_ENTER`, as a hardware keyboard's Enter would |

An action counts as performable only when tapping it would actually reach the app, so a
field that sets `IME_FLAG_NO_ENTER_ACTION` is never shown a `Send` button that sends
nothing. The two keys are also two behaviours in the service: `commitNewline()` commits
text and never performs an action, `sendEditorAction()` performs the action and never
commits text — its old line-break fallback is what made the two jobs mutually exclusive.

**Why they never appeared together.** Two reasons, and the second is the platform's.
`sendEditorAction()` committed a line break only in the branch it reached when there was no
action to perform, so one key could not do both. And `TextView` adds
`IME_FLAG_NO_ENTER_ACTION` to the `EditorInfo` of *every* multi-line field, which is Android
telling a keyboard that Enter breaks a line there and the declared action is not the
keyboard's to perform — so for an ordinary multi-line box the keyboard correctly showed `↵`
and there was nothing to put beside it. The fields that declare an action *without* that flag
— Compose's `imeAction = Send` on a multi-line field, a page's `<textarea
enterkeyhint="send">` — were the ones left with a single key doing two jobs, and they now get
both. The keyboard still honours the flag: a field that says Enter is not its action is never
shown a button that would send nothing. The debug fixture used by the device test clears the
flag for its multi-line field so that it can be such a composer at all.

**The width comes out of the space bar.** The row's other keys are how the user changes
page, punctuates and deletes, so they keep the sizes the hand already knows; the space key
— the widest thing in the row by a factor of three — gives up 0.5 weight on the letter page
(3.2 → 2.7) and 0.8 on the pages that also carry `⌫` (4.0 → 3.2). The letter page's bottom
row therefore totals 9.7 weight units instead of 9.1, every key on it loses about 6% of its
width, and the line break key keeps a letter's weight of 1.0, so it measures as wide as the
letter keys in the rows above: `PhormiKeyboardEnterKeysTest` pins both the budget and the
floor as literals, and the device test measures the key against the `q` key.

**One list names the function keys.** Key styling (`PhormiKeyboardServiceV2.keyButton`) and
key lettering (`PhormiKeyboardMetrics.keyTextSp`) each kept their own list of special
labels, and the two had drifted: the keyboard named `=\<`, `123` and `Previous` and the
lettering rule did not — latent, because a three-character label is lettered the same in
either branch — and **neither list named `↵`**, which was not latent at all: the line break
key was drawn as a letter key and lettered larger than the backspace key beside it. Both now
read `PhormiKeyboardEnterKeys.isFunctionKey`, which matches word labels in any case, because
an app writes `actionLabel` and may hand the keyboard `send`.

Three keys change appearance as a result, each to match what it is: `↵` (a letter key at
19.7sp before, now the pill-shaped function key its neighbour `⌫` already was, at the same
14sp), the `123` page key on the symbols page (named by neither list, so it was drawn as a
letter key while the `ABC` and `?123` keys beside it were pills), and a `Previous` action key.
Lettering is unchanged for the last two: a three-or-more-character label lands in the same
branch whichever list it is in, which is why that half of the drift went unnoticed.

## Validation

```bash
python3 tools/audit_chrome_keyboard.py
python3 tools/audit_tabs.py
python3 tools/audit_repairs.py
gradle testDebugUnitTest
gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.TabOverviewSmokeTest,com.uong.phormi.ChromeKeyboardSmokeTest
```

Device checks cover Chrome-order top bar, permanent refresh, no SwipeRefreshLayout by
default, pull-to-refresh only installed after the user opts in, bottom-bar ownership,
compact chrome height, readable letter keys, a real height-preset change, and a message box
showing its `↵` and `Send` keys side by side — with a tap on `↵` proven to put a line break
in the editor while the field is still declaring `Send`, and a single-line field proven not
to offer one. The debug editor fixture takes `multiline` and `ime_action` extras so a test
can build the field that needs both.
`PhormiHoldToRefreshTest` covers the two-finger hold on the JVM: one second fires once,
a moving/pinching gesture never fires, and lifting re-arms. `PhormiKeyboardEnterKeysTest`
covers the bottom-right cluster on the JVM: both keys at once for every action word, one key
for each of the three fields that need only one, no `Send` button for a field that forbids
Enter as its action, the width budget, and the lettering of the glyph.
