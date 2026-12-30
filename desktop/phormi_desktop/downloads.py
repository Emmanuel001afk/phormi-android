"""Per-profile records for native WebView2 downloads; private records stay in memory.

Downloaded files are user-chosen and are never deleted by removing a record.
"""
from __future__ import annotations

import json
import os
import threading
from pathlib import Path
from uuid import uuid4

MAX_RECORDS = 200


class Downloads:
    def __init__(self, folder: str | None, private: bool = False):
        self.path = Path(folder) / 'phormi-downloads.json' if folder and not private else None
        self._lock = threading.RLock()
        self._items: list[dict] = []
        if self.path:
            try:
                raw = json.loads(self.path.read_text(encoding='utf-8'))
                if isinstance(raw, list):
                    for item in raw[:MAX_RECORDS]:
                        if not isinstance(item, dict) or not all(isinstance(item.get(k), str) for k in ('id', 'path', 'url', 'state')):
                            continue
                        # WebView2 operations cannot outlive this process as resumable operations.
                        self._items.append({'id': item['id'], 'path': item['path'], 'url': item['url'],
                                            'state': 'interrupted' if item['state'] in ('in_progress', 'paused') else item['state'],
                                            'received': max(0, item.get('received', 0)) if type(item.get('received')) is int else 0,
                                            'total': max(0, item.get('total', 0)) if type(item.get('total')) is int else 0,
                                            'reason': str(item.get('reason', ''))[:300]})
            except (OSError, ValueError):
                pass

    def _write(self) -> bool:
        if not self.path:
            return True
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            temp = self.path.with_name(self.path.name + '.tmp')
            temp.write_text(json.dumps(self._items, ensure_ascii=False), encoding='utf-8')
            os.replace(temp, self.path)
            return True
        except OSError:
            return False

    def begin(self, path: str, url: str, total: int = 0) -> str:
        with self._lock:
            item_id = uuid4().hex
            self._items.insert(0, {'id': item_id, 'path': path, 'url': url,
                                   'state': 'in_progress', 'received': 0,
                                   'total': max(0, total), 'reason': ''})
            # Keep all active operations, trimming oldest finished records first.
            while len(self._items) > MAX_RECORDS:
                index = next((i for i in range(len(self._items) - 1, -1, -1)
                              if self._items[i]['state'] not in ('in_progress', 'paused')), None)
                if index is None:
                    break
                self._items.pop(index)
            self._write()
            return item_id

    def update(self, item_id: str, received: int, total: int, state: str, reason: str = '') -> None:
        with self._lock:
            item = next((item for item in self._items if item['id'] == item_id), None)
            if item is None:
                return
            previous = item['state']
            item.update(received=max(0, received), total=max(0, total), state=state, reason=reason[:300])
            if state != previous:
                self._write()

    def list(self) -> list[dict]:
        with self._lock:
            return [dict(item, name=os.path.basename(item['path'])) for item in self._items]

    def get(self, item_id: str) -> dict | None:
        return next((item for item in self.list() if item['id'] == item_id), None)

    def remove(self, item_id: str) -> bool:
        with self._lock:
            index = next((i for i, item in enumerate(self._items) if item['id'] == item_id), -1)
            if index < 0 or self._items[index]['state'] in ('in_progress', 'paused'):
                return False
            item = self._items.pop(index)
            if not self._write():
                self._items.insert(index, item)
                return False
            return True
