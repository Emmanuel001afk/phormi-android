"""Renderer discovery must not silently treat a working proxy as no renderer."""
import sys
import types
import unittest
from unittest.mock import patch

from phormi_desktop import platform


class RendererProbeTest(unittest.TestCase):
    def test_proxy_with_stale_renderer_uses_pywebviews_own_resolver(self):
        webview = types.ModuleType('webview')
        webview.renderer = None
        webview.screens = [(1024, 768)]
        guilib = types.ModuleType('webview.guilib')
        guilib.initialize = lambda: types.SimpleNamespace(renderer='edgechromium')
        with patch.dict(sys.modules, {'webview': webview, 'webview.guilib': guilib}):
            self.assertEqual('edgechromium', platform.current_renderer())

    def test_failed_resolver_never_guesses_isolation(self):
        webview = types.ModuleType('webview')
        webview.renderer = None
        webview.screens = []
        guilib = types.ModuleType('webview.guilib')
        def fail():
            raise RuntimeError('no GUI')
        guilib.initialize = fail
        with patch.dict(sys.modules, {'webview': webview, 'webview.guilib': guilib}):
            self.assertIsNone(platform.current_renderer())


if __name__ == '__main__':
    unittest.main()
