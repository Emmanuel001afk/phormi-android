"""Bounded previews of user-selected downloaded files; never execute or extract them.

Text/code is shown as inert text. ZIP inspection reads metadata and optionally a small
text or media member without extracting paths to disk. Images and small media files use data
URLs inside the trusted UI; unsupported or large media can still be opened externally.
"""
from __future__ import annotations

import base64
import os
import zipfile
import zlib
from pathlib import Path

MAX_TEXT_BYTES = 256_000
MAX_IMAGE_BYTES = 4_000_000
MAX_MEDIA_BYTES = 8_000_000
MAX_ZIP_BYTES = 50_000_000
MAX_ZIP_ENTRIES = 5000
DISPLAY_ZIP_ENTRIES = 300
MAX_RATIO = 200
TEXT_EXTENSIONS = frozenset({'.txt', '.md', '.csv', '.json', '.log', '.xml', '.html', '.htm',
                             '.css', '.js', '.ts', '.jsx', '.tsx', '.py', '.kt', '.java', '.c',
                             '.cpp', '.h', '.cs', '.go', '.rs', '.sql', '.yml', '.yaml', '.ini'})
MEDIA = {'.png': ('image', 'image/png'), '.jpg': ('image', 'image/jpeg'),
         '.jpeg': ('image', 'image/jpeg'), '.gif': ('image', 'image/gif'),
         '.webp': ('image', 'image/webp'), '.bmp': ('image', 'image/bmp'),
         '.mp3': ('audio', 'audio/mpeg'), '.wav': ('audio', 'audio/wav'),
         '.ogg': ('audio', 'audio/ogg'), '.m4a': ('audio', 'audio/mp4'),
         '.flac': ('audio', 'audio/flac'), '.mp4': ('video', 'video/mp4'),
         '.webm': ('video', 'video/webm')}


class PreviewError(ValueError):
    pass


def _file(path: str) -> Path:
    if not isinstance(path, str) or not path or not os.path.isfile(path):
        raise PreviewError('The downloaded file is no longer available.')
    return Path(path)


def _display_name(value: str) -> str:
    return ''.join(c for c in value[:1000] if ord(c) >= 32 and not 0xD800 <= ord(c) <= 0xDFFF)


def _decode(raw: bytes) -> str:
    return raw.decode('utf-8-sig', errors='replace')


def _archive(path: Path) -> tuple[zipfile.ZipFile, list[zipfile.ZipInfo]]:
    if path.stat().st_size > MAX_ZIP_BYTES:
        raise PreviewError('This archive is too large for the built-in preview. Open it with another app.')
    archive = zipfile.ZipFile(path, 'r')
    try:
        items = archive.infolist()
        if len(items) > MAX_ZIP_ENTRIES:
            raise PreviewError('This archive contains too many entries for preview.')
        return archive, items
    except BaseException:
        archive.close()
        raise


