"""Ask uses an explicit provider, does not persist credentials and shares page text only on request."""
import json
import unittest
from unittest import mock

from phormi_desktop import ask
from tests.test_browser import make


class AskTest(unittest.TestCase):
    def test_endpoint_and_input_validation(self):
        for endpoint in ('http://example.com/api', 'https://user:pass@example.com',
                         'https://example.com/#fragment', 'javascript:alert(1)', 'https://'):
            with self.subTest(endpoint=endpoint):
                self.assertIsNotNone(ask.validate(endpoint, 'key', 'model', 'hello'))
        self.assertIsNone(ask.validate('https://example.com/v1/chat/completions', 'key', 'model', 'hello'))
        self.assertIsNotNone(ask.validate('https://example.com/', 'key\nother', 'model', 'hello'))
        self.assertIsNotNone(ask.validate('https://example.com/', 'key', 'model', 'x' * (ask.MAX_PROMPT + 1)))

    def test_requests_are_bounded_have_no_redirect_and_include_only_opted_in_page(self):
        class Response:
            def __enter__(self): return self
            def __exit__(self, *args): pass
            def read(self, n):
                self.limit = n
                return json.dumps({'choices': [{'message': {'content': ' Reply '}}]}).encode()
        opener = mock.Mock()
        opener.open.return_value = Response()
        with mock.patch.object(ask, 'build_opener', return_value=opener) as build:
            answer = ask.request_reply('https://example.com/chat', 'secret', 'm1', 'Hello', [], 'page text')
        self.assertEqual('Reply', answer)
        self.assertIsInstance(build.call_args.args[0], ask._NoRedirect)
        request = opener.open.call_args.args[0]
        payload = json.loads(request.data)
        self.assertIn('page text', payload['messages'][-1]['content'])
        self.assertEqual('Bearer secret', request.get_header('Authorization'))
        self.assertEqual(ask.MAX_RESPONSE_BYTES + 1, opener.open.return_value.limit)
        self.assertIsNone(ask._NoRedirect().redirect_request(None, None, 302, '', {}, 'https://evil.example'))

    def test_page_is_opt_in_history_is_session_only_and_provider_change_resets(self):
        _, app, base = make()
        app.start()
        app.navigate(app.tabs[0].tab_id, 'https://example.com')
        with mock.patch.object(ask, 'request_reply', return_value='answer') as request:
            self.assertTrue(app.ask_question('https://example.com/chat', 'secret', 'model', 'Question', False)['ok'])
            self.assertEqual('', request.call_args.args[5])
            self.assertTrue(app.ask_question('https://example.com/chat', 'secret', 'model', 'Next', True)['ok'])
            self.assertEqual('Page content for a test.', request.call_args.args[5])
            self.assertEqual(2, len(request.call_args.args[4]))
            self.assertTrue(app.ask_question('https://example.com/chat', 'other', 'model', 'Other account', False)['ok'])
            self.assertEqual([], request.call_args.args[4])
            self.assertTrue(app.ask_question('https://example.org/chat', 'other', 'model', 'Elsewhere', False)['ok'])
            self.assertEqual([], request.call_args.args[4])
            self.assertTrue(app.reset_ask()['ok'])
            self.assertEqual([], app._ask_history)
        from pathlib import Path
        for file in Path(base).rglob('*'):
            if file.is_file() and file.suffix == '.json':
                self.assertNotIn('secret', file.read_text(encoding='utf-8'))
                self.assertNotIn('Question', file.read_text(encoding='utf-8'))
        app.shutdown()

    def test_including_nonexistent_page_refuses_before_provider_request(self):
        _, app, _ = make()
        app.start()
        with mock.patch.object(ask, 'request_reply') as request:
            self.assertFalse(app.ask_question('https://example.com/', 'key', 'm', 'Question', True)['ok'])
            request.assert_not_called()
        app.shutdown()
