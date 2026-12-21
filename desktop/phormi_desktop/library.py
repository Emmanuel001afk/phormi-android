"""Per-environment collections and saved page positions.

Only normal profiles have a disk file. Ghost keeps a separate memory-only library and
never reads or writes the normal profile's library. Persist mutations atomically and
leave existing data alone if a file cannot be read or a write fails.
"""
from __future__ import annotations

import copy
import json
import math
import os
import tempfile
import threading
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

MAX_COLLECTIONS = 80
MAX_PAGES = 200
MAX_ANCHORS = 300
MAX_FILE_BYTES = 2_000_000
FILENAME = 'phormi-library.json'


class LibraryError(ValueError):
    pass


def _label(value: object, limit: int = 100) -> str:
    if not isinstance(value, str):
        raise LibraryError('Enter a name.')
    text = ' '.join(value.split())
    if not text or len(text) > limit or any(ord(char) < 32 for char in text):
        raise LibraryError(f'Enter a name of at most {limit} characters.')
    return text


def _url(value: object) -> str:
    if not isinstance(value, str) or len(value) > 8192 or any(ord(c) < 32 or ord(c) == 127 for c in value):
        raise LibraryError('Only ordinary web addresses can be saved.')
    try:
        parts = urlsplit(value)
        if parts.scheme not in ('http', 'https') or not parts.hostname or parts.username is not None or parts.password is not None:
            raise LibraryError('Only ordinary web addresses without credentials can be saved.')
        _ = parts.port
    except ValueError as error:
        raise LibraryError('Only ordinary web addresses can be saved.') from error
    return value


def _coordinate(value: object) -> int:
    if type(value) not in (int, float) or value < 0 or value > 100_000_000 or not math.isfinite(value):
        raise LibraryError('The page position is unavailable.')
    return int(value)


def _id(value: object) -> bool:
    return isinstance(value, str) and len(value) == 32 and all(c in '0123456789abcdef' for c in value)


def _validate(data: object) -> dict:
    if not isinstance(data, dict) or data.get('version') != 1:
        raise LibraryError('The library file is unreadable; it has not been overwritten.')
    groups, anchors = data.get('collections'), data.get('anchors')
    if not isinstance(groups, list) or len(groups) > MAX_COLLECTIONS or not isinstance(anchors, list) or len(anchors) > MAX_ANCHORS:
        raise LibraryError('The library file is unreadable; it has not been overwritten.')
    ids: set[str] = set()
    for group in groups:
        if not isinstance(group, dict) or not _id(group.get('id')) or group['id'] in ids:
            raise LibraryError('The library file is unreadable; it has not been overwritten.')
        ids.add(group['id'])
        _label(group.get('name'))
        pages = group.get('pages')
        if not isinstance(pages, list) or len(pages) > MAX_PAGES:
            raise LibraryError('The library file is unreadable; it has not been overwritten.')
        for page in pages:
            if not isinstance(page, dict) or not _id(page.get('id')) or page['id'] in ids:
                raise LibraryError('The library file is unreadable; it has not been overwritten.')
            ids.add(page['id'])
            _label(page.get('title'), 300)
            _url(page.get('url'))
    for anchor in anchors:
        if not isinstance(anchor, dict) or not _id(anchor.get('id')) or anchor['id'] in ids:
            raise LibraryError('The library file is unreadable; it has not been overwritten.')
        ids.add(anchor['id'])
        _label(anchor.get('name'), 100)
        _url(anchor.get('url'))
        _coordinate(anchor.get('x'))
        _coordinate(anchor.get('y'))
    return data


