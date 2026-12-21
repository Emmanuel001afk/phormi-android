"""Per-host request mode for WebView2.

Windows normally requests the desktop site. The mobile option changes the user-agent
header; it does not promise device emulation, touch input or mobile client hints.
"""
from __future__ import annotations

import re
from urllib.parse import urlsplit


def host(url: str) -> str | None:
    try:
        parsed = urlsplit(url)
        if parsed.scheme.lower() not in ('http', 'https') or not parsed.hostname:
            return None
        name = parsed.hostname.lower().rstrip('.')
        return name[4:] if name.startswith('www.') else name
    except (TypeError, ValueError):
        return None


def resolve(url: str, choices: dict[str, str]) -> str:
    return 'mobile' if choices.get(host(url) or '') == 'mobile' else 'desktop'


def mobile_user_agent(default: str) -> str:
    match = re.search(r'Chrome/(\d+)', default or '')
    major = match.group(1) if match else '120'
    return ('Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 '
            f'(KHTML, like Gecko) Chrome/{major}.0.0.0 Mobile Safari/537.36')
