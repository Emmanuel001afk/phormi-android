"""Startup actions must never overtake older queued tab visibility actions."""
import threading
import unittest
from phormi_desktop.backend_pywebview import _Managed


class ManagedOrderingTest(unittest.TestCase):
    def test_actions_during_flush_run_after_older_actions(self):
        managed = _Managed(object())
        entered, proceed = threading.Event(), threading.Event()
        calls = []
        def slow():
            calls.append('first')
            entered.set()
            self.assertTrue(proceed.wait(5))
        managed.act(slow)
        managed.act(lambda: calls.append('older hide'))
        worker = threading.Thread(target=managed.flush)
        worker.start()
        self.assertTrue(entered.wait(5))
        self.assertFalse(managed.ready.is_set())
        managed.act(lambda: calls.append('newer show'))
        proceed.set()
        worker.join(5)
        self.assertFalse(worker.is_alive())
        self.assertTrue(managed.ready.is_set())
        self.assertEqual(calls, ['first', 'older hide', 'newer show'])

    def test_failed_action_does_not_strand_queue(self):
        managed = _Managed(object())
        def bad(): raise RuntimeError('failure')
        calls = []
        managed.act(bad)
        managed.act(lambda: calls.append('continued'))
        managed.flush()
        self.assertTrue(managed.ready.is_set())
        self.assertEqual(calls, ['continued'])
