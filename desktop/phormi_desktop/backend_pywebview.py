"""The real adapter: :class:`phormi_desktop.browser.Backend` over pywebview.

This is the only module in the package that imports ``webview``, and it is imported only when a
window is actually opened. Everything that decides anything — which environment a tab belongs to,
what a delete costs, when a private session may start — lives in modules that need no display,
which is why the desktop suite runs on a headless CI job.

Three facts about pywebview 6.2.1 shaped this file, all read out of the library rather than
assumed:

**Windows must exist before ``start``.** ``webview.start`` raises ``WebViewException('You must
create a window first before calling this function.')`` when ``windows`` is empty
(``webview/__init__.py:242-243``). So the chrome bar and the first page are created first, and
``run`` comes last.

**The renderer is published only once the GUI is resolved.** ``webview.start`` sets
``renderer = guilib.renderer`` (``webview/__init__.py:248-249``) — too late to refuse a private
window before handing it ``private_mode``. But reading ``webview.screens`` does the same thing
lazily (``webview/__init__.py:512-521``), and every platform's ``setup_app()`` is idempotent
(``platforms/winforms.py:760-768`` guards on ``_already_set_up_app``, ``platforms/gtk.py:751-757``
on ``_app``, ``platforms/cocoa.py:1400`` does nothing), so resolving it early is free and
``start`` repeating it is a no-op. That resolution is :func:`phormi_desktop.platform.current_renderer`.

**Geometry calls block until a window is shown.** ``move``, ``resize``, ``show``, ``hide``,
``destroy`` and ``set_title`` are wrapped in ``_shown_call``, which waits up to 20 s on the
``shown`` event and then raises ``WebViewException('Main window failed to start')``
(``webview/window.py:32-56``). Calling them from the main thread before ``start`` would therefore
hang for twenty seconds per call and then fail. Each window here keeps a queue of pending
operations and flushes it from its own ``shown`` handler — the browser can lay itself out before
anything is on screen, and the layout arrives the moment it can.
"""

from __future__ import annotations

import os
import json
import base64
import subprocess
import sys
import threading
from uuid import uuid4
from typing import Any, Callable, Optional, Sequence

from . import chrome, layout, platform as platform_policy, reader, session as session_module, site_mode

#: ``DETACHED_PROCESS``: a spawned profile window outlives the window that opened it, and closing
#: a browser must not take a private session down with it.
DETACHED_PROCESS = 0x00000008


class _Managed:
    """A pywebview window plus the operations that have to wait for it to be shown."""

    def __init__(self, window: Any) -> None:
        self.window = window
        self.pending: list[Callable[[], None]] = []
        self.ready = threading.Event()
        self.closed = False
        self.html_loading = False
        self._pending_lock = threading.Lock()
        self._shown_lock = threading.Lock()
        self._shown_started = False

    def act(self, operation: Callable[[], None]) -> None:
        with self._pending_lock:
            ready = self.ready.is_set()
            if not ready:
                self.pending.append(operation)
        if ready:
            operation()

    def flush(self) -> None:
        # Do not publish ready until every pre-show command has run. Otherwise a tab switch or
        # navigation racing startup can execute immediately, only for an older queued hide/show
        # to run afterward and leave the selected page invisible. Commands added while flushing
        # stay in FIFO order. Never hold the lock while calling WinForms.
        while True:
            with self._pending_lock:
                if not self.pending:
                    self.ready.set()
                    return
                queued, self.pending = self.pending, []
            for operation in queued:
                try:
                    operation()
                except Exception:  # noqa: BLE001 - one failed action must not strand the queue
                    continue


