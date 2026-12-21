#!/usr/bin/env python3
"""Source guardrails for Ghost mode and the two menus.

Ghost mode is a promise: nothing it does survives it, and nothing the normal browser owns
is touched to keep that promise. The menus are a contract: every row either does something
or says why it cannot. Both had drifted, and every check below is one of the drifts, so a
build that stops answering them has quietly gone back to guessing.

What was wrong, in the shape each check pins:

- Ghost refused to open a window a page asked for. `setSupportMultipleWindows` was set in
  one place in the whole repository - MainActivity - so `target="_blank"` and
  `window.open()` were dead taps in Ghost mode while working everywhere else.
- Ghost searched with an engine the user never chose. The omnibox honoured the search
  provider setting; Ghost hard-coded one search URL of its own.
- Ghost cleaned up by erasing someone else's data. With no multi-profile support it wiped
  the *default* profile's cookies, storage and geolocation grants - logging the user out of
  their normal browser - and then browsed in a window labelled Ghost that shared storage
  with it. It also called `clearCache`, which is per-application, so closing a private tab
  degraded the browser it was supposed to leave alone.
- Ghost wrote a private decision into shared storage: an HTTP exception accepted inside a
  private session was stored in the shared preference file, permanently, from a process
  where the write is invisible to the main one and can race it.
- The catalogue was handed the page it was opened for and never read it, so rows that act
  on a page were offered on a blank tab, and three of them did nothing at all when tapped:
  share offered a chooser for an empty string, site lock and favorite returned silently.
- The dispatcher had eleven actions no menu could emit - eight duplicates of rows that open
  their own screen, three names of rows that report a URL instead. One duplicate had
  already drifted from the row it copied: the row fell back to system Settings when the
  per-app notification intent failed and the branch did not.
- The chrome tint pass reached one download icon and not its twin, and the toolbar's
  favorite button asked the live WebView while the chrome state asked the tab, so the two
  could disagree about the page the user was looking at.
"""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
TEST = ROOT / "app/src/test/java/com/uong/phormi"
RES = ROOT / "app/src/main/res"
errors = []


def read(path):
    try:
        return path.read_text()
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def code(text):
    """Source with its comments blanked, so a comment quoting a retired shape is not code.

    A regex that deletes `/* ... */` is not enough here: this source builds MIME types and
    Accept headers out of `"image/*"` and `"*/*;q=0.8"`, and a pattern that cannot tell a
    string from a comment swallows the real code between them - over a hundred lines of
    chrome, including the tint pass this audit checks. So the scanner walks the characters
    and knows strings, raw strings and both comment forms.
    """
    out = []
    index = 0
    length = len(text)
    while index < length:
        char = text[index]
        if text.startswith('"""', index):
            end = text.find('"""', index + 3)
            end = length if end < 0 else end + 3
            out.append(text[index:end])
            index = end
            continue
        if char == '"':
            end = index + 1
            while end < length:
                if text[end] == "\\":
                    end += 2
                    continue
                if text[end] == '"':
                    end += 1
                    break
                end += 1
            out.append(text[index:end])
            index = end
            continue
        if char == "'":
            end = index + 1
            while end < length:
                if text[end] == "\\":
                    end += 2
                    continue
                if text[end] == "'":
                    end += 1
                    break
                end += 1
            out.append(text[index:end])
            index = end
            continue
        if text.startswith("//", index):
            end = text.find("\n", index)
            index = length if end < 0 else end
            continue
        if text.startswith("/*", index):
            # Block comments nest in Kotlin, and a doc comment may quote one.
            depth = 0
            cursor = index
            while cursor < length:
                if text.startswith("/*", cursor):
                    depth += 1
                    cursor += 2
                elif text.startswith("*/", cursor):
                    depth -= 1
                    cursor += 2
                    if depth == 0:
                        break
                else:
                    cursor += 1
            out.append("\n" * text.count("\n", index, cursor))
            index = cursor
            continue
        out.append(char)
        index += 1
    return "".join(out)


def prose(text):
    """Documentation with its line wrapping removed, so a phrase is one thing to search for.

    These files are wrapped at about 90 columns, which puts a newline in the middle of the
    sentences being pinned; a phrase check that does not normalise whitespace fails on a
    re-wrap and passes on a paragraph that says nothing.
    """
    return " ".join(text.split())


