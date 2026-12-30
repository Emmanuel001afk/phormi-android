"""Browser-owned Windows shortcuts. Unlisted key combinations stay with the page or Windows."""


def action(key: int, ctrl: bool, shift: bool, alt: bool) -> str | None:
    # Win32 virtual-key codes: letters are uppercase ASCII, F5=0x74, Tab=9, arrows=0x25/0x27.
    if ctrl and not alt:
        if key == 0x09:
            return 'previous' if shift else 'next'
        if shift:
            return 'ghost' if key == 0x4E else None
        return {0x4C: 'address', 0x54: 'new', 0x57: 'close', 0x52: 'reload',
                0x46: 'find'}.get(key)
    if alt and not ctrl and not shift:
        return {0x44: 'address', 0x25: 'back', 0x27: 'forward'}.get(key)
    if not ctrl and not alt and not shift and key == 0x74:
        return 'reload'
    return None
