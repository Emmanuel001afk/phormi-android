"""Provider shortcuts and recently opened provider labels; never store credentials.

Opening a provider is not proof of login. External browser cookies are not imported into
Phormi. Ghost windows use a separate in-memory recent list.
"""
from __future__ import annotations

import json
import os
import tempfile
import threading
import time
from pathlib import Path

PROVIDERS = (
    {'id': 'google', 'name': 'Google', 'login': 'https://accounts.google.com/', 'switch': 'https://accounts.google.com/AccountChooser'},
    {'id': 'microsoft', 'name': 'Microsoft', 'login': 'https://account.microsoft.com/', 'switch': 'https://account.microsoft.com/'},
    {'id': 'apple', 'name': 'Apple', 'login': 'https://appleid.apple.com/sign-in', 'switch': 'https://appleid.apple.com/'},
    {'id': 'github', 'name': 'GitHub', 'login': 'https://github.com/login', 'switch': 'https://github.com/login'},
    {'id': 'yahoo', 'name': 'Yahoo', 'login': 'https://login.yahoo.com/', 'switch': 'https://login.yahoo.com/'},
    {'id': 'amazon', 'name': 'Amazon', 'login': 'https://www.amazon.com/ap/signin', 'switch': 'https://www.amazon.com/ap/signin'},
    {'id': 'facebook', 'name': 'Facebook / Meta', 'login': 'https://www.facebook.com/login', 'switch': 'https://www.facebook.com/login'},
)
_BY_ID = {provider['id']: provider for provider in PROVIDERS}
FILENAME = 'phormi-accounts.json'


def provider(provider_id: object) -> dict | None:
    if not isinstance(provider_id, str):
        return None
    item = _BY_ID.get(provider_id)
    return dict(item) if item else None


class Accounts:
    def __init__(self, folder: str | None, private: bool = False) -> None:
        self.private = private
        self.path = Path(folder) / FILENAME if folder and not private else None
        self.lock = threading.RLock()
        self._recent: list[dict] = []
        self._readable = True
        if self.path:
            try:
                if self.path.exists():
                    if self.path.stat().st_size > 100_000:
                        raise ValueError('file too large')
                    data = json.loads(self.path.read_text(encoding='utf-8'))
                    if not isinstance(data, list):
                        raise ValueError('invalid list')
                    seen = set()
                    for item in data:
                        if not isinstance(item, dict):
                            raise ValueError('invalid record')
                        name, when = item.get('id'), item.get('openedAt')
                        if not isinstance(name, str) or name not in _BY_ID or name in seen or type(when) is not int or not 0 <= when <= 10**15:
                            raise ValueError('invalid record')
                        seen.add(name)
                        self._recent.append({'id': name, 'openedAt': when})
            except (OSError, ValueError, RecursionError):
                self._recent = []
                self._readable = False

    def list(self) -> list[dict]:
        with self.lock:
            return [dict(item, name=_BY_ID[item['id']]['name']) for item in self._recent]

    def _save(self, items: list[dict]) -> bool:
        if not self._readable or (not self.path and not self.private):
            return False
        if not self.path:
            self._recent = items
            return True
        tmp = None
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile('w', encoding='utf-8', dir=self.path.parent,
                                             prefix='.accounts-', delete=False) as stream:
                tmp = stream.name
                json.dump(items, stream, ensure_ascii=False)
            os.replace(tmp, self.path)
            self._recent = items
            return True
        except OSError:
            return False
        finally:
            if tmp and os.path.exists(tmp):
                try:
                    os.unlink(tmp)
                except OSError:
                    pass

    def touch(self, provider_id: str) -> bool:
        if provider(provider_id) is None:
            return False
        with self.lock:
            items = [{'id': provider_id, 'openedAt': int(time.time() * 1000)}]
            items.extend(item for item in self._recent if item['id'] != provider_id)
            return self._save(items)

    def forget(self, provider_id: str) -> bool:
        with self.lock:
            if not any(item['id'] == provider_id for item in self._recent):
                return False
            return self._save([item for item in self._recent if item['id'] != provider_id])
