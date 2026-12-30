"""The choices that belong to the user rather than to one profile.

Two of them, and both are deliberately stored *outside* every profile directory, in
``<base>/settings.json``:

``search_engine``   Which engine a typed query goes to.
``new_tabs``        Which environment new tabs open in, when the user has picked one.
``quick_access``    The pages the user kept on the start page, in the order they kept them.

Outside, for three reasons that all come from rules the phone already enforces. The phone keeps
both in one ``SharedPreferences`` file for the whole app, so a Ghost window searches with the
engine the user chose in normal browsing rather than a hard-coded one — a per-profile copy would
silently send a private query somewhere else. Deleting an environment deletes its directory, and
a user's engine choice is not that environment's property. And a private session must be able to
*read* the choice without ever *writing* it, which only works if the file is not inside the
directory the session is going to erase.

Writing is refused for a private session rather than skipped by the caller forgetting: one rule,
in one place, so no future surface can leave a mark by remembering a preference.
"""

from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

from . import policy

SETTINGS_FILE_NAME = "settings.json"


@dataclass
class Settings:
    """What the user has chosen, shared by every window of this installation."""

    #: ``None`` means "no standing choice": new tabs inherit the environment of the tab that
    #: opened them, which is the shared policy's answer when nothing else decides.
    new_tabs: Optional[str] = None
    #: ``None`` means the default engine, not "no engine": the address bar always has one.
    search_engine: Optional[str] = None
    #: The start page's Quick Access tiles. The user's own pages, not a list shipped with the app:
    #: a start page that opens with somebody else's favourites is a start page about them.
    quick_access: tuple[str, ...] = ()
    #: Off until the user explicitly permits sending typed queries to their search provider.
    online_suggestions: bool = False
    news_preferences: dict[str, int] = field(default_factory=dict)
    site_modes: dict[str, str] = field(default_factory=dict)
    theme: str = 'system' 

    def engine(self) -> str:
        """The engine a typed query goes to, defaulting the way the phone defaults."""
        name = (self.search_engine or "").strip()
        return name if name in policy.offered_names() else policy.DEFAULT_SEARCH_PROVIDER

    def standing_choice(self, supported: bool) -> Optional[str]:
        """The standing new-tab environment, dropped when it no longer means anything.

        A choice naming Default or Ghost is not a standing choice (the shared policy says so),
        and a choice made while environments were possible is not honoured on a webview that
        cannot hold them — offering it back would be offering something that cannot be delivered.
        """
        name = self.new_tabs
        if not name or not supported or not policy.is_managed(name):
            return None
        return policy.normalize(name)


def settings_file(base_dir: Optional[str]) -> Optional[Path]:
    if not base_dir:
        return None
    return Path(os.path.normpath(base_dir)) / SETTINGS_FILE_NAME


def read(base_dir: Optional[str]) -> Settings:
    """The stored choices, or the defaults.

    A file that cannot be read or parsed is treated as no choices rather than an error: a
    browser that will not start because a preference file is corrupt is worse than one that
    starts with the engine it shipped with.
    """
    path = settings_file(base_dir)
    if path is None or not path.is_file():
        return Settings()
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return Settings()
    if not isinstance(raw, dict):
        return Settings()
    new_tabs = raw.get("new_tabs")
    engine = raw.get("search_engine")
    kept = raw.get("quick_access")
    return Settings(
        new_tabs=new_tabs if isinstance(new_tabs, str) else None,
        search_engine=engine if isinstance(engine, str) else None,
        quick_access=(tuple(item for item in kept if isinstance(item, str) and policy.incoming_url(item))
                      if isinstance(kept, list) else ()),
        online_suggestions=raw.get("online_suggestions") is True,
        news_preferences={key: min(value, 10000) for key, value in raw.get("news_preferences", {}).items()
                          if isinstance(key, str) and type(value) is int and value >= 0}
                         if isinstance(raw.get("news_preferences"), dict) else {},
        theme=raw.get("theme") if raw.get("theme") in ('system', 'light', 'dark') else 'system',
        site_modes={key: value for key, value in raw.get("site_modes", {}).items()
                    if isinstance(key, str) and value in ("desktop", "mobile")}
                   if isinstance(raw.get("site_modes"), dict) else {},
    )


def write(base_dir: Optional[str], settings: Settings, private: bool = False) -> bool:
    """Store the choices. ``False`` when nothing was written.

    A private session writes nothing, and the caller is told so by the return value rather than
    discovering it later as a file that outlived the window.
    """
    path = settings_file(base_dir)
    if path is None or private:
        return False
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(
            json.dumps(
                {
                    "new_tabs": settings.new_tabs,
                    "search_engine": settings.search_engine,
                    "quick_access": list(settings.quick_access),
                    "online_suggestions": settings.online_suggestions,
                    "news_preferences": settings.news_preferences,
                    "site_modes": settings.site_modes,
                    "theme": settings.theme,
                },
                ensure_ascii=False,
                indent=2,
            ),
            encoding="utf-8",
        )
        return True
    except OSError:
        return False


def choose_engine(name: Optional[str]) -> tuple[Optional[str], Optional[str]]:
    """Validate an engine choice: ``(value_to_store, problem)``.

    An empty name takes the choice back to the default rather than storing an engine that does
    not exist, and a name that is not in the shared table is refused — storing it would mean the
    next query silently falls back to Google while the settings screen claims otherwise.
    """
    wanted = (name or "").strip()
    if not wanted:
        return None, None
    if wanted not in policy.offered_names():
        return None, (
            f"Phormi does not know an engine called {wanted}. The engines it can send a search "
            f"to are: {', '.join(policy.offered_names())}."
        )
    return wanted, None
