import unittest
from unittest.mock import Mock, patch

from phormi_desktop import default_browser, persistence, session
from tests.test_browser import make
from dataclasses import replace


class DefaultBrowserTest(unittest.TestCase):
    def test_accepts_exactly_one_http_link_and_preserves_query(self):
        link = 'https://example.com/path?q=one%20two&x=1#part'
        self.assertEqual(link, default_browser.link_target([default_browser.LINK_FLAG, link]))
        self.assertEqual('http://example.com:8080/', default_browser.link_target([default_browser.LINK_FLAG, 'http://example.com:8080/']))

    def test_refuses_schemes_credentials_options_and_malformed_values(self):
        for args in ([], [default_browser.LINK_FLAG], [default_browser.LINK_FLAG, 'https://x', '--ghost'],
                     [default_browser.LINK_FLAG, 'file:///C:/x'], [default_browser.LINK_FLAG, 'javascript:alert(1)'],
                     [default_browser.LINK_FLAG, 'https://user:password@example.com'],
                     [default_browser.LINK_FLAG, 'https://example.com:99999/'],
                     [default_browser.LINK_FLAG, 'https://example.com/"--close-and-delete'],
                     [default_browser.LINK_FLAG, 'https://example.com/\n--ghost'],
                     [default_browser.LINK_FLAG, 'https://example.com/' + 'x' * 4096],
                     [default_browser.LINK_FLAG, '--close-and-delete']):
            with self.subTest(args=args):
                self.assertIsNone(default_browser.link_target(args))

    def test_protocol_launch_rejects_extra_switches_before_backend_is_created(self):
        from phormi_desktop import __main__ as entry
        with patch.object(entry, 'PyWebViewBackend') as backend, patch.object(entry, '_say'):
            result = entry.main([default_browser.LINK_FLAG, 'https://example.com/', '--close-and-delete'])
        self.assertEqual(result, 1)
        backend.assert_not_called()

    def test_opens_only_fixed_windows_settings_page(self):
        opener = Mock()
        self.assertTrue(default_browser.open_settings('win32', opener)['ok'])
        opener.assert_called_once_with('ms-settings:defaultapps')
        self.assertFalse(default_browser.open_settings('linux', opener)['ok'])
        self.assertFalse(default_browser.open_settings('win32', Mock(side_effect=OSError()))['ok'])

    def test_external_window_does_not_overwrite_previous_tab_session(self):
        backend, app, _ = make(urls=('https://example.com/',))
        persistence.write(app.profile_folder, persistence.SessionRecord(tabs=[persistence.StoredTab('https://old.example/')]))
        app.session = replace(app.session, external_link=True)
        app.start()
        app.persist()
        app.on_window_closing()
        self.assertEqual(persistence.read(app.profile_folder).tabs[0].url, 'https://old.example/')
        app.shutdown()
