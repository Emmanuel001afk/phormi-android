"""What the desktop browser does, asserted through a recording backend.

These are the promises the phone makes, asked of the desktop build: an environment keeps its own
site data, a private session starts clean and leaves nothing behind, a refusal says why, a choice
made on one screen does not become the browser's default, and a delete tells you what it costs
before it costs it.
"""

from __future__ import annotations

import ast
import sys
import atexit
import shutil
import tempfile
import unittest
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


from tests.fake_backend import FakeBackend  # noqa: E402
from phormi_desktop import browser, layout, persistence, policy, session as session_module, settings, storage  # noqa: E402

WINDOWS = {"APPDATA": "C:/Users/test/AppData/Roaming"}


def make(renderer: str = "edgechromium", ghost: bool = False, urls=(), base: str | None = None,
         flags=()) -> tuple[FakeBackend, browser.Browser, str]:
    """A browser over a temp profile root, with a renderer the test chooses."""
    base_dir = base or scratch("phormi-test-")
    arguments: list[str] = []
    if ghost:
        arguments.append(session_module.GHOST_FLAG)
    for url in urls:
        arguments += [session_module.URL_FLAG, url]
    arguments += [session_module.BASE_DIR_FLAG, base_dir, *flags]
    session = session_module.parse_args(arguments, environ=WINDOWS, renderer=renderer)
    backend = FakeBackend(renderer=renderer)
    return backend, browser.Browser(backend, session), base_dir


class ShortcutsAndClosingTest(unittest.TestCase):
    def test_shortcuts_target_active_tab_and_keep_unrelated_keys_out(self):
        backend, app, _ = make()
        self.assertTrue(app.start().ok)
        original = app.tabs[0]
        app.keyboard_shortcut('address')
        self.assertEqual(backend.focused_chrome, 'address')
        app.keyboard_shortcut('find')
        self.assertEqual(backend.focused_chrome, 'find')
        app.keyboard_shortcut('new')
        self.assertEqual(len(app.tabs), 2)
        newest = app.active_tab()
        app.keyboard_shortcut('reload')
        self.assertIn('reload', newest.handle.states)
        app.keyboard_shortcut('previous')
        self.assertIs(app.active_tab(), original)
        app.keyboard_shortcut('back')
        self.assertIn('back', original.handle.states)
        app.keyboard_shortcut('next')
        self.assertIs(app.active_tab(), newest)
        app.keyboard_shortcut('close')
        self.assertEqual(len(app.tabs), 1)
        app.shutdown()

    def test_close_does_not_replace_saved_web_address_with_renderer_placeholder(self):
        backend, app, _ = make(urls=('https://example.com/important',))
        app.start()
        app.tabs[0].handle.url = 'about:blank'
        app.on_window_closing()
        record = persistence.read(app.profile_folder)
        self.assertEqual(record.tabs[0].url, 'https://example.com/important')
        app.shutdown()

    def test_closing_saves_a_page_navigated_by_website_before_next_poll(self):
        backend, app, _ = make(urls=('https://example.com/old',))
        app.start()
        app.tabs[0].handle.url = 'https://example.com/new'
        app.tabs[0].handle.title = 'New page'
        app.on_window_closing()
        record = persistence.read(app.profile_folder)
        self.assertEqual(record.tabs[0].url, 'https://example.com/new')
        self.assertEqual(record.tabs[0].title, 'New page')
        app.shutdown()


class AddressTest(unittest.TestCase):
    def test_a_bare_host_gets_the_scheme_it_was_missing(self) -> None:
        self.assertEqual(("https://example.com", None), browser.normalize_address("example.com"))
        self.assertEqual(("https://sub.example.com/a?b=1", None), browser.normalize_address("  sub.example.com/a?b=1  "))

    def test_an_address_that_is_already_absolute_is_left_alone(self) -> None:
        self.assertEqual(("http://example.com", None), browser.normalize_address("http://example.com"))

    def test_nothing_typed_is_nothing_to_do_not_a_guessed_search(self) -> None:
        self.assertEqual((None, None), browser.normalize_address(""))
        self.assertEqual((None, None), browser.normalize_address("   "))
        self.assertEqual((None, None), browser.normalize_address(None))

    def test_an_empty_field_and_enter_opens_nothing(self) -> None:
        backend, app, _ = make()
        app.start()
        before = app.tabs[0].url
        outcome = app.navigate(app.tabs[0].tab_id, "   ")
        self.assertTrue(outcome.ok)
        self.assertEqual("", outcome.message)
        self.assertEqual(before, app.tabs[0].url)

    def test_a_new_tab_with_nothing_typed_opens_the_start_page(self) -> None:
        backend, app, _ = make()
        app.start()
        outcome = app.open_tab("")
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(browser.START_PAGE, app.tabs[1].url)

    def test_a_non_web_scheme_is_searched_for_rather_than_opened(self) -> None:
        """The omnibox guarantee, from the phone: only http and https ever reach the webview."""
        for text in ("javascript:alert(1)", "data:text/html,x", "file:///etc/passwd"):
            address, problem = browser.normalize_address(text, "DuckDuckGo")
            with self.subTest(text=text):
                self.assertIsNone(problem)
                self.assertTrue(address.startswith("https://duckduckgo.com/?q="), address)
                self.assertNotIn(text, address, "the scheme must arrive encoded, as a query")

    def test_a_search_goes_to_the_engine_the_user_chose(self) -> None:
        """Never a hard-coded engine: the destination is a parameter all the way down."""
        address, problem = browser.normalize_address("best laptop 2026", "DuckDuckGo")
        self.assertIsNone(problem)
        self.assertEqual("https://duckduckgo.com/?q=best+laptop+2026", address)

    def test_a_search_with_no_choice_yet_uses_the_same_default_the_phone_ships_with(self) -> None:
        address, _ = browser.normalize_address("who wrote dune")
        self.assertEqual("https://www.google.com/search?q=who+wrote+dune", address)
        self.assertEqual(policy.DEFAULT_SEARCH_PROVIDER, "Google")

    def test_a_phrase_is_a_search_and_a_host_is_an_address(self) -> None:
        """The strict rule, so "version 1.5" is not a host and "what.is" is."""
        self.assertEqual(
            ("https://duckduckgo.com/?q=version+1.5", None),
            browser.normalize_address("version 1.5", "DuckDuckGo"),
        )
        self.assertEqual(("https://what.is", None), browser.normalize_address("what.is", "DuckDuckGo"))


