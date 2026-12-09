#!/usr/bin/env python3
"""Source guardrails for browsing environments: one identity, one list, one answer.

A browsing environment is a named WebView profile with its own cookies and logins, so
the cost of a wrong answer is acting on a page under an identity the user did not mean.
The feature worked before this guard existed, but every answer about it was computed in
the screen that needed it: two screens built their own environment list and disagreed
about trimming and ordering, nothing in the browser said which environment was open,
a delete asked the platform and reported its refusal instead of counting the tabs that
still belonged to the environment, and the URL launcher prefixed `https://` onto
everything - which broke a LAN box on port 8080, dropped an uppercase scheme, and
turned a typed phrase into a dead host.

Each check below is one of those, so a build that stops answering them is a build that
has quietly gone back to guessing.
"""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
TEST = ROOT / "app/src/test/java/com/uong/phormi"
RES = ROOT / "app/src/main/res"
DOC = ROOT / "docs/BROWSING_ENVIRONMENTS.md"
errors = []


def read(path):
    try:
        return path.read_text()
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def code(text):
    """Source without its comments, so a docstring quoting a retired shape is not read as code.

    A `//` inside a string literal is not a comment - the launcher rules here are built
    out of them - so a `//` preceded by `:` is kept.
    """
    without_blocks = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    return re.sub(r"(?<!:)//[^\n]*", "", without_blocks)


def function_body(text, signature):
    """The brace-delimited body of a function, or "" when the signature is absent.

    A fixed-size window is not enough: it runs past the function into the next one and
    reads a neighbour's legal code as this function's mistake.
    """
    start = text.find(signature)
    if start < 0:
        return ""
    brace = text.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[brace:index + 1]
    return text[brace:]


def member_text(text, signature):
    """A class member's whole declaration, brace body or expression body alike.

    `function_body` is wrong for `fun x(): String = ...`: the first brace after the
    signature belongs to a lambda inside it, so the check would read the lambda as the
    member. Members are separated by their indentation, which is a real boundary.
    """
    start = text.find(signature)
    if start < 0:
        return ""
    boundaries = [
        text.find(marker, start + len(signature))
        for marker in ("\n    private ", "\n    /**", "\n    fun ", "\n    @", "\n    internal ")
    ]
    ends = [index for index in boundaries if index >= 0]
    return text[start:min(ends)] if ends else text[start:]


def initializer_block(text, start):
    """The brace-delimited block that follows `start`, or "" when there is none."""
    brace = text.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[brace:index + 1]
    return text[brace:]


policy_path = SRC / "PhormiEnvironmentPolicy.kt"
manager_path = SRC / "PhormiEnvironmentManager.kt"
activity_path = SRC / "TabEnvironmentActivity.kt"
chrome_path = SRC / "PhormiBrowserChrome.kt"
network_path = SRC / "PhormiNetworkPolicy.kt"
main_path = SRC / "MainActivity.kt"

policy = read(policy_path)
manager = read(manager_path)
activity = read(activity_path)
chrome = read(chrome_path)
network = read(network_path)
main = read(main_path)
policy_code = code(policy)
activity_code = code(activity)
main_code = code(main)
network_code = code(network)

# --- the decisions live in one pure object ----------------------------------------
if not policy_path.is_file():
    errors.append("PhormiEnvironmentPolicy.kt is missing")
for forbidden in ("import android", "import androidx"):
    if forbidden in policy:
        errors.append(f"the environment policy must stay JVM-testable: {forbidden} import found")
for token in ("fun environments(", "fun rows(", "fun refusal(", "fun badge(", "fun nameProblem(",
              "fun expired(", "fun adoptMissing(", "fun lastUsedLabel(", "fun summary(",
              "fun newTabEnvironment(", "fun deletePlan(", "fun platformFailure(",
              "const val EXPIRY_DAYS", "const val MAX_NAME_LENGTH"):
    if token not in policy_code:
        errors.append(f"environment policy must decide {token}")

