"""Privacy-conservative, opt-in search suggestions from the chosen provider.

Never sends URL-like text, follows redirects, sends cookies or reads an unbounded
response. Callers enforce opt-in and disable network requests in Ghost sessions.
"""
from __future__ import annotations

import json
import unicodedata
from urllib.error import URLError
from urllib.parse import quote_plus
from urllib.request import HTTPRedirectHandler, Request, build_opener

MAX_RESPONSE_BYTES = 65_536
MAX_RESULTS = 8


def provider_url(provider: str, text: str) -> str | None:
    query = str(text or '').strip()
    if (not 2 <= len(query) <= 100 or query.lower() == 'localhost'
            or any(unicodedata.category(c) == 'Cc' or c in '.:/@\\?#' for c in query)):
        return None
    encoded = quote_plus(query)
    templates = {
        'Google': 'https://suggestqueries.google.com/complete/search?client=firefox&q=',
        'Bing': 'https://api.bing.com/osjson.aspx?query=',
        'DuckDuckGo': 'https://duckduckgo.com/ac/?type=list&q=',
        'YouTube': 'https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=',
    }
    prefix = templates.get(provider)
    return prefix + encoded if prefix else None


def parse_response(data: bytes) -> list[str]:
    if len(data) > MAX_RESPONSE_BYTES:
        return []
    try:
        body = json.loads(data.decode('utf-8'))
    except (UnicodeError, ValueError):
        return []
    if not isinstance(body, list):
        return []
    if len(body) >= 2 and isinstance(body[1], list):
        candidates = body[1]
    elif all(isinstance(item, dict) for item in body):
        candidates = [item.get('phrase') for item in body]
    else:
        return []
    result: list[str] = []
    seen: set[str] = set()
    for value in candidates[:30]:
        if not isinstance(value, str):
            continue
        value = value.strip()
        key = value.casefold()
        if (not value or len(value) > 160 or key in seen
                or any(unicodedata.category(c) == 'Cc' for c in value)):
            continue
        seen.add(key)
        result.append(value)
        if len(result) == MAX_RESULTS:
            break
    return result


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch(provider: str, text: str) -> list[str]:
    url = provider_url(provider, text)
    if not url:
        return []
    request = Request(url, headers={'Accept': 'application/json', 'Accept-Encoding': 'identity'})
    try:
        with build_opener(_NoRedirect()).open(request, timeout=3) as response:
            if response.status != 200:
                return []
            return parse_response(response.read(MAX_RESPONSE_BYTES + 1))
    except (OSError, URLError, ValueError):
        return []
