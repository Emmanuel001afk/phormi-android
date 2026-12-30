"""Build PhormiDesktop-Setup.exe, and prove that it installs an application.

A binary that passes sixteen smoke checks is a program that works when somebody runs it from a
folder they put it in. That is not the same claim as "this is installed on my laptop", and the
difference is exactly what this stage checks: that the Start Menu has an entry a person can click,
that Windows lists the product under its installed applications with a name, a version and a
publisher, that the uninstaller Windows offers actually removes it, and that removing it does not
take the user's environments with it.

None of that can be checked by looking at a file, so it is checked by doing it. The installer is run
silently on the runner, the installed program is asked to answer for itself, the uninstaller is run,
and every one of those is asserted rather than logged.

The stages are separate commands for the same reason the .exe build's are: when a stage hangs, the
per-step timings say which one, and that is readable from the API even when the log archive is not.
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path
from typing import Callable, Optional, Sequence

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from build_exe import annotate, describe, run_bounded, say  # noqa: E402
from phormi_desktop.version import APP_NAME, EXECUTABLE_NAME, VERSION  # noqa: E402

INSTALLER = HERE / "installer"
SCRIPT = INSTALLER / "PhormiDesktop.iss"
ENTRY_FINDER = INSTALLER / "find_installed_app.ps1"
BOOTSTRAPPER = INSTALLER / "WebView2" / "MicrosoftEdgeWebview2Setup.exe"
DIST = HERE / "dist"
SETUP_NAME = "PhormiDesktop-Setup.exe"
BINARY = DIST / (f"{EXECUTABLE_NAME}.exe" if os.name == "nt" else EXECUTABLE_NAME)
#: The identifier in the .iss, with the braces Inno's escaped `{{` produces. The uninstall entry
#: this installer registers is named after it, so the two have to agree.
APP_ID = "{285BEC6A-AAD7-57BF-800C-9206EE3B2B57}"

#: Compiling compresses a 13 MB payload with lzma2/max, which is slow but nowhere near a build.
COMPILE_TIMEOUT = 900
#: Installing is mostly file copies. It is given a wide budget because on a machine with no WebView2
#: runtime the installer runs Microsoft's bootstrapper, which downloads one.
#: Bounded so that the sum of every launch this stage can make is well inside the step's ceiling,
#: which keeps the internal budget the one that fires and the one that gets named in an annotation.
INSTALL_TIMEOUT = 600
UNINSTALL_TIMEOUT = 300
CASE_TIMEOUT = 120

#: A onefile PyInstaller bundle of a browser that carries no engine is about 13 MB, and this
#: installer adds a 2 MB bootstrapper to it. Chromium is roughly 200 MB. The ceiling is set well
#: above what this product should ever be and well below what a bundled engine would make it, so
#: the number that proves "no engine of its own" is a number a regression cannot sneak under.
NO_BUNDLED_ENGINE_CEILING = 60 * 1024 * 1024


# -------------------------------------------------------------------------------- locating ----
#: Where Inno Setup puts its compiler. The runner image ships it, but "ships it" is not a path, and
#: an image that moves it has to produce a sentence naming what was tried rather than a build that
#: dies on a command not found.
ISCC_LOCATIONS: tuple[Path, ...] = (
    Path(r"C:\Program Files (x86)\Inno Setup 6\ISCC.exe"),
    Path(r"C:\Program Files\Inno Setup 6\ISCC.exe"),
    Path(r"C:\ProgramData\chocolatey\bin\ISCC.exe"),
)


def find_iscc(candidates: Optional[Sequence[Path]] = None) -> Optional[Path]:
    """Find Inno Setup's compiler, or say where it was looked for.

    ``candidates`` is a parameter for the reason the other seams here are: whether a compiler exists
    is a fact about the machine, and a check whose result depends on the machine it happens to run on
    is a check that passes on a runner and means nothing on a laptop, or the reverse.
    """
    import shutil

    for name in ("iscc", "ISCC"):
        found = shutil.which(name)
        if found:
            return Path(found)
    places = list(ISCC_LOCATIONS) if candidates is None else list(candidates)
    for candidate in places:
        if candidate.is_file():
            return candidate
    annotate("error", "Inno Setup's compiler was not found on PATH or at "
                      + (", ".join(str(candidate) for candidate in places)
                         or "any of the places it is usually installed"))
    return None


def install_root(environ: Optional[dict] = None) -> Optional[Path]:
    """Where this installer puts the program, given the environment it runs in.

    Per-user, because the installer asks for no administrator: with Inno's `PrivilegesRequired=
    lowest` its `{autopf}` is the user's own programs folder. The location is therefore also the
    proof that nobody had to elevate -- a program in Program Files got there with a prompt.
    """
    env = dict(os.environ if environ is None else environ)
    local = env.get("LOCALAPPDATA")
    return Path(local) / "Programs" / APP_NAME if local else None


def start_menu_programs(environ: Optional[dict] = None) -> Optional[Path]:
    """The Start Menu folder Windows fills with the entries a person clicks."""
    env = dict(os.environ if environ is None else environ)
    roaming = env.get("APPDATA")
    if not roaming:
        return None
    return Path(roaming) / "Microsoft" / "Windows" / "Start Menu" / "Programs"


def start_menu_shortcut(environ: Optional[dict] = None) -> Optional[Path]:
    """The Start Menu entry itself.

    At the top level of the Start Menu, not in a folder of the product's own, because that is where a
    browser belongs: Chrome, Edge and Firefox each put a single shortcut there. A folder named after
    a product that is one application is one more click between a person and the thing they
    installed, and the app list shows it as something to open rather than something to run.
    """
    programs = start_menu_programs(environ)
    return programs / f"{APP_NAME}.lnk" if programs is not None else None


def data_folder(environ: Optional[dict] = None) -> Optional[Path]:
    """Where the user's own environments live, which no uninstaller may touch."""
    if str(HERE) not in sys.path:
        sys.path.insert(0, str(HERE))
    from phormi_desktop import storage

    return Path(storage.base_directory(environ=environ))


def launch(command: list[str], cwd: Path, timeout: int,
           environ: Optional[dict] = None) -> tuple[int, str, str, bool]:
    """Run an external program, treating "there is no such program" as an answer.

    ``run_bounded`` is bounded in time, not in existence: handing it a command that is not installed
    raises ``FileNotFoundError`` out of ``Popen``, and a stage that dies on a traceback reports
    nothing at all. The reader of the log gets a stack where a sentence should have been, and the
    stage's own verdict -- the thing every other stage here is required to give -- is lost.
    """
    try:
        return run_bounded(command, cwd, timeout, environ=environ)
    except OSError as problem:
        # The program's name goes into the returned text and not only the annotation, because
        # Windows' own error for a missing program says that a file could not be found without
        # saying which one -- so the sentence a reader gets would name nothing.
        detail = f"{Path(command[0]).name} could not be started: {problem}"
        annotate("error", detail)
        return 127, "", detail, False


def powershell(script: Path, *arguments: str) -> tuple[int, str, str, bool]:
    """Run one of this stage's PowerShell scripts under a budget that holds.

    PowerShell because the registry is what has to be read, and reading it from Python means either
    a dependency this repository does not have or a `reg.exe` output format that is worse to parse
    than the thing being proved is worth. `-NonInteractive` is not decoration: a script that waits
    for an answer on a runner where nobody is watching is a stage that ends at its timeout.
    """
    command = ["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
               "-File", str(script), *arguments]
    return launch(command, HERE, CASE_TIMEOUT)


def installed_entry(display_name: str = APP_NAME) -> dict[str, str]:
    """What Windows knows about this product, from the list it shows under installed applications.

    Empty when Windows does not list it. Found by display name rather than by the key this installer
    happens to register, because the claim being checked is the one a person can see.
    """
    if not ENTRY_FINDER.is_file():
        annotate("error", f"{ENTRY_FINDER.name} is missing, so nothing can ask Windows whether this "
                          "product is installed")
        return {}
    code, out, err, timed_out = powershell(ENTRY_FINDER, "-DisplayName", display_name)
    if timed_out:
        return {}
    if code != 0:
        annotate("error", f"asking Windows for the installed entry of {display_name!r} exited "
                          f"{code}: {(err or out).strip()[-400:]}")
        return {}
    entry: dict[str, str] = {}
    for line in out.splitlines():
        key, separator, value = line.strip().partition("=")
        if separator and value:
            entry[key] = value
    return entry


# -------------------------------------------------------------------------------- compiling ---
def compile_installer(skip: bool) -> Path:
    """Produce the setup .exe, or explain exactly what stopped it."""
    setup = DIST / SETUP_NAME
    if skip:
        if not setup.is_file():
            annotate("error", f"--skip-compile was asked but {setup} is not there to be smoked")
            raise SystemExit(1)
        say(f"skipping the compile; using {setup}")
        return setup

    if os.name != "nt":
        annotate("error", "an Inno Setup installer can only be compiled on Windows, and this stage "
                          f"ran on {sys.platform}: nothing here can produce a setup .exe")
        raise SystemExit(1)
    for required, why in (
        (SCRIPT, "the installer script"),
        (BINARY, "the program the installer installs, which the build stage produces first"),
        (BOOTSTRAPPER, "the WebView2 bootstrapper, which the installer carries so that a machine "
                       "with no runtime gets one: shipping without it would install a browser that "
                       "cannot draw a page"),
    ):
        if not required.is_file():
            annotate("error", f"{required} is missing: {why}")
            raise SystemExit(1)

    iscc = find_iscc()
    if iscc is None:
        raise SystemExit(1)
    say(f"compiling with {iscc}")
    # The version comes from the module the packaged program answers --version from, so the
    # installer, the uninstall entry and the program inside cannot disagree.
    # /D last, because ISCC says so: it is the one parameter that has to come after the script.
    code, out, err, timed_out = launch(
        [str(iscc), str(SCRIPT), f"/DAppVersion={VERSION}"], INSTALLER, COMPILE_TIMEOUT)
    if timed_out or code != 0:
        annotate("error", f"Inno Setup did not compile the installer (exit {code}); the last of "
                          f"what it said: {((err or '') + (out or '')).strip()[-1200:]}")
        raise SystemExit(1)
    if not setup.is_file():
        annotate("error", f"Inno Setup reported success but {setup} does not exist, so the script's "
                          "OutputDir and this stage disagree about where the installer lands")
        raise SystemExit(1)
    describe(setup)
    return setup


# -------------------------------------------------------------------------------- smoking -----
def install_smoke(setup: Path, environ: Optional[dict] = None) -> tuple[int, int, int]:
    """Install the product, use it, uninstall it, and assert every step.

    Returns ``(asked, planned, failures)``. The checks are ordered and share state, because that is
    what installing is: a program that was never installed cannot be uninstalled. Each one still
    reports on its own, so a failure names itself instead of leaving the next nine to explain it.

    ``environ`` is a parameter for the same reason ``storage.base_directory``'s is: the folders this
    stage writes to are chosen by the environment, and a check that is only runnable against the
    real one cannot be checked at all on a machine that is not Windows.
    """
    env = dict(os.environ if environ is None else environ)
    planned_cases: list[tuple[str, Callable[[], None]]] = []
    root = install_root(env)
    menu = start_menu_shortcut(env)
    data = data_folder(env)
    entry: dict[str, str] = {}
    sentinel: Optional[Path] = None
    previous_choices: dict[str, tuple | None] = {}

    def case(name: str, body: Callable[[], None]) -> None:
        planned_cases.append((name, body))

    def install() -> None:
        if root is None or menu is None:
            raise AssertionError("this stage needs LOCALAPPDATA and APPDATA to know where an "
                                 "installed program and its Start Menu entry live")
        # The user's own data is written down before anything is installed, so the last check can
        # prove that neither the installer nor the uninstaller went near it.
        nonlocal sentinel
        if os.name == 'nt':
            import winreg
            for scheme in ('http', 'https'):
                try:
                    with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                            rf'Software\Microsoft\Windows\Shell\Associations\UrlAssociations\{scheme}\UserChoice') as key:
                        previous_choices[scheme] = (winreg.QueryValueEx(key, 'ProgId'), winreg.QueryValueEx(key, 'Hash'))
                except FileNotFoundError:
                    previous_choices[scheme] = None
        if data is not None:
            data.mkdir(parents=True, exist_ok=True)
            sentinel = data / "installer-smoke-sentinel.txt"
            sentinel.write_text("this belongs to the user, not to the program", encoding="utf-8")
        log = DIST / "install.log"
        code, out, err, timed_out = launch(
            [str(setup), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/SP-",
             f"/LOG={log}"], HERE, INSTALL_TIMEOUT)
        if timed_out:
            raise AssertionError(f"the installer gave no verdict in {INSTALL_TIMEOUT}s")
        if code != 0:
            tail = log.read_text(encoding="utf-8", errors="replace").strip()[-800:] \
                if log.is_file() else (err or out).strip()[-800:]
            raise AssertionError(f"the installer exited {code}; from its own log: {tail}")

    def installed_program() -> None:
        assert root is not None
        program = root / f"{EXECUTABLE_NAME}.exe"
        if not program.is_file():
            raise AssertionError(f"{program} is not there, so the installer did not install the "
                                 "program -- and because that path is the user's own programs "
                                 "folder, nothing here needed an administrator to fail")

    def start_menu_entry() -> None:
        assert menu is not None
        if not menu.is_file():
            folder = menu.parent
            found = sorted(path.name for path in folder.iterdir()) if folder.is_dir() else []
            raise AssertionError(f"{menu} is not there, so there is nothing in the Start Menu to "
                                 f"click; that folder holds {found}")

    def listed_by_windows() -> None:
        nonlocal entry
        entry = installed_entry()
        if not entry:
            raise AssertionError("Windows does not list this product among its installed "
                                 "applications, so it is a copied file and not an installed one")
        if entry.get("version") != VERSION:
            raise AssertionError(f"Windows lists version {entry.get('version')!r} but the program "
                                 f"in the installer is {VERSION!r}: the two must come from one file")
        if not entry.get("publisher"):
            raise AssertionError("the installed entry has no publisher, which is how an application "
                                 "comes to look like it came from nowhere")
        uninstaller = entry.get("uninstall", "").strip('"')
        if not uninstaller or not Path(uninstaller).is_file():
            raise AssertionError(f"the installed entry points its uninstall at {uninstaller!r}, "
                                 "which is not a program on this machine")

    def browser_registration() -> None:
        if os.name != 'nt':
            raise OSError('Windows registry is unavailable')
        import winreg
        assert root is not None
        def value(path: str, name: str = '') -> str:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path) as key:
                return str(winreg.QueryValueEx(key, name)[0])
        caps = r'Software\Clients\StartMenuInternet\Phormi\Capabilities'
        assert value(r'Software\RegisteredApplications', 'Phormi') == caps
        assert value(caps, 'ApplicationName') == 'Phormi'
        assert value(caps, 'ApplicationDescription')
        for scheme in ('http', 'https'):
            assert value(caps + r'\URLAssociations', scheme) == 'Phormi.Url'
            try:
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                        rf'Software\Microsoft\Windows\Shell\Associations\UrlAssociations\{scheme}\UserChoice') as key:
                    now = (winreg.QueryValueEx(key, 'ProgId'), winreg.QueryValueEx(key, 'Hash'))
            except FileNotFoundError:
                now = None
            assert now == previous_choices[scheme], 'installer changed a user-selected browser'
        command = value(r'Software\Classes\Phormi.Url\shell\open\command')
        assert command == f'"{root / (EXECUTABLE_NAME + ".exe")}" --open-web-link "%1"', command

    def browser_registration_removed() -> None:
        if os.name != 'nt':
            return
        import winreg
        for path in (r'Software\Clients\StartMenuInternet\Phormi', r'Software\Classes\Phormi.Url'):
            try:
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path):
                    raise AssertionError('Phormi browser registration survived uninstall: ' + path)
            except FileNotFoundError:
                pass
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r'Software\RegisteredApplications') as key:
                winreg.QueryValueEx(key, 'Phormi')
        except FileNotFoundError:
            return
        raise AssertionError('Phormi RegisteredApplications entry survived uninstall')

    def installed_program_answers() -> None:
        assert root is not None
        program = root / f"{EXECUTABLE_NAME}.exe"
        code, out, err, timed_out = launch(
            [str(program), "--version"], HERE, CASE_TIMEOUT,
            environ=dict(env, PHORMI_NO_DIALOG="1"))
        if timed_out:
            raise AssertionError(f"the installed program did not answer --version in "
                                 f"{CASE_TIMEOUT}s, so installing it produced something that hangs")
        if code != 0:
            raise AssertionError(f"the installed program answered --version with exit {code}: "
                                 f"{(err or out).strip()[-400:]}")

    def installed_browser_opens_web_links() -> None:
        if os.name != 'nt':
            raise OSError('Windows browser launch check is unavailable')
        import subprocess
        import tempfile
        import threading
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        assert root is not None
        received = {'/first': threading.Event(), '/second': threading.Event()}
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path in received:
                    received[self.path].set()
                data = b'<html><body>Phormi protocol launch test</body></html>'
                self.send_response(200)
                self.send_header('Content-Type', 'text/html')
                self.send_header('Content-Length', str(len(data)))
                self.end_headers()
                self.wfile.write(data)
            def log_message(self, *_):
                pass
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        processes = []
        tmp = tempfile.TemporaryDirectory(prefix='phormi-link-check-', ignore_cleanup_errors=True)
        try:
            launch_env = dict(env, APPDATA=tmp.name, PHORMI_NO_DIALOG='1')
            executable = str(root / (EXECUTABLE_NAME + '.exe'))
            for path in ('/first', '/second'):
                url = f'http://127.0.0.1:{server.server_port}{path}'
                process = subprocess.Popen([executable, '--open-web-link', url], cwd=HERE,
                    env=launch_env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                processes.append(process)
                if not received[path].wait(45):
                    raise AssertionError(f'installed browser did not open {path}; exit={process.poll()}')
            # The second link is opened while the first browser process is still running.
            if processes[0].poll() is not None:
                raise AssertionError('first browser window exited before second link was opened')
        finally:
            for process in reversed(processes):
                subprocess.run(['taskkill', '/F', '/T', '/PID', str(process.pid)],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               timeout=15, check=False)
            server.shutdown()
            server.server_close()
            tmp.cleanup()

    def no_engine_bundled() -> None:
        size = setup.stat().st_size
        if size > NO_BUNDLED_ENGINE_CEILING:
            raise AssertionError(
                f"the installer is {size / (1024 * 1024):.1f} MiB, which is more than a browser that "
                "renders through the operating system's webview has any reason to be: this product "
                "carries no engine of its own, and a size like that says one was added")

    def uninstall() -> None:
        uninstaller = entry.get("uninstall", "").strip('"')
        if not uninstaller:
            raise AssertionError("there is no uninstaller to run, because Windows never listed the "
                                 "product as installed")
        code, out, err, timed_out = launch(
            [uninstaller, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"], HERE,
            UNINSTALL_TIMEOUT)
        if timed_out:
            raise AssertionError(f"the uninstaller gave no verdict in {UNINSTALL_TIMEOUT}s")
        if code != 0:
            raise AssertionError(f"the uninstaller exited {code}: {(err or out).strip()[-400:]}")

    def program_is_gone() -> None:
        assert root is not None
        program = root / f"{EXECUTABLE_NAME}.exe"
        if program.is_file():
            raise AssertionError(f"{program} survived its own uninstaller, so uninstalling leaves "
                                 "the program on the machine")

    def start_menu_entry_is_gone() -> None:
        assert menu is not None
        if menu.is_file():
            raise AssertionError("the Start Menu entry survived the uninstaller, so the machine "
                                 "keeps offering a program that is no longer there")

    def windows_forgets_it() -> None:
        if installed_entry():
            raise AssertionError("Windows still lists the product after its uninstaller ran, so the "
                                 "installed-applications list keeps an entry that opens nothing")

    def user_data_survived() -> None:
        if sentinel is None:
            raise AssertionError("this stage could not find the folder where the user's environments "
                                 "live, so it cannot claim the uninstaller left them alone")
        if not sentinel.is_file():
            raise AssertionError(f"{sentinel} was deleted by installing or uninstalling: that folder "
                                 "holds the user's environments and settings, and an uninstaller that "
                                 "takes them has deleted something nobody asked it to delete")
        sentinel.unlink(missing_ok=True)

    case("the installer runs silently and says it succeeded", install)
    case("the program is installed per-user, where no administrator was needed", installed_program)
    case("the Start Menu has an entry a person can click", start_menu_entry)
    case("Windows lists it as an installed application, at the right version", listed_by_windows)
    case("Windows knows Phormi as an HTTP(S) browser without changing defaults", browser_registration)
    case("the installed program answers for itself", installed_program_answers)
    case("the installed browser opens links while another window is running", installed_browser_opens_web_links)
    case("the installer carries no browser engine of its own", no_engine_bundled)
    case("the uninstaller removes the program", uninstall)
    case("the browser registration is removed afterwards", browser_registration_removed)
    case("the program is gone afterwards", program_is_gone)
    case("the Start Menu entry is gone afterwards", start_menu_entry_is_gone)
    case("Windows stops listing it as an installed application", windows_forgets_it)
    case("the user's own environments survived all of it", user_data_survived)

    asked = failures = 0
    for name, body in planned_cases:
        asked += 1
        try:
            body()
        except AssertionError as problem:
            failures += 1
            annotate("error", f"installer check failed: {name} -- {problem}")
            say(f"  FAIL {name}: {problem}")
        except OSError as problem:
            failures += 1
            annotate("error", f"installer check could not run: {name} -- {problem}")
            say(f"  ERROR {name}: {problem}")
        else:
            say(f"  ok   {name}")
    if not failures:
        annotate("notice", f"the installer installed, appeared in the Start Menu and in Windows' "
                           f"installed applications, ran, and uninstalled cleanly: {asked} of "
                           f"{len(planned_cases)} checks")
    return asked, len(planned_cases), failures


# -------------------------------------------------------------------------------- entry -------
def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--skip-compile", action="store_true",
                        help="smoke an installer that is already built")
    parser.add_argument("--skip-smoke", action="store_true",
                        help="compile without installing, using or uninstalling it")
    arguments = parser.parse_args()

    needed = not arguments.skip_smoke
    if needed and os.name != "nt":
        # Refuse rather than report. A stage that cannot install anything and says "0 checks
        # passed" is a stage that claims a proof it never attempted.
        annotate("error", f"installing a Windows application cannot be checked on {sys.platform}, "
                          "and this stage was asked to: it ran no installer checks")
        return 1

    setup = compile_installer(arguments.skip_compile)
    digest = describe(setup)

    smoked = planned = failures = 0
    if not arguments.skip_smoke:
        smoked, planned, failures = install_smoke(setup)
        say(f"installer: ran={smoked} of {planned} failed={failures}")
        if failures:
            annotate("error", f"{failures} of {planned} installer checks failed, so this is not a "
                              "product that installs on a laptop")
            return 1
        if smoked < planned:
            annotate("error", f"the installer stage asked {smoked} of {planned} checks and reported "
                              "no failure, which is not a result")
            return 1

    checked = ("the installer was not asked to install anything here, so this stage proved only "
               "that it compiles" if arguments.skip_smoke
               else f"{smoked} of {planned} installer checks passed")
    annotate("notice", f"PhormiDesktop-Setup built, {checked}, sha256 {digest[:16]}…")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