def block(text, signature):
    """The brace-delimited body that follows a signature, or "" when it is absent.

    A fixed window reads a neighbour's legal code as this member's mistake - a check that
    `onCreateWindow` hands the new tab back was once satisfied by MainActivity's own
    implementation two screens away - and a file-wide token check passes on the wrong
    occurrence of the token. Braces are what actually bound a member.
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
                return text[start:index + 1]
    return text[start:]


def member(text, signature):
    """One member's source, cut at the next declaration.

    For a member whose body is a single expression there are no braces to match, so the cut
    is the next declaration instead.
    """
    if signature not in text:
        return ""
    rest = text[text.index(signature):]
    ends = [rest.find(marker, 10) for marker in (
        "\n    private fun ", "\n    override fun ", "\n    internal fun ", "\n    fun ",
        "\n    private val ", "\n    /**", "\n    @", "\n    companion ",
        "\n    private companion ",
    )]
    cuts = [found for found in ends if found >= 0]
    return rest[:min(cuts)] if cuts else rest


ghost = read(SRC / "GhostActivity.kt")
policy = read(SRC / "PhormiGhostPolicy.kt")
menu = read(SRC / "MenuActivity.kt")
sheet = read(SRC / "PhormiBrowserMenu.kt")
main = read(SRC / "MainActivity.kt")
chrome = read(SRC / "PhormiBrowserChrome.kt")
prefs = read(SRC / "PhormiBrowserPreferences.kt")
providers = read(SRC / "PhormiSearchProviders.kt")

ghost_code = code(ghost)
menu_code = code(menu)
main_code = code(main)
sheet_code = code(sheet)
policy_code = code(policy)

# ---------------------------------------------------------------- Ghost mode: privacy

# It opens only when it can actually be private, and the refusal happens before any UI.
if "PhormiGhostPolicy.unavailableReason(" not in ghost_code:
    errors.append("GhostActivity must ask PhormiGhostPolicy whether it can be private")
if "fun canRun(sdkInt: Int, storageReady: Boolean)" not in policy_code:
    errors.append("PhormiGhostPolicy.canRun must ask the API level and the data directory")
if "storageReady" not in member(policy_code, "fun canRun("):
    errors.append("PhormiGhostPolicy.canRun must consider storageReady")
# The API floor is asked once, by canOffer, and canRun has to go through it: two copies of
# the same number is how a private window ends up opening on a platform that cannot isolate it.
if "canOffer(sdkInt)" not in member(policy_code, "fun canRun("):
    errors.append("PhormiGhostPolicy.canRun must ask canOffer for the API floor instead of restating it")
# The offer is a weaker question than the run, and the difference is the whole bug it fixes:
# whether the private data directory was really set can only be answered inside the :ghost
# process, where it is set. Asking it from the browser refused every Ghost button on every
# device and blamed Android for it.
if "fun canOffer(sdkInt: Int)" not in policy_code:
    errors.append("PhormiGhostPolicy.canOffer must exist: the browser cannot ask canRun of another process")
offer_body = member(policy_code, "fun canOffer(")
if "MIN_SDK_FOR_ISOLATION" not in offer_body:
    errors.append("PhormiGhostPolicy.canOffer must ask the API level, the only thing another process can know")
if "storageReady" in offer_body:
    errors.append(
        "PhormiGhostPolicy.canOffer must not ask about storage readiness: that flag is false "
        "in every process but :ghost, which is how Ghost mode came to be refused everywhere"
    )
# Multi-profile decides how a session is forgotten, not whether it can be private: the data
# directory the :ghost process runs in is already separate from normal browsing without it.
if "fun isolation(multiProfile: Boolean)" not in policy_code:
    errors.append("PhormiGhostPolicy.isolation must choose how a session is forgotten")
for token in ("ISOLATION_PROFILE", "ISOLATION_DATA_DIRECTORY"):
    if token not in member(policy_code, "fun isolation("):
        errors.append(f"PhormiGhostPolicy.isolation must be able to answer {token}")
if "multiProfile" in member(policy_code, "fun canRun("):
    errors.append(
        "PhormiGhostPolicy.canRun must not require WebView multi-profile: it turned Ghost mode "
        "off on devices whose WebView provider lacks the feature, though the private data "
        "directory was already separate"
    )
# What may be erased, and the guard that keeps it to Ghost's own directory.
directory = member(policy_code, "fun privateDataDirectory(")
if not directory:
    errors.append("PhormiGhostPolicy.privateDataDirectory must name the directory a session may erase")
else:
    if "name != DATA_SUFFIX" not in directory:
        errors.append(
            "privateDataDirectory must refuse any suffix but its own: the path is deleted "
            "wholesale, and an empty or foreign suffix is storage Ghost does not own"
        )
    if "DATA_DIRECTORY_NAME" not in directory:
        errors.append("privateDataDirectory must build the path from the named WebView directory")
if 'const val DATA_SUFFIX = "ghost"' not in policy_code:
    errors.append("PhormiGhostPolicy must own the data directory suffix, so the process that sets it cannot drift from the session that erases it")
application = code(read(SRC / "PhormiRepairApplication.kt"))
if "PhormiGhostPolicy.DATA_SUFFIX" not in application:
    errors.append("PhormiRepairApplication must set the suffix the policy names, not a literal of its own")
# The floor is a fact about the platform: setDataDirectorySuffix arrived in API 28, and this
# app's minSdk is 26, so a lower number here would let a shared-storage window call itself Ghost.
if "const val MIN_SDK_FOR_ISOLATION = 28" not in policy_code:
    errors.append(
        "PhormiGhostPolicy.MIN_SDK_FOR_ISOLATION must be 28, the API level that brought "
        "WebView.setDataDirectorySuffix"
    )
if 'const val FALLBACK_PROVIDER = "Google"' not in policy_code:
    errors.append("PhormiGhostPolicy must name the engine an unopenable search falls back to")
create = block(ghost_code, "override fun onCreate(savedInstanceState: Bundle?)")
if not create:
    errors.append("GhostActivity must have an onCreate")
else:
    gate = create.find("PhormiGhostPolicy.unavailableReason(")
    loading = create.find("showStartup()")
    if gate < 0 or loading < 0 or gate > loading:
        errors.append("GhostActivity must validate the private process before displaying the startup screen")
    if "WebViewCompat.startUpWebView(" not in create:
        errors.append("GhostActivity must use asynchronous WebView startup before creating tabs")
    if "WebViewFeature.isFeatureSupported(" in create or "ProfileStore.getInstance()" in create:
        errors.append("GhostActivity must not synchronously initialize the WebView provider in onCreate")

# Nothing shared is erased to keep a private session private.
for forbidden in ("clearCache(", "removeAllCookies(", "WebStorage.getInstance().deleteAllData",
                  "GeolocationPermissions.getInstance().clearAll", "clearHttpAuthUsernamePassword"):
    if forbidden in ghost_code:
        errors.append(
            f"GhostActivity must not call {forbidden.rstrip('(')}: it is shared with normal "
            "browsing, so a private session would erase data it does not own"
        )

# What survives the session is the private profile itself, and only that.
if "ProfileStore.getInstance().deleteProfile(" not in ghost_code:
    errors.append("GhostActivity must delete its own private profile when the session ends")
if "PhormiGhostPolicy.staleProfiles(" not in ghost_code:
    errors.append("GhostActivity must clean up profiles a killed session left behind")
if "PhormiGhostPolicy.newProfileName(" not in ghost_code:
    errors.append("GhostActivity must name its profile through the shared policy")
teardown = block(ghost_code, "private fun forgetSession()")
if not teardown:
    errors.append("GhostActivity must forget its session in forgetSession(), on both teardown paths")
elif "CookieManager" in teardown:
    errors.append(
        "GhostActivity must not fall back to erasing the default profile when it has no "
        "private one: that destroyed the user's normal session to clean up a private one"
    )
else:
    if "ISOLATION_DATA_DIRECTORY" not in teardown or "forgetPrivateStorage()" not in teardown:
        errors.append(
            "a session without a private profile must erase the private data directory "
            "instead, or it hands the next session its cookies and logins"
        )
forget = block(ghost_code, "private fun forgetPrivateStorage()")
if not forget:
    errors.append("GhostActivity must erase its private data directory in forgetPrivateStorage()")
else:
    if "PhormiGhostPolicy.privateDataDirectory(" not in forget:
        errors.append("the directory to erase must come from the policy, which refuses a foreign suffix")
    if "deleteRecursively()" not in forget:
        errors.append("forgetPrivateStorage must actually erase the directory it was given")
    if "MIN_SDK_FOR_ISOLATION" not in forget:
        errors.append("forgetPrivateStorage must not ask for the suffix below the API level that has one")
    if "PhormiRepairApplication.ghostStorageReady" not in forget:
        errors.append(
            "forgetPrivateStorage must check the suffix was really set before it deletes a "
            "directory tree: WebView has a setter and no getter, so the path is otherwise a guess"
        )
    if "PhormiGhostPolicy.DATA_SUFFIX" not in forget:
        errors.append("forgetPrivateStorage must name the directory through the policy's own suffix")
# A fresh session may not inherit the last one's storage; a restored one may not lose it.
startup = block(ghost_code, "private fun finishStartup()")
if startup:
    if "PhormiGhostPolicy.isolation(" not in startup:
        errors.append("GhostActivity must decide how it is isolated before it opens a tab")
    erased = startup.find("!forgetPrivateStorage()")
    # Not `savedProfile == null`: in data-directory mode there is no profile name to save, so
    # a continuation would look like a fresh start and lose the session it is restoring.
    clean = startup.find("savedInstanceState == null")
    if erased < 0 or clean < 0:
        errors.append(
            "GhostActivity must erase a private directory left by an earlier session before "
            "opening a fresh one, and must not erase a session it is restoring"
        )
    elif clean > erased:
        errors.append(
            "the check that this is a fresh session must guard the erase: written the other "
            "way round it reads as though restoring a session were the special case"
        )
    else:
        # Which refusal, and where: the branch that found a directory it could not erase has
        # to be the one that stops Ghost opening. "refuse(" appears in onCreate for the first
        # gate too, so its presence alone proves nothing about this one.
        after = startup[erased:erased + 400]
        if "refuse(" not in after:
            errors.append(
                "a private directory that cannot be erased must stop Ghost opening, not be "
                "logged and carried on with: the session would start inside the last one's "
                "cookies and logins"
            )

# A private decision stays private: no permanent HTTP exception, no remembered location.
if re.search(r"putStringSet\(\s*PhormiNetworkPolicy\.KEY_CLEARTEXT_HOSTS", ghost_code):
    errors.append(
        "GhostActivity must not write the shared cleartext-host preference: an HTTP "
        "exception accepted in a private session is permanent and cross-process"
    )
if "sessionTrustedHosts" not in ghost_code:
    errors.append("GhostActivity must remember an accepted HTTP host for the session only")
if "locationStore = null" not in ghost_code:
    errors.append(
        "GhostActivity must state that it keeps no location store: a private session "
        "cannot write 'always allow this site' into shared storage"
    )

# ---------------------------------------------------------------- Ghost mode: behaviour

# A window a page opens becomes a Ghost tab, which needs both halves.
if "setSupportMultipleWindows(true)" not in ghost_code:
    errors.append(
        'GhostActivity must enable multiple windows, or onCreateWindow is never called and '
        'target="_blank" links are dead taps'
    )
new_window = block(ghost_code, "override fun onCreateWindow(")
if not new_window:
    errors.append("GhostActivity must implement onCreateWindow so a page can open a window")
else:
    for token in ("WebView.WebViewTransport", "transport.webView", "resultMsg.sendToTarget()"):
        if token not in new_window:
            errors.append(f"GhostActivity.onCreateWindow must hand the new tab back ({token})")

# The engine the user chose, not one hard-coded here.
if re.search(r'"https?://[^"]*search', ghost_code):
    errors.append(
        "GhostActivity must not hard-code a search engine: it has to use the provider the "
        "user chose, through PhormiGhostPolicy.searchDestination"
    )
if "PhormiGhostPolicy.searchDestination(" not in ghost_code:
    errors.append("GhostActivity must resolve a typed search through PhormiGhostPolicy")
navigate = block(ghost_code, "private fun navigate()")
if "PhormiBrowserPreferences.searchProvider(" not in navigate:
    errors.append("GhostActivity must read the engine through the shared accessor, not its own key")
if "fun searchProvider(context: Context)" not in prefs:
    errors.append("PhormiBrowserPreferences must expose the engine the user chose")

# The user's other choices follow them into the private window.
settings_block = block(ghost_code, "webView.settings.apply {")
if not settings_block:
    errors.append("GhostActivity must configure its WebView settings")
for token in ("PhormiBrowserPreferences.javaScriptEnabled(", "PhormiBrowserPreferences.textZoom("):
    if token not in settings_block:
        errors.append(f"Ghost WebView settings must honour the user's choice ({token})")

# A page the user cannot see must not play on, and a hidden tab must not either.
if "active()?.onPause()" not in block(ghost_code, "override fun onPause()"):
    errors.append("GhostActivity must pause its visible page when it leaves the screen")
switch = block(ghost_code, "private fun switchTo(id: Int)")
if "it.webView.onResume()" not in switch or "it.webView.onPause()" not in switch:
    errors.append("GhostActivity must pause the tabs it hides and resume the one it shows")

# Teardown has to survive a refusal to open, when no view was ever built - in both paths,
# because a token checked once in the file passes while the other path still crashes.
for signature in ("private fun finishAndClear()", "override fun onDestroy()"):
    teardown_path = block(ghost_code, signature)
    if not teardown_path:
        errors.append(f"GhostActivity must have {signature}")
    elif "::host.isInitialized" not in teardown_path:
        errors.append(
            f"GhostActivity.{signature} must check its views were built before tearing them "
            "down: it returns early when the device cannot give it a private WebView"
        )

# What it saves is what it restores, selection included.
saved = block(ghost_code, "override fun onSaveInstanceState(outState: Bundle)")
for key in ("KEY_URLS", "KEY_ACTIVE", "KEY_PROFILE", "KEY_SELECTION", "KEY_SELECTED"):
    if key not in saved:
        errors.append(f"GhostActivity must save {key} across a configuration change")
    if key not in startup:
        errors.append(
            f"GhostActivity must restore the {key} it saved: a rotation used to drop the "
            "tab selection the user was making"
        )

# ---------------------------------------------------------------- Ghost mode: the offer

# The browser does not lead the user into a refusal it could have predicted.
offer = block(main_code, "private fun createGhostTab(")
if not offer:
    errors.append("MainActivity must have createGhostTab")
elif "if (!ghostModeAvailable())" not in offer:
    errors.append(
        "MainActivity must say Ghost mode is unavailable instead of opening a screen that "
        "will refuse"
    )
if "PhormiGhostPolicy.canOffer(" not in main_code:
    errors.append("MainActivity must ask PhormiGhostPolicy whether Ghost mode can be offered")
if "PhormiRepairApplication.ghostStorageReady" in main_code:
    errors.append(
        "MainActivity must not read PhormiRepairApplication.ghostStorageReady: it is set in the "
        ":ghost process only, so in the browser it is false before Ghost has ever been opened "
        "- which refused every Ghost button on every device and blamed Android for it"
    )
if "MULTI_PROFILE" in block(main_code, "private fun createGhostTab(") or \
        "MULTI_PROFILE" in member(main_code, "fun ghostModeAvailable("):
    errors.append(
        "the Ghost offer must not depend on WebView multi-profile: the feature decides how a "
        "session is forgotten, not whether the device can have one"
    )

# ---------------------------------------------------------------- the two menus agree

# One verdict, one sentence, both menus.
if "val pageRows = listOf(" not in sheet_code:
    errors.append("PhormiBrowserMenu must own the list of catalogue rows that act on the page")
row_verdict = member(sheet_code, "fun rowEnabled(action: String, hasPage: Boolean)")
if not row_verdict:
    errors.append("PhormiBrowserMenu must decide whether a catalogue row can act")
elif "pageRows" not in row_verdict:
    errors.append(
        "PhormiBrowserMenu.rowEnabled must consult pageRows: a verdict that does not look at "
        "the list is a verdict each menu has to second-guess"
    )
if "fun pageRowHint(action: String)" not in sheet_code:
    errors.append("PhormiBrowserMenu must own the sentence that explains an inert page row")

page_rows = re.search(r"val pageRows = listOf\((.*?)\)", sheet_code, flags=re.DOTALL)
if not page_rows:
    errors.append("PhormiBrowserMenu.pageRows must be a literal list")
else:
    rows = re.findall(r'"(\w+)"', page_rows.group(1))
    if not rows:
        errors.append("PhormiBrowserMenu.pageRows must name the rows that act on the page")
    dressing = block(menu_code, "private fun applyPageRows(hasPage: Boolean)")
    if not dressing:
        errors.append("MenuActivity must dress its page rows for the page it was opened with")
    hints = block(sheet_code, "fun pageRowHint(action: String)")
    for action in rows:
        name = f"ACTION_{action.upper()}"
        if dressing and f"to {name}" not in dressing:
            errors.append(f"MenuActivity.applyPageRows must dress the {action!r} row")
        if f"const val {name}" not in menu_code:
            errors.append(f"MenuActivity must declare {name}")
        if hints and f'"{action}" ->' not in hints:
            errors.append(f"PhormiBrowserMenu must explain the inert {action!r} row")

# The catalogue is told, in the browser's own words, whether there is a page.
if "const val EXTRA_PAGE_BLANK" not in menu_code:
    errors.append("MenuActivity must accept a 'is there a page' flag from the browser")
if "getBooleanExtra(EXTRA_PAGE_BLANK" not in menu_code:
    errors.append("MenuActivity must read the flag the browser hands it")
open_menu = block(main_code, "private fun openFullMenu()")
if "putExtra(MenuActivity.EXTRA_PAGE_BLANK, currentChromeState().blankPage)" not in open_menu:
    errors.append(
        "MainActivity must hand the catalogue the same predicate the quick sheet dims its "
        "rows by"
    )

# An inert row still answers when tapped: dressing must not swallow the click.
if "isClickable = true" not in block(menu_code, "private fun applyPageRows(hasPage: Boolean)"):
    errors.append(
        "MenuActivity must leave an inert row clickable: a swallowed tap reads as a broken "
        "browser, and the browser is what explains"
    )

# And the browser does explain, with the menu's own sentence.
explain = block(main_code, "private fun explainNoPage(action: String)")
if "PhormiBrowserMenu.pageRowHint(action)" not in explain:
    errors.append("MainActivity must explain an inert page action in the menus' own words")
for signature, action in (
    ("private fun shareCurrentPage()", "ACTION_SHARE"),
    ("private fun addCurrentPageToBookmarks()", "ACTION_FAVORITE"),
    ("private fun showSiteLockDialog()", "ACTION_SITE_LOCK"),
    ("private fun showFindInPage()", "ACTION_FIND"),
    ("private fun saveCurrentPageAsPdf()", "ACTION_SAVE_PDF"),
    ("private fun addCurrentSiteToHomeScreen()", "ACTION_INSTALL_SITE"),
):
    body = block(main_code, signature)
    if not body:
        errors.append(f"MainActivity must have {signature}")
    elif "explainNoPage(" not in body:
        errors.append(
            f"MainActivity.{signature} must say why it cannot act in the menus' own words "
            f"({action}): three of these used to do nothing at all, and the other three each "
            "invented their own sentence for the same refusal"
        )

# ---------------------------------------------------------------- menu plumbing

# Every action a menu can emit is handled, and every branch has an emitter.
constants = dict(re.findall(r'const val (ACTION_\w+) = "([^"]+)"', menu_code))
branches = set(re.findall(r"MenuActivity\.(ACTION_\w+)\s*->", main_code))
emitted = set(re.findall(r"finishWith\((ACTION_\w+)\)", menu_code))
# Reported by onActivityResult on behalf of the tab overview and the group screen.
emitted |= {"ACTION_TABS_RESULT"}
if not constants:
    errors.append("MenuActivity must declare its action constants")
for name in sorted(set(constants) - emitted):
    errors.append(
        f"MenuActivity.{name} is never emitted by a row: either wire the row or drop the "
        "constant, because an action nothing sends is a route nobody can take"
    )
for name in sorted(set(constants) - branches):
    errors.append(f"MainActivity must handle MenuActivity.{name} or MenuActivity must not declare it")
for name in sorted(branches - set(constants)):
    errors.append(f"MainActivity handles MenuActivity.{name}, which MenuActivity does not declare")
for name in sorted(emitted - set(constants)):
    errors.append(f"a MenuActivity row returns {name}, which is not declared")

# Every extra the browser hands over is read, and every extra declared is sent.
for extra in re.findall(r"const val (EXTRA_\w+) = ", menu_code):
    read_here = re.search(r"get\w+Extra\(" + extra, menu_code)
    read_there = re.search(r"getStringExtra\(MenuActivity\." + extra, main_code)
    written = re.search(r"putExtra\(" + extra, menu_code) or \
        re.search(r"putExtra\(MenuActivity\." + extra, main_code)
    if not written:
        errors.append(f"MenuActivity.{extra} is declared but nothing ever sends it")
    elif not (read_here or read_there):
        errors.append(
            f"MenuActivity.{extra} is sent but never read: a menu that is told about the page "
            "and ignores it offers rows that cannot work"
        )

# Every wired row exists in the layout, and every row the policy dresses is wired.
try:
    layout_root = ET.parse(RES / "layout/activity_menu.xml").getroot()
except ET.ParseError as exc:
    errors.append(f"activity_menu.xml must parse: {exc}")
    layout_root = None
if layout_root is not None:
    android_id = "{http://schemas.android.com/apk/res/android}id"
    declared = {
        (node.get(android_id) or "").removeprefix("@+id/")
        for node in layout_root.iter()
    }
    wired = set(re.findall(r"wire\(R\.id\.(menu_\w+)\)", menu_code))
    if not wired:
        errors.append("MenuActivity must wire its rows")
    for row in sorted(wired - declared):
        errors.append(f"MenuActivity wires R.id.{row}, which activity_menu.xml does not declare")
    for row in sorted(re.findall(r"R\.id\.(menu_\w+) to ACTION_",
                                 block(menu_code, "private fun applyPageRows(hasPage: Boolean)"))):
        if row not in wired:
            errors.append(f"MenuActivity dresses R.id.{row}, which is never wired to a row")

# The catalogue's own row count, which its documentation quotes.
wire_count = len(re.findall(r"wire\(R\.id\.menu_", menu_code))
if wire_count < 40:
    errors.append(f"the catalogue looks gutted: only {wire_count} wired rows")
quoted = re.search(r"which still owns all (\d+) rows", sheet)
if not quoted:
    errors.append("PhormiBrowserMenu must say how many rows the catalogue owns")
elif int(quoted.group(1)) != wire_count:
    errors.append(
        f"PhormiBrowserMenu says the catalogue owns {quoted.group(1)} rows but MenuActivity "
        f"wires {wire_count}"
    )

# ---------------------------------------------------------------- chrome the menus live in

# One answer to "is there a page", used by the sheet, the catalogue and the toolbar.
if "val hasPage: Boolean get() = !blankPage" not in chrome:
    errors.append("PhormiBrowserChrome.State must expose hasPage, derived from blankPage")
favorite = block(main_code, "private fun updateFavoriteButton()")
if not favorite:
    errors.append("MainActivity must have updateFavoriteButton")
else:
    if "PhormiBrowserChrome.isBlankUrl(" not in favorite:
        errors.append(
            "MainActivity.updateFavoriteButton must ask the same blank-page rule the chrome "
            "state is built from, so the toolbar icon and the menu sheet cannot disagree "
            "about the same tab"
        )
    if "?.currentUrl ?:" not in favorite:
        errors.append(
            "MainActivity.updateFavoriteButton must read the tab's recorded address, the same "
            "source the chrome state reads"
        )

# A colour the user chose reaches every icon it is meant to theme.
tint = block(main_code, "private fun applyBrowserChromeAppearance()")
if not tint:
    errors.append("MainActivity must have applyBrowserChromeAppearance")
for icon in ("btn_top_downloads", "btn_bottom_downloads"):
    if f"R.id.{icon}" not in tint:
        errors.append(f"the chrome tint pass must reach R.id.{icon}")

# ---------------------------------------------------------------- shared settings

# One key per choice, so a private window cannot drift from the browser it belongs to.
for token in ('const val SEARCH_PROVIDER = "search_provider"',
              'const val DEFAULT_SEARCH_PROVIDER = "Google"',
              'const val JAVASCRIPT = "security_javascript"'):
    if token not in prefs:
        errors.append(f"PhormiBrowserPreferences must own {token}")
if re.search(r'private const val KEY_SEARCH_PROVIDER = "search_provider"', main_code):
    errors.append("MainActivity must read the shared search-provider key, not its own copy")
if 'prefs.getBoolean("security_javascript"' in main_code:
    errors.append("MainActivity must read the shared JavaScript key, not its own literal")
if "PhormiSearchProviders.browseUrl(provider" not in main_code:
    errors.append(
        "MainActivity must resolve a typed search through the shared provider table, so the "
        "omnibox and a Ghost window cannot offer different engines"
    )
providers_code = code(providers)
if "val browseOnly:" not in providers_code:
    errors.append(
        "PhormiSearchProviders must know the engines it can only open as a page, or the "
        "chooser offers an engine nothing can open"
    )
browse_lookup = member(providers_code, "fun browseUrl(name: String, query: String)")
if "browseOnly[name]" not in browse_lookup:
    errors.append(
        "PhormiSearchProviders.browseUrl must fall back to the browse-only engines, or the "
        "video engine the chooser offers cannot be opened"
    )
if '"YouTube"' not in providers_code:
    errors.append("PhormiSearchProviders must be able to open the YouTube engine the chooser offers")

# ---------------------------------------------------------------- tests and docs

if not (TEST / "PhormiGhostPolicyTest.kt").is_file():
    errors.append("PhormiGhostPolicy must be covered by app/src/test/.../PhormiGhostPolicyTest.kt")
else:
    ghost_tests = read(TEST / "PhormiGhostPolicyTest.kt")
    for phrase in (
        "canOffer", "canRun", "isolation", "privateDataDirectory",
        "unavailableReason", "newProfileName", "staleProfiles",
        "searchDestination", "incomingUrl", "tabLabel", "nextActiveIndex",
        "selectAllLabel", "countDescription",
    ):
        if phrase not in ghost_tests:
            errors.append(f"PhormiGhostPolicyTest must pin PhormiGhostPolicy.{phrase}")

# The rule as data is pinned on the JVM; what a JVM cannot see is whether the dressing
# reaches real views, so a device suite has to prove it - and prove the shared wording.
device_tests = read(ROOT / "app/src/androidTest/java/com/uong/phormi/MenuContractSmokeTest.kt")
if not device_tests:
    errors.append(
        "MenuContractSmokeTest must exist: the catalogue's page rows need a device check that "
        "the dressing reaches real views"
    )
else:
    if "MenuActivity.EXTRA_PAGE_BLANK" not in device_tests:
        errors.append(
            "MenuContractSmokeTest must launch the catalogue with the flag the browser sends"
        )
    if "PhormiBrowserMenu.pageRowHint" not in device_tests:
        errors.append("MenuContractSmokeTest must assert the row speaks the shared explanation")
    if "PhormiBrowserMenu.pageRows" not in device_tests:
        errors.append("MenuContractSmokeTest must dress every row the policy lists, not a fixed few")
    if "row.isClickable" not in device_tests:
        errors.append(
            "MenuContractSmokeTest must assert an inert row still answers a tap: that is the "
            "whole point of dimming without disabling"
        )

menu_tests = read(TEST / "PhormiBrowserMenuTest.kt")
for phrase in ("pageRows", "rowEnabled", "pageRowHint", "EXTRA_PAGE_BLANK", "applyPageRows"):
    if phrase not in menu_tests:
        errors.append(f"PhormiBrowserMenuTest must pin the shared page-row rule ({phrase})")

doc = prose(read(ROOT / "docs/BROWSER_SECURITY.md"))
for phrase in (
    "## Ghost mode",
    "separate process",
    "separate Chromium data directory",
    "refuses to open",
    "two ways to be private",
    "erased instead",
    "cannot inherit the last one",
    "offer and the run are two different questions",
    "PhormiGhostPolicy.canOffer",
    "refused Ghost mode on **every device**",
    "PhormiGhostPolicy.privateDataDirectory",
    "PhormiGhostPolicy.DATA_SUFFIX",
    "never erases the default profile",
    "engine the user chose",
    "window a page opens becomes a Ghost tab",
    "location decision is not remembered",
    "remembered for **that session only**",
    "PhormiGhostPolicy",
    "audit_menu.py",
):
    if phrase not in doc:
        errors.append(f"docs/BROWSER_SECURITY.md must state {phrase!r}")

status = prose(read(ROOT / "docs/FEATURE_COMPLETION_STATUS.md"))
for phrase in (
    "## Ghost and menu pass",
    "no window a page asked for",
    "engine the user never chose",
    "wiped the default profile",
    "**per-application**",
    "eleven actions no menu could emit",
    "EXTRA_PAGE_URL",
    "EXTRA_PAGE_BLANK",
    "still clickable",
    "PhormiGhostPolicyTest",
    "tools/audit_menu.py",
    "Teeth-tested against 43 injected defects",
):
    if phrase not in status:
        errors.append(f"docs/FEATURE_COMPLETION_STATUS.md must record {phrase!r}")

# A dated record of an older pass stays, but a claim in it that is no longer true has to say so.
fixes = prose(read(ROOT / "docs/FIXES_APPLIED.md"))
if "`ACTION_SETTINGS` is now actually emitted" in fixes and "Correction (2026-11-29)" not in fixes:
    errors.append(
        "docs/FIXES_APPLIED.md claims `ACTION_SETTINGS` is emitted: that branch is gone, so the "
        "old record needs its correction beside it"
    )

readme = read(ROOT / "README.md")
if "tools/audit_menu.py" not in readme:
    errors.append("README.md must list tools/audit_menu.py with the other audits")

if errors:
    print("PHORMI MENU AND GHOST AUDIT: FAIL")
    for error in errors:
        print(f"  - {error}")
    sys.exit(1)

print(
    "PHORMI MENU AND GHOST AUDIT: PASS (Ghost mode opens only when it can be private, erases "
    "only what it owns, opens the windows a page asks for and searches with the engine the user "
    "chose; both menus share one verdict on what needs a page, one sentence for why it cannot "
    "act, and every action they emit is handled)"
)
