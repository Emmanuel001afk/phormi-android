"""The installer stage, tested on a machine that cannot install anything.

An installer's claims are not visible in its bytes: that the Start Menu has an entry, that Windows
lists the product with a version and a publisher, that the uninstaller removes it and leaves the
user's environments behind. Those are checked by doing them, on Windows, in CI.

What can be checked here is everything that decides *where* those things happen and whether the stage
can be trusted to report honestly when it cannot do them: that the folders are the user's own rather
than the machine's, that the script and the stage agree on one identifier and one version, that the
WebView2 bootstrapper is a required file rather than an optional one, and that a stage which cannot
install says so for every check it planned instead of reporting a pass it never earned.
"""

from __future__ import annotations

import atexit
import contextlib
import io
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

_SCRATCH: list[str] = []


def scratch(prefix: str) -> str:
    """A temp directory that is removed when the interpreter leaves, not left behind.

    Each test here needs a folder to pretend is somebody's account, and a folder nobody removes is a
    directory that stays. They add up: ext4 refuses to create another subdirectory once a parent
    holds 65 000 of them, and every later ``mkdtemp`` then fails with ``OSError: Too many links`` —
    which looks exactly like a broken audit and a broken suite while nothing is wrong with either.
    """
    path = tempfile.mkdtemp(prefix=prefix)
    _SCRATCH.append(path)
    atexit.register(shutil.rmtree, path, True)
    return path


import build_installer  # noqa: E402
from phormi_desktop import storage  # noqa: E402
from phormi_desktop.version import APP_NAME, EXECUTABLE_NAME, VERSION  # noqa: E402

HERE = Path(__file__).resolve().parents[1]
SCRIPT = HERE / "installer" / "PhormiDesktop.iss"
FINDER = HERE / "installer" / "find_installed_app.ps1"


def account(root: str) -> dict[str, str]:
    """An environment that says where one Windows account keeps its programs and its data."""
    return {"LOCALAPPDATA": str(Path(root) / "local"),
            "APPDATA": str(Path(root) / "roaming"),
            "USERPROFILE": root,
            "SystemRoot": str(Path(root) / "windows")}


def spoken(body) -> tuple[object, str]:
    """Run ``body`` and return both its result and everything the stage said while it ran."""
    stream = io.StringIO()
    with contextlib.redirect_stdout(stream):
        try:
            result = body()
        except SystemExit as refusal:
            result = refusal.code
    return result, stream.getvalue()


class LocationTest(unittest.TestCase):
    """Where an installation lands, which is also whether anybody had to be an administrator."""

    def setUp(self) -> None:
        self.root = scratch("phormi-install-")
        self.environ = account(self.root)

    def test_the_program_goes_below_the_account_that_installed_it(self) -> None:
        root = build_installer.install_root(self.environ)
        self.assertIsNotNone(root)
        self.assertEqual(root, Path(self.environ["LOCALAPPDATA"]) / "Programs" / APP_NAME)
        # Below the account, not below the machine: a path in Program Files is a path that got there
        # with a prompt, and the whole point of PrivilegesRequired=lowest is that there is no prompt.
        self.assertNotIn("Program Files", str(root))

    def test_the_start_menu_entry_is_a_shortcut_and_not_a_folder_to_open(self) -> None:
        menu = build_installer.start_menu_shortcut(self.environ)
        self.assertIsNotNone(menu)
        self.assertEqual(menu, Path(self.environ["APPDATA"]) / "Microsoft" / "Windows"
                         / "Start Menu" / "Programs" / f"{APP_NAME}.lnk")
        # One click, the way a browser is started from the Start Menu. A folder named after a
        # product that is one application asks for two.
        self.assertEqual(menu.parent.name, "Programs")

    def test_the_data_no_uninstaller_may_touch_is_the_folder_the_app_itself_chooses(self) -> None:
        # Two modules deciding separately where the user's environments live is how an uninstaller
        # comes to look in a folder the app never wrote to, and then deletes the one it did.
        self.assertEqual(build_installer.data_folder(self.environ),
                         Path(storage.base_directory(environ=self.environ)))

    def test_the_folders_the_stage_writes_to_are_the_ones_it_was_given(self) -> None:
        # The check that follows runs the whole stage. If the stage chose its own environment it
        # would write into the account of whoever ran the suite, on their machine, as a test.
        for folder in (build_installer.install_root(self.environ),
                       build_installer.start_menu_shortcut(self.environ),
                       build_installer.data_folder(self.environ)):
            self.assertTrue(str(folder).startswith(self.root), f"{folder} is outside {self.root}")

    def test_without_an_environment_there_is_no_location_to_claim(self) -> None:
        self.assertIsNone(build_installer.install_root({}))
        self.assertIsNone(build_installer.start_menu_programs({}))
        self.assertIsNone(build_installer.start_menu_shortcut({}))


