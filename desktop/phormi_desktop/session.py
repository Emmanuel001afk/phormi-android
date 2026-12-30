"""One process, one profile — what this window is, and how another one is started.

pywebview decides where website data goes once per process: ``webview.start`` writes
``private_mode`` and ``storage_path`` into module state (``webview/__init__.py:219-225``) and the
platform module reads that state when it builds the webview
(``platforms/winforms.py:743-757``, which turns ``storage_path`` into WebView2's
``UserDataFolder``). Two profiles in one process are therefore not a matter of difficulty, they
are impossible: every window would share whichever folder was named first.

So the desktop app keeps the promise the phone keeps with its ``:ghost`` process — a private
session runs in a process of its own — and generalises it: **a process is a profile**. Opening a
tab that belongs to another environment starts that environment's process instead of pretending
to switch profiles underneath a live window.
"""

from __future__ import annotations

import os
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Sequence

from .notify import NO_DIALOG_VARIABLE
from . import platform as platform_policy
from . import policy, storage

GHOST_FLAG = "--ghost"
ENVIRONMENT_FLAG = "--environment"
URL_FLAG = "--url"
BASE_DIR_FLAG = "--base-dir"
RESTORED_FLAG = "--restored"
#: Started only to close its own tabs and delete its own profile: the process that owns a
#: profile is the only one that can, which is why a delete is a command line and not a call.
CLOSE_AND_DELETE_FLAG = "--close-and-delete"

#: Where the Default environment keeps its data. Named environments go beside it; ``Default`` is
#: not a managed name (the shared policy refuses to treat it as one), so it gets its own path
#: here rather than through :func:`phormi_desktop.storage.environment_folder`.
DEFAULT_PROFILE_DIR = "Default"


@dataclass(frozen=True)
class Session:
    """What this process is: one profile, the tabs it starts with, and whether it is new."""

    environment: str
    ghost: bool
    urls: tuple[str, ...] = ()
    base_dir: str = ""
    #: A restored window must not have its private directory erased underneath it.
    fresh: bool = True
    #: This process exists only to close its tabs and delete its own profile directory.
    close_and_delete: bool = False
    renderer: Optional[str] = None
    #: An OS link opens in a separate window and must not overwrite the saved tab session.
    external_link: bool = False

    @property
    def capabilities(self) -> platform_policy.Capabilities:
        return platform_policy.capabilities(self.renderer)

    @property
    def environment_label(self) -> str:
        return policy.GHOST if self.ghost else policy.normalize(self.environment)


def default_base_dir(system: Optional[str] = None, environ: Optional[dict] = None) -> str:
    return storage.base_directory(system=system, environ=environ)


def profile_folder(session: Session) -> Optional[str]:
    """The directory this process's website data lives in.

    ``None`` means the webview's own default, which happens only when the platform cannot hold
    a profile folder at all — and the caller says so out loud rather than browsing on silently.
    """
    if session.ghost:
        return storage.ghost_folder(session.base_dir)
    name = policy.normalize(session.environment)
    if policy.is_managed(name):
        return storage.environment_folder(session.base_dir, name)
    return str(Path(session.base_dir) / storage.PROFILES_DIR_NAME / DEFAULT_PROFILE_DIR)


def webview_storage(session: Session) -> tuple[bool, Optional[str]]:
    """What to hand ``webview.start``: ``(private_mode, storage_path)``.

    A private session asks for in-private *and* names a directory: WebView2 supports both at
    once (``UserDataFolder`` plus ``IsInPrivateModeEnabled``), WebKitGTK takes the ephemeral
    context and ignores the folder, and in both cases the named folder is where any residue
    lands — which is the folder :func:`phormi_desktop.storage.forget` can then erase.
    """
    caps = session.capabilities
    if session.ghost:
        folder = storage.ghost_folder(session.base_dir)
        return caps.private_sessions, (folder if caps.profile_folders else None)
    if not caps.profile_folders:
        # No per-profile storage on this renderer: nothing to point at, and the environments
        # screen says so instead of offering a choice that cannot be honoured.
        return False, None
    return False, profile_folder(session)


def start_refusal(session: Session) -> Optional[str]:
    """Why this process must not start, or ``None`` when it may.

    Asked before a window exists, because a private window that cannot be private is not a
    private window — and the alternative this replaces erased the user's normal browsing to
    make one.
    """
    if not session.ghost:
        return None
    caps = session.capabilities
    if not caps.private_sessions:
        return caps.private_reason()
    if storage.ghost_folder(session.base_dir) is None:
        return (
            "Phormi could not work out where a private session's data would go, so it will not "
            "start one: a private window that cannot be pointed at its own directory would "
            "write into your normal browsing."
        )
    return None


