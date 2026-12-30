"""Portable Phormi Capsule snapshots, compatible with the Android version-1 format.

A capsule contains only addresses, page titles, an active index and a user-supplied note.
It never contains cookies, credentials, page bodies or browser profile databases. Address
queries and the note can still contain sensitive information: exporting is user initiated.
"""
from __future__ import annotations

import json
import time
from urllib.parse import urlsplit

MAX_BYTES = 256_000
MAX_TABS = 50
MAX_URL = 4096
MAX_TITLE = 300
MAX_NOTE = 1000


class CapsuleError(ValueError):
    pass


def _valid_unicode(value: str) -> bool:
    return not any(0xD800 <= ord(char) <= 0xDFFF for char in value)


def _safe_url(value: object) -> str:
    if (not isinstance(value, str) or len(value) > MAX_URL or value != value.strip()
            or any(ord(c) < 32 or ord(c) == 127 for c in value) or not _valid_unicode(value)):
        raise CapsuleError('The capsule contains an invalid web address.')
    try:
        parts = urlsplit(value)
        if (parts.scheme.lower() not in ('http', 'https') or not parts.hostname
                or parts.username is not None or parts.password is not None):
            raise CapsuleError('Capsules can contain only web addresses without embedded credentials.')
        _ = parts.port
    except ValueError as error:
        raise CapsuleError('The capsule contains an invalid web address.') from error
    return value


def parse(raw: str) -> dict:
    if not isinstance(raw, str) or len(raw.encode('utf-8', errors='replace')) > MAX_BYTES:
        raise CapsuleError('The capsule file is too large or unreadable.')
    try:
        data = json.loads(raw)
    except (ValueError, RecursionError):
        raise CapsuleError('The capsule is not valid JSON.') from None
    if not isinstance(data, dict) or type(data.get('version')) is not int or data['version'] != 1:
        raise CapsuleError('This is not a supported Phormi Capsule version.')
    entries = data.get('tabs')
    if not isinstance(entries, list) or not 1 <= len(entries) <= MAX_TABS:
        raise CapsuleError('A capsule must contain between 1 and 50 tabs.')
    tabs = []
    for entry in entries:
        if not isinstance(entry, dict):
            raise CapsuleError('The capsule contains an invalid tab.')
        title = entry.get('title', '')
        if not isinstance(title, str) or len(title) > MAX_TITLE or not _valid_unicode(title):
            raise CapsuleError('The capsule contains an invalid page title.')
        tabs.append({'url': _safe_url(entry.get('url')), 'title': title})
    note = data.get('note', '')
    if not isinstance(note, str) or len(note) > MAX_NOTE or not _valid_unicode(note):
        raise CapsuleError('The capsule note is invalid or too long.')
    active = data.get('activeIndex', 0)
    if type(active) is not int or not 0 <= active < len(tabs):
        raise CapsuleError('The capsule active tab is invalid.')
    created = data.get('createdAt', 0)
    if type(created) is not int or not 0 <= created <= 10**15:
        raise CapsuleError('The capsule date is invalid.')
    return {'format': 'Phormi Capsule', 'version': 1, 'createdAt': created,
            'note': note, 'activeIndex': active, 'tabs': tabs}


def capture(tabs: list[dict], active_index: int, note: str) -> str:
    if not isinstance(note, str) or len(note) > MAX_NOTE or not _valid_unicode(note):
        raise CapsuleError(f'The note must be {MAX_NOTE} characters or fewer.')
    result = []
    selected = 0
    for index, tab in enumerate(tabs):
        try:
            url = _safe_url(tab.get('url'))
        except (CapsuleError, AttributeError):
            continue
        title = tab.get('title')
        if not isinstance(title, str) or not _valid_unicode(title):
            title = ''
        if index == active_index:
            selected = len(result)
        result.append({'url': url, 'title': title[:MAX_TITLE]})
        if len(result) == MAX_TABS:
            break
    if not result:
        raise CapsuleError('Open at least one ordinary web page before exporting a capsule.')
    data = {'format': 'Phormi Capsule', 'version': 1, 'createdAt': int(time.time() * 1000),
            'note': note, 'activeIndex': selected, 'tabs': result}
    encoded = json.dumps(data, ensure_ascii=False, indent=2)
    if len(encoded.encode('utf-8')) > MAX_BYTES:
        raise CapsuleError('The tab list is too large to export.')
    return encoded
