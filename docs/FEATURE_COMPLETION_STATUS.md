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
