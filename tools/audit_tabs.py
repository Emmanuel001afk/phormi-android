#!/usr/bin/env python3
"""Source guardrails for sectioned tabs, navigation identity and compact chrome."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
RES = ROOT / "app/src/main/res"
errors = []

def read(path):
    try: return path.read_text()
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""

main = read(SRC / "MainActivity.kt")
overview = read(SRC / "TabsOverviewActivity.kt")
helper = read(SRC / "PhormiTabOverview.kt")
ns = "{http://schemas.android.com/apk/res/android}"
layout = ET.parse(RES / "layout/activity_main.xml")
nodes = {e.get(ns + "id", "").removeprefix("@+id/"): e for e in layout.iter() if e.get(ns + "id", "").startswith("@+id/")}
for name, maximum in (("top_toolbar", 48), ("bottom_toolbar", 48)):
    value = nodes.get(name, {}).get(ns + "layout_height", "")
    match = re.fullmatch(r"(\d+)dp", value)
    if not match or int(match.group(1)) > maximum:
        errors.append(f"{name} must stay <= {maximum}dp; found {value}")
if 'if (onHome || !wide) View.GONE else View.VISIBLE' in main:
    errors.append("Home must not be hidden on phones")
if "R.id.btn_go" in main:
    errors.append("the removed per-segment Go button must not come back")
if "PhormiTabOverview.navigationUrl(deferredUrl, lastKnownUrl, webView?.url)" not in main:
    errors.append("tab URL must not let a temporary about:blank erase the requested destination")
if main.count("saveTabsImmediate(true)") < 2 or "recordTabNavigation(tab, url)" not in main:
    errors.append("overview snapshots and omnibox navigation must persist tab identity immediately")
for token in ("Current tab", "Other tabs", "New tabs", "Ghost tabs"):
    if token not in helper:
        errors.append(f"missing overview section: {token}")
for token in ("PhormiTabOverview.sections", "PhormiTabOverview.filter", "item_overview_tab", "item_overview_tab_list", "item_overview_tab_grid", "item_overview_section", "PhormiTabOverview.layoutTag", "assign_group_many", "open_group", "closeInOverview(groupTabs)"):
    if token not in overview:
        errors.append(f"overview must use {token}")
# Closing from the overview must operate in place, with a live browser or a durable snapshot.
if "PhormiTabOverviewClose.close(this, ids)" not in overview:
    errors.append("overview must close tabs without finishing the activity")
close_bridge = read(SRC / "PhormiTabOverviewClose.kt")
for token in ("WeakReference<MainActivity>", "closeTabsFromOverview", "closeFromSnapshot", "edit.commit()"):
    if token not in close_bridge:
        errors.append(f"overview close bridge must support {token}")
if 'Item("close_tab", "×  Close current tab", "close_tab")' not in read(SRC / "PhormiBrowserMenu.kt"):
    errors.append("the browser quick menu must offer a close-current-tab action")
manager = read(SRC / "TabGroupManager.kt")
for token in ("assignTabs", "replaceMembers", "unassignTabs", "prune", "setCollapsed", "setColor", "fun move("):
    if token not in manager:
        errors.append(f"group manager must support {token}")
for token in ("assign_group_many", "unassign_group_many", "open_group", "close_group", "openGroupById", "closeGroupById"):
    if token not in main:
        errors.append(f"MainActivity must handle {token}")
for name in ("item_overview_tab_list.xml", "item_overview_tab_grid.xml", "item_tab_group.xml"):
    if not (RES / "layout" / name).is_file():
        errors.append(f"missing distinct layout {name}")
overview_layout = read(RES / "layout/activity_tabs_overview.xml")
for token in ("overview_group_filters", "btn_group_selected"):
    if token not in overview_layout:
        errors.append(f"overview layout must expose {token}")
overview_nodes = {e.get(ns + "id", "").removeprefix("@+id/"): e for e in ET.parse(RES / "layout/activity_tabs_overview.xml").iter() if e.get(ns + "id", "").startswith("@+id/")}
for name, maximum in (("btn_group_selected", 48), ("btn_close_selected", 40)):
    value = overview_nodes.get(name, {}).get(ns + "layout_height", "")
    match = re.fullmatch(r"(\d+)dp", value)
    if not match or int(match.group(1)) > maximum:
        errors.append(f"overview {name} must stay <= {maximum}dp; found {value}")
for name in ("PhormiTabOverviewTest.kt",):
    if not (ROOT / "app/src/test/java/com/uong/phormi" / name).is_file():
        errors.append(f"missing unit test {name}")
if not (ROOT / "app/src/androidTest/java/com/uong/phormi/TabOverviewSmokeTest.kt").is_file():
    errors.append("missing device smoke test")
for workflow in (".github/workflows/code-quality.yml", ".github/workflows/build-apk.yml"):
    if "audit_tabs.py" not in read(ROOT / workflow):
        errors.append(f"{workflow} must run audit_tabs.py")
def slice_from(text, signature, *ends):
    """A member's source, from its signature to the next one."""
    if signature not in text:
        errors.append(f"missing {signature[:52]}")
        return ""
    rest = text[text.index(signature):]
    cut = len(rest)
    for end in ends:
        found = rest.find(end, 10)
        if found >= 0:
            cut = min(cut, found)
    return rest[:cut]

