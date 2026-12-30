"""Windows VPN profile access without embedding an Android or OpenVPN service.

Windows owns the profile, credentials, connection and routing. These operations only
query Windows' VPN Client module and open the standard RAS connection dialogs. No
connection is considered successful until Windows reports it as connected.
"""
from __future__ import annotations

import json
import ntpath
import os
import subprocess
import sys
from dataclasses import dataclass
from typing import Any, Callable, Optional

# Fixed script: profile names and all other user-controlled strings are never interpolated.
_QUERY = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try {
  $profiles = @()
  foreach ($p in @(Get-VpnConnection -ErrorAction Stop)) {
    $profiles += [pscustomobject]@{name=[string]$p.Name; server=[string]$p.ServerAddress; type=[string]$p.VpnType; status=[string]$p.ConnectionStatus; shared=$false}
  }
  $sharedAvailable = $true
  try {
    foreach ($p in @(Get-VpnConnection -AllUserConnection -ErrorAction Stop)) {
      $profiles += [pscustomobject]@{name=[string]$p.Name; server=[string]$p.ServerAddress; type=[string]$p.VpnType; status=[string]$p.ConnectionStatus; shared=$true}
    }
  } catch { $sharedAvailable = $false }
  [pscustomobject]@{profiles=@($profiles); sharedAvailable=$sharedAvailable} | ConvertTo-Json -Compress -Depth 4
} catch {
  [Console]::Error.WriteLine('Windows VPN profiles could not be read.')
  exit 1
}
"""


@dataclass(frozen=True)
class Profile:
    name: str
    server: str
    vpn_type: str
    status: str
    shared: bool


@dataclass(frozen=True)
class Result:
    ok: bool
    message: str
    profiles: tuple[Profile, ...] = ()
    shared_available: bool = False


def parse_profiles(raw: str) -> Result:
    """Parse OS output, without treating an unknown state as a connection."""
    try:
        data = json.loads(raw.lstrip('\ufeff'))
    except (ValueError, AttributeError):
        return Result(False, 'Windows returned an unreadable VPN profile list.')
    if not isinstance(data, dict) or not isinstance(data.get('profiles'), list):
        return Result(False, 'Windows returned an unreadable VPN profile list.')
    profiles = []
    for item in data['profiles']:
        if not isinstance(item, dict):
            return Result(False, 'Windows returned an unreadable VPN profile list.')
        name = item.get('name')
        if not isinstance(name, str) or not name.strip() or len(name) > 256:
            return Result(False, 'Windows returned an unreadable VPN profile list.')
        fields = [item.get('server', ''), item.get('type', ''), item.get('status', '')]
        if not all(isinstance(value, str) for value in fields) or type(item.get('shared')) is not bool:
            return Result(False, 'Windows returned an unreadable VPN profile list.')
        profiles.append(Profile(name, fields[0][:512], fields[1][:100], fields[2][:100] or 'Unknown', item['shared']))
    profiles.sort(key=lambda value: (value.name.casefold(), value.shared))
    if data.get('sharedAvailable') is not True:
        message = 'Some shared VPN profiles could not be read. Open Windows VPN settings to manage them.'
    elif profiles:
        message = 'Status is reported by Windows. Refresh after connecting or disconnecting.'
    else:
        message = 'No Windows VPN profiles found. Add one in Windows VPN settings.'
    return Result(True, message, tuple(profiles), data.get('sharedAvailable') is True)


class WindowsVpn:
    def __init__(self, platform: Optional[str] = None,
                 run: Callable[..., Any] = subprocess.run,
                 launch: Callable[..., Any] = subprocess.Popen,
                 open_path: Optional[Callable[[str], Any]] = None,
                 environ: Optional[dict[str, str]] = None) -> None:
        self.platform = platform if platform is not None else sys.platform
        self._run = run
        self._launch = launch
        self._open_path = open_path
        self._environ = os.environ if environ is None else environ

    def _system_tool(self, name: str) -> str:
        root = self._environ.get('SystemRoot', r'C:\Windows')
        return ntpath.join(root, 'System32', name)

    def profiles(self) -> Result:
        if self.platform != 'win32':
            return Result(False, 'Windows VPN profiles are available only on Windows.')
        powershell = self._system_tool(r'WindowsPowerShell\v1.0\powershell.exe')
        try:
            completed = self._run([powershell, '-NoLogo', '-NoProfile', '-NonInteractive', '-Command', _QUERY],
                                  capture_output=True, text=True, encoding='utf-8-sig', errors='replace',
                                  timeout=12, creationflags=0x08000000, check=False)
        except (OSError, subprocess.TimeoutExpired):
            return Result(False, 'Could not query Windows VPN profiles. Open Windows VPN settings instead.')
        if completed.returncode != 0 or len(completed.stdout) > 1_000_000:
            return Result(False, 'Could not query Windows VPN profiles. Open Windows VPN settings instead.')
        return parse_profiles(completed.stdout)

    def open_settings(self) -> Result:
        if self.platform != 'win32':
            return Result(False, 'Windows VPN settings are available only on Windows.')
        try:
            opener = self._open_path or os.startfile  # type: ignore[attr-defined]
            opener('ms-settings:network-vpn')
            return Result(True, 'Opened Windows VPN settings.')
        except (OSError, AttributeError):
            return Result(False, 'Could not open Windows VPN settings.')

    def request(self, name: str, shared: bool, connect: bool) -> Result:
        if self.platform != 'win32':
            return Result(False, 'Windows VPN controls are available only on Windows.')
        current = self.profiles()
        if not current.ok:
            return current
        if not current.shared_available:
            return Result(False, 'Windows could not verify shared profiles. Use Windows VPN settings instead.')
        if not isinstance(name, str) or type(shared) is not bool or type(connect) is not bool:
            return Result(False, 'Select a Windows VPN profile.')
        candidates = [profile for profile in current.profiles if profile.name == name and profile.shared == shared]
        if len(candidates) != 1:
            return Result(False, 'That Windows VPN profile is no longer available. Refresh the list.')
        # Rasphone selects by name. Never guess when personal and shared profiles collide.
        if sum(profile.name.casefold() == name.casefold() for profile in current.profiles) != 1:
            return Result(False, 'Windows has profiles with the same name. Use Windows VPN settings to choose the right one.')
        if name.lstrip().startswith(('-', '/')) or any(ord(char) < 32 for char in name):
            return Result(False, 'Use Windows VPN settings for this profile name.')
        if connect and candidates[0].status.casefold() == 'connected':
            return Result(False, 'Windows already reports this profile as connected.')
        if not connect and candidates[0].status.casefold() != 'connected':
            return Result(False, 'Windows does not currently report this profile as connected.')
        try:
            self._launch([self._system_tool('rasphone.exe'), '-d' if connect else '-h', name], close_fds=True)
        except OSError:
            return Result(False, 'Could not open the Windows VPN connection dialog.')
        return Result(True, 'Requested through Windows. This is not a confirmed connection; refresh to check status.')
