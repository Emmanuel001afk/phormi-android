# Tab overview, layouts and groups

## Three genuinely different layouts

The overview no longer inflates one card for every mode:

- **List** — compact 64dp rows: monogram, one-line title, short host, inline group/close actions. Built for scanning many tabs quickly.
- **Grid** — dense tiles: larger monogram, two-line title, host/status, 2 columns on phones, 3 on small tablets, 4 on wide screens. Falls back to one column for large text.
- **Cards** — horizontal carousel: wider cards with a group color band, full address, status and explicit Group/Close/More actions. Built for focused review.

All three preserve sections, search, selection and group state. Side margins are 12dp; list gaps are 6dp and grid/card gaps are 8–10dp. The overview header is 52dp, search 44dp, layout row 40dp and footer 56dp, so more of the screen is actual tabs.

## Sections

1. **Current tab** — the active destination, highlighted with an accent border.
2. **Ghost tabs** — private tabs when present.
3. **Named groups** — in group-manager order, with color, collapse, open and manage controls.
4. **Other tabs** — ungrouped websites.
5. **New tabs** — destinations that have not been started.

Each tab appears once. Search matches title, address, host, group and environment. **Select all** applies only to visible results; collapsed group members are not selected accidentally.

## Grouping system

Groups are persisted by tab ID and support:

- name, task note and one of six colors;
- collapse/expand from the overview section header;
- group filter chips in the overview;
- assign one tab or bulk-assign selected tabs;
- remove one or many tabs from a group;
- add/remove members from a checkbox picker in the group manager;
- open the first live tab in a group;
- close all live tabs in a group;
- reorder groups up/down;
- delete a group without closing its tabs;
- automatic pruning of closed tab IDs.

The group manager shows color, live tab count, note and host previews.

### Groups in the browser, not only in the manager

All of the above was already true, and none of it was visible while browsing: exactly one
behaviour consulted a group - the three-finger swipe - so a grouped tab and an ungrouped tab
were pixel-identical, and a group could only ever shrink. The browser now carries its groups:

- **The identity row** under the address bar names the active tab's group (`▦ Research`), in
  that group's own color, and says how many tabs it holds. Tapping it acts on this tab: move
  it to another group, remove it from this one, close the whole group, or open the group
  manager. It is hidden when the tab is in no group, and the whole row is `gone` while the
  environment badge is hidden too, so an ordinary tab shows no extra chrome at all.
- **Tab chips wear a ring** in their group's color on wide screens, where the strip exists,
  and a screen reader gets the group name spoken - a 30dp chip has an icon, a title and a
  close button already, so a color is what fits.
- **A tab opened from a page joins the group of the page it came from**: `window.open` and
  `target=_blank`, a link opened in a new tab or a background tab, an object anchor, the same
  page duplicated into a split pane, and a tab the page asks for through the bridge. An
  explicit **New tab** joins nothing - it is a fresh start, and dragging every new tab into
  whatever group happened to be active would make groups meaningless. A Ghost tab never joins
  one, because it is forgotten when it closes and a group outlives it.
- **The three-finger swipe wraps.** It used to index one past the end of the group and do
  nothing, so the last member was a dead end that read as a broken gesture. It also built a
  group manager per tab and re-parsed the stored groups inside the touch handler; it now reads
  a snapshot the browser already holds. A group holding only the active tab falls back to
  every tab rather than cycling a pool of one.

### Names, husks and the retired URL membership

A group name that cannot be used is refused **with the reason** - blank, longer than 40
characters, or a case-insensitive clash - instead of being silently rewritten into a second
indistinguishable `New group`.

Closed tab IDs are pruned when the browser closes tabs and when the overview or group manager
reloads a non-empty snapshot. A group whose **last** tab closed is **retired** with it: an
empty group is a filter chip that empties the screen and a badge nobody can reach. Two cases
are deliberately kept - a group that has **never held a tab** is waiting for its first member,
which is the normal way to build one, and nothing is retired when the caller knows no live
tabs at all, because an empty live set means "not loaded yet" rather than "every tab closed".
For the same reason the overview offers filter chips only for groups that have a tab to show;
a group with none still lives in the group manager, where tabs can be added to it.

Membership is by tab ID only. The manager also kept a parallel list of member **URLs** from an
earlier build, with four methods to add, move, remove and look up by URL that nothing called,
and it rewrote that list on every save. It is gone: a tab that navigates stays in its group,
which URL membership could never guarantee.

## URL/title regression

A new WebView can report `about:blank` before the requested website commits. The browser records the requested destination before `loadUrl`, keeps the last committed navigation authoritative over that temporary blank value, and repairs stale `New Tab` titles from the host. Opening the overview flushes the snapshot immediately. Returning Home explicitly resets the destination, so Home is still a real blank tab.

## Memory and blank tabs