def preview(path: str) -> dict:
    try:
        file = _file(path)
        ext = file.suffix.lower()
        if ext in TEXT_EXTENSIONS:
            with file.open('rb') as stream:
                data = stream.read(MAX_TEXT_BYTES + 1)
            truncated = len(data) > MAX_TEXT_BYTES
            return {'ok': True, 'kind': 'text', 'name': _display_name(file.name),
                    'text': _decode(data[:MAX_TEXT_BYTES]), 'truncated': truncated,
                    'message': 'Showing the first 256 KB.' if truncated else 'Text preview.'}
        if ext == '.zip':
            archive, items = _archive(file)
            try:
                entries = [{'index': i, 'name': _display_name(info.filename),
                            'size': info.file_size, 'directory': info.is_dir(),
                            'text': Path(info.filename).suffix.lower() in TEXT_EXTENSIONS and not info.is_dir(),
                            'previewable': (Path(info.filename).suffix.lower() in TEXT_EXTENSIONS or
                                            Path(info.filename).suffix.lower() in MEDIA) and not info.is_dir()}
                           for i, info in enumerate(items[:DISPLAY_ZIP_ENTRIES])]
                return {'ok': True, 'kind': 'zip', 'name': _display_name(file.name), 'entries': entries,
                        'message': f'Showing {len(entries)} of {len(items)} archive entries. Nothing was extracted.'}
            finally:
                archive.close()
        if ext in MEDIA:
            kind, mime = MEDIA[ext]
            limit = MAX_IMAGE_BYTES if kind == 'image' else MAX_MEDIA_BYTES
            if file.stat().st_size > limit:
                raise PreviewError('This media file is too large for the built-in preview. Open it with another app.')
            with file.open('rb') as stream:
                data = stream.read(limit + 1)
            if len(data) > limit:
                raise PreviewError('This media file is too large for the built-in preview. Open it with another app.')
            return {'ok': True, 'kind': kind, 'name': _display_name(file.name),
                    'data': 'data:' + mime + ';base64,' + base64.b64encode(data).decode('ascii'),
                    'message': 'Preview uses the installed WebView2 media codecs.'}
        raise PreviewError('There is no built-in preview for this file type. Open it with another app.')
    except PreviewError as error:
        return {'ok': False, 'message': str(error)}
    except (OSError, ValueError, EOFError, UnicodeError, OverflowError, RuntimeError, zlib.error,
            zipfile.BadZipFile, zipfile.LargeZipFile, NotImplementedError):
        return {'ok': False, 'message': 'This file could not be read or is not a valid supported archive.'}


def archive_entry(path: str, index: int, name: str) -> dict:
    if type(index) is not int or not 0 <= index < DISPLAY_ZIP_ENTRIES or not isinstance(name, str):
        return {'ok': False, 'message': 'Choose an entry from the displayed archive.'}
    try:
        file = _file(path)
        if file.suffix.lower() != '.zip':
            raise PreviewError('This file is not a ZIP archive.')
        archive, items = _archive(file)
        try:
            if index >= len(items):
                raise PreviewError('The archive changed. Refresh its preview.')
            info = items[index]
            if _display_name(info.filename) != name:
                raise PreviewError('The archive changed. Refresh its preview.')
            ext = Path(info.filename).suffix.lower()
            if info.is_dir() or (ext not in TEXT_EXTENSIONS and ext not in MEDIA):
                raise PreviewError('This archive entry type is not supported for preview.')
            if info.flag_bits & 1:
                raise PreviewError('Encrypted ZIP entries cannot be previewed.')
            is_text = ext in TEXT_EXTENSIONS
            kind, mime = ('text', '') if is_text else MEDIA[ext]
            limit = MAX_TEXT_BYTES if is_text else (MAX_IMAGE_BYTES if kind == 'image' else MAX_MEDIA_BYTES)
            if info.file_size > limit or info.file_size > max(info.compress_size, 1) * MAX_RATIO:
                raise PreviewError('This archive entry is too large or highly compressed to preview safely.')
            with archive.open(info, 'r') as stream:
                data = stream.read(limit + 1)
            if len(data) > limit:
                raise PreviewError('This archive entry is too large to preview safely.')
            result = {'ok': True, 'kind': kind, 'name': _display_name(info.filename),
                      'message': 'Preview only; no files were extracted.'}
            if is_text:
                result.update(text=_decode(data), truncated=False)
            else:
                result['data'] = 'data:' + mime + ';base64,' + base64.b64encode(data).decode('ascii')
                result['message'] += ' Media playback depends on WebView2 codecs.'
            return result
        finally:
            archive.close()
    except PreviewError as error:
        return {'ok': False, 'message': str(error)}
    except (OSError, ValueError, EOFError, UnicodeError, OverflowError, RuntimeError, zlib.error,
            zipfile.BadZipFile, zipfile.LargeZipFile, NotImplementedError):
        return {'ok': False, 'message': 'This archive entry could not be read.'}
