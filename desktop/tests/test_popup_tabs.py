"""Webpage-created windows become validated tabs and inherit the opener's group."""
import unittest

from tests.test_browser import make


class PopupTabTest(unittest.TestCase):
    def test_page_link_inherits_group_but_explicit_new_tab_does_not(self):
        backend, app, _ = make()
        app.start()
        app.create_group('Work')
        group = app.groups[0].id
        app.assign_group(app.tabs[0].tab_id, group)
        source = app.tabs[0]
        self.assertTrue(backend.open_request_handler(source.handle, 'https://example.com/new').ok)
        self.assertEqual(group, app.tabs[-1].group_id)
        app.open_tab()
        self.assertIsNone(app.tabs[-1].group_id)
        app.shutdown()

    def test_untrusted_page_cannot_open_local_schemes_or_userinfo(self):
        backend, app, _ = make()
        app.start()
        for url in ('javascript:alert(1)', 'file:///secret', 'about:blank', 'https://user:pass@example.com',
                    'https://', 'https://example.com/\nheader'):
            with self.subTest(url=url):
                self.assertFalse(backend.open_request_handler(app.tabs[0].handle, url).ok)
        self.assertEqual(1, len(app.tabs))
        self.assertFalse(backend.open_request_handler(object(), 'https://example.com').ok)
        app.shutdown()

    def test_ghost_page_link_does_not_make_groups(self):
        backend, app, _ = make(ghost=True)
        app.start()
        self.assertTrue(backend.open_request_handler(app.tabs[0].handle, 'https://example.com').ok)
        self.assertIsNone(app.tabs[-1].group_id)
        app.shutdown()
