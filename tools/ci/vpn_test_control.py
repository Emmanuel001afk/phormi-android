#!/usr/bin/env python3
"""Restart only the disposable CI OpenVPN server after an HTTP test signal."""
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import os
import signal
import threading

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != '/restart':
            self.send_error(404)
            return
        pid = int(Path('/tmp/phormi-openvpn-test/openvpn.pid').read_text())
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'restarting')
        self.wfile.flush()
        threading.Timer(1, os.kill, (pid, signal.SIGUSR1)).start()

HTTPServer(('10.55.0.1', 18082), Handler).serve_forever()