A tab that comes back empty means its renderer was discarded while the user was still
using it. Phormi now applies a **10-minute grace window** before any page can be
suspended, on top of the existing protection list (active tab, split panes, AI work,
device access, private tabs, local search results, playing media, unsaved edits).
Discarding still snapshots navigation state and scroll position, and restoring puts
both back.

## A refused page is not a closed tab

Bringing a suspended tab back needs a renderer and a page request, and either can be
refused: the user cancels the cleartext warning, the network policy will not route the
address, or a site lock stays locked. A refusal used to blank the tab. The address became
`about:blank`, the title became `New Tab`, the search and its rendered results were
dropped, and because the tab then looked live and empty the next save captured that
emptiness over the navigation snapshot - so the page was lost twice over, and asking again
was impossible because there was no address left to ask about.

`PhormiTabResumePolicy` owns the two decisions now. `afterRefusal(resumingAddress,
refusedAddress)` keeps the tab suspended on its address when a resume was in progress, and
blanks a tab only for a navigation that was never a resume - an address typed into a live
tab has no page behind it, so that behaviour is unchanged. `endsTheResume` decides when a
page start ends the attempt: a blocked main-frame request is answered with an empty local
response and WebView reports a start for it, so that start neither ends the resume nor
drops the snapshot the page would come back from.

A tab left suspended this way keeps its address, title, search and snapshot, gives up the
renderer built for the page that never arrived (a dormant tab holds metadata only), reads
`Suspended: this address was not opened` in the tab list and diagnostics, and tells the
user "Address not opened. Tab kept suspended." Tapping the tab asks again.
`tools/audit_tabs.py` guards the shape: a refused resume must not relabel a tab as a New
tab, and must not touch its search or its snapshot.

## Browser chrome

- One top layer, **48dp** high, ordered like Chrome:
  **Back · Forward · address · Refresh · Tabs · Menu**, with Home in the menu
  (Chrome's overflow placement on phones).
- **Refresh is permanent** and becomes Stop while a page loads; it is empty and inert
  on a blank tab.
- Tab controls (Tabs, Tab overview, New tab, Close tab) are one tap away in the menu,
  which is the phone equivalent of Chrome's tab strip.
- The address field is cleared with the page. A cleared tab shows no stale URL.
- Under it, the **identity row** says who this tab is: `◎ Work` for its browsing environment
  (see [BROWSING_ENVIRONMENTS.md](BROWSING_ENVIRONMENTS.md)) and `▦ Research` for its group.
  Both are hidden in their ordinary case, and the row itself is `gone` while both are hidden.
  They are not inside the address field: a 360dp phone spends 244dp of the top row on fixed
  buttons, leaving the field about 112dp, which the URL needs more than a pill does.
- The optional bottom layer remains **48dp**, carries Back/Forward only, and is off by default.
- Android status/navigation bars are system UI and are not included in app-toolbar heights.

## Validation

```bash
python3 tools/audit_tabs.py
python3 tools/audit_project.py
gradle testDebugUnitTest
gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.TabOverviewSmokeTest
```

JVM checks cover what a refused resume leaves behind, how the two addresses are matched, and
which page starts do and do not end a resume (`PhormiTabResumePolicyTest`), and every group
decision - what a new tab joins, what the badge and the chip say, which tab a swipe moves to,
what survives a prune and what is retired, which actions the badge offers, which names are
usable (`PhormiTabGroupPolicyTest`). `PhormiTabGroupPolicy` is pure Kotlin, so all of it runs
on a plain JVM.

Device checks cover ordered sections, stale-title repair, filtered bulk selection, distinct
layout persistence, immediate URL snapshots, phone Home visibility, compact toolbar height,
group colour/order/membership persistence with husk retirement, refused group names, and the
browser naming the group of the tab it is showing.

`tools/audit_tabs.py` guards the shape: the browser must name the active tab's group on a
surface a phone shows, chips must wear their group's colour, page-born tabs must join the
opener's group while an explicit New tab does not, the swipe must ask the policy and must not
read storage inside a touch handler, a husk must be retired and a never-populated group must
not be, and the dead URL membership API must not come back.

## Network errors and `data:text/html` tabs

Phormi displays its own HTML when a page cannot be reached. Previously WebView callbacks
could overwrite the failed site's address and title with the error document's `data:` URL,
which was then persisted and shown verbatim in the tab list. The tab now keeps the failed
address while this particular error document is displayed; refresh retries the site rather
than reloading the error. Its generated document is not saved as the tab's WebView snapshot,
and a suspended error tab reloads the failed address when reopened. Error pages use an opaque
origin rather than the failed site's origin. This applies to background tabs too.

Existing data URLs may be real pages created by websites, so they remain intact and are
labelled "Local HTML page" rather than exposing the encoded contents. An old tab whose
address was already overwritten cannot reliably be recovered from an arbitrary data page;
WebView Back or browser history may still have it. Phormi does not automatically navigate
to addresses extracted from untrusted HTML.
