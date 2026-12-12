#!/usr/bin/env python3
"""Build PhormiDesktop.exe and prove the built binary behaves, not just that it exists.

Run on a Windows CI job (``.github/workflows/desktop-exe.yml``) and runnable by hand anywhere
PyInstaller runs. Three stages, each of which can fail the build:

1. **The suite.** ``desktop/tests`` — the shared rules against the generated vectors, the browser
   against a recording backend, the entry point against every refusal. Fast, and it runs before
   anything is packaged so a broken rule never becomes a broken ``.exe``.
2. **The build.** PyInstaller with ``PhormiDesktop.spec``.
3. **The smoke.** The *built binary*, asked to be each webview in turn and checked by exit code
   and by what it did to the filesystem.

Stage 3 is the one worth explaining. The ``.exe`` is windowed, so it has no stdout to read: a
smoke test that greps its output would be a smoke test that always passes. What a headless runner
*can* check is the two things this app actually promises — the verdict (exit code) and the effect
on disk (a refused private session creates nothing; a delete removes the directory it was asked
to remove; the default environment survives being asked). Those are assertions about behaviour,
and they run against the packaged artifact rather than against the source tree.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path
from typing import Callable, Optional

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
DIST = HERE / "dist"
BUILD = HERE / "build"
SPEC = HERE / "PhormiDesktop.spec"


def binary_name() -> str:
    return "PhormiDesktop.exe" if os.name == "nt" else "PhormiDesktop"


def say(message: str) -> None:
    sys.stdout.write(message.rstrip() + "\n")
    sys.stdout.flush()


def annotate(level: str, message: str) -> None:
    """Put a sentence in the job's annotations as well as in its log.

    Not a decorative duplicate. A job log lives on a blob host that is not always reachable from
    wherever the failure is being diagnosed, while annotations come back through the ordinary API —
    so the sentences that explain a failure are the ones that have to be annotations. Escaping is
    the workflow-command escaping: percent, then the two line endings.
    """
    text = message.rstrip().replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    say(f"::{level}::{text}")


# -------------------------------------------------------------------------------- stage 1 -----
#: The suite's budget. It runs in a subprocess so a test that blocks cannot take the build with
#: it: an in-process suite has no timeout that means anything, because nothing is left to enforce
#: it once the interpreter is inside a test.
SUITE_TIMEOUT = 600

#: PyInstaller's budget. A onefile build compresses the bundle single-threaded, so it is genuinely
#: slow — but slow has to have an end.
BUILD_TIMEOUT = 2700


def kill_tree(process: "subprocess.Popen") -> None:
    """Kill a child *and everything it started*.

    Windows has no process groups, and a onefile PyInstaller binary is a bootloader that unpacks
    itself and then starts the real process — so killing the direct child leaves a grandchild
    running. That matters more than it sounds: a grandchild holding an inherited handle is exactly
    what turns a bounded wait into an unbounded one.
    """
    if process.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
    else:
        try:
            os.killpg(os.getpgid(process.pid), signal.SIGKILL)
        except (ProcessLookupError, PermissionError, OSError):
            pass
    try:
        process.kill()
    except OSError:
        pass
    try:
        process.wait(timeout=60)
    except subprocess.TimeoutExpired:
        pass


def run_bounded(command: list[str], cwd: Path, timeout: int, environ: Optional[dict] = None,
                live: bool = False) -> tuple[int, str, str, bool]:
    """Run a command under a budget that actually holds. Returns ``(code, out, err, timed_out)``.

    With ``live`` the child inherits this process's streams, which is what a build wants: its
    progress reaches the log as it happens. Without it the child's output goes to temporary
    **files**, never to pipes — and that distinction is the whole reason this function exists.
    ``subprocess.run(capture_output=True, timeout=...)`` looks bounded and is not: on Windows, when
    the budget expires it kills the direct child and then drains the pipes a second time *with no
    timeout at all*, waiting for an end-of-file that never arrives while a grandchild still holds
    the write end. A onefile binary always has that grandchild. Files cannot deadlock, because
    nothing waits on them, so the wait stays bounded by the budget that was asked for.
    """
    out_file = err_file = None
    handles: dict[str, object] = {}
    if live:
        handles = {"stdout": None, "stderr": None}
    else:
        out_file = tempfile.NamedTemporaryFile("w+", delete=False, suffix=".out")
        err_file = tempfile.NamedTemporaryFile("w+", delete=False, suffix=".err")
        handles = {"stdout": out_file, "stderr": err_file}
    kwargs: dict[str, object] = {"cwd": str(cwd), "env": environ, "stdin": subprocess.DEVNULL}
    if os.name == "nt":
        # CREATE_NO_WINDOW: a child gets no console of its own, and inherits none of ours. Cheap,
        # and it removes one more thing a launched binary could be waiting on.
        kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    else:
        kwargs["start_new_session"] = True  # so kill_tree can reach the whole group
    started = time.monotonic()
    process = subprocess.Popen(command, **handles, **kwargs)  # noqa: S603
    timed_out = False
    try:
        code = process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        timed_out = True
        kill_tree(process)
        code = process.returncode if process.returncode is not None else -1
    if out_file is not None:
        out_file.close()
        err_file.close()
    out = err = ""
    if out_file is not None:
        out = Path(out_file.name).read_text(encoding="utf-8", errors="replace")
        err = Path(err_file.name).read_text(encoding="utf-8", errors="replace")
        Path(out_file.name).unlink(missing_ok=True)
        Path(err_file.name).unlink(missing_ok=True)
    say(f"{command[0]} finished in {time.monotonic() - started:.1f}s"
        + (" (timed out)" if timed_out else ""))
    if timed_out:
        # The output is annotated rather than only logged, because what a binary said before it
        # stopped answering is the whole diagnosis, and the log may not be reachable.
        tail = ((out or "") + (err or "")).strip()[-1200:]
        annotate("error", f"{Path(command[0]).name} gave no verdict in {timeout}s"
                          + (f"; last output: {tail}" if tail else "; it printed nothing at all"))
    return code, out, err, timed_out


def run_suite() -> tuple[int, int]:
    """Run the desktop suite in a subprocess under a budget. Returns ``(ran, failures)``.

    The child is an ordinary console interpreter, so its output is read and parsed rather than
    guessed at — and an output that cannot be parsed is a failure, because "the suite ran" is the
    claim being made and a count nobody could read is not evidence of it.
    """
    command = [sys.executable, "-m", "unittest", "discover", "-s", "tests", "-t", ".", "-v"]
    # The child's encoding is stated rather than inherited. A Windows runner's preferred encoding is
    # cp1252, and the suite deliberately carries a vector with an emoji in it, so a child left to the
    # locale can die encoding its own report -- which turns a test result into a crash whose cause
    # looks nothing like the cause. "A suite that fails for a reason other than the code" is the one
    # failure this script must never produce.
    environ = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONUTF8="1")
    say("::group::desktop suite")
    code, out, err, timed_out = run_bounded(command, HERE, SUITE_TIMEOUT, environ=environ)
    say("::endgroup::")
    sys.stdout.write(err)
    sys.stdout.flush()
    if timed_out:
        raise SystemExit(f"the desktop suite gave no verdict in {SUITE_TIMEOUT}s")
    ran = re.search(r"^Ran (\d+) tests?", err, re.MULTILINE)
    if not ran:
        # Annotated before it is raised, because a SystemExit's text goes to the log and the log is
        # the channel that is not always reachable.
        annotate("error", "the desktop suite printed no test count, so nothing was proved; "
                          f"last output: {((out or '') + (err or '')).strip()[-1200:]}")
        raise SystemExit("the desktop suite printed no test count, so nothing was proved")
    broken = re.findall(r"^(?:FAIL|ERROR): .*", err, re.MULTILINE)
    failures = len(broken)
    if code != 0 and not failures:
        failures = 1  # the interpreter itself failed: a collection error, a crash, a bad import
    # Named, and named first: this step is the one stage whose failure used to reach nobody, since
    # all it could say was "exit code 1". A step keeps its first ten annotations, so the count goes
    # before the list and the list is capped.
    annotate("notice" if not failures else "error",
             f"desktop suite ran {ran.group(1)} checks, {failures} failed")
    for line in broken[:8]:
        annotate("error", f"desktop suite: {line}")
    if code != 0 and not broken:
        annotate("error", "the desktop suite interpreter failed without naming a test; "
                          f"last output: {((out or '') + (err or '')).strip()[-1200:]}")
    return int(ran.group(1)), failures


# -------------------------------------------------------------------------------- stage 2 -----
def build(skip: bool, required: bool = True) -> Path:
    """Build the bundle, or check that an existing one is there when a later stage needs it.

    ``required`` is what lets the stages be run separately: skipping the build is only an error if
    something downstream was going to use the binary. Running the suite on its own must not demand
    an artifact it has no intention of touching.
    """
    target = DIST / binary_name()
    if skip:
        say(f"::notice::skipping the build; expecting {target}")
        if required and not target.is_file():
            raise SystemExit(f"{target} does not exist and the build was skipped")
        return target
    for stale in (DIST, BUILD):
        if stale.exists():
            shutil.rmtree(stale)
    command = [sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean", str(SPEC)]
    say("::group::PyInstaller")
    say(" ".join(command))
    # Live, because a build that takes minutes should show its progress rather than arrive all at
    # once at the end — and still bounded, because the alternative is a job that holds a runner for
    # the six hours GitHub allows by default.
    code, _, _, timed_out = run_bounded(command, HERE, BUILD_TIMEOUT, live=True)
    say("::endgroup::")
    if timed_out:
        raise SystemExit(f"PyInstaller gave no verdict in {BUILD_TIMEOUT}s")
    if code != 0:
        raise SystemExit(f"PyInstaller exited {code}")
    if not target.is_file():
        raise SystemExit(f"PyInstaller reported success but {target} is not there")
    return target


def describe(target: Path) -> str:
    payload = target.read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    size = len(payload)
    say(f"artifact: {target}")
    annotate("notice", f"artifact {target.name}: {size} bytes ({size / (1024 * 1024):.1f} MiB), "
                       f"sha256 {digest[:16]}")
    if os.name == "nt" and payload[:2] != b"MZ":
        raise SystemExit(f"{target} is not a Windows executable (starts {payload[:2]!r})")
    if os.name == "nt":
        say("header: MZ (PE executable)")
    return digest


# -------------------------------------------------------------------------------- stage 3 -----
class Smoke:
    """One behavioural check against the built binary.

    ``check`` runs only when the exit code was the expected one, and raises ``AssertionError``
    with the sentence that should end up in the build log.
    """

    def __init__(self, name: str, arguments: list[str], returncode: int,
                 check: Optional[Callable[[], None]] = None) -> None:
        self.name = name
        self.arguments = arguments
        self.returncode = returncode
        self.check = check


def absent(path: Path, message: str) -> Callable[[], None]:
    def check() -> None:
        if path.exists():
            raise AssertionError(message)

    return check


def present(path: Path, message: str) -> Callable[[], None]:
    def check() -> None:
        if not path.exists():
            raise AssertionError(message)

    return check


#: How many cases in a row may run out of budget before the smoke stage stops asking. A binary
#: that cannot answer ``--version`` is not going to answer the fourteen harder questions either, and
#: burning seventy minutes to learn that again is not diligence.
TIMEOUT_STREAK_LIMIT = 2

#: One case's budget. Generous on purpose: the artifact is a onefile bundle, so every launch
#: unpacks the whole thing into a fresh temporary directory before it can run a line of Python,
#: and an antivirus scanning those DLLs makes a cold start a matter of tens of seconds rather than
#: milliseconds. The budget has to cover the slowest honest start, or a slow runner reports a
#: failure that is not one — but it also has to be a budget, because the alternative is a smoke
#: stage that can sit for as long as the job is allowed to.
CASE_TIMEOUT = 300


def run(binary: Path, arguments: list[str], timeout: int = CASE_TIMEOUT) -> tuple[int, float, str]:
    """Run one case; return its exit code, how long it took, and what it said.

    The child is told there is no dialog to show, because a build machine has nobody to click it
    away: the binary is windowed, so a report that cannot reach a console would otherwise open a
    modal ``MessageBoxW`` and sit there until the timeout — and a hung check is indistinguishable
    from a slow one. What is still proved is the verdict and its effect on disk, which is what the
    smoke stage exists for; the dialog path itself is proved in ``tests/test_entry_point.py`` with
    an injected presenter, which needs no screen and no person.
    """
    environment = dict(os.environ)
    environment["PHORMI_NO_DIALOG"] = "1"
    started = time.monotonic()
    code, out, err, timed_out = run_bounded([str(binary), *arguments], Path(tempfile.gettempdir()),
                                            timeout, environ=environment)
    elapsed = time.monotonic() - started
    if timed_out:
        raise subprocess.TimeoutExpired([str(binary), *arguments], timeout)
    if code not in (0, 1):
        # Anything else is a crash: a traceback, a missing module, a dialog that could not open.
        sys.stdout.write(out)
        sys.stderr.write(err)
    # The output comes back whatever the code was. A crash that happens to exit 1 is
    # indistinguishable from a refusal unless what it printed is read, and a binary that gives the
    # right answer for the wrong reason is worth seeing too.
    return code, elapsed, ((out or "") + (err or "")).strip()


def smoke(binary: Path) -> tuple[int, int, int]:
    """Ask the built binary to be each webview, and check the verdict and the disk."""
    root = Path(tempfile.mkdtemp(prefix="phormi-smoke-"))
    cases: list[Smoke] = []

    cases.append(Smoke("the binary answers --version", ["--version"], 0))
    cases.append(Smoke("the binary answers --help", ["--help"], 0))
    def start_page_rendered() -> None:
        rendered = root / "start-page.html"
        if not rendered.is_file():
            raise AssertionError("the binary exited 0 but wrote no start page")
        markup = rendered.read_text(encoding="utf-8")
        if "A little more room to explore." not in markup:
            raise AssertionError("the start page it wrote is not the phone's start page")
        if "Quick access" not in markup:
            raise AssertionError("the start page it wrote has no Quick Access grid")

    cases.append(
        Smoke("the bundle still contains a start page",
              ["--start-page", str(root / "start-page.html")], 0, start_page_rendered)
    )
    for renderer in ("edgechromium", "gtkwebkit2", "wkwebview", "mshtml", "qt", "cef"):
        cases.append(
            Smoke(f"capabilities are reported for {renderer}",
                  ["--capabilities", "--renderer", renderer], 0)
        )

    refused = root / "refused"

    for renderer in ("mshtml", "wkwebview", "qt", "cef"):
        base = refused / renderer
        base.mkdir(parents=True, exist_ok=True)
        cases.append(
            Smoke(
                f"a private window is refused on {renderer} and creates nothing",
                ["--ghost", "--renderer", renderer, "--base-dir", str(base)],
                1,
                absent(base / "app_webview", f"a refused private session created {base / 'app_webview'}"),
            )
        )

    deletable = root / "delete"
    work = deletable / "profiles" / "Work"
    work.mkdir(parents=True, exist_ok=True)
    (work / "phormi-session.json").write_text(
        '{"tabs": [{"url": "https://work.example/", "title": "Work"}], "active": 0}',
        encoding="utf-8",
    )
    cases.append(
        Smoke(
            "a process started to delete its own profile deletes it",
            ["--environment", "Work", "--base-dir", str(deletable), "--close-and-delete",
             "--renderer", "edgechromium"],
            0,
            # `absent` would pass for the wrong reason if the directory had never been made, so
            # the smoke test creates it first and asserts it is gone afterwards.
            absent(work, f"{work} survived its own delete"),
        )
    )
    if not work.parent.exists():
        raise AssertionError("the smoke fixture was deleted before the binary ran")

    protected = root / "protected"
    default_dir = protected / "profiles" / "Default"
    default_dir.mkdir(parents=True, exist_ok=True)
    cases.append(
        Smoke(
            "the default environment survives a delete asked for by hand",
            ["--base-dir", str(protected), "--close-and-delete", "--renderer", "edgechromium"],
            1,
            present(default_dir, "the default environment was deleted"),
        )
    )
    cases.append(
        Smoke(
            "a ghost directory is not a deletable environment",
            ["--ghost", "--base-dir", str(protected), "--close-and-delete",
             "--renderer", "edgechromium"],
            1,
        )
    )

    failures = 0
    streak = 0
    asked = 0
    # Every case reports how long it took. A onefile binary is slow to start and the slowness is
    # invisible in a pass/fail line, so without this a build log cannot say whether the smoke stage
    # spent its minutes unpacking the bundle or waiting on something that will never answer.
    smoke_started = time.monotonic()
    for number, case in enumerate(cases, start=1):
        # Announced before it runs, not after: when a case never comes back, the last line of the
        # log is the name of the case that did it.
        say(f"[{number}/{len(cases)}] {case.name}")
        asked += 1
        try:
            actual, elapsed, said = run(binary, case.arguments)
            streak = 0
            if actual != case.returncode:
                failures += 1
                annotate("error", f"{case.name}: exit {actual}, expected {case.returncode} "
                                  f"({elapsed:.1f}s); "
                                  + (f"it said: {said[-900:]}" if said else "it said nothing"))
                continue
            if case.check is not None:
                case.check()
            # To the log rather than to an annotation: a step keeps only its first ten, so a
            # per-case success notice crowds out the summary that says whether the artifact is any
            # good. Failures are annotated, because those are what someone is going to look for.
            say(f"PASS {case.name} ({elapsed:.1f}s)")
        except AssertionError as error:
            streak = 0
            failures += 1
            annotate("error", f"{case.name}: {error}")
        except subprocess.TimeoutExpired:
            failures += 1
            streak += 1
            annotate("error", f"{case.name}: no verdict in {CASE_TIMEOUT}s")
            if streak >= TIMEOUT_STREAK_LIMIT:
                annotate("error",
                         f"{streak} cases in a row gave no verdict, so the smoke stage stopped "
                         f"asking: a binary that cannot answer the first of them will not answer "
                         f"the rest, and seventy more minutes would only say so again")
                break
    say(f"smoke took {time.monotonic() - smoke_started:.1f}s for {asked} of {len(cases)} cases")
    shutil.rmtree(root, ignore_errors=True)
    # Both numbers go out. Reporting only the plan reads as "the rest passed" when the stage stopped
    # early; reporting only what was asked hides that it stopped early at all.
    annotate("notice", f"smoke asked {asked} of {len(cases)} cases, {asked - failures} passed")
    return asked, len(cases), failures


# -------------------------------------------------------------------------------- packaging ---
def make_zip(binary: Path, digest: str) -> Path:
    archive = HERE / "dist" / "PhormiDesktop-windows.zip"
    readme = (
        "Phormi for desktop\r\n"
        "==================\r\n\r\n"
        "Run PhormiDesktop.exe. It renders through the webview your operating system provides\r\n"
        "(WebView2 on Windows), the same way Phormi for Android renders through Android WebView.\r\n\r\n"
        "Each browsing environment keeps its own cookies, logins and site data, in its own\r\n"
        "directory under %APPDATA%\\Phormi\\profiles. A Ghost window is private: it runs in a\r\n"
        "process of its own, erases its directory before a fresh session and again when it\r\n"
        "closes, and never stores a tab list.\r\n\r\n"
        "If your machine has no WebView2 runtime, install it from\r\n"
        "https://developer.microsoft.com/microsoft-edge/webview2/ - Phormi does not bundle a\r\n"
        "browser engine, which is why this file is small.\r\n\r\n"
        f"sha256: {digest}\r\n"
    )
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as bundle:
        bundle.write(binary, binary.name)
        bundle.writestr("README.txt", readme)
    say(f"zip: {archive} ({archive.stat().st_size} bytes)")
    return archive


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--skip-tests", action="store_true", help="do not run the suite first")
    parser.add_argument("--skip-build", action="store_true", help="smoke an existing binary")
    parser.add_argument("--skip-smoke", action="store_true", help="build without smoking")
    parser.add_argument("--zip", action="store_true", help="bundle the binary with a README")
    arguments = parser.parse_args()

    if not arguments.skip_tests:
        ran, failures = run_suite()
        say(f"suite: ran={ran} failed={failures}")
        if failures:
            say("::error::the desktop suite failed, so nothing was packaged")
            return 1

    needed = not arguments.skip_smoke or arguments.zip
    binary = build(arguments.skip_build, required=needed)
    digest = describe(binary) if needed or binary.is_file() else ""

    smoked = planned = failures = 0
    if not arguments.skip_smoke:
        smoked, planned, failures = smoke(binary)
        say(f"smoke: ran={smoked} of {planned} failed={failures}")
        if failures:
            say("::error::the built binary did not behave the way the rules say it must")
            return 1
        if smoked < planned:
            # Nothing failed and the stage still did not ask everything it planned. Today only the
            # timeout streak can do that and it always counts failures, so this cannot fire — which
            # is exactly why it is here: a stage that quietly asks fewer questions than it planned
            # must never be able to report success.
            annotate("error",
                     f"the smoke stage asked {smoked} of {planned} cases and reported no failure, "
                     "which is not a result")
            return 1

    if arguments.zip:
        make_zip(binary, digest)

    # A report must not claim a count for work it did not do. Two of the CI stages build and bundle
    # without smoking, and "0 smoke checks passed" from those reads as a binary that failed fifteen
    # times rather than one that was never asked.
    if arguments.skip_smoke:
        checked = "smoke was skipped here, so this stage checked nothing"
    else:
        checked = f"{smoked} of {planned} smoke checks passed"
    annotate("notice", f"PhormiDesktop built, {checked}, sha256 {digest[:16]}…")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