# A suspended tab that is refused its page keeps the page. Blanking it lost the address, the
# title and the search, and the next save captured the empty renderer over the snapshot.
resume_policy = read(SRC / "PhormiTabResumePolicy.kt")
for token in ("fun afterRefusal", "fun endsTheResume", "REASON_REFUSED", "MESSAGE_REFUSED"):
    if token not in resume_policy:
        errors.append(f"PhormiTabResumePolicy must decide {token}")
if "var resumingUrl: String? = null" not in main:
    errors.append("a tab must remember the address it is being resumed on")
if "tab.resumingUrl = target" not in main:
    errors.append("resumeDeferredTab must mark the attempt before it requests the page")
if "PhormiTabResumePolicy.afterRefusal(tab.resumingUrl, blockedUrl)" not in main:
    errors.append("a blocked main-frame request must ask the policy before blanking a tab")
if "if (!awaitingDecision) owner?.savedState = null" not in main:
    errors.append("an empty blocked response must not drop the navigation snapshot")
if not (ROOT / "app/src/test/java/com/uong/phormi/PhormiTabResumePolicyTest.kt").is_file():
    errors.append("missing unit test PhormiTabResumePolicyTest.kt")
resumed = slice_from(main, "private fun resumeDeferredTab(tab: Tab) {", "\n    /**\n     * A resume that was refused")
if "R.string.new_tab" in resumed:
    errors.append("a refused resume must not relabel the tab as a New tab")
if "keepTabSuspended(tab, target, view, builtHere)" not in resumed:
    errors.append("a refused resume must hand the tab back suspended")
kept = slice_from(main, "private fun keepTabSuspended(", "\n    private val memoryHandler")
for token in ("tab.deferredUrl = address", "tab.lastKnownUrl = address", "PhormiTabResumePolicy.REASON_REFUSED"):
    if token not in kept:
        errors.append(f"a refused resume must keep {token}")
for forbidden in ("searchQuery = null", "lastSearchHtml = null", "savedState = null", "R.string.new_tab"):
    if forbidden in kept:
        errors.append(f"a refused resume must not destroy {forbidden}")

# --- groups are coherent: the browser says them, a new tab joins one, the gesture wraps ---
#
# Groups had a complete manager and almost no presence: one gesture was group-aware and
# nothing else was, so a grouped tab and an ungrouped tab were identical in the browser and
# a group could only ever shrink. These guards are about what the browser *shows* and what a
# new tab *joins*, which is what the plumbing-token guards above could not see.
policy = read(SRC / "PhormiTabGroupPolicy.kt")
for token in ("fun inheritedGroup(", "fun badge(", "fun chip(", "fun pool(", "fun swipeTarget(",
              "fun reconcile(", "fun actions(", "fun nameProblem(", "SWIPE_THRESHOLD_PX"):
    if token not in policy:
        errors.append(f"PhormiTabGroupPolicy must decide {token}")
if re.search(r"^\s*import android\.", policy, re.MULTILINE):
    errors.append("PhormiTabGroupPolicy must stay pure Kotlin so a plain JVM can pin it")
if not (ROOT / "app/src/test/java/com/uong/phormi/PhormiTabGroupPolicyTest.kt").is_file():
    errors.append("missing unit test PhormiTabGroupPolicyTest.kt")

# The badge a phone can see: the tab strip is wide-screen chrome, so a group that only
# showed there was invisible exactly where the user is.
if "group_badge" not in nodes:
    errors.append("activity_main.xml has no group_badge")
elif "identity_row" not in nodes or nodes["group_badge"] not in list(nodes["identity_row"]):
    errors.append("group_badge must sit on the identity_row, which a phone always shows")
