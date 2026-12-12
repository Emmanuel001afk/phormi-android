#!/usr/bin/env python3
"""Static guardrails for the desktop (.exe) replica of Phormi.

The desktop build is a second implementation of rules the Android app already ships, so the
failure mode that matters is *drift*: a rule changed on one side, a vector table trimmed until it
passes, a capability claimed that the webview does not have, a private session that quietly writes
something down. This audit is source-only and needs no display, no webview and no packaging — it
reads the desktop package, imports the parts that are pure Python, and checks the vectors, the
two parity suites, the spec, the build script and the workflow that produce the binary.

It deliberately mixes two kinds of check. String pins catch a construct being removed; the
semantic checks — importing `phormi_desktop` and asking it questions — catch a construct being
kept but gutted, which is the harder thing to notice in review.
"""
from __future__ import annotations

import ast
import atexit
import importlib.util
import json
import re
import shutil
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DESKTOP = ROOT / "desktop"
PACKAGE = DESKTOP / "phormi_desktop"
TESTS = DESKTOP / "tests"
VECTORS = ROOT / "tools/policy_vectors"
WORKFLOWS = ROOT / ".github/workflows"
KOTLIN_TEST = ROOT / "app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt"
errors: list[str] = []

sys.path.insert(0, str(DESKTOP))