# --- one list of environments, not one per screen ----------------------------------
# The defect: MainActivity built its own list (untrimmed, Default sorted into the
# middle) beside the manager's, so the same profile appeared differently in each.
if "getAllProfileNames" in main_code or "ProfileStore" in main_code:
    errors.append("MainActivity must not enumerate WebView profiles; PhormiEnvironmentManager.list() is the only list")
if "PhormiEnvironmentPolicy.environments" not in code(manager):
    errors.append("PhormiEnvironmentManager.list() must delegate to PhormiEnvironmentPolicy.environments")
enumerate_allowed = {"PhormiEnvironmentManager.kt", "GhostActivity.kt", "PhormiSecurityCenterActivity.kt"}
for path in sorted(SRC.rglob("*.kt")):
    if "getAllProfileNames" in code(read(path)) and path.name not in enumerate_allowed:
        errors.append(f"{path.name} enumerates WebView profiles; only {sorted(enumerate_allowed)} may")
# The two other readers have a different job (deleting ghost profiles, clearing site
# data). Neither may grow into a second ordered environment list.
for name in ("GhostActivity.kt", "PhormiSecurityCenterActivity.kt"):
    text = code(read(SRC / name))
    if "getAllProfileNames" in text and "compareBy(String.CASE_INSENSITIVE_ORDER)" in text:
        errors.append(f"{name} must not build its own ordered environment list")

# --- the stored keys are named in one place ----------------------------------------
if '"phormi_environment_meta"' in "\n".join(
    read(p) for p in SRC.rglob("*.kt") if p != manager_path
):
    errors.append("the environment metadata prefs must be named only in PhormiEnvironmentManager")
for path in sorted(SRC.rglob("*.kt")):
    if path == manager_path:
        continue
    for line in code(read(path)).splitlines():
        # MenuActivity's ACTION_TAB_ENVIRONMENT is an intent action, not a prefs key.
        if '"tab_environment"' in line and "ACTION_TAB_ENVIRONMENT" not in line:
            errors.append(f"{path.name} hardcodes the environment selection key")
if "getSharedPreferences" in activity_code:
    errors.append("the environments screen must read the session through PhormiEnvironmentManager, not open prefs itself")
for token in ("fun openProfiles(", "fun selectedEnvironment(", "fun selectEnvironment(", "fun lastUsed("):
    if token not in code(manager):
        errors.append(f"PhormiEnvironmentManager must expose {token}")
# Creation must date the environment: an undated one can never satisfy the 30-day
# promise the screen makes, and never be retired either.
if "touch(" not in function_body(code(manager), "fun ensure("):
    errors.append("ensure() must date the environment it creates")

# The browser used to create a profile named Ghost in its own directory and could never delete
# it: the rule that protects the name refused, the screen excludes Ghost from its list, and Ghost
# mode has run in its own data directory since. Creating it is gone; what an upgrade left behind
# still has to go.
legacy = function_body(code(manager), "fun retireLegacyGhostProfile(")
if not legacy:
    errors.append(
        "PhormiEnvironmentManager must retire the Ghost profile an earlier build left in the "
        "browser's own directory: nothing lists it and nothing else can delete it"
    )
else:
    if "deleteProfile(" not in legacy or "GHOST_ENVIRONMENT" not in legacy:
        errors.append("retireLegacyGhostProfile must delete the Ghost profile and only that one")
    # Named calls, not the word: the function wraps three of them, so a check for `runCatching`
    # passes with the one that matters - the delete, which throws for a profile in use - bare.
    for wrapped in ("runCatching { store.allProfileNames }", "runCatching { store.deleteProfile("):
        if wrapped not in legacy:
            errors.append(
                f"retiring the leftover profile must survive the WebView refusing ({wrapped}): a "
                "profile in use cannot be deleted or even enumerated, and start-up is not the "
                "place to find that out"
            )
cleanup = function_body(code(manager), "fun cleanupExpired(")
if "retireLegacyGhostProfile()" not in cleanup:
    errors.append("the leftover profile must be retired on the same throttled pass that retires idle ones")
