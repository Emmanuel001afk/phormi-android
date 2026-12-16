#!/usr/bin/env python3
"""Guardrails for browser chrome organisation and keyboard sizing/lettering."""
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

def member(text, signature):
    """One member's source: from its signature to the next member, of any kind.

    Cutting at a fixed marker or a fixed window reads a neighbour's legal code as this
    member's mistake - a following `private fun applyFilter()` satisfies a check that
    `onConfigurationChanged` calls it.
    """
    if signature not in text:
        return ""
    rest = text[text.index(signature):]
    ends = [rest.find(marker, 10) for marker in ("\n    private fun ", "\n    override fun ", "\n    internal fun ", "\n    /**", "\n    @", "\n    companion ")]
    cuts = [found for found in ends if found >= 0]
    return rest[:min(cuts)] if cuts else rest


main = read(SRC / "MainActivity.kt")
chrome = read(SRC / "PhormiBrowserChrome.kt")
metrics = read(SRC / "PhormiKeyboardMetrics.kt")
service = read(SRC / "PhormiKeyboardServiceV2.kt")
resize = read(SRC / "PhormiKeyboardResizeOverlay.kt")
prefs = read(SRC / "PhormiKeyboardPreferences.kt")
settings = read(SRC / "PhormiBrowserSettingsActivity.kt")
browser_prefs = read(SRC / "PhormiBrowserPreferences.kt")
kbsettings = read(SRC / "PhormiKeyboardSettingsActivity.kt")

for token in ("PhormiBrowserChrome.resolve", "currentChromeState", "btn_top_back", "btn_top_forward"):
    if token not in main: errors.append(f"MainActivity must use {token}")
manifest = read(ROOT / "app/src/main/AndroidManifest.xml")
if 'android:screenOrientation="portrait"' in manifest or 'android:screenOrientation="sensorPortrait"' in manifest:
    errors.append("Phormi screens must not be locked to portrait")
if '.MainActivity' not in manifest or 'android:screenOrientation="fullUser"' not in manifest:
    errors.append("MainActivity must follow the user's rotation preference")
if "if (::startPageContainer.isInitialized) updateHomeChromeVisibility()" not in main:
    errors.append("MainActivity must recompute chrome ownership after rotation")
for token in ("topBack = navInTop", "bottom = browsing && state.bottomEnabled", "topSummary", "menuSummary", "blankPage", "refresh = chrome"):
    if token not in chrome: errors.append(f"chrome policy missing {token}")
if "Refresh is always visible" not in settings:
    errors.append("browser settings must explain the permanent refresh control")
if "Pull to refresh" not in settings:
    errors.append("browser settings must keep pull-to-refresh opt-in")

ns = "{http://schemas.android.com/apk/res/android}"
layout = ET.parse(RES / "layout/activity_main.xml")
nodes = {e.get(ns + "id", "").removeprefix("@+id/"): e for e in layout.iter() if e.get(ns + "id", "").startswith("@+id/")}
for name in ("top_toolbar", "bottom_toolbar"):
    value = nodes.get(name, {}).get(ns + "layout_height", "")
    m = re.fullmatch(r"(\d+)dp", value)
    if not m or int(m.group(1)) > 48: errors.append(f"{name} must stay <=48dp; found {value}")
ids = [e.get(ns + "id", "").removeprefix("@+id/") for e in layout.iter() if e.get(ns + "id", "").startswith("@+id/")]
for earlier, later in (("btn_top_back", "btn_top_forward"), ("btn_top_forward", "url_toolbar"),
                       ("url_toolbar", "btn_refresh"), ("btn_refresh", "tab_count"), ("tab_count", "btn_menu")):
    if earlier in ids and later in ids and ids.index(earlier) > ids.index(later):
        errors.append(f"top bar order must place {earlier} before {later}")

for token in ("PhormiKeyboardMetrics.windowHeightDp", "PhormiKeyboardMetrics.keyTextSp", "keyTextSize(", "keyTextScale"):
    if token not in service: errors.append(f"keyboard service must use {token}")
if "PhormiKeyboardMetrics.baseHeightDp" not in resize:
    errors.append("resize overlay must use the shared keyboard base height")
