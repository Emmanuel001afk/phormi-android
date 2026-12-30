"""Real WebView2 checks for restored tabs, browser navigation and stable window geometry."""
from __future__ import annotations

import json
import os
import sys
import tempfile
import threading
import time
import traceback
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from phormi_desktop import browser, persistence, session
from phormi_desktop.backend_pywebview import PyWebViewBackend


class Page(BaseHTTPRequestHandler):
    requests = Counter()
    def do_GET(self):
        type(self).requests[self.path] += 1
        path = self.path
        data = f'<html><head><title>{path}</title></head><body>VISIBLE {path}<a id="link" href="/three">Next</a></body></html>'.encode()
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def log_message(self, *args):
        pass


def wait_for(predicate, reason, timeout=20):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        try:
            if predicate():
                return
        except Exception:
            pass
        time.sleep(.1)
    raise AssertionError(reason)


def main():
    server = ThreadingHTTPServer(('127.0.0.1', 0), Page)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    url = f'http://127.0.0.1:{server.server_port}'
    failures = []
    timer = threading.Timer(90, lambda: os._exit(2))
    timer.daemon = True
    timer.start()
    with tempfile.TemporaryDirectory(prefix='phormi-restoration-', ignore_cleanup_errors=True) as folder:
        config = session.parse_args([session.BASE_DIR_FLAG, folder], renderer='edgechromium')
        assert persistence.write(session.profile_folder(config), persistence.SessionRecord(
            tabs=[persistence.StoredTab(url=url + '/one', title='First saved'),
                  persistence.StoredTab(url=url + '/two', title='Second saved'),
                  persistence.StoredTab(url=url + '/three', title='Third saved')], active=1))
        backend = PyWebViewBackend(config)
        app = browser.Browser(backend, config)
        assert app.start().ok
        shell = backend._shell
        def verify():
            try:
                assert app.control.window.events.loaded.wait(30), 'toolbar did not load'
                toolbar = app.control.window
                assert len(app.tabs) == 3 and app.active == 1
                for index in (1, 0, 2, 1):
                    tab = app.tabs[index]
                    assert app.activate(tab.tab_id).ok
                    assert tab.handle.ready.wait(20), f'tab {index} not ready'
                    wait_for(lambda: tab.handle.window.evaluate_js("document.body && document.body.innerText.includes('VISIBLE /')"),
                             f'restored page {index} did not render')
                    assert tab.handle.window.evaluate_js('document.body.innerText').startswith('VISIBLE /' + ('one', 'two', 'three')[index])
                    def check_visible():
                        assert tab.handle.window.native.Visible
                        assert tab.handle.window.native.Parent == shell.form
                    shell._invoke(check_visible)
                print('DIAGNOSTIC restored tabs render and switch', flush=True)
                from System.Windows.Forms import FormWindowState
                def maximize(): shell.form.WindowState = FormWindowState.Maximized
                shell._invoke(maximize)
                bounds = []
                def snapshot():
                    f = shell.form
                    bounds.append((int(f.Left), int(f.Top), int(f.Width), int(f.Height), str(f.WindowState)))
                shell._invoke(snapshot)
                tab = app.active_tab()
                for webview in (toolbar, tab.handle.window):
                    assert not webview.easy_drag, 'easy drag is enabled in the native shell'
                    webview.evaluate_js("window.dispatchEvent(new MouseEvent('mousedown', {clientX:10, clientY:10, bubbles:true})); window.dispatchEvent(new MouseEvent('mousemove', {screenX:150, screenY:180, bubbles:true})); window.dispatchEvent(new MouseEvent('mouseup', {bubbles:true})); true")
                    webview.evaluate_js("window.pywebview._jsApiCallback('pywebviewMoveWindow', [10, 180], 'move'); true")
                time.sleep(.5)
                shell._invoke(snapshot)
                assert bounds[-1] == bounds[0], 'a page or toolbar click moved/restored the native window'
                print('DIAGNOSTIC window-drag injection blocked for chrome and pages', flush=True)
                toolbar.evaluate_js("document.getElementById('address').value = " + json.dumps(url + '/one') + "; document.getElementById('go').click(); true")
                wait_for(lambda: tab.handle.window.evaluate_js("location.pathname === '/one'"), 'Go button did not navigate')
                shell._invoke(snapshot)
                toolbar.evaluate_js("document.getElementById('back').click(); true")
                wait_for(lambda: tab.handle.window.evaluate_js("location.pathname === '/two'"), 'Back button failed')
                shell._invoke(snapshot)
                toolbar.evaluate_js("document.getElementById('forward').click(); true")
                wait_for(lambda: tab.handle.window.evaluate_js("location.pathname === '/one'"), 'Forward button failed')
                count = Page.requests['/one']
                toolbar.evaluate_js("document.getElementById('reload').click(); true")
                wait_for(lambda: Page.requests['/one'] > count, 'Reload did not request page again')
                shell._invoke(snapshot)
                assert all(item == bounds[0] for item in bounds), f'window changed during navigation: {bounds}'
                print('DIAGNOSTIC Go/back/forward/reload and maximized geometry checked', flush=True)
                # Exercise the native WebView2 KeyDown handler with fixed key event args;
                # this checks routing, not physical keyboard delivery by a desktop session.
                from System.Windows.Forms import Keys, KeyEventArgs
                event = KeyEventArgs(Keys.Control | Keys.R)
                count = Page.requests['/one']
                shell._invoke(lambda: shell._key_handlers[id(tab.handle.window)](None, event))
                assert event.Handled, 'Ctrl+R was not handled as a browser shortcut'
                wait_for(lambda: Page.requests['/one'] > count, 'Ctrl+R did not reload the active tab')
                shell._invoke(snapshot)
                assert bounds[-1] == bounds[0], 'keyboard reload changed window geometry'
                print('DIAGNOSTIC native shortcut routing checked', flush=True)
                tab.handle.window.evaluate_js("document.getElementById('link').click(); true")
                wait_for(lambda: tab.handle.window.evaluate_js("location.pathname === '/three'"), 'page link failed')
                app.on_window_closing()
                record = persistence.read(session.profile_folder(config))
                assert record.tabs[record.active].url == url + '/three', 'latest page not saved on close'
                print('DIAGNOSTIC current address saved at close', flush=True)
            except BaseException:
                error = traceback.format_exc()
                failures.append(error)
                print('::error::' + error.replace('%', '%25').replace('\n', '%0A'), flush=True)
            finally:
                try:
                    app.shutdown()
                    backend.quit()
                except Exception:
                    failures.append(traceback.format_exc())
        private, path = session.webview_storage(config)
        backend.configure_webview()
        backend.webview.start(func=verify, private_mode=private, storage_path=path)
        assert backend.wait_for_quit(), 'native shutdown did not finish'
    server.shutdown()
    server.server_close()
    timer.cancel()
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
