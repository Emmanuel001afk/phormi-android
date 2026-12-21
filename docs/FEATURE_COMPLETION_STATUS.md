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
| Video fullscreen rotation | The normal browser uses `user` by default; optional sensor override uses `fullSensor` in fullscreen, then restores `fullUser`. |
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
the orientation requests included HTML5 fullscreen (`FULL_SENSOR` on show, `FULL_USER` on
exit) and the media player (`FULL_SENSOR`). Current behavior changed: normal-browser fullscreen
now defaults to `USER`, with `FULL_SENSOR` available only through the opt-in browser
setting. Android WebView may not support `screen.orientation.lock()`; neither behavior
proves that a website's orientation-lock request is obeyed. `FULL_SENSOR` can override the
user's system rotation lock. What rotation *did* break was everything the app was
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

New tests: `PhormiGhostPolicyTest` (18 tests) covers the two availability questions and
both refusal messages, the isolation choice and the directory a session may erase, profile
naming and the stale-profile cleanup that never touches a named environment, the engine a search goes to including the fallback and the video engine,
which addresses may be carried into a private window, chip labels and their spoken form,
which tab a close selects, and the bulk-control wording; `PhormiBrowserMenuTest` grew 6
more for the shared page-row rule and the plumbing both menus depend on; and
`MenuContractSmokeTest` (2 device tests) launches the catalogue on an emulator and asserts
that the dressing reaches real views - inert rows dimmed, still clickable, speaking the
shared sentence, while the rows that need no page stay live.

## Ghost availability, environment choices and the tabs nobody chose for (2026-11-29)

Three complaints, one theme: a restriction the platform does not actually impose, and a
choice the user never made being treated as if they had.