if "private const val TEXT_SCALE" not in prefs or "fun keyTextScale" not in prefs:
    errors.append("keyboard preferences must persist key lettering scale")
if "Key lettering" not in kbsettings or "Height" not in kbsettings:
    errors.append("keyboard settings must expose height and lettering controls")
if "baseHeight(): Int = 312" in service or "val keyboardBase = dp(312f)" in resize:
    errors.append("keyboard must not return to one fixed 312dp base height")

# --- the bottom-right of the keyboard: a line break and an action are two keys -----------
#
# One key used to do both jobs. It showed the action the field declared - Send, Go, Search,
# Done - and performed it, and it committed a line break only when there was no action to
# perform. So in the one field that needs both, a multi-line message box that also declares
# Send, the paragraph key and the send key could not exist at the same time: the user either
# sent the message or wrote the second paragraph somewhere else and pasted it in. These pins
# hold the two apart - a policy decides, both layouts ask it, and the command key never
# commits text again.
enter = read(SRC / "PhormiKeyboardEnterKeys.kt")
if not enter:
    errors.append("missing PhormiKeyboardEnterKeys: the line break and the editor action need one rule")
for token, why in (
    ("fun cluster(", "one rule that decides what the bottom-right of the keyboard holds"),
    ("val both = canPerformAction && multiLine",
     "the answer that a field which can hold a line break and declares an action gets both keys"),
    ("KIND_NEWLINE", "the line break as its own kind of key, so a tap on it cannot become the action"),
    ("KIND_ACTION", "the action as its own kind of key, so a tap on it cannot become a line break"),
    ("NEWLINE_DESCRIPTION", "the line break spoken as what it does: the glyph alone is not a description"),
    ("fun isFunctionKey", "one list of function-key labels, so styling and lettering cannot drift apart"),
    ("spaceWeight", "the width the second key costs, taken from the space key and not from the rest of the row"),
):
    if token not in enter:
        errors.append(f"PhormiKeyboardEnterKeys must keep {why}")
# Scoped to the member each rule belongs to. A rule the whole file satisfies *somewhere* is a
# rule any one layout can still break, and the two layouts that show this cluster are built by
# functions that never call each other - so a pin on the file passes while one of them guesses.
COMMIT_NEWLINE = r'commitText("\n"'
bottom_row = member(service, "private fun addBottomRow")
keypad = member(service, "private fun buildFieldKeypad")
command_key = member(service, "private fun sendEditorAction()")
newline_key = member(service, "private fun commitNewline()")
asks_action = member(service, "private fun canPerformEditorAction()")
asks_multiline = member(service, "private fun isMultiLineEditor()")

for label, source in (("the letter page's bottom row", bottom_row), ("the phone/date keypad", keypad)):
    if not source:
        errors.append(f"{label} is missing from the keyboard service")
        continue
    for token, why in (
        ("PhormiKeyboardEnterKeys.cluster(",
         "ask PhormiKeyboardEnterKeys what belongs on its right-hand end instead of guessing"),
        ("keys.forEach",
         "draw every key the policy returns: a field that needs a line break and an action "
         "needs both of them drawn"),
        ("commitNewline()",
         "send its line break key to commitNewline, so the key that says line break cannot send "
         "the message instead"),
        ("PhormiKeyboardEnterKeys.NEWLINE_DESCRIPTION",
         "describe its line break key out loud: the glyph on its own is not a description"),
    ):
        if token not in source:
            errors.append(f"{label} must {why}")

# The command key must not fall back to committing a line break. That fallback is exactly what
# made the two jobs mutually exclusive: one key had to choose, and a field that declared an
# action chose the action, leaving a message box with no way to start a paragraph.
if not command_key:
    errors.append("keyboard service must keep sendEditorAction as the command key")
elif COMMIT_NEWLINE in command_key:
    errors.append(
        "sendEditorAction must not commit a line break: that is commitNewline's key, and a key "
        "that can do either makes every field choose between a paragraph and sending"
    )
# ...and the line break key has to be the thing that commits one, or the pair is two keys
# doing the same job with different labels.
if not newline_key:
    errors.append("keyboard service must keep commitNewline: the line break needs a key of its own")
elif COMMIT_NEWLINE not in newline_key:
    errors.append("commitNewline must commit the line break itself, not delegate it back to the command key")