class ScriptAgreementTest(unittest.TestCase):
    """The installer script and the stage that compiles it have to say the same things."""

    def setUp(self) -> None:
        self.text = SCRIPT.read_text(encoding="utf-8")

    def test_both_files_carry_one_identifier(self) -> None:
        # Inno writes `{{` for a literal brace, so the script's AppId is this stage's APP_ID with an
        # extra brace in front. Two different identifiers is two installations side by side and an
        # upgrade that installs a third.
        self.assertIn("AppId={{" + build_installer.APP_ID[1:], self.text)
        self.assertTrue(build_installer.APP_ID.startswith("{"))
        self.assertTrue(build_installer.APP_ID.endswith("}"))

    def test_the_script_installs_the_program_the_build_produces(self) -> None:
        self.assertIn(f'#define MyAppExeName "{EXECUTABLE_NAME}.exe"', self.text)
        self.assertIn(r'Source: "..\dist\{#MyAppExeName}"', self.text)
        self.assertIn(f"OutputBaseFilename={build_installer.SETUP_NAME[:-4]}", self.text)
        # The installer installs a Windows program. On anything else the stage refuses before it
        # looks for one, and the name it would have looked for has no .exe on it.
        self.assertEqual(build_installer.BINARY.name,
                         f"{EXECUTABLE_NAME}.exe" if os.name == "nt" else EXECUTABLE_NAME)

    def test_the_version_is_taken_from_the_program_rather_than_written_a_second_time(self) -> None:
        # A version in two places is two versions the first time one of them is edited.
        self.assertIn("#ifndef AppVersion", self.text)
        self.assertIn("#error AppVersion must be passed as /DAppVersion=", self.text)
        self.assertIn(f"AppVersion={{#AppVersion}}", self.text)
        self.assertNotIn(f"AppVersion={VERSION}", self.text)
        self.assertEqual(build_installer.VERSION, VERSION)

    def test_the_renderer_bootstrapper_is_a_required_file_and_not_an_optional_one(self) -> None:
        lines = [line for line in self.text.splitlines()
                 if "MicrosoftEdgeWebview2Setup.exe" in line and line.strip().startswith("Source:")]
        self.assertEqual(len(lines), 1, "the bootstrapper must be carried by the installer exactly "
                                        "once, and unconditionally")
        # A `Check:` here would make it possible to compile an installer that carries no renderer
        # for a machine that has none, which installs a browser that cannot draw a page.
        self.assertNotIn("Check:", lines[0])

    def test_the_uninstaller_is_not_handed_the_users_data(self) -> None:
        # There is no [UninstallDelete] section at all: the environments live in %APPDATA%\Phormi,
        # and an uninstaller that removes them has deleted something nobody asked it to delete.
        #
        # Read with the comments taken out. The script explains the absence of that section in a
        # comment, and a guard that matched its own explanation would fail the file for saying why
        # it is right -- so the explanation would get deleted to satisfy the guard, and the next
        # person would add the section back with nothing to tell them not to.
        code = "\n".join(line for line in self.text.splitlines()
                         if not line.lstrip().startswith(";"))
        self.assertNotIn("[UninstallDelete]", code)
        self.assertNotIn("Type: filesandordirs", code)
        for line in code.splitlines():
            if "deleteafterinstall" in line:
                # The one file that is deleted after installing is the bootstrapper in the setup's
                # own temp folder, which is Microsoft's and never the user's.
                self.assertIn("MicrosoftEdgeWebview2Setup.exe", line,
                              "something other than the bootstrapper is marked for deletion")

    def test_browser_registration_claims_only_http_and_https_without_changing_defaults(self) -> None:
        text = self.text
        self.assertIn('ChangesAssociations=yes', text)
        self.assertIn('Software\\RegisteredApplications', text)
        self.assertIn('Software\\Clients\\StartMenuInternet\\Phormi\\Capabilities', text)
        self.assertIn('ValueName: "http"; ValueData: "Phormi.Url"', text)
        self.assertIn('ValueName: "https"; ValueData: "Phormi.Url"', text)
        self.assertIn('--open-web-link ""%1""', text)
        code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith(';'))
        self.assertNotIn('UserChoice', code)
        self.assertNotIn('FileAssociations', code)
        self.assertIn('Flags: uninsdeletevalue', code)
        self.assertIn('Flags: uninsdeletekey', code)

    def test_it_refuses_a_windows_with_no_renderer_to_install_onto(self) -> None:
        self.assertIn("MinVersion=10.0", self.text)

    def test_the_registry_reader_looks_at_the_account_before_the_machine(self) -> None:
        self.assertTrue(FINDER.is_file(), "nothing can ask Windows whether this product is "
                                          "installed without it")
        text = FINDER.read_text(encoding="utf-8")
        self.assertLess(text.index("HKCU:"), text.index("HKLM:"),
                        "a per-user install registers itself for the account that ran it, so that "
                        "is the list to read first")
        self.assertIn("exit 0", text, "not being listed is an answer, and the caller decides "
                                      "whether that answer is a failure")


