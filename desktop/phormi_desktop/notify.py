"""How a sentence reaches the user when there may be no console to print it on.

A browser ``.exe`` is built windowed, because a terminal flashing open every time somebody
double-clicks a shortcut is not a browser. That has a consequence worth designing for rather than
discovering: the refusals this app exists to make — "a private window would log you out of
everything else, so nothing was erased" — are printed text, and windowed Windows builds have
nowhere to print. A refusal nobody can read is indistinguishable from a crash.

So a report goes to the first destination that exists:

1. the console, when there is one (a terminal, a redirected pipe, ``--capabilities`` in CI);
2. the operating system's own message dialog, when there is not;
3. nothing, when the platform has no dialog either — and the caller still gets the exit code.

The dialog is Windows-only because that is the only platform where a windowed build has no
stdout; GTK and Cocoa builds keep a terminal, and this module does not pretend otherwise.

And it is offered only to a person. A modal dialog nobody is going to click is not a message, it
is a hang — so a caller that started this process in order to read its exit code sets
:data:`NO_DIALOG_VARIABLE` and says so. Two callers do: another Phormi window, whose own chrome
bar is where the answer belongs rather than under a dialog stacked on top of it, and the build's
smoke runner, whose CI machine has no interactive desktop at all. The variable is read rather
than a window handle guessed at, because "is somebody watching this screen" is not a question a
process can answer reliably — and a wrong guess in the unsafe direction is a build that hangs
for six hours instead of one that fails.
"""

from __future__ import annotations

import os
import sys
from typing import Callable, Optional

#: What a native dialog looks like to the caller: ``(title, message, error) -> None``.
Presenter = Callable[[str, str, bool], None]

TITLE = "Phormi"

#: Set by a caller that reads this process's exit code instead of watching its screen.
NO_DIALOG_VARIABLE = "PHORMI_NO_DIALOG"

#: Values that mean "no, do show it", so an empty or disabled variable does not suppress anything.
OFF_VALUES = ("", "0", "false", "no", "off")


def dialog_suppressed() -> bool:
    """Whether the caller said there is nobody to click the dialog away."""
    return os.environ.get(NO_DIALOG_VARIABLE, "").strip().lower() not in OFF_VALUES

#: ``MB_ICONERROR`` / ``MB_ICONINFORMATION`` / ``MB_SETFOREGROUND`` / ``MB_TOPMOST``.
MB_ICONERROR = 0x10
MB_ICONINFORMATION = 0x40
MB_SETFOREGROUND = 0x10000
MB_TOPMOST = 0x40000


def windows_dialog(title: str, message: str, error: bool) -> None:
    """Show the operating system's own message box. Raises when it cannot."""
    import ctypes  # noqa: PLC0415 - only Windows ever gets here

    flags = MB_SETFOREGROUND | MB_TOPMOST | (MB_ICONERROR if error else MB_ICONINFORMATION)
    ctypes.windll.user32.MessageBoxW(0, message, title, flags)  # type: ignore[attr-defined]


def writable(stream) -> bool:
    """Whether a stream exists and can actually be written to.

    A windowed PyInstaller build leaves ``sys.stdout`` as ``None`` on some versions and as a
    stub that raises on others, so both are checked instead of assumed.
    """
    if stream is None:
        return False
    try:
        stream.write("")
        stream.flush()
        return True
    except Exception:  # noqa: BLE001 - a stream that cannot be written is not a destination
        return False


def report(message: Optional[str], ok: bool = True, presenter: Optional[Presenter] = None,
           dialog_allowed: bool = True) -> bool:
    """Tell the user something. Returns whether it reached them.

    ``presenter`` is injectable so the fallback order can be tested without a window, and
    ``dialog_allowed`` lets a caller that already has a user interface on screen keep the report
    in that interface instead of stacking a dialog on top of it. A caller that started this
    process to read its exit code sets :data:`NO_DIALOG_VARIABLE` for the same reason from the
    other side.
    """
    if not message:
        return False
    text = message.rstrip()
    stream = sys.stdout if ok else sys.stderr
    if writable(stream):
        try:
            stream.write(text + "\n")
            stream.flush()
            return True
        except Exception:  # noqa: BLE001 - fall through to the dialog
            pass
    if not dialog_allowed or dialog_suppressed() or sys.platform != "win32":
        return False
    show = presenter or windows_dialog
    try:
        show(TITLE, text, not ok)
        return True
    except Exception:  # noqa: BLE001 - nothing left to try; the exit code still says it failed
        return False
