import unittest
from types import SimpleNamespace
from phormi_desktop.backend_pywebview import PyWebViewBackend, _Managed
from phormi_desktop.session import Session


class Shell:
    def _invoke(self, func): func()


class Core:
    def __init__(self):
        self.CanGoBack = False
        self.CanGoForward = True
        self.calls = []
    def GoBack(self): self.calls.append('back')
    def GoForward(self): self.calls.append('forward')
    def Reload(self): self.calls.append('reload')


class NavigationTest(unittest.TestCase):
    def test_uses_webview_controller_and_reports_unavailable(self):
        backend = PyWebViewBackend(Session('Default', False))
        backend._shell = Shell()
        core = Core()
        window = SimpleNamespace(native=SimpleNamespace(webview=SimpleNamespace(CoreWebView2=core)))
        handle = _Managed(window)
        self.assertFalse(backend.navigation(handle, 'reload'))
        handle.ready.set()
        self.assertFalse(backend.navigation(handle, 'back'))
        self.assertTrue(backend.navigation(handle, 'forward'))
        self.assertTrue(backend.navigation(handle, 'reload'))
        self.assertFalse(backend.navigation(handle, 'unexpected'))
        self.assertEqual(core.calls, ['forward', 'reload'])
        handle.closed = True
        self.assertFalse(backend.navigation(handle, 'reload'))
