"""A session-only, user-initiated chat with a configured OpenAI-compatible endpoint.

The endpoint and key are provided in the trusted toolbar, never stored on disk. Page
text is included only when the user explicitly chooses it. Redirects are refused so a
credential cannot be forwarded to a different endpoint.
"""
from __future__ import annotations

import json
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

MAX_RESPONSE_BYTES = 262_144
MAX_PROMPT = 8000
MAX_PAGE = 12000
MAX_HISTORY = 12


class AskError(Exception):
    pass


def validate(endpoint: str, key: str, model: str, prompt: str) -> str | None:
    if not all(isinstance(value, str) for value in (endpoint, key, model, prompt)):
        return 'Provide an endpoint, API key, model and question.'
    try:
        url = urlsplit(endpoint.strip())
        if (url.scheme.lower() != 'https' or not url.hostname or url.username is not None
                or url.password is not None or url.fragment or len(endpoint) > 2048
                or any(ord(c) < 32 for c in endpoint)):
            return 'Enter an HTTPS API endpoint without credentials in the address.'
        _ = url.port
    except ValueError:
        return 'Enter a valid HTTPS API endpoint.'
    if not key.strip() or len(key) > 4096 or any(ord(c) < 32 for c in key):
        return 'Enter a valid API key.'
    if not model.strip() or len(model) > 200 or any(ord(c) < 32 for c in model):
        return 'Enter the provider’s exact model ID.'
    if not prompt.strip() or len(prompt) > MAX_PROMPT:
        return f'Enter a question of at most {MAX_PROMPT} characters.'
    return None


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request_reply(endpoint: str, key: str, model: str, prompt: str,
                  history: list[dict], page_text: str = '') -> str:
    problem = validate(endpoint, key, model, prompt)
    if problem:
        raise AskError(problem)
    messages = [dict(item) for item in history[-MAX_HISTORY:]
                if item.get('role') in ('user', 'assistant') and isinstance(item.get('content'), str)]
    content = prompt.strip()
    if page_text:
        content += '\n\nThe user explicitly included this page text as context:\n' + page_text[:MAX_PAGE]
    messages.append({'role': 'user', 'content': content})
    payload = json.dumps({'model': model.strip(), 'messages': messages}, ensure_ascii=False).encode('utf-8')
    request = Request(endpoint.strip(), data=payload, method='POST', headers={
        'Authorization': 'Bearer ' + key.strip(),
        'Content-Type': 'application/json', 'Accept': 'application/json', 'Accept-Encoding': 'identity',
    })
    try:
        with build_opener(_NoRedirect()).open(request, timeout=45) as response:
            raw = response.read(MAX_RESPONSE_BYTES + 1)
            if len(raw) > MAX_RESPONSE_BYTES:
                raise AskError('The provider response was too large.')
        body = json.loads(raw.decode('utf-8'))
        answer = body['choices'][0]['message']['content']
        if not isinstance(answer, str) or not answer.strip():
            raise AskError('The provider returned an empty or unsupported response.')
        return answer.strip()[:100_000]
    except HTTPError as error:
        raise AskError(f'The provider returned HTTP {error.code}. Check your settings and try again.') from None
    except (OSError, URLError, ValueError, KeyError, IndexError, TypeError, UnicodeError):
        raise AskError('Could not reach the provider or read its response. Check your settings and connection.') from None
