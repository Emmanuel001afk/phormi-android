"""The one place the desktop build's name and version live.

Read by the package, by ``pyproject.toml``'s build, by the PyInstaller spec and by the ``.exe``'s
own ``--version``, so a release cannot end up with two numbers on it.
"""

from __future__ import annotations

APP_NAME = "Phormi"
EXECUTABLE_NAME = "PhormiDesktop"
VERSION = "1.0.0"
DESCRIPTION = "Phormi for desktop: tabbed browsing with named environments and private windows, rendered through the operating system's webview."
HOMEPAGE = "https://github.com/Emmanuel001afk/phormi-android"
