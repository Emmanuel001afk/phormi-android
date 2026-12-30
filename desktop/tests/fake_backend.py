"""A recording backend, so browser behaviour can be tested without a webview.

Everything the browser asks of the operating system goes through :class:`FakeBackend`, which
records the call and answers with a predictable window. That makes the tests below assertions
about behaviour — what was opened, what was hidden, what was refused, what was deleted — rather
than assertions about pywebview, which needs a display and a real browser engine to run at all.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Optional, Sequence

from phormi_desktop import layout


@dataclass
class FakeWindow:
    index: int
    title: str
    url: Optional[str] = None
    html: Optional[str] = None
    rect: layout.Rect = field(default_factory=lambda: layout.Rect(0, 0, 0, 0))
    frameless: bool = False
    on_top: bool = False
    resizable: bool = True
    js_api: Any = None
    visible: bool = True
    focused: int = 0
    loads: list[str] = field(default_factory=list)
    html_loads: list[str] = field(default_factory=list)
    states: list[str] = field(default_factory=list)


class FakeBackend:
    """A stand-in for :class:`phormi_desktop.browser.Backend`."""

    def __init__(self, screen: tuple[int, int] = (1440, 900), renderer: Optional[str] = "edgechromium",
                 can_spawn: bool = True) -> None:
        self._screen = screen
        self._renderer = renderer
        self.can_spawn = can_spawn
        self.windows: list[FakeWindow] = []
        self.destroyed: list[FakeWindow] = []
        self.spawned: list[list[str]] = []
        self.started = False
        self.quit_called = False
        self.chrome_html = "<html><body>chrome</body></html>"
        self.open_request_handler = None
        self.download_manager = None
        self.opened_downloads = []
        self.page_tools = []
        self.page_position_result = None
        self.page_outline_result = None
        self.page_scroll_result = True
        self.copied_text = None
        self.external_urls = []
        self.split = (None, None)
        self.split_supported = True
        self.scripts_available = True
        self.scripts_enabled = True
        self.script_apply_success = True
        self.cleared_site_data = []

    # --- backend protocol -------------------------------------------------------------
    def clear_site_data(self, handle: Any) -> dict:
        self.cleared_site_data.append(handle)
        return {'ok': True, 'message': 'Site data cleared.'}

    def script_control_available(self) -> bool:
        return self.scripts_available

    def set_website_script_enabled(self, enabled: bool) -> bool:
        if not self.scripts_available or not self.script_apply_success:
            return False
        self.scripts_enabled = enabled
        return True

    def set_site_mode_resolver(self, resolver) -> None:
        self.site_mode_resolver = resolver

    def set_download_manager(self, manager) -> None:
        self.download_manager = manager

    def control_download(self, item_id, action) -> bool:
        self.download_manager.update(item_id, 0, 0,
                                     {'cancel': 'interrupted', 'pause': 'paused', 'resume': 'in_progress'}[action])
        return True

    def open_download(self, path, show_folder=False) -> bool:
        self.opened_downloads.append((path, show_folder))
        return True

    def set_shortcut_handler(self, handler) -> None:
        self.shortcut_handler = handler

    def focus_chrome(self, target) -> None:
        self.focused_chrome = target

    def set_open_request_handler(self, handler) -> None:
        self.open_request_handler = handler

    def renderer(self) -> Optional[str]:
        return self._renderer

    def screen(self) -> tuple[int, int]:
        return self._screen

    def control_html(self) -> str:
        return self.chrome_html

    def create_window(self, *, title: str, url: Optional[str] = None, html: Optional[str] = None,
                      js_api: Any = None, rect: layout.Rect, frameless: bool = False,
                      on_top: bool = False, resizable: bool = True) -> Any:
        window = FakeWindow(
            index=len(self.windows), title=title, url=url, html=html, rect=rect,
            frameless=frameless, on_top=on_top, resizable=resizable, js_api=js_api,
        )
        self.windows.append(window)
        return window

    def load_url(self, handle: Any, url: str) -> None:
        handle.url = url
        handle.title = ""
        handle.loads.append(url)

    def load_html(self, handle: Any, markup: str) -> None:
        handle.html = markup
        handle.html_loads.append(markup)

    def minimize(self, handle: Any) -> None:
        handle.states.append("minimize")

    def maximize(self, handle: Any) -> None:
        handle.states.append("maximize")

    def restore(self, handle: Any) -> None:
        handle.states.append("restore")

    def find_text(self, handle: Any, text: str) -> Optional[bool]:
        handle.states.append("find:" + text)
        return True

    def capture_preview(self, handle: Any) -> Optional[str]:
        return 'data:image/jpeg;base64,dGVzdA=='

    def page_text(self, handle: Any) -> Optional[str]:
        return "Page content for a test."

    def toggle_reader(self, handle: Any) -> Optional[str]:
        handle.states.append("reader")
        return "opened"

    def navigation(self, handle: Any, action: str) -> bool:
        handle.states.append(action)
        return True

    def page_tool(self, handle, operation, url='', x=0, y=0):
        self.page_tools.append((handle, operation, url, x, y))
        if operation == 'position': return self.page_position_result
        if operation == 'outline': return self.page_outline_result
        return self.page_scroll_result

    def copy_text(self, text):
        self.copied_text = text
        return True

    def open_external_url(self, url):
        self.external_urls.append(url)
        return True

    def current_url(self, handle: Any) -> Optional[str]:
        return handle.url

    def title_of(self, handle: Any) -> Optional[str]:
        return handle.title

    def set_title(self, handle: Any, title: str) -> None:
        handle.title = title

    def move(self, handle: Any, rect: layout.Rect) -> None:
        handle.rect = rect

    def focus(self, handle: Any) -> None:
        handle.focused += 1

    def supports_split(self) -> bool:
        return self.split_supported

    def set_split(self, left: Any, right: Any) -> None:
        self.split = (left, right)

    def hide(self, handle: Any) -> None:
        handle.visible = False

    def show(self, handle: Any) -> None:
        handle.visible = True

    def destroy(self, handle: Any) -> None:
        if handle in self.windows:
            self.windows.remove(handle)
        self.destroyed.append(handle)

    def spawn(self, command: Sequence[str]) -> bool:
        if not self.can_spawn:
            return False
        self.spawned.append(list(command))
        return True

    def run(self) -> None:
        self.started = True

    def quit(self) -> None:
        self.quit_called = True

    # --- assertions the tests lean on -------------------------------------------------
    def page_windows(self) -> list[FakeWindow]:
        """Every window that holds a page, start page included.

        Told apart from the bar by whether it was given a bridge rather than by whether it was
        loaded from markup. The start page is our own markup sitting in a page window, so "has html"
        stopped being the difference — and the difference that actually matters is which windows a
        remote site could reach Python from. Only the bar has one, because pywebview exposes
        ``js_api`` to every page a window ever loads.
        """
        return [window for window in self.windows if window.js_api is None]

    def chrome_window(self) -> Optional[FakeWindow]:
        for window in self.windows:
            if window.js_api is not None:
                return window
        return None
