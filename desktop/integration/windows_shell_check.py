"""Exercise actual pywebview/WinForms/WebView2 windows on a Windows CI desktop.

This is deliberately a separate process: pywebview has one GUI loop and one storage profile per
process. Assertions run on a worker thread; native control inspection is marshalled to WinForms.
"""
from __future__ import annotations

import os
import faulthandler
import logging
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import sys
import tempfile
import time
import threading
import traceback
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from phormi_desktop import ask, browser, news, session
from phormi_desktop.backend_pywebview import PyWebViewBackend


class Annotation(logging.Handler):
    def emit(self, record):
        if record.levelno >= logging.ERROR:
            print('::error::pywebview: ' + self.format(record).replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)


class PageHandler(BaseHTTPRequestHandler):
    user_agents = []
    def do_GET(self):
        self.user_agents.append((self.path, self.headers.get('User-Agent', '')))
        if self.path.startswith('/slow-download'):
            print('DIAGNOSTIC slow download request ' + self.headers.get('Range', ''), flush=True)
            total = 8 * 1024 * 1024
            header = self.headers.get('Range', '')
            try:
                start = int(header.removeprefix('bytes=').split('-')[0]) if header.startswith('bytes=') else 0
            except ValueError:
                start = 0
            start = max(0, min(start, total - 1))
            self.send_response(206 if header.startswith('bytes=') else 200)
            self.send_header('Content-Type', 'application/octet-stream')
            self.send_header('Content-Disposition', 'attachment; filename="phormi-slow.bin"')
            self.send_header('Content-Length', str(total - start))
            self.send_header('Accept-Ranges', 'bytes')
            self.send_header('ETag', '"phormi-integration-test"')
            self.send_header('Last-Modified', 'Wed, 01 Jan 2025 00:00:00 GMT')
            if header.startswith('bytes='):
                self.send_header('Content-Range', f'bytes {start}-{total - 1}/{total}')
            self.end_headers()
            remaining = total - start
            try:
                while remaining:
                    chunk = b'x' * min(65536, remaining)
                    self.wfile.write(chunk)
                    remaining -= len(chunk)
                    time.sleep(0.05)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass
            return
        is_download = self.path.startswith('/download')
        payload = (b'Phormi download test' if is_download else
                   b'<html><head><title>Integration page</title></head><body><h1>Phormi local test page</h1><div style="height:2400px"></div><h2>Second heading</h2><div style="height:1200px"></div></body></html>')
        self.send_response(200)
        self.send_header('Content-Type', 'application/octet-stream' if is_download else 'text/html; charset=utf-8')
        if is_download:
            self.send_header('Content-Disposition', 'attachment; filename="phormi-test.txt"')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):
        pass