# Both questions are asked of the field rather than assumed. An action key that cannot reach
# the app is a button that lies; a line break key in a single-line field commits a character
# the field strips.
for label, source, token, why in (
    ("canPerformEditorAction", asks_action, "IME_FLAG_NO_ENTER_ACTION",
     "honour IME_FLAG_NO_ENTER_ACTION: a field that says Enter is not its action must not be "
     "shown a Send button"),
    ("canPerformEditorAction", asks_action, "IME_ACTION_UNSPECIFIED",
     "treat a field that declared no action as having none"),
    ("isMultiLineEditor", asks_multiline, "TYPE_TEXT_FLAG_MULTI_LINE",
     "answer from TYPE_TEXT_FLAG_MULTI_LINE: a single-line field strips a line break"),
):
    if not source:
        errors.append(f"keyboard service must keep {label}")
    elif token not in source:
        errors.append(f"{label} must {why}")
# One list of function-key labels, read by both the styling and the lettering. Two copies had
# already drifted - `=\<` was styled as a function key and lettered as a letter - and neither
# named the line break, so the paragraph key was drawn and lettered as though it were a letter.
for label, source in (("PhormiKeyboardServiceV2.kt", service), ("PhormiKeyboardMetrics.kt", metrics)):
    if "PhormiKeyboardEnterKeys.isFunctionKey" not in source:
        errors.append(f"{label} must read PhormiKeyboardEnterKeys.isFunctionKey instead of listing labels itself")
    if re.search(r"val special\s*=\s*label\s*==", source):
        errors.append(
            f"{label} must not keep its own list of function-key labels: two copies drift, and the "
            "key that only one of them names is drawn as a letter"
        )

if "installPullToRefresh" not in main:
    errors.append("pull-to-refresh must be installed on demand, not always wrapping the page")
if "swipeRefresh = findViewById" in main:
    errors.append("the browser must not always create a SwipeRefreshLayout")
if "isBlankUrl" not in chrome or "addressText" not in chrome:
    errors.append("chrome policy must own blank-tab address handling")
if "PhormiTabMemoryPolicy.DEFAULT_GRACE_MILLIS" not in main:
    errors.append("tab memory budget must honour the recently-used grace window")
if "PhormiDesktopMode.reflowScript()" not in main:
    errors.append("rotation must reflow pages instead of reloading them")
if "fullscreenSensorRotation(this@MainActivity)" not in main or "FULLSCREEN_SENSOR_ROTATION" not in settings:
    errors.append("fullscreen sensor rotation must be an explicit browser setting")
if not re.search(r"fullscreenSensorRotation\(this@MainActivity\).*?SCREEN_ORIENTATION_FULL_SENSOR.*?else\s*\{.*?SCREEN_ORIENTATION_USER\b", main, re.S):
    errors.append("fullscreen must use the device preference unless sensor rotation is enabled")
if not re.search(r"getBoolean\(FULLSCREEN_SENSOR_ROTATION,\s*false\)", browser_prefs):
    errors.append("fullscreen sensor rotation must default off")
if "SCREEN_ORIENTATION_FULL_USER" not in member(main, "private fun exitFullscreenVideo"):
    errors.append("fullscreen exit must restore ordinary browser orientation")
if "requestLoadUrl" not in main or "PhormiNetworkPolicy" not in main:
    errors.append("page navigation must use the LAN/HTTPS address policy")

for name in ("PhormiBrowserChromeTest.kt", "PhormiKeyboardMetricsTest.kt", "PhormiKeyboardEnterKeysTest.kt"):
    if not (ROOT / "app/src/test/java/com/uong/phormi" / name).is_file():
        errors.append(f"missing unit test {name}")
chrome_smoke = read(ROOT / "app/src/androidTest/java/com/uong/phormi/ChromeKeyboardSmokeTest.kt")
if not chrome_smoke:
    errors.append("missing ChromeKeyboardSmokeTest device coverage")
