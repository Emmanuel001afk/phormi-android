"""Overview previews are bounded, session-only and follow the live tab list."""
import unittest
from pathlib import Path

from tests.test_browser import make, scratch


class TabOverviewTest(unittest.TestCase):
    def test_active_and_previously_visible_tabs_have_ephemeral_previews(self):
        base = scratch('phormi-overview-')
        _, app, _ = make(base=base)
        app.start()
        first = app.tabs[0].tab_id
        self.assertTrue(app.tab_overview()[str(first)].startswith('data:image/jpeg;base64,'))
        app.open_tab('https://example.com')
        second = app.tabs[1].tab_id
        previews = app.tab_overview()
        self.assertEqual({str(first), str(second)}, set(previews))
        app.close_tab(first)
        self.assertNotIn(str(first), app.tab_overview())
        self.assertFalse(any('data:image/jpeg;base64' in p.read_text(encoding='utf-8')
                             for p in Path(base).rglob('*.json')))
        app.shutdown()
        self.assertEqual({}, app._tab_previews)

    def test_private_previews_never_write_to_disk(self):
        base = scratch('phormi-private-overview-')
        _, app, _ = make(base=base, ghost=True)
        app.start()
        self.assertTrue(app.tab_overview())
        self.assertEqual([], list(Path(base).rglob('*.json')))
        app.shutdown()
        self.assertEqual({}, app._tab_previews)
