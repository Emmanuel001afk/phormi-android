"""User-controlled Windows Default apps settings and safe protocol launch validation."""
from __future__ import annotations

import os
import sys
from urllib.parse import urlsplit

LINK_FLAG = '--open-web-link'


def link_target(args: list[str]) -> str | None:
    """Accept exactly one ordinary HTTP(S) URL, never additional application switches."""
    if len(args) != 2 or args[0] != LINK_FLAG:
        return None
    url = args[1]
    if (not isinstance(url, str) or not 0 < len(url) <= 4096
            or any(ord(char) < 32 or ord(char) == 127 for char in url)
            or any(char in url for char in ('"', '\\', ' '))):
        return None
    try:
        parts = urlsplit(url)
        if (parts.scheme.lower() not in ('http', 'https') or not parts.hostname
                or parts.username is not None or parts.password is not None):
            return None
        _ = parts.port
    except ValueError:
        return None
    return url


def open_settings(platform: str | None = None, opener=None) -> dict:
    if (platform or sys.platform) != 'win32':
        return {'ok': False, 'message': 'Default apps settings are available only on Windows.'}
    try:
        (opener or os.startfile)('ms-settings:defaultapps')  # type: ignore[attr-defined]
        return {'ok': True, 'message': 'Choose Phormi in Windows Default apps. This does not change your choice automatically.'}
    except (OSError, AttributeError):
        return {'ok': False, 'message': 'Could not open Windows Default apps. Open Windows Settings > Apps > Default apps.'}
