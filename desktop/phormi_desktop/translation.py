"""Build an explicit third-party translation request for a public web address.

The service receives the page URL, including its query string. The UI must obtain
consent before calling this; fragments and userinfo are never forwarded.
"""
from __future__ import annotations

import ipaddress
from urllib.parse import urlencode, urlsplit, urlunsplit

LANGUAGES = {
    'English': 'en', 'French': 'fr', 'Spanish': 'es', 'Portuguese': 'pt',
    'German': 'de', 'Italian': 'it', 'Arabic': 'ar', 'Hindi': 'hi',
    'Chinese (simplified)': 'zh-CN', 'Japanese': 'ja', 'Korean': 'ko',
    'Yoruba': 'yo', 'Hausa': 'ha', 'Igbo': 'ig', 'Swahili': 'sw',
}


def translate_url(url: str, language: str) -> str | None:
    if language not in LANGUAGES or not isinstance(url, str) or len(url) > 4096:
        return None
    if any(ord(c) < 32 for c in url):
        return None
    try:
        source = urlsplit(url)
        host = (source.hostname or '').lower().rstrip('.')
        if (source.scheme.lower() not in ('http', 'https') or not host
                or source.username is not None or source.password is not None
                or host == 'localhost' or host.endswith(('.localhost', '.local', '.internal'))):
            return None
        _ = source.port
        try:
            if not ipaddress.ip_address(host).is_global:
                return None
        except ValueError:
            if '.' not in host:
                return None
        clean_url = urlunsplit((source.scheme, source.netloc, source.path, source.query, ''))
        return 'https://translate.google.com/translate?' + urlencode({
            'sl': 'auto', 'tl': LANGUAGES[language], 'u': clean_url,
        })
    except ValueError:
        return None
