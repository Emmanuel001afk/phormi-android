"""Host pywebview 6.2.1's separate WebView2 forms in one WinForms shell.

The shell is the *chrome* form. Website forms remain separate WebView2 instances without a
js_api; only their native WinForms parents change. All control operations are marshalled onto the
WinForms GUI thread. Profile selection and InPrivate are still handled by pywebview per process.
This adapter intentionally targets the pinned Windows backend, not other pywebview renderers.
"""
from __future__ import annotations

import threading
from typing import Any, Callable

from . import layout, shortcuts


class WindowsShell:
    def __init__(self) -> None:
        self.ready = threading.Event()
        self.form: Any = None
        self.chrome: Any = None
        self.pages: list[Any] = []
        self.panel = False
        self.error: Exception | None = None
        self.bar_height = layout.CHROME_HEIGHT
        self.panel_height = layout.PANEL_HEIGHT
        self._initialize_handlers: dict[int, Any] = {}
        self._split: tuple[Any, Any] = (None, None)
        self._resize_handler: Any = None
        self.shortcut_handler: Callable[[str], None] | None = None
        self._key_handlers: dict[int, Any] = {}

    def _invoke(self, fn: Callable[[], None]) -> None:
        from System import Action  # type: ignore  # imported only on Windows
        form = self.form
        if not form.InvokeRequired:
            fn()
            return
        # A synchronous WinForms Invoke can deadlock with pythonnet callbacks competing for
        # the GIL. BeginInvoke returns immediately; Event.wait releases the GIL while the UI
        # thread runs the delegate. Retain exceptions so failures are not silently swallowed.
        completed = threading.Event()
        errors: list[BaseException] = []
        def invoke_and_signal() -> None:
            try:
                fn()
            except BaseException as exc:
                errors.append(exc)
            finally:
                completed.set()
        delegate = Action(invoke_and_signal)
        form.BeginInvoke(delegate)
        if not completed.wait(20):
            raise TimeoutError("The Windows GUI thread did not respond")
        if errors:
            raise RuntimeError("Windows GUI operation failed") from errors[0]

    def attach_chrome(self, window: Any) -> None:
        try:
            from System.Drawing import Size  # type: ignore
            from System.Windows.Forms import FormBorderStyle, FormStartPosition, Screen  # type: ignore
            self.form = window.native
            self.chrome = self.form.webview

            def apply() -> None:
                form = self.form
                form.TopMost = False
                form.FormBorderStyle = FormBorderStyle.Sizable
                form.MaximizeBox = True
                form.MinimizeBox = True
                form.ShowInTaskbar = True
                form.MinimumSize = Size(480, 300)
                area = Screen.FromControl(form).WorkingArea
                form.Size = Size(min(1200, area.Width), min(850, area.Height))
                form.StartPosition = FormStartPosition.Manual
                form.Left = area.Left + max(0, (area.Width - form.Width) // 2)
                form.Top = area.Top + max(0, (area.Height - form.Height) // 2)
                from System.Windows.Forms import AnchorStyles, DockStyle  # type: ignore
                self.chrome.Dock = getattr(DockStyle, 'None')
                self.bar_height = max(1, int(layout.CHROME_HEIGHT * float(form.DeviceDpi) / 96.0))
                self.panel_height = int(layout.PANEL_HEIGHT * float(form.DeviceDpi) / 96.0)
                self.chrome.SetBounds(0, 0, form.ClientSize.Width, self.bar_height)
                self.chrome.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right
                def resize_pages(sender: Any, args: Any) -> None:
                    self._layout_pages()
                self._resize_handler = resize_pages
                form.ClientSizeChanged += resize_pages
                self._install_shortcuts(window, self.chrome)
                self._initialize_when_shown(window, form, self.chrome)

            self._invoke(apply)
        except Exception as exc:
            self.error = exc
            raise
        finally:
            self.ready.set()

    def attach_page(self, window: Any) -> None:
        if not self.ready.wait(20) or self.error:
            raise RuntimeError("The Windows browser shell could not start") from self.error
        # Called synchronously from pywebview's before_show on the WinForms thread. The
        # controller's async initialization has not completed yet, so its parent is final
        # before WebView2 creates the underlying browser controller.
        from System.Windows.Forms import AnchorStyles, FormBorderStyle, DockStyle  # type: ignore
        page = window.native

        def apply() -> None:
            page.TopMost = False
            page.TopLevel = False
            page.FormBorderStyle = getattr(FormBorderStyle, 'None')
            page.ShowInTaskbar = False
            page.Dock = getattr(DockStyle, 'None')
            self.form.Controls.Add(page)
            self.pages.append(page)
            page.SetBounds(0, self.bar_height, self.form.ClientSize.Width,
                           max(1, self.form.ClientSize.Height - self.bar_height))
            page.Anchor = AnchorStyles.Top | AnchorStyles.Left
            self._layout_pages()
            self._install_shortcuts(window, page.webview)
            self._initialize_when_shown(window, page, page.webview)
            self.chrome.BringToFront()
        self._invoke(apply)

    def set_split(self, left: Any, right: Any) -> None:
        self._split = (left, right)
        if self.form is not None:
            self._invoke(self._layout_pages)

    def _layout_pages(self) -> None:
        """Size both native child forms on the GUI thread, including after a window resize."""
        if self.form is None or self.form.IsDisposed:
            return
        width = max(2, self.form.ClientSize.Width)
        height = max(1, self.form.ClientSize.Height - self.bar_height)
        left, right = self._split
        try:
            left_page = left.native if left is not None else None
            right_page = right.native if right is not None else None
        except Exception:
            left_page = right_page = None
        split = left_page in self.pages and right_page in self.pages and left_page is not right_page
        mid = width // 2
        for page in self.pages:
            if page.IsDisposed:
                continue
            if split and page is left_page:
                page.SetBounds(0, self.bar_height, mid, height)
            elif split and page is right_page:
                page.SetBounds(mid, self.bar_height, width - mid, height)
            else:
                page.SetBounds(0, self.bar_height, width, height)

    def _install_shortcuts(self, window: Any, control: Any) -> None:
        # WebView2 forwards accelerator keys to KeyDown. Never call back into the WebView2
        # synchronously here: its browser process is blocked until this handler returns.
        def key_down(sender: Any, event: Any) -> None:
            action = shortcuts.action(int(event.KeyCode), bool(event.Control), bool(event.Shift), bool(event.Alt))
            callback = self.shortcut_handler
            if action and callback:
                event.Handled = True
                event.SuppressKeyPress = True
                threading.Thread(target=callback, args=(action,), daemon=True).start()
        self._key_handlers[id(window)] = key_down
        control.KeyDown += key_down

    def _initialize_when_shown(self, window: Any, form: Any, control: Any) -> None:
        # A WebView2 controller needs a visible, final HWND. Start it on the native Shown
        # event after the child is parented, rather than while the temporary Form is hidden.
        def initialize(sender: Any, args: Any) -> None:
            if control.CoreWebView2 is None:
                control.EnsureCoreWebView2Async(None)
        self._initialize_handlers[id(window)] = initialize
        form.Shown += initialize

    def set_panel(self, visible: bool) -> None:
        if self.panel == visible:
            return
        def apply() -> None:
            self.panel = visible
            # The tools overlay must fit even on a short or scaled Windows window. The
            # document uses its actual viewport height to keep the content scrollable.
            wanted = self.bar_height + (self.panel_height if visible else 0)
            self.chrome.Height = min(wanted, max(self.bar_height, self.form.ClientSize.Height))
            self.chrome.BringToFront()
        self._invoke(apply)

    def visibility(self, window: Any, visible: bool, focus: bool = False) -> None:
        def apply() -> None:
            page = window.native
            if page.IsDisposed:
                return
            if visible:
                if not page.Visible:
                    page.Show()
                page.BringToFront()
                self.chrome.BringToFront()
                if focus:
                    page.webview.Focus()
            else:
                if page.Visible:
                    page.Hide()
        self._invoke(apply)

    def forget(self, window: Any) -> None:
        def apply() -> None:
            page = window.native
            if page in self.pages:
                self.pages.remove(page)
            self._layout_pages()
            self._initialize_handlers.pop(id(window), None)
            self._key_handlers.pop(id(window), None)
        self._invoke(apply)