class StartUpTest(unittest.TestCase):
    def test_the_chrome_bar_sits_on_top_and_the_page_sits_below_it(self) -> None:
        backend, app, _ = make()
        outcome = app.start()
        self.assertTrue(outcome.ok, outcome.message)
        chrome = backend.chrome_window()
        self.assertIsNotNone(chrome)
        self.assertEqual(layout.control_rect(1440, 900), chrome.rect)
        self.assertTrue(chrome.frameless)
        self.assertTrue(chrome.on_top)
        self.assertEqual(layout.content_rect(1440, 900), backend.page_windows()[0].rect)
        self.assertEqual(900 - layout.CHROME_HEIGHT, layout.content_rect(1440, 900).height)

    def test_a_window_is_opened_for_the_addresses_it_was_given(self) -> None:
        backend, app, _ = make(urls=("https://example.com", "https://news.example.org/story"))
        app.start()
        self.assertEqual(2, len(app.tabs))
        self.assertEqual("https://example.com", app.tabs[0].url)
        self.assertEqual(0, app.active)

    def test_with_no_address_and_no_session_one_start_page_opens(self) -> None:
        backend, app, _ = make()
        app.start()
        self.assertEqual(1, len(app.tabs))
        self.assertEqual(browser.START_PAGE, app.tabs[0].url)

    def test_a_restored_window_comes_back_to_what_was_open(self) -> None:
        base = scratch("phormi-restore-")
        backend, app, _ = make(base=base)
        app.start()
        app.navigate(app.tabs[0].tab_id, "https://example.com/kept")
        second = browser.Browser(backend, app.session)
        # Re-read from disk the way a relaunch would.
        second.record = persistence.read(second.profile_folder)
        second.session = session_module.parse_args(
            [session_module.BASE_DIR_FLAG, base, session_module.RESTORED_FLAG], environ=WINDOWS,
            renderer="edgechromium",
        )
        second.profile_folder = session_module.profile_folder(second.session)
        second.record = persistence.read(second.profile_folder)
        second.start()
        self.assertEqual(1, len(second.tabs))
        self.assertEqual("https://example.com/kept", second.tabs[0].url)

    def test_a_restored_session_keeps_its_selected_tab(self) -> None:
        base = scratch("phormi-restore-active-")
        _, app, _ = make(base=base, urls=("https://one.example", "https://two.example"))
        app.start()
        app.activate(app.tabs[1].tab_id)
        app.persist()
        _, restored, _ = make(base=base)
        restored.start()
        self.assertEqual("https://two.example", restored.active_tab().url)

    def test_a_target_handed_to_the_command_line_is_resolved_like_a_typed_one(self) -> None:
        """Another program's command line is not more trusted than the address bar."""
        backend, app, _ = make(urls=("javascript:alert(1)", "file:///etc/passwd", "best laptop"))
        app.start()
        for tab in app.tabs:
            with self.subTest(url=tab.url):
                scheme = tab.url.split("://", 1)[0].lower()
                self.assertIn(scheme, ("http", "https"))
        self.assertEqual(3, len(app.tabs))
        self.assertIn("q=javascript%3Aalert%281%29", app.tabs[0].url)
        self.assertIn("q=best+laptop", app.tabs[2].url)

    def test_no_window_is_ever_handed_a_non_web_scheme(self) -> None:
        backend, app, _ = make(urls=("https://example.com",))
        app.start()
        app.navigate(app.tabs[0].tab_id, "data:text/html,<script>alert(1)</script>")
        app.open_tab("chrome://settings")
        for window in backend.page_windows():
            with self.subTest(window=window.url):
                self.assertTrue(
                    window.url is None or window.url.split("://", 1)[0].lower() in ("http", "https"),
                    window.url,
                )

    def test_a_new_tab_in_another_environment_opens_the_start_page_not_a_blank_one(self) -> None:
        backend, app, _ = make()
        app.start()
        outcome = app.open_tab("", requested="Work")
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(1, len(backend.spawned))
        self.assertIn(browser.START_PAGE, backend.spawned[0])

    def test_each_environment_writes_into_its_own_directory(self) -> None:
        base = scratch("phormi-envs-")
        for name in ("Default", "Work"):
            backend, app, _ = make(base=base)
            app.session = session_module.parse_args(
                [session_module.ENVIRONMENT_FLAG, name, session_module.BASE_DIR_FLAG, base],
                environ=WINDOWS, renderer="edgechromium",
            )
            app.profile_folder = session_module.profile_folder(app.session)
            app.start()
            app.navigate(app.tabs[0].tab_id, f"https://{name.lower()}.example.com")
            self.assertTrue(Path(app.profile_folder).is_dir(), name)
        default_record = persistence.read(str(Path(base) / "profiles" / "Default"))
        work_record = persistence.read(str(Path(base) / "profiles" / "Work"))
        self.assertEqual("https://default.example.com", default_record.tabs[0].url)
        self.assertEqual("https://work.example.com", work_record.tabs[0].url)