def parse_args(
    argv: Sequence[str],
    system: Optional[str] = None,
    environ: Optional[dict] = None,
    renderer: Optional[str] = None,
) -> Session:
    """Read a command line into a :class:`Session`.

    Unknown flags are ignored rather than fatal: this binary is also what a file association or
    a store launcher starts, and refusing to open because somebody added an argument is worse
    than opening.
    """
    environment: Optional[str] = None
    urls: list[str] = []
    base_dir: Optional[str] = None
    ghost = False
    restored = False
    close_and_delete = False
    argv = list(argv)
    index = 0
    while index < len(argv):
        token = argv[index]
        if token == GHOST_FLAG:
            ghost = True
        elif token == RESTORED_FLAG:
            restored = True
        elif token == CLOSE_AND_DELETE_FLAG:
            close_and_delete = True
        elif token in (ENVIRONMENT_FLAG, URL_FLAG, BASE_DIR_FLAG) and index + 1 < len(argv):
            value = argv[index + 1]
            index += 1
            if token == ENVIRONMENT_FLAG:
                environment = value
            elif token == URL_FLAG:
                urls.append(value)
            else:
                base_dir = value
        elif token.startswith(ENVIRONMENT_FLAG + "="):
            environment = token.split("=", 1)[1]
        elif token.startswith(URL_FLAG + "="):
            urls.append(token.split("=", 1)[1])
        elif token.startswith(BASE_DIR_FLAG + "="):
            base_dir = token.split("=", 1)[1]
        elif not token.startswith("-"):
            # A bare argument is an address to open: `phormi-desktop.exe https://example.com`.
            urls.append(token)
        index += 1
    if ghost:
        # Ghost is not an environment the user picks; asking for it decides the whole answer.
        environment = policy.new_tab_environment(None, None, None, ghost=True)
    return Session(
        environment=policy.normalize(environment),
        ghost=ghost,
        # In a private session only an ordinary web address is carried across, and a target
        # that is not one is dropped rather than opened as a blank tab.
        urls=tuple(kept for kept in (policy.incoming_url(url) for url in urls) if kept)
        if ghost
        else tuple(urls),
        base_dir=base_dir or default_base_dir(system=system, environ=environ),
        fresh=not restored,
        close_and_delete=close_and_delete,
        renderer=renderer,
    )


def command_line(session: Session, environment: Optional[str] = None, ghost: bool = False,
                 url: Optional[str] = None, executable: Optional[str] = None) -> list[str]:
    """The command line that starts a process for another profile.

    Used when a new tab belongs to an environment this process cannot hold, when the user opens
    a Ghost window, and when the environments screen opens one of its rows.
    """
    resolved = policy.new_tab_environment(
        requested=environment, standing=None, opener=session.environment_label, ghost=ghost
    )
    args = list(executable or launcher_prefix())
    if resolved == policy.GHOST or ghost:
        args.append(GHOST_FLAG)
    else:
        args += [ENVIRONMENT_FLAG, policy.normalize(resolved)]
    if url:
        args += [URL_FLAG, url]
    if session.base_dir:
        args += [BASE_DIR_FLAG, session.base_dir]
    return args


def launcher_prefix() -> list[str]:
    """How this program is started again, from a checkout or from a built ``.exe``.

    PyInstaller sets ``sys.frozen`` and puts the real executable in ``sys.executable``; from a
    checkout the interpreter has to be asked to run the module. Returning a list keeps the
    command line an argv all the way down, so nothing has to be quoted, split or guessed.
    """
    if getattr(sys, "frozen", False):
        return [sys.executable]
    return [sys.executable, "-m", "phormi_desktop"]


def child_environment() -> dict[str, str]:
    """The environment a spawned window inherits.

    Carries :data:`phormi_desktop.notify.NO_DIALOG_VARIABLE`, because the child was started by a
    window that is already on screen: its refusal belongs in the bar that asked for it, not in a
    modal dialog stacked on top of that bar — and on a windowed ``.exe`` a dialog with nobody to
    dismiss it is a hang rather than a message.
    """
    environment = dict(os.environ)
    environment[NO_DIALOG_VARIABLE] = "1"
    return environment


def spawn(session: Session, command: Sequence[str], popen=None) -> bool:  # noqa: ARG001
    """Start another profile's process without waiting for it.

    ``popen`` is injectable so a test can assert the command line instead of running one. The
    child is detached: a Ghost window outlives the window that opened it, and closing a browser
    must not take a private session down with it.
    """
    import subprocess

    starter = popen or subprocess.Popen
    arguments = list(command)
    try:
        environment = child_environment()
        if os.name == "nt":
            starter(arguments, close_fds=True, env=environment,
                    creationflags=0x00000008)  # DETACHED_PROCESS
        else:
            starter(arguments, close_fds=True, env=environment, start_new_session=True)
        return True
    except OSError:
        return False
