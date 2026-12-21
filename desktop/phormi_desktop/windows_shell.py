"""Host pywebview 6.2.1's separate WebView2 forms in one WinForms shell.

The shell is the *chrome* form. Website forms remain separate WebView2 instances without a
js_api; only their native WinForms parents change. All control operations are marshalled onto the
WinForms GUI thread. Profile selection and InPrivate are still handled by pywebview per process.
This adapter intentionally targets the pinned Windows backend, not other pywebview renderers.
"""
from __future__ import annotations

import threading
from typing import Any, Callable

from . import layout


class WindowsShell:
    def __init__(self) -> None:
        self.ready = threading.Event()
        self.form: Any = None
        self.chrome: Any = None
        self.pages: list[Any] = []
        self.panel = False
        self.error: Exception | None = None
        self._resize_handler: Any = None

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
        print('DIAGNOSTIC attaching chrome', flush=True)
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
                from System.Windows.Forms import DockStyle  # type: ignore
                self.chrome.Dock = getattr(DockStyle, 'None')
                self._resize_handler = lambda sender, args: self._layout()
                form.Resize += self._resize_handler
                self._layout()

            self._invoke(apply)
            print('DIAGNOSTIC chrome attached', flush=True)
        except Exception as exc:
            self.error = exc
            raise
        finally:
            self.ready.set()

    def attach_page(self, window: Any) -> None:
        print('DIAGNOSTIC attaching page', flush=True)
        if not self.ready.wait(20) or self.error:
            raise RuntimeError("The Windows browser shell could not start") from self.error
        # WebView2's controller must be initialized before its host form is reparented;
        # reparenting during EnsureCoreWebView2Async can prevent navigation from completing.
        if not window.events.loaded.wait(30):
            raise RuntimeError("WebView2 did not finish loading the page before embedding")
        from System.Windows.Forms import FormBorderStyle, DockStyle  # type: ignore
        page = window.native

        def apply() -> None:
            page.Hide()
            page.TopMost = False
            page.TopLevel = False
            page.FormBorderStyle = getattr(FormBorderStyle, 'None')
            page.ShowInTaskbar = False
            page.Dock = getattr(DockStyle, 'None')
            self.form.Controls.Add(page)
            self.pages.append(page)
            self._layout()
            page.Show()
            self.chrome.BringToFront()
        self._invoke(apply)
        print('DIAGNOSTIC page attached', flush=True)

    def _layout(self) -> None:
        print('DIAGNOSTIC layout begin', flush=True)
        width = self.form.ClientSize.Width
        height = self.form.ClientSize.Height
        scale = float(self.form.DeviceDpi) / 96.0
        bar = max(1, int(layout.CHROME_HEIGHT * scale))
        chrome_height = min(height, bar + (int(layout.PANEL_HEIGHT * scale) if self.panel else 0))
        print('DIAGNOSTIC set chrome bounds', flush=True)
        self.chrome.SetBounds(0, 0, width, chrome_height)
        print('DIAGNOSTIC chrome bounds set', flush=True)
        for page in self.pages:
            if not page.IsDisposed:
                page.SetBounds(0, bar, width, max(1, height - bar))
        self.chrome.BringToFront()
        print('DIAGNOSTIC layout end', flush=True)

    def set_panel(self, visible: bool) -> None:
        def apply() -> None:
            print('DIAGNOSTIC panel apply', flush=True)
            self.panel = visible
            self._layout()
        print('DIAGNOSTIC panel invoke', flush=True)
        self._invoke(apply)
        print('DIAGNOSTIC panel done', flush=True)

    def visibility(self, window: Any, visible: bool, focus: bool = False) -> None:
        def apply() -> None:
            page = window.native
            if page.IsDisposed:
                return
            if visible:
                page.Show()
                page.BringToFront()
                self.chrome.BringToFront()
                if focus:
                    page.webview.Focus()
            else:
                page.Hide()
        self._invoke(apply)

    def forget(self, window: Any) -> None:
        def apply() -> None:
            page = window.native
            if page in self.pages:
                self.pages.remove(page)
        self._invoke(apply)