if re.search(r"ensure\(\s*GHOST_PROFILE_NAME|ensure\(\s*GHOST_ENVIRONMENT", main_code):
    errors.append(
        "MainActivity must not create a Ghost profile: Ghost mode runs in its own data directory, "
        "so the profile was storage nothing used and nothing could remove"
    )
if "delete(GHOST_PROFILE_NAME)" in main_code:
    errors.append(
        "MainActivity must not try to delete a Ghost profile: the policy protects the name, so "
        "the call could only ever fail"
    )

# --- the browser says which environment is open ------------------------------------
layout = read(RES / "layout/activity_main.xml")
try:
    root = ET.fromstring(layout)
except ET.ParseError as exc:
    errors.append(f"activity_main.xml does not parse: {exc}")
    root = None
if root is not None:
    ns = "{http://schemas.android.com/apk/res/android}"
    found = {}
    for element in root.iter():
        identity = element.get(ns + "id")
        if identity in ("@+id/identity_row", "@+id/environment_badge", "@+id/group_badge",
                        "@+id/url_toolbar", "@+id/tab_strip"):
            found[identity] = element
    row = found.get("@+id/identity_row")
    badge = found.get("@+id/environment_badge")
    field = found.get("@+id/url_toolbar")
    strip = found.get("@+id/tab_strip")
    if row is None:
        errors.append("activity_main.xml has no identity_row")
    else:
        # A sibling of the top toolbar, not a pill inside the address field: on a 360dp
        # phone the top row's fixed buttons take 244dp and leave the field about 112dp,
        # which the URL needs more than a badge does. Being a direct child of the root
        # LinearLayout is what makes it a phone-visible surface at all - the tab strip
        # is wide-screen only, so a badge there would be invisible where the mistake
        # (posting from the wrong account) actually happens.
        if row not in list(root):
            errors.append("identity_row must be a direct child of the root layout, beside top_toolbar")
        if row.get(ns + "visibility") != "gone":
            errors.append("identity_row must be gone until an identity has something to say")
        if row.get(ns + "orientation") != "horizontal":
            errors.append("identity_row must lay its badges out in one row")
    if badge is None:
        errors.append("activity_main.xml has no environment_badge")
    elif row is None or badge not in list(row):
        errors.append("environment_badge must be a direct child of identity_row")
    else:
        for attribute, expected in (("visibility", "gone"), ("clickable", "true"), ("singleLine", "true")):
            if badge.get(ns + attribute) != expected:
                errors.append(f"environment_badge must have {attribute}={expected}")
        if not badge.get(ns + "maxWidth"):
            errors.append("environment_badge must cap its width so a long name cannot push the group badge off the row")
        if badge.get(ns + "background") != "@drawable/bg_environment_badge":
            errors.append("environment_badge must use @drawable/bg_environment_badge")
    # Neither identity may live in the address field it would squeeze or in the strip a
    # phone never shows.
    for name, element in (("url_toolbar", field), ("tab_strip", strip)):
        if element is None or row is None:
            continue
        for bad in ("@+id/environment_badge", "@+id/group_badge", "@+id/identity_row"):
            if found.get(bad) is not None and any(
                child.get(ns + "id") == bad for child in element.iter()
            ):
                errors.append(f"no identity badge may sit inside {name}")
if not (RES / "drawable/bg_environment_badge.xml").is_file():
    errors.append("bg_environment_badge.xml is missing")

chrome_code = code(chrome)
if "val environmentBadge: Boolean" not in chrome_code:
    errors.append("PhormiBrowserChrome.Visibility must expose environmentBadge")
resolve = function_body(chrome_code, "fun resolve(")
if "environmentBadge" not in resolve or "PhormiEnvironmentPolicy.badge" not in resolve:
    errors.append("resolve() must gate environmentBadge on PhormiEnvironmentPolicy.badge")
if not re.search(r"environmentBadge\s*=\s*browsing\s*&&", resolve):
    errors.append("environmentBadge must require browsing, so it hides with the address field")
