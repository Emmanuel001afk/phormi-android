# Feature scope, remaining work and validation

On 2026-11-02 the user explicitly requested merging PR #11 despite the outstanding
feature limitations below. The earlier draft hold is superseded; the merged tree
must pass validation before merging. The original application baseline is
`d2436ad06f6e2ef4240d9bf08c667a6273a8d92b`; the earlier repair milestone was
`d0f87b5`. The previous 15 JVM / 6 emulator passes do not validate these new changes.

## Implemented in this follow-up, with the validation below

### Real tab suspension

- A dormant tab holds metadata and a bounded navigation snapshot, **not a WebView**.
- Restoring a large session materializes only the active page; split/AI pages wake on demand.
- Eligible background pages are probed oldest-first, detached and destroyed above a
  configurable 2–8 live-page budget (default 3 or 6 based on Android's memory class).
  Android memory-pressure callbacks request a tighter budget.
- Active/split/AI pages, device-access grants, pending file pickers and fullscreen pages
  are protected. Boolean-only JavaScript probes conservatively protect loading pages,
  HTML audio/video playback, edited controls, editable areas, frames and custom/shadow
  components. No form values are returned to the Android process.
- Reopening recreates the configured browsing environment and navigation stack, with
  a scroll restoration attempt. A missing/oversize snapshot prevents suspension of a
  nonblank page. Snapshot storage remains local.
- This is **not Chrome-equivalent memory management**: WebView does not expose Chrome's
  complete renderer/session lifecycle or all activity signals. Web Audio, arbitrary
  JavaScript state, and dynamic page restoration need further real-site/device testing.
  A navigation snapshot is not a frozen DOM or a guarantee of preserving all page state.
  Protected tabs can exceed the budget. Renderer-process RSS has not been benchmarked.

### Offline glide

- Touch-path capture, visible trace, dictionary geometry matching, endpoint filtering,
  resampling, dynamic-time-warping reranking and frequency priors.
- Recognition runs off the UI thread. Results are bounded, confidence-filtered and
  shown as composing alternatives; Backspace can undo the composing gesture word.
- Pending work is invalidated on edits, cursor movement, field/language transitions
  and input dismissal. Password, URI and private/no-learning fields do not glide.
- Uses the existing licensed dictionaries: **English, French, Spanish, Portuguese,
  German, Italian, Indonesian, Turkish**. Not a claim of Gboard recognition quality.
- Long-press accents and ordinary taps retain their existing behavior. Glide has an
  on-device toggle. There is no cloud recognition or collection of gesture traces.

### Korean composition

- Standard two-set Hangul layout, shifted consonants/vowels, Unicode syllable assembly,
  compound vowels/finals and splitting a final consonant before a following vowel.
- An actual InputConnection composing region, not separate committed jamo buttons.
  Backspace replays the key buffer to reverse one composition step; separators and
  cursor/field transitions finish composition.
- Language selection now supports an explicit app preference or Android subtype.
- This is modern Hangul entry, **not Hanja conversion or a statistical Korean language model**.

## Still required before considering the user's broader request complete

1. Chinese Pinyin conversion and Japanese kana/kanji conversion, with appropriately
   licensed substantial lexicons, segmentation, candidate selection and editor tests.
2. Real Indic/Thai composition/input support and language-quality validation. These
   languages remain unadvertised rather than shipping character-button placeholders.
3. Broader glide accuracy, cancellation/privacy/editor-compatibility and device tests.
   Initial auto-capitalization also needs a focused regression: the CAP_SENTENCES
   fixture attempt still produced lowercase. The passing glide smoke deliberately uses
   a plain-text field and expects lowercase; it does not validate automatic capitalization.
4. Navigation restoration and actual memory measurements across representative websites,
   low-RAM devices, media, Web Audio, unsaved editors, split view and AI tasks.
5. Resolve whether cross-device sync is still wanted. The user said the browser should
   need only device storage. **No external backend was provisioned. No account or cloud
   transport exists. Local serialization is not authenticated cloud sync.** If cloud sync
   remains required, its service/account/security design must be agreed explicitly.

“All general languages” is the requested goal, not a verified support claim. Native
speaker review and broader test coverage are still needed. Merge authorization does not mean the outstanding feature work is complete.
Do not label these features complete on the strength of narrow smoke tests alone.

## Validation record

Application/test commit: **`fd2eeed9e529f83d9aa22d32dbb295550f37d17c`**.

- **PASS — 29 JVM tests**, including gesture geometry/native-key handling and all
  11,172 modern Hangul syllables through the composer.
- **PASS — debug and release APK builds**, source/resource audit and repair guardrails:
  https://github.com/Emmanuel001afk/phormi-android/actions/runs/41363551635
- **PASS — 12 Android emulator tests, 0 failures, 0 skipped** (API 30):
  https://github.com/Emmanuel001afk/phormi-android/actions/runs/41363551691
  Coverage includes a real swipe producing a composing word and undo, Korean syllable
  composition/backspace/cursor movement, 20-tab lazy restoration, actual WebView
  destruction/recreation, local-HTTP navigation history restoration, and edited-form
  protection. HTML media safety is simulated; it is not an end-to-end playback test.
- The earlier **`d7ece5a`** passed the CodeQL/Android-lint workflow:
  https://github.com/Emmanuel001afk/phormi-android/actions/runs/41362745128
  This is not a claim that those checks ran on the final `fd2eeed` changes.
- Debug APK artifact (test build, not a store release):
  https://github.com/Emmanuel001afk/phormi-android/actions/runs/41363551635/artifacts/13105414655
  Do not uninstall an existing installation just to bypass a signing mismatch: that
  could erase local browser data.

The Korean integration initially had a duplicate lifecycle override, fixed in
`d7ece5a`. The glide UI test initially expected capitalization inconsistent with its
observed editor behavior; the final test asserts plain-text lowercase entry. Neither
failure is hidden by disabling tests. The final 12-test run includes both new input
features and all prior smoke tests. No main-branch merge or store publication occurred.

No broad physical-device, native-language-quality, recognition-accuracy, memory/RSS,
Web Audio, or Chrome/Gboard comparison benchmark has been performed. The user has now authorized merging this limited scope after validation.

## Merge integration with main (PR #12)

`main` advanced while PR #11 was in draft, with overlapping browser/keyboard repairs.
The merge keeps PR #11's tested nullable-WebView lifecycle, gesture decoder, Hangul
composer, private-editor guards and Ghost fail-closed isolation. It retains main's
VPN/service cleanup, News/sticker entry points, origin-only favicon requests, equal
search-provider weighting, cached search refresh, find navigation, network-error UI,
fullscreen orientation behavior, disabled backup and HTTPS/loopback network policy.
Normal location permission persistence/reset is combined with PR #11's active exact-
HTTPS-origin validation; private-mode permissions are never persisted. SSL exceptions
remain blocked. Both opt-in online dictionary settings now address a single preference.
The subtype audit now checks the actual expanded layouts rather than assuming all
keyboards are Latin-only. Main's historical audit/fix documentation remains available.

Fresh build/unit/emulator validation is required for this combined tree; earlier
results above describe the pre-merge application and are not substituted for it.

The loopback TLS exceptions explicitly disable subdomain matching as required by
Android lint. The media viewer retains MODIFY_AUDIO_SETTINGS for its volume controls;
other unnecessary permissions removed by main remain removed.

PR #13 landed during the final merge checks, so its changes were also integrated:
global/per-site desktop settings (without waking dormant WebViews), context-menu
link destinations, suggestion/autocorrect fixes, and normal/Ghost bulk-tab selection.
The responsive themed tab cards and Ghost isolation/private-editor flags are retained.
Ghost title updates share the same WebChromeClient as permission/file/fullscreen
handling, rather than replacing that security-aware client. A bulk-selection result
regression test was added; the combined tree requires a new validation run.

## Chrome-parity browser pass (2026-11-22)

Reported issues and what changed:

| Report | Fix |
| --- | --- |
| Top bar did not feel like Chrome | Back · Forward · rounded address · permanent Refresh · Tabs · Menu, no inline Home (it lives in the menu, as Chrome does on phones), tab strip on wide screens. |
| Refresh icon appeared/disappeared | Refresh is permanent chrome; Stop while loading, empty/inert on a blank tab. |
| Scrolling down reloaded the page | `SwipeRefreshLayout` no longer wraps the WebView by default; pull-to-refresh is opt-in and installed on demand. A still **two-finger hold (~1 s)** refreshes without any setting and can never be triggered by a scroll or a pinch (`PhormiHoldToRefresh`). |
| Website "closed itself", URL left in the field | Omnibox, tab chips and refresh state are rendered from one policy (`PhormiBrowserChrome.addressText`); Home/close/clear resets all of them. Recently used tabs are inside a 10-minute memory grace window. |
| Menu/tab access from the tab page | Menu starts with New tab · Close current tab · Tab overview · Tab groups, then THIS PAGE (Back · Forward · Refresh · Find · Share · Desktop site · Home); `REQUEST_CODE` is shared with tests. |
| Desktop mode hid parts of the page | Viewport is the real screen width at scale 1 (no 1280px slab), UA no longer contains `Mobile`, rotation re-applies it without reloading. |
| Video fullscreen did not rotate | HTML5 fullscreen uses `full_sensor`; leaving it restores `fullUser`. |
| Keyboard floats above a gap | Docked IME inset no longer collapses to 0 on gesture navigation; window reaches the physical edge with a 24dp pill clearance. |
| LAN transfer server could not open | `PhormiNetworkPolicy` allows loopback/LAN/`.local` HTTP, asks before public HTTP, and `network_security_config` permits the browser to make the request. |
| Data saver wanted | Cache-first, no autoplay, and image requests **refused before download** (`blockNetworkImage` is inert from API 30), stated honestly with no compression proxy. Refresh bypasses the cache; a mode change reloads once and says so. |
| Disposable email did not work | Two public providers (Mail.tm, then Mail.gw automatically) need **no setup and no API key**; a self-hosted MailTub server remains behind an advanced toggle with no pre-filled address. Collections are unwrapped from JSON-LD, a sender arriving as an object is read instead of printed as raw JSON, the body is fetched per message because the list carries none, and `html` is joined from an array. The **verification code is offered first** when one can be found conservatively. Liveness is asked of the service rather than stored, the selection is stored state instead of a status line, every mailbox is reachable, and each refusal names its service and its reason. `tools/audit_disposable_email.py` guards all of it. See `docs/DISPOSABLE_EMAIL.md`. |
| VPN "can it live in the browser?" | Documented: a tunnel needs `VpnService` + a server, so Phormi drives OpenVPN for Android instead of owning one. Connection state is **derived from evidence** - the OS `TRANSPORT_VPN` check and the engine's own status callback - never from a stored flag; an unanswered request expires; a bind that delivers no interface fails instead of hanging; the server list names who runs each exit node and how long they keep logs. `tools/audit_vpn.py` guards all of it. See `docs/NETWORKS_DATA_VPN.md`. |

Validation: all audit scripts pass locally, including the new chrome-order, refresh,
LAN-policy, rotation-reflow and grace-window guardrails. JVM/emulator runs are CI-only
from this sandbox.

## Browsing environments pass (2026-11-29)

The user's report: *environments work, and I want them enhanced*. They worked - named
WebView profiles with separate cookies and storage, per-tab assignment, a 30-day
cleanup that protected live profiles. What was missing was that nothing in the browser
said which one was open, and every answer about environments was computed separately in
each screen that needed one.

| Report / finding | Fix |
| --- | --- |
| Nothing in the browser said which environment a tab uses | `◎ Work` on a phone-visible surface, reporting the **active tab's** environment rather than the setting for new tabs, and tapping it moves that tab. It went at the end of the address field because the tab strip is wide-screen chrome: on a phone a colour on a tab chip would be invisible exactly where the mistake happens. The [groups pass](#tab-groups-pass-2026-11-29) moved it onto the **identity row** under the address bar, where it shares the width with the group badge instead of taking it from the URL. Hidden for `Default`, so it appears only when it means something. |
| The overview hid the environment in its default layout | The list layout dropped the whole status line to stay compact. It now keeps the identity and drops only the decoration (`Current`, `Not started`), which the row already shows. A ghost card also read `Ghost · Ghost`, because the ghost flag and the `Ghost` profile name were each added separately. |
| Two screens built two different environment lists | `MainActivity` had its own list beside the manager's, and they disagreed: one trimmed profile names and pinned `Default` first, the other did neither, so `" Work "` sorted differently and `Default` landed mid-list. `PhormiEnvironmentPolicy.environments` is now the only list, `MainActivity` no longer touches `ProfileStore` at all, and the dead in-browser chooser that used the second list was removed. |
| Delete asked the platform and reported its refusal | A delete now counts the tabs that belong to the environment **at the moment of the tap** (read from the saved session, because with the browser backgrounded a persisted tab still belongs to it), refuses with the count, and otherwise confirms that the cookies, saved logins and site data inside it go with it. The selection moves back to `Default` only after a delete that actually happened. |
| An environment created from one path could never be retired | Creation dates the environment, so the "retired after 30 days" promise holds. Profiles that predate that, or that a path forgot to date, are **adopted** - the first cleanup that sees one records that moment instead of deleting it, so nothing is retired for being new. |
| The URL launcher prefixed `https://` onto everything | It broke a LAN box on port 8080 (asked for TLS from something that only speaks HTTP, although `PhormiNetworkPolicy` deliberately allows cleartext on the local network), dropped `HTTP://example.com` because callers match a lowercase prefix, and turned `kotlin tutorial` into a dead host. `PhormiNetworkPolicy.launchTarget` now decides: HTTPS for public hosts, HTTP for loopback/private/`.local`/single-label-with-port, the authority lowercased but the path not, a phrase sent to search, and a scheme this browser does not open refused instead of silently dropped. |
| Names were accepted before they could work | `PhormiEnvironmentPolicy.nameProblem` refuses blank, over-40-character, `Default`, `Ghost`, case-insensitive clashes (WebView names are case-sensitive, so `work` beside `Work` would be two indistinguishable environments) and anything containing `/ \ : * ? " < > |` or a control character, because profile names become directory names. |
| Every screen opened the tab prefs itself | `PhormiEnvironmentManager` owns the stored session (`selectedEnvironment`, `selectEnvironment`, `openProfiles`, `lastUsed`); the environments screen contains no `getSharedPreferences` call and no hardcoded key. |
| No tests, no audit, no document | `PhormiEnvironmentPolicyTest` (32 tests) plus badge coverage in `PhormiBrowserChromeTest`, launcher coverage in `PhormiNetworkPolicyTest` and identity coverage in `PhormiTabOverviewTest` - 79 JVM tests over the four files. `tools/audit_environment.py` guards the shape and was teeth-tested against 16 injected defects. See `docs/BROWSING_ENVIRONMENTS.md`. |

Deliberately not done: environments are not coloured or annotated (that is what tab
groups are for), not synced, and not per-site containers. `Ghost` is not offered as a
choice, because it is what a Ghost tab uses rather than something to switch into.

## Tab groups pass (2026-11-29)

The user's report: *groups still feel like the browser, but the group labelling only
allows the three-finger swipe between the tabs in the group and neglects all the
others - the group looks immature, unplanned or uncompleted*. That was exactly right.
The manager behind groups was complete - name, task note, six colours, a member picker,
reorder, open, close, collapse, filter, and a site-lock scope covering a whole group -
and almost none of it reached the browser. One gesture consulted a group; nothing else
did.

| Report / finding | Fix |
| --- | --- |
| The browser never said which group a tab is in | A grouped tab and an ungrouped tab were pixel-identical. The **identity row** under the address bar now carries `▦ Research` in that group's own colour, says how many tabs it holds, and is tappable: move this tab to another group, remove it from this one, close the whole group (which counts the tabs and confirms first), or open the group manager. It is hidden when the tab is in no group, and the row itself is `gone` while the environment badge is hidden too - so an ordinary tab shows no extra chrome. |
| The identity pill squeezed the address field | The environment badge shipped at the end of the address field. A 360dp phone spends 244dp of the top row on fixed buttons, leaving the field about 112dp, and a second badge would have taken what was left. Both moved to a sibling **identity row**, so each identity gets the width its name needs and the URL keeps its field. `tools/audit_environment.py` was amended to the stronger invariant: the badge must be on that row, a direct child of the root layout, and never inside the address field or the wide-screen-only tab strip. |
| A group could only ever shrink | `createNewTab` never consulted the group manager, so every tab born from a page landed outside it. A new tab now **joins the group of the page it came from**: `window.open` and `target=_blank`, a link opened in a new tab or a background tab, an object anchor, the same page duplicated into a split pane, and a tab the page requests through the bridge. An explicit **New tab** joins nothing - it is a fresh start - and a Ghost tab never joins a group that would outlive it. |
| The context menu did not know its own tab | It recorded only the URL and whether it was an image, so "Open in new tab" could not have inherited a group even if the browser had tried. It now records the tab the menu was opened on, and clears it before the WebView check so a menu belonging to something else cannot reuse the previous one. |
| The three-finger swipe stopped dead at the last member | It indexed one past the end of the pool and did nothing, so the gesture read as broken rather than finished. It **wraps** now, in both directions. It also built a `TabGroupManager` per tab and re-parsed the stored groups inside the touch handler - more work the more tabs were open - and it now reads a snapshot the browser already holds. A group holding only the active tab falls back to every tab instead of cycling a pool of one. |
| Tab chips carried no group at all | On wide screens, where the strip exists, a chip now wears a **ring in its group's colour** - the same colour the overview's band and the badge use - and its spoken description names the group, because a 30dp chip holding an icon, a title and a close button has no room for a name. |
| Empty groups accumulated forever | Pruning dropped closed tab ids but kept the shell, so the group list, the overview's filter chips and the swipe pool all advertised groups that could not show a single tab. A group whose **last** tab closed is now **retired** with it. Two cases are kept: a group that has **never held a tab** is waiting for its first member, which is the normal way to build one, and nothing is retired when the caller knows no live tabs at all, because an empty live set means "not loaded yet" rather than "every tab closed" - acting on the second reading would delete every group at once. The overview offers filter chips only for groups that have a tab to show. |
| Group names were rewritten instead of refused | A blank name silently became `New group`, and a rename that clashed was accepted, leaving two indistinguishable groups - and a badge that could not tell them apart. `PhormiTabGroupPolicy.nameProblem` refuses blank, over-40-character and case-insensitive clashes **with the reason**, and every place a name is typed shows it: the group manager, the overview's create-and-add, and the browser's own chooser. Saving an edit is all-or-nothing rather than applying the colour and quietly keeping the old name. |
| Dead URL membership was still being written | The manager kept a parallel list of member **URLs** from an earlier build, with four methods to add, move, remove and look up by URL that nothing called - and rewrote that list on every save. Gone. Membership is by tab id only, so a tab that navigates cannot silently leave its group. `MainActivity` was the last caller still passing a URL into `assignTab`. |
| No tests, no guards for what the browser shows | `PhormiTabGroupPolicyTest` (37 tests) plus group-badge and identity-row coverage in `PhormiBrowserChromeTest`, and two new device checks in `TabOverviewSmokeTest` (husk retirement with refused names, and the browser naming the group of the tab it is showing). `tools/audit_tabs.py` grew guards for what the browser *shows* rather than only which manager methods exist, and both audits were teeth-tested against **30 injected defects**. See `docs/TAB_OVERVIEW.md`. |

`PhormiTabGroupPolicy` holds every group decision - what a new tab joins, what the badge
and the chip say, which tab a swipe moves to, what survives a prune and what is retired,
which actions the badge offers, which names are usable - as pure Kotlin, so all of it runs
on a plain JVM. `TabGroupManager` only stores and reads.

Deliberately not done: groups are not synced, do not own a browsing environment (a tab
keeps its own environment wherever it is grouped), and the group manager's colours, notes
and member picker are not copied into the browser - the badge links to the screen that
already does them properly instead of growing a weaker second copy.

## Rotation pass (2026-11-29)

The user asked whether the browser was stuck in portrait in some areas or all of them,
so websites could not turn the phone landscape on request — and asked for a review and a
fix, **not** a force-rotate feature or a rotate button. Neither was added.

The review found no portrait lock anywhere: all 28 activities declare `fullUser` or
nothing, `grep -rni portrait` over `app/src/main` returns two comments and no code, and
the only places `setRequestedOrientation` is called are HTML5 fullscreen video (`FULL_SENSOR`
on show, `FULL_USER` on exit) and the media player (`FULL_SENSOR`). A page asking to go
landscape was always obeyed. What rotation *did* break was everything the app was
holding when the phone turned:

| Report / finding | Fix |
| --- | --- |
| Turning the phone with the menu open crashed or pinned the browser | `MenuActivity` is translucent (`Theme.Phormi.Translucent` sets `windowIsTranslucent`) and declared `screenOrientation="fullUser"`. On API 26 — this app's `minSdk` — a translucent activity requesting an orientation throws `Only fullscreen opaque activities can request orientation`, so the sheet either died or held the browser underneath it in the old orientation. The declaration is **removed**: a translucent window inherits its orientation from what is behind it, which is what a sheet over the browser wants. |
| Split view pushed its bottom pane off the screen | The two panes are sized in **absolute pixels** measured from their container (`applySplitRatio`), and `onConfigurationChanged` never re-took them. Portrait to landscape shrinks the container, so the top pane stayed taller than the space left and the bottom pane went off the bottom. Rotation now calls `applySplitRatio()` once the container has its new height. |
| The start page kept the old orientation's grid | `loadQuickAccessRows` read its column count from `displayMetrics.widthPixels` and only ran when the grid was built, so a phone in portrait kept eight tiles across and a landscape tablet kept six. The count is now the rule `PhormiBrowserChrome.quickAccessColumns(widthPixels)` — a policy object, so it is testable on a plain JVM — and rotation rebuilds the grid when the start page is the thing on screen. |
| Every other screen was destroyed and rebuilt on rotation | 27 of 28 activities declared no `configChanges`, so a rotation threw the screen away and made a new one. For a screen holding work that means: the tab overview **emptied the multi-selection and the search text**, the media player **restarted playback from zero and dropped picture-in-picture**, the disposable mailbox **refetched the inbox**, the Ghost browser **reloaded the private page**, and the archive and code viewers **re-read the file**. Those six now declare `orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden` and re-layout instead; the tab overview re-renders its column count and carousel card width in `onConfigurationChanged`, which is the part of it that genuinely depends on the new width. |
| Reading a PDF and turning the phone dropped you back on page one | The document viewer's pages are **bitmaps the width of the screen**, so a landscape page must be rendered at landscape width — this screen is recreated on purpose, and keeping the old bitmaps would only stretch them. What it lost was the reading position. It now stores it as a **fraction of the document height** (pixels mean nothing at the new width) and scrolls back to it after the re-render. |
| Settings and list screens | Left to recreate, deliberately. They re-read from preferences or storage in `onCreate`, hold nothing unsaved, and there is no `layout-land` or width-qualified resource anywhere in `app/src/main/res` for a rebuild to lose — so a rebuild costs the user nothing and keeps the code honest about where state lives. `PhormiSecurityCenterActivity` hosts a WebView but is a transient scan whose results come from storage, and joins this group. |
| A device test could pass while proving nothing | Both rotation tests originally used `Assume` for "did the emulator actually rotate", and an assumption that trips is reported as **skipped**, not failed — so `tools/annotate_device_failures.py --strict` would have stayed green while the rotation coverage never ran. They now **assert** it, the one genuinely optional step (whether an injected drag landed on a 10dp divider) narrows a single assertion instead of abandoning the test, the validator **reports skipped tests** as warnings and counts them in its summary, and `tools/audit_chrome_keyboard.py` fails if either device suite uses `Assume` at all. |
| No guard existed for any of it | `tools/audit_chrome_keyboard.py` only failed on a literal `portrait` string. It now also fails when an activity declares a portrait orientation, when a translucent or floating style is paired with an orientation request, when a screen overrides `onConfigurationChanged` without declaring the change (the override would never run), when one of the seven content screens loses its declaration, when rotation stops re-taking the split ratio or the quick-access grid, and when the device coverage for either disappears. **Teeth-tested against 15 injected defects**, all caught. |

New tests: `PhormiBrowserChromeTest` covers the column rule at the thresholds
(**122 JVM tests pass** in the pure-policy harness); `ChromeKeyboardSmokeTest` moves the
split divider, turns the emulator and asserts the same `MainActivity` instance is still
there with its panes inside their container at the ratio the user chose;
`TabOverviewSmokeTest` selects every tab, turns the emulator and asserts the selection
survives with the cards still rendered. Both restore the emulator to natural orientation
afterwards, whatever they did to it.

## Ghost and menu pass (2026-11-29)

The user asked to look into errors in Ghost mode and in the other menu aspects. The review
read all of `GhostActivity` (703 lines), `MenuActivity`, `PhormiBrowserMenu` and the
browser's result plumbing, and cross-checked every action constant, every layout id and
every extra against the code that sends and reads it. Nothing here is a new feature: every
row is something that was already meant to work.

| Report / finding | Fix |
| --- | --- |
| Ghost mode opened **no window a page asked for** | `setSupportMultipleWindows(true)` existed in exactly one place in the repository — `MainActivity` — and `GhostActivity` implemented no `onCreateWindow`, so `window.open()` and every `target="_blank"` link were dead taps in a private window while working in the normal browser. Sign-in flows that open a popup simply stopped. Ghost now enables multi-window support and turns the window into a private tab in the same profile, handing the new WebView back through the transport exactly as the browser does. |
| Ghost mode searched with an **engine the user never chose** | The omnibox honoured the `search_provider` setting; `GhostActivity` hard-coded one Google search URL of its own. Two tables for one choice is how a browser ends up searching somewhere the user did not pick — in the one window where that is most personal. The table now lives in `PhormiSearchProviders` (which also learned the engines it can only *open* as a page, YouTube among them), the omnibox resolves through it, and Ghost asks `PhormiGhostPolicy.searchDestination` with the same shared key. |
| Closing Ghost mode **wiped the default profile** | With no multi-profile support the fallback called `removeAllCookies`, `WebStorage.deleteAllData` and `GeolocationPermissions.clearAll` — all of which belong to the *default* profile — so a private session logged the user out of their normal browser, and then browsed in a window labelled Ghost that shared storage with it. Ghost mode now **refuses to open** unless the API level, the multi-profile feature and the data-directory suffix are all present, says which is missing and that nothing was erased, and the browser does not offer the button on a device that would refuse it. `PhormiGhostPolicy.isSupported` / `unavailableReason` are plain Kotlin and unit-tested. |
| Closing a private tab degraded the browser it was meant to leave alone | `WebView.clearCache` is **per-application**, not per-profile, so `closeTab` and `finishAndClear` threw away the normal browser's cache too. Both calls are gone; the profile's own store goes when the profile is deleted, which is the only thing a private session owns. |
| A private decision was written into **shared** storage | An HTTP host accepted inside Ghost mode was added to the shared cleartext-host preference — permanently, and from the `:ghost` process, where a `SharedPreferences` write is invisible to the main process and can race it. It is now a session set that dies with the window, and the prompt comes back next session. The location prompt had the mirror problem in reverse: `PhormiSitePermissions` was built with no store, so nothing was remembered — which is correct for a private window, but it was accidental. It is now explicit and documented. |
| A hidden Ghost tab kept running | Hiding a WebView does not pause it, so audio, video and timers carried on behind the visible tab, and a private session kept playing when the user left the screen. `switchTo` now pauses what it hides and resumes what it shows, and `onPause`/`onResume` do the same for the visible page. |
| Turning the phone in Ghost mode lost the tab selection | URLs, the active tab and the profile name were saved; the multi-selection and the selection mode were not. Both are saved and restored now. |
| Tearing Ghost down could crash when it never opened | `finishAndClear` and `onDestroy` touched `host` and `strip`, which are `lateinit` and are never initialised when the screen refuses to open. Both now check `::host.isInitialized`, remove the WebViews from the tree before destroying them, and forget the pending HTTP prompts whose keys name a WebView that no longer exists. |
| The catalogue was told about the page and **never read it** | `MenuActivity.EXTRA_PAGE_URL` was put by `openFullMenu` and read by nothing, so rows that act on a page were offered on a blank tab — and three of them did nothing at all when tapped: *Share page* offered a chooser for an empty string, *Site lock* and *Favorite current page* returned without a word. The dead extra is replaced by **`EXTRA_PAGE_BLANK`**, which carries the browser's own predicate (`currentChromeState().blankPage`), and `applyPageRows` dresses those seven rows the way the quick sheet has always dressed its own: dimmed, with the reason spoken, and **still clickable** so the tap answers instead of being swallowed. |
| One inert row, two different behaviours | The sheet dimmed its desktop row and explained it; the catalogue did not; and the toolbar's favorite button asked the live WebView while the chrome state asked the tab's recorded address, so the two could disagree about the page on screen. `PhormiBrowserMenu.pageRows` / `rowEnabled` / `pageRowHint` are now the single verdict and the single sentence, `PhormiBrowserChrome.State.hasPage` is the single "is there a page", and the browser's `explainNoPage` toasts the menu's own wording when the same action arrives from somewhere no menu can dress. |
| The dispatcher carried **eleven actions no menu could emit** | Eight named a screen the catalogue already opens by itself (settings, help, notifications, security, environments, keyboard, default browser, groups), so each branch was unreachable — and one had already drifted from the row it copied: the row fell back to system Settings when the per-app notification intent failed and the branch did not. Three more named rows that have never returned them, because bookmarks, history and accounts open their own screen and report a URL instead. All eleven are gone; 25 constants remain, each with an emitter and a branch, and `tools/audit_menu.py` fails if either side grows an orphan. |
| The chrome tint pass missed one icon | `applyBrowserChromeAppearance` tinted `btn_bottom_downloads` and not `btn_top_downloads`, so a colour the user chose left one download icon unthemed beside its own twin. |
| No guard existed for any of it | `tools/audit_menu.py` is new: Ghost opens only where it can be private and refuses before building any UI, erases nothing shared, enables multi-window support *and* implements `onCreateWindow`, hard-codes no search engine, honours the text size and JavaScript settings, pauses what it hides, saves what it restores; both menus share one page-row verdict and one explanation; every action constant has an emitter and a branch; every extra declared is sent and every extra sent is read; every wired row exists in the layout; the row count the sheet's documentation quotes matches the catalogue; and the tint pass reaches both download icons. Its comment stripper is a character scanner, because this source builds `"image/*"` and `"*/*;q=0.8"` out of the same two characters that start a block comment — a regex version silently deleted the hundred lines of chrome it was meant to check. **Teeth-tested against 43 injected defects**, all caught, across both `tools/audit_menu.py` and the device-suite rules in `tools/audit_chrome_keyboard.py` — which now also fails if a suite an audit holds to a rule is missing from the class list CI executes, because CI names its device classes explicitly and a new suite otherwise compiles, never runs, and reports green while proving nothing. |

New tests: `PhormiGhostPolicyTest` (14 tests) covers the support gate and both refusal
messages, profile naming and the stale-profile cleanup that never touches a named
environment, the engine a search goes to including the fallback and the video engine,
which addresses may be carried into a private window, chip labels and their spoken form,
which tab a close selects, and the bulk-control wording; `PhormiBrowserMenuTest` grew 6
more for the shared page-row rule and the plumbing both menus depend on; and
`MenuContractSmokeTest` (2 device tests) launches the catalogue on an emulator and asserts
that the dressing reaches real views - inert rows dimmed, still clickable, speaking the
shared sentence, while the rows that need no page stay live.
