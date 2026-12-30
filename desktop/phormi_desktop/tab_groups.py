"""Per-profile tab-group data and the Android group-name rules.

Members are held on stored tabs, not by transient runtime tab identifiers. Ghost never
loads or writes groups. A group with no tabs may be created deliberately; a formerly
populated group is retired when its last member is closed or moved away.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Optional
from uuid import uuid4

COLOR_COUNT = 6
MAX_NAME_LENGTH = 40
MAX_NOTE_LENGTH = 1000


@dataclass
class Group:
    id: str
    name: str
    color: int = 0
    note: str = ""
    collapsed: bool = False


def name_problem(proposed: str, groups: list[Group], exclude: Optional[str] = None) -> Optional[str]:
    name = proposed.strip()
    if not name:
        return "Enter a name for the group."
    if len(name) > MAX_NAME_LENGTH:
        return f"Use {MAX_NAME_LENGTH} characters or fewer."
    clash = next((g.name for g in groups if g.id != exclude and g.name.casefold() == name.casefold()), None)
    return f"A group named {clash} already exists." if clash else None


def new_group(name: str, color: int) -> Group:
    return Group(str(uuid4()), name.strip(), color % COLOR_COUNT)


def parse_groups(raw: object) -> list[Group]:
    if not isinstance(raw, list):
        return []
    groups: list[Group] = []
    ids: set[str] = set()
    for item in raw:
        if not isinstance(item, dict):
            continue
        group_id, name = item.get("id"), item.get("name")
        if (not isinstance(group_id, str) or not group_id or len(group_id) > 100
                or group_id in ids or not isinstance(name, str)
                or name_problem(name, groups)):
            continue
        color = item.get("color", 0)
        note = item.get("note", "")
        groups.append(Group(group_id, name.strip(), color if type(color) is int and 0 <= color < COLOR_COUNT else 0,
                            note[:MAX_NOTE_LENGTH] if isinstance(note, str) else "",
                            item.get("collapsed") is True))
        ids.add(group_id)
    return groups


def serialize_groups(groups: list[Group]) -> list[dict]:
    return [{"id": g.id, "name": g.name, "color": g.color, "note": g.note,
             "collapsed": g.collapsed} for g in groups]