| Finding | Fix |
| --- | --- |
| **Every Ghost button on every device led to a refusal that blamed Android** | The gate added by the previous pass asked three things, and one of them could not be answered from where it was asked: `PhormiRepairApplication.ghostStorageReady` is set in `Application.onCreate` **of the `:ghost` process**, because that is the process the data directory suffix belongs to. In the browser process it is `false` before Ghost has ever been opened, so `ghostModeAvailable()` was false everywhere and all four ways in — the menu, the start page, a restored "open Ghost next" request and the page's own bridge — answered "This Android version cannot provide the separate private WebView storage required by Ghost mode". `PhormiGhostPolicy` now separates the two questions: **`canOffer(sdkInt)`** is what any process may ask before launching, **`canRun(sdkInt, storageReady)`** is what Ghost asks of itself once it is running, and `tools/audit_menu.py` fails if the browser reads the ghost process's flag again or asks `canOffer` about storage readiness. |
| **Ghost also required WebView multi-profile, which is not what makes it private** | What separates a Ghost session from normal browsing is the **separate Chromium data directory** its process runs in — its own cookie jar, storage and cache. Multi-profile is a second layer inside that directory, and `WebViewFeature.MULTI_PROFILE` answers for the installed WebView *provider's* version, not for the device: requiring it as well switched a private window off on devices that could have had one. `PhormiGhostPolicy.isolation(multiProfile)` now chooses how a session is forgotten instead of whether it may exist — **`ISOLATION_PROFILE`** keeps the named profile deleted on exit; **`ISOLATION_DATA_DIRECTORY`** uses the directory's own profile and erases the directory, before a fresh session opens (so it cannot inherit the last one's cookies and logins) and again when the session ends. A directory that cannot be erased stops Ghost opening rather than starting a "private" session inside somebody's leftovers. |

**Correction (Ghost startup/privacy follow-up):** The directory-only fallback described above
is disabled. Chromium uses `app_webview_ghost` and `cache/webview_ghost`, not the previously
assumed `app_webview/ghost`. Deleting Chromium's real data directory after startup is unsafe
while files and its directory lock are live. Ghost currently refuses to open when the installed
WebView lacks multi-profile support; updating Android System WebView may provide it. Named
profiles remain isolated from normal browsing, and failed profile cleanup is reported. Older
fallback data may remain on disk: it is not automatically erased by this change. The
`privateDataDirectory` policy below is a legacy desktop-managed path and is not a safe Android
Chromium cleanup target. A safe migration needs pre-provider, cross-process lifecycle handling.

| **Erasing a private directory is a wholesale delete, so the path had to be earned** | `PhormiGhostPolicy.privateDataDirectory(dataDir, suffix)` returns a path only for the suffix this app sets itself, `PhormiGhostPolicy.DATA_SUFFIX`, which `PhormiRepairApplication` now reads instead of repeating as a literal. An empty suffix is the shared default directory and any other name belongs to a process that is not Ghost; both are refused, and `forgetPrivateStorage()` leaves the disk alone when it is. |
| **The browser created a `Ghost` profile it could never delete** | `MainActivity.onCreate` called `PhormiEnvironmentManager.ensure(GHOST_PROFILE_NAME)` and `closeTab` called `delete(GHOST_PROFILE_NAME)`. The delete is refused by the policy that protects the name, the environments screen excludes Ghost from its list, and Ghost mode has run in its own data directory since the pass before — so the call created storage nothing used, listed nowhere and impossible to remove. Both calls are gone, and `retireLegacyGhostProfile` removes what an upgrade left behind on the
same throttled start-up pass that retires environments idle for 30 days — nothing else can: the
rule that protects the name refuses, and the screen does not list it. |
| **A new tab was put in an environment nobody had chosen for it** | `createNewTab` fell back to a **sticky selection** that the environments screen set on a row tap — and set by itself when an environment was created — so one tap on that screen changed the identity of every tab the browser opened afterwards: from the + button, the start page, the menu's New tab, a link opened from a page, the JS bridge. Nothing in the browser mentions environments, so the tab simply arrived signed in as somebody else, and the environment then could not be deleted because "close its tabs first" was answered by the browser opening another one in it. `PhormiEnvironmentPolicy.newTabEnvironment(requested, standing, opener, ghost)` is the whole rule now: Ghost, then an explicit request, then a **standing choice the user made on purpose**, then the environment of the tab this one was born from, then `Default`. The launcher's target is deliberately not in that list, and the two choices are two keys. |
| **Group inheritance and environment inheritance could drift apart** | A tab born from a page joined the opener's *group* through `inheritGroupFrom` but took its *environment* from the sticky setting, so the same call site could answer the two questions differently — and three call sites passed the opener for the group only. The parameter is now one `inheritedFrom`, used for both, and `tools/audit_tabs.py` fails if a second opener id appears. |
| **Choosing an environment was one tap with one toast, for two different scopes** | `chooseScope` asks which is meant — open addresses **from this screen** in it, or open **every new tab** in it — and the standing choice can be taken back from the same dialog. Creating an environment no longer redirects new tabs to it; it says what it did set. The row names both marks (`✓ new tabs`, `✓ launcher`) and the summary says `new tabs open here` / `the launcher opens here`. |
| **Deleting an environment was a dead end that read as a platform restriction** | The rule — an environment with tabs open in it cannot be deleted, because WebView will not remove a profile from under a live page and a persisted tab would be restored into a profile that is gone — was the whole answer, from a screen that cannot close a tab. With new tabs landing in the environment by themselves, the count refilled and the environment could not be deleted at all. `PhormiEnvironmentPolicy.deletePlan` keeps the rule and turns it into the action that satisfies it: **Close 2 tabs and delete**, which asks the browser (`action=close_environment`) to close the tabs and delete the profile in the one process that owns both, then takes back any choice that pointed at it. `Default` and `Ghost` still get a sentence, because no action would make them deletable — and a WebView that genuinely will not let go is now reported by `platformFailure` as the platform's refusal instead of repeating the open-tab rule for tabs that are already closed. |
| **A device test failed on timing and reported it as a crash in the app** | Re-applied here, because `main` was red for it: `TabOverviewSmokeTest.selectAllAppliesOnlyToSearchResults` tapped `btn_select_all_tabs` with a bare `device.findObject(...).click()`, which answers for the frame on screen *right now*, while the selection bar the previous tap produces arrives in a later one. The lookup returned null and the suite reported a `NullPointerException` in code that had done nothing wrong. Every tap and every lookup in the four device suites now waits — `clickSelector` and the helpers over it, or `device.wait(Until.findObject(...))` — a wait that finds nothing fails by naming the control that never appeared, and `tools/audit_chrome_keyboard.py` fails if a bare `device.findObject(` comes back. |

New and changed tests: `PhormiGhostPolicyTest` grew to 18, pinning both availability
questions, the isolation choice, the directory guard (including a traversal and a foreign
suffix) and the wording of both refusals; `PhormiEnvironmentPolicyTest` grew to 45, pinning
the new-tab order — including that the launcher target is *not* part of it and that
`Default` and `Ghost` are not standing choices — the two row marks, the delete plan for
each of its three cases and the platform's own refusal.

The first CI run of this pass failed on a compile error, and it was worth the round trip:
`WebView.getDataDirectorySuffix()` does not exist — the data directory suffix is **write-only**
in the public API, a setter with no getter. The eraser therefore takes the name from
`PhormiGhostPolicy.DATA_SUFFIX`, the constant the process read when it set the suffix, and takes
the proof that it *was* set from `PhormiRepairApplication.ghostStorageReady`, the flag only that
process can answer. Without both, the path would be a guess, and a guess is not a licence to
delete a directory tree; `tools/audit_menu.py` now requires both.

**Teeth-tested against 36 injected defects**, all caught: every rule above was broken in
the tree — the offer asking about the ghost process's storage, `canRun` restating the API
floor, multi-profile made a requirement again, a foreign suffix made erasable, the browser
reading `ghostStorageReady`, a session leaving its directory behind, a restored session
erased mid-use, an unerased directory logged instead of refused, a new tab taking the
launcher's target, the opener stopped from deciding, a second opener id grown back, a row
tap deciding both scopes, the standing choice made untakeable, a delete made a dead end
again, the warning emptied of what is lost, the platform's refusal worded as this browser's
rule, the eraser left to delete a directory it had guessed at, the Ghost profile the browser used to
create put back, its retirement dropped from the start-up pass and left unguarded against the
WebView refusing, a bare tap and a bare lookup put back into the device suites — and all twelve audits
ran against each break, because a guard in a different file from the one under test looks
exactly like a survival. Three survivals during the run were the guards' fault, not the
injections': `refuse(` is present in `onCreate` for the first gate, so its mere presence
proved nothing about the branch that found a directory it could not erase; the field
name `tabsToClose = count` contains the word `Close `, so a check for that word passed with
the offer removed and the dead end back; and `retireLegacyGhostProfile` wraps three calls in
`runCatching`, so a check for the word passed with the one that matters — the delete, which
throws for a profile in use — left bare. All three are matched in place now, which is the only
reason the count above means anything.

## The paragraph key and the send key (2026-11-29)

One complaint — the line-break key and the `Send`/`Go` key never appear together, in exactly
the fields that need both — and one cause: they were the same key.

| Finding | Fix |
| --- | --- |
| **A multi-line field that declared `Send` had no way to start a paragraph** | `PhormiKeyboardServiceV2.actionLabel()` returned either the field's action word or `↵`, `addBottomRow` placed exactly one such key, and `sendEditorAction()` committed `"\n"` **only** in its `else if (TYPE_TEXT_FLAG_MULTI_LINE)` branch — the branch reached when there was no action to perform. So in a chat composer that declares `IME_ACTION_SEND`, the only key on the bottom-right sent the message: the user either sent, or wrote the second paragraph somewhere else and pasted it in. The two are not alternatives and never were — a line break is *text*, an action is a *command* to the app — and each is a separate question with a separate answer. **`PhormiKeyboardEnterKeys.cluster(actionText, canPerformAction, multiLine, letterPage)`** answers both, and returns **both keys** when a field can hold a line break and has an action it can perform; the letter page's bottom row and the phone/date keypad each ask it instead of guessing. |
| **Half the reason is the platform's, and the keyboard has to keep honouring it** | `TextView` adds `IME_FLAG_NO_ENTER_ACTION` to the `EditorInfo` of *every* multi-line field: Android telling a keyboard that Enter breaks a line there and the declared action is not the keyboard's to perform. For an ordinary multi-line box that is the whole story, and `↵` alone is the right answer — so `canPerformEditorAction()` honours the flag rather than reading `imeOptions` for a word. The fields that declare an action *without* it, Compose's `imeAction = Send` on a multi-line field and a page's `<textarea enterkeyhint="send">`, were the ones left with a single key doing two jobs. The debug fixture clears the flag for its multi-line field so a device test can be that composer, and `tools/audit_chrome_keyboard.py` fails if the fixture stops clearing it — a fixture that cannot be the field makes the test pass by never reaching the case it exists for. |
| **The key that said `↵` could still send the message** | One function did both jobs, so the label was the only thing telling them apart. `commitNewline()` now commits text and never performs an action, `sendEditorAction()` performs the action and never commits text, and the line-break fallback that made the two mutually exclusive is gone from it. `tools/audit_chrome_keyboard.py` fails if the command key grows a `commitText("\n"` back, and fails per layout — a pin on the whole file passed while one of the two layouts stopped asking. |
| **A `Send` button could be drawn that sends nothing, and a line break offered where the field strips it** | Both are now asked of the field: `canPerformEditorAction()` honours `IME_FLAG_NO_ENTER_ACTION` and treats `IME_ACTION_UNSPECIFIED` as no action, so a field that says Enter is not its action gets a line break and no button that lies; `isMultiLineEditor()` answers from `TYPE_TEXT_FLAG_MULTI_LINE`, so a single-line field gets the action key alone. A field declaring neither still gets `↵` sending `KEYCODE_ENTER`, as a hardware keyboard's would. |
| **The second key's width came out of keys the hand already knows** | The row's other keys are how the user changes page, punctuates and deletes, so the space key pays: 3.2 → 2.7 weight on the letter page, 4.0 → 3.2 on the pages that also carry `⌫`. The letter page's bottom row totals 9.7 weight units instead of 9.1, every key on it loses about 6% of its width, and the line break key stays as wide as a letter — pinned as literals in `PhormiKeyboardEnterKeysTest`, because a test that reads the constant it is checking passes whatever the constant becomes. |
| **Two lists of function-key labels had drifted, and neither named `↵`** | `PhormiKeyboardServiceV2.keyButton` and `PhormiKeyboardMetrics.keyTextSp` each kept their own. The keyboard named `=\<`, `123` and `Previous` and the lettering rule did not — latent, because a three-character label is lettered the same in either branch — and the line break key was named by **neither**, which was on screen: it was drawn as a letter key and lettered larger than the backspace key beside it. Both now read **`PhormiKeyboardEnterKeys.isFunctionKey`**, which matches word labels in any case because an app writes `actionLabel` and may hand the keyboard `send`, and `PhormiKeyboardEnterKeysTest` pins the glyph's lettering to the backspace key's. |
| **Nothing on a device could show the two keys together** | The debug editor fixture hardcoded `imeOptions = IME_ACTION_DONE` and `setSingleLine(true)`, so no test could build the field that needs both. `KeyboardTestActivity` takes `multiline` and `ime_action` extras, and `ChromeKeyboardSmokeTest.messageBoxShowsTheLineBreakAndTheSendKeyTogether` waits for `New line` and `Send` in the same IME window, measures them side by side on one row with the line break no narrower than a letter key in the rows above, taps `↵` and reads the editor back to prove a line break arrived while the field was still declaring `Send` — then launches a single-line field and proves it is *not* offered one, waiting for a different action word first so the absence is an answer and not a leftover. |

New and changed tests: `PhormiKeyboardEnterKeysTest` (11 tests) pins both keys at once for
every action word, one key for each of the three fields that need only one, no action key
where Enter is not the action, no line break where the field strips one, the width budget
and its floor, and the glyph's lettering against the backspace key's; the suite runs on a
plain JVM, so the rule is checked before it reaches a device. `PhormiKeyboardMetricsTest`
keeps passing against the one shared label list, and the device suite grows to seven tests
in `ChromeKeyboardSmokeTest`.

**Teeth-tested against 16 injected defects**, all caught: every rule above was broken in the
tree — `both` reduced to the action alone, the letter row and the keypad each stopped asking
the policy, the line-break key wired to the action, the command key's line-break fallback
put back, `IME_FLAG_NO_ENTER_ACTION` ignored, multi-line answered `true` for every field, the
line break described by its glyph, both drifted label lists grown back, the space key made to
pay nothing, the line break squeezed to a sliver, the glyph dropped from the label list, the
unit test deleted, the device test renamed away and the fixture's `multiline` extra
hardcoded off — and all twelve audits ran against each break alongside the JVM suite, since
most of these live in a file no JVM test can see. Five survivals in the first run were the
guards' fault, not the injections': four pins matched a token anywhere in a 2 000-line file,
so a layout that stopped following the rule was covered by the other layout still following
it, and a fifth searched for `commitText("\n"` with a string whose escape had been eaten on
the way into the audit, so it looked for a newline instead of the two characters. All five
are matched in place now — member-scoped, and raw-string — which is the only reason the
count above means anything.

## The desktop `.exe`, on the operating system's webview (2026-11-29)

Phormi for Android renders through Android WebView: Chromium the platform provides and updates,
with the app's own chrome drawn around it and no engine bundled. The desktop build is the same
arrangement on a different platform — `desktop/` is a Windows `.exe` (and a Linux/macOS binary from
the same source) that renders through the webview the operating system hands it: **WebView2** on
Windows, WebKitGTK on Linux, WKWebView on macOS, reached through pywebview 6.2.1, which asks the OS
for a webview instead of shipping one. The deliverable is `PhormiDesktop.exe`, built by
`.github/workflows/desktop-exe.yml` on `windows-latest` and published as the
`PhormiDesktop-windows` artifact. `docs/DESKTOP_WEBVIEW_BUILD.md` is the investigation with the
evidence; `desktop/README.md` is the package.

| What was true | What is true now |
| --- | --- |
| **A desktop replica existed only as a four-file prototype that could not be built anywhere** | `desktop/windows/Phormi.Desktop/` is a WinForms + WebView2 shell — five tabs, an address bar, no isolation — with no CI job that compiles it and no .NET toolchain in this repository's pipeline. `desktop/phormi_desktop/` is a full browser package with 148 checks that run headless, a PyInstaller spec, a build script that smokes the *built binary*, and a workflow that produces the `.exe`. The prototype stays in the tree as the Windows-native reference and the README says exactly what it lacks. |
| **The rules would have been retyped for a second platform, and would have drifted** | They are not retyped. `tools/policy_vectors/` holds **1,170 decisions in four tables generated from the shipping Kotlin** — `PhormiEnvironmentPolicy`, `PhormiGhostPolicy`, `PhormiTabOverview`, `PhormiSearchProviders`, `PhormiNavigation` — and two suites read the same files: `desktop/tests/test_policy_parity.py` asks the Python port, `app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt` asks the Kotlin originals inside `testDebugUnitTest`. Change a rule on one side and one of the two goes red, which is the only thing that stops a generated table becoming documentation. |
| **A second implementation could have searched somewhere the user never chose** | The engine table is ported whole, with `java.net.URLEncoder` reimplemented byte for byte (Java keeps `*` and escapes `~`; Python's quoter does the opposite), and the omnibox heuristic with it: `javascript:alert(1)`, `data:text/html,x` and `file:///etc/passwd` come back as searches, never navigations, so nothing but http and https can reach the webview. The stricter host test is pinned case by case — `version 1.5` is a phrase, `what.is` is a host, `192.168.0.1` is a phrase, `-lead.com` is a host. No engine URL appears anywhere outside `policy.py`; `tools/audit_desktop_exe.py` fails if one does. |
| **The desktop's answer to "can you isolate storage" would have been guessed at** | It is read out of pywebview's own platform modules and pinned to the line it came from: WebView2 sets `props.UserDataFolder` and `props.set_IsInPrivateModeEnabled`, so it gets environments *and* honest private windows; WebKitGTK's `WebsiteDataManager(base_data_directory=…)` sits in an `if private_mode: … elif storage_path:` with `WebContext.new_ephemeral()`, so it gets both but never at once; WKWebView uses `WKWebsiteDataStore.defaultDataStore()` and its private mode clears every data type from that shared store, so it gets **neither** — a private window there would log the user out of their normal browsing, which is the exact failure the Ghost pass removed on Android. MSHTML reads neither setting, so it gets nothing. Qt and CEF carry their own Chromium and are never selected. An unknown renderer is the weakest case, not a guess. |
| **A refusal on a windowed `.exe` would have gone nowhere** | `console=False`, because a browser must not open a terminal — and a windowed Windows binary has no stdout, so the sentences this app exists to say would have been invisible. `phormi_desktop/notify.py` sends a report to the first destination that exists: the console, then the operating system's own dialog, then nothing but the exit code; a stream that exists and raises counts as no stream. Every private refusal ends with **"Nothing was erased and normal browsing is unchanged."** |
| **Two profiles in one process would have been attempted** | They cannot exist: pywebview writes `private_mode` and `storage_path` into module state once per process, so **one window is one profile** — the desktop version of the phone's `:ghost` process split. A tab that belongs to another environment spawns that environment's process; a Ghost window spawns a private one, detached, so closing a browser does not take a private session with it. |
| **A destructive flag could have been trusted because a dialog had already priced it** | `--close-and-delete` consults the shared delete plan *again* in the process that receives it, because a flag on a command line is not a decision: Default and Ghost stay undeletable even when something asks by hand. The packaged binary is smoke-tested on that exact point, and on the point that a refused private session creates nothing on disk. |
| **User choices would have been deleted along with an environment** | The search engine and the standing new-tab environment live in `<base>/settings.json`, outside every profile directory — so deleting an environment does not delete them, and a private window can *read* them (a private search goes to the engine the user picked) without ever *writing* them, which `settings.write(…, private=True)` refuses rather than leaving to the caller's memory. |
| **A refusal could have hung the build that was supposed to prove it** | The `.exe` is windowed, so a report that cannot reach a console opens the operating system's own dialog — right for a person and fatal for a runner: a modal message box with nobody to click it away sits until the job times out, and a hung check is indistinguishable from a slow one. `PHORMI_NO_DIALOG` lets a caller that started the process *in order to read its exit code* say so, and two do: the smoke runner, whose machine has no interactive desktop, and `session.spawn`, because a window started by a bar that is already on screen reports into that bar rather than stacking a dialog over it. The variable is read rather than the window station guessed at, since "is somebody watching this screen" is not a question a process can answer reliably — and a wrong guess in the unsafe direction is the worst failure available here. |
| **The build that verifies the binary held a runner for six hours and proved nothing** | The first Windows run spent 04:49:39 → 10:49:21Z inside the build-and-smoke step and was cancelled by GitHub's default job limit. The cause was a timeout that was not one: `subprocess.run(capture_output=True, timeout=180)` kills the direct child when the budget expires and then **drains the pipes a second time with no timeout at all**, waiting for an end-of-file that never arrives — and a onefile PyInstaller binary is a bootloader that unpacks itself and starts the real process, so there is always a grandchild holding the write end. Every case had a 180 s budget and none of them bounded anything. Output now goes to temporary **files**, which nothing has to wait on; a budget expiry kills the whole tree (`taskkill /F /T /PID` on Windows, `killpg` elsewhere); and all three stages have budgets — suite 600 s, PyInstaller 2700 s, each case 300 s — with `timeout-minutes` on every job and step so the ceiling is ours rather than GitHub's. The suite also moved into a subprocess, because an in-process suite has no timeout that means anything: once the interpreter is inside a test, nothing is left to enforce one. |
| **A superseded commit kept the runner it was not going to need** | The workflow queued rather than cancelled, so pushing a fix left the previous commit's build running to its ceiling — an hour of the scarcest runner this workflow uses, spent producing an artifact nobody would download and rediscovering a defect already fixed. It cancels in-progress runs now, because each commit on a branch supersedes the one before it. |
| **Every commit was built twice on Windows** | The push trigger named a working branch alongside `main`, and the pull-request trigger covers the same commits, so each push produced two identical Windows builds and two identical artifacts. It builds `main` on push and everything else through its pull request now, and the audit fails if a working branch is named in the workflow again — a trigger pinned to one branch stops making sense the moment the branch is gone. |
| **The packaged binary answered nothing at all, and the log that said so was out of reach** | With the stages bounded and named, the smoke step failed in thirty minutes instead of six hours, and the annotations said why: **five cases in a row burned their entire 300 s budget**. The first of those cases is `--version`, so the fault is not in the browser, the capability map or the dialogs — it is below the Python, in the bundle or its bootloader. Two things follow. The diagnostics moved into **annotations**, because a job log lives on a blob host that is not reachable from wherever a failure is being diagnosed while annotations come back through the ordinary API — a build whose only explanation sits behind an unreachable URL has no explanation. And the job gained a **control step** that asks the *unfrozen* source the same three questions, because "the code hangs" and "the bundle hangs" need opposite fixes and one step's timing cannot tell them apart. |
| **The bundle was built from a script that cannot be run as a script** | PyInstaller runs the file named in `Analysis` as a top-level module **with no parent package**, and the spec named `phormi_desktop/__main__.py` — whose first line of substance is a relative import. So the packaged binary raised `ImportError: attempted relative import with no known parent package` before reaching argv, and answered nothing at all, while `python -m phormi_desktop`, the 115 tests and the runner's control step all worked: none of them runs that file as a script. The fix is `desktop/launcher.py`, an entry script outside the package that imports it by name — and that also catches a failure to import the package, since the frame that reports such a failure cannot live in the module that failed. The defect is reproducible on any platform in milliseconds with `python3 phormi_desktop/__main__.py`, so it is now a test rather than a three-cycle investigation on a Windows runner. |
| **The packager had its own modal dialog, and nothing this app does could decline it** | `disable_windowed_traceback=False` is PyInstaller's default, and in a `console=False` build it answers an unhandled exception with a **message box that waits for a person**. That is the same defect `notify.py` exists to avoid, one layer down, and `PHORMI_NO_DIALOG` cannot reach it because the dialog is the packager's rather than the app's. It explains everything the run showed: a binary that answered nothing at all, not even `--version`, because an exception during import never reaches argv — and a 12.4 MiB bundle, so slow extraction was never the explanation. The control step is what localised it: the *unfrozen* source answered all three questions correctly on the same runner, so the fault was in the packaging and not in the code. Tracebacks are now an exit code and text on stderr, which the smoke runner captures and annotates, and the entry point's last frame reports an uncaught error as a sentence instead of letting one escape — while still re-raising an exit the app asked for. |
| **A dead binary was asked all fifteen questions** | If it cannot answer `--version` it will not answer the fourteen harder ones either, so the smoke stage stops after two consecutive cases that gave no verdict — seventy more minutes of identical timeouts is not diligence. And it reports how many cases it **asked**, not how many it planned: `ran=15 failed=2` reads as "thirteen passed", which is the one thing a build log must never imply. |
| **A suite failure on Windows that could not be named, and still cannot be explained** | The Windows job failed at "Run the desktop suite" and all it could say was `Process completed with exit code 1`, while the same suite passed on ubuntu minutes earlier. Every other stage had been given an annotation channel after the smoke failures; this one was left saying nothing, so it named its verdict and its failing tests — capped at eight, because a step keeps its first ten annotations and an uncapped list crowds out the count. It also states the child's encoding as UTF-8 instead of inheriting it, since a Windows runner prefers cp1252 and the suite deliberately carries a search vector with an emoji in it. **The next run passed, and the encoding is the only behavioural change between the two — but that is not proof of cause.** The suite passes locally with its output forced to cp1252, so the write that died on the runner has not been reproduced, and this document does not claim to know it. What is proven is the part that matters: the stage that could not name its failure now can. |
| **The product could only be had from behind a login, and was not an installed application** | The Windows build produced an artifact: correct, smoked sixteen ways, and reachable only by signing in to Actions and downloading a zip — which is how it reached a laptop on a flash drive, and why it arrived as a loose `.exe` in a folder with no Start Menu entry, no version Windows could show and no way to uninstall it. There is now an installer. `desktop/installer/PhormiDesktop.iss` is compiled by Inno Setup, which the runner image already carries, into `PhormiDesktop-Setup.exe`; it installs per-user so it asks for no administrator, puts Phormi in the Start Menu with the uninstall beside it, appears in Windows' installed applications with a name, a publisher, the product icon and the version from `phormi_desktop/version.py`, runs Microsoft's WebView2 bootstrapper only on a machine that has no runtime and waits for it, refuses Windows 7 and 8 where there is nothing to render with, and leaves `%APPDATA%\Phormi` alone when it uninstalls, because that folder is the user's environments and not the program's. `desktop/build_installer.py` then installs it silently on the runner and asserts eleven things about the result, ending with a file written into the user's data folder before the install and still there after the uninstall. A `publish-installer` job on `main` publishes it as a GitHub Release with its SHA-256, so it can be downloaded without an account. Still unsigned: SmartScreen will warn, and signing needs a certificate this repository does not have. |
| **Two guards that were weaker than they looked, found by fixing a leak** | The teeth runner left about 96 scratch directories behind on every run. Not from carelessness: a guard registers its cleanup with `atexit`, several injections exist precisely to remove that registration, and a child killed on a timeout never runs `atexit` at all — SIGKILL has no cleanup hook. Whoever kills the children now reclaims what they drop, spares anything that was already there, and prints the count. Writing that exposed two guards that had been passing without proving anything. The audit's cleanup pin only checked that the phrase `atexit.register(shutil.rmtree` appeared *somewhere* in the tool, so the moment a second cleanup existed, deleting every other one still passed; it now counts real directories made against real cleanups registered, counted from the syntax tree because both tools quote the very needles they forbid and a quoted needle is not a directory. And a pin that matches source text cannot tell a reclaim from one that deletes nothing — that injection survived until the pin was made to *run* the function against a folder the audit owns and check what came back. |
| **The replica opened onto a page that does not exist** | `START_PAGE` was `https://phormi.app/start` — a domain that appears nowhere in the Android app and resolves to nothing. The phone's start page is a *layout in the APK* (`activity_start_page.xml`): logo, "Phormi", "A little more room to explore.", a search box, Quick Access. So the packaged browser's first act on a real laptop was to fail to load something, and it read as a browser that could not browse. It is now `start_page.py`, rendered as local markup in the brand's own palette from the same `colors.xml` the bar uses. It carries **no bridge**, because pywebview exposes `js_api` to every page a window ever loads and a window that will hold somebody else's website must not be able to reach `delete_selected_environment` from it — so its Quick Access tiles are plain links and the pages on them are kept from the bar, which does have one. |
| **A frameless bar with no way to minimise, maximise or close it** | The control window is `frameless=True`, so Windows draws no title bar, and the only control in it was a text button labelled "Close". A person running it on a laptop could not minimise the application, could not maximise a page, and could not find the ✕ every other window on the screen has. The bar now carries `– □ ✕` where a Windows user looks for them: minimise takes the bar down **with** the pages, since minimising only the page leaves a strip floating over whatever was minimised to; maximise grows the page and leaves the bar alone, because the bar is a fixed strip and maximising it would cover the page it drives; and the same button gives the size back. Plus a start-page button and a star that keeps the current page on it. |
| **A green build threw away the one line that said it was green** | A step keeps its **first ten annotations**. The smoke step emitted eighteen, and the eight that were dropped were the last seven case verdicts and the summary — so on a passing run the only line stating that the artifact is any good was the first thing lost, and what survived was the least useful. Per-case successes now go to the job log, which has no such limit and which nobody reads on a green build; annotations carry the verdict and the failures, and eighteen became four. And because a stage can now be *read* as complete when it is not, `smoke` reports what it asked **and** what it planned, and the build fails if the first is smaller than the second while nothing failed. |
| **The guards eventually broke the filesystem they ran on** | Each test needs a profile root and each audit a scratch directory, and none of them removed it. 65 006 accumulated in one session, and ext4 refuses to create another subdirectory once a parent holds 65 000 — after which `mkdtemp` raises `OSError: Too many links`, the audit reports failure and the suite reports 70 errors, **with nothing wrong in either**. A guard that fails for a reason other than the code is worse than no guard, so the cleanup is pinned: tests make their directories through one `scratch()` helper that registers its own removal, and a bare `mkdtemp` in a test file is forbidden. |
| **A hung stage could not be named** | One step ran everything, so all the API could say was "the build step". It is four steps now — suite, build, smoke, bundle — each with its own ceiling, because per-step start and end times are readable from the API even when the log archive host is not, which is how this was diagnosed in the first place. Each smoke case is also announced *before* it runs, so the last line of a log names the case that never came back. |
| **A packaged binary would have been "verified" by reading its output** | It is verified by exit code and by effects on disk, because a smoke test that greps a windowed binary's output is a smoke test that always passes: 15 checks, including a private window refused on `mshtml`, `wkwebview`, `qt` and `cef` with nothing created, a profile deleted by its own process, and the default environment surviving a delete asked for by hand. A crash is neither a pass nor a refusal and is reported as such. `build_exe.py --skip-build` with no binary present exits non-zero, and CI asserts that it does, so the smoke stage cannot silently detach from the artifact. |

New and changed tests: `desktop/tests/` — `test_policy_parity.py` (30 checks over the four vector
tables), `test_browser.py` (57 checks over tabs, geometry, environments, deletes, Ghost, the
settings file and the chrome-page state, against a recording backend in `fake_backend.py`),
`test_entry_point.py` (24 checks over the flags, the refusals and the reporting fallbacks) — plus
`PhormiDesktopParityTest.kt` (14 checks) on the Android side, all running on a plain JVM or a plain
Python with no display, no webview and no packaging. `tools/audit_desktop_exe.py` is the twelfth
audit and the only one that imports what it guards: it asks the capability map, the session, the
settings writer and the encoder questions rather than only looking for strings, so a construct that
is kept but gutted still fails.

What no CI job can prove is that a real window opens — the Windows runner has no interactive
desktop, and a GUI launch that hangs is worse than a check that is missing. The windowed path is
verified against the recording backend instead, and running the `.exe` on a real machine stays a
human step. The artifact is unsigned, so SmartScreen will warn; signing needs a certificate this
repository does not have. There is an installer now, and the build installs it, uses it and
uninstalls it on the runner rather than only compiling it.

**Teeth-tested against 142 injected defects**, all caught: every claim above was broken in the tree
— a bundled engine given capabilities, WKWebView claimed to be private, a renderer string
misspelled, an unknown webview guessed at, a suppressed report still offering a modal dialog, the smoke runner leaving that dialog switched
on, a spawned window handed its parent's environment unchanged, a timed-out child killed while its
grandchild kept running, PyInstaller given a budget that never ends, the suite put back in-process
where no timeout can reach it, a onefile binary handed a pipe to hold open, the build and the smoke
merged back into one unnamed step, the smoke step's ceiling deleted, a cleanup registration removed from one temp directory while its neighbours kept theirs, a reclaim
that found the directories and deleted none of them, a reclaim that swept directories belonging to
another run, an installer that asks for an administrator, one that leaves no Start Menu entry, one
that will sit on a Windows with nothing to render with, one that reports success while the renderer
is still downloading, one whose uninstaller takes the user's environments with it, a bootstrapper
whose signature nobody checks, an installer that is built and then not published, a release
published from a pull request, a superseded commit left holding the runner, every commit built twice because the
push trigger named a working branch as well as `main`, a binary that never answers still asked all
fifteen questions, a smoke count that reported the plan instead of the work, an annotation carrying
a binary's output unescaped, a launched binary inheriting the runner's stdin, the control
step deleted, the control asking the module rather than the frozen entry point, a per-case success
crowding out the verdict, a short stage allowed to report success, a traceback turned
back into a modal dialog, the last frame raising instead of
reporting, an exit the app asked for swallowed by that frame, the packaged entry point wired
straight to `main`, the control step left failing for passing, and a wrong verdict reported without
what the binary said, a private session writing its
tab list, a window created
before the session was asked whether it may exist, a delete that stopped consulting the plan, the
omnibox hard-coding an engine and then abandoning the shared navigation rule, a named environment
started in private mode, MSHTML handed a folder it cannot read, a non-web target carried into a
private window, a private session writing settings, an unknown engine stored, settings moved inside
the profiles, a standing choice naming Default honoured, `forget(None)` reporting success, the
private directory joined locally instead of asked of the guard, an environment folder created before
its name was refused, a restored session erased underneath itself, the encoder replaced by Python's
quoter, a `javascript:` URL turned into a navigation, an engine dropped from the table, the fallback
engine moved, a closing window erasing files the webview still holds, the entry point printing
instead of reporting, the dialog offered where a console exists, `--renderer` leaking into a spawned
command line, a vector table going missing, the non-ASCII queries corrupted to `?`, the Kotlin
parity suite deleted and then blinded to one table, the `.exe` given a console, the platform modules
left out of the bundle, a bundled engine allowed back in, the build skipping the suite, a failed
smoke check demoted to a notice, a crash counted as a verdict, the `.exe` built on Linux, the binary
unpublished, the workflow no longer gating pull requests, this audit unwired from code quality, and
both documents losing the sentences they are pinned on. Detection meant "not green" — the audit or
the suite failing — and the tree was restored byte-identically after each injection, verified with
`filecmp` on every mutated path including the three that delete a file. The runner is committed as
`tools/teeth_desktop_exe.py` rather than kept as a scratch script, so the number above is a claim
anybody can repeat — and the audit fails if the runner disappears, if its injection count drops
below 50, or if any workflow runs it, because a tool that edits the tree on purpose must never be
wired into a build.

Committing it found the last defect, and it was in the teeth test itself. A syntax error in the
audit — a regex whose escaping ate a quote — made every injection look caught, and the runner
reported **54 of 54** against a tree that could not even be parsed. A teeth runner whose baseline is
already red is not a weak guard, it is a *false* one: it prints the most reassuring number it has.
So the runner now runs both guards against the clean tree first and refuses to start if either
fails, and the audit pins that refusal. The refusal was then verified by breaking the audit on
purpose and watching the runner decline — a guard nobody has seen fire is a guard nobody can trust.
The runner also reports an injection it could not apply as loudly as a survivor, which is how a
drifted anchor in `session.py` was caught rather than quietly scored as a pass.

Six survivals in the first run were the guards' fault, not the injections', and all six are matched
in place now: pins that matched a token *anywhere* in a file — the private directory's guard and the
environment name's guard were both still named in a docstring after the call was deleted,
`console=False` was still asserted in the spec's own prose after the flag became `console=True`,
`run_suite()` still existed as a definition after the build stopped calling it,
`actions/upload-artifact` still matched after the version was downgraded to one that does not exist,
and the prototype section still named its folder after it stopped saying it is not what ships. Two
more injections could not be applied at all — the corrupted-`café` case matched 33 times in the
vector table, the blinded Kotlin suite matched four — so the runner now distinguishes "replace this
one place" from "replace everywhere", and reports an anchor it could not find as loudly as a
survivor, because an injection that never ran is not a guard that held.

A later round found one more of the same species, in a pin added *for* a survivor: the smoke
runner's no-dialog promise was pinned by the variable's name, so setting it to `"0"` — one of
`notify`'s off-values — passed the pin while leaving the dialog switched on. It is pinned by value
now, and by order, because a promise set after the binary starts is a promise about nothing. That is
the lesson these runs keep teaching: a pin on a name is a pin on a comment, and the only pins that
hold are the ones matching the construct where it lives.