class PyWebViewBackend:
    """Asks the operating system's webview to do the browser's bidding."""

    def __init__(self, session: session_module.Session, debug: bool = False,
                 module: Any = None) -> None:
        self.session = session
        self.debug = debug
        self._webview = module
        self._managed: dict[int, _Managed] = {}
        self._lock = threading.Lock()
        self._quit_lock = threading.Lock()
        self._quit_done = threading.Event()
        self._quit_done.set()
        self._shell = None
        if sys.platform == "win32" and session.renderer == "edgechromium":
            from .windows_shell import WindowsShell
            self._shell = WindowsShell()
        self._control: Optional[_Managed] = None
        self._open_request_handler: Optional[Callable[[Any, str], None]] = None
        self._shortcut_handler: Optional[Callable[[str], None]] = None
        self._downloads = None
        self._site_mode_resolver: Optional[Callable[[str], str]] = None
        self._download_operations: dict[str, tuple] = {}
        self._download_picker = None  # integration injection; production always uses native Save As
        self._website_script_enabled = True
        self._clear_site_data_lock = threading.Lock()

    # --- import ---------------------------------------------------------------------
    @property
    def webview(self) -> Any:
        """The pywebview module, imported on first use.

        Importing it is what pulls in pythonnet and WinForms on Windows, PyObjC on macOS and GTK
        on Linux, so it is deliberately not done at module scope: a machine without a webview
        should get Phormi's sentence about it, not a traceback.
        """
        if self._webview is None:
            import webview as module  # noqa: PLC0415 - imported here on purpose

            self._webview = module
        return self._webview

    # --- backend protocol ------------------------------------------------------------
    def script_control_available(self) -> bool:
        # The entry point resolves the renderer after constructing this backend. Initialize
        # the shell here as well as in create_window so a saved policy is set *before* any
        # restored tab starts its first navigation.
        if self._shell is None and sys.platform == 'win32' and self.session.renderer == 'edgechromium':
            from .windows_shell import WindowsShell
            self._shell = WindowsShell()
        return self._shell is not None

    def set_website_script_enabled(self, enabled: bool) -> bool:
        if not self._shell or type(enabled) is not bool:
            return False
        if self._shell.form is None:
            self._website_script_enabled = enabled
            return True
        with self._lock:
            pages = [managed for managed in self._managed.values() if managed is not self._control]
        def apply() -> None:
            applied = []
            try:
                for managed in pages:
                    native = managed.window.native
                    if native is None or native.IsDisposed or native.webview.CoreWebView2 is None:
                        continue  # on_webview_ready applies the policy before its first navigation
                    settings = native.webview.CoreWebView2.Settings
                    applied.append((settings, bool(settings.IsScriptEnabled)))
                    settings.IsScriptEnabled = enabled
                self._website_script_enabled = enabled
            except Exception:
                for settings, old in reversed(applied):
                    try:
                        settings.IsScriptEnabled = old
                    except Exception:
                        pass
                raise
        try:
            self._shell._invoke(apply)
            return True
        except Exception:
            return False

    def clear_site_data(self, handle: Any) -> dict:
        """Clear this WebView2 profile's site data and wait for the native completion."""
        managed = self._managed_for(handle)
        if not self._shell or not managed or managed is self._control:
            return {'ok': False, 'message': 'Site-data clearing requires an open Windows WebView2 page.'}
        if not self._clear_site_data_lock.acquire(blocking=False):
            return {'ok': False, 'message': 'A site-data clearing request is still in progress.'}
        done = threading.Event()
        gate = threading.Lock()
        result: list[bool] = []
        def finish(ok: bool) -> None:
            with gate:
                if result:
                    return
                result.append(ok)
                self._clear_site_data_lock.release()
                done.set()
        def begin() -> None:
            try:
                from System import Action  # type: ignore
                from Microsoft.Web.WebView2.Core import CoreWebView2BrowsingDataKinds  # type: ignore
                native = managed.window.native
                if native is None or native.IsDisposed or native.webview.CoreWebView2 is None:
                    finish(False)
                    return
                profile = native.webview.CoreWebView2.Profile
                task = profile.ClearBrowsingDataAsync(CoreWebView2BrowsingDataKinds.AllSite)
                def completed() -> None:
                    try:
                        task.GetAwaiter().GetResult()
                        finish(True)
                    except Exception:
                        finish(False)
                task.GetAwaiter().OnCompleted(Action(completed))
            except Exception:
                finish(False)
        try:
            self._shell._invoke(begin)
        except TimeoutError:
            # The GUI delegate may still execute. Keep the lock until its completion callback.
            return {'ok': False, 'message': 'Could not confirm whether clearing started. It may still complete; do not retry yet.'}
        except Exception:
            finish(False)
        if not done.wait(30):
            return {'ok': False, 'message': 'Clearing is still in progress or could not be confirmed. Do not retry yet.'}
        return {'ok': result[0], 'message': ('WebView2 site data was cleared for this environment. Open pages may recreate it.'
                if result[0] else 'WebView2 did not confirm site-data clearing. No complete removal is claimed.')}

    def set_site_mode_resolver(self, resolver: Callable[[str], str]) -> None:
        self._site_mode_resolver = resolver

    def _apply_site_mode(self, managed: _Managed, engine: Any, args: Any) -> None:
        if managed is self._control or self._site_mode_resolver is None:
            return
        try:
            default = engine._phormi_default_user_agent
            choice = self._site_mode_resolver(str(args.Uri))
            wanted = site_mode.mobile_user_agent(default) if choice == "mobile" else default
            settings = engine.webview.CoreWebView2.Settings
            if str(settings.UserAgent or '') != wanted:
                settings.UserAgent = wanted
        except Exception:  # noqa: BLE001 - unsupported renderers must not break navigation
            return

    def _apply_request_user_agent(self, managed: _Managed, engine: Any, args: Any) -> None:
        if managed is self._control or self._site_mode_resolver is None:
            return
        try:
            url = str(args.Request.Uri).lower()
            if url.startswith(('http://', 'https://')):
                user_agent = str(engine.webview.CoreWebView2.Settings.UserAgent or '')
                if user_agent:
                    # NavigationStarting changes the JS user agent for the next navigation,
                    # but the current main request was already created. Override its header
                    # before it is sent, including subresources of the current page.
                    args.Request.Headers.SetHeader('User-Agent', user_agent)
        except Exception:  # noqa: BLE001 - a non-HTTP or disposed request needs no override
            return

    def set_download_manager(self, manager: Any) -> None:
        self._downloads = manager

    def _download_start(self, managed: _Managed, engine: Any, sender: Any, args: Any, upstream: Any) -> None:
        if self._download_picker is None:
            upstream(engine, sender, args)
        else:
            self._download_picker(args)
        if args.Cancel or self._downloads is None:
            return
        operation = args.DownloadOperation
        def number(value: Any) -> int:
            try:
                return max(0, int(value or 0))
            except (TypeError, ValueError, OverflowError):
                return 0
        item_id = self._downloads.begin(str(args.ResultFilePath), str(operation.Uri),
                                        number(operation.TotalBytesToReceive))
        def update(sender: Any, event: Any) -> None:
            try:
                native_state = str(operation.State).lower()
                state = {"inprogress": "in_progress", "completed": "completed",
                         "interrupted": "interrupted"}.get(native_state, "interrupted")
                reason = str(operation.InterruptReason) if state == "interrupted" else ""
                if state == "interrupted" and reason.lower() == "userpaused":
                    state = "paused"
                self._downloads.update(item_id, number(operation.BytesReceived),
                                       number(operation.TotalBytesToReceive), state, reason)
                if state not in ("in_progress", "paused"):
                    operation.BytesReceivedChanged -= update
                    operation.StateChanged -= update
                    with self._lock:
                        self._download_operations.pop(item_id, None)
            except Exception:  # noqa: BLE001 - a released native operation may no longer answer
                return
        operation.BytesReceivedChanged += update
        operation.StateChanged += update
        # Keep both Python callbacks and the operation alive through the download.
        with self._lock:
            self._download_operations[item_id] = (operation, update)
        update(None, None)

    def control_download(self, item_id: str, action: str) -> bool:
        with self._lock:
            pair = self._download_operations.get(item_id)
        if not pair or not self._shell or action not in ("cancel", "pause", "resume"):
            return False
        result = []
        def control() -> None:
            operation = pair[0]
            if action == "resume" and not operation.CanResume:
                result.append(False)
                return
            {"cancel": operation.Cancel, "pause": operation.Pause, "resume": operation.Resume}[action]()
            result.append(True)
        try:
            self._shell._invoke(control)
            return bool(result and result[0])
        except Exception:  # noqa: BLE001
            return False

    def open_download(self, path: str, show_folder: bool = False) -> bool:
        if os.name != "nt":
            return False
        target = os.path.dirname(path) if show_folder else path
        if not target or not os.path.exists(target):
            return False
        try:
            os.startfile(target)  # type: ignore[attr-defined]
            return True
        except OSError:
            return False

    def set_shortcut_handler(self, handler: Callable[[str], None]) -> None:
        self._shortcut_handler = handler
        if self._shell:
            self._shell.shortcut_handler = handler

    def focus_chrome(self, target: str) -> None:
        if not self._shell or not self._control or target not in ('address', 'find'):
            return
        try:
            self._shell._invoke(lambda: self._shell.chrome.Focus())
            script = ("document.getElementById('address').focus(); document.getElementById('address').select(); true"
                      if target == 'address' else "document.getElementById('find').click(); true")
            self._control.window.evaluate_js(script)
        except Exception:  # noqa: BLE001 - view can close while shortcut is being delivered
            return

    def set_open_request_handler(self, handler: Callable[[Any, str], None]) -> None:
        self._open_request_handler = handler

    def _dispatch_open_request(self, managed: _Managed, url: str) -> None:
        handler = self._open_request_handler
        if handler and not managed.closed and managed is not self._control:
            threading.Thread(target=handler, args=(managed, url), daemon=True).start()

    def renderer(self) -> Optional[str]:
        return platform_policy.current_renderer()

    def screen(self) -> tuple[int, int]:
        """The primary screen's usable size, in the units pywebview places windows in."""
        try:
            screens = self.webview.screens
        except Exception:  # noqa: BLE001 - no screens means no window either way
            return (1280, 800)
        if not screens:
            return (1280, 800)
        primary = screens[0]
        return (int(primary.width), int(primary.height))

    def control_html(self) -> str:
        return chrome.chrome_html()

    def create_window(self, *, title: str, url: Optional[str] = None, html: Optional[str] = None,
                      js_api: Any = None, rect: layout.Rect, frameless: bool = False,
                      on_top: bool = False, resizable: bool = True) -> Any:
        # The entry point resolves the renderer after constructing this backend.
        if self._shell is None and sys.platform == "win32" and self.session.renderer == "edgechromium":
            from .windows_shell import WindowsShell
            self._shell = WindowsShell()
        # pywebview creates later windows synchronously before returning them. For the pinned
        # Windows backend we need before_show installed *before* its native Form is created,
        # otherwise moving an initialized WebView2 between top-level windows can deadlock.
        dynamic = bool(self._shell and self._control and
                       self._control.window.events.shown.is_set())
        if dynamic:
            from webview.window import Window
            window = Window(uid="child_" + uuid4().hex[:8], title=title, url=url,
                            html=html, js_api=js_api, x=rect.x, y=rect.y,
                            width=rect.width, height=rect.height, resizable=resizable,
                            frameless=frameless, on_top=on_top, easy_drag=not bool(self._shell),
                            background_color="#FFFDF7")
            self.webview.windows.append(window)
        else:
            window = self.webview.create_window(
                title=title, url=url, html=html, js_api=js_api,
                x=rect.x, y=rect.y, width=rect.width, height=rect.height,
                resizable=resizable, frameless=frameless, on_top=on_top,
                easy_drag=not bool(self._shell), background_color="#FFFDF7",
            )
        managed = _Managed(window)
        # This private attribute is not exposed through the page's js_api.
        window._phormi_open_request = lambda url: self._dispatch_open_request(managed, url)
        if js_api is None:
            window._phormi_script_policy = lambda core: setattr(core.Settings, 'IsScriptEnabled', self._website_script_enabled)
        window._phormi_download_starting = lambda engine, sender, args, upstream: self._download_start(managed, engine, sender, args, upstream)
        window._phormi_navigation_starting = lambda engine, args: self._apply_site_mode(managed, engine, args)
        window._phormi_request_header = lambda engine, args: self._apply_request_user_agent(managed, engine, args)
        managed.html_loading = html is not None and js_api is None
        with self._lock:
            self._managed[id(window)] = managed
        if js_api is not None:
            self._control = managed

        def on_shown() -> None:
            # WinForms raises Shown again when a form is reparented or re-shown. Dynamic
            # pywebview windows may already be shown before create_window returns. Both paths
            # must run this setup exactly once.
            with managed._shown_lock:
                if managed._shown_started:
                    return
                managed._shown_started = True
            managed.flush()

        if self._shell:
            if js_api is not None:
                window.events.before_show += lambda: self._shell.attach_chrome(window)
            else:
                window.events.before_show += lambda: self._shell.attach_page(window)
        window.events.shown += on_shown
        window.events.loaded += lambda: setattr(managed, "html_loading", False)
        window.events.closed += lambda: self._mark_closed(window)
        if window.events.loaded.is_set():
            managed.html_loading = False
        if dynamic:
            gui = self._control.window.gui
            if not window._initialize(gui=gui, server=None):
                self.webview.windows.remove(window)
                raise RuntimeError("The new browser tab could not initialize")
            gui.create_window(window)
        if window.events.shown.is_set():
            threading.Thread(target=on_shown, daemon=True).start()
        return managed

    def _mark_closed(self, window: Any) -> None:
        with self._lock:
            managed = self._managed.get(id(window))
        if managed is not None:
            managed.closed = True

    def _managed_for(self, handle: Any) -> Optional[_Managed]:
        return handle if isinstance(handle, _Managed) else None

    def load_url(self, handle: Any, url: str) -> None:
        managed = self._managed_for(handle)
        if managed:
            managed.act(lambda: managed.window.load_url(url))

    def load_html(self, handle: Any, markup: str) -> None:
        """Put a page of our own into a window, without fetching anything.

        This is how the start page arrives, and why it can be local: the phone's start page is a
        layout inside the APK, not a page on a server, so the desktop equivalent is markup inside
        the bundle. Queued like every other call, because ``load_html`` is one of pywebview's
        ``_shown_call`` methods and would otherwise block for twenty seconds and then fail.
        """
        managed = self._managed_for(handle)
        if managed:
            def apply() -> None:
                managed.html_loading = True
                managed.window.load_html(markup)

            managed.act(apply)

    def minimize(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if managed:
            if self._shell and self._control:
                if managed is self._control:
                    managed.act(managed.window.minimize)
            else:
                managed.act(managed.window.minimize)

    def maximize(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if managed:
            if self._shell and self._control:
                self._control.act(self._control.window.maximize)
            else:
                managed.act(managed.window.maximize)

    def restore(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if managed:
            if self._shell and self._control:
                self._control.act(self._control.window.restore)
            else:
                managed.act(managed.window.restore)

    def navigation(self, handle: Any, action: str) -> bool:
        """Use the page's native navigation controller, never the privileged toolbar."""
        managed = self._managed_for(handle)
        if not managed or managed.closed or not managed.ready.is_set() or action not in ('back', 'forward', 'reload'):
            return False
        if self._shell:
            succeeded = []
            def navigate() -> None:
                view = managed.window.native.webview
                core = view.CoreWebView2
                if core is None:
                    return
                if action == 'back':
                    if not core.CanGoBack:
                        return
                    core.GoBack()
                elif action == 'forward':
                    if not core.CanGoForward:
                        return
                    core.GoForward()
                else:
                    core.Reload()
                succeeded.append(True)
            try:
                self._shell._invoke(navigate)
                return bool(succeeded)
            except Exception:  # noqa: BLE001 - navigating or closing a page can fail
                return False
        scripts = {'back': 'history.back(); null', 'forward': 'history.forward(); null',
                   'reload': 'location.reload(); null'}
        try:
            managed.window.evaluate_js(scripts[action])
            return True
        except Exception:  # noqa: BLE001 - page may be closing or not scriptable
            return False

    def find_text(self, handle: Any, text: str) -> Optional[bool]:
        managed = self._managed_for(handle)
        if not managed or not managed.ready.is_set():
            return None
        try:
            # JSON encodes the user's text as a JS string; it cannot become code.
            result = managed.window.evaluate_js("window.find(" + json.dumps(text) + ", false, false, true)")
            return bool(result)
        except Exception:  # noqa: BLE001 - this engine may not implement window.find
            return None

    def capture_preview(self, handle: Any) -> Optional[str]:
        """Capture a visible WebView2 page in memory; never write a screenshot to disk."""
        managed = self._managed_for(handle)
        if not self._shell or not managed or not managed.ready.is_set() or managed.closed:
            return None
        finished = threading.Event()
        images: list[str] = []
        try:
            from System import Action  # type: ignore
            from System.IO import MemoryStream  # type: ignore
            from System.Threading.Tasks import Task  # type: ignore
            from Microsoft.Web.WebView2.Core import CoreWebView2CapturePreviewImageFormat  # type: ignore
            stream = MemoryStream()
            def start() -> None:
                core = managed.window.native.webview.CoreWebView2
                if core is None:
                    finished.set()
                    stream.Dispose()
                    return
                task = core.CapturePreviewAsync(CoreWebView2CapturePreviewImageFormat.Jpeg, stream)
                def complete(result: Any) -> None:
                    try:
                        if not result.IsFaulted and not result.IsCanceled:
                            data = bytes(stream.ToArray())
                            if data and len(data) <= 500_000:
                                images.append('data:image/jpeg;base64,' + base64.b64encode(data).decode('ascii'))
                    finally:
                        stream.Dispose()
                        finished.set()
                task.ContinueWith(Action[Task](complete))
            self._shell._invoke(start)
            if finished.wait(3) and images:
                return images[0]
        except Exception:  # noqa: BLE001 - a hidden, PDF, closing or protected page may not capture
            return None
        return None

    def page_text(self, handle: Any) -> Optional[str]:
        managed = self._managed_for(handle)
        if not managed or not managed.ready.is_set():
            return None
        try:
            value = managed.window.evaluate_js("document.body ? document.body.innerText.slice(0, 12000) : ''")
            return value if isinstance(value, str) else None
        except Exception:  # noqa: BLE001 - a page may close or refuse inspection
            return None

    def toggle_reader(self, handle: Any) -> Optional[str]:
        managed = self._managed_for(handle)
        if not managed or not managed.ready.is_set():
            return None
        try:
            return managed.window.evaluate_js(reader.TOGGLE_SCRIPT)
        except Exception:  # noqa: BLE001 - PDFs and inaccessible documents cannot be read as HTML
            return None

    def page_tool(self, handle: Any, operation: str, url: str = '', x: int = 0, y: int = 0) -> Any:
        """Run one fixed, narrowly scoped page tool; callers cannot supply JavaScript."""
        from . import page_tools
        managed = self._managed_for(handle)
        if not managed or managed is self._control or not managed.ready.is_set() or managed.closed:
            return None
        if operation == 'position':
            script = page_tools.POSITION
        elif operation == 'outline':
            script = page_tools.OUTLINE
        elif operation == 'scroll_position':
            script = page_tools.scroll_position(url, x, y)
        elif operation == 'scroll_heading':
            script = page_tools.scroll_heading(url, x)
        elif operation == 'print':
            script = page_tools.print_page(url)
        else:
            return None
        try:
            return managed.window.evaluate_js(script)
        except Exception:  # noqa: BLE001 - the view can close or navigate while the tool runs
            return None

    def copy_text(self, text: str) -> bool:
        """Use Windows' clipboard on its STA GUI thread, never a shell command."""
        if not self._shell or not isinstance(text, str) or not text:
            return False
        try:
            from System.Windows.Forms import Clipboard  # type: ignore
            self._shell._invoke(lambda: Clipboard.SetText(text))
            return True
        except Exception:  # noqa: BLE001 - clipboard can be locked by another application
            return False

    def open_external_url(self, url: str) -> bool:
        """Open a provider's fixed HTTPS URL in the Windows default browser."""
        if os.name != 'nt' or not isinstance(url, str):
            return False
        from .accounts import PROVIDERS
        if url not in {p[key] for p in PROVIDERS for key in ('login', 'switch')}:
            return False
        try:
            os.startfile(url)  # type: ignore[attr-defined]
            return True
        except OSError:
            return False

    def current_url(self, handle: Any) -> Optional[str]:
        managed = self._managed_for(handle)
        if (not managed or not managed.ready.is_set() or managed.html_loading
                or not managed.window.events.loaded.is_set()):
            # pywebview.get_current_url waits up to 20 seconds for a loaded event. In
            # particular the native closing callback runs on the UI thread, which must not
            # wait for a WebView navigation that itself needs that same thread to complete.
            return None
        try:
            return managed.window.get_current_url()
        except Exception:  # noqa: BLE001
            return None

    def title_of(self, handle: Any) -> Optional[str]:
        managed = self._managed_for(handle)
        if not managed or not managed.ready.is_set() or managed.html_loading:
            return None
        if self._shell and managed is not self._control:
            title: list[str] = []
            def read_title() -> None:
                core = managed.window.native.webview.CoreWebView2
                if core is not None:
                    title.append(str(core.DocumentTitle or ""))
            try:
                self._shell._invoke(read_title)
                return title[0] if title else None
            except Exception:  # noqa: BLE001 - the page can close while being read
                return None
        # pywebview's Window.title is the original OS window caption, not the site's title.
        return None

    def set_title(self, handle: Any, title: str) -> None:
        managed = self._managed_for(handle)
        if managed:
            managed.act(lambda: managed.window.set_title(title))

    def move(self, handle: Any, rect: layout.Rect) -> None:
        """Place and size a window.

        Two calls, because pywebview keeps them apart: ``move(x, y)`` and
        ``resize(width, height)``, the latter anchored to the north-west corner by default
        (``window.py:376-389``), which is the anchor a top bar wants.
        """
        managed = self._managed_for(handle)
        if not managed:
            return

        def apply() -> None:
            if self._shell:
                if managed is self._control:
                    self._shell.set_panel(rect.height > layout.CHROME_HEIGHT)
            else:
                managed.window.move(rect.x, rect.y)
                managed.window.resize(rect.width, rect.height)

        managed.act(apply)

    def supports_split(self) -> bool:
        return self._shell is not None

    def set_split(self, left: Any, right: Any) -> None:
        if not self._shell:
            return
        # A newly created page may not have a native form until its shown callback.
        # Apply again as each page becomes ready, always using the latest desired pair.
        self._split_pair = (left, right)
        def apply() -> None:
            first, second = self._split_pair
            self._shell.set_split(first.window if first else None, second.window if second else None)
        self._shell.set_split(left.window if left else None, right.window if right else None)
        for managed in (left, right):
            if managed:
                managed.act(apply)

    def focus(self, handle: Any) -> None:
        """Bring a page to the front, as far as the platform allows.

        pywebview has no "activate this window" call, so this is a ``show`` plus a script-level
        ``window.focus()``. What actually makes one page the visible one is that every other page
        is hidden — hiding is a real state change, front-most is a request.
        """
        managed = self._managed_for(handle)
        if not managed:
            return

        def apply() -> None:
            if self._shell and managed is not self._control:
                self._shell.visibility(managed.window, True, focus=True)
                return
            managed.window.show()
            try:
                managed.window.evaluate_js("window.focus()")
            except Exception:  # noqa: BLE001 - the page may still be loading
                pass

        managed.act(apply)

    def hide(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if managed:
            if self._shell and managed is not self._control:
                managed.act(lambda: self._shell.visibility(managed.window, False))
            else:
                managed.act(managed.window.hide)

    def show(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if managed:
            if self._shell and managed is not self._control:
                managed.act(lambda: self._shell.visibility(managed.window, True))
            else:
                managed.act(managed.window.show)

    def destroy(self, handle: Any) -> None:
        managed = self._managed_for(handle)
        if not managed:
            return
        if managed.closed:
            with self._lock:
                self._managed.pop(id(managed.window), None)
            return
        if self._shell and managed is not self._control:
            managed.act(lambda: self._shell.forget(managed.window))
        managed.act(managed.window.destroy)
        with self._lock:
            self._managed.pop(id(managed.window), None)

    def spawn(self, command: Sequence[str]) -> bool:
        arguments = list(command)
        try:
            environment = session_module.child_environment()
            if os.name == "nt":
                subprocess.Popen(arguments, close_fds=True, env=environment,
                                 creationflags=DETACHED_PROCESS)
            else:
                subprocess.Popen(arguments, close_fds=True, env=environment,
                                 start_new_session=True)
            return True
        except OSError:
            return False

    def configure_webview(self) -> None:
        """Configure the pinned Windows adapter before creating any native forms."""
        private_mode, _ = session_module.webview_storage(self.session)
        if self._shell:
            from .windows_webview import install_deferred_initialization
            install_deferred_initialization()
        if private_mode and self.session.renderer == "edgechromium":
            # pywebview otherwise erases its shared UserDataFolder on every form close.
            from webview.platforms import edgechromium
            edgechromium.EdgeChrome.clear_user_data = lambda self: None
        if self.session.renderer == "edgechromium":
            self.webview.settings["ALLOW_DOWNLOADS"] = True

    def run(self) -> None:
        """Hand the windows to the operating system's webview and block until they close.

        Must be called from the main thread — ``webview.start`` raises otherwise
        (``webview/__init__.py:239-240``).
        """
        private_mode, storage_path = session_module.webview_storage(self.session)
        self.configure_webview()
        self.webview.start(private_mode=private_mode, storage_path=storage_path, debug=self.debug)
        if not self.wait_for_quit():
            raise RuntimeError("The window closing operation did not finish.")

    def wait_for_quit(self, timeout: float = 10) -> bool:
        """Do not finalize Python while a bridge thread is still closing native forms."""
        return self._quit_done.wait(timeout)

    def quit(self) -> None:
        """Close embedded pages before their shell, then signal that native closing finished."""
        if not self._quit_lock.acquire(blocking=False):
            return
        self._quit_done.clear()
        try:
            with self._lock:
                managed = list(self._managed.values())
            # Closing the parent first can terminate WinForms while a later page still needs
            # its GUI thread. The control window must always be last.
            managed.sort(key=lambda window: window is self._control)
            for window in managed:
                if window.closed:
                    continue
                try:
                    self.destroy(window)
                except Exception:  # noqa: BLE001 - other windows still need closing
                    continue
            with self._lock:
                self._managed.clear()
        finally:
            self._quit_done.set()
            self._quit_lock.release()

    # --- wiring the entry point needs --------------------------------------------------
    def attach(self, handle: Any, event: str, handler: Callable[[], Any]) -> None:
        """Subscribe to one of pywebview's window events (``closing``, ``closed``, ``loaded``)."""
        managed = self._managed_for(handle)
        if managed is None:
            return
        events = managed.window.events
        # pywebview's Event defines `__add__` (appending the handler and returning itself), not
        # `__iadd__`, so the subscription is written back explicitly.
        setattr(events, event, getattr(events, event) + handler)

    def attach_to_first(self, event: str, handler: Callable[[], Any]) -> None:
        with self._lock:
            managed = next(iter(self._managed.values()), None)
        if managed is not None:
            self.attach(managed, event, handler)
