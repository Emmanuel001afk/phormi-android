"""Downloaded-file previews are bounded, inert and never extract archive paths."""
import base64
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import file_preview
from tests.test_browser import make


class FilePreviewTest(unittest.TestCase):
    def test_text_is_inert_bounded_and_malformed_utf8_is_replaced(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'page.html')
            path.write_bytes(b'<script>alert(1)</script>\xff' + b'x' * file_preview.MAX_TEXT_BYTES)
            result = file_preview.preview(str(path))
            self.assertTrue(result['ok'])
            self.assertEqual('text', result['kind'])
            self.assertIn('<script>', result['text'])
            self.assertIn('\ufffd', result['text'])
            self.assertTrue(result['truncated'])
            self.assertLessEqual(len(result['text']), file_preview.MAX_TEXT_BYTES)

    def test_zip_listing_and_reading_never_extracts_or_interprets_names(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'archive.zip')
            entry = '../' + Path(root).name + '-outside.txt'
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr(entry, '<img src=x onerror=alert(1)>')
                archive.writestr('photo.png', b'not an image')
                archive.writestr('folder/', b'')
                archive.writestr('unsafe.svg', '<svg onload=alert(1)>')
            listing = file_preview.preview(str(path))
            self.assertEqual('zip', listing['kind'])
            self.assertEqual(entry, listing['entries'][0]['name'])
            self.assertFalse(Path(root).parent.joinpath(Path(root).name + '-outside.txt').exists())
            result = file_preview.archive_entry(str(path), 0, entry)
            self.assertTrue(result['ok'])
            self.assertEqual('<img src=x onerror=alert(1)>', result['text'])
            self.assertFalse(file_preview.archive_entry(str(path), 0, 'changed.txt')['ok'])
            media = file_preview.archive_entry(str(path), 1, 'photo.png')
            self.assertEqual('image', media['kind'])
            self.assertTrue(media['data'].startswith('data:image/png;base64,'))
            self.assertFalse(file_preview.archive_entry(str(path), 2, 'folder/')['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), 3, 'unsafe.svg')['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), True, entry)['ok'])
            self.assertFalse(Path(root).parent.joinpath(Path(root).name + '-outside.txt').exists())

    def test_high_compression_and_large_entries_are_refused(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'archive.zip')
            with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr('bomb.txt', '0' * 100000)
                archive.writestr('large.txt', 'a' * (file_preview.MAX_TEXT_BYTES + 1))
                archive.writestr('bomb.png', b'0' * 100000)
            self.assertFalse(file_preview.archive_entry(str(path), 0, 'bomb.txt')['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), 1, 'large.txt')['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), 2, 'bomb.png')['ok'])
            with patch('phormi_desktop.file_preview.MAX_IMAGE_BYTES', 4):
                self.assertFalse(file_preview.archive_entry(str(path), 2, 'bomb.png')['ok'])

    def test_zip_media_is_bounded_preserved_and_never_extracted(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'archive.zip')
            sound_entry = '../' + Path(root).name + '-sound.m4a'
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr(sound_entry, b'fake audio bytes')
                archive.writestr('movie.webm', b'fake video bytes')
                archive.writestr('script.svg', '<svg onload="alert(1)"/>')
            listing = file_preview.preview(str(path))
            self.assertEqual([True, True, False], [entry['previewable'] for entry in listing['entries']])
            audio = file_preview.archive_entry(str(path), 0, sound_entry)
            self.assertEqual('audio', audio['kind'])
            prefix, data = audio['data'].split(',', 1)
            self.assertEqual('data:audio/mp4;base64', prefix)
            self.assertEqual(b'fake audio bytes', base64.b64decode(data))
            video = file_preview.archive_entry(str(path), 1, 'movie.webm')
            self.assertEqual('video', video['kind'])
            self.assertEqual(b'fake video bytes', base64.b64decode(video['data'].split(',', 1)[1]))
            with patch('phormi_desktop.file_preview.MAX_MEDIA_BYTES', 2):
                self.assertFalse(file_preview.archive_entry(str(path), 0, sound_entry)['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), 2, 'script.svg')['ok'])
            self.assertFalse(Path(root).parent.joinpath(Path(root).name + '-sound.m4a').exists())

    def test_supported_media_has_bounded_safe_data_url_and_svg_is_refused(self):
        with tempfile.TemporaryDirectory() as root:
            image = Path(root, 'image.png')
            image.write_bytes(b'not-real-image')
            result = file_preview.preview(str(image))
            self.assertEqual('image', result['kind'])
            self.assertTrue(result['data'].startswith('data:image/png;base64,'))
            svg = Path(root, 'unsafe.svg')
            svg.write_text('<svg onload="alert(1)"></svg>', encoding='utf-8')
            self.assertFalse(file_preview.preview(str(svg))['ok'])
            with patch('phormi_desktop.file_preview.MAX_IMAGE_BYTES', 4):
                self.assertFalse(file_preview.preview(str(image))['ok'])

    def test_corrupt_missing_and_unsupported_files_fail_cleanly(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'bad.zip')
            path.write_text('not a zip')
            self.assertFalse(file_preview.preview(str(path))['ok'])
            self.assertFalse(file_preview.archive_entry(str(path), 0, 'x.txt')['ok'])
            self.assertFalse(file_preview.preview(str(Path(root, 'missing.txt')))['ok'])
            path = Path(root, 'file.pdf')
            path.write_bytes(b'%PDF')
            self.assertFalse(file_preview.preview(str(path))['ok'])

    def test_browser_only_previews_completed_record_ids(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, 'hello.txt')
            path.write_text('hello', encoding='utf-8')
            _, app, _ = make()
            app.start()
            item_id = app.downloads.begin(str(path), 'https://example.com/file')
            self.assertFalse(app.preview_download(item_id)['ok'])
            app.downloads.update(item_id, 5, 5, 'completed')
            self.assertEqual('hello', app.preview_download(item_id)['text'])
            self.assertFalse(app.preview_download(str(path))['ok'])
            self.assertFalse(app.preview_archive_entry(item_id, 0, 'hello.txt')['ok'])
            app.shutdown()
