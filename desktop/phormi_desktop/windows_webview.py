"""Delay WebView2 initialization until its WinForms parent is the final shell.

Adapted from pywebview 6.2.1 ``webview/platforms/edgechromium.py``, EdgeChrome.__init__.
Copyright (c) 2014-2017 Roman Sirokov; BSD 3-Clause, see
``desktop/third_party/pywebview-LICENSE.txt``. All other EdgeChrome behavior is upstream's.
The pinned backend initializes its control in its constructor, before before_show can parent
its form; recreating the HWND during initialization can prevent subsequent tabs from loading.
"""
from __future__ import annotations

import os
import json


def is_window_move_message(value: str) -> bool:
    """The native WinForms frame owns geometry, never web content or the HTML toolbar."""
    try:
        message = json.loads(value)
        return isinstance(message, list) and bool(message) and message[0] == 'pywebviewMoveWindow'
    except (TypeError, ValueError):
        return False


def install_deferred_initialization() -> None:
    """Install once in this process, before any native pywebview forms are created."""
    from webview.platforms import edgechromium as edge
    cls = edge.EdgeChrome
    if getattr(cls, '_phormi_deferred_init', False):
        return

    def initialize(self, form, window, cache_dir):
        self.pywebview_window = window
        self.webview = edge.WebView2()
        props = edge.CoreWebView2CreationProperties()
        runtime_path = edge.webview_settings['WEBVIEW2_RUNTIME_PATH']
        if runtime_path:
            if not os.path.isabs(runtime_path):
                runtime_path = os.path.join(edge.get_app_root(), runtime_path)
            if os.path.exists(runtime_path):
                props.BrowserExecutableFolder = runtime_path
            else:
                edge.logger.warning('Custom WebView2 runtime path does not exist: %s', runtime_path)
        props.UserDataFolder = cache_dir
        self.user_data_folder = props.UserDataFolder
        props.set_IsInPrivateModeEnabled(edge._state['private_mode'])
        props.AdditionalBrowserArguments = '--disable-features=ElasticOverscroll'
        if edge.webview_settings['ALLOW_FILE_URLS']:
            props.AdditionalBrowserArguments += ' --allow-file-access-from-files'
        if edge.webview_settings['REMOTE_DEBUGGING_PORT'] is not None:
            props.AdditionalBrowserArguments += (
                f' --remote-debugging-port={edge.webview_settings["REMOTE_DEBUGGING_PORT"]}'
            )
        self.webview.CreationProperties = props
        self.form = form
        form.Controls.Add(self.webview)
        self.js_results = {}
        self.js_result_semaphore = edge.Semaphore(0)
        self.webview.Dock = edge.WinForms.DockStyle.Fill
        self.webview.BringToFront()
        self.webview.CoreWebView2InitializationCompleted += self.on_webview_ready
        self.webview.NavigationStarting += self.on_navigation_start
        self.webview.NavigationCompleted += self.on_navigation_completed
        self.webview.WebMessageReceived += self.on_script_notify
        self.syncContextTaskScheduler = edge.TaskScheduler.FromCurrentSynchronizationContext()
        self.webview.DefaultBackgroundColor = edge.Color.FromArgb(
            255, int(window.background_color.lstrip('#')[0:2], 16),
            int(window.background_color.lstrip('#')[2:4], 16),
            int(window.background_color.lstrip('#')[4:6], 16),
        )
        if window.transparent:
            self.webview.DefaultBackgroundColor = edge.Color.Transparent
        self.url = None
        self.ishtml = False
        self.html = edge.DEFAULT_HTML
        # The shell calls EnsureCoreWebView2Async in before_show after fixing the parent.

    original_download_starting = cls.on_download_starting
    original_script_notify = cls.on_script_notify
    original_navigation_start = cls.on_navigation_start
    original_web_resource_request = cls.on_web_resource_request
    private_cookies_cleared = False

    def on_webview_ready(self, sender, args):
        # Based on pywebview's 6.2.1 handler. Its original clears the shared InPrivate cookie
        # manager for *every* new control, logging all other Ghost tabs out. Clear once per
        # private process instead; the exclusive lease also prevents another process using it.
        nonlocal private_cookies_cleared
        if not args.IsSuccess:
            edge.logger.error('WebView2 initialization failed: %s', args.InitializationException)
            return
        core = sender.CoreWebView2
        core.SourceChanged += self.on_source_changed
        core.NewWindowRequested += self.on_new_window_request
        core.AddWebResourceRequestedFilter('*', edge.CoreWebView2WebResourceContext.All)
        core.WebResourceResponseReceived += self.on_web_resource_response
        core.WebResourceRequested += self.on_web_resource_request
        if edge._state['ssl'] or edge.webview_settings['IGNORE_SSL_ERRORS']:
            core.ServerCertificateErrorDetected += self.on_certificate_error
        core.DownloadStarting += self.on_download_starting
        settings = core.Settings
        settings.AreBrowserAcceleratorKeysEnabled = edge._state['debug']
        settings.AreDefaultContextMenusEnabled = edge._state['debug']
        settings.AreDefaultScriptDialogsEnabled = True
        settings.AreDevToolsEnabled = edge._state['debug']
        settings.IsBuiltInErrorPageEnabled = True
        settings.IsScriptEnabled = True
        settings.IsWebMessageEnabled = True
        settings.IsStatusBarEnabled = edge._state['debug']
        settings.IsSwipeNavigationEnabled = False
        settings.IsZoomControlEnabled = True
        policy = getattr(self.pywebview_window, '_phormi_script_policy', None)
        if policy is not None:
            try:
                policy(core)
            except Exception:
                # Do not navigate if a requested policy cannot be applied to this WebView.
                edge.logger.exception('Unable to apply website script policy; navigation was stopped')
                return
        if edge._state['user_agent']:
            settings.UserAgent = edge._state['user_agent']
        self._phormi_default_user_agent = str(settings.UserAgent or '')
        if edge._state['private_mode'] and not private_cookies_cleared:
            core.CookieManager.DeleteAllCookies()
            private_cookies_cleared = True
        if self.pywebview_window.real_url:
            self.load_url(self.pywebview_window.real_url)
        elif self.pywebview_window.html:
            self.html = self.pywebview_window.html
            self.load_html(self.pywebview_window.html, '')
        else:
            self.load_html(edge.DEFAULT_HTML, '')
        if edge._state['debug'] and edge.webview_settings['OPEN_DEVTOOLS_IN_DEBUG']:
            core.OpenDevToolsWindow()

    def on_navigation_start(self, sender, args):
        callback = getattr(self.pywebview_window, '_phormi_navigation_starting', None)
        if callback is not None:
            callback(self, args)
        original_navigation_start(self, sender, args)

    def on_web_resource_request(self, sender, args):
        original_web_resource_request(self, sender, args)
        callback = getattr(self.pywebview_window, '_phormi_request_header', None)
        if callback is not None:
            callback(self, args)

    def on_script_notify(self, sender, args):
        # pywebview also exposes a drag-region move message to any webpage. Disable it for
        # this native-frame shell even when a website uses a matching CSS class or sends it
        # directly. Windows title-bar dragging remains native and is unaffected.
        try:
            if is_window_move_message(args.get_WebMessageAsJson()):
                return
        except Exception:
            pass
        original_script_notify(self, sender, args)

    def on_download_starting(self, sender, args):
        callback = getattr(self.pywebview_window, '_phormi_download_starting', None)
        if callback is None:
            original_download_starting(self, sender, args)
        else:
            callback(self, sender, args, original_download_starting)

    def on_new_window_request(self, sender, args):
        # The WebView2 callback runs on WinForms' GUI thread. Hand it to the backend,
        # which dispatches tab creation elsewhere, rather than synchronously creating a
        # new WebView while the native event is waiting for us to return.
        args.Handled = True
        callback = getattr(self.pywebview_window, '_phormi_open_request', None)
        if callback is not None:
            callback(str(args.Uri))

    cls.__init__ = initialize
    cls.on_webview_ready = on_webview_ready
    cls.on_new_window_request = on_new_window_request
    cls.on_download_starting = on_download_starting
    cls.on_script_notify = on_script_notify
    cls.on_navigation_start = on_navigation_start
    cls.on_web_resource_request = on_web_resource_request
    cls._phormi_deferred_init = True
