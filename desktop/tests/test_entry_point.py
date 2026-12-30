"""The entry point and its reporting, tested without a webview installed.

A windowed ``.exe`` has no console, and the sentences this app exists to say — a refused private
window, a private directory that could not be erased — are sentences. These tests hold the two
ends of that: the fallback order a report takes, and the fact that the destructive and refusing
paths of ``main`` run to a verdict without ever touching a display.
"""

from __future__ import annotations

import io
import os
import runpy
import sys
import atexit
import shutil
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

_SCRATCH: list[str] = []


def scratch(prefix: str) -> str:
    """A temp directory that is removed when the interpreter leaves, not left behind.

    Each test here needs a profile root, and a root nobody removes is a directory that stays. They
    add up: ext4 refuses to create another subdirectory once a parent holds 65 000 of them, and
    every later ``mkdtemp`` then fails with ``OSError: Too many links`` — which looks exactly like a
    broken audit and a broken suite while nothing is wrong with either.
    """
    path = tempfile.mkdtemp(prefix=prefix)
    _SCRATCH.append(path)
    atexit.register(shutil.rmtree, path, True)
    return path


from phormi_desktop import __main__ as entry, notify, persistence, policy, session as session_module, storage  # noqa: E402
import launcher  # noqa: E402  - the packaged entry point, which lives outside the package

_SENTINEL = object()


class _RaisingStream:
    """A stream that exists but cannot be written, the way a windowed build's stub does."""

    def write(self, text: str) -> int:
        raise ValueError("no console")

    def flush(self) -> None:
        raise ValueError("no console")


