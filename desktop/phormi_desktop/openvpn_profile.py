"""Conservative preflight and canonicalisation for public VPN Gate profiles.

Nothing in this module runs an engine or installs a VPN. Never execute the original input. The
profile, its CA and endpoint come from an untrusted public feed: passing preflight does not verify
the server identity, protect against a malicious VPN operator, or prove that a tunnel works.
"""
from __future__ import annotations

import base64
import binascii
import ipaddress
import re
from dataclasses import dataclass

MAX_PROFILE_BYTES = 100_000
MAX_PEM_BYTES = 24_000
MAX_LINES = 4_000


class ProfileError(ValueError):
    """A profile does not fit the deliberately narrow public-server subset."""


@dataclass(frozen=True, repr=False)
class PreparedProfile:
    # Do not expose this string to the WebView, logs, exceptions or diagnostics: profiles may
    # include private keys. The caller must treat it as sensitive, despite public feed origins.
    config: str
    address: str
    port: int
    transport: str


_SIMPLE = {
    'client': {()},
    'nobind': {()},
    'persist-key': {()},
    'persist-tun': {()},
    'dev': {('tun',)},
    'proto': {('tcp',), ('tcp-client',), ('udp',)},
    'resolv-retry': {('infinite',)},
    'verb': {(str(n),) for n in range(0, 5)},
    'auth': {(name,) for name in ('SHA1', 'SHA256', 'SHA384', 'SHA512')},
    'cipher': {(name,) for name in ('AES-128-CBC', 'AES-192-CBC', 'AES-256-CBC',
                                     'AES-128-GCM', 'AES-256-GCM', 'CHACHA20-POLY1305')},
}
_CIPHERS = {item[0] for item in _SIMPLE['cipher']}
_TAG_LABELS = {
    'ca': {'CERTIFICATE'},
    'cert': {'CERTIFICATE'},
    'key': {'PRIVATE KEY', 'RSA PRIVATE KEY', 'EC PRIVATE KEY'},
}
_B64 = re.compile(r'^[A-Za-z0-9+/]+={0,2}$')
_PEM_BEGIN = re.compile(r'^-----BEGIN ([A-Z0-9 ]+)-----$')


def _pem(block: list[str], name: str) -> str:
    if len(block) < 3:
        raise ProfileError('An inline credential is incomplete.')
    match = _PEM_BEGIN.fullmatch(block[0])
    if not match or match.group(1) not in _TAG_LABELS[name]:
        raise ProfileError('An inline credential has an unsupported format.')
    label = match.group(1)
    if block[-1] != f'-----END {label}-----':
        raise ProfileError('An inline credential is incomplete.')
    body = ''.join(block[1:-1])
    if len(body) > MAX_PEM_BYTES * 4 // 3 + 4 or not _B64.fullmatch(body):
        raise ProfileError('An inline credential is invalid or too large.')
    try:
        raw = base64.b64decode(body, validate=True)
    except (ValueError, binascii.Error) as error:
        raise ProfileError('An inline credential is invalid.') from error
    if not raw or len(raw) > MAX_PEM_BYTES:
        raise ProfileError('An inline credential is invalid or too large.')
    # Canonicalise instead of copying arbitrary parser syntax to the engine.
    lines = [body[i:i + 64] for i in range(0, len(body), 64)]
    return '\n'.join([f'<{name}>', f'-----BEGIN {label}-----', *lines,
                      f'-----END {label}-----', f'</{name}>'])


def prepare_profile(config: str, expected_address: str) -> PreparedProfile:
    if not isinstance(config, str):
        raise ProfileError('The profile is not text.')
    try:
        if len(config.encode('utf-8')) > MAX_PROFILE_BYTES:
            raise ProfileError('The profile is too large.')
        address = ipaddress.ip_address(expected_address)
    except (UnicodeError, ValueError, TypeError) as error:
        raise ProfileError('The profile or server address is invalid.') from error
    if (not address.is_global or address.is_multicast or address.is_reserved
            or getattr(address, 'scope_id', None) is not None):
        raise ProfileError('The server address is not a public IP address.')
    lines = config.lstrip('\ufeff').splitlines()
    if len(lines) > MAX_LINES:
        raise ProfileError('The profile has too many lines.')
    directives: dict[str, tuple[str, ...]] = {}
    blocks: dict[str, str] = {}
    block_name = None
    block: list[str] = []
    for raw in lines:
        if any(ord(c) < 32 and c != '\t' for c in raw):
            raise ProfileError('The profile contains a control character.')
        line = raw.strip()
        if block_name is not None:
            if line == f'</{block_name}>':
                blocks[block_name] = _pem(block, block_name)
                block_name = None
                block = []
            else:
                # No nested OpenVPN blocks, comments or PEM headers are accepted here.
                if line.startswith('<'):
                    raise ProfileError('An inline credential contains unsupported content.')
                if line:
                    block.append(line)
            continue
        if not line or line.startswith(('#', ';')):
            continue
        if line.startswith('<'):
            tag = re.fullmatch(r'<(ca|cert|key)>', line)
            if not tag or tag.group(1) in blocks:
                raise ProfileError('The profile contains an unsupported or duplicate block.')
            block_name = tag.group(1)
            continue
        if any(char in line for char in ('"', "'", '\\', '#', ';')):
            raise ProfileError('The profile contains unsupported option syntax.')
        parts = line.split()
        name, args = parts[0], tuple(parts[1:])
        if name in directives:
            raise ProfileError('The profile contains duplicate directives.')
        if name == 'remote':
            if len(args) != 2:
                raise ProfileError('The server endpoint is invalid.')
            try:
                endpoint = ipaddress.ip_address(args[0])
                port = int(args[1])
            except ValueError as error:
                raise ProfileError('The server endpoint is invalid.') from error
            if endpoint != address or not args[1].isascii() or not args[1].isdigit() or not 1 <= port <= 65535:
                raise ProfileError('The server endpoint does not match the directory.')
            args = (str(endpoint), str(port))
        elif name == 'data-ciphers':
            if len(args) != 1 or not args[0] or any(part not in _CIPHERS for part in args[0].split(':')):
                raise ProfileError('The profile requires unsupported ciphers.')
        elif name not in _SIMPLE or args not in _SIMPLE[name]:
            raise ProfileError('The profile contains an unsupported option.')
        directives[name] = args
    if block_name is not None:
        raise ProfileError('An inline credential is incomplete.')
    if not {'client', 'dev', 'proto', 'remote'} <= directives.keys() or 'ca' not in blocks:
        raise ProfileError('The profile is missing required client, endpoint or CA information.')
    if ('cert' in blocks) != ('key' in blocks):
        raise ProfileError('The profile requires both a client certificate and key.')
    # A fixed privilege boundary even if later engine defaults change. Engine-side server push
    # validation, isolation and lifecycle control remain separate requirements.
    canonical = ['script-security 0']
    for name in ('client', 'dev', 'proto', 'remote', 'cipher', 'data-ciphers', 'auth',
                 'resolv-retry', 'nobind', 'persist-key', 'persist-tun', 'verb'):
        if name in directives:
            canonical.append(' '.join((name, *directives[name])))
    canonical.extend(blocks[name] for name in ('ca', 'cert', 'key') if name in blocks)
    endpoint, port = directives['remote']
    return PreparedProfile('\n'.join(canonical) + '\n', endpoint, int(port), directives['proto'][0])