# Device coverage for the two rotation behaviours that no JVM test can reach: the same
# activity instance still showing the split, and the panes re-taken for the new height.
for token, why in (("rotationRetakesTheSplitRatio", "the split panes are re-measured for the new orientation"),
                   ("assertSame", "rotation does not rebuild the browser"),
                   ("messageBoxShowsTheLineBreakAndTheSendKeyTogether",
                    "a multi-line field that declares an action shows the line break and the action together"),
                   ('By.desc("New line")', "the line break key is found by what it is called out loud")):
    if token not in chrome_smoke:
        errors.append(f"ChromeKeyboardSmokeTest must cover that {why}")
fixture = read(ROOT / "app/src/debug/java/com/uong/phormi/KeyboardTestActivity.kt")
for extra, why in (('"multiline"', "a multi-line message box"), ('"ime_action"', "a field that declares an editor action")):
    if extra not in fixture:
        errors.append(
            f"the debug editor fixture must accept {extra} so a device test can build {why}: "
            "a field that needs both keys is the only place the two keys can be seen together"
        )
# TextView adds IME_FLAG_NO_ENTER_ACTION to every multi-line field, so a plain multi-line
# EditText can never be the field that asks for both keys. The fixture has to clear it, or the
# device test passes by never reaching the case it exists for.
# Matched as the expression, not the flag's name: the fixture's own comment explains the flag,
# so a check for the name alone passes with the clearing removed - a guard that cannot tell its
# documentation from the construct fails on the documentation and passes on the defect.
if "IME_FLAG_NO_ENTER_ACTION.inv()" not in fixture:
    errors.append(
        "the debug editor fixture must clear IME_FLAG_NO_ENTER_ACTION for its multi-line field: "
        "TextView adds it to every multi-line EditorInfo, so without clearing it no fixture can "
        "be a composer that declares an action, and the two keys can never be seen together"
    )
overview_smoke = read(ROOT / "app/src/androidTest/java/com/uong/phormi/TabOverviewSmokeTest.kt")
if "overviewSurvivesRotationWithItsSelection" not in overview_smoke:
    errors.append("TabOverviewSmokeTest must cover that rotation keeps the multi-selection")
# Neither device suite may assume its way out of a check. A test whose assumption fails
# is reported as skipped, not failed, so `--strict` stays green while the coverage the
# repository claims never ran. Anything genuinely optional belongs behind a condition
# that narrows the assertion, not one that abandons the test.
# The menu suite is guarded by tools/audit_menu.py; what belongs here is the rule every
# device suite answers to: nothing may assume its way out of an assertion, and nothing that
# an audit holds to a rule may be left out of the run. CI names its device classes
# explicitly, so a new suite compiles, is never executed, and reports green while proving
# nothing - which is the same failure a skipped assumption hides.
menu_smoke = read(ROOT / "app/src/androidTest/java/com/uong/phormi/MenuContractSmokeTest.kt")
browser_smoke = read(ROOT / "app/src/androidTest/java/com/uong/phormi/BrowserKeyboardSmokeTest.kt")
workflow = read(ROOT / ".github/workflows/code-quality.yml")
executed = re.search(r"testInstrumentationRunnerArguments\.class=([^\s>]+)", workflow)
if not executed:
    errors.append("code-quality.yml must name the device suites it runs")
else:
    for label in ("TabOverviewSmokeTest", "ChromeKeyboardSmokeTest", "MenuContractSmokeTest"):
        if f"com.uong.phormi.{label}" not in executed.group(1).split(","):
            errors.append(
                f"{label} is held to a rule by an audit but CI never executes it: a suite "
                "that does not run reports green while proving nothing"
            )
# A tap has to wait for the control it taps, and so does a lookup that reads one.
# `device.findObject` answers for the frame on screen right now, and the control a tap
# produces - a selection bar, a dialog button, the next layout's switcher - arrives in a
# later one. This is what turned a green build red on main: `btn_select_all_tabs` came back
# null the instant entering selection mode had not laid its bar out yet, and the suite
# reported a NullPointerException in the app instead of a control that never appeared.
for label, source in (("TabOverviewSmokeTest", overview_smoke), ("MenuContractSmokeTest", menu_smoke),
                      ("ChromeKeyboardSmokeTest", chrome_smoke), ("BrowserKeyboardSmokeTest", browser_smoke)):
    for number, line in enumerate(source.splitlines(), start=1):
        stripped = line.strip()
        # A comment that quotes the pattern it forbids is not a violation, and a guard that
        # cannot tell the two apart fails on its own documentation.
        if stripped.startswith(("*", "//", "/*")):
            continue
        if "device.findObject(" in line:
            errors.append(
                f"{label}.kt:{number} looks a control up without waiting for it: use "
                "device.wait(Until.findObject(...)) or the suite's tapping helper. A bare find "
                "answers for the frame on screen right now, so a control that arrives one frame "
                "later reads as a crash in the app instead of a test that says it never appeared"
            )
        if re.search(r"findObject\(.*\)\.(click|setText)\(", line) or \
                re.search(r"findObject\(.*\)\.text\s*=", line):
            errors.append(
                f"{label}.kt:{number} taps a control it did not wait for: use the suite's "
                "waiting helper, or a slower frame reads as a crash in the app"
            )
