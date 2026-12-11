"""The profile's own record of what was open, and which choices were made on purpose.

One small JSON file inside the profile's directory, next to the website data it describes:

    {"tabs": [{"url": ..., "title": ...}], "active": 0}

It lives *inside* the profile for the same reason the website data does — deleting an
environment has to take its session with it, and a private session must not leave a list of the
pages it visited in a directory that outlives it. That is also why nothing here is written for a
Ghost session: a private window that records its tabs somewhere shared has kept a mark, which is
the thing the Android app's Ghost pass removed.

Only the session lives here. The choices that belong to the user rather than to one profile —
which engine a search goes to, which environment new tabs open in — live in
:mod:`phormi_desktop.settings`, outside every profile directory, so that deleting an environment
does not delete them and a private window can read them without writing them.
"""

from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

SESSION_FILE_NAME = "phormi-session.json"


@dataclass
class StoredTab:
    url: str
    title: str = ""


@dataclass
class SessionRecord:
    """What a profile remembers between runs: the tabs, and which one was in front."""

    tabs: list[StoredTab] = field(default_factory=list)
    active: int = 0

    def tab_count(self) -> int:
        return len(self.tabs)


def session_file(profile_folder: Optional[str]) -> Optional[Path]:
    if not profile_folder:
        return None
    return Path(os.path.normpath(profile_folder)) / SESSION_FILE_NAME


def read(profile_folder: Optional[str]) -> SessionRecord:
    """The stored session, or an empty one.

    A file that cannot be read or parsed is treated as no session rather than an error: losing a
    tab list is recoverable, refusing to start the browser is not.
    """
    path = session_file(profile_folder)
    if path is None or not path.is_file():
        return SessionRecord()
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return SessionRecord()
    if not isinstance(raw, dict):
        return SessionRecord()
    tabs = [
        StoredTab(url=str(item.get("url", "")), title=str(item.get("title", "")))
        for item in raw.get("tabs", [])
        if isinstance(item, dict)
    ]
    active = raw.get("active", 0)
    return SessionRecord(tabs=tabs, active=active if isinstance(active, int) else 0)


def write(profile_folder: Optional[str], record: SessionRecord) -> bool:
    """Store the session. ``False`` when it could not be written, which callers may ignore."""
    path = session_file(profile_folder)
    if path is None:
        return False
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "tabs": [{"url": tab.url, "title": tab.title} for tab in record.tabs],
            "active": record.active,
        }
        path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        return True
    except OSError:
        return False


def tab_count(profile_folder: Optional[str]) -> int:
    """How many tabs belong to a profile, which is what a delete plan has to count.

    Counted from the record rather than from live windows, because the process that owns those
    windows is usually not the one asking: the same reasoning the phone uses when it counts
    persisted tabs — a tab that is only persisted still belongs to the environment and would be
    restored into it.
    """
    return read(profile_folder).tab_count()

