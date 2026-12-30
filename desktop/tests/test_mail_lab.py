"""Public mailbox operations are consent-driven, bounded and session-only."""
import io
import json
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

from phormi_desktop import mail_lab
from tests.test_browser import make


class FakeMail:
    def __init__(self):
        self.calls = []
        self.deleted = False
        self.fail = None
    def __call__(self, provider, method, path, data=None, token=''):
        self.calls.append((provider, method, path, data, token))
        if self.fail == path:
            raise mail_lab.MailError('Provider failed.')
        if path == '/domains':
            return {'hydra:member': [{'domain': 'private.example', 'isPrivate': True},
                                     {'domain': 'retired.example', 'isActive': False},
                                     {'domain': 'mail.example', 'isActive': True, 'isPrivate': False}]}
        if path == '/accounts' and method == 'POST':
            return {'id': 'abc123', 'address': data['address']}
        if path == '/token':
            return {'token': 'private-token'}
        if path == '/messages':
            return {'hydra:member': [{'id': f'msg{i}'} for i in range(10)]}
        if path.startswith('/messages/'):
            return {'id': path.rsplit('/', 1)[-1], 'from': {'address': 'sender@example.com'},
                    'subject': '<img src=x onerror=alert(1)>', 'text': 'Body ' + 'x' * 21000}
        if path == '/accounts/abc123' and method == 'DELETE':
            self.deleted = True
            return {}
        raise AssertionError((provider, method, path))


class MailLabTest(unittest.TestCase):
    def test_create_refresh_delete_without_exposing_credentials(self):
        service = FakeMail()
        lab = mail_lab.MailLab()
        with patch('phormi_desktop.mail_lab.request', side_effect=service):
            created = lab.create('mailtm')
            self.assertTrue(created['ok'], created['message'])
            self.assertTrue(created['address'].endswith('@mail.example'))
            self.assertNotIn('token', str(created).lower())
            self.assertNotIn('password', str(created).lower())
            self.assertNotIn('private-token', str(lab.state()))
            self.assertFalse(lab.create('mailgw')['ok'])
            result = lab.refresh()
            self.assertTrue(result['ok'])
            self.assertEqual(5, len(result['messages']))
            self.assertEqual('<img src=x onerror=alert(1)>', result['messages'][0]['subject'])
            self.assertEqual(20000, len(result['messages'][0]['text']))
            self.assertTrue(lab.delete()['ok'])
            self.assertTrue(service.deleted)
            self.assertFalse(lab.state()['active'])
        self.assertEqual(5, sum(call[2].startswith('/messages/') for call in service.calls))
        self.assertTrue(all(call[0] == 'mailtm' for call in service.calls))

    def test_failed_delete_retains_session_and_forget_does_not_delete_remotely(self):
        service = FakeMail()
        lab = mail_lab.MailLab()
        with patch('phormi_desktop.mail_lab.request', side_effect=service):
            self.assertTrue(lab.create('mailgw')['ok'])
            service.fail = '/accounts/abc123'
            self.assertFalse(lab.delete()['ok'])
            self.assertTrue(lab.state()['active'])
            result = lab.forget()
            self.assertIn('not deleted', result['message'])
            self.assertFalse(lab.state()['active'])
            self.assertFalse(service.deleted)

    def test_uncertain_create_and_malformed_responses_are_honest(self):
        service = FakeMail()
        lab = mail_lab.MailLab()
        service.fail = '/token'
        with patch('phormi_desktop.mail_lab.request', side_effect=service):
            result = lab.create('mailtm')
            self.assertFalse(result['ok'])
            self.assertIn('may exist', result['message'])
            self.assertFalse(lab.state()['active'])
        def malformed(provider, method, path, data=None, token=''):
            if path == '/domains': return {'hydra:member': [{'domain': 'mail.example'}]}
            return {'id': 'abc', 'address': 4}
        with patch('phormi_desktop.mail_lab.request', side_effect=malformed):
            result = lab.create('mailtm')
            self.assertFalse(result['ok'])
            self.assertIn('may exist', result['message'])
        self.assertFalse(lab.create([])['ok'])

    def test_rejects_bad_domains_ids_and_overlapping_operations(self):
        lab = mail_lab.MailLab()
        with patch('phormi_desktop.mail_lab.request', return_value={'hydra:member': [
                {'domain': 'evil.example/path'}, {'domain': 'private.example', 'isPrivate': True}]}):
            self.assertFalse(lab.create('mailtm')['ok'])
        self.assertTrue(lab._lock.acquire(False))
        try:
            self.assertFalse(lab.create('mailtm')['ok'])
            self.assertFalse(lab.refresh()['ok'])
            self.assertFalse(lab.delete()['ok'])
            self.assertFalse(lab.forget()['ok'])
        finally:
            lab._lock.release()
        with self.assertRaises(mail_lab.MailError): mail_lab.request('mailtm', 'GET', '/messages/../../secret')
        with self.assertRaises(mail_lab.MailError): mail_lab.request('bad', 'GET', '/domains')
        self.assertIsNone(mail_lab._NoRedirect().redirect_request(None, None, 302, '', {}, 'https://elsewhere.example/'))

    def test_fixed_https_origin_response_limit_and_no_credentials_in_url(self):
        seen = []
        class Response:
            def __init__(self, data): self.data = data
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def read(self, maximum): return self.data[:maximum]
        class Opener:
            def open(self, req, timeout):
                seen.append((req, timeout))
                return Response(b'{"ok":true}')
        with patch('phormi_desktop.mail_lab.build_opener', return_value=Opener()):
            self.assertEqual({'ok': True}, mail_lab.request('mailtm', 'GET', '/messages', token='secret-token'))
        req, timeout = seen[0]
        self.assertEqual('https://api.mail.tm/messages', req.full_url)
        self.assertNotIn('secret-token', req.full_url)
        self.assertEqual('Bearer secret-token', req.get_header('Authorization'))
        self.assertEqual(15, timeout)
        class TooLarge:
            def open(self, req, timeout): return Response(b'x' * (mail_lab.MAX_RESPONSE + 1))
        with patch('phormi_desktop.mail_lab.build_opener', return_value=TooLarge()):
            with self.assertRaises(mail_lab.MailError): mail_lab.request('mailgw', 'GET', '/domains')

    def test_browser_state_and_clipboard_do_not_expose_mailbox_token(self):
        backend, app, _ = make(ghost=True)
        app.start()
        service = FakeMail()
        with patch('phormi_desktop.mail_lab.request', side_effect=service):
            self.assertTrue(app.mailbox_create('mailtm')['ok'])
            state = app.state()['mailbox']
            self.assertNotIn('token', state)
            self.assertNotIn('private-token', json.dumps(state))
            self.assertTrue(app.copy_mailbox_address()['ok'])
            self.assertEqual(state['address'], backend.copied_text)
            self.assertTrue(app.mailbox_forget()['ok'])
            self.assertFalse(app.copy_mailbox_address()['ok'])
        app.shutdown()
