"""Per-site request modes follow Android host normalization but use WebView2's desktop default."""
import unittest

from phormi_desktop import settings, site_mode
from tests.test_browser import make, scratch


class SiteModeTest(unittest.TestCase):
    def test_host_and_user_agent_policy(self):
        self.assertEqual('example.com', site_mode.host('https://WWW.Example.COM:443/path'))
        self.assertIsNone(site_mode.host('file:///tmp/a'))
        self.assertEqual('mobile', site_mode.resolve('https://www.example.com/', {'example.com': 'mobile'}))
        self.assertEqual('desktop', site_mode.resolve('https://other.example/', {'example.com': 'mobile'}))
        ua = site_mode.mobile_user_agent('Mozilla/5.0 Chrome/134.0.12 Safari/537.36')
        self.assertIn('Android', ua)
        self.assertIn('Chrome/134.0.0.0', ua)

    def test_choice_persists_and_reloads_matching_tabs_only(self):
        base = scratch('phormi-site-mode-')
        backend, app, _ = make(base=base)
        app.start()
        app.navigate(app.tabs[0].tab_id, 'https://www.example.com/one')
        first = app.tabs[0].handle
        app.open_tab('https://other.example')
        other = app.tabs[1].handle
        app.activate(app.tabs[0].tab_id)
        self.assertTrue(app.choose_site_mode('mobile')['ok'])
        self.assertEqual('mobile', settings.read(base).site_modes['example.com'])
        self.assertEqual('mobile', backend.site_mode_resolver('https://example.com/next'))
        self.assertIn('reload', first.states)
        self.assertNotIn('reload', other.states)
        self.assertEqual('mobile', app.state()['siteMode'])
        app.shutdown()

    def test_ghost_cannot_change_shared_site_modes(self):
        base = scratch('phormi-site-mode-')
        _, app, _ = make(base=base)
        app.start()
        app.navigate(app.tabs[0].tab_id, 'https://example.com')
        app.choose_site_mode('mobile')
        _, private, _ = make(base=base, ghost=True)
        private.start()
        private.navigate(private.tabs[0].tab_id, 'https://example.com')
        self.assertEqual('mobile', private.state()['siteMode'])
        self.assertFalse(private.choose_site_mode('desktop')['ok'])
        self.assertEqual('mobile', settings.read(base).site_modes['example.com'])
        private.shutdown()
        app.shutdown()
