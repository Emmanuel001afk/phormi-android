#!/usr/bin/env python3
"""Teeth test for the desktop build: break each rule on purpose and see which guard notices.

**Never run this in CI, and never run it on a tree you have not committed.** It edits real files —
it deletes two of them — because a guard that is only ever shown a clean tree has never been shown
anything. Each injection is applied, both guards are run, the file is restored, and the restore is
compared byte for byte before the next one starts.

Both guards are run against the clean tree first, and the run is refused if either is already red
before a single injection: a broken audit "catches" everything, so a run like that reports a perfect
score while proving nothing.

Detection means "not green": ``tools/audit_desktop_exe.py`` exiting non-zero, *or* the desktop suite
failing. Both are recorded, because an injection caught only by the suite still means the product is
protected — and an injection caught by neither is the one worth knowing about.

So is an injection that could not be applied. When an anchor matches zero times the rule has moved
and the injection proves nothing; when it matches more than once the injection would be ambiguous.
Either is reported as loudly as a survivor, since an injection that never ran is not a guard that
held. That distinction is not theoretical: the first run of this file had two injections that
silently did nothing, and one of them was covering the rule it was written for.

    python3 tools/teeth_desktop_exe.py
"""

from __future__ import annotations

import argparse
import atexit
import filecmp
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

AUDIT = ["python3", "tools/audit_desktop_exe.py"]
SUITE = ["python3", "-m", "unittest", "discover", "-s", "desktop/tests", "-t", "desktop"]