chrome = read(SRC / "PhormiBrowserChrome.kt")
for token in ("val groupBadge: Boolean", "val identityRow: Boolean", "val group: String?", "val groupMembers: Int"):
    if token not in chrome:
        errors.append(f"PhormiBrowserChrome must carry {token}")
resolve = slice_from(chrome, "fun resolve(state: State): Visibility {", "\n    /**")
for token in ("groupBadge = browsing &&", "identityRow = browsing &&", "PhormiTabGroupPolicy.badge"):
    if token not in resolve:
        errors.append(f"resolve() must gate the group badge on browsing and the policy: {token}")
badge_body = slice_from(main, "private fun updateGroupBadge(", "\n    /**")
for token in ("PhormiTabGroupPolicy.badge", "R.id.group_badge", "contentDescription",
              "visibility.groupBadge", "decision.text"):
    if token not in badge_body:
        errors.append(f"updateGroupBadge() must set {token}")
if "updateGroupBadge(visibility)" not in main:
    errors.append("the chrome pass must apply the group badge")
if "R.id.group_badge).setOnClickListener" not in main:
    errors.append("the group badge must be tappable")
if "fun showGroupActions(" not in main or "PhormiTabGroupPolicy.actions(" not in main:
    errors.append("tapping the group badge must offer the actions the policy decides")
# Closing a group from a badge tap is destructive, so it counts before it confirms - the
# same rule the group screen and the environment delete already follow.
# The branch, not the file: a definition left behind would satisfy a file-wide token check
# while the action went straight back to closing without asking.
close_branch = re.search(r"PhormiTabGroupPolicy\.ACTION_CLOSE_GROUP\s*->\s*([^\n]+)", main)
if not close_branch or "confirmCloseGroup(" not in close_branch.group(1):
    errors.append("closing a group from the browser must count its tabs before it confirms")
else:
    confirm = slice_from(main, "private fun confirmCloseGroup(", "\n    /**")
    for token in ("PhormiTabOverview.countLabel(", "setNegativeButton", "closeGroupById(groupId)"):
        if token not in confirm:
            errors.append(f"the close-group confirmation must {token}")

# A tab chip wears its group's colour, and says the group to a screen reader, which the
# 30dp chip cannot fit visually.
identity = slice_from(main, "private fun refreshTabIdentity(tab: Tab) {", "\n    /**")
for token in ("PhormiTabGroupPolicy.chip(", "applyChipRing(", "chip.spokenSuffix"):
    if token not in identity:
        errors.append(f"refreshTabIdentity() must apply {token}")
ring = slice_from(main, "private fun applyChipRing(", "\n    /**")
for token in ("PhormiUiColors.groupColor", "PhormiUiColors.border", "setStroke"):
    if token not in ring:
        errors.append(f"applyChipRing() must {token}")

# Groups can only ever shrink if a tab opened from a page lands outside it, and an
# environment can only stay separate if a tab born inside it leaves it. Both follow the
# opener, so both are answered from the one id that names it.
if "inheritedFrom: Int? = null" not in main:
    errors.append("createNewTab must accept the tab it was opened from")
if "inheritGroupFrom" in main:
    errors.append(
        "the opener id must be one parameter: a separate one for the group and one for the "
        "environment is how a call site comes to pass one and forget the other"
    )
created = slice_from(main, "private fun createNewTab(url: String,", "\n    /** Record the requested destination")
for token in ("PhormiTabGroupPolicy.inheritedGroup(", "groupSnapshot.groupIdByTab", "assignTab(inheritedGroup, id)"):
    if token not in created:
        errors.append(f"createNewTab must join the opener's group: {token}")
# The identity a tab is born into is decided in the same place, from the same id.
for token in ("PhormiEnvironmentPolicy.newTabEnvironment(", "inheritedFrom?.let"):
    if token not in created:
        errors.append(f"createNewTab must decide the environment it is born into: {token}")
if "selectedTabEnvironment()" in main:
    errors.append(
        "a new tab must not inherit the environments screen's launcher target: one tap there "
        "used to decide the identity of every tab the browser opened afterwards"
    )
for site, why in (("inheritedFrom = sourceTabId", "a page that opens a window"),
                  ("inheritedFrom = contextMenuTabId", "a link opened in a new or background tab"),
                  ("inheritedFrom = source.id", "the same page opened in a second split pane")):
    if site not in main:
        errors.append(f"{why} must join its group ({site})")
if main.count("inheritedFrom = contextMenuTabId") < 2:
    errors.append("both context-menu tab actions must inherit the group, not just the foreground one")