if "private fun clickSelector(selector: BySelector" not in overview_smoke:
    errors.append("TabOverviewSmokeTest must keep one waiting helper for every tap it makes")
if "private fun clickSelector(selector: BySelector" not in browser_smoke:
    errors.append("BrowserKeyboardSmokeTest must keep one waiting helper for every tap it makes")

for label, source in (("ChromeKeyboardSmokeTest", chrome_smoke), ("TabOverviewSmokeTest", overview_smoke),
                      ("MenuContractSmokeTest", menu_smoke)):
    if "Assume." in source or "org.junit.Assume" in source:
        errors.append(f"{label} must not use Assume: a skipped device test reports green while proving nothing")
# Structural, not a bare token: the word "skipped" appears in the validator's summary
# line too, so a check for it alone passes while the counting is gone.
validator = read(ROOT / "tools/annotate_device_failures.py")
for pattern, why in (("suite.get('skipped'", "count how many device tests were skipped"),
                     # Pinned to the conditional: the bare call also appears inside the
                     # block it guards, so checking for the call alone survives its removal.
                     ("if case.find('skipped') is not None:", "name each device test that was skipped")):
    if pattern not in validator:
        errors.append(f"annotate_device_failures.py must {why}: a skipped test reports green while proving nothing")
if "ChromeKeyboardSmokeTest" not in read(ROOT / ".github/workflows/code-quality.yml"):
    errors.append("device-smoke must run ChromeKeyboardSmokeTest")
for workflow in (".github/workflows/code-quality.yml", ".github/workflows/build-apk.yml"):
    if "audit_chrome_keyboard.py" not in read(ROOT / workflow):
        errors.append(f"{workflow} must run audit_chrome_keyboard.py")

# --- rotation: nothing is portrait-locked, and turning the phone re-lays-out ------------
#
# The browser was never locked to portrait, but rotation was mishandled in places: a
# translucent sheet that requested an orientation (a hard crash on API 26, this app's
# minSdk), split panes left at the old orientation's pixel heights, a start-page grid
# chunked for the width it no longer has, and content screens destroyed and rebuilt -
# restarting a video from zero, refetching a mailbox, emptying a multi-selection.
try:
    manifest_tree = ET.fromstring(manifest)
except ET.ParseError as exc:
    manifest_tree = None
    errors.append(f"AndroidManifest.xml does not parse: {exc}")
activities = {} if manifest_tree is None else {a.get(ns + "name", ""): a for a in manifest_tree.iter("activity")}

# Styles that make a window translucent or floating. On API 26 an activity using one of
# them throws "Only fullscreen opaque activities can request orientation" the moment it
# asks for one, so such an activity must not ask: a sheet inherits from what is behind it.
translucent = set()
style_parents = {}
for theme_file in sorted(RES.glob("values*/*.xml")):
    try:
        root_styles = ET.parse(theme_file).getroot()
    except ET.ParseError:
        continue
    for style in root_styles.iter("style"):
        name = style.get("name")
        parent = (style.get("parent") or "").removeprefix("@style/")
        if parent:
            style_parents[name] = parent
        for item in style:
            if item.get("name") in ("android:windowIsTranslucent", "android:windowIsFloating") \
                    and (item.text or "").strip().lower() == "true":
                translucent.add(name)
# A style that inherits from a translucent one is translucent too, so the second sheet
# somebody adds by inheritance is caught as well as the first.
sheet_styles = set(translucent)
while True:
    heirs = {name for name, parent in style_parents.items() if parent in sheet_styles}
    if heirs <= sheet_styles:
        break
    sheet_styles |= heirs
