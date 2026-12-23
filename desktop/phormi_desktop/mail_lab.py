"""Explicit, session-only disposable mailboxes at fixed public HTTPS providers.

Mailbox passwords and bearer tokens stay in Python memory and are never returned to the
webview or written by this module. Public mailbox operators can read mail; do not use this
for sensitive accounts. Redirects are refused and responses, request count and time are
bounded. Closing Phormi forgets the local credentials, not necessarily the remote mailbox.
"""
from __future__ import annotations

import json
import re
import secrets
import threading
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener

PROVIDERS = {'mailtm': ('Mail.tm', 'https://api.mail.tm'), 'mailgw': ('Mail.gw', 'https://api.mail.gw')}
MAX_RESPONSE = 512_000
MAX_MESSAGES = 5
MAX_TEXT = 20_000
_ID = re.compile(r'^[A-Za-z0-9_-]{1,128}$')
_DOMAIN = re.compile(r'^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$')


class MailError(Exception):
    pass


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(provider_id: str, method: str, path: str, data: dict | None = None,
            token: str = '') -> dict:
    if not isinstance(provider_id, str) or provider_id not in PROVIDERS or method not in ('GET', 'POST', 'DELETE'):
        raise MailError('Unknown mailbox provider or request.')
    # Every path is selected by code and IDs are validated before constructing it.
    if not re.fullmatch(r'/(?:domains|accounts|token|messages)(?:/[A-Za-z0-9_-]{1,128})?', path):
        raise MailError('Invalid mailbox request.')
    if not isinstance(token, str) or len(token) > 8192 or any(ord(c) < 32 or ord(c) == 127 for c in token):
        raise MailError('The mailbox session is invalid.')
    payload = json.dumps(data, ensure_ascii=True).encode('utf-8') if data is not None else None
    headers = {'Accept': 'application/json', 'Accept-Encoding': 'identity', 'User-Agent': 'Phormi/1.0'}
    if payload is not None:
        headers['Content-Type'] = 'application/json'
    if token:
        headers['Authorization'] = 'Bearer ' + token
    req = Request(PROVIDERS[provider_id][1] + path, data=payload, headers=headers, method=method)
    try:
        with build_opener(_NoRedirect()).open(req, timeout=15) as response:
            raw = response.read(MAX_RESPONSE + 1)
            if len(raw) > MAX_RESPONSE:
                raise MailError('The mailbox service response was too large.')
            if not raw:
                return {}
            body = json.loads(raw.decode('utf-8'))
            if not isinstance(body, dict):
                raise MailError('The mailbox service returned an unexpected response.')
            return body
    except HTTPError as error:
        raise MailError(f'The mailbox service returned HTTP {error.code}.') from None
    except (OSError, URLError, ValueError, UnicodeError):
        raise MailError('Could not reach the mailbox service or read its response.') from None


def _members(data: dict) -> list:
    for key in ('hydra:member', 'member', 'members'):
        value = data.get(key)
        if isinstance(value, list):
            return value
    return []


def _safe_text(value: object, limit: int) -> str:
    if not isinstance(value, str):
        return ''
    return ''.join(c for c in value[:limit] if not 0xD800 <= ord(c) <= 0xDFFF)