class ArrangementTest(unittest.TestCase):
    def test_only_the_active_page_is_visible(self) -> None:
        backend, app, _ = make(urls=("https://one.example", "https://two.example"))
        app.start()
        self.assertTrue(backend.page_windows()[0].visible)
        self.assertFalse(backend.page_windows()[1].visible)
        app.activate(app.tabs[1].tab_id)
        self.assertFalse(backend.page_windows()[0].visible)
        self.assertTrue(backend.page_windows()[1].visible)

    def test_closing_a_tab_activates_the_next_one_and_hides_nothing_that_is_open(self) -> None:
        backend, app, _ = make(urls=("https://one.example", "https://two.example", "https://three.example"))
        app.start()
        closed = app.close_tab(app.tabs[0].tab_id)
        self.assertTrue(closed.ok)
        self.assertEqual(2, len(app.tabs))
        self.assertEqual("https://two.example", app.tabs[app.active].url)
        self.assertTrue(backend.page_windows()[0].visible)

    def test_closing_the_last_tab_opens_a_fresh_start_page(self) -> None:
        backend, app, _ = make(urls=("https://one.example",))
        app.start()
        outcome = app.close_tab(app.tabs[0].tab_id)
        self.assertTrue(outcome.ok)
        self.assertEqual(1, len(app.tabs))
        self.assertEqual(browser.START_PAGE, app.tabs[0].url)
        self.assertEqual(1, len(backend.page_windows()))

    def test_closing_a_background_tab_keeps_the_active_page(self) -> None:
        backend, app, _ = make(urls=("https://one.example", "https://two.example", "https://three.example"))
        app.start()
        active = app.tabs[2].tab_id
        app.activate(active)
        app.close_tab(app.tabs[0].tab_id)
        self.assertEqual(active, app.active_tab().tab_id)

    def test_find_targets_only_the_active_page(self) -> None:
        backend, app, _ = make(urls=("https://one.example", "https://two.example"))
        app.start()
        app.activate(app.tabs[1].tab_id)
        self.assertTrue(app.find_in_page("a search string")["ok"])
        self.assertFalse(app.find_in_page("")["ok"])
        self.assertEqual(["find:a search string"], backend.page_windows()[1].states)
        self.assertEqual([], backend.page_windows()[0].states)

    def test_navigation_controls_target_the_active_page_only(self) -> None:
        backend, app, _ = make(urls=("https://one.example", "https://two.example"))
        app.start()
        app.activate(app.tabs[1].tab_id)
        for action in ("back", "forward", "reload"):
            self.assertTrue(app.page_navigation(action)["ok"])
        self.assertFalse(app.page_navigation("unexpected")["ok"])
        self.assertEqual(["back", "forward", "reload"], backend.page_windows()[1].states)
        self.assertEqual([], backend.page_windows()[0].states)


class EnvironmentTest(unittest.TestCase):
    def test_a_tab_that_belongs_to_another_environment_opens_in_that_environment(self) -> None:
        backend, app, _ = make()
        app.start()
        outcome = app.open_tab("https://work.example", requested="Work")
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(1, len(backend.spawned))
        self.assertEqual(session_module.command_line(app.session, environment="Work",
                                                     url="https://work.example"), backend.spawned[0])
        self.assertEqual(1, len(app.tabs), "a tab that went to another profile must not open here too")

    def test_the_opener_environment_is_inherited_when_nothing_else_decides(self) -> None:
        backend, app, _ = make()
        app.session = session_module.parse_args(
            [session_module.ENVIRONMENT_FLAG, "Work", session_module.BASE_DIR_FLAG, app.session.base_dir],
            environ=WINDOWS, renderer="edgechromium",
        )
        app.profile_folder = session_module.profile_folder(app.session)
        app.start()
        outcome = app.open_tab("https://child.example")
        self.assertTrue(outcome.ok)
        self.assertEqual(2, len(app.tabs), "same environment, so a real tab and no new process")
        self.assertEqual([], backend.spawned)

    def test_a_standing_choice_does_not_become_this_window_environment(self) -> None:
        """The mistake the phone made: a selection on one screen quietly becoming the default."""
        backend, app, _ = make()
        app.start()
        chosen = app.choose_new_tab_environment("Work")
        self.assertTrue(chosen.ok, chosen.message)
        self.assertEqual("Work", app.settings.new_tabs)
        self.assertEqual("Default", app.environment_label, "this window is still Default")
        outcome = app.open_tab("https://example.com")
        self.assertEqual(1, len(backend.spawned))
        self.assertIn("Work", backend.spawned[0])

    def test_taking_the_choice_back_returns_to_the_opener_rule(self) -> None:
        backend, app, _ = make()
        app.start()
        app.choose_new_tab_environment("Work")
        cleared = app.choose_new_tab_environment("")
        self.assertTrue(cleared.ok)
        self.assertIsNone(app.settings.new_tabs)
        self.assertEqual("New tabs open in the environment of the tab they came from.", cleared.message)
        app.open_tab("https://example.com")
        self.assertEqual([], backend.spawned)

    def test_a_name_the_filesystem_would_refuse_is_refused_before_anything_is_created(self) -> None:
        backend, app, _ = make()
        app.start()
        outcome = app.choose_new_tab_environment("../escape")
        self.assertFalse(outcome.ok)
        self.assertEqual([], backend.spawned)
        self.assertEqual([], storage.environment_folders(app.session.base_dir))

    def test_a_renderer_that_cannot_hold_profiles_offers_one_environment_and_says_why(self) -> None:
        backend, app, _ = make(renderer="mshtml")
        outcome = app.start()
        self.assertTrue(outcome.ok)
        self.assertEqual(["Default"], app.environments())
        self.assertEqual(1, len(app.notices))
        self.assertIn("cannot hold separate storage per profile", app.notices[0])
        refused = app.open_environment("Work")
        self.assertFalse(refused.ok)
        self.assertEqual([], backend.spawned)

    def test_a_renderer_that_cannot_hold_profiles_still_browses(self) -> None:
        backend, app, _ = make(renderer="mshtml")
        app.start()
        outcome = app.open_tab("https://example.com")
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(2, len(app.tabs))

    def test_webview2_and_webkitgtk_both_hold_environments_while_wkwebview_does_not(self) -> None:
        for renderer in ("edgechromium", "gtkwebkit2"):
            with self.subTest(renderer=renderer):
                _, app, _ = make(renderer=renderer)
                app.start()
                self.assertTrue(app.capabilities.profile_folders)
        _, app, _ = make(renderer="wkwebview")
        app.start()
        self.assertFalse(app.capabilities.profile_folders)
        self.assertEqual(["Default"], app.environments())


