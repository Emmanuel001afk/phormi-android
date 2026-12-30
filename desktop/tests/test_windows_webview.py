import unittest
from phormi_desktop.windows_webview import is_window_move_message


class NativeFrameMoveTests(unittest.TestCase):
    def test_window_move_messages_are_recognised_without_blocking_normal_messages(self):
        self.assertTrue(is_window_move_message('["pywebviewMoveWindow", "[1,2]", "move"]'))
        self.assertTrue(is_window_move_message('["pywebviewMove\u0057indow", "[]", "x"]'))
        for value in ('[]', '["state", "{}", "x"]', '"FilesDropped"', '{}', '', None):
            with self.subTest(value=value):
                self.assertFalse(is_window_move_message(value))