def main() -> int:
    server = ThreadingHTTPServer(('127.0.0.1', 0), PageHandler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    address = f'http://127.0.0.1:{server.server_port}/test'
    logging.getLogger('pywebview').addHandler(Annotation())
    faulthandler.dump_traceback_later(45)
    print("DIAGNOSTIC beginning shell test", flush=True)
    def deadline():
        print('::error::Windows shell integration exceeded its internal deadline', flush=True)
        os._exit(1)
    watchdog = threading.Timer(90, deadline)
    watchdog.daemon = True
    watchdog.start()
    failures: list[str] = []
    with tempfile.TemporaryDirectory(prefix='phormi-shell-check-', ignore_cleanup_errors=True) as folder:
        config = session.parse_args([session.BASE_DIR_FLAG, folder], renderer='edgechromium')
        backend = PyWebViewBackend(config)
        if backend.renderer() != 'edgechromium':
            try:
                import webview
                print(f"::warning::renderer={webview.renderer!r} screens={webview.screens!r}", flush=True)
            except Exception:
                trace = traceback.format_exc()
                print('::error::' + trace.replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)
            raise RuntimeError('WebView2 is not available on this Windows runner')
        app = browser.Browser(backend, config)
        assert app.start().ok
        shell = backend._shell
        assert shell is not None

        def verify() -> None:
            try:
                assert shell.ready.wait(30), 'shell did not become ready'
                assert shell.error is None, f'shell failed: {shell.error!r}'
                assert app.control.window.events.loaded.wait(30), 'toolbar bridge did not load'
                assert app.control.window.evaluate_js("typeof window.pywebview.api.backend") == 'undefined'
                assert app.control.window.evaluate_js("typeof window.pywebview.api.state") == 'function'
                print('DIAGNOSTIC shell ready', flush=True)
                first = app.tabs[0].handle
                if not first.window.events.loaded.wait(30):
                    def diagnostic() -> None:
                        print(f'::error::WebView2 loaded timeout: core={first.window.native.webview.CoreWebView2!r}, chrome_core={shell.chrome.CoreWebView2!r}, page_parent={first.window.native.Parent!r}', flush=True)
                    shell._invoke(diagnostic)
                    raise AssertionError('first page did not load')
                print('DIAGNOSTIC first loaded', flush=True)
                assert first.ready.wait(30), 'first page did not become ready'
                print('DIAGNOSTIC first attached', flush=True)
                def inspect() -> None:
                    assert not shell.form.TopMost
                    assert first.window.native.Parent == shell.form
                    assert not first.window.native.TopLevel
                    assert first.window.native.Visible
                    assert shell.chrome.Bounds.Bottom <= first.window.native.Bounds.Top
                    assert not first.window.native.ShowInTaskbar
                    before = first.window.native.Width
                    shell.form.Width = max(600, shell.form.Width - 100)
                    assert first.window.native.Width != before, 'page did not resize with shell'
                shell._invoke(inspect)
                print('DIAGNOSTIC native inspection complete', flush=True)
                assert 'undefined' == first.window.evaluate_js(
                    "typeof (window.pywebview && window.pywebview.api && window.pywebview.api.delete_selected_environment)"
                ), 'untrusted page has privileged bridge'
                print('DIAGNOSTIC bridge isolation checked', flush=True)
                images = app.tab_overview()
                preview = images.get(str(app.tabs[0].tab_id), '')
                assert preview.startswith('data:image/jpeg;base64,/9j/'), 'WebView2 preview was not a JPEG'
                toolbar = app.control.window
                toolbar.evaluate_js("togglePanel(true); true")
                assert toolbar.evaluate_js("document.querySelectorAll('.panel-nav button').length >= 8"), 'desktop tool navigation missing'
                assert toolbar.evaluate_js("!document.getElementById('section-tabs').hidden && document.getElementById('section-settings').hidden"), 'initial tools section incorrect'
                toolbar.evaluate_js("document.querySelector('[data-section=settings]').click(); true")
                assert toolbar.evaluate_js("!document.getElementById('section-settings').hidden && document.getElementById('section-tabs').hidden"), 'desktop section navigation did not work'
                from phormi_desktop import default_browser
                original_default_settings = default_browser.open_settings
                try:
                    default_browser.open_settings = lambda: {'ok': True, 'message': 'Test Default apps shortcut'}
                    toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-settings button')).find(b => b.textContent === 'Open Windows Default apps').click(); true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('message').textContent.includes('Test Default apps shortcut')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('message').textContent.includes('Test Default apps shortcut')"), 'Default apps button did not invoke its bridge'
                    assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.default_browser_settings)")
                finally:
                    default_browser.open_settings = original_default_settings
                print('DIAGNOSTIC Default apps shortcut and bridge isolation checked', flush=True)
                toolbar.evaluate_js("document.querySelector('[data-section=tabs]').click(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("!!document.querySelector('#tab-overview img')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!!document.querySelector('#tab-overview img')"), 'overview thumbnail was not rendered'
                toolbar.evaluate_js("togglePanel(false); true")
                print('DIAGNOSTIC WebView2 thumbnail overview checked', flush=True)
                # Exercise group actions through the same narrow JS bridge and DOM as the UI.
                toolbar = app.control.window
                toolbar.evaluate_js("window.__groupResult = null; window.pywebview.api.create_group('Research').then(function(r) { window.__groupResult = r; }); true")
                end = time.monotonic() + 10
                while toolbar.evaluate_js("window.__groupResult === null") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("window.__groupResult && window.__groupResult.ok"), 'creating group through toolbar failed'
                assert len(app.groups) == 1
                group_id = app.groups[0].id
                assert app.assign_group(app.tabs[0].tab_id, group_id)['ok']
                toolbar.evaluate_js("refresh(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("!!document.querySelector('.tab.grouped')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("document.querySelector('.tab.grouped').title") == 'Research group'
                assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Research')")
                toolbar.evaluate_js("document.getElementById('tab-filter').value='ungrouped'; document.getElementById('tab-filter').dispatchEvent(new Event('change')); true")
                assert toolbar.evaluate_js("document.querySelectorAll('#tab-overview .overview-card').length") == 0
                toolbar.evaluate_js("document.getElementById('tab-filter').value=" + json.dumps('group:' + group_id) + "; document.getElementById('tab-filter').dispatchEvent(new Event('change')); true")
                assert toolbar.evaluate_js("document.querySelectorAll('#tab-overview .overview-card').length") == 1
                toolbar.evaluate_js("document.getElementById('tab-filter').value='all'; document.getElementById('tab-filter').dispatchEvent(new Event('change')); true")
                assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.create_group)")
                print('DIAGNOSTIC group bridge and UI checked', flush=True)
                download_file = str(Path(folder) / 'phormi-test.txt')
                def choose_test_file(args):
                    args.ResultFilePath = download_file
                    args.Handled = True
                backend._download_picker = choose_test_file
                first.window.evaluate_js("var a=document.createElement('a'); a.href=" + json.dumps(address.rsplit('/', 1)[0] + '/download') + "; document.body.appendChild(a); a.click(); true")
                end = time.monotonic() + 25
                while (not app.downloads.list() or app.downloads.list()[0]['state'] == 'in_progress') and time.monotonic() < end:
                    time.sleep(0.1)
                records = app.downloads.list()
                assert records and records[0]['state'] == 'completed', f'download did not complete: {records}'
                assert Path(download_file).read_bytes() == b'Phormi download test'
                assert records[0]['received'] == len(b'Phormi download test')
                assert app.download_action(records[0]['id'], 'remove')['ok']
                assert Path(download_file).is_file(), 'removing a download record deleted the file'
                slow_file = str(Path(folder) / 'phormi-slow.bin')
                def choose_slow_file(args):
                    print('DIAGNOSTIC slow download picker invoked', flush=True)
                    args.ResultFilePath = slow_file
                    args.Handled = True
                backend._download_picker = choose_slow_file
                first.window.load_url(address.rsplit('/', 1)[0] + '/slow-download')
                end = time.monotonic() + 20
                while (not app.downloads.list() or app.downloads.list()[0]['received'] == 0) and time.monotonic() < end:
                    time.sleep(0.1)
                assert app.downloads.list(), 'slow download was not registered'
                slow = app.downloads.list()[0]
                assert slow['state'] == 'in_progress', f'slow download did not start: {slow}'
                assert app.download_action(slow['id'], 'pause')['ok'], 'pause was refused'
                end = time.monotonic() + 10
                while app.downloads.get(slow['id'])['state'] == 'in_progress' and time.monotonic() < end:
                    time.sleep(0.1)
                assert app.downloads.get(slow['id'])['state'] == 'paused', f'download did not pause: {app.downloads.get(slow["id"])}'
                assert app.download_action(slow['id'], 'resume')['ok'], 'resume was refused'
                end = time.monotonic() + 30
                while app.downloads.get(slow['id'])['state'] in ('in_progress', 'paused') and time.monotonic() < end:
                    time.sleep(0.1)
                assert app.downloads.get(slow['id'])['state'] == 'completed', f'download did not resume: {app.downloads.get(slow["id"])}'
                assert Path(slow_file).stat().st_size == 8 * 1024 * 1024
                assert app.download_action(slow['id'], 'remove')['ok']
                backend._download_picker = None
                print('DIAGNOSTIC native WebView2 download tracking, pause and resume checked', flush=True)
                first.window.evaluate_js("window.open(" + json.dumps(address) + ", '_blank'); true")
                end = time.monotonic() + 15
                while len(app.tabs) < 2 and time.monotonic() < end:
                    time.sleep(0.1)
                assert len(app.tabs) == 2, 'a page-opened window did not become a tab'
                popup = app.tabs[-1]
                assert popup.group_id == group_id, 'page-opened tab did not inherit its opener group'
                assert popup.handle.ready.wait(30) and popup.handle.window.events.loaded.wait(30), 'page-opened tab did not load'
                assert popup.handle.window.evaluate_js('document.title') == 'Integration page'
                assert app.close_tab(popup.tab_id).ok
                print('DIAGNOSTIC page-opened tab and group inheritance checked', flush=True)
                toolbar.evaluate_js("state.quickAccess = ['https://saved.example/article']; var f = document.getElementById('address'); f.focus(); f.value = 'saved'; f.dispatchEvent(new Event('input', {bubbles:true})); true")
                assert toolbar.evaluate_js("document.body.classList.contains('suggesting')"), 'suggestion popup did not open'
                assert toolbar.evaluate_js("document.querySelector('#suggestions .suggestion').textContent.includes('saved.example')"), 'saved-page suggestion missing'
                toolbar.evaluate_js("document.getElementById('address').dispatchEvent(new KeyboardEvent('keydown', {key:'Escape', bubbles:true})); true")
                assert not toolbar.evaluate_js("document.body.classList.contains('suggesting')"), 'Escape did not close suggestions'
                print('DIAGNOSTIC local suggestions checked', flush=True)
                original_fetch = news.fetch_all
                try:
                    news.fetch_all = lambda preferences: [{'title': 'Local test headline', 'url': address,
                                                           'source': 'BBC test', 'category': 'world'}]
                    toolbar.evaluate_js("Array.from(document.querySelectorAll('#panel button')).find(function(b){return b.textContent === 'Load news';}).click(); true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Local test headline')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Local test headline')"), 'news UI did not render test headline'
                finally:
                    news.fetch_all = original_fetch
                print('DIAGNOSTIC on-demand news bridge and UI checked', flush=True)
                original_ask = ask.request_reply
                try:
                    ask.request_reply = lambda *args: 'Local AI reply <img src=x onerror=alert(1)>'
                    toolbar.evaluate_js("askForm.endpoint='https://example.com/chat'; askForm.model='test'; askForm.key='test-only'; askForm.question='Hello'; renderPanel(); Array.from(document.querySelectorAll('#panel button')).find(function(b){return b.textContent === 'Ask';}).click(); true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Local AI reply')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Local AI reply')"), 'Ask UI did not display reply'
                    assert toolbar.evaluate_js("document.querySelector('.ask-answer img') === null"), 'Ask response was interpreted as HTML'
                    assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.ask_question)")
                finally:
                    ask.request_reply = original_ask
                print('DIAGNOSTIC Ask bridge, text rendering and isolation checked', flush=True)
                # Exercise the real trusted-toolbar bridge and Windows-shaped VPN panel using a
                # deterministic fake: CI has no configured VPN or permission to connect one.
                from phormi_desktop import windows_vpn, vpn_directory
                original_directory = vpn_directory.fetch_directory
                original_vpn = windows_vpn.WindowsVpn
                actual_vpn = original_vpn().profiles()
                assert actual_vpn.ok, 'Windows VPN profile query failed: ' + actual_vpn.message
                print('DIAGNOSTIC Windows VPN profile query succeeded; count=' + str(len(actual_vpn.profiles)), flush=True)
                class FakeVpn:
                    status = 'Disconnected'
                    def profiles(self):
                        return windows_vpn.Result(True, 'Status is reported by Windows.', (
                            windows_vpn.Profile('<Office>', 'vpn.example', 'Ikev2', self.status, False),), True)
                    def request(self, name, shared, connect):
                        assert (name, shared, connect) == ('<Office>', False, True)
                        FakeVpn.status = 'Connected'
                        return windows_vpn.Result(True, 'Requested through Windows. This is not a confirmed connection.')
                    def open_settings(self):
                        return windows_vpn.Result(True, 'Opened Windows VPN settings.')
                try:
                    windows_vpn.WindowsVpn = FakeVpn
                    toolbar.evaluate_js("document.getElementById('vpn').click(); true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('<Office>')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('<Office>')"), 'VPN list not displayed'
                    assert toolbar.evaluate_js("document.querySelector('#panel office') === null"), 'VPN profile was interpreted as HTML'
                    assert toolbar.evaluate_js("!!document.querySelector('#public-vpn-servers') && !!document.querySelector('#windows-vpn-profiles') && !!(document.querySelector('#public-vpn-servers').compareDocumentPosition(document.querySelector('#windows-vpn-profiles')) & Node.DOCUMENT_POSITION_FOLLOWING)"), 'Public OpenVPN directory must precede Windows profiles'
                    assert toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#windows-vpn-profiles button')).find(b => b.textContent === 'Connect' && !b.disabled)"), 'Windows profile connect control was not available'
                    toolbar.evaluate_js("Array.from(document.querySelectorAll('#windows-vpn-profiles button')).find(b => b.textContent === 'Connect').click(); true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Connected')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Connected')"), 'VPN status not refreshed'
                    assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.vpn_request)")
                    vpn_directory.fetch_directory = lambda: {'ok': True, 'message': 'Preview only', 'sources': [
                        {'source': 'test', 'ok': True, 'count': 1}], 'servers': [{
                        'country': 'Testland', 'countryCode': 'TT', 'ip': '198.51.100.2', 'host': 'test',
                        'ping': 12, 'speed': 100, 'sessions': 1, 'operator': '<script>bad</script>',
                        'logPolicy': 'unknown', 'profilePreflight': True, 'sources': ['test']}]}
                    toolbar.evaluate_js("var previousConfirm = window.confirm; window.confirm = function(){return true}; Array.from(document.querySelectorAll('#panel button')).find(b => b.textContent === 'Fetch public servers').click(); window.confirm = previousConfirm; true")
                    end = time.monotonic() + 10
                    while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Testland')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Testland')"), 'Public directory preview not displayed'
                    assert toolbar.evaluate_js("document.querySelector('#panel script') === null"), 'Directory metadata was interpreted as HTML'
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('not implemented')"), 'Missing honest VPN connection warning'
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Profile format preflight: passed')"), 'Profile preflight missing'
                    assert toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#public-vpn-servers button')).find(b => b.textContent === 'Connect unavailable' && b.disabled)"), 'Unavailable public connection must be visible but disabled'
                    assert toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#windows-vpn-profiles button')).find(b => b.textContent === 'Disconnect' && !b.disabled)"), 'Windows profile disconnect control missing'
                    assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('not a security or connection guarantee')"), 'Profile warning missing'
                    toolbar.evaluate_js("var x = document.querySelector('#panel input[type=search]'); x.value='nomatch'; x.dispatchEvent(new Event('input')); true")
                    assert toolbar.evaluate_js("!document.getElementById('panel').textContent.includes('Testland')"), 'Public directory filter did not work'
                    assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.vpn_directory)")
                    toolbar.evaluate_js("document.getElementById('vpn').click(); true")
                finally:
                    windows_vpn.WindowsVpn = original_vpn
                    vpn_directory.fetch_directory = original_directory
                print('DIAGNOSTIC Windows VPN toolbar bridge and isolation checked (fake provider)', flush=True)
                def make_short() -> None:
                    shell.form.Height = 340
                shell._invoke(make_short)
                app.panel(True)
                def check_panel() -> None:
                    assert shell.panel and shell.chrome.Height > first.window.native.Top
                    assert shell.chrome.Height <= shell.form.ClientSize.Height, 'panel was clipped below the window'
                shell._invoke(check_panel)
                app.panel(False)
                shell._invoke(lambda: setattr(shell.form, 'Height', 760))
                print('DIAGNOSTIC panel checked, opening another tab', flush=True)
                assert app.open_tab().ok
                print('DIAGNOSTIC open_tab returned', flush=True)
                second = app.tabs[-1].handle
                print(f'DIAGNOSTIC second shown={second.window.events.shown.is_set()} loaded={second.window.events.loaded.is_set()} started={second._shown_started} ready={second.ready.is_set()}', flush=True)
                assert second.ready.wait(30), 'second page did not become ready'
                print('DIAGNOSTIC second attached', flush=True)
                assert second.window.events.loaded.wait(30), 'second WebView2 did not load'
                assert second.window.evaluate_js('document.title') == 'Phormi', 'second page is not usable'
                # Choose the first tab in the real toolbar and inspect both native child forms.
                toolbar.evaluate_js("vpnView = false; panelSection = 'tabs'; togglePanel(true); refresh(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#tab-overview button')).find(b => b.textContent === 'Split with this')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#tab-overview button')).find(b => b.textContent === 'Split with this')"), 'split action missing'
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#tab-overview button')).find(b => b.textContent === 'Split with this').click(); true")
                end = time.monotonic() + 10
                while toolbar.evaluate_js('state.splitTab') != app.tabs[0].tab_id and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js('state.splitTab') == app.tabs[0].tab_id, 'split bridge failed to finish'
                def check_split() -> None:
                    a, b = second.window.native, first.window.native
                    assert a.Visible and b.Visible, 'both split pages must be visible'
                    assert a.Left == 0 and a.Right == b.Left and b.Right == shell.form.ClientSize.Width, 'split bounds do not cover window'
                    old_width = a.Width
                    shell.form.Width = max(650, shell.form.Width - 70)
                    assert a.Width != old_width and a.Right == b.Left and b.Right == shell.form.ClientSize.Width, 'split did not resize'
                shell._invoke(check_split)
                assert 'undefined' == first.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.split_with_tab)"), 'website received split bridge'
                assert app.activate(app.tabs[0].tab_id).ok
                shell._invoke(lambda: (_ for _ in ()).throw(AssertionError('split swap failed')) if first.window.native.Left != 0 else None)
                assert app.end_split()['ok']
                shell._invoke(lambda: (_ for _ in ()).throw(AssertionError('split did not restore full width')) if first.window.native.Width != shell.form.ClientSize.Width or second.window.native.Visible else None)
                assert app.activate(app.tabs[1].tab_id).ok
                print('::notice::Windows split view, resize, swap and bridge isolation passed', flush=True)
                assert 'undefined' == second.window.evaluate_js(
                    "typeof (window.pywebview && window.pywebview.api && window.pywebview.api.delete_selected_environment)"
                ), 'second untrusted page has privileged bridge'
                assert app.navigate(app.tabs[1].tab_id, address).ok
                assert second.window.events.loaded.wait(30), 'navigated page did not load'
                assert second.window.evaluate_js('document.title') == 'Integration page'
                start = len(PageHandler.user_agents)
                assert app.choose_site_mode('mobile')['ok'], 'mobile request choice failed'
                end = time.monotonic() + 15
                while not any(path.startswith('/test') and 'Android' in ua for path, ua in PageHandler.user_agents[start:]) and time.monotonic() < end:
                    time.sleep(0.1)
                assert any(path.startswith('/test') and 'Android' in ua for path, ua in PageHandler.user_agents[start:]), f'mobile user agent was not sent: {PageHandler.user_agents[start:]}'
                end = time.monotonic() + 10
                while 'Android' not in (second.window.evaluate_js('navigator.userAgent') or '') and time.monotonic() < end:
                    time.sleep(0.1)
                assert 'Android' in second.window.evaluate_js('navigator.userAgent'), 'page did not see the mobile user agent'
                start = len(PageHandler.user_agents)
                assert app.choose_site_mode('desktop')['ok'], 'desktop request choice failed'
                end = time.monotonic() + 15
                while not any(path.startswith('/test') and 'Windows' in ua for path, ua in PageHandler.user_agents[start:]) and time.monotonic() < end:
                    time.sleep(0.1)
                assert any(path.startswith('/test') and 'Windows' in ua for path, ua in PageHandler.user_agents[start:]), f'desktop user agent was not restored: {PageHandler.user_agents[start:]}'
                end = time.monotonic() + 10
                while 'Windows' not in (second.window.evaluate_js('navigator.userAgent') or '') and time.monotonic() < end:
                    time.sleep(0.1)
                assert 'Windows' in second.window.evaluate_js('navigator.userAgent'), 'page did not see the desktop user agent'
                print('DIAGNOSTIC per-site request user agents checked', flush=True)
                end = time.monotonic() + 10
                found = False
                while time.monotonic() < end:
                    found = backend.find_text(second, 'local test page') is True
                    if found:
                        break
                    time.sleep(0.1)
                assert found, 'find in page did not find visible text'
                assert app.toggle_reader()['ok'], 'reader view did not open'
                assert second.window.evaluate_js("document.querySelector('#phormi-reader-view-root').shadowRoot.querySelector('p').textContent").find('Phormi local test page') >= 0
                assert app.toggle_reader()['ok'], 'reader view did not close'
                assert second.window.evaluate_js("document.getElementById('phormi-reader-view-root') === null")
                # Exercise actual page scripts, bridge serialization, persistent collections and
                # scrolling against a real page, without giving that page the toolbar bridge.
                outline = app.page_outline()
                assert outline['ok'] and [h['title'] for h in outline['headings']] == ['Phormi local test page', 'Second heading'], f'bad outline: {outline}'
                assert app.jump_heading(address, 1)['ok'], 'heading jump failed'
                assert second.window.evaluate_js('window.scrollY') > 200, 'heading did not scroll the actual page'
                assert app.save_position('Integration position')['ok'], 'position capture failed'
                position_id = app.state()['library']['anchors'][0]['id']
                second.window.evaluate_js('window.scrollTo(0,0); true')
                assert app.jump_position(position_id)['ok'], 'position restore failed'
                assert second.window.evaluate_js('window.scrollY') > 200, 'position did not restore actual scroll'
                assert not app.jump_heading('https://wrong.example/', 0)['ok'], 'stale outline was accepted'
                second.window.evaluate_js("window.__print_called = false; window.print = function(){window.__print_called = true;}; true")
                assert app.print_page()['ok'], 'print request failed'
                assert second.window.evaluate_js('window.__print_called') is True, 'print request reached the wrong view'
                assert app.collection_create('Integration collection')['ok']
                collection = app.state()['library']['collections'][0]
                assert app.collection_add_page(collection['id'])['ok'], 'collection save failed'
                toolbar.evaluate_js("document.getElementById('environments').click(); refresh(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Integration collection')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("document.getElementById('panel').textContent.includes('Integration collection')"), 'collection missing from toolbar'
                assert 'undefined' == second.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.collection_delete)"), 'website received collection bridge'
                print('::notice::Real WebView2 outline, position capture/restore, collection and page isolation passed', flush=True)
                assert app.choose_theme('dark')['ok'], 'dark appearance could not be saved'
                toolbar.evaluate_js('refresh(); true')
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("document.body.classList.contains('theme-dark')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("document.body.classList.contains('theme-dark')"), 'dark theme not applied'
                assert toolbar.evaluate_js("getComputedStyle(document.getElementById('address')).backgroundColor") == 'rgb(56, 56, 56)', 'address field did not use dark theme'
                assert app.choose_theme('light')['ok'], 'light appearance could not be saved'
                print('::notice::Windows desktop theme selection applied to the actual toolbar', flush=True)
                snapshot = app.state()
                assert address in snapshot['history'], 'visited URL missing from history'
                assert app.active_tab().label == 'Integration page', 'page title not reflected in tab'
                assert app.save_current_page()['ok'], 'saving a page failed'
                assert address in app.settings.quick_access
                assert 'undefined' == second.window.evaluate_js(
                    "typeof (window.pywebview && window.pywebview.api && window.pywebview.api.delete_selected_environment)"
                ), 'website received privileged methods'
                def check_tabs() -> None:
                    assert second.window.native.Parent == shell.form
                    assert second.window.native.Visible
                    assert not first.window.native.Visible
                shell._invoke(check_tabs)
                app.activate(app.tabs[0].tab_id)
                def check_switch() -> None:
                    assert first.window.native.Visible and not second.window.native.Visible
                shell._invoke(check_switch)
                assert app.close_tab(app.tabs[1].tab_id).ok
                assert len(app.tabs) == 1
                assert app.close_tab(app.tabs[0].tab_id).ok
                replacement = app.tabs[0].handle
                assert replacement.ready.wait(30), 'last-tab replacement did not attach'
                assert replacement.window.events.loaded.wait(30), 'last-tab replacement did not load'
                shell._invoke(lambda: replacement.window.native.Parent == shell.form or
                              (_ for _ in ()).throw(AssertionError('replacement is outside the shell')))
                print('::notice::WinForms shell: loaded tabs, resizing, panel, switching, last-tab replacement and bridge isolation passed', flush=True)
            except BaseException:
                error = traceback.format_exc()
                failures.append(error)
                print('::error::' + error.replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)
            finally:
                try:
                    app.shutdown()
                    backend.quit()
                except Exception:
                    failures.append(traceback.format_exc())

        private, path = session.webview_storage(config)
        backend.configure_webview()
        backend.webview.start(func=verify, private_mode=private, storage_path=path)
        assert backend.wait_for_quit(), 'native closing did not finish'
    server.shutdown()
    server.server_close()
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
