"""Search suggestion privacy, parsing and explicit user permission."""
import unittest
from unittest import mock

from phormi_desktop import settings, suggestions
from tests.test_browser import make, scratch


class SuggestionTest(unittest.TestCase):
    def test_only_search_text_goes_to_the_chosen_supported_provider(self):
        for unsafe in ('x', 'localhost', 'test.com', 'foo/bar', 'user@example', 'abc?def', 'c:\\tmp', 'abc\ndef'):
            with self.subTest(unsafe=unsafe):
                self.assertIsNone(suggestions.provider_url('Google', unsafe))
        self.assertIsNone(suggestions.provider_url('Unknown', 'two words'))
        self.assertEqual('https://api.bing.com/osjson.aspx?query=two+words',
                         suggestions.provider_url('Bing', ' two words '))

    def test_limited_and_validated_provider_results(self):
        self.assertEqual(['hello', 'Hello world'], suggestions.parse_response(
            b'["hel", ["hello", "HELLO", "Hello world", "bad\\ntext", ""]]'))
        self.assertEqual(['first', 'second'], suggestions.parse_response(
            b'[{"phrase":"first"},{"phrase":"second"}]'))
        self.assertEqual([], suggestions.parse_response(b'x' * (suggestions.MAX_RESPONSE_BYTES + 1)))
        self.assertEqual([], suggestions.parse_response(b'not json'))
        self.assertEqual([], suggestions.parse_response(b'{}'))

    def test_no_network_without_explicit_permission_or_in_ghost(self):
        base = scratch('phormi-suggestions-')
        _, app, _ = make(base=base)
        app.start()
        with mock.patch.object(suggestions, 'fetch', return_value=['result']) as fetch:
            self.assertEqual([], app.online_suggestions('sample search')['items'])
            fetch.assert_not_called()
            self.assertTrue(app.set_online_suggestions(True)['ok'])
            self.assertTrue(settings.read(base).online_suggestions)
            self.assertEqual(['result'], app.online_suggestions('sample search')['items'])
            fetch.assert_called_once_with('Google', 'sample search')
            _, private, _ = make(base=base, ghost=True)
            self.assertTrue(private.start().ok)
            self.assertFalse(private.state()['onlineSuggestions'])
            self.assertEqual([], private.online_suggestions('private search')['items'])
            self.assertFalse(private.set_online_suggestions(False)['ok'])
            self.assertEqual(1, fetch.call_count)
            private.shutdown()
        app.shutdown()

    def test_disabling_or_changing_provider_while_request_is_in_flight_discards_results(self):
        _, app, _ = make()
        app.start()
        app.set_online_suggestions(True)
        def disable(*args):
            app.settings.online_suggestions = False
            return ['stale']
        with mock.patch.object(suggestions, 'fetch', side_effect=disable):
            self.assertEqual([], app.online_suggestions('sample search')['items'])
        app.shutdown()

    def test_redirects_are_refused(self):
        self.assertIsNone(suggestions._NoRedirect().redirect_request(None, None, 302, '', {}, 'https://example.com'))
