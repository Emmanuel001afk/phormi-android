"""Small per-environment browsing history. Ghost sessions never instantiate this store."""
from __future__ import annotations

import json
import os
import tempfile
import threading
from pathlib import Path

from . import policy

MAX_ENTRIES = 200
FILENAME = 'phormi-history.json'


class History:
    def __init__(self, folder: str | None) -> None:
        self.path = Path(folder) / FILENAME if folder else None
        self.lock = threading.Lock()
        self.entries: list[str] = []
        if self.path:
            try:
                raw = json.loads(self.path.read_text(encoding='utf-8'))
                if isinstance(raw, list):
                    self.entries = list(dict.fromkeys(
                        url for url in raw if isinstance(url, str) and policy.incoming_url(url)
                    ))[:MAX_ENTRIES]
            except (OSError, ValueError):
                pass

    def list(self) -> list[str]:
        with self.lock:
            return self.entries.copy()

    def record(self, url: str) -> bool:
        if not policy.incoming_url(url):
            return False
        with self.lock:
            if self.entries and self.entries[0] == url:
                return True
            self.entries = [url] + [item for item in self.entries if item != url][:MAX_ENTRIES - 1]
            return self._write()

    def clear(self) -> bool:
        with self.lock:
            self.entries = []
            return self._write()

    def _write(self) -> bool:
        if not self.path:
            return False
        temp = None
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile('w', encoding='utf-8', dir=self.path.parent,
                                             prefix='.history-', delete=False) as stream:
                temp = stream.name
                json.dump(self.entries, stream, ensure_ascii=False)
            os.replace(temp, self.path)
            return True
        except OSError:
            if temp:
                try:
                    os.unlink(temp)
                except OSError:
                    pass
            return False