if "val environment: String?" not in chrome_code or "val environmentSupported: Boolean" not in chrome_code:
    errors.append("PhormiBrowserChrome.State must carry the environment and whether it is supported")

if "fun activeEnvironmentName(" not in main_code:
    errors.append("MainActivity must derive the badge from the active tab")
else:
    active = member_text(main_code, "fun activeEnvironmentName(")
    if "activeTabId" not in active or "profileName" not in active:
        errors.append("the badge must report the active tab's own environment, not the setting for new tabs")
badge_body = function_body(main_code, "fun updateEnvironmentBadge(")
if not badge_body:
    errors.append("MainActivity must apply the badge in updateEnvironmentBadge()")
else:
    for token in ("PhormiEnvironmentPolicy.badge", "R.id.environment_badge", "contentDescription",
                  "decision.text", "visibility.environmentBadge"):
        if token not in badge_body:
            errors.append(f"updateEnvironmentBadge() must set {token}")
if "R.id.environment_badge).setOnClickListener" not in main_code:
    errors.append("the badge must be tappable")
if "showEnvironmentSwitcher" not in main_code:
    errors.append("the badge must open an environment switcher")
switcher = function_body(main_code, "fun showEnvironmentSwitcher(")
if switcher:
    if "reassignTabEnvironment" not in switcher:
        errors.append("the switcher must move the tab it is describing")
    if "isGhost" not in switcher:
        errors.append("the switcher must explain that a Ghost tab cannot be moved")
    if "TabEnvironmentActivity" not in switcher and "openEnvironmentScreen" not in switcher:
        errors.append("the switcher must link to the environments screen instead of duplicating it")
if "openEnvironmentScreen" in main_code:
    opener = function_body(main_code, "fun openEnvironmentScreen(")
    if "TabEnvironmentActivity" not in opener:
        errors.append("openEnvironmentScreen() must start TabEnvironmentActivity")
# The dead, divergent in-browser chooser must not come back.
if "showTabEnvironmentChooser" in "\n".join(code(read(p)) for p in SRC.rglob("*.kt")):
    errors.append("the dead in-browser environment chooser is back; the badge and the screen are the only surfaces")
# The menu reaches the environments screen, and only the screen. The catalogue row opens it
# itself, as every row that opens a screen does; there used to be a second route for it in
# the browser's menu dispatcher, which nothing could emit and which has since been removed
# (see tools/audit_menu.py, which pins emitters and branches in both directions).
menu_row = re.search(
    r"wire\(R\.id\.menu_tab_environment\)\s*\{([^}]*)\}", code(read(SRC / "MenuActivity.kt"))
)
if not menu_row:
    errors.append("the catalogue must keep a tab-environment row")
elif "TabEnvironmentActivity" not in menu_row.group(1):
    errors.append("the tab-environment menu action must open the environments screen")

# --- deleting is guarded before it is confirmed ------------------------------------
confirm = function_body(activity_code, "fun confirmDelete(")
if not confirm:
    errors.append("the environments screen must confirm a delete in confirmDelete()")
else:
    if "openProfiles" not in confirm:
        errors.append("a delete must count open tabs at the moment of the tap, not from the rendered row")
    if "PhormiEnvironmentPolicy.deletePlan(" not in confirm:
        errors.append("a delete must ask the policy what it takes, not just whether it may happen")
    if "plan.warning" not in confirm:
        errors.append("the confirmation must say what the delete costs, in the policy's words")
    plan = function_body(policy_code, "fun deletePlan(")
    if not plan:
        errors.append("the policy must decide what a delete takes")
    else:
        if "refusal(" not in plan:
            errors.append("deletePlan must be built on refusal(), so the rule stays in one place")
        for word in ("cookies", "saved logins"):
            if word not in plan:
                errors.append(f"the delete confirmation must say that {word} go with it")
        # A refusal the user can act on is not a dead end. "Close 2 tabs in Work first" from
        # a screen that cannot close a tab - while the browser kept opening new ones in the
        # same environment - made deleting impossible in practice.
        if "tabsToClose" not in plan:
            errors.append("deletePlan must say how many tabs the delete has to close first")
        # Matched as the action, not as a word: the field `tabsToClose = count` contains
        # "Close " too, so a loose check passes with the offer removed and the dead end back.
        if not re.search(r'count > 0 -> "Close .*and delete"', plan):
            errors.append(
                "a delete blocked only by open tabs must offer to close them: the screen "
                "cannot, and the count refilled by itself"
            )
    if "plan.tabsToClose > 0" not in confirm or '"close_environment"' not in confirm:
        errors.append(
            "the tabs must be closed by the browser, which owns the WebViews and the session "
            "that records them, before the profile is deleted"
        )
    if "PhormiEnvironmentPolicy.platformFailure(" not in confirm:
        errors.append(
            "a WebView that will not let go of a profile must be reported as the platform's "
            "refusal, not as this browser's open-tab rule"
        )
