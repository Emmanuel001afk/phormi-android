"""``python -m phormi_desktop`` — and, once packaged, ``PhormiDesktop.exe``.

The order of operations here is the part that is easy to get wrong, because the operating system's
webview has to be asked three things in a fixed sequence:

1. **Which webview arrived.** Resolved first, through :func:`phormi_desktop.platform.current_renderer`,
   because the answer decides whether a private window may exist at all.
2. **Whether this process may start.** A private session on a webview whose "private mode" clears
   the user's normal browsing is refused here, before a window is created, with the reason printed
   — not opened and then quietly downgraded.
3. **Where the website data goes.** Decided once per process and handed to ``webview.start``, which
   is the desktop version of the phone's one-process-per-profile rule.

Then windows are created, the GUI loop runs until they close, and only after it returns does a
private session erase its directory — while a window is alive the webview's own child process
still holds those files.
"""

from __future__ import annotations

import dataclasses
import sys
from pathlib import Path as FilePath
from typing import Optional, Sequence

from . import browser, default_browser, notify, policy, session as session_module
from .backend_pywebview import PyWebViewBackend
from .version import APP_NAME, DESCRIPTION, EXECUTABLE_NAME, VERSION

USAGE = f"""{APP_NAME} for desktop {VERSION}

{DESCRIPTION}

Usage:
  {EXECUTABLE_NAME}.exe [options] [address ...]

Options:
  --environment NAME   Open this named environment. Each environment keeps its own cookies,
                       logins and site data, in its own directory.
  --ghost              Open a private window. Runs in a process of its own, forgets its
                       directory when it closes, and never stores a tab list.
  --url ADDRESS        Open an address. May be given more than once.
  --base-dir PATH      Where profiles live. Defaults to this system's app-data folder.
  --restored           This window is a restored session, not a fresh one.
  --close-and-delete   Close this profile's own tabs and delete its directory, then exit.
  --renderer NAME      Decide capabilities as this webview instead of asking the system. One
                       flag with one meaning: it is how a machine without WebView2, a CI job and
                       the --capabilities report all ask "what if the webview were NAME".
  --capabilities       Report what this system's webview may be asked to do, then exit.
  --start-page PATH    Render the start page to PATH and exit. Proves a packaged build still has
                       one: a frozen bundle can lose a module and still answer --version.
  --version            Print the version and exit.
  --help               Print this and exit.

One window is one profile. A tab that belongs to another environment opens that environment's
own window rather than pretending to switch storage underneath a live one.
"""


def _report_capabilities(renderer: Optional[str]) -> int:
    """Say what a webview can do, in the same words the app uses when it refuses."""
    from . import platform as platform_policy

    caps = platform_policy.capabilities(renderer)
    lines = [
        f"{APP_NAME} for desktop {VERSION}",
        f"webview: {caps.webview_name}" + (f" ({caps.renderer})" if caps.renderer else ""),
        f"os-provided engine: {'yes' if platform_policy.is_os_provided(caps.renderer) else 'no'}",
        f"named environments: {'yes' if caps.profile_folders else 'no'}",
        f"private windows: {'yes' if caps.private_sessions else 'no'}",
        "isolation mechanism: " + ("profile folder" if caps.profile_folders else "none"),
    ]
    if caps.environment_reason():
        lines.append(f"why not environments: {caps.environment_reason()}")
    if caps.private_reason():
        lines.append(f"why not private: {caps.private_reason()}")
    notify.report("\n".join(lines), True)
    return 0


def take_renderer(arguments: list[str]) -> Optional[str]:
    """Pull ``--renderer NAME`` out of a command line, leaving the rest for the session.

    Taken out rather than read in place, because it is not a session flag: it decides which
    webview's answers the process reasons with, and it must not end up in the command line that
    spawns another profile's window.
    """
    for index, token in enumerate(arguments):
        if token == "--renderer" and index + 1 < len(arguments):
            name = arguments[index + 1]
            del arguments[index:index + 2]
            return name
        if token.startswith("--renderer="):
            name = token.split("=", 1)[1]
            del arguments[index]
            return name
    return None


