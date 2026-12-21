"""Account hub shortcuts are explicit, per-environment and contain no credentials."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import accounts
from tests.test_browser import make


class AccountStoreTest(unittest.TestCase):
    def test_recents_are_per_profile_only_and_store_no_credentials(self):
        with tempfile.TemporaryDirectory() as root:
            one, two = Path(root, 'one'), Path(root, 'two')
            store = accounts.Accounts(str(one))
            self.assertTrue(store.touch('google'))
            self.assertTrue(store.touch('github'))
            self.assertTrue(store.touch('google'))
            self.assertEqual(['google', 'github'], [r['id'] for r in store.list()])
            self.assertEqual([], accounts.Accounts(str(two)).list())
            saved = Path(one, accounts.FILENAME).read_text(encoding='utf-8')
            self.assertNotIn('password', saved.lower())
            self.assertNotIn('cookie', saved.lower())
            self.assertEqual(['google', 'github'], [r['id'] for r in accounts.Accounts(str(one)).list()])
            self.assertTrue(store.forget('google'))
            self.assertFalse(store.forget('google'))

    def test_private_store_never_reads_or_writes_normal_recents(self):
        with tempfile.TemporaryDirectory() as root:
            normal = accounts.Accounts(root)
            normal.touch('google')
            before = Path(root, accounts.FILENAME).read_bytes()
            ghost = accounts.Accounts(root, private=True)
            self.assertEqual([], ghost.list())
            self.assertTrue(ghost.touch('github'))
            self.assertEqual(before, Path(root, accounts.FILENAME).read_bytes())
            self.assertEqual([], accounts.Accounts(root, private=True).list())

    def test_failure_does_not_change_memory_or_replace_corrupt_file(self):
        with tempfile.TemporaryDirectory() as root:
            store = accounts.Accounts(root)
            with patch('phormi_desktop.accounts.os.replace', side_effect=OSError('no space')):
                self.assertFalse(store.touch('google'))
            self.assertEqual([], store.list())
            path = Path(root, accounts.FILENAME)
            path.write_text('{broken', encoding='utf-8')
            self.assertFalse(accounts.Accounts(root).touch('google'))
            self.assertEqual('{broken', path.read_text(encoding='utf-8'))

    def test_provider_ids_cannot_inject_addresses(self):
        self.assertIsNone(accounts.provider('https://attacker.example/'))
        self.assertIsNone(accounts.provider([]))
        for provider in accounts.PROVIDERS:
            self.assertTrue(provider['login'].startswith('https://'))
            self.assertTrue(provider['switch'].startswith('https://'))


class AccountBrowserTest(unittest.TestCase):
    def test_open_switch_forget_and_external_are_explicit(self):
        backend, app, _ = make()
        app.start()
        app.settings.new_tabs = 'Work'
        self.assertFalse(app.open_account('https://attacker.example', False, False)['ok'])
        self.assertFalse(app.open_account('google', 1, False)['ok'])
        self.assertTrue(app.open_account('google', False, False)['ok'])
        self.assertEqual('https://accounts.google.com/', app.active_tab().url)
        self.assertEqual([], backend.spawned)
        self.assertEqual(['google'], [r['id'] for r in app.state()['recentAccounts']])
        self.assertTrue(app.open_account('google', True, False)['ok'])
        self.assertEqual('https://accounts.google.com/AccountChooser', app.active_tab().url)
        self.assertTrue(app.open_account('github', False, True)['ok'])
        self.assertEqual(['https://github.com/login'], backend.external_urls)
        self.assertEqual(['google'], [r['id'] for r in app.state()['recentAccounts']])
        self.assertTrue(app.forget_account('google')['ok'])
        self.assertEqual([], app.state()['recentAccounts'])
        app.shutdown()

    def test_private_opening_leaves_no_account_record(self):
        _, app, _ = make(ghost=True)
        app.start()
        self.assertTrue(app.open_account('microsoft', False, False)['ok'])
        self.assertEqual(['microsoft'], [r['id'] for r in app.state()['recentAccounts']])
        self.assertFalse(Path(app.profile_folder, accounts.FILENAME).exists())
        app.shutdown()
