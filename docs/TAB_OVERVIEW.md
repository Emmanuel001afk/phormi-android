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

The group manager shows color, live tab count, note and host previews. Empty groups remain available for adding tabs. Closed tabs are pruned when the browser closes tabs and when the overview/group manager reloads a non-empty snapshot.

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
- The optional bottom layer remains **48dp**, carries Back/Forward only, and is off by default.
- Android status/navigation bars are system UI and are not included in app-toolbar heights.

## Validation

```bash
python3 tools/audit_tabs.py
python3 tools/audit_project.py
gradle testDebugUnitTest
gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.TabOverviewSmokeTest
```

JVM checks cover what a refused resume leaves behind, how the two addresses are matched, and which page starts do and do not end a resume (`PhormiTabResumePolicyTest`).

Device checks cover ordered sections, stale-title repair, filtered bulk selection, distinct layout persistence, immediate URL snapshots, phone Home visibility and compact toolbar height.