class NotifyTest(unittest.TestCase):
    def setUp(self) -> None:
        self.stdout, self.stderr = sys.stdout, sys.stderr
        self.environ = dict(os.environ)
        os.environ.pop(notify.NO_DIALOG_VARIABLE, None)
        self.shown: list[tuple[str, str, bool]] = []

    def tearDown(self) -> None:
        sys.stdout, sys.stderr = self.stdout, self.stderr
        os.environ.clear()
        os.environ.update(self.environ)

    def presenter(self, title: str, message: str, error: bool) -> None:
        self.shown.append((title, message, error))

    def test_a_console_comes_first_and_no_dialog_is_stacked_on_top_of_it(self) -> None:
        sys.stdout = io.StringIO()
        reached = notify.report("1 tab open in Default.", True, presenter=self.presenter)
        self.assertTrue(reached)
        self.assertEqual("1 tab open in Default.\n", sys.stdout.getvalue())
        self.assertEqual([], self.shown)

    def test_a_refusal_goes_to_stderr_not_stdout(self) -> None:
        sys.stdout, sys.stderr = io.StringIO(), io.StringIO()
        notify.report("Nothing was erased.", False, presenter=self.presenter)
        self.assertEqual("", sys.stdout.getvalue())
        self.assertEqual("Nothing was erased.\n", sys.stderr.getvalue())

    def test_with_no_console_the_operating_system_dialog_says_it(self) -> None:
        """Windows, because that is the only platform where a windowed build has no stdout."""
        sys.stdout = sys.stderr = None
        original = sys.platform
        sys.platform = "win32"
        try:
            reached = notify.report("A private window would log you out.", False, presenter=self.presenter)
        finally:
            sys.platform = original
        self.assertTrue(reached)
        self.assertEqual([(notify.TITLE, "A private window would log you out.", True)], self.shown)

    def test_a_stream_that_raises_is_treated_as_no_stream(self) -> None:
        sys.stdout = sys.stderr = _RaisingStream()
        original = sys.platform
        sys.platform = "win32"
        try:
            reached = notify.report("The private session was forgotten.", True, presenter=self.presenter)
        finally:
            sys.platform = original
        self.assertTrue(reached)
        self.assertEqual(1, len(self.shown))
        self.assertFalse(self.shown[0][2], "a success is not shown as an error")

    def test_a_caller_that_already_has_an_interface_does_not_get_a_dialog(self) -> None:
        sys.stdout = sys.stderr = None
        reached = notify.report("message", True, presenter=self.presenter, dialog_allowed=False)
        self.assertFalse(reached)
        self.assertEqual([], self.shown)

    def test_an_empty_message_is_not_a_report(self) -> None:
        sys.stdout = io.StringIO()
        self.assertFalse(notify.report("", True, presenter=self.presenter))
        self.assertFalse(notify.report(None, True, presenter=self.presenter))
        self.assertEqual("", sys.stdout.getvalue())

    def test_a_dialog_that_cannot_be_shown_does_not_raise(self) -> None:
        sys.stdout = sys.stderr = None

        def broken(title: str, message: str, error: bool) -> None:
            raise OSError("no window station")

        original = sys.platform
        sys.platform = "win32"
        try:
            self.assertFalse(notify.report("message", True, presenter=broken))
        finally:
            sys.platform = original

    def test_a_process_started_to_be_read_gets_no_dialog(self) -> None:
        """A modal dialog with nobody to click it away is a hang, not a message.

        This is what the build's smoke runner and a spawned profile window both say: they start a
        process in order to read its exit code, so the report has to end at the exit code.
        """
        sys.stdout = sys.stderr = None
        os.environ[notify.NO_DIALOG_VARIABLE] = "1"
        original = sys.platform
        sys.platform = "win32"
        try:
            reached = notify.report("A private window would log you out.", False,
                                    presenter=self.presenter)
        finally:
            sys.platform = original
        self.assertFalse(reached, "a suppressed report reached nobody, and says so")
        self.assertEqual([], self.shown)

    def test_a_disabled_variable_does_not_suppress_the_dialog(self) -> None:
        """So an empty or switched-off value cannot silently take the dialog away from a user."""
        sys.stdout = sys.stderr = None
        original = sys.platform
        sys.platform = "win32"
        try:
            for value in ("0", "false", "off", ""):
                with self.subTest(value=value):
                    self.shown.clear()
                    os.environ[notify.NO_DIALOG_VARIABLE] = value
                    notify.report("message", True, presenter=self.presenter)
                    self.assertEqual(1, len(self.shown))
        finally:
            sys.platform = original

    def test_a_spawned_window_is_told_there_is_no_dialog_to_click(self) -> None:
        """The child of a window that is already on screen reports into that window, not over it."""
        environment = session_module.child_environment()
        self.assertEqual("1", environment[notify.NO_DIALOG_VARIABLE])
        self.assertEqual(os.environ.get("PATH"), environment.get("PATH"),
                         "the child keeps the rest of its environment")

        started: dict[str, object] = {}

        def popen(arguments, **kwargs):
            started["arguments"] = arguments
            started.update(kwargs)

        session = session_module.parse_args(["--base-dir", scratch("phormi-env-")])
        self.assertTrue(session_module.spawn(session, ["PhormiDesktop.exe", "--ghost"], popen=popen))
        self.assertEqual("1", started["env"][notify.NO_DIALOG_VARIABLE])

    def test_the_dialog_is_only_offered_where_a_windowed_build_has_no_stdout(self) -> None:
        sys.stdout = sys.stderr = None
        original = sys.platform
        sys.platform = "linux"
        try:
            self.assertFalse(notify.report("message", True, presenter=self.presenter))
            self.assertEqual([], self.shown)
        finally:
            sys.platform = original


