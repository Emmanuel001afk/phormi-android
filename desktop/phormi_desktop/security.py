"""Per-environment website scripting preference; private sessions never persist it."""
from __future__ import annotations

import json
import os
import tempfile
from pathlib import Path

FILENAME = 'phormi-security.json'


class ScriptPolicy:
    def __init__(self, folder: str | None, private: bool = False):
        self.path = Path(folder) / FILENAME if folder and not private else None
        self.private = private
        self.enabled = True
        self.error = ''
        if self.path:
            try:
                if self.path.exists():
                    if self.path.stat().st_size > 4096:
                        raise ValueError('oversized security settings')
                    data = json.loads(self.path.read_text(encoding='utf-8'))
                    if not isinstance(data, dict) or type(data.get('version')) is not int or data['version'] != 1 or type(data.get('scripts')) is not bool:
                        raise ValueError('invalid security settings')
                    self.enabled = data['scripts']
            except (OSError, ValueError, RecursionError):
                self.error = 'Security settings could not be read. Scripts are enabled; the file was not overwritten.'

    def save(self, enabled: bool) -> bool:
        if type(enabled) is not bool or self.error or (not self.path and not self.private):
            return False
        if self.path:
            temp = None
            try:
                self.path.parent.mkdir(parents=True, exist_ok=True)
                with tempfile.NamedTemporaryFile('w', encoding='utf-8', dir=self.path.parent,
                                                 prefix='.security-', delete=False) as stream:
                    temp = stream.name
                    json.dump({'version': 1, 'scripts': enabled}, stream)
                os.replace(temp, self.path)
            except OSError:
                return False
            finally:
                if temp and os.path.exists(temp):
                    try:
                        os.unlink(temp)
                    except OSError:
                        pass
        self.enabled = enabled
        return True
