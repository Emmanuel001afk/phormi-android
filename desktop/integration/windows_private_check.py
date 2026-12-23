"""Exercise Ghost isolation and its live-profile lifecycle on the real Windows WebView2."""
from __future__ import annotations

import os
import sys
import json
import time
import tempfile
import threading
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from phormi_desktop import browser, session
from phormi_desktop.backend_pywebview import PyWebViewBackend


class Page(BaseHTTPRequestHandler):
    def do_GET(self):
        is_download = self.path.startswith('/download')
        data = b'Ghost saved file' if is_download else b'<html><body>Private session check</body></html>'
        self.send_response(200)
        self.send_header('Content-Type', 'application/octet-stream' if is_download else 'text/html')
        if is_download:
            self.send_header('Content-Disposition', 'attachment; filename="private-test.txt"')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def log_message(self, *args):
        pass


def main() -> int:
    failures: list[str] = []
    server = ThreadingHTTPServer(('127.0.0.1', 0), Page)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    address = f'http://127.0.0.1:{server.server_port}/'
    with tempfile.TemporaryDirectory(prefix='phormi-private-check-', ignore_cleanup_errors=True) as folder:
        config = session.parse_args([session.BASE_DIR_FLAG, folder, session.GHOST_FLAG,
                                     session.URL_FLAG, address], renderer='edgechromium')
        backend = PyWebViewBackend(config)
        app = browser.Browser(backend, config)
        assert app.start().ok
        private, path = session.webview_storage(config)
        assert private and path
        def verify():
            try:
                first = app.tabs[0].handle
                assert first.ready.wait(30) and first.window.events.loaded.wait(30), 'first private tab did not load'
                def inspect():
                    assert first.window.native.webview.CreationProperties.IsInPrivateModeEnabled
                backend._shell._invoke(inspect)
                first.window.evaluate_js("document.cookie = 'phormi_private_check=one; path=/'; true")
                assert 'phormi_private_check=one' in first.window.evaluate_js('document.cookie')
                saved_file = str(Path(folder) / 'private-test.txt')
                def choose_test_file(args):
                    args.ResultFilePath = saved_file
                    args.Handled = True
                backend._download_picker = choose_test_file
                first.window.evaluate_js("var a=document.createElement('a'); a.href=" + json.dumps(address + 'download') + "; document.body.appendChild(a); a.click(); true")
                end = time.monotonic() + 25
                while (not app.downloads.list() or app.downloads.list()[0]['state'] == 'in_progress') and time.monotonic() < end:
                    time.sleep(0.1)
                assert app.downloads.list() and app.downloads.list()[0]['state'] == 'completed', 'private download did not complete'
                assert app.downloads.path is None, 'private download list has a disk location'
                assert app.collection_create('Private collection')['ok']
                assert app.collection_add_page(app.library.list()['collections'][0]['id'])['ok']
                assert app.library.path is None, 'private collection has a disk location' 
                assert Path(saved_file).read_bytes() == b'Ghost saved file'
                backend._download_picker = None
                assert app.open_tab(address).ok
                second = app.tabs[1].handle
                assert second.ready.wait(30) and second.window.events.loaded.wait(30), 'second private tab did not load'
                assert 'phormi_private_check=one' in second.window.evaluate_js('document.cookie'), 'opening a Ghost tab erased live cookies'
                assert app.close_tab(app.tabs[1].tab_id).ok
                assert os.path.isdir(path), 'closing a Ghost tab erased live private storage'
                rival = browser.Browser(PyWebViewBackend(config), config)
                assert not rival.start().ok, 'second Ghost process did not respect its storage lease'
                print('::notice::Ghost WebView2 is InPrivate, retains cookies across tabs, and protects its live folder', flush=True)
            except BaseException:
                error = traceback.format_exc()
                failures.append(error)
                print('::error::' + error.replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)
            finally:
                # Dispose embedded page forms before the parent control form. Do not run
                # Browser.shutdown yet: the GUI loop must return before private files are erased.
                for tab in app.tabs:
                    if tab.handle is not None:
                        backend.destroy(tab.handle)
                backend.quit()
        backend.configure_webview()
        backend.webview.start(func=verify, private_mode=private, storage_path=path)
        assert backend.wait_for_quit(), 'native closing did not finish'
        result = app.shutdown(destroy_windows=False)
        if not result.ok or os.path.exists(path):
            failures.append(result.message)
            print('::error::Private cleanup failed: ' + result.message, flush=True)
        else:
            assert Path(folder, 'private-test.txt').read_bytes() == b'Ghost saved file', 'cleanup removed the user-saved file'
            assert not list(Path(folder).rglob('phormi-downloads.json')), 'private download records were written'
            assert not list(Path(folder).rglob('phormi-library.json')), 'private library was written'
            print('::notice::Ghost directory was removed, while the user-saved download remained and no download list was stored', flush=True)
    server.shutdown()
    server.server_close()
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
