"""Download records preserve user-chosen files, track state and respect Ghost privacy."""
import json
import unittest
from pathlib import Path

from phormi_desktop import downloads
from tests.test_browser import make, scratch


class DownloadTest(unittest.TestCase):
    def test_record_progress_completion_restore_and_remove_only_list(self):
        base = scratch('phormi-downloads-')
        file = Path(base) / 'download.txt'
        file.write_text('data')
        records = downloads.Downloads(base)
        item = records.begin(str(file), 'https://example.com/file', 4)
        records.update(item, 2, 4, 'in_progress')
        self.assertFalse(records.remove(item))
        records.update(item, 4, 4, 'completed')
        restored = downloads.Downloads(base)
        self.assertEqual(('completed', 4, 4), tuple(restored.get(item)[k] for k in ('state', 'received', 'total')))
        self.assertTrue(restored.remove(item))
        self.assertTrue(file.exists())
        self.assertEqual([], downloads.Downloads(base).list())

    def test_live_download_from_previous_run_is_interrupted(self):
        base = scratch('phormi-downloads-')
        records = downloads.Downloads(base)
        item = records.begin(str(Path(base) / 'test'), 'https://example.com')
        self.assertEqual('interrupted', downloads.Downloads(base).get(item)['state'])

    def test_private_records_are_never_written_and_do_not_delete_files(self):
        base = scratch('phormi-downloads-')
        file = Path(base) / 'download.txt'
        file.write_text('data')
        records = downloads.Downloads(base, private=True)
        item = records.begin(str(file), 'https://private.example')
        records.update(item, 4, 4, 'completed')
        self.assertFalse((Path(base) / 'phormi-downloads.json').exists())
        self.assertTrue(records.remove(item))
        self.assertTrue(file.exists())

    def test_browser_actions_refuse_active_open_and_remove_and_delegate_cancel(self):
        backend, app, _ = make()
        app.start()
        item = app.downloads.begin('/tmp/file.txt', 'https://example.com', 9)
        self.assertFalse(app.download_action(item, 'open')['ok'])
        self.assertFalse(app.download_action(item, 'remove')['ok'])
        self.assertTrue(app.download_action(item, 'pause')['ok'])
        self.assertEqual('paused', app.download_state()[0]['state'])
        self.assertFalse(app.download_action(item, 'remove')['ok'])
        self.assertTrue(app.download_action(item, 'resume')['ok'])
        self.assertTrue(app.download_action(item, 'cancel')['ok'])
        self.assertEqual('interrupted', app.download_state()[0]['state'])
        self.assertTrue(app.download_action(item, 'folder')['ok'])
        self.assertEqual([('/tmp/file.txt', True)], backend.opened_downloads)
        self.assertTrue(app.download_action(item, 'remove')['ok'])
        self.assertFalse(app.download_action(item, 'open')['ok'])
        app.shutdown()

    def test_corrupt_data_does_not_prevent_startup(self):
        base = scratch('phormi-downloads-')
        (Path(base) / 'phormi-downloads.json').write_text(json.dumps([{}, None, {'id': 4}]))
        self.assertEqual([], downloads.Downloads(base).list())