# (name, path, find, replace, every)
#
# `find is None` deletes the file. `every` replaces all occurrences instead of requiring exactly
# one — needed for a corruption that appears in many cases, like a mangled non-ASCII query.
INJECTIONS: list[tuple] = [
    # ---- what a webview may be asked to do -------------------------------------------
    ("a bundled engine is given profile folders",
     "desktop/phormi_desktop/platform.py",
     "PROFILE_FOLDER_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2})",
     "PROFILE_FOLDER_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2, QT})"),
    ("WKWebView is claimed to be private",
     "desktop/phormi_desktop/platform.py",
     "PRIVATE_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2})",
     "PRIVATE_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2, WKWEBVIEW})"),
    ("a renderer string is misspelled",
     "desktop/phormi_desktop/platform.py",
     'EDGECHROMIUM = "edgechromium"',
     'EDGECHROMIUM = "edgechromiumm"'),
    ("an unknown webview is guessed at instead of treated as weakest",
     "desktop/phormi_desktop/platform.py",
     "        profile_folders=name in PROFILE_FOLDER_RENDERERS,",
     "        profile_folders=name not in BUNDLED_ENGINE_RENDERERS,"),

    # ---- one window is one profile ---------------------------------------------------
    ("a private session writes its tab list down",
     "desktop/phormi_desktop/browser.py",
     "        if self.session.ghost:\n            return\n        self.record.tabs",
     "        self.record.tabs"),
    ("a window is created before the session is asked whether it may exist",
     "desktop/phormi_desktop/browser.py",
     "        refusal = session_module.start_refusal(self.session)\n        if refusal:\n"
     "            return Outcome(False, refusal)\n",
     ""),
    ("a named environment is started in private mode",
     "desktop/phormi_desktop/session.py",
     "    return False, profile_folder(session)",
     "    return True, profile_folder(session)"),
    ("MSHTML is handed a storage folder it cannot read",
     "desktop/phormi_desktop/session.py",
     "        return caps.private_sessions, (folder if caps.profile_folders else None)",
     "        return caps.private_sessions, folder"),
    ("a private window carries a non-web target across the command line",
     "desktop/phormi_desktop/session.py",
     "        urls=tuple(kept for kept in (policy.incoming_url(url) for url in urls) if kept)"
     "\n        if ghost\n        else tuple(urls),",
     "        urls=tuple(urls),"),
    ("--renderer leaks into a spawned window's command line",
     "desktop/phormi_desktop/__main__.py",
     "            del arguments[index:index + 2]\n            return name",
     "            return name"),

    # ---- a flag is not a decision ----------------------------------------------------
    ("a delete stops consulting the shared plan",
     "desktop/phormi_desktop/browser.py",
     "        plan = policy.delete_plan(self.environment_label, closed)\n        if plan.refusal:",
     "        plan = policy.delete_plan(self.environment_label, closed)\n        if False:"),

    # ---- the omnibox and the search table --------------------------------------------
    ("the omnibox hard-codes an engine",
     "desktop/phormi_desktop/browser.py",
     "    return policy.search_destination(engine, target.value) or BLANK, None",
     '    return "https://www.google.com/search?q=" + target.value.replace(" ", "+"), None'),
    ("the omnibox stops using the shared navigation rule",
     "desktop/phormi_desktop/browser.py",
     '    target = policy.resolve_navigation(text or "")',
     '    target = policy.Target(policy.KIND_ADDRESS, (text or "").strip())'),
    ("the encoder becomes Python's quoter",
     "desktop/phormi_desktop/policy.py",
     "    out: list[str] = []",
     "    return query.replace(' ', '+')\n    out: list[str] = []"),
    ("a typed non-web scheme becomes a navigation",
     "desktop/phormi_desktop/policy.py",
     '        if scheme != "http" and scheme != "https":\n            return Target(KIND_SEARCH, raw)',
     '        if scheme != "http" and scheme != "https":\n            return Target(KIND_ADDRESS, raw)'),
    ("an engine is dropped from the shared table",
     "desktop/phormi_desktop/policy.py",
     '    ("Swisscows", "https://swisscows.com/en/web?query={query}"),\n',
     ""),
    ("the fallback engine stops being the table's fallback",
     "desktop/phormi_desktop/policy.py",
     'FALLBACK_PROVIDER = "Google"',
     'FALLBACK_PROVIDER = "Bing"'),

    # ---- the user's choices ----------------------------------------------------------
    ("a private session writes to the shared settings file",
     "desktop/phormi_desktop/settings.py",
     "    if path is None or private:\n        return False",
     "    if path is None:\n        return False"),
    ("an engine nobody knows is stored",
     "desktop/phormi_desktop/settings.py",
     "    if wanted not in policy.offered_names():",
     "    if False:"),
    ("settings move inside the profile directories",
     "desktop/phormi_desktop/settings.py",
     "    return Path(os.path.normpath(base_dir)) / SETTINGS_FILE_NAME",
     '    return Path(os.path.normpath(base_dir)) / "profiles" / SETTINGS_FILE_NAME'),
    ("no engine chosen stops meaning the default",
     "desktop/phormi_desktop/settings.py",
     "        return name if name in policy.offered_names() else policy.DEFAULT_SEARCH_PROVIDER",
     '        return name or "Bing"'),
    ("a standing choice naming Default is honoured",
     "desktop/phormi_desktop/settings.py",
     "        if not name or not supported or not policy.is_managed(name):",
     "        if not name or not supported:"),

    # ---- storage ---------------------------------------------------------------------
    ("forgetting nothing reports success",
     "desktop/phormi_desktop/storage.py",
     '        return Erase(folder=str(folder), ok=False, reason="There is no private directory to erase.")',
     "        return Erase(folder=str(folder), ok=True, reason=None)"),
    ("the private directory is joined locally instead of asked of the guard",
     "desktop/phormi_desktop/storage.py",
     "    return policy.private_data_directory(base, policy.DATA_SUFFIX)",
     '    return str(Path(base) / "app_webview" / "ghost")'),
    ("an environment folder is created before its name is refused",
     "desktop/phormi_desktop/storage.py",
     "    problem = policy.name_problem(name, existing)\n    if problem is not None:\n"
     "        raise StorageRefusal(problem)",
     "    problem = None"),
    ("a restored private session is erased underneath itself",
     "desktop/phormi_desktop/storage.py",
     "    if not fresh_session:\n        return Erase(folder=folder, ok=True, reason=None, removed=False)",
     "    if False:\n        return Erase(folder=folder, ok=True, reason=None, removed=False)"),
    ("the closing window erases the directory the webview still holds",
     "desktop/phormi_desktop/browser.py",
     "    def on_window_closing(self) -> None:",
     "    def on_window_closing(self) -> None:\n        storage.forget(self.profile_folder)"),

    # ---- reporting, and the dialog that is only for a person -------------------------
    ("the entry point prints instead of reporting",
     "desktop/phormi_desktop/__main__.py",
     "    notify.report(message, ok)",
     "    print(message)"),
    ("a suppressed report still offers a modal dialog",
     "desktop/phormi_desktop/notify.py",
     '    if not dialog_allowed or dialog_suppressed() or sys.platform != "win32":',
     '    if not dialog_allowed or sys.platform != "win32":'),
    ("a disabled variable suppresses the dialog a user should get",
     "desktop/phormi_desktop/notify.py",
     'OFF_VALUES = ("", "0", "false", "no", "off")',
     "OFF_VALUES = ()"),
    ("the smoke runner leaves the dialog switched on",
     "desktop/build_exe.py",
     '    environment["PHORMI_NO_DIALOG"] = "1"',
     '    environment["PHORMI_NO_DIALOG"] = "0"'),
    ("a spawned window is handed the parent's environment unchanged",
     "desktop/phormi_desktop/session.py",
     '    environment[NO_DIALOG_VARIABLE] = "1"',
     "    pass"),

    # ---- the shared contract ---------------------------------------------------------
    ("a vector table goes missing",
     "tools/policy_vectors/environment.json",
     None, None),
    ("the non-ASCII queries are corrupted to '?'",
     "tools/policy_vectors/search.json",
     "café", "caf?", True),
    ("the Android side of the parity contract is deleted",
     "app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt",
     None, None),
    ("the Kotlin suite stops asking the omnibox heuristic",
     "app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt",
     'PhormiNavigation.looksLikeHostName(case.getString("raw"))',
     'case.getBoolean("expected")'),

    # ---- the budgets, and what a bounded wait is allowed to wait on -------------------
    ("a timed-out child is killed but its grandchild is left running",
     "desktop/build_exe.py",
     "        kill_tree(process)",
     "        process.kill()"),
    ("PyInstaller is given a budget that never ends",
     "desktop/build_exe.py",
     "BUILD_TIMEOUT = 2700",
     "BUILD_TIMEOUT = 10 ** 9"),
    ("the suite goes back to running in-process, where no timeout can reach it",
     "desktop/build_exe.py",
     "    code, out, err, timed_out = run_bounded(command, HERE, SUITE_TIMEOUT, environ=environ)",
     '    code, out, err, timed_out = (0, "", "Ran 1 tests\nOK", False)'),
    ("the smoke runner hands a onefile binary a pipe to hold open",
     "desktop/build_exe.py",
     '        handles = {"stdout": out_file, "stderr": err_file}',
     '        handles = {"stdout": subprocess.PIPE, "stderr": subprocess.PIPE}'),
    ("the build and the smoke go back to being one unnamed step",
     ".github/workflows/desktop-exe.yml",
     "      - name: Build PhormiDesktop.exe with PyInstaller",
     "      - name: Build and smoke the binary"),
    ("the smoke step is left to GitHub's six-hour default",
     ".github/workflows/desktop-exe.yml",
     "        timeout-minutes: 30\n",
     ""),

    # ---- packaging -------------------------------------------------------------------
    ("a smoke case is given a budget it cannot meet",
     "desktop/build_exe.py",
     "CASE_TIMEOUT = 300",
     "CASE_TIMEOUT = 1"),
    ("the smoke stage stops saying how long a case took",
     "desktop/build_exe.py",
     'say(f"PASS {case.name} ({elapsed:.1f}s)")',
     'say(f"PASS {case.name}")'),
    ("a case that runs out of budget is reported as a bare timeout",
     "desktop/build_exe.py",
     'annotate("error", f"{case.name}: no verdict in {CASE_TIMEOUT}s")',
     'annotate("error", f"{case.name}: timed out")'),
    ("a traceback becomes a modal dialog again",
     "desktop/PhormiDesktop.spec",
     "disable_windowed_traceback=True,",
     "disable_windowed_traceback=False,"),
    ("the last frame raises instead of reporting",
     "desktop/phormi_desktop/__main__.py",
     '        _say(f"{APP_NAME} stopped on an error nothing caught: {exc!r}", False)',
     "        pass"),
    ("an exit the app asked for is swallowed by the last frame",
     "desktop/phormi_desktop/__main__.py",
     "    except SystemExit:\n        raise\n",
     ""),
    ("the packaged entry point goes straight to main",
     "desktop/phormi_desktop/__main__.py",
     "    raise SystemExit(run())",
     "    raise SystemExit(main())"),
    ("the control step reports failure for passing",
     ".github/workflows/desktop-exe.yml",
     "          # step reports failure for passing.\n          exit 0\n",
     "          # step reports failure for passing.\n"),
    ("a wrong verdict is reported without what the binary said",
     "desktop/build_exe.py",
     '                                  + (f"it said: {said[-900:]}" if said else "it said nothing"))',
     "                                  )"),
    ("the bundle is built from the package's own __main__",
     "desktop/PhormiDesktop.spec",
     'os.path.join(HERE, "launcher.py")',
     'os.path.join(HERE, "phormi_desktop", "__main__.py")'),
    ("the app's own modules are left to whatever the analysis follows",
     "desktop/PhormiDesktop.spec",
     'collect_submodules("phormi_desktop") + ',
     ""),
    ("the launcher imports the package relatively",
     "desktop/launcher.py",
     "from phormi_desktop.__main__ import run",
     "from .__main__ import run"),
    ("the launcher lets a failure to import escape",
     "desktop/launcher.py",
     "except BaseException as exc:",
     "except ValueError as exc:"),
    ("the launcher does not say it could not start",
     "desktop/launcher.py",
     'sys.stderr.write(f"PhormiDesktop could not start: {exc!r}',
     'sys.stderr.write(f"PhormiDesktop started: {exc!r}'),
    ("the control asks the module rather than the frozen entry point",
     ".github/workflows/desktop-exe.yml",
     "python launcher.py",
     "python -m phormi_desktop",
     True),
    ("a test leaves its profile root behind",
     "desktop/tests/test_browser.py",
     "atexit.register(shutil.rmtree, path, True)",
     "pass"),
    ("a test makes a temp directory nothing reclaims",
     "desktop/tests/test_browser.py",
     'scratch("phormi-test-")',
     'tempfile.mkdtemp(prefix="phormi-test-")'),
    ("a tool leaves the temp directories it made",
     "tools/audit_desktop_exe.py",
     "atexit.register(shutil.rmtree, base, True)",
     "pass",
     True),
    ("the teeth runner stops reclaiming the scratch its killed children drop",
     "tools/teeth_desktop_exe.py",
     "reclaimed = " "reclaim(before)",
     "reclaimed = 0"),
    ("the reclaim sweeps directories another run is still using",
     "tools/teeth_desktop_exe.py",
     "if path not in " "before",
     "if path.name"),
    ("the reclaim helper finds the directories and deletes none of them",
     "tools/teeth_desktop_exe.py",
     "shutil.rmtree(path, " "ignore_errors=True)",
     "pass"),
    ("the teeth runner never says how many directories it left behind",
     "tools/teeth_desktop_exe.py",
     "leaked scratch " "directories reclaimed",
     "done"),
    ("one temp directory in a tool loses its cleanup while the others keep theirs",
     "tools/audit_desktop_exe.py",
     "atexit.register(shutil.rmtree, " "sandbox, True)",
     "pass"),
    ("a stage that asked fewer cases than it planned is allowed to pass",
     "desktop/build_exe.py",
     "if smoked < planned:",
     "if False:"),
    ("per-case successes crowd out the verdict",
     "desktop/build_exe.py",
     'say(f"PASS {case.name} ({elapsed:.1f}s)")',
     'annotate("notice", f"{case.name} ({elapsed:.1f}s)")'),
    ("the smoke stage stops stating its verdict",
     "desktop/build_exe.py",
     'annotate("notice", f"smoke asked {asked} of {len(cases)} cases',
     'pass',
     False),
    ("a stage that did not smoke reports a smoke count anyway",
     "desktop/build_exe.py",
     'checked = "smoke was skipped here, so this stage checked nothing"',
     'checked = f"{smoked} smoke checks passed"'),
    ("the start page is fetched from a domain nobody registered",
     "desktop/phormi_desktop/browser.py",
     "START_PAGE = start_page_module.START_PAGE",
     'START_PAGE = "https://phormi.app/start"'),
    ("a page window is handed the bridge",
     "desktop/phormi_desktop/browser.py",
     "html=self._start_page_html() if on_start else None,",
     "html=self._start_page_html() if on_start else None,\n            js_api=self,"),
    ("the start page is asked of a server",
     "desktop/phormi_desktop/browser.py",
     "url=None if on_start else url,",
     "url=url,"),
    ("the bar cannot bring a page back to the start page",
     "desktop/phormi_desktop/browser.py",
     "    def home(self) -> Outcome:",
     "    def home_renamed(self) -> Outcome:"),
    ("minimise leaves the bar floating over the desktop",
     "desktop/phormi_desktop/browser.py",
     "        handles = self._every_window()",
     "        handles = [tab.handle for tab in self.tabs if tab.handle is not None]"),
    ("maximise is a one-way door",
     "desktop/phormi_desktop/browser.py",
     "            self.backend.restore(tab.handle)",
     "            pass"),
    ("the start page rewords the product's own voice",
     "desktop/phormi_desktop/start_page.py",
     'SUBTITLE = "A little more room to explore."',
     'SUBTITLE = "Welcome."'),
    ("the start page calls the bridge it must not have",
     "desktop/phormi_desktop/start_page.py",
     '<div id="tiles">',
     '<div id="tiles" onclick="window.pywebview.api.home_page()">'),
    ("a page kept on the start page does not survive the window",
     "desktop/phormi_desktop/settings.py",
     '                    "quick_access": list(settings.quick_access),\n',
     ""),
    ("the window controls are drawn but wired to nothing",
     "desktop/phormi_desktop/chrome.py",
     "call('window_maximize')",
     "call('state')"),
    ("the bar stops drawing the window controls",
     "desktop/phormi_desktop/chrome.py",
     '<span id="window-controls">',
     '<span id="window-controls-absent">'),
    ("a local page is loaded before the window is up",
     "desktop/phormi_desktop/backend_pywebview.py",
     "            managed.act(lambda: managed.window.load_html(markup))",
     "            managed.window.load_html(markup)"),
    ("--start-page prints to a stdout a windowed build does not have",
     "desktop/phormi_desktop/__main__.py",
     'FilePath(destination).write_text(markup, encoding="utf-8")',
     "notify.report(markup, True)"),
    ("the flag is parsed but never dispatched",
     "desktop/phormi_desktop/__main__.py",
     '    if "--start-page" in arguments:\n        return _render_start_page(arguments)\n',
     ""),
    ("the smoke stage stops proving the start page is in the bundle",
     "desktop/build_exe.py",
     '"the bundle still contains a start page"',
     '"the bundle answers again"'),
    ("the guide stops admitting what no check could see",
     "docs/DESKTOP_WEBVIEW_BUILD.md",
     "### What all of this did not prove",
     "### What the checks cover"),
    ("the suite child is left to the runner's own encoding",
     "desktop/build_exe.py",
     'environ = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONUTF8="1")',
     "environ = dict(os.environ)"),
    ("the suite fails without naming a single test",
     "desktop/build_exe.py",
     '    for line in broken[:8]:\n        annotate("error", f"desktop suite: {line}")\n',
     ""),
    ("the suite reports a count nobody can read",
     "desktop/build_exe.py",
     'annotate("notice" if not failures else "error",\n             f"desktop suite ran {ran.group(1)} checks, {failures} failed")',
     'say(f"desktop suite ran {ran.group(1)} checks")'),
    ("the .exe grows a console",
     "desktop/PhormiDesktop.spec",
     "console=False,", "console=True,"),
    ("the platform modules are left out of the bundle",
     "desktop/PhormiDesktop.spec",
     'hiddenimports = collect_submodules("webview") + collect_submodules("phormi_desktop") + [',
     "hiddenimports = ["),
    ("a bundled engine is allowed back into the bundle",
     "desktop/PhormiDesktop.spec",
     '        "PySide6",\n', ""),
    ("the build stops running the suite first",
     "desktop/build_exe.py",
     "        ran, failures = run_suite()",
     "        ran, failures = 0, 0"),
    ("a failing smoke check stops failing the build",
     "desktop/build_exe.py",
     '            say("::error::the built binary did not behave the way the rules say it must")\n'
     "            return 1",
     '            say("::notice::smoke failures ignored")'),
    ("a crash is counted as a verdict",
     "desktop/build_exe.py",
     "    if code not in (0, 1):",
     "    if False:"),

    # ---- CI --------------------------------------------------------------------------
    ("the .exe is built on Linux",
     ".github/workflows/desktop-exe.yml",
     "runs-on: windows-latest", "runs-on: ubuntu-latest"),
    ("the binary stops being published",
     ".github/workflows/desktop-exe.yml",
     "uses: actions/upload-artifact@v4", "uses: actions/upload-artifact@v0"),
    ("the workflow stops gating pull requests",
     ".github/workflows/desktop-exe.yml",
     "  pull_request:\n    branches: [ main ]\n", ""),
    ("every commit is built twice on Windows",
     ".github/workflows/desktop-exe.yml",
     "    branches: [ main ]\n  pull_request:",
     "    branches: [ main, arena/962a6be3-phormi-android ]\n  pull_request:"),
    ("a binary that never answers is asked all fifteen questions anyway",
     "desktop/build_exe.py",
     "        if streak >= TIMEOUT_STREAK_LIMIT:",
     "        if False:"),
    ("the smoke stage reports the cases it planned rather than the ones it asked",
     "desktop/build_exe.py",
     "    return asked, len(cases), failures",
     "    return asked, asked, failures"),
    ("an annotation carries a binary's output unescaped",
     "desktop/build_exe.py",
     '    text = message.rstrip().replace("%", "%25").replace("\\r", "%0D").replace("\\n", "%0A")',
     "    text = message.rstrip()"),
    ("a launched binary inherits the runner's stdin",
     "desktop/build_exe.py",
     '"stdin": subprocess.DEVNULL}',
     '}'),
    ("the control step that separates the bundle from the code is dropped",
     ".github/workflows/desktop-exe.yml",
     "      - name: Ask the unfrozen source the same questions",
     "      - name: Ask the source the same questions"),
    ("a superseded commit keeps holding the Windows runner",
     ".github/workflows/desktop-exe.yml",
     "cancel-in-progress: true",
     "cancel-in-progress: false"),
    ("the .exe job is left to hold a runner for six hours",
     ".github/workflows/desktop-exe.yml",
     "    timeout-minutes: 60",
     "    timeout-minutes: 360"),
    ("this audit stops running in code quality",
     ".github/workflows/code-quality.yml",
     "          python3 tools/audit_desktop_exe.py\n", ""),

    ("the teeth runner itself is deleted",
     "tools/teeth_desktop_exe.py",
     None, None),
    ("a workflow runs the teeth runner and mutates the tree it was checking",
     ".github/workflows/desktop-exe.yml",
     "      - name: Audit the desktop build\n        run: python tools/audit_desktop_exe.py",
     "      - name: Audit the desktop build\n        run: python tools/teeth_desktop_exe.py"),

    # ---- the documents ---------------------------------------------------------------
    ("the README stops saying the prototype is not what ships",
     "desktop/README.md",
     "It is not the shipping build", "It is a reference build"),
    ("the README stops saying what the prototype lacks",
     "desktop/README.md",
     "one cookie jar", "one jar"),
    ("the guide stops quoting the refusal",
     "docs/DESKTOP_WEBVIEW_BUILD.md",
     "Nothing was erased and normal browsing is\nunchanged.",
     "Nothing was erased."),
    ("the guide stops citing the in-private switch",
     "docs/DESKTOP_WEBVIEW_BUILD.md",
     "set_IsInPrivateModeEnabled", "the in-private switch"),
    # ---- the installer -----------------------------------------------------------
    ("the installer asks for an administrator",
     "desktop/installer/PhormiDesktop.iss",
     "\nPrivilegesRequired=lowest", "\nPrivilegesRequired=admin"),
    ("the installer leaves no Start Menu entry behind",
     "desktop/installer/PhormiDesktop.iss",
     'Name: "{autoprograms}\\{#MyAppName}"', 'Name: "{app}\\{#MyAppName}"'),
    ("the Start Menu offers no way to uninstall",
     "desktop/installer/PhormiDesktop.iss",
     "{cm:UninstallProgram,{#MyAppName}}", "{cm:LaunchProgram,{#MyAppName}}"),
    ("the installer will put itself on a Windows where nothing can draw a page",
     "desktop/installer/PhormiDesktop.iss",
     "\nMinVersion=10.0", "\nMinVersion=6.1"),
    ("a failed install leaves no log for anybody to read",
     "desktop/installer/PhormiDesktop.iss",
     "SetupLogging=yes", "SetupLogging=no"),
    ("the installer reports success while the renderer is still downloading",
     "desktop/installer/PhormiDesktop.iss",
     "waituntilterminated", "nowait"),
    ("the bootstrapper runs even where the runtime is already installed",
     "desktop/installer/PhormiDesktop.iss",
     "Check: WebView2IsMissing", "Check: WebView2IsPresent"),
    ("the uninstaller takes the user's environments with it",
     "desktop/installer/PhormiDesktop.iss",
     "[Icons]", "[UninstallDelete]\nType: filesandordirs; Name: \"{app}\"\n\n[Icons]"),
    ("the script invents a version instead of failing without one",
     "desktop/installer/PhormiDesktop.iss",
     "#ifndef AppVersion", "#ifdef AppVersion"),
    ("a machine left with no renderer is told nothing at all",
     "desktop/installer/PhormiDesktop.iss",
     "SuppressibleMsgBox(", "Log("),
    ("the installed-applications list shows an icon from a temp folder",
     "desktop/installer/PhormiDesktop.iss",
     "UninstallDisplayIcon={app}", "UninstallDisplayIcon={tmp}"),
    ("the installed-entry reader never looks at the account that installed it",
     "desktop/installer/find_installed_app.ps1",
     "    'HKCU:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall',",
     "    'HKLM:\\SOFTWARE\\Classes',"),
    ("a program that is not there kills the installer stage instead of failing it",
     "desktop/build_installer.py",
     'return 127, "", detail, False', "raise"),
    ("the installer is allowed to be as big as one that bundles an engine",
     "desktop/build_installer.py",
     "NO_BUNDLED_ENGINE_CEILING = 60 * 1024 * 1024",
     "NO_BUNDLED_ENGINE_CEILING = 400 * 1024 * 1024"),
    ("the installer stage can report success having asked fewer checks than it planned",
     "desktop/build_installer.py",
     "if smoked < planned:", "if False:"),
    ("the Start Menu check looks for a folder instead of the shortcut in it",
     "desktop/build_installer.py",
     "menu = start_menu_shortcut(env)", "menu = start_menu_programs(env)"),
    ("the installer smoke stops checking that the user's data survived",
     "desktop/build_installer.py",
     "\"the user's own environments survived all of it\"", "\"the data is untouched\""),
    ("the installer smoke never writes the data it later claims survived",
     "desktop/build_installer.py",
     "sentinel.write_text(", "sentinel.touch("),
    ("the installer is compiled on a machine that cannot compile it",
     "desktop/build_installer.py",
     'os.name != "nt"', 'os.name == "nt"', True),
    ("the installer stage captures a child's output through a pipe",
     "desktop/build_installer.py",
     "return run_bounded(command, cwd, timeout, environ=environ)",
     "return subprocess.run(command, capture_output=True, timeout=timeout)"),
    ("the compile is never told which version it is installing",
     "desktop/build_installer.py",
     'f"/DAppVersion={VERSION}"', 'f"/O={VERSION}"'),
    ("the downloaded bootstrapper's signature is not checked",
     ".github/workflows/desktop-exe.yml",
     "$signature.Status -ne 'Valid'", "$signature.Status -ne 'NeverValid'"),
    ("the downloaded bootstrapper's signer is not checked",
     ".github/workflows/desktop-exe.yml",
     "$signer -notmatch 'Microsoft'", "$signer -notmatch 'NoSuchCompany'"),
    ("the installer is built and then not published",
     ".github/workflows/desktop-exe.yml",
     "            desktop/dist/PhormiDesktop-Setup.exe\n", ""),
    ("an existing release fails the publish instead of being updated",
     ".github/workflows/desktop-exe.yml",
     "--clobber", ""),
    ("the release is published from a pull request",
     ".github/workflows/desktop-exe.yml",
     "github.event_name != 'pull_request'", "github.event_name == 'pull_request'"),
    ("the release notes stop saying the installer is unsigned",
     ".github/workflows/desktop-exe.yml",
     "**unsigned**", "signed"),
    ("the bootstrapper the build downloads can be committed",
     ".gitignore",
     "desktop/installer/WebView2/", ""),
    ("a program that could not be started is reported without saying which one",
     "desktop/build_installer.py",
     'detail = f"{Path(command[0]).name} could not be started: {problem}"',
     'detail = f"could not be started: {problem}"'),
    ("the installer stage stops looking where Inno Setup installs itself",
     "desktop/build_installer.py",
     'Path(r"C:\\Program Files (x86)\\Inno Setup 6\\ISCC.exe"),',
     'Path(r"C:\\no such folder\\ISCC.exe"),'),
    ("the compiler search cannot be told where to look",
     "desktop/build_installer.py",
     "places = list(ISCC_LOCATIONS) if candidates is None else list(candidates)",
     "places = list(ISCC_LOCATIONS)"),
]