class VerdictTest(unittest.TestCase):
    """A stage that cannot do its work must say so, for every check it planned."""

    def test_it_never_reports_a_pass_it_did_not_earn(self) -> None:
        with mock.patch.object(sys, "argv", ["build_installer.py"]):
            code, said = spoken(build_installer.main)
        self.assertEqual(code, 1, "with no binary built and no installer compiled there is nothing "
                                  "to prove, and the stage must not exit 0")
        self.assertIn("::error::", said)
        self.assertNotIn("installer checks passed", said)

    def test_a_machine_that_cannot_install_names_every_check_it_planned(self) -> None:
        root = scratch("phormi-install-")
        environ = account(root)
        missing = Path(root) / "PhormiDesktop-Setup.exe"
        (asked, planned, failures), said = spoken(
            lambda: build_installer.install_smoke(missing, environ=environ))
        self.assertEqual(asked, planned, "a stage that quietly asks fewer questions than it planned "
                                         "is not reporting a result")
        self.assertEqual(planned, 14)
        # Everything that has to find something fails, because there is nothing. The four that only
        # have to find an absence -- the program gone, the Start Menu entry gone, Windows forgetting
        # it, the user's data untouched -- pass vacuously here, and that is not a hole in the stage:
        # it still exits 1, and on Windows the install runs first so those four are answered about a
        # program that was really there and then really removed.
        self.assertEqual(failures, 9)
        for name in ("the installer runs silently",
                     "the program is installed per-user",
                     "the Start Menu has an entry a person can click",
                     "Windows lists it as an installed application",
                     "Windows knows Phormi as an HTTP(S) browser",
                     "the installed program answers for itself",
                     "the installed browser opens links",
                     "the installer carries no browser engine of its own",
                     "the uninstaller removes the program"):
            self.assertIn(name, said, f"{name} was not reported as a failure")
        self.assertIn("installer check", said)

    def test_it_writes_only_inside_the_account_it_was_given(self) -> None:
        root = scratch("phormi-install-")
        environ = account(root)
        spoken(lambda: build_installer.install_smoke(Path(root) / "nothing.exe", environ=environ))
        data = build_installer.data_folder(environ)
        self.assertTrue(data.is_dir(), "the stage should have created the folder it protects")
        for path in (build_installer.install_root(environ).parent,
                     build_installer.start_menu_shortcut(environ).parent):
            self.assertTrue(str(path).startswith(root))

    def test_a_compiler_that_is_not_there_is_reported_with_the_places_it_was_looked_for(self) -> None:
        # Given the places to look, because whether a compiler is installed is a fact about the
        # machine: on the runner Inno Setup is there, and a check whose answer depends on which
        # machine it happened to run on is not a check.
        root = Path(scratch("phormi-install-"))
        places = [root / "Inno Setup 6" / "ISCC.exe", root / "somewhere else" / "ISCC.exe"]
        with mock.patch.object(shutil, "which", return_value=None):
            found, said = spoken(lambda: build_installer.find_iscc(candidates=places))
        self.assertIsNone(found)
        self.assertIn("Inno Setup's compiler was not found", said)
        for place in places:
            self.assertIn(str(place), said,
                          "a stage that cannot find its compiler has to say where it looked, not "
                          "only that it looked")

    def test_it_looks_where_inno_setup_actually_installs_itself(self) -> None:
        self.assertIn(Path(r"C:\Program Files (x86)\Inno Setup 6\ISCC.exe"),
                      build_installer.ISCC_LOCATIONS)
        self.assertIn(Path(r"C:\Program Files\Inno Setup 6\ISCC.exe"),
                      build_installer.ISCC_LOCATIONS)

    def test_no_engine_ceiling_sits_between_this_product_and_a_bundled_one(self) -> None:
        # The number is the claim: a onefile bundle of a browser with no engine is about 13 MB and a
        # Chromium is roughly 200 MB. A ceiling that allowed the second would prove nothing.
        self.assertGreater(build_installer.NO_BUNDLED_ENGINE_CEILING, 20 * 1024 * 1024)
        self.assertLess(build_installer.NO_BUNDLED_ENGINE_CEILING, 150 * 1024 * 1024)

    def test_a_program_that_is_not_there_is_a_verdict_and_not_a_traceback(self) -> None:
        code, out, err, timed_out = build_installer.launch(
            [str(Path(scratch("phormi-install-")) / "absent.exe")], HERE, 30)
        self.assertNotEqual(code, 0)
        self.assertFalse(timed_out)
        self.assertIn("absent.exe", err)


if __name__ == "__main__":
    unittest.main()
