"""Reader view only acts on an existing web page and reports unsupported results."""
import unittest
from unittest import mock

from tests.test_browser import make


class ReaderTest(unittest.TestCase):
    def test_reader_refuses_start_page_and_opens_web_page(self):
        backend, app, _ = make()
        app.start()
        self.assertFalse(app.toggle_reader()['ok'])
        app.navigate(app.tabs[0].tab_id, 'https://example.com')
        self.assertTrue(app.toggle_reader()['ok'])
        self.assertIn('reader', app.tabs[0].handle.states)
        with mock.patch.object(backend, 'toggle_reader', return_value='empty'):
            self.assertFalse(app.toggle_reader()['ok'])
        with mock.patch.object(backend, 'toggle_reader', return_value=None):
            self.assertFalse(app.toggle_reader()['ok'])
        app.shutdown()