def backup(paths: set[str], store: Path) -> None:
    for relative in paths:
        source = ROOT / relative
        target = store / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        if source.is_file():
            shutil.copy2(source, target)
        elif source.exists():
            raise AssertionError(f"{relative} is not a file")


def restore(paths: set[str], store: Path) -> list[str]:
    problems = []
    for relative in sorted(paths):
        target = ROOT / relative
        saved = store / relative
        if saved.is_file():
            shutil.copy2(saved, target)
            if not filecmp.cmp(saved, target, shallow=False):
                problems.append(f"{relative} did not restore byte-identically")
        elif target.exists():
            target.unlink()
            if target.exists():
                problems.append(f"{relative} still exists after restore")
    return problems


def reclaim(before: set[Path], folder: Path | None = None) -> int:
    """Delete the scratch directories this run left behind, and say how many that was.

    A guard registers its cleanup with atexit, which is the right thing and is what the audit
    demands of every test. But several injections here exist precisely to remove that
    registration, and a child killed on timeout never runs atexit at all -- SIGKILL has no
    cleanup hook. So a run that worked correctly still leaves directories in the temp folder.
    Whoever kills the children reclaims what they drop.

    Directories that already existed when the run started are spared. That is the whole of the
    protection: a guard started *during* this run would have its scratch deleted, and this runner
    is not written to be run twice at once.

    `folder` exists so the audit can call this against a directory it owns and check what it
    actually deleted. A pin that only matches the source text cannot tell a reclaim from one that
    finds the directories and leaves every one of them in place.
    """
    temporary = Path(tempfile.gettempdir()) if folder is None else folder
    appeared = [path for path in temporary.glob("phormi-*") if path not in before]
    for path in appeared:
        shutil.rmtree(path, ignore_errors=True)
    return len(appeared)