if not sheet_styles:
    errors.append("no translucent or floating style was found, so the sheet guard is not guarding")

for name, activity in activities.items():
    wanted = activity.get(ns + "screenOrientation") or ""
    if wanted in ("portrait", "sensorPortrait", "reversePortrait", "userPortrait", "locked"):
        errors.append(f"{name} is locked to portrait")
    theme = (activity.get(ns + "theme") or "").removeprefix("@style/")
    if theme in sheet_styles and wanted:
        errors.append(
            f"{name} uses the translucent/floating theme {theme} and must not request an "
            "orientation: on API 26 that throws 'Only fullscreen opaque activities can request orientation'"
        )

# An activity that overrides onConfigurationChanged without declaring the change never
# gets called: it is destroyed and rebuilt instead, and the override is dead code.
for source in sorted(SRC.glob("*Activity.kt")):
    text = read(source)
    if "override fun onConfigurationChanged(" not in text:
        continue
    activity = activities.get("." + source.stem)
    if activity is None:
        continue
    declared = (activity.get(ns + "configChanges") or "").split("|")
    for needed in ("orientation", "screenSize"):
        if needed not in declared:
            errors.append(
                f".{source.stem} overrides onConfigurationChanged but does not declare "
                f"{needed} in configChanges, so the override never runs"
            )

# Screens holding something the user is reading, watching or has selected survive a
# rotation by re-laying-out. The rest are cheap lists that a rebuild costs nothing.
for name in (".MainActivity", ".TabsOverviewActivity", ".PhormiMediaViewerActivity",
             ".PhormiDisposableEmailActivity", ".GhostActivity", ".PhormiZipViewerActivity",
             ".PhormiCodeViewerActivity"):
    activity = activities.get(name)
    if activity is None:
        errors.append(f"{name} is missing from the manifest")
        continue
    declared = (activity.get(ns + "configChanges") or "").split("|")
    for needed in ("orientation", "screenSize"):
        if needed not in declared:
            errors.append(f"{name} must survive rotation without being rebuilt ({needed} in configChanges)")

# The document viewer is the deliberate exception: its pages are bitmaps the width of the
# screen, so a rotation should re-render them - and must put the reader back on the page.
pdf = read(SRC / "PhormiPdfViewerActivity.kt")
if "override fun onSaveInstanceState(" not in pdf or "restoreReadingPosition(savedInstanceState)" not in pdf:
    errors.append("the PDF viewer must restore the reading position across its re-render")
elif "putFloat(" not in pdf:
    errors.append("the PDF reading position must be a fraction of the document, not pixels that mean nothing at the new width")

# Geometry measured in pixels for the old orientation has to be taken again.
if "override fun onConfigurationChanged(" not in main:
    errors.append("MainActivity must handle its declared configuration changes")
else:
    turned = member(main, "override fun onConfigurationChanged(")
    for token, why in (("applySplitRatio()", "the split panes are sized in pixels from their container"),
                       ("loadQuickAccessRows()", "the start-page grid is chunked by the screen width")):
        if token not in turned:
            errors.append(f"rotation must call {token}: {why}")
if "PhormiBrowserChrome.quickAccessColumns(" not in main:
    errors.append("the start page must ask the chrome policy how many tiles fit a row")
if "fun quickAccessColumns(" not in chrome:
    errors.append("PhormiBrowserChrome must own the quick-access column count")
overview_source = read(SRC / "TabsOverviewActivity.kt")
if "override fun onConfigurationChanged(" not in overview_source:
    errors.append("the overview must re-render on rotation")
else:
    turned_overview = member(overview_source, "override fun onConfigurationChanged(")
    if "applyFilter()" not in turned_overview:
        errors.append("the overview must re-render on rotation: its column count and card width come from the screen width")

if errors:
    print("PHORMI CHROME/KEYBOARD AUDIT: FAIL")
    for error in errors: print(" -", error)
    sys.exit(1)
print(
    "PHORMI CHROME/KEYBOARD AUDIT: PASS (top/bottom organisation, adaptive keyboard geometry "
    "and lettering, rotation re-lays-out instead of rebuilding and nothing is portrait-locked)"
)
