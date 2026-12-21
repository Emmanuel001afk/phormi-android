"""Windows VPN uses OS profiles and never treats a request as a connection."""
import json
import subprocess
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

from phormi_desktop import windows_vpn


def response(profiles, shared=True):
    return SimpleNamespace(returncode=0, stdout=json.dumps({'profiles': profiles, 'sharedAvailable': shared}))


def row(name='Office VPN', status='Disconnected', shared=False):
    return {'name': name, 'server': 'vpn.example', 'type': 'Ikev2', 'status': status, 'shared': shared}


class WindowsVpnTest(unittest.TestCase):
    def make(self, rows, *, shared=True):
        run = Mock(return_value=response(rows, shared))
        launch = Mock()
        service = windows_vpn.WindowsVpn(platform='win32', run=run, launch=launch,
                                         environ={'SystemRoot': r'C:\Windows'})
        return service, run, launch

    def test_queries_fixed_script_and_parses_os_status(self):
        service, run, _ = self.make([row(status='Connected')])
        result = service.profiles()
        self.assertTrue(result.ok)
        self.assertEqual('Connected', result.profiles[0].status)
        command = run.call_args.args[0]
        self.assertIn('-NonInteractive', command)
        self.assertEqual(windows_vpn._QUERY, command[-1])
        self.assertNotIn('Office VPN', command[-1])
        self.assertEqual(12, run.call_args.kwargs['timeout'])

    def test_request_uses_os_dialog_no_credentials_and_does_not_claim_connected(self):
        service, _, launch = self.make([row(name='Office & Lab')])
        result = service.request('Office & Lab', False, True)
        self.assertTrue(result.ok)
        self.assertIn('not a confirmed connection', result.message)
        args = launch.call_args.args[0]
        self.assertEqual(['-d', 'Office & Lab'], args[-2:])
        self.assertNotIn('shell', launch.call_args.kwargs)

    def test_disconnect_only_if_windows_reports_connected(self):
        service, _, launch = self.make([row(status='Disconnected')])
        self.assertFalse(service.request('Office VPN', False, False).ok)
        launch.assert_not_called()
        service, _, launch = self.make([row(status='Connected')])
        self.assertTrue(service.request('Office VPN', False, False).ok)
        self.assertEqual(['-h', 'Office VPN'], launch.call_args.args[0][-2:])

    def test_refuses_ambiguous_stale_unsafe_and_incomplete_profile_lists(self):
        for rows, shared, name in (([row(), row(shared=True)], True, 'Office VPN'),
                                   ([row()], False, 'Office VPN'),
                                   ([row()], True, 'stale'),
                                   ([row(name='-unsafe')], True, '-unsafe'),
                                   ([row(name='bad\nname')], True, 'bad\nname')):
            with self.subTest(rows=rows, shared=shared, name=name):
                service, _, launch = self.make(rows, shared=shared)
                self.assertFalse(service.request(name, False, True).ok)
                launch.assert_not_called()

    def test_failures_and_non_windows_are_honest(self):
        service = windows_vpn.WindowsVpn(platform='win32', run=Mock(side_effect=subprocess.TimeoutExpired('ps', 12)))
        self.assertFalse(service.profiles().ok)
        self.assertFalse(windows_vpn.parse_profiles('not json').ok)
        self.assertFalse(windows_vpn.WindowsVpn(platform='linux').profiles().ok)
        opened = []
        service = windows_vpn.WindowsVpn(platform='win32', open_path=opened.append)
        self.assertTrue(service.open_settings().ok)
        self.assertEqual(['ms-settings:network-vpn'], opened)