platform = function_body(policy_code, "fun platformFailure(")
if not platform:
    errors.append("the policy must word the platform's own refusal")
else:
    if "Android" not in platform:
        errors.append(
            "the platform's refusal must say whose refusal it is: the user cannot act on "
            "'close its tabs' when the tabs are already closed"
        )
    if "Close " in platform:
        errors.append(
            "the platform's refusal must not repeat the open-tab rule; that is deletePlan's "
            "answer, and it comes with the action that satisfies it"
        )
    if "supported" not in platform:
        errors.append(
            "a WebView that cannot hold environments at all must not be told to try again "
            "later: there is no profile to delete on it"
        )
    deleted_at = confirm.find("PhormiEnvironmentManager.delete(")
    moved_at = confirm.find("PhormiEnvironmentPolicy.DEFAULT")
    if deleted_at < 0 or moved_at < 0 or moved_at < deleted_at:
        errors.append("a choice may move to Default only after a delete that actually happened")

# --- the browser does what only the browser can -------------------------------------
closer = function_body(main_code, "fun closeEnvironment(")
if not closer:
    errors.append("MainActivity must close an environment's tabs and delete it in closeEnvironment()")
else:
    for token in ("closeTab(", "PhormiEnvironmentManager.delete(", "isManaged(",
                  "PhormiEnvironmentPolicy.platformFailure("):
        if token not in closer:
            errors.append(f"closeEnvironment() must {token}")
    # Leaving a choice pointing at a deleted profile sends the next new tab nowhere.
    if "setNewTabEnvironment(" not in closer or "selectEnvironment(" not in closer:
        errors.append(
            "deleting an environment must take back the choices that pointed at it, or the "
            "next new tab is aimed at a profile that no longer exists"
        )
for route in ("close_environment", ):
    if main_code.count(f'"{route}" ->') < 2:
        errors.append(
            f"MainActivity must handle {route} from both a fresh start and an existing one: "
            "the environments screen cannot know which it is asking for"
        )

# --- two choices, and neither follows from a row tap --------------------------------
# The defect: tapping a row set the environment every future new tab would open in, with a
# toast as the only notice, and creating one set it too. One tap on this screen then changed
# the identity of tabs opened from the + button, the start page, the menu and every link
# opened from a page - none of which mention environments at all.
scope = function_body(activity_code, "fun chooseScope(")
if not scope:
    errors.append("the environments screen must ask what a row tap is for in chooseScope()")
else:
    for token in ("selectEnvironment(", "setNewTabEnvironment(", "AlertDialog"):
        if token not in scope:
            errors.append(f"chooseScope() must offer {token}")
    if "Stop opening new tabs in" not in scope:
        errors.append("a standing choice must be takeable back from the same place it was made")
if re.search(r"card\.setOnClickListener\s*\{\s*PhormiEnvironmentManager\.selectEnvironment", activity_code):
    errors.append("a row tap must not set a choice by itself; it must ask which one is meant")
for token in ("fun newTabEnvironment(", "fun setNewTabEnvironment(", "KEY_NEW_TAB_ENVIRONMENT"):
    if token not in code(manager):
        errors.append(f"PhormiEnvironmentManager must expose {token}")
