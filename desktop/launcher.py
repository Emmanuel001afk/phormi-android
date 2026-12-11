"""The entry point of the packaged ``PhormiDesktop.exe`` — and only of that.

``python -m phormi_desktop`` runs :mod:`phormi_desktop.__main__` directly; this file is what
PyInstaller is told to bundle instead, because a packager runs the script it is given as a
top-level ``__main__`` module **with no parent package**. Pointed at the package's own
``__main__.py``, that makes its first relative import impossible:

    ImportError: attempted relative import with no known parent package

which is exactly what the packaged binary did on a Windows runner while the same source, unfrozen,
answered every question correctly. An entry script that lives *outside* the package imports it by
name, and the package keeps using relative imports the way a package should.

It is also the one place that can catch a failure to import the package at all. The frame that
reports an import error cannot live in the module that failed to import, and in a windowed build an
unhandled exception has nowhere to go: there is no console for it, and the packager's own fallback
is a dialog that waits for a person. So this catches it, writes it where the smoke runner will find
it, and exits 1 — a verdict rather than a process that never ends.
"""

from __future__ import annotations

import sys
import traceback
from typing import Optional, Sequence


def run_argv(argv: Optional[Sequence[str]] = None) -> int:
    """Run the app with explicit ``argv``, through the same entry point the bundle uses.

    A test cannot set the command line of a process that has been packaged and is not on this
    machine, so this is the seam that lets the packaged entry point be asked the very questions the
    packaged binary will be asked — without packaging anything. ``main`` is this, with ``argv``
    left to the real command line.
    """
    try:
        from phormi_desktop.__main__ import run
    except BaseException as exc:  # noqa: BLE001 - a windowed build must not raise
        sys.stderr.write(f"PhormiDesktop could not start: {exc!r}\n")
        sys.stderr.write(traceback.format_exc())
        sys.stderr.flush()
        return 1
    return run(argv)


def main() -> int:
    """Import the app and run it, turning any failure into an exit code and a sentence."""
    return run_argv()


if __name__ == "__main__":
    raise SystemExit(main())
