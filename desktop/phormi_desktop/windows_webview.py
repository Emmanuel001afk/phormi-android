"""Delay WebView2 initialization until its WinForms parent is the final shell.

Adapted from pywebview 6.2.1 ``webview/platforms/edgechromium.py``, EdgeChrome.__init__.
Copyright (c) 2014-2017 Roman Sirokov; BSD 3-Clause, see
``desktop/third_party/pywebview-LICENSE.txt``. All other EdgeChrome behavior is upstream's.
The pinned backend initializes its control in its constructor, before before_show can parent
its form; recreating the HWND during initialization can prevent subsequent tabs from loading.
"""
from __future__ import annotations

import os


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

    cls.__init__ = initialize
    cls._phormi_deferred_init = True
