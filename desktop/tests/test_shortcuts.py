import unittest
from phormi_desktop import shortcuts


class ShortcutTests(unittest.TestCase):
    def test_actions_and_modifiers(self):
        for key, ctrl, shift, alt, result in [
            (ord('L'), True, False, False, 'address'), (ord('D'), False, False, True, 'address'),
            (ord('T'), True, False, False, 'new'), (ord('W'), True, False, False, 'close'),
            (ord('N'), True, True, False, 'ghost'), (9, True, False, False, 'next'),
            (9, True, True, False, 'previous'), (0x74, False, False, False, 'reload'),
            (ord('R'), True, False, False, 'reload'), (ord('F'), True, False, False, 'find'),
            (0x25, False, False, True, 'back'), (0x27, False, False, True, 'forward'),
            (ord('T'), True, True, False, None), (ord('C'), True, False, False, None),
            (0x74, False, True, False, None), (ord('L'), True, False, True, None),
        ]:
            with self.subTest(key=key, ctrl=ctrl, shift=shift, alt=alt):
                self.assertEqual(result, shortcuts.action(key, ctrl, shift, alt))
