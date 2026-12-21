"""The unprivileged home search must make the same decisions as the toolbar."""
import json
from pathlib import Path
import shutil
import subprocess
import unittest

from phormi_desktop import browser, policy, start_page
from tests.test_browser import make


class HomeSearchTest(unittest.TestCase):
    def test_markup_has_no_privileged_bridge(self):
        markup = start_page.start_page_html(search_engine="Brave")
        self.assertIn('id="home-search"', markup)
        self.assertIn('https://search.brave.com/search?q={query}', markup)
        self.assertNotIn('pywebview.api', markup)

    @unittest.skipUnless(shutil.which("node"), "Node needed to execute the home-page JavaScript")
    def test_javascript_decisions_match_toolbar(self):
        inputs = ["", "  ", "example.com", "example.com/path?q=1", "https://example.org",
                  "best laptop", "javascript:alert(1)", "file:///tmp/x", "127.0.0.1",
                  "café.example", "a*b~c !'()", "🍀 cat", "a\u00a0b", "\u0085a\u0085"]
        vectors = json.loads((Path(__file__).resolve().parents[2] / "tools/policy_vectors/navigation.json").read_text(encoding="utf-8"))
        inputs.extend(case["raw"] for case in vectors["resolve"] if case["raw"] is not None)
        for engine in policy.offered_names():
            script = start_page.search_script(engine).split("const form =")[0]
            template = next(url for name, url in policy.SEARCH_PROVIDERS + policy.BROWSE_ONLY_PROVIDERS
                            if name == engine)
            script += "\nconsole.log(JSON.stringify(" + json.dumps(inputs) + ".map(x => phormiDestination(x, " + json.dumps(template) + "))));"
            result = subprocess.run(["node", "-e", script], check=True, capture_output=True, text=True, encoding="utf-8")
            expected = [browser.normalize_address(value, engine)[0] for value in inputs]
            self.assertEqual(expected, json.loads(result.stdout), engine)

    def test_home_link_navigation_updates_the_toolbar_state(self):
        backend, app, _ = make()
        app.start()
        page = backend.page_windows()[0]
        page.url = "https://example.com/from-home"
        app.sync_from_backend()
        self.assertEqual(page.url, app.tabs[0].url)

    def test_saved_page_can_be_removed_but_not_from_ghost(self):
        backend, app, base = make(urls=("https://example.com",))
        app.start()
        self.assertTrue(app.save_current_page()["ok"])
        _, ghost, _ = make(ghost=True, base=base)
        ghost.start()
        self.assertFalse(ghost.remove_saved_page("https://example.com")["ok"])
        self.assertTrue(app.remove_saved_page("https://example.com")["ok"])
        self.assertEqual((), app.settings.quick_access)

    def test_unsafe_saved_tiles_are_not_rendered(self):
        html = start_page.start_page_html(quick_access=("javascript:alert(1)", "file:///tmp/x", "https://example.com"))
        self.assertNotIn('href="javascript:', html)
        self.assertNotIn('href="file:', html)
        self.assertIn('href="https://example.com"', html)

    def test_history_is_per_environment_and_never_written_by_ghost(self):
        from phormi_desktop import history
        _, app, base = make(urls=("https://normal.example",))
        app.start()
        self.assertIn("https://normal.example", app.state()["history"])
        self.assertTrue((Path(app.profile_folder) / history.FILENAME).exists())
        _, other, _ = make(base=base, flags=("--environment", "Work"))
        other.start()
        self.assertEqual([], other.state()["history"])
        _, ghost, _ = make(base=base, ghost=True, urls=("https://private.example",))
        ghost.start()
        self.assertEqual([], ghost.state()["history"])
        self.assertFalse((Path(ghost.profile_folder) / history.FILENAME).exists())
        self.assertFalse(ghost.clear_history()["ok"])
        self.assertTrue(app.clear_history()["ok"])
        self.assertEqual([], app.history.list())
        self.assertEqual([], app.state()["history"], "clearing does not immediately re-add the open page")

    def test_changing_engine_refreshes_home_pages(self):
        backend, app, _ = make()
        app.start()
        self.assertTrue(app.choose_search_engine("Brave").ok)
        self.assertIn("https://search.brave.com/search?q={query}", backend.page_windows()[0].html_loads[-1])


if __name__ == "__main__":
    unittest.main()
