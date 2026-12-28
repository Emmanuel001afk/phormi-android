"""Consent-driven, bounded VPN Gate directory preview.

This is directory discovery only: remote profiles are not retained or executed. A server row
is not an endorsement, a connection, or a promise that the profile is safe. Provider-reported
measurements and log policies cannot be independently verified by this code.
"""
from __future__ import annotations

import base64
import binascii
import csv
import io
import ipaddress
import time
from dataclasses import dataclass
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener

from .openvpn_profile import ProfileError, prepare_profile

MAX_BYTES = 5_000_000
MAX_ROWS = 400
MAX_PROFILE_BYTES = 100_000
FETCH_BUDGET = 25.0
READ_TIMEOUT = 10.0


@dataclass(frozen=True)
class Source:
    label: str
    url: str


SOURCES = (
    Source('VPN Gate', 'https://www.vpngate.net/api/iphone/'),
    Source('Community mirror', 'https://raw.githubusercontent.com/sinspired/VpngateAPI/main/servers.csv'),
)
COLUMNS = ('HostName', 'IP', 'Score', 'Ping', 'Speed', 'CountryLong', 'CountryShort',
           'NumVpnSessions', 'Uptime', 'TotalUsers', 'TotalTraffic', 'LogType', 'Operator',
           'Message', 'OpenVPN_ConfigData_Base64')


class DirectoryError(ValueError):
    pass


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # A remote directory must not redirect Phormi to a local service or a different host.
        return None


def _label(value: str, limit: int = 160) -> str:
    return ''.join(c for c in value.strip()[:limit]
                   if ord(c) >= 32 and ord(c) != 127 and not 0xD800 <= ord(c) <= 0xDFFF)


def _number(value: str, default: int = 0) -> int:
    try:
        number = int(value.strip())
        return min(max(number, 0), 10**15)
    except (ValueError, AttributeError):
        return default


def _decode_profile(encoded: str) -> str | None:
    """Reject malformed cells; this is NOT permission to execute the returned data."""
    compact = ''.join(encoded.split())
    if not compact or len(compact) > (MAX_PROFILE_BYTES * 4 // 3 + 8):
        return None
    try:
        raw = base64.b64decode(compact, altchars=b'-_', validate=True)
        if len(raw) > MAX_PROFILE_BYTES:
            return None
        config = raw.decode('utf-8-sig')
    except (ValueError, UnicodeError, binascii.Error):
        return None
    lines = [line.strip() for line in config.splitlines() if line.strip()
             and not line.lstrip().startswith(('#', ';'))]
    names = [line.split(None, 1)[0].lower() for line in lines]
    if (any(line.lower().startswith('remote ') and len(line.split()) > 1 for line in lines)
            and ('<ca>' in names or 'ca' in names) and ('proto' in names or 'dev' in names)):
        return config
    return None


def parse_csv(payload: str, source_label: str) -> list[dict]:
    if not isinstance(payload, str) or len(payload) > MAX_BYTES:
        raise DirectoryError('The directory is invalid or too large.')
    names = {name.casefold(): index for index, name in enumerate(COLUMNS)}
    entries: list[dict] = []
    found_header = False
    try:
        rows = csv.reader(io.StringIO(payload, newline=''), strict=True)
        for row in rows:
            if not row:
                continue
            head = row[0].lstrip('\ufeff').strip()
            if head.startswith('#'):
                header = [head[1:].strip()] + [value.strip() for value in row[1:]]
                lowered = [value.casefold() for value in header]
                if 'ip' in lowered and 'openvpn_configdata_base64' in lowered:
                    if len(set(lowered)) != len(lowered):
                        raise DirectoryError('The directory contains duplicate column names.')
                    names = {value: index for index, value in enumerate(lowered)}
                    found_header = True
                continue
            if head.startswith('*'):
                continue
            if not found_header:
                raise DirectoryError('The directory header is missing.')
            def field(name: str) -> str:
                index = names.get(name.casefold(), -1)
                return row[index] if 0 <= index < len(row) else ''
            address = field('IP').strip()
            try:
                address = str(ipaddress.ip_address(address))
            except ValueError:
                continue
            config = _decode_profile(field('OpenVPN_ConfigData_Base64'))
            if config is None:
                continue
            try:
                prepare_profile(config, address)
                profile_preflight = True
            except ProfileError:
                profile_preflight = False
            # Never send the profile or its embedded keys to the toolbar.
            del config
            entries.append({
                'profilePreflight': profile_preflight,
                'ip': address,
                'host': _label(field('HostName')),
                'country': _label(field('CountryLong')) or 'Unknown',
                'countryCode': _label(field('CountryShort'), 12),
                'operator': _label(field('Operator')),
                'logPolicy': _label(field('LogType')),
                'score': _number(field('Score')),
                'ping': _number(field('Ping')),
                'speed': _number(field('Speed')),
                'sessions': _number(field('NumVpnSessions')),
                'sources': [_label(source_label, 80)],
            })
            if len(entries) >= MAX_ROWS:
                break
    except csv.Error as error:
        raise DirectoryError('The directory CSV could not be read.') from error
    if not found_header:
        raise DirectoryError('The directory header is missing.')
    return entries


def _download(source: Source, deadline: float) -> tuple[str, int]:
    if source not in SOURCES:
        raise DirectoryError('Unknown directory source.')
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise DirectoryError('Directory fetch timed out.')
    request = Request(source.url, headers={'Accept': 'text/csv, text/plain',
                                            'User-Agent': 'Phormi-Desktop-VPN-Directory/1'})
    try:
        opener = build_opener(_NoRedirect())
        with opener.open(request, timeout=min(READ_TIMEOUT, remaining)) as response:
            declared = response.headers.get('Content-Length')
            if declared and (not declared.isdecimal() or int(declared) > MAX_BYTES):
                raise DirectoryError('Directory response is too large or invalid.')
            data = bytearray()
            while True:
                if time.monotonic() >= deadline:
                    raise DirectoryError('Directory fetch timed out.')
                chunk = response.read1(min(65536, MAX_BYTES + 1 - len(data)))
                if not chunk:
                    break
                data.extend(chunk)
                if len(data) > MAX_BYTES:
                    raise DirectoryError('Directory response is too large.')
            return data.decode('utf-8-sig', errors='replace'), len(data)
    except (OSError, URLError, HTTPError, TimeoutError, ValueError) as error:
        if isinstance(error, DirectoryError):
            raise
        raise DirectoryError('Source was unavailable, timed out or redirected.') from error


def fetch_directory(fetch=_download) -> dict:
    deadline = time.monotonic() + FETCH_BUDGET
    merged: dict[str, dict] = {}
    outcomes = []
    for source in SOURCES:
        try:
            payload, count = fetch(source, deadline)
            servers = parse_csv(payload, source.label)
            outcomes.append({'source': source.label, 'ok': True, 'count': len(servers), 'bytes': count})
            for server in servers:
                existing = merged.get(server['ip'])
                if existing:
                    if source.label not in existing['sources']:
                        existing['sources'].append(source.label)
                elif len(merged) < MAX_ROWS:
                    merged[server['ip']] = server
        except (DirectoryError, OSError, ValueError):
            outcomes.append({'source': source.label, 'ok': False, 'count': 0, 'bytes': 0})
    servers = sorted(merged.values(), key=lambda row: (-row['score'], row['ping'], row['ip']))
    ok = any(item['ok'] for item in outcomes)
    return {'ok': ok, 'servers': servers, 'sources': outcomes,
            'message': ('Directory fetched. These server claims and profiles are unverified; connection is not available yet.'
                        if ok else 'No public directory was available. Check your connection and try again.')}
