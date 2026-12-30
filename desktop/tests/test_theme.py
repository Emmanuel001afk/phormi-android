"""The appearance choice applies to browser chrome and locally rendered new tabs."""
import unittest
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import settings, start_page
from tests.test_browser import make


class ThemeTest(unittest.TestCase):
    def test_theme_is_saved_and_open_home_pages_refresh(self):
        backend, app, base = make()
        app.start()
        page = backend.page_windows()[0]
        self.assertTrue(app.choose_theme('dark')['ok'])
        self.assertEqual('dark', app.state()['theme'])
        self.assertEqual('dark', settings.read(base).theme)
        self.assertIn('class="theme-dark"', page.html_loads[-1])
        self.assertIn('body.theme-dark', page.html_loads[-1])
        self.assertTrue(app.choose_theme('system')['ok'])
        self.assertIn('class="theme-system"', page.html_loads[-1])
        self.assertFalse(app.choose_theme('invalid')['ok'])
        app.shutdown()

    def test_private_can_read_but_cannot_change_saved_theme(self):
        _, app, base = make()
        app.start()
        self.assertTrue(app.choose_theme('dark')['ok'])
        before = Path(base, 'settings.json').read_text(encoding='utf-8')
        _, private, _ = make(ghost=True, base=base)
        private.start()
        self.assertEqual('dark', private.state()['theme'])
        self.assertFalse(private.choose_theme('light')['ok'])
        self.assertEqual(before, Path(base, 'settings.json').read_text(encoding='utf-8'))
        private.shutdown()
        app.shutdown()

    def test_failure_rolls_back_and_untrusted_theme_is_sanitized(self):
        _, app, _ = make()
        app.start()
        with patch('phormi_desktop.settings.write', return_value=False):
            self.assertFalse(app.choose_theme('dark')['ok'])
        self.assertEqual('system', app.settings.theme)
        markup = start_page.start_page_html(theme='dark" onclick="alert(1)')
        self.assertIn('class="theme-system"', markup)
        self.assertNotIn('onclick="alert', markup)
        app.shutdown()
