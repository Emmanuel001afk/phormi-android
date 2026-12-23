# -*- mode: python ; coding: utf-8 -*-
"""PyInstaller spec for PhormiDesktop.exe — the desktop replica of the Android browser.

One file, on purpose. ``--onefile`` is what makes the deliverable an ``.exe`` somebody can copy
to a machine and run, rather than a folder of DLLs with a launcher in it; the cost is a few
hundred milliseconds of extraction at start-up, which a browser pays once.

What has to be collected by hand, and why:

``collect_data_files('webview')``  pywebview ships JavaScript it injects into every page
    (``webview/js``) plus the WebView2 interop assemblies under ``webview/lib``. The library
    publishes its own hook (``webview/__pyinstaller/hook-webview.py``) which PyInstaller picks up
    through the ``pyinstaller40`` entry point, so this is a belt-and-braces copy of the same
    datas rather than the only thing standing between a working build and a blank window.
``collect_submodules('webview')``  the platform modules (``winforms``, ``edgechromium``,
    ``mshtml``) are imported by name at run time, so a frozen build cannot see the imports and
    would leave them out — the app would start and then have no webview to start.
``clr`` / ``pythonnet``  what talks to WebView2 through WinForms on Windows.
Excludes  Qt, GTK, Tk and anything numeric: a bundled browser engine or UI toolkit is exactly
    what this app must not carry, and each one adds tens of megabytes to the file.

``console=False`` because a browser must not open a terminal. That decision is paid for in
``phormi_desktop/notify.py``, which shows the operating system's own dialog when there is no
stdout — a refusal the user cannot read is indistinguishable from a crash. The consequence for CI
is that the packaged binary is smoke-tested by exit code and by what it did to the filesystem,
never by what it printed; see ``build_exe.py``.

The script handed to ``Analysis`` is ``launcher.py`` rather than ``phormi_desktop/__main__.py``.
PyInstaller runs it as a top-level module with no parent package, so the package's own relative
imports would fail inside the bundle while working perfectly outside it — the packaged binary would
answer nothing at all, not even ``--version``, and would look hung rather than broken.
"""

import os

from PyInstaller.utils.hooks import collect_data_files, collect_submodules

HERE = os.path.abspath(SPECPATH)
ICON = os.path.join(HERE, "assets", "phormi.ico")

datas = collect_data_files("webview") + [(os.path.join(HERE, "third_party", "pywebview-LICENSE.txt"), "licenses")]
hiddenimports = collect_submodules("webview") + collect_submodules("phormi_desktop") + [
    "clr",
    "pythonnet",
    "proxy_tools",
    "typing_extensions",
    "bottle",
]

analysis = Analysis(
    # launcher.py, and not the package's own __main__.py: a packager runs the script it is given
    # as a top-level module with no parent package, so the package's relative imports cannot work
    # inside the bundle however well they work outside it. See desktop/launcher.py.
    [os.path.join(HERE, "launcher.py")],
    pathex=[HERE],
    binaries=[],
    datas=datas,
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[
        "tkinter",
        "matplotlib",
        "numpy",
        "pandas",
        "scipy",
        "PIL",
        "PyQt5",
        "PyQt6",
        "PySide2",
        "PySide6",
        "PyGObject",
        "gi",
        "unittest",
        "pydoc",
        "doctest",
    ],
    noarchive=False,
)

pyz = PYZ(analysis.pure)

exe = EXE(
    pyz,
    analysis.scripts,
    analysis.binaries,
    analysis.datas,
    [],
    name="PhormiDesktop",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    runtime_tmpdir=None,
    console=False,
    # True, and it is the same rule as console=False seen from the other side. A windowed build
    # has no console, so the packager's fallback for an unhandled exception is a modal dialog
    # that waits for a person -- which on a machine with nobody at the keyboard is not a
    # message but a hang, and it is not reachable by PHORMI_NO_DIALOG because the dialog is
    # PyInstaller's rather than ours. With this, an exception becomes a non-zero exit and its
    # text on stderr, which the smoke runner captures and reports.
    disable_windowed_traceback=True,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=ICON if os.path.exists(ICON) else None,
)
