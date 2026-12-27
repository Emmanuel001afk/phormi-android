"""Exercise the real WebView2 capsule export and trusted-toolbar import on Windows."""
from __future__ import annotations

import json
import os
import struct
import sys
import tempfile
import threading
import time
import traceback
import zipfile
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from phormi_desktop import browser, capsules, security, session
from phormi_desktop.backend_pywebview import PyWebViewBackend


class Page(BaseHTTPRequestHandler):
    def do_GET(self):
        data = b'<html><head><title>Capsule page</title><script>window.__siteScriptRan = true;</script></head><body>Capsule test</body></html>'
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def log_message(self, *args):
        pass


def main() -> int:
    server = ThreadingHTTPServer(('127.0.0.1', 0), Page)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    address = f'http://127.0.0.1:{server.server_port}/first'
    failures: list[str] = []
    with tempfile.TemporaryDirectory(prefix='phormi-capsule-check-', ignore_cleanup_errors=True) as folder:
        config = session.parse_args([session.BASE_DIR_FLAG, folder, session.URL_FLAG, address], renderer='edgechromium')
        # Match the production entry point: the renderer is resolved after backend creation.
        startup_policy = security.ScriptPolicy(session.profile_folder(config))
        assert startup_policy.save(False), 'could not create saved disabled-script policy'
        backend = PyWebViewBackend(session.parse_args([session.BASE_DIR_FLAG, folder], renderer=None))
        backend.session = config
        app = browser.Browser(backend, config)
        assert app.start().ok
        private, path = session.webview_storage(config)
        def verify() -> None:
            try:
                first = app.tabs[0].handle
                assert first.ready.wait(30) and first.window.events.loaded.wait(30), 'web page did not load'
                assert app.control.window.events.loaded.wait(30), 'toolbar did not load'
                assert not app.state()['websiteScripts'], 'saved script setting was not restored'
                assert first.window.evaluate_js("typeof window.__siteScriptRan") == 'undefined', 'saved script setting was not applied before first navigation'
                assert app.set_website_scripts(True)['ok'], 'could not re-enable scripts'
                first.window.load_url(address + '?startup-policy-enabled')
                end = time.monotonic() + 15
                while first.window.evaluate_js("window.__siteScriptRan === true") is not True and time.monotonic() < end:
                    time.sleep(0.1)
                assert first.window.evaluate_js("window.__siteScriptRan === true") is True, 'site script did not run after re-enabling'
                print('::notice::Saved website script policy applied before the first Windows navigation', flush=True)
                toolbar = app.control.window
                target = str(Path(folder) / 'test.phormicapsule.json')
                def choose_file(args):
                    args.ResultFilePath = target
                    args.Handled = True
                backend._download_picker = choose_file
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!document.querySelector('[data-section=saved]')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!!document.querySelector('[data-section=saved]')"), 'tools navigation did not initialize'
                toolbar.evaluate_js("togglePanel(true); document.querySelector('[data-section=accounts]').click(); true")
                assert toolbar.evaluate_js("!document.getElementById('section-accounts').hidden && document.getElementById('section-accounts').textContent.includes('Google')"), 'accounts section did not render'
                toolbar.evaluate_js("window.prompt = function() { return 'Windows test note'; }; document.querySelector('[data-section=saved]').click(); true")
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-saved button')).find(b => b.textContent === 'Export open tabs…').click(); true")
                end = time.monotonic() + 30
                while time.monotonic() < end:
                    items = app.downloads.list()
                    if items and items[0]['state'] == 'completed' and Path(target).is_file():
                        break
                    time.sleep(0.1)
                assert Path(target).is_file(), 'capsule was not downloaded through WebView2'
                data = capsules.parse(Path(target).read_text(encoding='utf-8'))
                assert data['note'] == 'Windows test note' and data['tabs'][0]['url'] == address + '?startup-policy-enabled', f'capsule content invalid: {data}'
                backend._download_picker = None
                # Open a completed downloaded JSON file through the actual toolbar bridge.
                toolbar.evaluate_js("document.querySelector('[data-section=downloads]').click(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#download-list button')).find(b => b.textContent === 'Preview')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#download-list button')).find(b => b.textContent === 'Preview')"), 'completed download did not reach toolbar'
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#download-list button')).find(b => b.textContent === 'Preview').click(); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!document.querySelector('#download-preview .file-text')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("document.querySelector('#download-preview .file-text').textContent.includes('Windows test note')"), 'downloaded text preview failed'
                # Inspect a ZIP and a text member without extracting any archive path.
                archive_path = Path(folder) / 'viewer.zip'
                archive_entry = '../' + Path(folder).name + '-sample.txt'
                def png_chunk(kind, data):
                    return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
                png = (b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB', 1, 1, 8, 6, 0, 0, 0))
                       + png_chunk(b'IDAT', zlib.compress(b'\x00\xff\x00\x00\xff')) + png_chunk(b'IEND', b''))
                with zipfile.ZipFile(archive_path, 'w') as archive:
                    archive.writestr(archive_entry, '<img src=x onerror=alert(1)>')
                    archive.writestr('../' + Path(folder).name + '-image.png', png)
                archive_id = app.downloads.begin(str(archive_path), address)
                app.downloads.update(archive_id, archive_path.stat().st_size, archive_path.stat().st_size, 'completed')
                toolbar.evaluate_js('refresh(); true')
                selector = "#download-list [data-download-id='" + archive_id + "']"
                end = time.monotonic() + 10
                while not toolbar.evaluate_js('!!document.querySelector(' + json.dumps(selector) + ')') and time.monotonic() < end:
                    time.sleep(0.1)
                toolbar.evaluate_js('Array.from(document.querySelectorAll(' + json.dumps(selector + ' button') + ")).find(b => b.textContent === 'Preview').click(); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#download-preview button')).find(b => b.textContent === 'Preview text')") and time.monotonic() < end:
                    time.sleep(0.1)
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#download-preview button')).find(b => b.textContent === 'Preview text').click(); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!document.querySelector('#download-preview .file-text')") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("document.querySelector('#download-preview .file-text').textContent.includes('<img')"), 'ZIP text preview failed'
                assert toolbar.evaluate_js("document.querySelector('#download-preview img') === null"), 'ZIP text was interpreted as HTML'
                assert not Path(folder).parent.joinpath(Path(folder).name + '-sample.txt').exists(), 'archive preview extracted a file'
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#download-preview button')).find(b => b.textContent === 'Back to file').click(); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#download-preview button')).find(b => b.textContent === 'Preview media')") and time.monotonic() < end:
                    time.sleep(0.1)
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#download-preview button')).find(b => b.textContent === 'Preview media').click(); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!!document.querySelector('#download-preview img.file-media') && document.querySelector('#download-preview img.file-media').naturalWidth === 1") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!!document.querySelector('#download-preview img.file-media') && document.querySelector('#download-preview img.file-media').naturalWidth === 1"), 'ZIP image did not render'
                assert not Path(folder).parent.joinpath(Path(folder).name + '-image.png').exists(), 'archive image preview extracted a file'
                print('::notice::Windows downloaded text and ZIP text/image previews passed without extraction or HTML execution', flush=True)
                source = json.dumps({'version': 1, 'createdAt': 0, 'activeIndex': 0, 'note': 'Android',
                                     'tabs': [{'url': address.replace('/first', '/second'), 'title': 'Imported'}]})
                toolbar.evaluate_js('window.__capsuleImport = null; window.pywebview.api.capsule_import(' +
                                    json.dumps(source) + ').then(r => {window.__capsuleImport = r;}); true')
                end = time.monotonic() + 20
                while toolbar.evaluate_js('window.__capsuleImport === null') and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js('window.__capsuleImport && window.__capsuleImport.ok'), 'capsule import through toolbar failed'
                assert len(app.tabs) == 2 and app.tabs[-1].url.endswith('/second'), 'imported page was not opened'
                imported = app.tabs[-1].handle
                assert imported.ready.wait(30) and imported.window.events.loaded.wait(30), 'imported WebView2 tab did not load'
                assert 'undefined' == imported.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.capsule_import)"), 'website received capsule bridge'
                print('::notice::Windows WebView2 capsule file export, Android-format import and bridge isolation passed', flush=True)
                # Mail service is mocked: the runner must never create a real external mailbox.
                from phormi_desktop import mail_lab
                original_request = mail_lab.request
                def fake_mail(provider, method, endpoint, data=None, token=''):
                    if endpoint == '/domains':
                        return {'hydra:member': [{'domain': 'mail.example', 'isActive': True, 'isPrivate': False}]}
                    if endpoint == '/accounts' and method == 'POST':
                        return {'id': 'test123', 'address': data['address']}
                    if endpoint == '/token': return {'token': 'test-only-token'}
                    if endpoint == '/messages': return {'hydra:member': [{'id': 'message1'}]}
                    if endpoint == '/messages/message1':
                        return {'from': {'address': 'sender@example.com'}, 'subject': '<img src=x onerror=alert(1)>', 'text': 'Inbox body'}
                    if endpoint == '/accounts/test123' and method == 'DELETE': return {}
                    raise AssertionError((provider, method, endpoint))
                try:
                    mail_lab.request = fake_mail
                    toolbar.evaluate_js("window.confirm = function(){return true;}; document.querySelector('[data-section=mail]').click(); Array.from(document.querySelectorAll('#section-mail button')).find(b => b.textContent === 'Create mailbox').click(); true")
                    end = time.monotonic() + 15
                    while not toolbar.evaluate_js("state.mailbox && state.mailbox.active") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("state.mailbox && state.mailbox.active"), 'mailbox create did not finish'
                    toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-mail button')).find(b => b.textContent === 'Refresh inbox').click(); true")
                    end = time.monotonic() + 15
                    while not toolbar.evaluate_js("document.getElementById('section-mail').textContent.includes('Inbox body')") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert toolbar.evaluate_js("document.getElementById('section-mail').textContent.includes('Inbox body')"), 'mail message not rendered'
                    assert toolbar.evaluate_js("document.querySelector('#section-mail img') === null"), 'mail text was interpreted as HTML'
                    assert 'undefined' == imported.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.mailbox_create)"), 'website received mailbox bridge'
                    toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-mail button')).find(b => b.textContent === 'Delete at provider').click(); true")
                    end = time.monotonic() + 15
                    while toolbar.evaluate_js("state.mailbox && state.mailbox.active") and time.monotonic() < end:
                        time.sleep(0.1)
                    assert not toolbar.evaluate_js("state.mailbox && state.mailbox.active"), 'mailbox deletion did not finish'
                    print('::notice::Windows mailbox UI, mocked provider lifecycle, text safety and bridge isolation passed', flush=True)
                finally:
                    mail_lab.request = original_request
                # A reminder is rendered as text and only signals for review, never runs code.
                toolbar.evaluate_js("document.querySelector('[data-section=reminders]').click(); true")
                toolbar.evaluate_js("""var reminderInput = document.getElementById('reminder-text');
                  reminderInput.value = '<img src=x onerror=alert(1)> reminder';
                  reminderInput.dispatchEvent(new Event('input'));
                  var d = new Date(Date.now() + 6000);
                  var local = new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0,19);
                  var reminderDate = document.getElementById('reminder-date'); reminderDate.value = local;
                  reminderDate.dispatchEvent(new Event('input'));
                  Array.from(document.querySelectorAll('#section-reminders button')).find(b => b.textContent === 'Save reminder').click(); true""")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("state.reminders && state.reminders.items.length === 1") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("state.reminders && state.reminders.items.length === 1"), 'reminder did not save'
                assert toolbar.evaluate_js("document.querySelector('#section-reminders img') === null"), 'reminder was interpreted as HTML'
                assert 'undefined' == imported.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.reminder_create)"), 'website received reminders bridge'
                toolbar.evaluate_js("togglePanel(false); true")
                end = time.monotonic() + 15
                while not toolbar.evaluate_js("!document.getElementById('reminders-due').hidden") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("!document.getElementById('reminders-due').hidden"), 'due reminder badge did not appear'
                toolbar.evaluate_js("document.getElementById('reminders-due').click(); true")
                assert toolbar.evaluate_js("!document.getElementById('section-reminders').hidden && document.getElementById('section-reminders').textContent.includes('Ready for review')"), 'due reminder was not displayed'
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-reminders button')).find(b => b.textContent === 'Remove').click(); true")
                end = time.monotonic() + 15
                while toolbar.evaluate_js("state.reminders.items.length") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("state.reminders.items.length === 0"), 'reminder removal did not finish'
                assert toolbar.evaluate_js("document.getElementById('reminders-due').hidden"), 'reminder badge did not clear'
                print('::notice::Windows in-app reminder UI, due badge, text safety and bridge isolation passed', flush=True)
                # Apply WebView2's document-script setting through the real trusted toolbar.
                toolbar.evaluate_js("document.querySelector('[data-section=security]').click(); true")
                assert toolbar.evaluate_js("document.getElementById('section-security').textContent.includes('Website JavaScript')"), 'security section missing'
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-security button')).find(b => b.textContent === 'Disable website JavaScript').click(); true")
                end = time.monotonic() + 15
                while toolbar.evaluate_js("state.websiteScripts !== false") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("state.websiteScripts === false"), 'script setting did not save'
                assert app.open_tab(address + '?disabled').ok
                test_page = app.tabs[-1].handle
                assert test_page.ready.wait(25) and test_page.window.events.loaded.wait(25), 'script-disabled page did not load'
                assert test_page.window.evaluate_js("typeof window.__siteScriptRan") == 'undefined', 'page script ran despite being disabled'
                assert test_page.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.set_website_scripts)") == 'undefined', 'website received security bridge'
                toolbar.evaluate_js("refresh(); true")
                end = time.monotonic() + 10
                while not toolbar.evaluate_js("!!Array.from(document.querySelectorAll('#section-security button')).find(b => b.textContent === 'Enable website JavaScript')") and time.monotonic() < end:
                    time.sleep(0.1)
                toolbar.evaluate_js("Array.from(document.querySelectorAll('#section-security button')).find(b => b.textContent === 'Enable website JavaScript').click(); true")
                end = time.monotonic() + 15
                while toolbar.evaluate_js("state.websiteScripts !== true") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("state.websiteScripts === true"), 'script setting did not restore'
                test_page.window.load_url(address + '?enabled')
                end = time.monotonic() + 15
                while test_page.window.evaluate_js("window.__siteScriptRan === true") is not True and time.monotonic() < end:
                    time.sleep(0.1)
                assert test_page.window.evaluate_js("window.__siteScriptRan === true") is True, 'page scripts did not run after re-enabling'
                print('::notice::Windows website script setting, new navigation and bridge isolation passed', flush=True)
                # Verify WebView2 itself clears real cookies and local storage in this profile.
                assert test_page.window.evaluate_js("document.cookie='phormi_clear_test=before; path=/'; localStorage.setItem('phormi_clear_test','before'); document.cookie.includes('phormi_clear_test=before') && localStorage.getItem('phormi_clear_test') === 'before'") is True
                assert first.window.evaluate_js("document.cookie.includes('phormi_clear_test=before') && localStorage.getItem('phormi_clear_test') === 'before'") is True, 'test tabs did not share profile data'
                toolbar.evaluate_js("window.confirm = function(){return true;}; document.querySelector('[data-section=security]').click(); Array.from(document.querySelectorAll('#section-security button')).find(b => b.textContent === 'Clear website data…').click(); true")
                end = time.monotonic() + 35
                while toolbar.evaluate_js("siteDataResult === null") and time.monotonic() < end:
                    time.sleep(0.1)
                assert toolbar.evaluate_js("siteDataResult && siteDataResult.ok"), 'WebView2 did not confirm clearing site data'
                assert 'undefined' == test_page.window.evaluate_js("typeof (window.pywebview && window.pywebview.api && window.pywebview.api.clear_site_data)"), 'website received site-data bridge'
                test_page.window.load_url(address + '?after-site-clear')
                end = time.monotonic() + 15
                while test_page.window.evaluate_js("location.search !== '?after-site-clear'") and time.monotonic() < end:
                    time.sleep(0.1)
                assert test_page.window.evaluate_js("!document.cookie.includes('phormi_clear_test=') && localStorage.getItem('phormi_clear_test') === null") is True, 'cookie or local storage survived clearing'
                print('::notice::Windows WebView2 site-data clearing removed test cookie and local storage', flush=True)
            except BaseException:
                error = traceback.format_exc()
                failures.append(error)
                print('::error::' + error.replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)
            finally:
                backend._download_picker = None
                try:
                    app.shutdown()
                    backend.quit()
                except Exception:
                    failures.append(traceback.format_exc())
        backend.configure_webview()
        backend.webview.start(func=verify, private_mode=private, storage_path=path)
        assert backend.wait_for_quit(), 'native closing did not finish'
    server.shutdown()
    server.server_close()
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
