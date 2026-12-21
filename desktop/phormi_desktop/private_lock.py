"""A cross-process lease guarding the single Ghost data directory.

The lock file lives outside the directory it protects, and the OS releases the lock if the
process crashes. Failure to obtain the lock must never be interpreted as permission to erase.
"""
from __future__ import annotations

import os
import hashlib
from pathlib import Path
from typing import BinaryIO


class PrivateLock:
    def __init__(self, base: str) -> None:
        self.path = Path(base) / '.phormi-ghost.lock'
        self.stream: BinaryIO | None = None

    def acquire(self) -> bool:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            stream = self.path.open('a+b')
            stream.seek(0)
            if os.name == 'nt':
                import msvcrt
                # Locking needs a byte in the file. Never truncate a lock held by another process.
                if stream.read(1) == b'':
                    stream.write(b'0')
                    stream.flush()
                stream.seek(0)
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.stream = stream
            return True
        except OSError:
            if 'stream' in locals():
                stream.close()
            return False

    def release(self) -> None:
        if self.stream is not None:
            self.stream.close()
            self.stream = None

    def __del__(self) -> None:
        self.release()


class EnvironmentLock(PrivateLock):
    """Serialize use and deletion of a named environment, even across casing on Windows."""
    def __init__(self, base: str, name: str) -> None:
        super().__init__(base)
        key = hashlib.sha256(name.casefold().encode('utf-8')).hexdigest()
        self.path = Path(base) / ('.phormi-environment-' + key + '.lock')
