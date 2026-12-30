"""Where a profile's website data lives, and what may be deleted.

An environment on the desktop is a directory: the webview's own per-profile storage folder
(``UserDataFolder`` for WebView2, ``base_data_directory`` for WebKitGTK). That is a stronger
primitive than the phone has — Android keeps its environments as profiles *inside* one data
directory — and it is why the rules about names matter more here: an environment name becomes a
path, so the characters a filesystem refuses are refused before anything is created.

The private directory comes from the shared policy (:func:`phormi_desktop.policy.private_data_directory`),
which returns a path only for the suffix this app sets itself. That guard is the reason a
wholesale delete is safe to offer at all: an empty or foreign name gives ``None`` and the caller
leaves the disk alone.
"""

from __future__ import annotations

import os
import shutil
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Sequence

from . import policy

#: The application's own directory name, below the operating system's app-data folder.
APP_DIR_NAME = "Phormi"

#: Named environments live here, one directory each.
PROFILES_DIR_NAME = "profiles"


class StorageRefusal(Exception):
    """A storage operation that was refused, with the sentence to show the user."""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class Erase:
    """What an erase did, honestly.

    ``ok`` is False when something is still on disk, and ``reason`` says what — because a
    private session that could not be forgotten must not report itself as forgotten.
    """

    folder: str
    ok: bool
    reason: Optional[str] = None
    removed: bool = False


def base_directory(system: Optional[str] = None, environ: Optional[dict] = None) -> str:
    """Phormi's own directory, below the place this operating system keeps app data.

    ``system`` and ``environ`` are parameters so a test can ask for any platform's answer
    without pretending to be it.
    """
    env = dict(os.environ if environ is None else environ)
    name = (system or os.name or "").lower()
    home = env.get("HOME") or env.get("USERPROFILE") or ""
    if name.startswith("win") or "APPDATA" in env:
        root = env.get("APPDATA") or home
        return str(Path(root) / APP_DIR_NAME) if root else APP_DIR_NAME
    if name == "darwin":
        return str(Path(home) / "Library" / "Application Support" / APP_DIR_NAME) if home else APP_DIR_NAME
    xdg = env.get("XDG_DATA_HOME")
    if xdg:
        return str(Path(xdg) / APP_DIR_NAME.lower())
    return str(Path(home) / ".local" / "share" / APP_DIR_NAME.lower()) if home else APP_DIR_NAME


def environment_folder(base: str, name: str, existing: Sequence[str] = ()) -> str:
    """The directory an environment's website data lives in.

    Refused — with the same sentence the Android app gives — when the name cannot be a
    directory: that is what :func:`phormi_desktop.policy.name_problem` is for, and asking it
    here means no caller can create a profile out of a name that would escape this folder.
    """
    problem = policy.name_problem(name, existing)
    if problem is not None:
        raise StorageRefusal(problem)
    if not policy.is_managed(name):
        # Default browsing uses the webview's own default folder, and Ghost has its own rule
        # below; neither is a named environment directory.
        raise StorageRefusal("Only a named environment has a directory of its own.")
    return str(Path(base) / PROFILES_DIR_NAME / policy.normalize(name))


def ghost_folder(base: str) -> Optional[str]:
    """The private directory a session may erase, or ``None`` when it may not.

    The shared guard, applied to this platform's base directory: the shape of the path is the
    same one the Android app uses, so a profile directory looks the same on both.
    """
    return policy.private_data_directory(base, policy.DATA_SUFFIX)


def local_path(folder: str) -> Path:
    """A shared-rule path as this filesystem wants it.

    The policy returns POSIX separators on every platform, because that is what the Android
    rule returns and the vectors compare strings. Windows accepts forward slashes in a path,
    but the filesystem calls below normalise anyway so nothing depends on that.
    """
    return Path(os.path.normpath(folder))


def exists(folder: str) -> bool:
    return local_path(folder).exists()


def forget(folder: Optional[str]) -> Erase:
    """Delete a profile directory wholesale, or say why nothing was deleted.

    ``None`` — the answer the shared guard gives for a blank or foreign name — deletes nothing
    and says so. A directory that is not there is already forgotten.
    """
    if not folder:
        return Erase(folder=str(folder), ok=False, reason="There is no private directory to erase.")
    path = local_path(folder)
    if not path.exists():
        return Erase(folder=str(path), ok=True, reason=None, removed=False)
    try:
        shutil.rmtree(path)
    except OSError as exc:
        return Erase(
            folder=str(path),
            ok=False,
            reason=(
                "The private directory could not be erased, so this session's cookies and site "
                f"data may still be on disk: {exc.strerror or exc}"
            ),
        )
    return Erase(folder=str(path), ok=True, reason=None, removed=True)


def forget_after_close(folder: Optional[str], timeout: float = 8.0) -> Erase:
    """Allow a just-closed webview time to release its files while holding the lease.

    The caller must retain the private session lock throughout this bounded wait. A real
    refusal is still returned rather than promising that a directory was forgotten.
    """
    deadline = time.monotonic() + timeout
    result = forget(folder)
    while not result.ok and time.monotonic() < deadline:
        time.sleep(min(0.25, max(0.0, deadline - time.monotonic())))
        result = forget(folder)
    return result


def prepare_private(folder: Optional[str], fresh_session: bool) -> Erase:
    """Make a private directory ready, erasing a leftover before a *fresh* session.

    A leftover belongs to a session that ended without cleaning up — the desktop version of a
    process the system killed — and a fresh session must not inherit its cookies. A session that
    is continuing (a restored window) is left alone: erasing mid-flight would log the user out of
    the private pages they are looking at.
    """
    if not folder:
        return Erase(folder="", ok=False, reason="This system's webview cannot give a private session a directory of its own.")
    if not fresh_session:
        return Erase(folder=folder, ok=True, reason=None, removed=False)
    if not exists(folder):
        return Erase(folder=folder, ok=True, reason=None, removed=False)
    return forget(folder)


def environment_folders(base: str) -> list[str]:
    """The named environments that have a directory on disk."""
    root = local_path(str(Path(base) / PROFILES_DIR_NAME))
    if not root.is_dir():
        return []
    return sorted(child.name for child in root.iterdir() if child.is_dir())


def stale_private_folders(base: str, restored: Optional[str]) -> list[str]:
    """Private profile directories left behind by sessions that are over.

    The shared rule decides which names are stale; this only turns the answer into paths.
    """
    root = local_path(str(Path(base) / policy.DATA_DIRECTORY_NAME))
    if not root.is_dir():
        return []
    names = [child.name for child in root.iterdir() if child.is_dir()]
    return [str(root / name) for name in policy.stale_profiles(names, restored)]

def platform_failure(name: str, detail: Optional[str] = None) -> str:
    """What to say when the operating system would not let go of a profile directory.

    Kept apart from the shared policy's refusals on purpose: this is the platform refusing, not
    Phormi, and the two need different answers. The Android app has the same split, and for the
    same reason — blaming the webview for a rule that came from the open-tab check sent users to
    close tabs that were already closed.
    """
    sentence = (
        f"The system still holds files inside {name}'s folder, so it could not be deleted yet. "
        f"It is released when that window exits, and {name} can be deleted then."
    )
    return f"{sentence} ({detail})" if detail else sentence