created_env = function_body(activity_code, "fun promptNewEnvironment(")
if created_env and "setNewTabEnvironment(" in created_env:
    errors.append(
        "creating an environment must not quietly make it the one every new tab uses; that "
        "is the other choice, and it is asked for"
    )

# --- the launcher asks the address policy ------------------------------------------
if "PhormiNetworkPolicy.launchTarget" not in activity_code:
    errors.append("the URL launcher must go through PhormiNetworkPolicy.launchTarget")
if re.search(r'"https://\$', activity_code):
    errors.append("the URL launcher must not prefix https:// itself; that broke LAN addresses and typed searches")
for token in ("fun launchTarget(", "fun withLowerAuthority(", "fun looksLikeHost(", "fun schemeOf(", "fun hostOf("):
    if token not in network_code:
        errors.append(f"PhormiNetworkPolicy must define {token}")
launch = function_body(network_code, "fun launchTarget(")
if launch:
    if "PhormiSearchHistory.searchUrl" not in launch:
        errors.append("a typed phrase must become a search, not a dead host")
    if "isPrivateHost" not in launch or "isLoopback" not in launch:
        errors.append("a LAN or loopback address must keep plain http")
    if "OPENABLE_SCHEMES" not in launch:
        errors.append("a scheme this browser does not open must be refused rather than guessed at")
    if "withLowerAuthority" not in launch:
        errors.append("the authority must be lowercased so one host is not two entries")

# --- the overview names the identity in every layout --------------------------------
# The list is the default overview layout, and it used to drop the status line whole,
# so a tab's environment was invisible there by default as well as in the browser.
overview_path = SRC / "PhormiTabOverview.kt"
overview = code(read(overview_path))
for token in ("fun statusLine(", "fun identityLabel("):
    if token not in overview:
        errors.append(f"PhormiTabOverview must decide {token}")
identity = function_body(overview, "fun identityLabel(")
if identity and identity.count("parts.add") < 2:
    errors.append("identityLabel must label both a ghost tab and a named environment")
# A ghost tab's profile *is* "Ghost", so adding the flag and the name separately reads
# "Ghost · Ghost" on every ghost card - which is what shipped before. Checking for
# `isGhost(name)` alone is not enough: the ghost test above contains that text too, so
# a broken guard still matched. The name may only be added when it is *not* Ghost.
if "!PhormiEnvironmentPolicy.isGhost(name)" not in identity and "distinct()" not in identity:
    errors.append("identityLabel must not label a ghost tab twice")

tabs_overview_path = SRC / "TabsOverviewActivity.kt"
tabs_overview = code(read(tabs_overview_path))
if "PhormiTabOverview.statusLine(" not in tabs_overview:
    errors.append("the overview must ask PhormiTabOverview.statusLine instead of building the line itself")
match = re.search(r"R\.id\.tab_card_status\)\.apply\s*\{", tabs_overview)
if not match:
    errors.append("the overview must set the status line on tab_card_status")
else:
    block = initializer_block(tabs_overview, match.end() - 1)
    if "status.isBlank()" not in block:
        errors.append("the status line must hide when it says nothing, not because of the layout mode")
    if 'layoutMode == "vertical"' in block:
        errors.append("the list layout must not drop the identity line")
if '"Ghost"' in tabs_overview:
    errors.append("the overview must not hardcode the Ghost name; PhormiEnvironmentPolicy.isGhost decides")

overview_tests = read(TEST / "PhormiTabOverviewTest.kt")
for token in ("statusLine", "identityLabel", "Ghost · Ghost"):
    if token not in overview_tests:
        errors.append(f"PhormiTabOverviewTest must cover {token}")

# --- `editText.text = "..."` does not compile in real Android ------------------------
# getText() is narrowed to Editable there, and a Kotlin stub cannot model that, so the
# pattern is guarded rather than trusted to a local build.
for path in (activity_path, manager_path, policy_path, main_path):
    source = code(read(path))
    for match in re.finditer(r"EditText\(", source):
        block = initializer_block(source, match.end())
        if re.search(r"(?<![\w.])text\s*=[^=]", block):
            errors.append(f"{path.name} assigns to an EditText's text; use setText(...)")

