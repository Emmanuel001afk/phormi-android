"""Which webview the operating system handed us, and what that webview may be asked to do.

Phormi for Android runs on the system WebView: Chromium that the platform provides and updates,
not a browser engine the app carries. This module is the desktop half of that same idea —
pywebview does not draw anything itself, it asks the OS for its webview, and which one arrives
decides what Phormi may promise. The names below are the strings pywebview's own platform
modules publish as ``renderer`` (``webview/platforms/*.py``), and every capability is a fact
read out of those modules rather than assumed:

``edgechromium``  Windows — WebView2, the evergreen Chromium runtime Windows 10/11 ship.
                  Per-profile storage: ``props.UserDataFolder = cache_dir``
                  (``platforms/edgechromium.py:79``).
                  In-private: ``props.set_IsInPrivateModeEnabled(...)`` (same file, line 81).
``gtkwebkit2``    Linux — WebKitGTK from the distribution. Per-profile storage:
                  ``WebsiteDataManager(base_data_directory=storage_path, ...)``
                  (``platforms/gtk.py:168``). Private: ``WebContext.new_ephemeral()``
                  (``platforms/gtk.py:158``) — and note the ``if/elif``: an ephemeral context
                  *replaces* the folder, so one process is either private or named, never both.
``wkwebview``     macOS — WKWebView. It uses ``WKWebsiteDataStore.defaultDataStore()``
                  (``platforms/cocoa.py:626``) and ignores ``storage_path`` entirely, so there
                  is no per-environment folder. Its "private mode" then clears *every* website
                  data type from that shared default store (``platforms/cocoa.py:632-644``, with
                  the library's own comment that the non-persistent store "preserves cookies for
                  some unknown reason"). That is the exact failure Phormi for Android removed in
                  its Ghost pass — a private window that logs the user out of their normal
                  browsing — so a private session is refused on this renderer instead.
``mshtml``        The legacy Windows fallback (IE Trident). It reads neither ``storage_path``
                  nor ``private_mode``, so it can hold no separate profile and no private
                  session: the desktop equivalent of an Android release too old for
                  ``WebView.setDataDirectorySuffix``.
``qt`` / ``cef``  QtWebEngine and CEF. Both carry their own Chromium, which is the one thing
                  this app must not do — bundling an engine is what makes Electron's 200 MB
                  install and its own update channel. They are never selected.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Optional

EDGECHROMIUM = "edgechromium"
GTKWEBKIT2 = "gtkwebkit2"
WKWEBVIEW = "wkwebview"
MSHTML = "mshtml"
QT = "qt"
CEF = "cef"

#: Renderers that can give one environment storage of its own.
PROFILE_FOLDER_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2})

#: Renderers whose private mode is actually private: session-only storage that does not touch,
#: and is not touched by, the profile the user browses normally.
PRIVATE_RENDERERS = frozenset({EDGECHROMIUM, GTKWEBKIT2})

#: Renderers that ship their own browser engine. Never used: the whole point is the OS's webview.
BUNDLED_ENGINE_RENDERERS = frozenset({QT, CEF})

#: What the user calls each webview, for sentences that have to name one.
WEBVIEW_NAMES = {
    EDGECHROMIUM: "WebView2",
    GTKWEBKIT2: "WebKitGTK",
    WKWEBVIEW: "WKWebView",
    MSHTML: "the legacy Windows webview (MSHTML)",
    QT: "QtWebEngine",
    CEF: "CEF",
}


@dataclass(frozen=True)
class Capabilities:
    """What this system's webview can be asked to do.

    Two questions, asked separately because they have separate answers and separate refusals:
    can each named environment hold its own cookies and site data, and can a private session be
    private without touching the profile the user browses normally.
    """

    renderer: Optional[str]
    profile_folders: bool
    private_sessions: bool

    @property
    def webview_name(self) -> str:
        return WEBVIEW_NAMES.get(self.renderer or "", "the system webview")

    def environment_reason(self) -> Optional[str]:
        """Why named environments cannot be honoured, or ``None`` when they can."""
        if self.profile_folders:
            return None
        if self.renderer == WKWEBVIEW:
            return (
                f"{self.webview_name} keeps one website data store for the whole system user and "
                "gives an app no folder of its own, so every environment would share the same "
                "cookies and logins. Phormi will not offer a choice it cannot honour."
            )
        return (
            f"{self.webview_name} cannot hold separate storage per profile, so there is only one "
            "environment. Phormi will not offer a choice it cannot honour."
        )

    def private_reason(self) -> Optional[str]:
        """Why a private session cannot be honest here, or ``None`` when it can."""
        if self.private_sessions:
            return None
        if self.renderer == WKWEBVIEW:
            return (
                f"{self.webview_name}'s private mode clears the website data of the store your "
                "normal browsing uses, so a private window would log you out of everything else. "
                "Nothing was erased and normal browsing is unchanged."
            )
        return (
            f"{self.webview_name} cannot give a private window storage of its own, so it would "
            "share your normal browsing's cookies and logins — or erase them. Nothing was erased "
            "and normal browsing is unchanged."
        )


def capabilities(renderer: Optional[str]) -> Capabilities:
    """What the renderer pywebview reported can do.

    ``None`` — no webview at all, which is what a Windows machine without the WebView2 runtime
    looks like before pywebview falls back — is treated as the weakest case rather than guessed
    at, because both answers here decide whether a promise is made to the user.
    """
    name = (renderer or "").strip().lower() or None
    return Capabilities(
        renderer=name,
        profile_folders=name in PROFILE_FOLDER_RENDERERS,
        private_sessions=name in PRIVATE_RENDERERS,
    )


def current_renderer(probe: bool = True) -> Optional[str]:
    """The renderer pywebview chose, or ``None`` when it cannot be known yet.

    Read from the library rather than from the operating system's name: what matters is which
    platform module is actually driving the windows. ``webview.renderer`` is set once
    ``webview.start`` has run (``webview/__init__.py:248-249``), which is too late — a private
    window has to be refused *before* anything is handed to the webview, and ``start`` is what
    takes ``private_mode``. So with ``probe`` the renderer is resolved the way the library itself
    resolves it lazily: reading ``webview.screens`` calls ``initialize()`` and publishes
    ``webview.renderer`` (``webview/__init__.py:513-518``), and every platform's ``setup_app()``
    is idempotent, so ``start`` doing it again is a no-op. The probe also returns the screen
    geometry the layout needs, which is why the entry point reads screens first anyway.
    """
    try:  # pragma: no cover - exercised on a machine with a webview installed
        import webview
    except Exception:
        return None
    name = getattr(webview, "renderer", None)
    if name is None and probe:
        try:  # pragma: no cover
            _ = webview.screens
        except Exception:
            return None
        name = getattr(webview, "renderer", None)
        if name is None:
            # Some proxy_tools versions expose screens through a module proxy whose renderer
            # attribute remains stale even though initialize() resolved the GUI. Ask pywebview's
            # own idempotent resolver, rather than guessing from the OS or an override.
            try:
                from webview.guilib import initialize
                name = getattr(initialize(), "renderer", None)
            except Exception:
                return None
    return name


def is_os_provided(renderer: Optional[str]) -> bool:
    """Whether this renderer is the operating system's webview rather than a bundled engine."""
    name = (renderer or "").strip().lower()
    return name not in BUNDLED_ENGINE_RENDERERS and name in WEBVIEW_NAMES