def _render_start_page(arguments: list[str]) -> int:
    """Write the start page to a file, so a packaged binary can be proved to still have one.

    To a file rather than to stdout, because the packaged build is windowed and has no stdout: the
    smoke runner checks exit codes and effects on disk, never printed text. What this proves is
    *packaging* — that ``start_page.py`` and the palette it borrows from ``chrome.py`` survived into
    the bundle, which is exactly what a frozen build can silently lose while still answering
    ``--version`` from a module that was already imported.
    """
    from . import start_page as start_page_module

    destination: Optional[str] = None
    for index, token in enumerate(arguments):
        if token == "--start-page" and index + 1 < len(arguments):
            destination = arguments[index + 1]
            break
        if token.startswith("--start-page="):
            destination = token.split("=", 1)[1]
            break
    if not destination:
        notify.report("--start-page needs the file to write the page to.", False)
        return 1
    try:
        markup = start_page_module.start_page_html(environment=policy.DEFAULT)
        FilePath(destination).write_text(markup, encoding="utf-8")
    except OSError as error:
        notify.report(f"Phormi could not write {destination}: {error}", False)
        return 1
    return 0


def main(argv: Optional[Sequence[str]] = None) -> int:
    arguments = list(sys.argv[1:] if argv is None else argv)
    # The Windows association is deliberately a separate, exact command-line form. A link
    # must never become --ghost, --close-and-delete or another privileged application option.
    external_link = default_browser.LINK_FLAG in arguments
    if external_link:
        target = default_browser.link_target(arguments)
        if target is None:
            _say('Phormi could not open that web link.', False)
            return 1
        arguments = [session_module.URL_FLAG, target]
    override = take_renderer(arguments)
    if "--help" in arguments or "-h" in arguments:
        notify.report(USAGE, True)
        return 0
    if "--version" in arguments:
        notify.report(f"{APP_NAME} for desktop {VERSION}", True)
        return 0
    if "--capabilities" in arguments:
        return _report_capabilities(override)
    if "--start-page" in arguments:
        return _render_start_page(arguments)

    backend = PyWebViewBackend(session_module.parse_args(arguments))
    # Resolve the webview before anything is promised: without an override this is the call that
    # reads the screen geometry and, in doing so, publishes which platform module pywebview chose.
    renderer = override or backend.renderer()
    session = dataclasses.replace(backend.session, renderer=renderer, external_link=external_link)
    backend.session = session

    # An override is useful for capability reports and refusal smoke checks, but it must never
    # manufacture isolation on a live renderer that cannot provide it. Close-and-delete does
    # not start a renderer and remains independently guarded by the deletion policy.
    if override and not session.close_and_delete and not session_module.start_refusal(session):
        from . import platform as platform_policy
        actual = platform_policy.capabilities(backend.renderer())
        claimed = session.capabilities
        if ((claimed.profile_folders and not actual.profile_folders)
                or (claimed.private_sessions and not actual.private_sessions)):
            _say("Phormi could not verify the requested renderer's isolation. "
                 "Nothing was erased and normal browsing is unchanged.", False)
            return 1

    app = browser.Browser(backend, session)
    started = app.start()
    _say(started.message, started.ok)
    if not started.ok:
        return 1
    if session.close_and_delete:
        # Nothing was opened, so there is no GUI loop to run: the work is already done.
        return 0 if started.ok else 1

    backend.attach_to_first("closing", app.on_window_closing)
    try:
        backend.run()
    except Exception as exc:  # noqa: BLE001 - the user gets a sentence, not a traceback
        _say(f"{APP_NAME} could not start its webview window: {exc}", False)
        return 1

    finished = app.shutdown(destroy_windows=False)
    _say(finished.message, finished.ok)
    return 0 if finished.ok else 1


def _say(message: Optional[str], ok: bool) -> None:
    """Tell the user what happened, on the console if there is one and in a dialog if not.

    Deliberately not written to a log file: a log inside the profile directory is a record of the
    session, and a log outside it is a record that outlives the thing it describes. A private
    window's closing report — "the private session was forgotten", or the sentence saying it could
    not be — exists only as this message, which is why :mod:`phormi_desktop.notify` treats
    reaching the user as the job rather than printing as the job.
    """
    notify.report(message, ok)


def run(argv: Optional[Sequence[str]] = None) -> int:
    """``main``, with nothing allowed to escape as a traceback.

    A windowed build has nowhere to print one, and the packager's own fallback for an unhandled
    exception is a modal dialog — a hang rather than a message, and one that cannot be declined
    from the outside because it is not this app's dialog. So the last frame of the program reports
    through the same channel as every other sentence and exits 1: a bug still reaches the user as
    words, and a build still gets a verdict instead of a process that never ends.
    """
    try:
        return main(argv)
    except SystemExit:
        raise
    except Exception as exc:  # noqa: BLE001 - a sentence, not a traceback and not a dialog
        _say(f"{APP_NAME} stopped on an error nothing caught: {exc!r}", False)
        return 1


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(run())