# --- the rules are pinned by tests --------------------------------------------------
tests = read(TEST / "PhormiEnvironmentPolicyTest.kt")
found = len(re.findall(r"@Test\s+fun", tests))
if found < 25:
    errors.append(f"PhormiEnvironmentPolicyTest has {found} tests; at least 25 are required")
for name, token in (("PhormiBrowserChromeTest.kt", "environmentBadge"),
                    ("PhormiNetworkPolicyTest.kt", "launchTarget"),
                    ("PhormiNetworkPolicyTest.kt", "withLowerAuthority")):
    if token not in read(TEST / name):
        errors.append(f"{name} must cover {token}")

# --- and documented as they behave --------------------------------------------------
# Whitespace-normalised so a reflowed paragraph still matches, and phrased as the
# statements the doc has to make. Single words are not enough: "adopted" appears twice
# in this document, so a check for the word alone passes even when the rule it names
# has been deleted.
doc = re.sub(r"\s+", " ", read(DOC))
for phrase in (
    "MULTI_PROFILE",
    "The tab strip is wide-screen chrome",
    "reports the environment of the **active tab**",
    "New environment** is disabled with the reason on the button",
    "not been used for 30 days",
    "records that moment instead of deleting it",
    "Close 2 tabs in Work first, then delete it.",
    "Close 2 tabs and delete",
    "action=close_environment",
    "new tabs open here",
    "the launcher opens here",
    "a standing choice",
    "the environment of the tab it was born from",
    "PhormiEnvironmentPolicy.newTabEnvironment",
    "PhormiEnvironmentPolicy.platformFailure",
    "storage the user could neither see nor remove",
    "cookies, saved logins and site data inside that environment go with it",
    "Ghost tab is forgotten when it closes",
    "profile names are case-sensitive",
    "http://192.168.1.20:8080",
    "a phrase is a search",
    "PhormiEnvironmentPolicy",
    "audit_environment.py",
):
    if phrase not in doc:
        errors.append(f"docs/BROWSING_ENVIRONMENTS.md must state {phrase!r}")

# --- and the pass that fixed them is on the record ----------------------------------
# The status document is where a reader goes to find out whether a rule is enforced or
# merely intended, so the claims this pass makes are pinned as phrases, including the
# teeth count: a number nobody checks drifts down to zero without anybody editing it.
status_doc = re.sub(r"\s+", " ", read(ROOT / "docs/FEATURE_COMPLETION_STATUS.md"))
for phrase in (
    "## Ghost availability, environment choices and the tabs nobody chose for",
    "PhormiRepairApplication.ghostStorageReady",
    "canOffer",
    "ISOLATION_DATA_DIRECTORY",
    "ISOLATION_PROFILE",
    "PhormiGhostPolicy.privateDataDirectory",
    "close_environment",
    "PhormiEnvironmentPolicy.newTabEnvironment",
    "inheritedFrom",
    "deletePlan",
    "blamed Android",
    "Teeth-tested against 36 injected defects",
    "retireLegacyGhostProfile",
    "write-only",
    "tabsToClose = count",
):
    if phrase not in status_doc:
        errors.append(f"docs/FEATURE_COMPLETION_STATUS.md must state {phrase!r}")

if errors:
    print("PHORMI ENVIRONMENT AUDIT: FAIL")
    for error in errors:
        print(f"  - {error}")
    sys.exit(1)

print(
    "PHORMI ENVIRONMENT AUDIT: PASS (one environment list, the active identity named on the "
    "row under the address bar, a delete that counts before it confirms and offers to close "
    "the tabs that are blocking it, a new tab whose environment the user chose rather than "
    "inherited from a row tap, retirement that adopts what it cannot date, typed addresses "
    "asked of the network policy, every rule pinned on a plain JVM)"
)
