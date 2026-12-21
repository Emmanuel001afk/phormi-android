"""Check that this Windows runner can host an unmodified pywebview WebView2 at all."""
import logging
import os
import sys
import tempfile
import threading
import traceback

import webview


class Annotation(logging.Handler):
    def emit(self, record):
        if record.levelno >= logging.ERROR:
            print('::error::pywebview: ' + self.format(record).replace('%', '%25').replace('\n', '%0A').replace('\r', '%0D'), flush=True)


def end(code, message):
    print(('::error::' if code else '::notice::') + message, flush=True)
    os._exit(code)


def main():
    logging.getLogger('pywebview').addHandler(Annotation())
    window = webview.create_window('Phormi WebView2 baseline', html='<html><body>ready</body></html>')
    def check():
        if not window.events.shown.wait(30):
            end(1, 'baseline window was not shown')
        if not window.events.loaded.wait(50):
            end(1, 'baseline WebView2 did not finish loading')
        try:
            if window.evaluate_js('document.body.textContent') != 'ready':
                end(1, 'baseline WebView2 returned unexpected page content')
            child = webview.create_window('Second baseline', html='<html><body>second</body></html>')
            if not child.events.loaded.wait(30):
                end(1, 'unmodified pywebview second WebView2 failed to load')
            if child.evaluate_js('document.body.textContent') != 'second':
                end(1, 'second WebView2 returned unexpected page content')
            end(0, 'unmodified pywebview loaded two WebView2 windows and executed JavaScript')
        except BaseException:
            end(1, traceback.format_exc().replace('\n', '%0A'))
    threading.Timer(75, lambda: end(1, 'baseline Windows WebView2 timed out')).start()
    with tempfile.TemporaryDirectory(prefix='phormi-baseline-') as folder:
        webview.start(func=check, private_mode=False, storage_path=folder)


if __name__ == '__main__':
    main()
