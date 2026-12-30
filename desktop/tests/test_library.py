"""Collections, page positions and outlines never cross a profile or expose a bridge."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import library, page_tools
from tests.test_browser import make


class LibraryTest(unittest.TestCase):
    def test_persistence_is_per_profile_and_actions_preserve_the_page(self):
        with tempfile.TemporaryDirectory() as root:
            first = library.Library(str(Path(root) / 'one'))
            second = library.Library(str(Path(root) / 'two'))
            first.create('Research')
            group = first.list()['collections'][0]
            first.add_page(group['id'], 'Example', 'https://example.com/a')
            first.add_anchor('Paragraph', 'https://example.com/a', 2, 300)
            reloaded = library.Library(str(Path(root) / 'one'))
            self.assertEqual('Example', reloaded.list()['collections'][0]['pages'][0]['title'])
            self.assertEqual(300, reloaded.list()['anchors'][0]['y'])
            self.assertEqual([], second.list()['collections'])
            page = reloaded.list()['collections'][0]['pages'][0]
            reloaded.remove_page(group['id'], page['id'])
            self.assertEqual([], reloaded.list()['collections'][0]['pages'])

    def test_private_library_is_memory_only_and_does_not_read_normal_library(self):
        with tempfile.TemporaryDirectory() as root:
            normal = library.Library(root)
            normal.create('Normal')
            before = Path(root, library.FILENAME).read_bytes()
            private = library.Library(root, private=True)
            self.assertEqual([], private.list()['collections'])
            private.create('Secret')
            private.add_anchor('Private', 'https://example.com', 0, 20)
            self.assertEqual(before, Path(root, library.FILENAME).read_bytes())
            self.assertEqual([], library.Library(root, private=True).list()['collections'])

    def test_failed_write_and_corrupt_file_never_overwrite_or_change_memory(self):
        with tempfile.TemporaryDirectory() as root:
            store = library.Library(root)
            with patch('phormi_desktop.library.os.replace', side_effect=OSError('no space')):
                with self.assertRaises(library.LibraryError): store.create('Lost')
            self.assertEqual([], store.list()['collections'])
            path = Path(root, library.FILENAME)
            path.write_text('{bad json', encoding='utf-8')
            broken = library.Library(root)
            self.assertFalse(broken.list()['ok'])
            with self.assertRaises(library.LibraryError): broken.create('Do not overwrite')
            self.assertEqual('{bad json', path.read_text(encoding='utf-8'))

    def test_rejects_unsafe_urls_invalid_positions_duplicates_and_limits(self):
        store = library.Library(None, private=True)
        store.create('Work')
        group = store.list()['collections'][0]['id']
        for url in ('javascript:alert(1)', 'file:///tmp/x', 'https://user:secret@example.com/',
                    'https://', 'https://example.com/\nheader'):
            with self.subTest(url=url), self.assertRaises(library.LibraryError):
                store.add_page(group, 'Page', url)
        for val in (float('nan'), float('inf'), -1, 10**500, True, '3'):
            with self.subTest(val=val), self.assertRaises(library.LibraryError):
                store.add_anchor('Place', 'https://example.com/', val, 0)
        store.add_page(group, 'Page', 'https://example.com/')
        with self.assertRaises(library.LibraryError): store.add_page(group, 'Again', 'https://example.com/')
        with self.assertRaises(library.LibraryError): store.create('work')

    def test_file_contents_are_validated_not_blindly_trusted(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, library.FILENAME)
            path.write_text(json.dumps({'version': 1, 'collections': [], 'anchors': [
                {'id': 'a' * 32, 'name': 'A', 'url': 'file:///secret', 'x': 0, 'y': 0}]}))
            store = library.Library(root)
            self.assertFalse(store.list()['ok'])
            with self.assertRaises(library.LibraryError): store.create('B')


class LibraryBrowserTest(unittest.TestCase):
    def test_collection_controls_and_saved_positions(self):
        backend, app, _ = make(urls=['https://example.com/article'])
        self.assertTrue(app.start().ok)
        self.assertTrue(app.collection_create('Research')['ok'])
        group = app.state()['library']['collections'][0]['id']
        self.assertTrue(app.collection_add_page(group)['ok'])
        saved_page = app.state()['library']['collections'][0]['pages'][0]['id']
        backend.page_position_result = {'url': 'https://example.com/article', 'x': 12, 'y': 350}
        self.assertTrue(app.save_position('Interesting')['ok'])
        anchor = app.state()['library']['anchors'][0]['id']
        self.assertTrue(app.jump_position(anchor)['ok'])
        self.assertEqual(('scroll_position', 'https://example.com/article', 12, 350), backend.page_tools[-1][1:])
        backend.page_position_result['url'] = 'https://changed.example/'
        self.assertFalse(app.save_position('Wrong page')['ok'])
        self.assertTrue(app.collection_open_page(group, saved_page)['ok'])
        self.assertEqual('https://example.com/article', app.tabs[-1].url)
        self.assertTrue(app.collection_remove_page(group, saved_page)['ok'])
        self.assertFalse(app.collection_open_page(group, saved_page)['ok'])
        app.shutdown()

    def test_outline_is_bounded_and_stale_actions_are_refused(self):
        backend, app, _ = make(urls=['https://example.com/'])
        app.start()
        backend.page_outline_result = {'url': 'https://example.com/', 'headings': [
            {'index': 0, 'level': 1, 'title': '<img src=x>'},
            {'index': -1, 'level': 1, 'title': 'Bad'},
            {'index': 2, 'level': 8, 'title': 'Bad level'}]}
        outline = app.page_outline()
        self.assertEqual([{'index': 0, 'level': 1, 'title': '<img src=x>'}], outline['headings'])
        self.assertTrue(app.jump_heading(outline['url'], 0)['ok'])
        self.assertFalse(app.jump_heading('https://other.example/', 0)['ok'])
        self.assertFalse(app.jump_heading(outline['url'], True)['ok'])
        backend.page_scroll_result = False
        self.assertFalse(app.jump_heading(outline['url'], 0)['ok'])
        backend.page_outline_result['url'] = 'https://changed.example/'
        self.assertFalse(app.page_outline()['ok'])
        app.shutdown()

    def test_javascript_arguments_are_encoded_and_operations_are_fixed(self):
        script = page_tools.scroll_position('https://example.com/";alert(1)//', 1, 2)
        self.assertIn('\\";alert(1)//', script)
        self.assertIn('location.href !==', script)
        self.assertIn('scrollTo(1,2)', script)
        self.assertIn('querySelectorAll', page_tools.scroll_heading('https://example.com', 0))


class DesktopPageActionsTest(unittest.TestCase):
    def test_print_and_copy_only_use_active_web_page(self):
        backend, app, _ = make()
        app.start()
        self.assertFalse(app.print_page()['ok'])
        self.assertFalse(app.copy_page_link()['ok'])
        self.assertTrue(app.open_tab('https://example.com/?q=1').ok)
        self.assertTrue(app.print_page()['ok'])
        self.assertEqual(('print', 'https://example.com/?q=1', 0, 0), backend.page_tools[-1][1:])
        self.assertTrue(app.copy_page_link()['ok'])
        self.assertEqual('https://example.com/?q=1', backend.copied_text)
        backend.page_scroll_result = False
        self.assertFalse(app.print_page()['ok'])
        app.shutdown()

    def test_print_script_checks_the_exact_address(self):
        script = page_tools.print_page('https://example.com/";alert(1)//')
        self.assertIn('location.href !==', script)
        self.assertIn('\\";alert(1)//', script)
        self.assertIn('window.print()', script)