class Library:
    def __init__(self, folder: str | None, private: bool = False):
        self.path = Path(folder) / FILENAME if folder and not private else None
        self.private = private
        self.lock = threading.RLock()
        self.error = ''
        self.data = {'version': 1, 'collections': [], 'anchors': []}
        if self.path:
            try:
                if self.path.exists():
                    if self.path.stat().st_size > MAX_FILE_BYTES:
                        raise LibraryError('The library file is too large; it has not been overwritten.')
                    self.data = _validate(json.loads(self.path.read_text(encoding='utf-8')))
            except (OSError, ValueError, RecursionError):
                self.error = 'The library file could not be read; it has not been overwritten.'

    def list(self) -> dict:
        with self.lock:
            return {'ok': not self.error, 'message': self.error, **copy.deepcopy(self.data)}

    def _change(self, action):
        with self.lock:
            if self.error:
                raise LibraryError(self.error)
            data = copy.deepcopy(self.data)
            message = action(data)
            _validate(data)
            if self.path is None and not self.private:
                raise LibraryError('The library could not be saved to this profile.')
            if self.path:
                temp = None
                try:
                    encoded = json.dumps(data, ensure_ascii=False)
                    if len(encoded.encode('utf-8')) > MAX_FILE_BYTES:
                        raise LibraryError('The library is full; remove some entries first.')
                    self.path.parent.mkdir(parents=True, exist_ok=True)
                    with tempfile.NamedTemporaryFile('w', encoding='utf-8', dir=self.path.parent,
                                                     prefix='.library-', delete=False) as stream:
                        temp = stream.name
                        stream.write(encoded)
                    os.replace(temp, self.path)
                except OSError as error:
                    raise LibraryError('The library could not be saved; no changes were made.') from error
                finally:
                    if temp and os.path.exists(temp):
                        try:
                            os.unlink(temp)
                        except OSError:
                            pass
            self.data = data
            return message

    def create(self, name: str) -> str:
        name = _label(name)
        def change(data):
            if len(data['collections']) >= MAX_COLLECTIONS:
                raise LibraryError('Collection limit reached.')
            if any(c['name'].casefold() == name.casefold() for c in data['collections']):
                raise LibraryError('A collection with that name already exists.')
            data['collections'].append({'id': uuid4().hex, 'name': name, 'pages': []})
            return 'Collection created.'
        return self._change(change)

    def delete_collection(self, group_id: str) -> str:
        def change(data):
            old = len(data['collections'])
            data['collections'] = [c for c in data['collections'] if c['id'] != group_id]
            if len(data['collections']) == old:
                raise LibraryError('That collection no longer exists.')
            return 'Collection removed; the websites themselves were not deleted.'
        return self._change(change)

    def add_page(self, group_id: str, title: str, url: str) -> str:
        url = _url(url)
        title = _label(title or url, 300)
        def change(data):
            group = next((c for c in data['collections'] if c['id'] == group_id), None)
            if not group:
                raise LibraryError('That collection no longer exists.')
            if len(group['pages']) >= MAX_PAGES:
                raise LibraryError('This collection is full.')
            if any(p['url'] == url for p in group['pages']):
                raise LibraryError('This page is already in the collection.')
            group['pages'].append({'id': uuid4().hex, 'title': title, 'url': url})
            return 'Page added to collection.'
        return self._change(change)

    def remove_page(self, group_id: str, page_id: str) -> str:
        def change(data):
            group = next((c for c in data['collections'] if c['id'] == group_id), None)
            if not group:
                raise LibraryError('That collection no longer exists.')
            old = len(group['pages'])
            group['pages'] = [p for p in group['pages'] if p['id'] != page_id]
            if len(group['pages']) == old:
                raise LibraryError('That saved page no longer exists.')
            return 'Page removed from the collection.'
        return self._change(change)

    def page(self, group_id: str, page_id: str) -> dict | None:
        with self.lock:
            for group in self.data['collections']:
                if group['id'] == group_id:
                    page = next((p for p in group['pages'] if p['id'] == page_id), None)
                    return copy.deepcopy(page)
            return None

    def add_anchor(self, name: str, url: str, x: object, y: object) -> str:
        name, url, x, y = _label(name), _url(url), _coordinate(x), _coordinate(y)
        def change(data):
            if len(data['anchors']) >= MAX_ANCHORS:
                raise LibraryError('Saved position limit reached.')
            data['anchors'].append({'id': uuid4().hex, 'name': name, 'url': url, 'x': x, 'y': y})
            return 'Page position saved.'
        return self._change(change)

    def remove_anchor(self, anchor_id: str) -> str:
        def change(data):
            old = len(data['anchors'])
            data['anchors'] = [a for a in data['anchors'] if a['id'] != anchor_id]
            if len(data['anchors']) == old:
                raise LibraryError('That saved position no longer exists.')
            return 'Saved position removed.'
        return self._change(change)

    def anchor(self, anchor_id: str) -> dict | None:
        with self.lock:
            return copy.deepcopy(next((a for a in self.data['anchors'] if a['id'] == anchor_id), None))
