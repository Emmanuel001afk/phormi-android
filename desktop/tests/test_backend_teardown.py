"""The Windows shell is the last window closed; callers can wait for the close thread."""
import threading
import unittest

from phormi_desktop import session
from phormi_desktop.backend_pywebview import PyWebViewBackend, _Managed
from tests.test_browser import scratch


class BackendTeardownTest(unittest.TestCase):
    def test_quit_closes_pages_before_control_and_waits_for_native_close(self):
        config = session.parse_args(['--base-dir', scratch('phormi-close-')], renderer='edgechromium')
        backend = PyWebViewBackend(config)
        # This unit test uses fake forms, not a real WinForms shell (covered by integration).
        backend._shell = None
        entered, release = threading.Event(), threading.Event()
        order = []
        class Window:
            def __init__(self, name): self.name = name
            def destroy(self):
                order.append(self.name)
                if self.name == 'page':
                    entered.set()
                    release.wait(2)
        control = _Managed(Window('control'))
        page = _Managed(Window('page'))
        control.ready.set()
        page.ready.set()
        backend._control = control
        backend._managed = {id(control.window): control, id(page.window): page}
        thread = threading.Thread(target=backend.quit)
        thread.start()
        self.assertTrue(entered.wait(1))
        self.assertFalse(backend.wait_for_quit(0.01))
        release.set()
        thread.join(2)
        self.assertTrue(backend.wait_for_quit(1))
        self.assertEqual(['page', 'control'], order)
        self.assertEqual({}, backend._managed)