def read(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def require(text: str, needle: str, message: str) -> None:
    if needle not in text:
        errors.append(message)


def forbid(text: str, needle: str, message: str) -> None:
    if needle in text:
        errors.append(message)


def require_re(text: str, pattern: str, message: str) -> None:
    if not re.search(pattern, text):
        errors.append(message)


def forbid_re(text: str, pattern: str, message: str) -> None:
    if re.search(pattern, text):
        errors.append(message)


def prose(text: str) -> str:
    """Documentation as a matcher sees it: markup and line wrapping are not the sentence.

    A doc pin that has to match the exact bytes of a wrapped, bolded, backticked line is a pin that
    breaks when somebody rewraps a paragraph or marks a path as code — and a pin that breaks for
    formatting gets loosened, which is how a doc check stops checking. So prose is lowercased, its
    markup dropped and its whitespace collapsed before either side is compared.
    """
    for markup in ("**", "`", "*"):
        text = text.replace(markup, "")
    return re.sub(r"\s+", " ", text).strip().lower()


def code_lines(text: str) -> str:
    """Source with its docstrings and comments blanked out, for forbidding a construct.

    A guard that forbids a pattern also matches the paragraph explaining why the pattern is
    forbidden, so the explanation has to go for the guard to pass — and then the reason is gone
    from the code that needs it. Blanking is done with a character scan rather than a regex,
    because a regex that strips comments cannot tell one from a string literal built out of the
    same two characters.
    """
    out: list[str] = []
    quote = ""
    for line in text.splitlines():
        if quote:
            end = line.find(quote)
            if end < 0:
                out.append("")
                continue
            line = line[end + len(quote):]
            quote = ""
        result: list[str] = []
        index = 0
        while index < len(line):
            triple = line[index:index + 3]
            if triple in ('"""', "'''"):
                end = line.find(triple, index + 3)
                if end < 0:
                    quote = triple
                    break
                index = end + 3
                continue
            if line[index] == "#":
                break
            result.append(line[index])
            index += 1
        out.append("".join(result))
    return "\n".join(out)


def forbid_code(text: str, needle: str, message: str) -> None:
    """Forbid a construct in the code, ignoring the prose that explains the ban."""
    if needle in code_lines(text):
        errors.append(message)


def require_phrase(text: str, phrase: str, message: str) -> None:
    """Fail when a sentence of documentation is missing, ignoring markup and wrapping."""
    if prose(phrase) not in prose(text):
        errors.append(message)


def block(source: str, header: str) -> str:
    """A def/class body, cut by indentation.

    Member-scoped on purpose: a pin that matches anywhere in a 900-line module is a pin that
    passes when the construct it guards has moved somewhere it does not belong.
    """
    lines = source.splitlines()
    for index, line in enumerate(lines):
        if header in line:
            indent = len(line) - len(line.lstrip())
            body = [line]
            for following in lines[index + 1:]:
                stripped = following.strip()
                if stripped and (len(following) - len(following.lstrip())) <= indent:
                    break
                body.append(following)
            return "\n".join(body)
    errors.append(f"cannot locate {header!r}")
    return ""


# -----------------------------------------------------------------------------------------
# The generated vectors: the contract both implementations are held to.
# -----------------------------------------------------------------------------------------

REQUIRED_SECTIONS = {
    "environment.json": {"countLabel", "deletePlan", "environments", "isManaged", "nameProblem",
                         "newTabEnvironment", "normalize"},
    "ghost.json": {"availability", "incomingUrl", "nextActiveIndex", "privateDataDirectory",
                   "staleProfiles", "tabLabel"},
    "search.json": {"browseUrl", "encode", "offeredNames", "searchDestination"},
    "navigation.json": {"looksLikeHostName", "resolve"},
}
#: The teeth runner breaks at least this many rules on purpose. A floor rather than an exact
#: count, so adding an injection never needs an audit edit — but deleting them does.
MINIMUM_INJECTIONS = 50

MINIMUM_CASES = {
    ("environment.json", "newTabEnvironment"): 400,
    ("environment.json", "nameProblem"): 60,
    ("environment.json", "deletePlan"): 20,
    ("ghost.json", "privateDataDirectory"): 50,
    ("ghost.json", "availability"): 20,
    ("search.json", "browseUrl"): 200,
    ("search.json", "searchDestination"): 90,
    ("navigation.json", "resolve"): 40,
}

tables: dict[str, dict] = {}
for filename, sections in REQUIRED_SECTIONS.items():
    path = VECTORS / filename
    if not path.is_file():
        errors.append(f"missing vector table {path.relative_to(ROOT)}")
        continue
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except ValueError as exc:
        errors.append(f"{filename} is not valid JSON: {exc}")
        continue
    tables[filename] = payload
    if set(payload) != sections:
        errors.append(f"{filename} sections are {sorted(payload)}, expected {sorted(sections)}")
    for section, floor in MINIMUM_CASES.items():
        if section[0] != filename:
            continue
        cases = payload.get(section[1])
        if not isinstance(cases, list) or len(cases) < floor:
            errors.append(
                f"{filename}:{section[1]} holds {len(cases) if isinstance(cases, list) else 0} "
                f"cases; a table trimmed below {floor} cannot be pinning the rule any more"
            )

search_table = tables.get("search.json", {})
queries = {case.get("query") for case in search_table.get("encode", [])}
if "café" not in queries or "🎉 party" not in queries:
    errors.append(
        "search.json lost its non-ASCII queries: regenerate with -Dstdout.encoding=UTF-8, "
        "because a JVM whose stdout is not UTF-8 turns them into '?' and the corrupted input "
        "still produces a plausible-looking expected value"
    )

# Both sides have to read the same tables, or the contract is only enforced on one of them.
parity_py = read(TESTS / "test_policy_parity.py")
parity_kt = read(KOTLIN_TEST)
for filename in REQUIRED_SECTIONS:
    require(parity_py, f'load("{filename}")',
            f"desktop/tests/test_policy_parity.py must check {filename}")
    require(parity_kt, f'vectors("{filename.removesuffix(".json")}")',
            f"PhormiDesktopParityTest.kt must check {filename}")
require(parity_kt, "PhormiNavigation.looksLikeHostName(",
        "PhormiDesktopParityTest.kt must ask the omnibox heuristic, not only name its table")
require(parity_kt, "PhormiNavigation.resolve(",
        "PhormiDesktopParityTest.kt must ask the omnibox rule, not only name its table")
require(parity_kt, "URLEncoder.encode(",
        "PhormiDesktopParityTest.kt must ask the real encoder the desktop port imitates")
require(parity_kt, "Charsets.UTF_8",
        "PhormiDesktopParityTest.kt must read the vectors as UTF-8 rather than as the platform default")
if not parity_kt:
    errors.append("missing PhormiDesktopParityTest.kt: the Android side of the parity contract")

# -----------------------------------------------------------------------------------------
# The capability map: what each webview may be asked to do.
# -----------------------------------------------------------------------------------------

platform_source = read(PACKAGE / "platform.py")
try:
    from phormi_desktop import platform as platform_module  # noqa: E402
except Exception as exc:  # pragma: no cover - the package is pure stdlib, so this is a real failure
    errors.append(f"cannot import phormi_desktop.platform: {exc}")
    platform_module = None

#: The renderer strings pywebview's own platform modules publish, read out of
#: webview/platforms/*.py (6.2.1): cef.py:25, cocoa.py:53, edgechromium.py:55, gtk.py:46,
#: mshtml.py:38. A typo here is silent — an unknown renderer falls through to "weakest case" —
#: so the strings are pinned rather than trusted.
RENDERER_STRINGS = ("edgechromium", "gtkwebkit2", "wkwebview", "mshtml", "qt", "cef")

if platform_module is not None:
    for name in RENDERER_STRINGS:
        if name not in platform_module.WEBVIEW_NAMES:
            errors.append(f"platform.py does not know the renderer string {name!r}")
    if platform_module.PROFILE_FOLDER_RENDERERS != frozenset({"edgechromium", "gtkwebkit2"}):
        errors.append(
            "profile folders are claimed for a renderer that does not have them: "
            f"{sorted(platform_module.PROFILE_FOLDER_RENDERERS)}"
        )
    if platform_module.PRIVATE_RENDERERS != frozenset({"edgechromium", "gtkwebkit2"}):
        errors.append(
            "private sessions are claimed for a renderer that does not have them: "
            f"{sorted(platform_module.PRIVATE_RENDERERS)}"
        )
    for bundled in platform_module.BUNDLED_ENGINE_RENDERERS:
        if bundled in platform_module.PROFILE_FOLDER_RENDERERS or bundled in platform_module.PRIVATE_RENDERERS:
            errors.append(f"{bundled} ships its own engine and must not be given capabilities")
        if platform_module.is_os_provided(bundled):
            errors.append(f"{bundled} is a bundled engine, so is_os_provided must be False")
    weakest = platform_module.capabilities(None)
    if weakest.profile_folders or weakest.private_sessions:
        errors.append("an unknown webview must be treated as the weakest case, not guessed at")
    for renderer in RENDERER_STRINGS:
        caps = platform_module.capabilities(renderer)
        if caps.profile_folders is False and not caps.environment_reason():
            errors.append(f"{renderer} cannot hold environments but gives no reason")
        if caps.private_sessions is False:
            sentence = caps.private_reason() or ""
            require_phrase(sentence, "Nothing was erased and normal browsing is unchanged.",
                           f"{renderer}'s private refusal must say that nothing was erased")

require(platform_source, "props.UserDataFolder = cache_dir",
        "platform.py must cite where WebView2's per-profile folder comes from")
require(platform_source, "set_IsInPrivateModeEnabled",
        "platform.py must cite WebView2's in-private switch")
require(platform_source, "new_ephemeral",
        "platform.py must cite WebKitGTK's ephemeral context")
require(platform_source, "defaultDataStore",
        "platform.py must cite WKWebView's shared data store, which is why it gets no profiles")

# -----------------------------------------------------------------------------------------
# The session: one process, one profile, and a refusal before a window exists.
# -----------------------------------------------------------------------------------------

session_source = read(PACKAGE / "session.py")
browser_source = read(PACKAGE / "browser.py")
storage_source = read(PACKAGE / "storage.py")
settings_source = read(PACKAGE / "settings.py")
persistence_source = read(PACKAGE / "persistence.py")
notify_source = read(PACKAGE / "notify.py")
chrome_source = read(PACKAGE / "chrome.py")
main_source = read(PACKAGE / "__main__.py")
start_page_source = read(PACKAGE / "start_page.py")

try:
    from phormi_desktop import policy as policy_module  # noqa: E402
    from phormi_desktop import session as session_module  # noqa: E402
    from phormi_desktop import settings as settings_module  # noqa: E402
    from phormi_desktop import storage as storage_module  # noqa: E402
except Exception as exc:  # pragma: no cover
    errors.append(f"cannot import the desktop package: {exc}")
    policy_module = session_module = settings_module = storage_module = None

if session_module is not None:
    base = tempfile.mkdtemp(prefix="phormi-audit-")
    atexit.register(shutil.rmtree, base, True)
    for renderer, private in (("edgechromium", True), ("gtkwebkit2", True),
                              ("wkwebview", False), ("mshtml", False), (None, False)):
        ghost = session_module.parse_args(
            ["--ghost", "--base-dir", base], environ={"APPDATA": base}, renderer=renderer
        )
        refusal = session_module.start_refusal(ghost)
        if private and refusal:
            errors.append(f"{renderer} can be private but start_refusal said: {refusal}")
        if not private and not refusal:
            errors.append(f"{renderer} cannot be private but start_refusal allowed the session")
        mode, folder = session_module.webview_storage(ghost)
        if mode is not private:
            errors.append(f"{renderer}: webview_storage asked for private_mode={mode}")
        if private and not (folder or "").replace("\\", "/").endswith("/app_webview/ghost"):
            errors.append(f"{renderer}: the private folder is {folder!r}, not the app's own ghost directory")
        if renderer == "mshtml" and folder is not None:
            errors.append("MSHTML reads neither storage_path nor private_mode, so it gets no folder")
    plain = session_module.parse_args(["--environment", "Work", "--base-dir", base],
                                      environ={"APPDATA": base}, renderer="edgechromium")
    mode, folder = session_module.webview_storage(plain)
    if mode is not False:
        errors.append("a named environment must not be started in private mode")
    if not (folder or "").replace("\\", "/").endswith("/profiles/Work"):
        errors.append(f"a named environment's folder is {folder!r}, not profiles/Work")
    command = session_module.command_line(plain, environment="Play", url="https://x.example")
    for flag in (session_module.ENVIRONMENT_FLAG, "Play", session_module.URL_FLAG):
        if flag not in command:
            errors.append(f"the spawned command line for another profile is missing {flag}")
    if session_module.GHOST_FLAG in command:
        errors.append("a named environment must not be spawned as a private one")
    ghost_command = session_module.command_line(plain, ghost=True)
    if session_module.GHOST_FLAG not in ghost_command or session_module.ENVIRONMENT_FLAG in ghost_command:
        errors.append("a Ghost window is spawned with --ghost and no environment flag")
    carried = session_module.parse_args(
        ["--ghost", "--url", "https://a.example", "--url", "javascript:alert(1)", "--base-dir", base],
        environ={"APPDATA": base}, renderer="edgechromium",
    )
    if carried.urls != ("https://a.example",):
        errors.append(
            f"a private session carried {carried.urls} across the command line; only an ordinary "
            "web address may cross, and a rejected target must not become a blank tab"
        )

require(block(session_source, "def webview_storage"), "caps.private_sessions",
        "webview_storage must ask the capability map, not assume a webview")
require(block(session_source, "def start_refusal"), "caps.private_reason()",
        "a refused private session must be refused in the platform's own words")

# The refusal has to come before a window exists: a private window that cannot be private is not
# a private window, and the alternative this replaced erased the user's normal browsing.
start_block = block(browser_source, "def start(self)")
refusal_at = start_block.find("start_refusal")
window_at = start_block.find("_create_control_window")
if refusal_at < 0 or window_at < 0:
    errors.append("Browser.start must consult session.start_refusal and create the control window")
elif refusal_at > window_at:
    errors.append("Browser.start creates a window before it asks whether the session may exist")

# -----------------------------------------------------------------------------------------
# A private session leaves nothing behind.
# -----------------------------------------------------------------------------------------

persist_block = block(browser_source, "def persist")
require(persist_block, "if self.session.ghost:",
        "Browser.persist must return early for a private session")
ghost_at = persist_block.find("if self.session.ghost:")
write_at = persist_block.find("persistence.write")
if write_at < 0:
    errors.append("Browser.persist no longer writes the session at all")
elif ghost_at > write_at:
    errors.append("Browser.persist writes the session before it checks whether it is private")

if settings_module is not None:
    base = tempfile.mkdtemp(prefix="phormi-audit-settings-")
    atexit.register(shutil.rmtree, base, True)
    settings_module.write(base, settings_module.Settings(search_engine="Mojeek"))
    if settings_module.read(base).search_engine != "Mojeek":
        errors.append("settings did not survive a write")
    if settings_module.write(base, settings_module.Settings(search_engine="Qwant"), private=True):
        errors.append("a private session wrote to the shared settings file")
    if settings_module.read(base).search_engine != "Mojeek":
        errors.append("a private session changed the shared settings file")
    path = settings_module.settings_file(base)
    if path is None or "profiles" in path.parts:
        errors.append("settings must live outside every profile directory, so deleting an "
                      "environment does not delete the user's choices")
    engine, problem = settings_module.choose_engine("Ask Jeeves")
    if engine is not None or not problem:
        errors.append("an unknown engine must be refused rather than stored")
    if settings_module.Settings(search_engine=None).engine() != policy_module.DEFAULT_SEARCH_PROVIDER:
        errors.append("no engine chosen must mean the same default the phone ships with")
    if settings_module.Settings(new_tabs="Default").standing_choice(True) is not None:
        errors.append("a standing choice naming Default is not a standing choice")
    if settings_module.Settings(new_tabs="Work").standing_choice(False) is not None:
        errors.append("a standing choice must be dropped on a webview that cannot hold environments")

require(block(browser_source, "def _settings_refusal"), "self.session.ghost",
        "the settings refusal must be about private sessions")
require(block(browser_source, "def _save_settings"), "private=self.session.ghost",
        "saving settings must pass the session's privacy to the writer")
require(block(browser_source, "def shutdown"), "storage.forget",
        "closing a private session must forget its directory")
require(block(browser_source, "def shutdown"), "destroy_windows",
        "shutdown must not destroy windows the platform has already closed")
require(block(browser_source, "def on_window_closing"), "persist",
        "a closing window must save its session before the webview lets go of it")
forbid(block(browser_source, "def on_window_closing"), "storage.forget",
     "a private directory cannot be erased while the webview still holds its files")

if storage_module is not None:
    base = tempfile.mkdtemp(prefix="phormi-audit-storage-")
    atexit.register(shutil.rmtree, base, True)
    if storage_module.ghost_folder(base) != policy_module.private_data_directory(base, "ghost"):
        errors.append("ghost_folder must be the shared policy's answer, not a local path join")
    if storage_module.forget(None).ok:
        errors.append("forgetting nothing must not report success")
    missing = storage_module.forget(str(Path(base, "nothing-here")))
    if not missing.ok or missing.removed:
        errors.append("a directory that is not there is already forgotten")

ghost_folder_block = block(storage_source, "def ghost_folder")
require(ghost_folder_block, "policy.private_data_directory",
        "the private directory must come from the shared guard, not from a local path join "
        "(the docstring mentioning it is not the same as calling it)")
environment_folder_block = block(storage_source, "def environment_folder")
require(environment_folder_block, "policy.name_problem",
        "an environment folder must be refused by the shared name rule before it is created")
if environment_folder_block:
    problem_at = environment_folder_block.find("policy.name_problem")
    join_at = environment_folder_block.find("PROFILES_DIR_NAME")
    if problem_at < 0 or join_at < 0 or problem_at > join_at:
        errors.append("an environment folder is built before its name is refused")
if storage_module is not None:
    base = tempfile.mkdtemp(prefix="phormi-audit-names-")
    atexit.register(shutil.rmtree, base, True)
    for name in ("../escape", "a/b", "a\\b", "a:b", 'a"b', "", "  "):
        try:
            storage_module.environment_folder(base, name)
        except storage_module.StorageRefusal:
            continue
        errors.append(f"environment_folder accepted the name {name!r}, which cannot be a directory")
    if not storage_module.environment_folder(base, "Work").replace("\\", "/").endswith("/profiles/Work"):
        errors.append("a valid environment name did not become its own directory")
require(block(storage_source, "def prepare_private"), "fresh_session",
        "a restored private session must not be erased underneath itself")

# -----------------------------------------------------------------------------------------
# Deleting an environment: priced by the shared policy, in the process that owns it.
# -----------------------------------------------------------------------------------------

delete_block = block(browser_source, "def _close_and_delete")
require(delete_block, "policy.delete_plan",
        "a process started to delete must consult the shared plan itself")
require(delete_block, "plan.refusal",
        "a flag on a command line is not a decision: Default and Ghost stay undeletable")
require(block(browser_source, "def delete_environment"), "CLOSE_AND_DELETE_FLAG",
        "deleting another environment must start the process that owns it")
require(block(browser_source, "def delete_plan"), "policy.delete_plan",
        "the confirmation must be priced by the shared policy")
if policy_module is not None and policy_module.delete_plan("Default", 0).action is not None:
    errors.append("a refused delete must not also offer an action")

# -----------------------------------------------------------------------------------------
# The omnibox: the phone's rule, the phone's engine table, no hard-coded engine.
# -----------------------------------------------------------------------------------------

address_block = block(browser_source, "def normalize_address")
require(address_block, "policy.resolve_navigation",
        "the address bar must use the shared navigation rule")
require(address_block, "policy.search_destination",
        "a search must go where the shared table sends it")
for name, source in (("browser.py", browser_source), ("chrome.py", chrome_source),
                     ("session.py", session_source), ("settings.py", settings_source),
                     ("persistence.py", persistence_source), ("__main__.py", main_source),
                     ("start_page.py", start_page_source)):
    forbid(source, "google.com/search",
           f"{name} hard-codes a search engine; the table lives in policy.py alone")
    forbid(source, "duckduckgo.com",
           f"{name} hard-codes a search engine; the table lives in policy.py alone")
if policy_module is not None:
    if policy_module.resolve_navigation("javascript:alert(1)").kind != policy_module.KIND_SEARCH:
        errors.append("a typed non-web scheme must become a search, never a navigation")
    if policy_module.resolve_navigation("version 1.5").kind != policy_module.KIND_SEARCH:
        errors.append("'version 1.5' is a phrase, not a host name")
    if policy_module.resolve_navigation("what.is").kind != policy_module.KIND_ADDRESS:
        errors.append("'what.is' is a host name")
    if policy_module.url_encode("a*b~c") != "a*b%7Ec":
        errors.append("the encoder must be java.net.URLEncoder: '*' stays, '~' is escaped")
    if policy_module.search_destination("Unknown Engine", "hello world") != \
            "https://www.google.com/search?q=hello+world":
        errors.append("an unknown engine must fall back to the table's fallback")
    if len(policy_module.offered_names()) < 12:
        errors.append("the engine list lost entries")

require(chrome_source, "search_engine_choice",
        "the chrome page must be able to change the engine")
require(chrome_source, "delete_plan",
        "the chrome page must price a delete before it asks for the click")
require(chrome_source, "state.environmentReason",
        "the chrome page must show why environments are unavailable")
require(chrome_source, "state.ghostReason",
        "the chrome page must show why a private window is unavailable")
require(chrome_source, "#3659E3", "the chrome page must use the brand palette from colors.xml")

# -----------------------------------------------------------------------------------------
build_script = read(DESKTOP / "build_exe.py")

# Reporting: a windowed .exe has no console, so a refusal needs somewhere to go.
# -----------------------------------------------------------------------------------------

forbid_re(main_source, r"^\s*print\(", "the entry point must report through notify, not print")
require(block(main_source, "def _say"), "notify.report",
        "the entry point's report must go through notify")
require(block(notify_source, "def report"), 'sys.platform != "win32"',
        "the dialog fallback is for the platform where a windowed build has no stdout")
require(block(notify_source, "def writable"), "write",
        "a stream that exists but raises must count as no stream")
require(notify_source, 'NO_DIALOG_VARIABLE = "PHORMI_NO_DIALOG"',
        "a caller that reads the exit code must have a way to say there is nobody to click a dialog")
require(block(notify_source, "def dialog_suppressed"), "os.environ.get",
        "the dialog is suppressed by what the caller said, not by a guess at the window station")
require(block(notify_source, "def report"), "dialog_suppressed()",
        "a suppressed report must not offer a modal dialog: on a machine with nobody at the "
        "keyboard that is a hang, not a message")
require(block(session_source, "def child_environment"), "NO_DIALOG_VARIABLE",
        "a spawned window must inherit the promise, or its refusal stacks a dialog on the bar "
        "that asked for it")
require(block(session_source, "def spawn"), "child_environment()",
        "a spawned window must be started with the child environment")
backend_source = read(PACKAGE / "backend_pywebview.py")
require(block(backend_source, "def spawn"), "child_environment()",
        "the backend's spawn must hand the child the same environment the session's does")
require(build_script, "CASE_TIMEOUT = 300",
        "each smoke case needs a budget: a onefile binary unpacks itself before it can answer, so "
        "a budget that is too tight reports a failure that is not one")
# A six-hour hang is the failure this section exists to prevent, so the pins are about budgets and
# about what a bounded wait is allowed to wait *on*.
forbid_code(build_script, "capture_output",
       "the smoke runner must not capture through pipes: on Windows a budget expiry kills the "
       "direct child and then drains the pipes again with no timeout at all, and a onefile "
       "binary's bootloader leaves a grandchild holding the write end — which is how a 180s "
       "budget became a six-hour job")
forbid_code(build_script, "subprocess.PIPE",
       "same reason as capture_output, spelled out: no pipe is ever handed to a onefile binary")
require(build_script, "BUILD_TIMEOUT = 2700", "PyInstaller needs a budget that has an end")
require(build_script, "SUITE_TIMEOUT = 600", "the suite needs a budget that has an end")
bounded_block = block(build_script, "def run_bounded")
require(bounded_block, "NamedTemporaryFile",
        "a bounded run must send output to files, which nothing has to wait on")
require(bounded_block, "kill_tree(process)",
        "a run that exceeds its budget must kill the whole tree, not just the direct child")
require(block(build_script, "def kill_tree"), "taskkill",
        "Windows has no process groups, so the tree has to be killed with taskkill /T")
require(block(build_script, "def run_suite"), "run_bounded",
        "the suite must run in a subprocess: an in-process suite has no timeout that means "
        "anything, because nothing is left to enforce it once the interpreter is inside a test")
require(build_script, "TIMEOUT_STREAK_LIMIT = 2",
        "a binary that cannot answer its first case must stop the smoke stage asking: seventy more "
        "minutes of identical timeouts is not diligence")
require(block(build_script, "def annotate"), "%25",
        "an annotation carrying a binary's output must escape the workflow-command characters, or "
        "the output is parsed as commands")
require(block(build_script, "def run_bounded"), "subprocess.DEVNULL",
        "a launched binary must never inherit this process's stdin")
require(block(build_script, "def describe"), "annotate",
        "the artifact's size and digest must be readable without the job log")
require(block(build_script, "def build"), "required",
        "a skipped build is only an error when a later stage was going to use the binary")
run_block = block(build_script, "def run(")
require(run_block, "return code, elapsed",
        "the smoke runner must report how long the binary took, or a build log cannot tell a slow "
        "onefile cold start from a process that will never answer")
smoke_block = block(build_script, "def smoke(")
# Counted per branch rather than matched once for the block: a pin that finds "elapsed" anywhere
# in smoke() passes while one of the two reporting branches stops carrying it, which is exactly how
# a pin ends up guarding the line that was never going to change. Counted rather than matched as
# literal sentences, so rewording a report does not silently unpin it either.
if smoke_block.count("elapsed:.1f") < 2:
    errors.append("both the passing and the failing smoke report must say how long the binary took")
require(smoke_block, "no verdict in",
        "a case that runs out of budget must say so in words, not as a bare timeout")
require(smoke_block, "return asked, len(cases), failures",
        "the smoke stage must report both what it asked and what it planned: either number alone "
        "lets a stage that stopped early read as a stage that finished")
require(smoke_block, "smoke asked {asked} of {len(cases)} cases",
        "the stage must state its verdict in a single annotation: a step keeps only its first ten, "
        "so a verdict emitted after fifteen per-case notices is the first thing dropped")
require(build_script, "smoke was skipped here, so this stage checked nothing",
        "a stage that did not smoke must not report a smoke count: '0 smoke checks passed' reads as "
        "a binary that failed every check rather than one that was never asked")
require(build_script, "if smoked < planned:",
        "a stage that asked fewer questions than it planned must not report success, even when "
        "nothing failed")
forbid_code(smoke_block, 'annotate("notice", f"{case.name}',
            "a per-case success notice must not be an annotation: a step keeps only its first ten, "
            "so the chatter crowds out the summary that carries the verdict")
require(smoke_block, "it said",
        "a wrong verdict must carry what the binary printed: a crash that happens to exit 1 is "
        "indistinguishable from a refusal otherwise")
require(smoke_block, "if streak >= TIMEOUT_STREAK_LIMIT:",
        "the smoke stage must stop asking after a streak of cases that never answered")
require(run_block, 'environment["PHORMI_NO_DIALOG"] = "1"',
        "the smoke runner must tell the binary there is no dialog to show, because a CI machine "
        "has nobody to click it away — and \"0\" is one of notify's off-values, so pinning the "
        "variable's name alone would pass with the dialog left switched on")
if run_block:
    set_at = run_block.find('environment["PHORMI_NO_DIALOG"] = "1"')
    run_at = run_block.find("run_bounded(")
    if set_at < 0 or run_at < 0 or set_at > run_at:
        errors.append("the smoke runner must set the no-dialog promise before it starts the binary")
require(block(main_source, "def take_renderer"), "del arguments",
        "--renderer must be taken out of the command line before it can reach a spawned window")

# -----------------------------------------------------------------------------------------
# The teeth runner: the file that proves the guards above have teeth.
# -----------------------------------------------------------------------------------------

teeth_path = ROOT / "tools" / "teeth_desktop_exe.py"
if not teeth_path.is_file():
    errors.append("tools/teeth_desktop_exe.py is missing, so the teeth claim in the documents "
                  "cannot be repeated by anybody")
else:
    teeth_source = read(teeth_path)
    injections = len(re.findall(r'(?m)^    \("', teeth_source))
    if injections < MINIMUM_INJECTIONS:
        errors.append(f"the teeth runner injects {injections} defects; at least "
                      f"{MINIMUM_INJECTIONS} are needed to cover the rules it claims to")
    require(teeth_source, "anchor_misses",
            "the teeth runner must report an injection it could not apply: one that never ran is "
            "not a guard that held")
    require(teeth_source, "filecmp.cmp",
            "the teeth runner must prove the tree came back byte-identically")
    require(teeth_source, "already red before",
            "the teeth runner must refuse to run against a tree that is already failing: with a "
            "broken audit every injection looks caught, and a runner that reports a perfect score "
            "while proving nothing is worse than no runner at all")
    require(teeth_source, "def reclaim(before:",
            "the teeth runner must reclaim the scratch its children drop: a guard registers its "
            "cleanup with atexit, and several injections here remove exactly that registration, "
            "so a child that is killed on timeout leaves its directories behind for the next run "
            "to trip over. This repository has already had a temp folder full enough to break the "
            "guards themselves.")
    require(teeth_source, "if path not in before",
            "the reclaim must only touch directories this run created: sweeping every phormi-* "
            "would delete the scratch of a guard that was already there")
    # Matching source text cannot prove a function does anything. Replacing the deletion with
    # `pass` leaves every phrase above in place, and this is the pin that catches it: it runs the
    # reclaim against a folder the audit owns and checks what actually came back.
    teeth_spec = importlib.util.spec_from_file_location("phormi_teeth_runner", teeth_path)
    teeth_module = importlib.util.module_from_spec(teeth_spec)
    try:
        teeth_spec.loader.exec_module(teeth_module)
    except Exception as exc:  # pragma: no cover
        errors.append(f"the teeth runner cannot be imported, so its reclaim cannot be run: {exc}")
    else:
        sandbox = Path(tempfile.mkdtemp(prefix="phormi-audit-teeth-"))
        atexit.register(shutil.rmtree, sandbox, True)
        kept, dropped = sandbox / "phormi-was-already-here", sandbox / "phormi-a-killed-child"
        for folder in (kept, dropped):
            (folder / "profiles" / "ghost").mkdir(parents=True)
            (folder / "settings.json").write_text("{}", encoding="utf-8")
        try:
            removed = teeth_module.reclaim({kept}, sandbox)
        except Exception as exc:  # pragma: no cover
            errors.append(f"the teeth runner's reclaim raised instead of reclaiming: {exc}")
            removed = -1
        if removed != 1:
            errors.append(f"the teeth runner's reclaim reported {removed} directories; it created "
                          "one to find and must delete exactly that one")
        if dropped.exists():
            errors.append("the teeth runner's reclaim found a directory a killed child dropped and "
                          "left it in place, which is the leak it exists to prevent")
        if not kept.exists():
            errors.append("the teeth runner's reclaim deleted a directory that was already there, "
                          "so running it would destroy the scratch of any other guard")
    require(teeth_source, "reclaimed = reclaim(before)",
            "the reclaim must sit in the finally block, so an injection that makes the runner "
            "return early still leaves nothing behind")
    require(teeth_source, "leaked scratch directories reclaimed",
            "the teeth runner must print how many directories it had to reclaim: a leak that is "
            "never counted is a leak nobody notices until the folder runs out of links")
    # It edits real files, so a workflow that ran it would break the build it was checking.
    for name in ("desktop-exe.yml", "code-quality.yml", "build-apk.yml"):
        forbid(read(WORKFLOWS / name), "teeth_desktop_exe",
               f"{name} must not run the teeth runner: it mutates the working tree on purpose")

# -----------------------------------------------------------------------------------------
# Packaging and CI.
# -----------------------------------------------------------------------------------------

spec = read(DESKTOP / "PhormiDesktop.spec")
require_re(spec, r"(?m)^\s*console=False,\s*$",
           "a browser .exe must not open a terminal; the flag has to be the EXE's argument, "
           "not only a claim in this spec's docstring")
require(spec, 'collect_submodules("webview")',
        "pywebview's platform modules are imported by name, so they must be collected")
require(spec, 'collect_data_files("webview")',
        "pywebview's injected JavaScript and interop assemblies must ship in the bundle")
require(spec, "phormi.ico", "the .exe should carry the app icon")
# A guard that fails for a reason other than the code is worse than no guard at all: these tools
# each make temp directories, and 65 006 of them accumulated in one session until ext4 refused to
# create another subdirectory — after which the audit reported failure and the suite reported 70
# errors with nothing wrong in either. So the cleanup is pinned, not left to habit.
for test_name, minimum in (("test_browser.py", 6), ("test_entry_point.py", 3)):
    source = (DESKTOP / "tests" / test_name).read_text(encoding="utf-8")
    require(source, "def scratch(prefix: str)",
            f"{test_name} must make its temp directories through one helper that reclaims them")
    require(source, "atexit.register(" + "shutil.rmtree, path, True)",
            f"{test_name}'s temp directories must be removed when the interpreter leaves")
    if source.count("scratch(") - 1 < minimum:
        errors.append(f"{test_name} makes fewer than {minimum} reclaimed temp directories")
    # The helper itself is the one place allowed to call mkdtemp, so take it out before forbidding.
    forbid_code(source.replace("path = tempfile.mkdtemp(prefix=prefix)", ""),
                "tempfile.mkdtemp(",
                f"{test_name} creates a temp directory that nothing reclaims")
# Assembled from two pieces, so these pins cannot satisfy themselves: a needle that appears intact
# in the file it scans is found by the line that looks for it, and the guard then passes whatever is
# done to the code it is guarding. The audit scans its own source here, and it also quotes this
# needle while pinning the test files -- so both quotes are split, or the second one keeps the
# first one satisfied no matter what is done to the cleanup.
RECLAIM = "atexit.register(" + "shutil.rmtree"


def temp_directories(source: str) -> tuple[int, int]:
    """Count the temp directories a tool really makes, and the cleanups it really registers.

    Counted from the syntax tree, not from the text. Both tools quote the needles they forbid or
    pin -- the audit quotes `tempfile.mkdtemp(` in order to ban it, and the teeth runner quotes two
    cleanup registrations in order to remove them from other files -- so a text count is wrong in
    both directions and would happily report a leak that is only a string.
    """
    made = reclaimed = 0
    for node in ast.walk(ast.parse(source)):
        if not isinstance(node, ast.Call):
            continue
        called = ast.unparse(node.func)
        if called == "tempfile.mkdtemp":
            made += 1
        elif (called == "atexit.register" and node.args
              and ast.unparse(node.args[0]) == "shutil.rmtree"):
            reclaimed += 1
    return made, reclaimed


for tool_name in ("audit_desktop_exe.py", "teeth_desktop_exe.py"):
    tool = (ROOT / "tools" / tool_name).read_text(encoding="utf-8")
    require(tool, RECLAIM,
            f"{tool_name} must remove the temp directories it makes, or running it repeatedly "
            "eventually breaks the filesystem underneath every later run")
    # Existence is not enough, and this guard proved it: when the reclaim above added a second
    # cleanup, the phrase survived the removal of every other one and the injection walked through.
    made, reclaimed = temp_directories(tool)
    if reclaimed < made:
        errors.append(f"{tool_name} makes {made} temp directories and registers cleanup for "
                      f"{reclaimed} of them, so {made - reclaimed} survive every run")

launcher = (DESKTOP / "launcher.py").read_text(encoding="utf-8")
require(launcher, "from phormi_desktop.__main__ import run",
        "the frozen entry point must import the package by name: a packager runs the script it is "
        "given as a top-level module with no parent package, so a relative import inside the "
        "package cannot work frozen however well it works unfrozen")
forbid_code(launcher, "from . import",
            "the launcher lives outside the package on purpose; a relative import in it fails the "
            "same way, and would fail only in the bundle")
require(launcher, "except BaseException",
        "the launcher must catch a failure to import the package at all: the frame that reports an "
        "import error cannot live in the module that failed to import, and in a windowed build an "
        "unhandled exception has nowhere to go but the packager's dialog")
require(launcher, "sys.stderr.write",
        "a windowed build has no console, but stderr still reaches whoever launched it, and the "
        "smoke runner captures exactly that")
require(launcher, "def run_argv(",
        "a test cannot set the command line of a packaged process on another machine, so the "
        "launcher needs a seam that takes argv explicitly")
require(spec, 'os.path.join(HERE, "launcher.py")',
        "the bundle must be built from the launcher, not from the package's own __main__.py")
forbid_code(spec, '"phormi_desktop", "__main__.py"',
            "pointing Analysis at the package's __main__.py is the defect itself: it runs with no "
            "parent package and its first relative import fails, so the binary answers nothing")
require(spec, 'collect_submodules("phormi_desktop")',
        "the app's own modules must be collected, not left to whatever the analysis happens to "
        "follow: a module missed here is a second ImportError of the same kind, in the bundle only")
require(spec, "disable_windowed_traceback=True",
        "a windowed build must not answer an unhandled exception with a modal dialog: on a machine "
        "with nobody at the keyboard that is a hang, and it is not declineable from outside because "
        "the dialog is the packager's rather than this app's")
run_frame = block(main_source, "def run(")
require(run_frame, "_say(", "the last frame must report an uncaught error as a sentence")
require(run_frame, "except SystemExit:", "an exit the app asked for must not be swallowed")
require(main_source, "raise SystemExit(run())",
        "the packaged entry point must go through the frame that reports, not straight to main")
for banned in ("PyQt5", "PySide6", "PyGObject"):
    require(spec, banned, f"a bundled engine or toolkit ({banned}) must be excluded from the build")
forbid(spec, "onefile=False", "the deliverable is one file, not a folder of DLLs")

main_block = block(build_script, "def main()")
require(main_block, "= run_suite()",
        "the build script must run the suite before packaging — a definition in the file is not "
        "a call in the build")
suite_at = main_block.find("= run_suite()")
build_at = main_block.find("build(")
if suite_at < 0 or build_at < 0 or suite_at > build_at:
    errors.append("the build script must run the suite *before* it packages anything")
require(build_script, "PyInstaller", "the build script must drive PyInstaller")
require(build_script, "sha256", "the build script must publish the artifact's hash")
require(build_script, '"--ghost"', "the smoke test must ask the built binary for a private window")
require(build_script, "def smoke(", "the built binary must be smoked, not just built")
require_re(build_script, r"if failures:\n\s+say\(\"::error::the built binary",
           "a failing smoke check must fail the build")
require(build_script, "code not in (0, 1)",
        "a crash is neither a pass nor a refusal, and must be reported as such")

workflow = read(WORKFLOWS / "desktop-exe.yml")
if not workflow:
    errors.append("missing .github/workflows/desktop-exe.yml: nothing builds the .exe")
else:
    require(workflow, "windows-latest", "the .exe has to be built on Windows")
    require(workflow, "build_exe.py", "the workflow must run the build script")
    require(workflow, "actions/upload-artifact@v4", "the workflow must publish the binary")
    require(workflow, "  push:\n    branches: [ main ]\n",
            "the workflow must build main on push and everything else through its pull request")
    forbid(workflow, "arena/",
           "a workflow pinned to one working branch builds every commit twice, and stops making "
           "sense the moment that branch is gone")
    require(workflow, "Ask the unfrozen source the same questions",
            "the .exe job needs a control: without one, 'the code hangs' and 'the bundle hangs' "
            "are indistinguishable, and they need opposite fixes")
    require(workflow, "# step reports failure for passing.\n          exit 0",
            "the control step must end on its own verdict: the shell wrapper ends a step with "
            "whatever the last native command returned, and here that is a refusal exiting 1 by "
            "design — so without it the step reports failure for passing. Pinned as the two "
            "lines together: a bare exit 0 also ends the negative check, so a pin on "
            "either alone is satisfied by the other")
    require(workflow, "python launcher.py --version",
            "the control must ask the script the packager actually freezes: `python -m "
            "phormi_desktop` proves the package imports, which was never the failure")
    forbid_code(workflow, "python -m phormi_desktop",
                "the control step asking the module instead of the launcher is how a defect that "
                "only exists in the frozen entry point goes unasked. forbid_code rather than "
                "forbid, because the step's own comment explains the ban and would match it")
    require(workflow, "the unfrozen source did not answer",
            "the control step must assert what the unfrozen source answered, not print it: a "
            "control that ends on a refusal exits 1 by design, so it looks failed either way")
    require(workflow, "cancel-in-progress: true",
            "a superseded commit must give up the runner: building one spends an hour of the "
            "scarcest runner this workflow uses to produce an artifact nobody will download")
    require(workflow, "timeout-minutes: 20",
            "the rules job must be bounded: it needs no display and no packaging")
    # Split into stages, because when one hangs the per-step start and end times say which — and
    # those are readable from the API even when the log archive is not.
    for stage in ("Run the desktop suite", "Build PhormiDesktop.exe with PyInstaller",
                  "Smoke the built binary", "Bundle the artifact"):
        require(workflow, f"- name: {stage}",
                f"the .exe job must run {stage!r} as its own step, so a hang names itself")
    require(workflow, "timeout-minutes: 50",
            "the PyInstaller step must be bounded by this workflow, not by GitHub's six hours")
    require(workflow, "timeout-minutes: 30",
            "the smoke step must be bounded by this workflow, not by GitHub's six hours")
    require(workflow, "timeout-minutes: 60",
            "the .exe job must be bounded — without a ceiling a stuck PyInstaller holds a runner "
            "for the six hours GitHub allows by default, which is a worse answer than a red job")
    require(workflow, "if-no-files-found: error",
            "a build that produced no binary must fail the job rather than publish nothing")
    require(workflow, "PhormiDesktop", "the published artifact must be named for the product")
    require(workflow, "pull_request:\n    branches: [ main ]",
            "the workflow must gate pull requests with a trigger of its own: the string appears in a "
            "release job's condition too, so asking only whether it appears somewhere is asking "
            "nothing, and a workflow with no pull-request trigger finds every defect on main")
    require(workflow, "audit_desktop_exe.py", "the workflow must run this audit")

quality = read(WORKFLOWS / "code-quality.yml")
require(quality, "audit_desktop_exe.py", "code-quality.yml must run this audit")

# -----------------------------------------------------------------------------------------
# Documentation.
# -----------------------------------------------------------------------------------------

readme = read(DESKTOP / "README.md")
require_phrase(readme, "WebView2", "the README must name the webview Windows provides")
require_phrase(readme, "pywebview", "the README must say what asks the OS for a webview")
require_phrase(readme, "One window is one profile.", "the README must state the profile-per-process rule")
require_phrase(readme, "tools/policy_vectors", "the README must say where the shared contract lives")
require_phrase(readme, "desktop/windows", "the README must say where the C# prototype lives")
require_phrase(readme, "It is not the shipping build",
               "the README must say that the C# prototype is not what ships")
require_phrase(readme, "one cookie jar",
               "the README must say what the prototype lacks: every tab sharing one cookie jar")

guide = read(ROOT / "docs/DESKTOP_WEBVIEW_BUILD.md")
require_phrase(guide, "UserDataFolder", "the guide must cite WebView2's per-profile folder")
require_phrase(guide, "IsInPrivateModeEnabled", "the guide must cite WebView2's in-private switch")
require_phrase(guide, "WKWebView", "the guide must explain the renderer that gets no private window")
require_phrase(guide, "Nothing was erased and normal browsing is unchanged.",
                 "the guide must quote the refusal that a private window costs nothing")
require_phrase(guide, "PhormiDesktop.exe", "the guide must name the artifact")

status = read(ROOT / "docs/FEATURE_COMPLETION_STATUS.md")
require_phrase(status, "## The desktop .exe", "FEATURE_COMPLETION_STATUS.md needs the desktop section")

# -----------------------------------------------------------------------------------------
# The start page and the window controls: both found by a person on a laptop, not by a check.
# -----------------------------------------------------------------------------------------

require(browser_source, "START_PAGE = start_page_module.START_PAGE",
        "the start page must be the local marker, not a URL: the phone's start page is a layout in "
        "the APK, and a replica that points at a domain nobody registered opens onto a dead page")
forbid_code(browser_source, "phormi.app",
            "no module may point at a domain that does not exist; the start page is rendered here")
create_tab = block(browser_source, "def _create_tab")
require(create_tab, "start_page_module.is_start_page",
        "a tab on the start page must be recognised before anything is fetched")
require(create_tab, "html=self._start_page_html()",
        "the start page must be loaded as markup of our own")
require(create_tab, "url=None if on_start else url",
        "the start page must not be asked of a server")
forbid_code(create_tab, "js_api",
            "a page window must never be given the bridge: pywebview exposes js_api to every page "
            "that window ever loads, so a remote site could call the browser's own methods")
require(browser_source, "def load_html(self, handle: Any, markup: str) -> None: ...",
        "the backend protocol needs a way to put a page of our own into a window")
for method in ("minimize", "maximize", "restore"):
    require(browser_source, f"def {method}(self, handle: Any) -> None: ...",
            f"the backend protocol needs {method}: a frameless bar with no minimise, maximise or "
            "close is not an application a Windows user can drive")
require(browser_source, "def home(self)", "the bar must be able to bring a page back to the start page")
require(browser_source, "def save_quick_access(self)",
        "the start page's tiles must be the user's own pages, kept from the bar which has the "
        "bridge, rather than a list of sites chosen for them")
minimise = block(browser_source, "def minimize_window")
require(minimise, "_every_window()",
        "minimise must take the bar down with the pages: minimising only the page leaves a strip "
        "floating over whatever the user minimised to")
maximise = block(browser_source, "def maximize_window")
require(maximise, "self.backend.restore(",
        "the same control must give the window its size back, or maximise is a one-way door")

require(start_page_source, 'SUBTITLE = "A little more room to explore."',
        "the start page must keep the phone's own words from activity_start_page.xml")
require(start_page_source, "chrome.css_variables()",
        "the start page must take its colours from the one table the bar uses, so the two cannot "
        "drift into different Phormis")
require(start_page_source, "NOT_HERE_YET",
        "what the phone's start page has and this one does not must be named on the page, not "
        "drawn as a button that fails when it is clicked")
forbid_code(start_page_source, "pywebview.api",
            "the start page must not call the bridge: it sits in a window that will later hold "
            "somebody else's website")

require(settings_source, "quick_access: tuple[str, ...] = ()",
        "the tiles a user keeps must survive the window that kept them")
require(settings_source, '"quick_access": list(settings.quick_access)',
        "the kept tiles must be written to the settings file outside every profile")

for method in ("load_html", "minimize", "maximize", "restore"):
    body = block(backend_source, f"def {method}")
    require(body, "managed.act(",
            f"{method} must be queued behind 'shown': pywebview wraps it in _shown_call, which "
            "blocks for twenty seconds and then fails when the window is not up yet")

require(chrome_source, 'id="window-controls"',
        "the bar must carry the window controls where a Windows user looks for them")
for control, call in (("minimize", "window_minimize"), ("maximize", "window_maximize"),
                      ("home", "home_page"), ("keep", "save_quick_access")):
    require(chrome_source, f'id="{control}"', f"the bar must draw a {control} control")
    require(chrome_source, f"call('{call}')", f"the {control} control must reach {call}")

suite_block = block(build_script, "def run_suite")
require(suite_block, 'PYTHONIOENCODING="utf-8"',
        "the suite child must be told its encoding: a Windows runner's preferred encoding is cp1252 "
        "and the suite carries a vector with an emoji in it, so a child left to the locale can die "
        "encoding its own report — a suite that fails for a reason other than the code")
require(suite_block, 'annotate("notice" if not failures else "error",',
        "the suite stage must name its verdict in an *annotation*, not only say it: it was the one "
        "stage whose failure reached nobody, because all it could report was 'exit code 1'. Pinned "
        "as the call rather than as the phrase, or replacing the annotation with a printed line "
        "satisfies the pin while losing the only channel that works")
require(suite_block, "desktop suite ran {ran.group(1)} checks, {failures} failed",
        "the suite's verdict must carry both numbers: how many ran and how many failed")
require(suite_block, "for line in broken[:8]",
        "the failing tests must be listed, and capped: a step keeps its first ten annotations, so an "
        "uncapped list would crowd out the count that says how bad it is")

require(main_source, "def _render_start_page(",
        "--start-page must exist: it is how the smoke stage proves the start page survived "
        "packaging, which a frozen bundle can lose while still answering --version")
render = block(main_source, "def _render_start_page")
require(render, "write_text(markup",
        "--start-page must write to a file, not to stdout: the packaged build is windowed and has "
        "no stdout, so a report printed there is a report nobody reads")
require(main_source, 'if "--start-page" in arguments:',
        "the flag must be dispatched: a renderer nobody calls is a flag that silently opens a "
        "window on a CI runner instead of writing a file")
require(smoke_block, "the bundle still contains a start page",
        "the smoke stage must prove the start page is in the bundle, by reading a file the binary "
        "wrote rather than by reading anything it printed")
require(guide, "What all of this did not prove",
        "the guide must say plainly that no check opens a window, and that the two defects a person "
        "found on a laptop were invisible to all of them")

# -----------------------------------------------------------------------------------------
# The installer: the difference between an artifact somebody has to fetch and an application
# that is installed on a laptop.
# -----------------------------------------------------------------------------------------

installer_script = DESKTOP / "installer" / "PhormiDesktop.iss"
entry_finder = DESKTOP / "installer" / "find_installed_app.ps1"
builder_path = DESKTOP / "build_installer.py"
builder = read(builder_path) if builder_path.is_file() else ""
desktop_workflow = read(WORKFLOWS / "desktop-exe.yml")

if not installer_script.is_file():
    errors.append("desktop/installer/PhormiDesktop.iss is missing, so nothing produces an installer "
                  "and the only Windows file this repository makes is one a person has to fetch from "
                  "behind a login and run from a folder they chose")
else:
    script = read(installer_script)
    # Comments come out before anything is forbidden. The script explains the absence of
    # [UninstallDelete] in a comment, and a guard that matched its own explanation would fail the
    # file for saying why it is right -- so the explanation would get deleted to satisfy the guard.
    directives = "\n".join(line for line in script.splitlines()
                           if not line.lstrip().startswith(";"))
    # Every pin below is on `directives`, not on `script`, and the reason is that a comment
    # explaining a directive has to quote it. Pinning the whole file let the script's own header --
    # which says why PrivilegesRequired is lowest and why MinVersion is 10.0 -- satisfy both pins
    # after the directives themselves had been changed, and two injected defects walked straight
    # through. A rule has to be pinned where it is a rule. The [Code] section keeps `script`, since
    # Pascal comments start with // and are not stripped here, and nothing in it is a directive.
    require(directives, "PrivilegesRequired=lowest",
            "the installer must ask for no administrator: a browser only an administrator can "
            "install is not installed by whoever is sitting at the laptop")
    require(directives, "PrivilegesRequiredOverridesAllowed=dialog",
            "anyone who does want it in Program Files for every account on the machine must be able "
            "to choose that rather than have the choice made for them")
    require(directives, "DefaultDirName={autopf}",
            "the install folder has to be the one Inno resolves from the privileges it was given, so "
            "a per-user install lands in the account and a per-machine one in Program Files")
    require(directives, 'Name: "{autoprograms}\\{#MyAppName}"',
            "there must be a Start Menu entry: it is where a person looks for a program they "
            "installed, and a program with no entry there is one they have to remember a path to")
    require(directives, "{cm:UninstallProgram",
            "the Start Menu folder must also offer the uninstall, which is where a person who does "
            "not know about Settings looks for it")
    require(directives, "{autodesktop}",
            "a desktop shortcut must be offered: a browser nobody can find on the desktop is one "
            "they will open from a folder again")
    require(directives, "UninstallDisplayName=",
            "the installed-applications list must show a name rather than an identifier")
    require(directives, "UninstallDisplayIcon={app}",
            "the installed-applications list must show this product's own icon")
    require(directives, "SetupIconFile=..\\assets\\phormi.ico",
            "the installer itself must carry the app icon")
    require(directives, "MinVersion=10.0",
            "Microsoft ended WebView2 support for Windows 7 and 8, so on those there is no renderer "
            "to use: refusing at the installer is the honest place to refuse, and installing anyway "
            "would install a window that cannot draw")
    require(directives, "SetupLogging=yes",
            "an install that fails on somebody's laptop has to be explainable from a file they can "
            "send, and the log is off by default")
    require(directives, "#ifndef AppVersion",
            "the script must refuse to compile with no version given to it, rather than fall back to "
            "one written where it can go stale")
    require(directives, "#error AppVersion must be passed as /DAppVersion=",
            "the version must come from the build, which reads the module the packaged program "
            "answers --version from: a version written by hand in the script is a version that can "
            "disagree with the program inside it and with the uninstall entry")
    require(directives, "AppVersion={#AppVersion}",
            "the version shown in the installed-applications list must be the one the build gave")
    require(directives, "VersionInfoVersion={#AppVersion}",
            "the installer file's own version resource must agree with the version it installs, "
            "because that is what a person reads in the file's properties before running it")
    identifier = re.search(r'(?m)^APP_ID = "(\{[0-9A-F-]+\})"$', builder)
    if not identifier:
        errors.append("build_installer.py no longer states the installer's identifier, so nothing "
                      "can check that the script and the stage agree on it")
    else:
        require(directives, "AppId={{" + identifier.group(1)[1:],
                "the installer's identifier must be the one the build stage expects: two identifiers "
                "is two installations side by side, and an upgrade then installs a third")
    carried = [line for line in directives.splitlines()
               if "MicrosoftEdgeWebview2Setup.exe" in line and "Source:" in line]
    if len(carried) != 1:
        errors.append(f"the installer carries the WebView2 bootstrapper {len(carried)} times in "
                      "[Files]; it has to be exactly once, and unconditionally")
    else:
        forbid(carried[0], "Check:",
               "the bootstrapper must not be carried conditionally: an installer compiled without it "
               "installs a browser that cannot draw a page on a machine with no runtime, and the "
               "compile has to fail instead")
    require(directives, 'Source: "..\\dist\\{#MyAppExeName}"',
            "the installer installs the program the build stage produced, from where it put it")
    require(directives, "Check: WebView2IsMissing",
            "the bootstrapper must run only when the runtime is genuinely absent, or every install "
            "fetches a runtime the machine already has")
    require(directives, "waituntilterminated",
            "the installer must not report success while the renderer is still being fetched: that "
            "hands somebody a window that draws nothing, which is the failure this browser was "
            "reported for")
    require(directives, "skipifsilent",
            "a silent install must not launch the browser afterwards; on a runner with no desktop "
            "that is a window nobody closes")
    forbid(directives, "[UninstallDelete]",
           "the uninstaller must not be given anything to delete beyond the program: the user's "
           "environments and settings live in %APPDATA%\\Phormi, and an uninstaller that takes them "
           "has deleted something nobody asked it to delete")
    forbid(directives, "Type: filesandordirs",
           "no uninstall rule may remove a folder tree: this product writes the user's environments "
           "outside its own install folder and they have to survive it")
    require(script, "WOW6432Node\\Microsoft\\EdgeUpdate\\Clients",
            "the runtime is registered machine-wide under the 32-bit view, and reading only the "
            "64-bit one is how an installer comes to fetch a runtime that is already there")
    require(script, "RegQueryStringValue(HKCU",
            "the runtime is also registered per-user, and a machine where only that is true must not "
            "be told it has no renderer")
    require(script, "SuppressibleMsgBox",
            "a machine with no WebView2 after the attempt has to be told, in words that say what is "
            "missing and that nothing else is")
    forbid_re(script, r"(?<!Suppressible)MsgBox\(",
              "an ordinary MsgBox puts a dialog in front of a silent install, where nobody is there "
              "to dismiss it")

if not entry_finder.is_file():
    errors.append("desktop/installer/find_installed_app.ps1 is missing, so nothing can ask Windows "
                  "whether this product is installed, and the installer smoke cannot check the one "
                  "claim that makes it an application rather than a copied file")
else:
    finder = read(entry_finder)
    if "HKCU:" not in finder or "HKLM:" not in finder:
        errors.append("the installed-entry reader must read both the account's list and the "
                      "machine's, because which one holds the entry depends on the privileges the "
                      "installer was given")
    elif finder.index("HKCU:") > finder.index("HKLM:"):
        errors.append("the installed-entry reader looks at the machine before the account: this "
                      "installer registers itself per-user, so that is the list to read first")
    require(finder, "exit 0",
            "not being listed is an answer rather than an error, and the caller decides whether that "
            "answer is a failure")

if not builder:
    errors.append("desktop/build_installer.py is missing, so nothing compiles the installer or "
                  "proves that it installs anything")
else:
    launch_frame = block(builder, "def launch(")
    require(launch_frame, "except OSError as problem:",
            "handing a bounded runner a program that is not installed raises out of Popen, and a "
            "stage that dies on a traceback reports no verdict at all")
    require(launch_frame, "return 127",
            "a program that could not be started has to come back as a failure code rather than as "
            "an exception the caller did not expect")
    forbid_code(builder, "capture_output",
                "build_installer.py must not capture output through a pipe: a bounded child killed "
                "while a grandchild holds the write end drains that pipe with no timeout at all, "
                "which is how this build once held a Windows runner for six hours")
    forbid_code(builder, "subprocess.PIPE",
                "build_installer.py must not capture output through a pipe, for the same reason it "
                "must not use capture_output")
    require(builder, "from build_exe import",
            "the installer stage must use the bounded runner and the annotation channel the .exe "
            "build already has, rather than grow a second copy of them that can drift")
    smoke_frame = block(builder, "def install_smoke(")
    require(smoke_frame, "environ: Optional[dict]",
            "the smoke has to take the environment it works in: the folders are chosen by the "
            "environment, and a check that can only run against the real one cannot be checked at "
            "all on a machine that is not Windows")
    require(smoke_frame, "asked += 1",
            "every planned check has to be asked, and counted as asked")
    for claim in ("the installer runs silently and says it succeeded",
                  "the program is installed per-user, where no administrator was needed",
                  "the Start Menu has an entry a person can click",
                  "Windows lists it as an installed application",
                  "the installed program answers for itself",
                  "the installer carries no browser engine of its own",
                  "the uninstaller removes the program",
                  "the program is gone afterwards",
                  "the Start Menu entry is gone afterwards",
                  "Windows stops listing it as an installed application",
                  "the user's own environments survived all of it"):
        require(smoke_frame, claim, f"the installer smoke must still check that {claim}")
    require(smoke_frame, 'entry.get("version") != VERSION',
            "the version Windows lists has to be the version the program reports, and both have to "
            "come from one file")
    require(smoke_frame, "NO_BUNDLED_ENGINE_CEILING",
            "the size of the installer is the check that it carries no engine of its own")
    require(smoke_frame, "start_menu_shortcut",
            "the Start Menu check has to look for the shortcut itself. The first version looked for a "
            "folder of the product's own, passed here and failed on the runner, where the installer "
            "had put the entry at the top level of the Start Menu the way every other browser's is")
    require(builder, 'f"{APP_NAME}.lnk"',
            "what a person clicks in the Start Menu is a shortcut, and the check has to name the "
            "file rather than the folder it hoped to find it in")
    require(smoke_frame, "sentinel.write_text",
            "the claim that the user's data survived has to be checked against something written "
            "before the install, not against a folder that merely exists afterwards")
    ceiling = re.search(r"(?m)^NO_BUNDLED_ENGINE_CEILING = (\d+) \* 1024 \* 1024$", builder)
    if not ceiling:
        errors.append("the ceiling on the installer's size is no longer a stated number of "
                      "megabytes, so nothing can tell whether it still means anything")
    elif not 20 < int(ceiling.group(1)) < 150:
        errors.append(f"the installer's size ceiling is {ceiling.group(1)} MiB, which is either "
                      "below what this product is or above what a bundled engine would be, and in "
                      "both cases it proves nothing")
    require(launch_frame, 'detail = f"{Path(command[0]).name} could not be started',
            "the sentence has to name the program that could not be started: Windows' own error for "
            "a missing file says only that something was not found, so without the name the "
            "diagnosis reaches the log saying nothing was found and not what was looked for")
    find_frame = block(builder, "def find_iscc(")
    require(find_frame, "candidates is None",
            "the search for the compiler has to take the places to look as a parameter: whether one "
            "is installed is a fact about the machine, and a check whose answer depends on which "
            "machine it happened to run on proves nothing on the other one")
    require(builder, "ISCC_LOCATIONS",
            "the places Inno Setup installs itself have to be stated where they can be checked "
            "rather than buried inside the function that reads them")
    require(builder, r"Program Files (x86)\Inno Setup 6\ISCC.exe",
            "the 32-bit Program Files path is where Inno Setup puts its compiler, and it is the one "
            "the Windows runner image has")
    compile_frame = block(builder, "def compile_installer(")
    require(compile_frame, 'os.name != "nt"',
            "compiling an Inno Setup installer anywhere else is impossible, and the stage has to say "
            "so rather than report a compile it did not do")
    require(compile_frame, "the WebView2 bootstrapper",
            "the bootstrapper must be a required input: compiling without it would produce an "
            "installer that can leave the product unable to draw a page")
    require(compile_frame, "Inno Setup did not compile the installer",
            "a failed compile must name itself in an annotation and carry the last of what the "
            "compiler said, because the log is not always reachable from where it is read")
    require(compile_frame, "reported success but",
            "a compiler that exits 0 without producing the file it was asked for is a disagreement "
            "about where the installer lands, and has to be reported as one")
    require(compile_frame, r'"/DAppVersion=',
            "the compile must hand the version to the compiler rather than let the script invent one")
    main_frame = block(builder, "def main(")
    require(main_frame, "if smoked < planned:",
            "the installer stage must never be able to report success having asked fewer checks than "
            "it planned")
    require(main_frame, "cannot be checked on",
            "on a machine that cannot install anything the stage has to refuse, because a report of "
            "zero checks passed reads as a proof that was never attempted")

require(desktop_workflow, "Get-AuthenticodeSignature",
        "the WebView2 bootstrapper is downloaded from a URL, and what arrives has to be checked "
        "before anything is built with it")
require(desktop_workflow, "$signature.Status -ne 'Valid'",
        "a bootstrapper whose signature is not valid must stop the build")
require(desktop_workflow, "$signer -notmatch 'Microsoft'",
        "a bootstrapper signed by anybody other than Microsoft must stop the build: the URL being "
        "written in this repository is not a reason to trust what it returned")
require(desktop_workflow, "build_installer.py --skip-smoke",
        "compiling the installer must be its own step, so a compile that hangs is distinguishable "
        "from an install that hangs by the step timings alone")
require(desktop_workflow, "build_installer.py --skip-compile",
        "installing, using and uninstalling must be their own step, for the same reason")
require(desktop_workflow, "desktop/dist/PhormiDesktop-Setup.exe",
        "the installer must be in the published artifact: an installer nobody can download is not a "
        "product anybody can install")
require(desktop_workflow, "publish-installer:",
        "there must be a job that publishes a release, because an Actions artifact is behind a login "
        "and expires, which is right for proving a build and useless for handing somebody a product")
release_job = desktop_workflow.split("publish-installer:", 1)[1]
require(release_job, "if: github.ref == 'refs/heads/main'",
        "a release is published from main only: a pull request produces an artifact to be checked, "
        "not something to install on a laptop")
require(release_job, "github.event_name != 'pull_request'",
        "the release job must not run for a pull request, whatever else triggered it")
require(release_job, "contents: write",
        "publishing a release needs write permission, and this workflow's own default is read")
require(release_job, "gh release create desktop-latest",
        "the first publish has to create the release; a job that can only update one never publishes "
        "anything at all")
require(release_job, "--clobber",
        "an existing release has to be updated rather than fail the publish")
require(release_job, "sha256sum",
        "the checksums have to be computed from the files that are actually published, not restated "
        "from the build log")
require(release_job, "PhormiDesktop-checksums.txt",
        "the release must carry the SHA-256 of what it publishes, so a download from it can be "
        "checked by whoever downloaded it")
require(release_job, "**unsigned**",
        "the release notes must say the installer is unsigned and why, because the first thing "
        "anybody installing it meets is SmartScreen saying exactly that")

ignore_file = ROOT / ".gitignore"
if not ignore_file.is_file():
    errors.append("there is no .gitignore, so the WebView2 bootstrapper the build downloads can be "
                  "committed: it is Microsoft's file and it does not belong in this history")
else:
    require(read(ignore_file), "desktop/installer/WebView2/",
            "the bootstrapper the build downloads must be ignored: committing a third party's binary "
            "puts it in the history permanently, and it is fetchable and signed anyway")


if errors:
    print("PHORMI DESKTOP EXE AUDIT: FAIL")
    for error in errors:
        print(" -", error)
    sys.exit(1)
case_count = sum(
    len(section) for table in tables.values() for section in table.values() if isinstance(section, list)
)
print(
    "PHORMI DESKTOP EXE AUDIT: PASS "
    f"({case_count} vector cases in {len(tables)} tables, "
    "capability map, ghost, delete, omnibox, packaging, CI, docs)"
)