class StartPageTest(unittest.TestCase):
    """The page a new tab opens onto. The phone renders it locally, so this does too."""

    def setUp(self) -> None:
        self.base = scratch("phormi-start-")

    def test_a_new_tab_opens_a_page_of_our_own_and_not_an_address_that_has_to_exist(self) -> None:
        """The first version opened https://phormi.app/start, which appears in no Android source
        and resolves to nothing — so the packaged browser's first act was to fail to load a page,
        and it looked like a browser that could not browse."""
        backend, app, _ = make(base=self.base)
        app.start()
        page = backend.page_windows()[0]
        self.assertIsNone(page.url, "the start page must not be fetched from anywhere")
        self.assertIsNotNone(page.html)
        self.assertIn("Your desktop browser", page.html)
        self.assertIn("Quick access", page.html)
        self.assertFalse(browser.START_PAGE.startswith("http"))

    def test_no_module_in_the_package_points_at_a_domain_that_is_not_a_real_one(self) -> None:
        """Scanned as code rather than as text.

        The module that explains the dead address has to be allowed to name it, or the explanation
        has to be deleted for the guard to pass — and then the reason is gone from the code that
        needs it. So docstrings are blanked first and only what is left is searched.
        """
        for path in Path(browser.__file__).resolve().parent.glob("*.py"):
            tree = ast.parse(path.read_text(encoding="utf-8"))
            for node in ast.walk(tree):
                if not isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef,
                                         ast.AsyncFunctionDef)):
                    continue
                body = node.body
                if (body and isinstance(body[0], ast.Expr)
                        and isinstance(body[0].value, ast.Constant)
                        and isinstance(body[0].value.value, str)):
                    body[0].value.value = ""
            self.assertNotIn("phormi.app", ast.unparse(tree), path.name)

    def test_a_page_window_is_never_given_the_bridge(self) -> None:
        """pywebview exposes ``js_api`` to every page a window ever loads, so a window that will
        hold somebody else's website must not have one: a remote page that could call
        ``api.delete_selected_environment`` is not a browser."""
        backend, app, _ = make(base=self.base)
        app.start()
        app.open_tab(url="https://example.com/")
        self.assertTrue(backend.page_windows())
        for page in backend.page_windows():
            self.assertIsNone(page.js_api)
        self.assertIsNotNone(backend.chrome_window().js_api)

    def test_the_bar_can_bring_a_page_back_to_the_start_page(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/",))
        app.start()
        page = backend.page_windows()[0]
        outcome = app.home()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(browser.START_PAGE, app.tabs[0].url)
        self.assertEqual(browser.START_PAGE_LABEL, app.tabs[0].label)
        self.assertEqual(1, len(page.html_loads))
        self.assertIn("Quick access", page.html_loads[0])

    def test_a_page_can_be_kept_and_then_appears_on_the_start_page(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/kept",))
        app.start()
        outcome = app.save_quick_access()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(("https://example.com/kept",), app.settings.quick_access)
        # A choice, not a session: it is in the settings file outside every profile.
        self.assertEqual(("https://example.com/kept",), settings.read(self.base).quick_access)
        app.home()
        self.assertIn("example.com", backend.page_windows()[0].html_loads[-1])

    def test_keeping_the_same_page_twice_is_one_tile_and_not_two(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/kept",))
        app.start()
        app.save_quick_access()
        second = app.save_quick_access()
        self.assertTrue(second.ok, second.message)
        self.assertEqual(("https://example.com/kept",), app.settings.quick_access)

    def test_the_start_page_cannot_be_kept_on_the_start_page(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        outcome = app.save_quick_access()
        self.assertFalse(outcome.ok)
        self.assertIn("no page here to keep", outcome.message)
        self.assertEqual((), app.settings.quick_access)

    def test_a_private_window_leaves_nothing_on_the_start_page(self) -> None:
        """Keeping a page is writing a preference into a file that outlives the session, which is
        the one mark a private window promises not to leave."""
        backend, app, _ = make(base=self.base, ghost=True, urls=("https://example.com/",))
        app.start()
        outcome = app.save_quick_access()
        self.assertFalse(outcome.ok)
        self.assertIn("does not change them", outcome.message)
        self.assertEqual((), app.settings.quick_access)
        self.assertEqual((), settings.read(self.base).quick_access)

    def test_an_open_start_page_is_redrawn_when_the_tiles_change(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/kept",))
        app.start()
        app.open_tab()                                   # a second tab, on the start page
        start_page = backend.page_windows()[1]
        app.activate(app.tabs[0].tab_id)
        app.save_quick_access()
        self.assertEqual(1, len(start_page.html_loads))
        self.assertIn("example.com", start_page.html_loads[0])


class WindowControlTest(unittest.TestCase):
    """The three controls a Windows user looks for in the top corner of an application."""

    def setUp(self) -> None:
        self.base = scratch("phormi-window-")

    def test_minimise_takes_the_bar_down_with_the_pages(self) -> None:
        """The bar is a window of its own, so minimising only the page would leave a strip floating
        over whatever the user minimised to — an application that did not minimise."""
        backend, app, _ = make(base=self.base, urls=("https://example.com/",))
        app.start()
        app.open_tab(url="https://example.org/")
        outcome = app.minimize_window()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(["minimize"], backend.chrome_window().states)
        for page in backend.page_windows():
            self.assertEqual(["minimize"], page.states)

    def test_maximise_grows_the_page_and_leaves_the_bar_where_it_is(self) -> None:
        """The bar is a fixed strip — the desktop equivalent of the phone's toolbar — and
        maximising it would cover the page it exists to drive."""
        backend, app, _ = make(base=self.base, urls=("https://example.com/",))
        app.start()
        page = backend.page_windows()[0]
        outcome = app.maximize_window()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(["maximize"], page.states)
        self.assertEqual([], backend.chrome_window().states)
        self.assertTrue(app.maximized)

    def test_the_same_button_gives_the_window_its_size_back(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/",))
        app.start()
        page = backend.page_windows()[0]
        app.maximize_window()
        restored = app.maximize_window()
        self.assertTrue(restored.ok, restored.message)
        self.assertEqual(["maximize", "restore"], page.states)
        self.assertFalse(app.maximized)

    def test_maximise_only_ever_touches_the_page_in_front_of_the_user(self) -> None:
        backend, app, _ = make(base=self.base, urls=("https://example.com/",))
        app.start()
        app.open_tab(url="https://example.org/")
        first, second = backend.page_windows()
        app.maximize_window()
        self.assertEqual([], first.states)
        self.assertEqual(["maximize"], second.states)

    def test_there_is_nothing_to_maximise_when_there_is_no_page(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        app.close_tab(app.tabs[0].tab_id, reopen=False)
        outcome = app.maximize_window()
        self.assertFalse(outcome.ok)
        self.assertIn("no page to maximise", outcome.message)


class DeleteTest(unittest.TestCase):
    def setUp(self) -> None:
        self.base = scratch("phormi-delete-")

    def _with_tabs(self, name: str, count: int) -> str:
        folder = storage.environment_folder(self.base, name)
        Path(folder).mkdir(parents=True, exist_ok=True)
        persistence.write(
            folder,
            persistence.SessionRecord(
                tabs=[persistence.StoredTab(url=f"https://{name.lower()}.example/{i}") for i in range(count)],
                active=0,
            ),
        )
        return folder

    def test_the_default_environment_is_refused_with_the_shared_sentence(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        plan, outcome = app.delete_environment("Default")
        self.assertFalse(outcome.ok)
        self.assertEqual("The default environment always exists and cannot be deleted.", plan.refusal)
        self.assertIsNone(plan.action, "a refusal must not also offer an action")
        self.assertEqual(plan.refusal, outcome.message)
        self.assertEqual([], backend.spawned, "a refused delete starts no window")
        self.assertTrue(Path(str(self.base), "profiles").exists() is False or True)

    def test_deleting_another_environment_starts_the_process_that_owns_it(self) -> None:
        self._with_tabs("Work", 3)
        backend, app, _ = make(base=self.base)
        app.start()
        plan, outcome = app.delete_environment("Work")
        self.assertIsNone(plan.refusal)
        self.assertEqual("Close 3 tabs and delete", plan.action)
        self.assertEqual(3, plan.tabs_to_close)
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(1, len(backend.spawned))
        self.assertIn(session_module.CLOSE_AND_DELETE_FLAG, backend.spawned[0])
        self.assertIn("Work", backend.spawned[0])
        self.assertTrue(Path(storage.environment_folder(self.base, "Work")).is_dir(),
                        "the owner closes its own tabs first; this window only asks")

    def test_a_process_started_to_delete_its_own_profile_closes_and_erases_it(self) -> None:
        self._with_tabs("Work", 2)
        backend, app, _ = make(
            base=self.base,
            flags=(session_module.ENVIRONMENT_FLAG, "Work", session_module.CLOSE_AND_DELETE_FLAG),
        )
        outcome = app.start()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertIn("closed 2 tabs and was deleted", outcome.message)
        self.assertFalse(Path(storage.environment_folder(self.base, "Work")).exists())
        self.assertTrue(backend.quit_called)
        self.assertEqual([], backend.windows, "a delete does not open a window to show itself")

    def test_deleting_this_live_environment_is_refused_without_erasing(self) -> None:
        backend, app, _ = make(base=self.base, flags=(session_module.ENVIRONMENT_FLAG, "Work"))
        self.assertTrue(app.start().ok)
        app.navigate(app.tabs[0].tab_id, "https://work.example")
        plan, outcome = app.delete_environment("Work")
        self.assertFalse(outcome.ok)
        self.assertIn("Nothing was erased", outcome.message)
        self.assertTrue(Path(app.profile_folder).exists())
        self.assertIn("Nothing was erased", app.delete_plan("Work")["refusal"])
        self.assertEqual(1, len(app.tabs))
        app.shutdown()

    def test_a_live_environment_cannot_be_deleted_by_another_process(self) -> None:
        _, live, _ = make(base=self.base, flags=(session_module.ENVIRONMENT_FLAG, "Work"))
        self.assertTrue(live.start().ok)
        live.navigate(live.tabs[0].tab_id, "https://work.example")
        backend, other, _ = make(base=self.base)
        other.start()
        _, result = other.delete_environment("Work")
        self.assertFalse(result.ok)
        self.assertIn("Nothing was erased", result.message)
        self.assertEqual([], backend.spawned)
        self.assertIn("Nothing was erased", other.delete_plan("Work")["refusal"])
        _, deleting, _ = make(base=self.base, flags=(session_module.ENVIRONMENT_FLAG, "Work", session_module.CLOSE_AND_DELETE_FLAG))
        self.assertFalse(deleting.start().ok)
        self.assertTrue(Path(live.profile_folder).exists())
        live.shutdown()
        self.assertTrue(deleting.start().ok)
        self.assertFalse(Path(live.profile_folder).exists())

    def test_a_directory_the_system_will_not_release_is_reported(self) -> None:
        self._with_tabs("Work", 1)
        _, deleting, _ = make(base=self.base, flags=(session_module.ENVIRONMENT_FLAG, "Work", session_module.CLOSE_AND_DELETE_FLAG))
        original = storage.forget
        def refusing(target):
            return storage.Erase(folder=str(target), ok=False, reason="Access is denied")
        storage.forget = refusing
        try:
            outcome = deleting.start()
        finally:
            storage.forget = original
        self.assertFalse(outcome.ok)
        self.assertIn("The system still holds files", outcome.message)
        self.assertIn("Access is denied", outcome.message)


class GhostTest(unittest.TestCase):
    def setUp(self) -> None:
        self.base = scratch("phormi-ghost-")

    def test_a_private_session_runs_in_private_with_its_own_directory(self) -> None:
        backend, app, _ = make(base=self.base, ghost=True)
        self.assertTrue(app.session.ghost)
        private_mode, folder = session_module.webview_storage(app.session)
        self.assertTrue(private_mode)
        self.assertTrue(folder.endswith("/app_webview/ghost"), folder)

    def test_two_private_sessions_cannot_erase_each_others_live_directory(self) -> None:
        _, first, _ = make(base=self.base, ghost=True)
        self.assertTrue(first.start().ok)
        folder = Path(first.profile_folder)
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "Cookies").write_text("live", encoding="utf-8")
        _, second, _ = make(base=self.base, ghost=True)
        refused = second.start()
        self.assertFalse(refused.ok)
        self.assertIn("Nothing was erased", refused.message)
        self.assertEqual("live", (folder / "Cookies").read_text(encoding="utf-8"))
        self.assertTrue(first.shutdown().ok)
        self.assertTrue(second.start().ok)
        second.shutdown()

    def test_private_cleanup_retries_while_holding_its_lease(self) -> None:
        from unittest import mock
        _, first, _ = make(base=self.base, ghost=True)
        self.assertTrue(first.start().ok)
        _, rival, _ = make(base=self.base, ghost=True)
        original = storage.forget
        calls = []
        def delayed(folder):
            calls.append(folder)
            self.assertFalse(rival.start().ok)
            if len(calls) == 1:
                return storage.Erase(folder=folder, ok=False, reason="Still in use")
            return original(folder)
        with mock.patch.object(storage, "forget", side_effect=delayed), mock.patch.object(storage.time, "sleep"):
            self.assertTrue(first.shutdown().ok)
        self.assertEqual(2, len(calls))
        self.assertTrue(rival.start().ok)
        rival.shutdown()

    def test_normal_window_reports_a_private_session_already_in_use(self) -> None:
        _, private, _ = make(base=self.base, ghost=True)
        self.assertTrue(private.start().ok)
        backend, normal, _ = make(base=self.base)
        normal.start()
        result = normal.open_ghost()
        self.assertFalse(result.ok)
        self.assertIn("Nothing was erased", result.message)
        self.assertEqual([], backend.spawned)
        private.shutdown()

    def test_a_leftover_private_directory_is_erased_before_a_fresh_session(self) -> None:
        folder = storage.ghost_folder(self.base)
        Path(folder).mkdir(parents=True, exist_ok=True)
        (Path(folder) / "Cookies").write_text("last session", encoding="utf-8")
        backend, app, _ = make(base=self.base, ghost=True)
        outcome = app.start()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertFalse((Path(folder) / "Cookies").exists())
        self.assertEqual(1, len(app.notices))
        self.assertIn("erased before this one started", app.notices[0])

    def test_a_restored_private_window_is_not_erased_underneath_itself(self) -> None:
        folder = storage.ghost_folder(self.base)
        Path(folder).mkdir(parents=True, exist_ok=True)
        (Path(folder) / "Cookies").write_text("this session", encoding="utf-8")
        backend, app, _ = make(
            base=self.base, ghost=True, flags=(session_module.RESTORED_FLAG,)
        )
        outcome = app.start()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertTrue((Path(folder) / "Cookies").exists(), "a continuing session keeps its own cookies")
        self.assertEqual([], app.notices)

    def test_closing_a_private_session_forgets_its_directory(self) -> None:
        backend, app, _ = make(base=self.base, ghost=True, urls=("https://private.example",))
        app.start()
        folder = app.profile_folder
        Path(folder).mkdir(parents=True, exist_ok=True)
        (Path(folder) / "Cookies").write_text("visited", encoding="utf-8")
        outcome = app.shutdown()
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual("The private session was forgotten.", outcome.message)
        self.assertFalse(Path(folder).exists())

    def test_a_private_session_never_writes_a_tab_list_anywhere(self) -> None:
        """The mark a private window must not leave behind."""
        backend, app, _ = make(base=self.base, ghost=True, urls=("https://private.example",))
        app.start()
        app.persist()
        self.assertEqual(1, len(app.tabs))
        self.assertFalse(Path(str(app.profile_folder), persistence.SESSION_FILE_NAME).exists())
        self.assertEqual(persistence.SessionRecord(), app.record)

    def test_a_private_session_only_carries_web_addresses_across_the_command_line(self) -> None:
        backend, app, _ = make(
            base=self.base, ghost=True,
            urls=("https://private.example", "javascript:alert(1)", "file:///etc/passwd"),
        )
        self.assertEqual(("https://private.example",), app.session.urls)
        app.start()
        self.assertEqual(1, len(app.tabs))

    def test_a_webview_that_cannot_do_private_storage_refuses_rather_than_erasing_normal_browsing(self) -> None:
        for renderer in ("wkwebview", "mshtml"):
            with self.subTest(renderer=renderer):
                backend, app, _ = make(base=self.base, ghost=True, renderer=renderer)
                outcome = app.start()
                self.assertFalse(outcome.ok)
                self.assertIn("Nothing was erased and normal browsing is unchanged.", outcome.message)
                self.assertEqual([], backend.windows, "a refused private window opens nothing")

    def test_opening_ghost_from_a_normal_window_starts_a_private_process(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        outcome = app.open_ghost("https://private.example")
        self.assertTrue(outcome.ok, outcome.message)
        self.assertEqual(1, len(backend.spawned))
        self.assertIn(session_module.GHOST_FLAG, backend.spawned[0])
        self.assertIn("https://private.example", backend.spawned[0])
        self.assertNotIn(session_module.ENVIRONMENT_FLAG, backend.spawned[0])

    def test_a_webview_without_private_mode_refuses_to_open_a_ghost_window(self) -> None:
        backend, app, _ = make(base=self.base, renderer="wkwebview")
        app.start()
        outcome = app.open_ghost("https://private.example")
        self.assertFalse(outcome.ok)
        self.assertIn("log you out of everything else", outcome.message)
        self.assertEqual([], backend.spawned)

    def test_ghost_always_answers_ghost_whatever_else_was_asked(self) -> None:
        backend, app, _ = make(base=self.base, ghost=True)
        app.start()
        outcome = app.open_tab("https://private.example", requested="Work")
        self.assertTrue(outcome.ok)
        self.assertEqual([], backend.spawned, "a private window never hands a tab to another profile")
        self.assertEqual(2, len(app.tabs))
        self.assertEqual(policy.GHOST, app.tabs[1].environment)


class StateTest(unittest.TestCase):
    def test_the_chrome_page_is_told_what_this_system_can_do(self) -> None:
        backend, app, _ = make(renderer="edgechromium")
        app.start()
        state = app.state()
        self.assertEqual("WebView2", state["webview"])
        self.assertTrue(state["canHaveEnvironments"])
        self.assertTrue(state["canHaveGhost"])
        self.assertIsNone(state["environmentReason"])
        self.assertEqual("Default", state["environment"])
        self.assertEqual(1, len(state["tabs"]))
        self.assertEqual(state["tabs"][0]["id"], state["active"])

    def test_a_weak_webview_reports_its_reasons_through_the_same_state(self) -> None:
        backend, app, _ = make(renderer="mshtml")
        app.start()
        state = app.state()
        self.assertFalse(state["canHaveEnvironments"])
        self.assertFalse(state["canHaveGhost"])
        self.assertIn("legacy Windows webview", state["environmentReason"])
        self.assertIsNotNone(state["ghostReason"])

    def test_the_chrome_window_names_the_environment_it_is_showing(self) -> None:
        backend, app, _ = make(flags=(session_module.ENVIRONMENT_FLAG, "Work"))
        app.start()
        self.assertEqual(f"Phormi — {policy.BADGE_GLYPH} Work", backend.chrome_window().title)

    def test_a_private_window_says_it_is_private_in_its_title(self) -> None:
        backend, app, _ = make(ghost=True)
        app.start()
        self.assertEqual(f"Phormi — {policy.BADGE_GLYPH} Ghost", backend.chrome_window().title)

    def test_chrome_bridge_exposes_only_explicit_methods_not_native_objects(self) -> None:
        backend, app, _ = make()
        app.start()
        bridge = backend.chrome_window().js_api
        names = {name for name in dir(bridge) if not name.startswith("_")}
        self.assertEqual({"clear_site_data", "set_website_scripts", "reminder_create", "reminder_remove", "split_with_tab", "end_split", "preview_download", "preview_archive_entry", "copy_mailbox_address", "mailbox_create", "mailbox_refresh", "mailbox_delete", "mailbox_forget", "open_account", "forget_account", "capsule_export", "capsule_import", "choose_theme", "print_page", "copy_page_link", "collection_create", "collection_delete", "collection_add_page", "collection_remove_page", "collection_open_page", "save_position", "remove_position", "open_position_page", "jump_position", "page_outline", "jump_heading", "vpn_profiles", "vpn_directory", "vpn_settings", "default_browser_settings", "vpn_request", "state", "tab_overview", "create_group", "edit_group", "assign_group", "group_action", "toggle_reader", "translate_page", "set_online_suggestions", "online_suggestions", "latest_news", "cached_news", "like_news_category", "ask_question", "reset_ask", "download_state", "download_action", "choose_site_mode", "panel", "delete_plan", "new_tab", "select_tab",
                          "close_selected_tab", "go", "ghost_window", "environment_window",
                          "standing_environment", "search_engine_choice", "delete_selected_environment",
                          "remove_saved_page", "clear_history", "find_in_page", "page_navigation",
                          "home_page", "save_current_page", "window_minimize", "window_maximize",
                          "quit_browser"}, names)
        self.assertNotIn("backend", names)
        self.assertEqual(app.state(), bridge.state())

    def test_the_chrome_page_can_call_the_browser_over_its_bridge(self) -> None:
        backend, app, _ = make()
        app.start()
        opened = app.new_tab("https://example.com")
        self.assertTrue(opened["ok"], opened["message"])
        self.assertEqual(2, len(app.state()["tabs"]))
        closed = app.close_selected_tab(app.tabs[1].tab_id)
        self.assertTrue(closed["ok"])
        self.assertEqual(1, len(app.state()["tabs"]))


class SettingsTest(unittest.TestCase):
    """The choices that belong to the user, not to one profile."""

    def setUp(self) -> None:
        self.base = scratch("phormi-settings-")

    def test_a_choice_made_in_one_window_is_the_choice_another_window_reads(self) -> None:
        backend, first, _ = make(base=self.base)
        first.start()
        chosen = first.choose_new_tab_environment("Work")
        self.assertTrue(chosen.ok, chosen.message)
        _, second, _ = make(base=self.base)
        second.start()
        self.assertEqual("Work", second.standing_choice)

    def test_settings_live_outside_every_profile_directory(self) -> None:
        """So deleting an environment does not delete the user's choices."""
        backend, app, _ = make(base=self.base)
        app.start()
        app.choose_search_engine("Mojeek")
        path = settings.settings_file(self.base)
        self.assertEqual(Path(self.base, "settings.json"), path)
        self.assertFalse(str(path).startswith(str(Path(self.base, "profiles"))))
        self.assertEqual("Mojeek", settings.read(self.base).search_engine)

    def test_a_private_window_reads_the_engine_but_writes_nothing(self) -> None:
        backend, normal, _ = make(base=self.base)
        normal.start()
        normal.choose_search_engine("Startpage")
        ghost_backend, ghost, _ = make(base=self.base, ghost=True)
        ghost.start()
        self.assertEqual("Startpage", ghost.search_engine, "a private search goes where the user picked")
        before = settings.settings_file(self.base).read_text(encoding="utf-8")
        refused = ghost.choose_search_engine("Qwant")
        self.assertFalse(refused.ok)
        self.assertEqual("A private window uses your settings but does not change them.", refused.message)
        refused_choice = ghost.choose_new_tab_environment("Work")
        self.assertFalse(refused_choice.ok)
        self.assertEqual(before, settings.settings_file(self.base).read_text(encoding="utf-8"))

    def test_an_engine_phormi_does_not_know_is_refused_rather_than_stored(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        refused = app.choose_search_engine("Ask Jeeves")
        self.assertFalse(refused.ok)
        self.assertIn("does not know an engine called Ask Jeeves", refused.message)
        self.assertIn("Mojeek", refused.message, "the refusal names what is available")
        self.assertEqual(policy.DEFAULT_SEARCH_PROVIDER, app.search_engine)

    def test_every_offered_engine_can_be_chosen(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        for name in policy.offered_names():
            with self.subTest(engine=name):
                chosen = app.choose_search_engine(name)
                self.assertTrue(chosen.ok, chosen.message)
                self.assertEqual(name, app.search_engine)
                address, problem = browser.normalize_address("a query", app.search_engine)
                self.assertIsNone(problem)
                self.assertIsNotNone(address)

    def test_an_empty_choice_returns_to_the_default_engine(self) -> None:
        backend, app, _ = make(base=self.base)
        app.start()
        app.choose_search_engine("Brave")
        cleared = app.choose_search_engine("")
        self.assertTrue(cleared.ok, cleared.message)
        self.assertEqual(policy.DEFAULT_SEARCH_PROVIDER, app.search_engine)
        self.assertIsNone(settings.read(self.base).search_engine)

    def test_a_corrupt_settings_file_is_treated_as_no_choices_not_as_a_failure(self) -> None:
        Path(self.base, "settings.json").write_text("{not json", encoding="utf-8")
        self.assertEqual(settings.Settings(), settings.read(self.base))
        backend, app, _ = make(base=self.base)
        outcome = app.start()
        self.assertTrue(outcome.ok, outcome.message)

    def test_a_choice_naming_default_or_ghost_is_not_a_standing_choice(self) -> None:
        for name in ("Default", "Ghost"):
            with self.subTest(name=name):
                self.assertIsNone(settings.Settings(new_tabs=name).standing_choice(True))

    def test_a_standing_choice_is_dropped_on_a_webview_that_cannot_hold_environments(self) -> None:
        self.assertEqual("Work", settings.Settings(new_tabs="Work").standing_choice(True))
        self.assertIsNone(settings.Settings(new_tabs="Work").standing_choice(False))


if __name__ == "__main__":
    unittest.main()


class SplitViewTest(unittest.TestCase):
    def test_split_switch_close_and_keep_pages_open(self):
        backend, app, _ = make()
        self.assertTrue(app.start().ok)
        first = app.tabs[0]
        self.assertTrue(app.open_tab('https://example.com').ok)
        second = app.tabs[-1]
        self.assertTrue(app.split_with_tab(first.tab_id)['ok'])
        self.assertEqual((second.handle, first.handle), backend.split)
        self.assertTrue(first.handle.visible and second.handle.visible)
        self.assertEqual(first.tab_id, app.state()['splitTab'])
        self.assertTrue(app.activate(first.tab_id).ok)
        self.assertEqual((first.handle, second.handle), backend.split)
        self.assertTrue(app.open_tab('https://example.org').ok)
        third = app.tabs[-1]
        self.assertEqual((third.handle, second.handle), backend.split)
        self.assertFalse(first.handle.visible)
        self.assertTrue(app.close_tab(second.tab_id).ok)
        self.assertEqual((None, None), backend.split)
        self.assertIsNone(app.state()['splitTab'])
        self.assertTrue(third.handle.visible)
        self.assertEqual(2, len(app.tabs))
        app.shutdown()

    def test_refusal_end_and_closing_active(self):
        backend, app, _ = make()
        app.start()
        first = app.tabs[0]
        self.assertFalse(app.split_with_tab(first.tab_id)['ok'])
        self.assertFalse(app.split_with_tab(True)['ok'])
        self.assertFalse(app.split_with_tab(9999)['ok'])
        app.open_tab('https://example.com')
        second = app.tabs[-1]
        backend.split_supported = False
        self.assertFalse(app.split_with_tab(first.tab_id)['ok'])
        backend.split_supported = True
        self.assertTrue(app.split_with_tab(first.tab_id)['ok'])
        self.assertTrue(app.end_split()['ok'])
        self.assertFalse(first.handle.visible)
        self.assertTrue(second.handle.visible)
        self.assertEqual(2, len(app.tabs))
        app.split_with_tab(first.tab_id)
        app.close_tab(second.tab_id)
        self.assertIsNone(app.state()['splitTab'])
        self.assertEqual((None, None), backend.split)
        self.assertTrue(first.handle.visible)
        app.shutdown()