class MailLab:
    def __init__(self):
        self._lock = threading.Lock()
        self._mailbox: dict | None = None

    def state(self) -> dict:
        # No tokens, passwords or messages cross the bridge in this summary.
        box = self._mailbox
        return {'active': bool(box), 'address': box['address'] if box else '',
                'provider': PROVIDERS[box['provider']][0] if box else ''}

    def create(self, provider_id: str) -> dict:
        if not isinstance(provider_id, str) or provider_id not in PROVIDERS:
            return {'ok': False, 'message': 'Choose Mail.tm or Mail.gw.'}
        if not self._lock.acquire(blocking=False):
            return {'ok': False, 'message': 'Wait for the current mailbox operation.'}
        attempted_creation = False
        try:
            if self._mailbox:
                return {'ok': False, 'message': 'Delete or forget the current mailbox first.'}
            domains = request(provider_id, 'GET', '/domains')
            eligible = []
            for item in _members(domains)[:100]:
                if not isinstance(item, dict) or item.get('isActive', True) is not True or item.get('isPrivate', False) is not False:
                    continue
                domain = item.get('domain')
                if isinstance(domain, str) and _DOMAIN.fullmatch(domain.lower()):
                    eligible.append(domain.lower())
            if not eligible:
                raise MailError('The provider has no available public mailbox domains.')
            address = 'phormi' + secrets.token_hex(8) + '@' + secrets.choice(eligible)
            password = secrets.token_urlsafe(24)
            attempted_creation = True
            account = request(provider_id, 'POST', '/accounts', {'address': address, 'password': password})
            account_id = account.get('id')
            returned_address = account.get('address')
            if (not isinstance(account_id, str) or not _ID.fullmatch(account_id)
                    or not isinstance(returned_address, str) or returned_address.lower() != address.lower()):
                raise MailError('The provider returned an invalid mailbox record.')
            token = request(provider_id, 'POST', '/token', {'address': address, 'password': password}).get('token')
            if not isinstance(token, str) or not token or len(token) > 8192 or any(ord(c) < 32 or ord(c) == 127 for c in token):
                raise MailError('The provider did not return a valid mailbox session.')
            self._mailbox = {'provider': provider_id, 'id': account_id, 'address': address, 'token': token}
            return {'ok': True, 'message': 'Mailbox created. The provider can read its messages; credentials stay in memory only.', **self.state()}
        except MailError as error:
            suffix = ' The account may exist at the provider, but Phormi could not sign in to manage it.' if attempted_creation else ''
            return {'ok': False, 'message': str(error) + suffix}
        finally:
            self._lock.release()

    def refresh(self) -> dict:
        if not self._lock.acquire(blocking=False):
            return {'ok': False, 'message': 'Wait for the current mailbox operation.', 'messages': []}
        try:
            box = self._mailbox
            if not box:
                return {'ok': False, 'message': 'Create a mailbox first.', 'messages': []}
            page = request(box['provider'], 'GET', '/messages', token=box['token'])
            messages = []
            for item in _members(page)[:MAX_MESSAGES]:
                if not isinstance(item, dict):
                    continue
                message_id = item.get('id')
                if not isinstance(message_id, str) or not _ID.fullmatch(message_id):
                    continue
                detail = request(box['provider'], 'GET', '/messages/' + message_id, token=box['token'])
                sender = detail.get('from')
                sender = sender.get('address', '') if isinstance(sender, dict) else ''
                body = _safe_text(detail.get('text'), MAX_TEXT)
                messages.append({'id': message_id, 'from': _safe_text(sender, 320),
                                 'subject': _safe_text(detail.get('subject'), 500),
                                 'text': body or 'No plain-text body was provided. HTML content is not displayed.'})
            return {'ok': True, 'message': f'Loaded {len(messages)} recent messages (up to {MAX_MESSAGES}).', 'messages': messages}
        except MailError as error:
            return {'ok': False, 'message': str(error), 'messages': []}
        finally:
            self._lock.release()

    def delete(self) -> dict:
        if not self._lock.acquire(blocking=False):
            return {'ok': False, 'message': 'Wait for the current mailbox operation.'}
        try:
            box = self._mailbox
            if not box:
                return {'ok': False, 'message': 'There is no active mailbox.'}
            request(box['provider'], 'DELETE', '/accounts/' + box['id'], token=box['token'])
            self._mailbox = None
            return {'ok': True, 'message': 'The provider accepted the mailbox deletion request.'}
        except MailError as error:
            return {'ok': False, 'message': str(error) + ' Deletion was not confirmed; Phormi kept the local session.'}
        finally:
            self._lock.release()

    def forget(self) -> dict:
        if not self._lock.acquire(blocking=False):
            return {'ok': False, 'message': 'Wait for the current mailbox operation.'}
        try:
            if not self._mailbox:
                return {'ok': False, 'message': 'There is no active mailbox.'}
            self._mailbox = None
            return {'ok': True, 'message': 'Forgot local access. The provider mailbox was not deleted.'}
        finally:
            self._lock.release()