def run(command: list[str]) -> tuple[int, str]:
    completed = subprocess.run(command, cwd=str(ROOT), capture_output=True, text=True, timeout=1800)
    return completed.returncode, completed.stdout + completed.stderr


def main() -> int:
    argparse.ArgumentParser(description=__doc__.splitlines()[0]).parse_args()
    before = set(Path(tempfile.gettempdir()).glob("phormi-*"))

    # Both guards must be green before anything is broken. Without this the run is not evidence:
    # an audit that already exits non-zero "catches" every injection, so a tree with a syntax error
    # in the audit reports a perfect score while proving nothing at all.
    baseline_audit, audit_out = run(AUDIT)
    baseline_suite, suite_out = run(SUITE)
    if baseline_audit or baseline_suite:
        print("REFUSING TO RUN: the tree is already red before a single injection")
        print(f"  audit exit {baseline_audit}: {audit_out.strip().splitlines()[-3:]}")
        print(f"  suite exit {baseline_suite}: {suite_out.strip().splitlines()[-3:]}")
        return 1

    paths = {injection[1] for injection in INJECTIONS}
    store = Path(tempfile.mkdtemp(prefix="phormi-teeth-"))
    atexit.register(shutil.rmtree, str(store), True)
    backup(paths, store)

    survivors: list[str] = []
    anchor_misses: list[str] = []
    print(f"{'injection':70} audit  suite  verdict")
    try:
        for injection in INJECTIONS:
            name, relative, find, replace = injection[0], injection[1], injection[2], injection[3]
            every = injection[4] if len(injection) > 4 else False
            target = ROOT / relative
            if find is None:
                if not target.is_file():
                    anchor_misses.append(f"{name}: {relative} is already missing")
                    continue
                target.unlink()
            else:
                text = target.read_text(encoding="utf-8")
                found = text.count(find)
                if found == 0 or (found > 1 and not every):
                    anchor_misses.append(f"{name}: anchor found {found} times in {relative}")
                    continue
                target.write_text(text.replace(find, replace), encoding="utf-8")

            audit_code, audit_out = run(AUDIT)
            suite_code, suite_out = run(SUITE)
            caught = audit_code != 0 or suite_code != 0
            if not caught:
                survivors.append(name)
            print(f"{name:70} {audit_code:^6} {suite_code:^6} {'CAUGHT' if caught else 'SURVIVED'}")
            if not caught:
                print("   audit tail:", audit_out.strip().splitlines()[-3:])
                print("   suite tail:", suite_out.strip().splitlines()[-3:])

            problems = restore({relative}, store)
            if problems:
                print("   RESTORE PROBLEM:", problems)
                return 1
    finally:
        problems = restore(paths, store)
        shutil.rmtree(store, ignore_errors=True)
        reclaimed = reclaim(before)

    if problems:
        print("RESTORE PROBLEMS:", problems)
        return 1

    audit_code, _ = run(AUDIT)
    suite_code, _ = run(SUITE)
    print(f"\nrestored tree: audit exit {audit_code}, suite exit {suite_code}, "
          f"{reclaimed} leaked scratch directories reclaimed")
    print(f"injections: {len(INJECTIONS)}  caught: {len(INJECTIONS) - len(survivors)}"
          f"  survived: {len(survivors)}")
    if anchor_misses:
        print("ANCHOR MISSES (these injections never ran):")
        for miss in anchor_misses:
            print(" -", miss)
    if survivors:
        print("SURVIVORS:")
        for survivor in survivors:
            print(" -", survivor)
    if survivors or anchor_misses or audit_code or suite_code:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
