"""Third-party translation requires explicit consent and a non-local web address."""
import unittest
from urllib.parse import parse_qs, urlsplit

from phormi_desktop import translation
from tests.test_browser import make


class TranslationTest(unittest.TestCase):
    def test_encode_url_without_fragment(self):
        target = translation.translate_url('https://example.com/a?x=1&y=two#private', 'French')
        self.assertEqual('translate.google.com', urlsplit(target).hostname)
        query = parse_qs(urlsplit(target).query)
        self.assertEqual(['https://example.com/a?x=1&y=two'], query['u'])
        self.assertEqual(['fr'], query['tl'])

    def test_refuses_local_credentials_bad_scheme_and_unknown_language(self):
        for address in ('file:///tmp/test', 'http://127.0.0.1/x', 'http://[::1]/', 'http://localhost/a',
                        'http://server.internal/', 'https://user:pass@example.com/', 'https://example.com/\n'):
            with self.subTest(address=address):
                self.assertIsNone(translation.translate_url(address, 'French'))
        self.assertIsNone(translation.translate_url('https://example.com', 'unknown'))

    def test_only_confirmed_user_request_opens_new_grouped_tab(self):
        _, app, _ = make()
        app.start()
        app.navigate(app.tabs[0].tab_id, 'https://example.com/a?secret=1')
        app.create_group('Study')
        app.assign_group(app.tabs[0].tab_id, app.groups[0].id)
        self.assertFalse(app.translate_page('French', False)['ok'])
        self.assertEqual(1, len(app.tabs))
        self.assertTrue(app.translate_page('French', True)['ok'])
        self.assertEqual(2, len(app.tabs))
        self.assertEqual(app.tabs[0].group_id, app.tabs[1].group_id)
        self.assertEqual('translate.google.com', urlsplit(app.tabs[1].url).hostname)
        app.shutdown()
