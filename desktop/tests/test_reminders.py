"""Reminder scheduling is local, bounded, non-automatic and Ghost-safe."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import reminders
from tests.test_browser import make

NOW = 2_000_000_000


class ReminderTest(unittest.TestCase):
    @patch('phormi_desktop.reminders.time.time', return_value=NOW)
    def test_per_profile_persistence_sorting_and_removal(self, clock):
        with tempfile.TemporaryDirectory() as root:
            a, b = Path(root, 'a'), Path(root, 'b')
            store = reminders.Reminders(str(a))
            store.create('Later', NOW + 900)
            store.create('<img src=x onerror=alert(1)>', NOW + 60)
            loaded = reminders.Reminders(str(a))
            entries = loaded.list()['items']
            self.assertEqual(['<img src=x onerror=alert(1)>', 'Later'], [e['text'] for e in entries])
            self.assertEqual([], reminders.Reminders(str(b)).list()['items'])
            loaded.remove(entries[0]['id'])
            self.assertEqual(['Later'], [e['text'] for e in reminders.Reminders(str(a)).list()['items']])

    @patch('phormi_desktop.reminders.time.time', return_value=NOW)
    def test_private_is_isolated_and_memory_only(self, clock):
        with tempfile.TemporaryDirectory() as root:
            normal = reminders.Reminders(root)
            normal.create('Normal', NOW + 1)
            path = Path(root, reminders.FILENAME)
            before = path.read_bytes()
            ghost = reminders.Reminders(root, private=True)
            self.assertEqual([], ghost.list()['items'])
            ghost.create('Private', NOW + 2)
            self.assertEqual(before, path.read_bytes())
            self.assertEqual([], reminders.Reminders(root, private=True).list()['items'])

    @patch('phormi_desktop.reminders.time.time', return_value=NOW)
    def test_rejects_invalid_inputs_and_bounds(self, clock):
        store = reminders.Reminders(None, private=True)
        for text in ('', 'x' * 2001, 'bad\x00', 'bad\ud800', None):
            with self.subTest(text=repr(text)), self.assertRaises(reminders.ReminderError):
                store.create(text, NOW + 20)
        for date in (NOW, NOW - 1, NOW + reminders.MAX_AHEAD + 1, True, float('nan'), float('inf'), 10**500, 'tomorrow'):
            with self.subTest(date=date), self.assertRaises(reminders.ReminderError):
                store.create('Test', date)
        for _ in range(reminders.MAX_ENTRIES):
            store.create('Test', NOW + 100)
        with self.assertRaises(reminders.ReminderError): store.create('Extra', NOW + 100)
        for item_id in ('', 'a' * 31, '../foo', None, 'z' * 32, 'a' * 32):
            with self.assertRaises(reminders.ReminderError): store.remove(item_id)

    @patch('phormi_desktop.reminders.time.time', return_value=NOW)
    def test_broken_data_and_failed_write_do_not_destroy_existing_data(self, clock):
        with tempfile.TemporaryDirectory() as root:
            store = reminders.Reminders(root)
            store.create('Keep', NOW + 100)
            path = Path(root, reminders.FILENAME)
            before = path.read_bytes()
            with patch('phormi_desktop.reminders.os.replace', side_effect=OSError('disk full')):
                with self.assertRaises(reminders.ReminderError): store.create('Lost', NOW + 100)
            self.assertEqual(before, path.read_bytes())
            self.assertEqual(['Keep'], [item['text'] for item in store.list()['items']])
            path.write_text('{broken', encoding='utf-8')
            broken = reminders.Reminders(root)
            self.assertFalse(broken.list()['ok'])
            with self.assertRaises(reminders.ReminderError): broken.create('No overwrite', NOW + 100)
            self.assertEqual('{broken', path.read_text(encoding='utf-8'))
            path.write_text(json.dumps({'version': 1, 'items': [{'id': 'a' * 32, 'text': 'X', 'due': 'wrong'}]}))
            self.assertFalse(reminders.Reminders(root).list()['ok'])

    @patch('phormi_desktop.reminders.time.time', return_value=NOW)
    def test_browser_bridge_is_explicit_and_never_runs_a_task(self, clock):
        backend, app, _ = make()
        app.start()
        bridge = backend.chrome_window().js_api
        before = len(app.tabs)
        self.assertTrue(bridge.reminder_create('Do not execute this', NOW + 30)['ok'])
        self.assertEqual(before, len(app.tabs))
        item = bridge.state()['reminders']['items'][0]
        self.assertTrue(bridge.reminder_remove(item['id'])['ok'])
        self.assertFalse(bridge.reminder_remove(item['id'])['ok'])
        self.assertTrue(all(page.js_api is None for page in backend.page_windows()))
        app.shutdown()
