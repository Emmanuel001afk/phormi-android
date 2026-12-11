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
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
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


# -------------------------------------------------------------------------------- stage 1 -----
def run_suite() -> tuple[int, int]:
    """Run the desktop suite. Returns ``(ran, failures)``."""
    loader = unittest.TestLoader()
    suite = loader.discover(str(HERE / "tests"), top_level_dir=str(HERE))
    result = unittest.TextTestRunner(verbosity=1, stream=sys.stdout).run(suite)
    return result.testsRun, len(result.failures) + len(result.errors)


# -------------------------------------------------------------------------------- stage 2 -----
def build(skip: bool) -> Path:
    target = DIST / binary_name()
    if skip:
        say(f"::notice::skipping the build; expecting {target}")
        if not target.is_file():
            raise SystemExit(f"{target} does not exist and the build was skipped")
        return target
    for stale in (DIST, BUILD):
        if stale.exists():
            shutil.rmtree(stale)
    command = [sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean", str(SPEC)]
    say("::group::PyInstaller")
    say(" ".join(command))
    completed = subprocess.run(command, cwd=str(HERE), check=False)
    say("::endgroup::")
    if completed.returncode != 0:
        raise SystemExit(f"PyInstaller exited {completed.returncode}")
    if not target.is_file():
        raise SystemExit(f"PyInstaller reported success but {target} is not there")
    return target


def describe(target: Path) -> str:
    payload = target.read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    size = len(payload)
    say(f"artifact: {target}")
    say(f"size: {size} bytes ({size / (1024 * 1024):.1f} MiB)")
    say(f"sha256: {digest}")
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


#: One case's budget. Generous on purpose: the artifact is a onefile bundle, so every launch
#: unpacks the whole thing into a fresh temporary directory before it can run a line of Python,
#: and an antivirus scanning those DLLs makes a cold start a matter of tens of seconds rather than
#: milliseconds. The budget has to cover the slowest honest start, or a slow runner reports a
#: failure that is not one — but it also has to be a budget, because the alternative is a smoke
#: stage that can sit for as long as the job is allowed to.
CASE_TIMEOUT = 300


def run(binary: Path, arguments: list[str], timeout: int = CASE_TIMEOUT) -> tuple[int, float]:
    """Run one case and return its exit code and how long the binary took to give it.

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
    completed = subprocess.run(
        [str(binary), *arguments],
        cwd=str(tempfile.gettempdir()),
        capture_output=True,
        env=environment,
        timeout=timeout,
        check=False,
    )
    elapsed = time.monotonic() - started
    if completed.returncode not in (0, 1):
        # Anything else is a crash: a traceback, a missing module, a dialog that could not open.
        sys.stdout.write(completed.stdout.decode("utf-8", "replace"))
        sys.stderr.write(completed.stderr.decode("utf-8", "replace"))
    return completed.returncode, elapsed


def smoke(binary: Path) -> tuple[int, int]:
    """Ask the built binary to be each webview, and check the verdict and the disk."""
    root = Path(tempfile.mkdtemp(prefix="phormi-smoke-"))
    cases: list[Smoke] = []

    cases.append(Smoke("the binary answers --version", ["--version"], 0))
    cases.append(Smoke("the binary answers --help", ["--help"], 0))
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
    # Every case reports how long it took. A onefile binary is slow to start and the slowness is
    # invisible in a pass/fail line, so without this a build log cannot say whether the smoke stage
    # spent its minutes unpacking the bundle or waiting on something that will never answer.
    smoke_started = time.monotonic()
    for case in cases:
        try:
            actual, elapsed = run(binary, case.arguments)
            if actual != case.returncode:
                failures += 1
                say(f"FAIL {case.name}: exit {actual}, expected {case.returncode} ({elapsed:.1f}s)")
                continue
            if case.check is not None:
                case.check()
            say(f"PASS {case.name} ({elapsed:.1f}s)")
        except AssertionError as error:
            failures += 1
            say(f"FAIL {case.name}: {error}")
        except subprocess.TimeoutExpired:
            failures += 1
            say(f"FAIL {case.name}: no verdict in {CASE_TIMEOUT}s")
    say(f"smoke took {time.monotonic() - smoke_started:.1f}s for {len(cases)} cases")
    shutil.rmtree(root, ignore_errors=True)
    return len(cases), failures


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

    binary = build(arguments.skip_build)
    digest = describe(binary)

    smoked = failures = 0
    if not arguments.skip_smoke:
        smoked, failures = smoke(binary)
        say(f"smoke: ran={smoked} failed={failures}")
        if failures:
            say("::error::the built binary did not behave the way the rules say it must")
            return 1

    if arguments.zip:
        make_zip(binary, digest)

    say(f"::notice::PhormiDesktop built, {smoked} smoke checks passed, sha256 {digest[:16]}…")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