if "contextMenuTabId = tabs.firstOrNull" not in main:
    errors.append("the context menu must record which tab it was opened on")
if re.search(r'"new_tab" -> createNewTab\(NEW_TAB_URL[^)]*inheritedFrom', main):
    errors.append("an explicit New tab is a fresh start and must not join the active group")

# The gesture: group-scoped, wrapping, and not re-parsing the stored groups per tab.
gesture = slice_from(main, "override fun dispatchTouchEvent(", "\n    private fun showNavigationLens()")
if "PhormiTabGroupPolicy.swipeTarget(" not in gesture:
    errors.append("the three-finger swipe must ask the policy which tab to move to")
if "SWIPE_THRESHOLD_PX" not in gesture:
    errors.append("the three-finger swipe must use the policy's threshold")
if "TabGroupManager(" in gesture:
    errors.append("the three-finger swipe must not read the stored groups inside a touch handler")
if "groupSnapshot.groupIdByTab" not in gesture:
    errors.append("the three-finger swipe must use the groups the browser already holds")
if "fun refreshGroupLabels(" not in main or "TabGroupManager(this).snapshot()" not in main:
    errors.append("the browser must read the groups once, not per surface")

# A group whose last tab closed is retired; one that never held a tab is not.
pruned = slice_from(manager, "fun prune(knownTabIds: Collection<Int>) {", "\n    fun groupForTab(")
if "PhormiTabGroupPolicy.reconcile(" not in pruned:
    errors.append("prune must ask the policy what survives and what is retired")
if "liveTabIds.isEmpty()" not in policy:
    errors.append("retirement must not act when the caller knows no live tabs at all")
if "storedTabIds.isNotEmpty()" not in policy:
    errors.append("a group that never held a tab must not be retired")

# The legacy URL membership API is gone: ids are the only membership, so a page that
# navigates cannot silently leave its group.
for dead in ("legacyUrls", "fun groupFor(url", 'put("urls"', "fun assign(id: String, url: String)"):
    if dead in manager:
        errors.append(f"the group manager must not keep the dead URL membership API: {dead}")
if "assignTab(groupId, tabId," in main:
    errors.append("MainActivity must not pass a URL into assignTab")

# A name that cannot be used is refused with the reason, in every place one is typed.
if "fun create(name: String, color: Int? = null): Group?" not in manager:
    errors.append("creating a group must be able to fail")
# Each entry point has to ask on its own account: a file-wide token check passes while one
# of them silently accepts any name, because the other one contains the token.
for signature, end, label in (
    ("fun create(name: String, color: Int? = null): Group? {", "\n    /**", "create()"),
    ("fun rename(id: String, name: String): String? {", "\n    fun setTaskNote(", "rename()"),
):
    body = slice_from(manager, signature, end)
    if "PhormiTabGroupPolicy.nameProblem(" not in body:
        errors.append(f"{label} must ask the policy before accepting a name")
for screen in (SRC / "TabGroupsActivity.kt", SRC / "TabsOverviewActivity.kt"):
    if "PhormiTabGroupPolicy.nameProblem(" not in read(screen):
        errors.append(f"{screen.name} must say why a group name was refused")
# The overview lists tabs, so it offers only groups that have one to show.
if "filterableGroups" not in overview:
    errors.append("the overview must not offer a filter chip for a group with no tabs")
filters = slice_from(overview, "private fun renderGroupFilters() {", "\n    private fun renderTabs(")
if "filterableGroups" not in filters:
    errors.append("renderGroupFilters() must offer only groups that have tabs")

TAB_DOC = read(ROOT / "docs/TAB_OVERVIEW.md")
for phrase in (
    "identity row",
    "joins the group of the page it came from",
    "wraps",
    "retired",
    "never held a tab",
    "BROWSING_ENVIRONMENTS.md",
    "PhormiTabGroupPolicy",
    "audit_tabs.py",
):
    if phrase not in re.sub(r"\s+", " ", TAB_DOC):
        errors.append(f"docs/TAB_OVERVIEW.md must state {phrase!r}")

if errors:
    print("PHORMI TABS AUDIT: FAIL")
    for error in errors: print(" -", error)
    sys.exit(1)
print(
    "PHORMI TABS AUDIT: PASS (sections, distinct layouts, durable URL/title identity, a refused "
    "resume keeps its page, compact chrome, phone Home, groups the browser names and a new tab "
    "joins, a swipe that wraps, a husk retired)"
)
