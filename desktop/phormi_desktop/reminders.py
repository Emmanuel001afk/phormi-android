"""Local, review-only reminders. Nothing here runs tasks or schedules OS jobs.

Normal profiles store a bounded queue atomically. Ghost gets an independent memory-only queue.
The toolbar notices due entries while Phormi is open; missed entries remain due on restart.
"""
from __future__ import annotations

import copy
import json
import math
import os
import tempfile
import threading
import time
from pathlib import Path
from uuid import uuid4

FILENAME = 'phormi-reminders.json'
MAX_ENTRIES = 30
MAX_TEXT = 2000
MAX_BYTES = 200_000
MAX_DUE = 4_102_444_800  # 2100-01-01 UTC
MAX_AHEAD = 5 * 366 * 24 * 60 * 60


class ReminderError(ValueError):
    pass


def _valid_id(value: object) -> bool:
    return isinstance(value, str) and len(value) == 32 and all(c in '0123456789abcdef' for c in value)


def _text(value: object) -> str:
    if not isinstance(value, str):
        raise ReminderError('Enter a reminder.')
    value = value.strip()
    if not value or len(value) > MAX_TEXT or any((ord(c) < 32 and c not in '\n\t') or ord(c) == 127 or 0xD800 <= ord(c) <= 0xDFFF for c in value):
        raise ReminderError(f'Enter a reminder of at most {MAX_TEXT} characters.')
    return value


def _timestamp(value: object) -> int:
    if type(value) not in (int, float) or (isinstance(value, float) and not math.isfinite(value)) or value < 0 or value > MAX_DUE:
        raise ReminderError('Choose a valid date and time.')
    return int(value)


def _validated(data: object) -> dict:
    if not isinstance(data, dict) or type(data.get('version')) is not int or data.get('version') != 1 or not isinstance(data.get('items'), list):
        raise ReminderError('The reminders file is invalid; it has not been overwritten.')
    items = data['items']
    if len(items) > MAX_ENTRIES:
        raise ReminderError('The reminders file has too many items; it has not been overwritten.')
    ids: set[str] = set()
    for item in items:
        if not isinstance(item, dict) or not _valid_id(item.get('id')) or item['id'] in ids:
            raise ReminderError('The reminders file is invalid; it has not been overwritten.')
        ids.add(item['id'])
        _text(item.get('text'))
        _timestamp(item.get('due'))
    return data


class Reminders:
    def __init__(self, folder: str | None, private: bool = False):
        self.path = Path(folder) / FILENAME if folder and not private else None
        self.private = private
        self.lock = threading.RLock()
        self.error = ''
        self.data = {'version': 1, 'items': []}
        if self.path:
            try:
                if self.path.exists():
                    if self.path.stat().st_size > MAX_BYTES:
                        raise ReminderError('The reminders file is too large.')
                    self.data = _validated(json.loads(self.path.read_text(encoding='utf-8')))
            except (OSError, ValueError, RecursionError):
                self.error = 'The reminders file could not be read; it has not been overwritten.'

    def list(self) -> dict:
        with self.lock:
            items = copy.deepcopy(self.data['items'])
            items.sort(key=lambda item: (item['due'], item['id']))
            return {'ok': not self.error, 'message': self.error, 'items': items}

    def _change(self, action) -> str:
        with self.lock:
            if self.error:
                raise ReminderError(self.error)
            data = copy.deepcopy(self.data)
            message = action(data['items'])
            _validated(data)
            if self.path is None and not self.private:
                raise ReminderError('Reminders could not be saved to this profile.')
            if self.path:
                temp = None
                try:
                    content = json.dumps(data, ensure_ascii=False)
                    if len(content.encode('utf-8')) > MAX_BYTES:
                        raise ReminderError('The reminder list is full.')
                    self.path.parent.mkdir(parents=True, exist_ok=True)
                    with tempfile.NamedTemporaryFile('w', encoding='utf-8', dir=self.path.parent,
                                                     prefix='.reminders-', delete=False) as stream:
                        temp = stream.name
                        stream.write(content)
                    os.replace(temp, self.path)
                except OSError as error:
                    raise ReminderError('Reminders could not be saved; no changes were made.') from error
                finally:
                    if temp and os.path.exists(temp):
                        try:
                            os.unlink(temp)
                        except OSError:
                            pass
            self.data = data
            return message

    def create(self, text: object, due: object) -> str:
        text = _text(text)
        due = _timestamp(due)
        now = time.time()
        if due <= now or due > now + MAX_AHEAD:
            raise ReminderError('Choose a future time within five years.')
        def add(items):
            if len(items) >= MAX_ENTRIES:
                raise ReminderError('Reminder limit reached; remove an item first.')
            items.append({'id': uuid4().hex, 'text': text, 'due': due})
            return 'Reminder saved for review in Phormi.'
        return self._change(add)

    def remove(self, item_id: object) -> str:
        if not _valid_id(item_id):
            raise ReminderError('That reminder is not available.')
        def delete(items):
            for index, item in enumerate(items):
                if item['id'] == item_id:
                    del items[index]
                    return 'Reminder removed.'
            raise ReminderError('That reminder is not available.')
        return self._change(delete)