class EntryPointTest(unittest.TestCase):
    def setUp(self) -> None:
        self.base = scratch("phormi-entry-")
        self.stdout, self.stderr = sys.stdout, sys.stderr
        sys.stdout = io.StringIO()
        sys.stderr = io.StringIO()

    def tearDown(self) -> None:
        sys.stdout, sys.stderr = self.stdout, self.stderr

    def printed(self) -> str:
        return sys.stdout.getvalue() + sys.stderr.getvalue()

    def test_version_and_help_answer_without_opening_anything(self) -> None:
        self.assertEqual(0, entry.main(["--version"]))
        self.assertIn("Phormi for desktop", self.printed())
        sys.stdout = io.StringIO()
        self.assertEqual(0, entry.main(["--help"]))
        self.assertIn("--close-and-delete", self.printed())
        self.assertIn("--ghost", self.printed())

    def test_capabilities_reports_what_a_webview_may_be_asked_to_do(self) -> None:
        self.assertEqual(0, entry.main(["--capabilities", "--renderer", "edgechromium"]))
        output = self.printed()
        self.assertIn("webview: WebView2 (edgechromium)", output)
        self.assertIn("named environments: yes", output)
        self.assertIn("private windows: yes", output)
        self.assertNotIn("why not private", output)

    def test_a_webview_that_cannot_isolate_reports_its_reason(self) -> None:
        self.assertEqual(0, entry.main(["--capabilities", "--renderer", "wkwebview"]))
        output = self.printed()
        self.assertIn("named environments: no", output)
        self.assertIn("private windows: no", output)
        self.assertIn("why not private: WKWebView", output)
        self.assertIn("Nothing was erased and normal browsing is unchanged.", output)

    def test_the_renderer_flag_alone_changes_the_verdict_not_just_the_report(self) -> None:
        """One flag, one meaning: an override drives what the app may promise, and says which
        webview it refused for — so a packaged binary can be smoke-tested on a runner that has
        no display, by asking it to be each webview in turn."""
        for renderer, expected in (
            ("mshtml", "cannot give a private window storage of its own"),
            ("wkwebview", "WKWebView's private mode clears the website data"),
            ("qt", "QtWebEngine cannot give a private window storage of its own"),
        ):
            sys.stdout, sys.stderr = io.StringIO(), io.StringIO()
            with self.subTest(renderer=renderer):
                code = entry.main(["--renderer", renderer, "--ghost", "--base-dir", self.base])
                self.assertEqual(1, code)
                self.assertIn(expected, self.printed())
                self.assertIn("Nothing was erased and normal browsing is unchanged.", self.printed())

    def test_renderer_override_cannot_claim_private_isolation_on_a_weak_renderer(self) -> None:
        with patch.object(entry.PyWebViewBackend, "renderer", return_value="mshtml"):
            code = entry.main(["--ghost", "--renderer", "edgechromium", "--base-dir", self.base])
        self.assertEqual(1, code)
        self.assertIn("could not verify", self.printed())
        self.assertFalse(Path(self.base, "app_webview").exists())

    def test_a_private_window_on_a_webview_without_private_storage_is_refused_before_it_opens(self) -> None:
        code = entry.main(["--ghost", "--renderer", "mshtml", "--base-dir", self.base])
        self.assertEqual(1, code)
        self.assertIn("Nothing was erased and normal browsing is unchanged.", self.printed())
        self.assertFalse(Path(self.base, "app_webview").exists(), "a refused session creates nothing")

    def test_close_and_delete_erases_the_profile_and_exits_without_a_window(self) -> None:
        folder = storage.environment_folder(self.base, "Work")
        Path(folder).mkdir(parents=True, exist_ok=True)
        persistence.write(folder, persistence.SessionRecord(
            tabs=[persistence.StoredTab(url="https://work.example/1"),
                  persistence.StoredTab(url="https://work.example/2")], active=0))
        code = entry.main([
            "--environment", "Work", "--base-dir", self.base, "--close-and-delete",
            "--renderer", "edgechromium",
        ])
        self.assertEqual(0, code)
        self.assertIn("Work closed 2 tabs and was deleted", self.printed())
        self.assertFalse(Path(folder).exists())

    def test_close_and_delete_of_the_default_environment_is_refused_by_the_shared_rule(self) -> None:
        code = entry.main([
            "--base-dir", self.base, "--close-and-delete", "--renderer", "edgechromium",
        ])
        self.assertEqual(1, code)
        self.assertIn("The default environment always exists and cannot be deleted.", self.printed())

    def test_close_and_delete_of_a_ghost_directory_is_refused_too(self) -> None:
        """Ghost is erased by its own session, not by a delete somebody asked for."""
        code = entry.main([
            "--ghost", "--base-dir", self.base, "--close-and-delete", "--renderer", "edgechromium",
        ])
        self.assertEqual(1, code)
        self.assertIn("Ghost is reserved for tabs that are forgotten", self.printed())

    def test_close_and_delete_reports_a_directory_the_system_will_not_release(self) -> None:
        folder = storage.environment_folder(self.base, "Work")
        Path(folder).mkdir(parents=True, exist_ok=True)
        original = storage.forget

        def refusing(target):
            return storage.Erase(folder=str(target), ok=False, reason="Access is denied")

        storage.forget = refusing  # type: ignore[assignment]
        try:
            code = entry.main([
                "--environment", "Work", "--base-dir", self.base, "--close-and-delete",
                "--renderer", "edgechromium",
            ])
        finally:
            storage.forget = original  # type: ignore[assignment]
        self.assertEqual(1, code)
        self.assertIn("The system still holds files inside Work's folder", self.printed())
        self.assertIn("Access is denied", self.printed())

    def test_the_renderer_flag_is_taken_out_before_the_session_is_parsed(self) -> None:
        """So it never reaches the command line that spawns another profile's window."""
        arguments = ["--environment", "Work", "--renderer", "mshtml", "--url", "https://x.example"]
        self.assertEqual("mshtml", entry.take_renderer(arguments))
        self.assertEqual(["--environment", "Work", "--url", "https://x.example"], arguments)
        self.assertNotIn("--renderer", session_module.command_line(
            session_module.parse_args(arguments, renderer="mshtml"), environment="Play"))

    def test_the_package_cannot_be_run_as_a_script_so_a_bundle_must_not_be_pointed_at_it(self) -> None:
        """The packaged binary's whole failure, reproduced here on any platform in milliseconds.

        A packager runs the script it is given as a top-level module with no parent package, which
        is what ``runpy.run_path`` does too — and the package's own ``__main__.py`` starts with
        relative imports, so it cannot survive that. Three CI cycles were spent on a Windows runner
        finding out what this test states in one line.
        """
        package_main = Path(entry.__file__).with_name("__main__.py")
        with self.assertRaises(ImportError) as caught:
            runpy.run_path(str(package_main), run_name="__main__")
        self.assertIn("no known parent package", str(caught.exception))

    def test_the_frozen_entry_point_is_the_launcher_and_not_the_package(self) -> None:
        spec = (Path(entry.__file__).resolve().parents[1] / "PhormiDesktop.spec").read_text(encoding="utf-8")
        self.assertIn('os.path.join(HERE, "launcher.py")', spec)
        self.assertNotIn('"phormi_desktop", "__main__.py"', spec)

    def test_the_launcher_answers_the_same_questions_the_module_does(self) -> None:
        """The frozen entry point must not be a second, weaker way in."""
        self.assertEqual(0, launcher.run_argv(["--version"]))
        self.assertEqual(0, launcher.run_argv(["--capabilities", "--renderer", "edgechromium"]))
        self.assertEqual(1, launcher.run_argv(
            ["--renderer", "wkwebview", "--ghost", "--base-dir", scratch("phormi-launcher-")]))

    def test_the_launcher_reports_a_package_that_fails_to_import_at_all(self) -> None:
        """A windowed build has no console for a traceback, and the packager's own fallback is a
        dialog that waits for a person — so the launcher must be the frame that catches this. It
        cannot live in the module that failed to import."""
        saved = sys.modules.get("phormi_desktop.__main__", _SENTINEL)
        sys.modules["phormi_desktop.__main__"] = None  # makes the import raise ImportError
        try:
            code = launcher.main()
        finally:
            if saved is _SENTINEL:
                sys.modules.pop("phormi_desktop.__main__", None)
            else:
                sys.modules["phormi_desktop.__main__"] = saved
        self.assertEqual(1, code)
        self.assertIn("could not start", self.printed())

    def test_an_error_nothing_caught_becomes_a_sentence_and_not_a_traceback(self) -> None:
        """A windowed build has nowhere to print a traceback, and the packager's fallback for one
        is a modal dialog — so the last frame of the program has to be the one that reports."""
        original = entry.main

        def exploding(argv=None):
            raise RuntimeError("No module named 'webview'")

        entry.main = exploding  # type: ignore[assignment]
        try:
            code = entry.run([])
        finally:
            entry.main = original  # type: ignore[assignment]
        self.assertEqual(1, code)
        self.assertIn("stopped on an error nothing caught", self.printed())
        self.assertIn("No module named 'webview'", self.printed())

    def test_an_exit_the_app_asked_for_is_not_swallowed_by_the_last_frame(self) -> None:
        original = entry.main

        def leaving(argv=None):
            raise SystemExit(3)

        entry.main = leaving  # type: ignore[assignment]
        try:
            with self.assertRaises(SystemExit) as caught:
                entry.run([])
        finally:
            entry.main = original  # type: ignore[assignment]
        self.assertEqual(3, caught.exception.code)

    def test_the_flags_parse_into_a_session_the_rest_of_the_app_can_use(self) -> None:
        session = session_module.parse_args(
            ["--environment", "Work", "--url", "https://example.com", "--base-dir", self.base],
            renderer="edgechromium",
        )
        self.assertEqual("Work", session.environment)
        self.assertFalse(session.ghost)
        self.assertTrue(session.fresh)
        self.assertEqual(("https://example.com",), session.urls)
        self.assertEqual(str(Path(self.base, "profiles", "Work")), session_module.profile_folder(session))
        self.assertEqual(policy.ISOLATION_FOLDER, policy.isolation(False))


if __name__ == "__main__":
    unittest.main()
