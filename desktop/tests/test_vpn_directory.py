"""Public VPN directory is bounded, untrusted data and never a connection."""
import base64
import csv
import io
import unittest
from unittest.mock import Mock, patch

from phormi_desktop import vpn_directory as directory


def profile(text='client\ndev tun\nproto udp\nremote example.invalid 1194\n<ca>\nCERT\n</ca>\n'):
    return base64.b64encode(text.encode()).decode()


def feed(*servers):
    out = io.StringIO(newline='')
    out.write('*vpn_servers\n')
    writer = csv.writer(out)
    writer.writerow(['#' + directory.COLUMNS[0], *directory.COLUMNS[1:]])
    writer.writerows(servers)
    out.write('*\n')
    return out.getvalue()


def row(ip='198.51.100.2', config=None, operator='Operator <script>'):
    return ['host', ip, '10', '32', '12345', 'Japan', 'JP', '5', '0', '0', '0',
            '2weeks', operator, 'message', config if config is not None else profile()]


class DirectoryTests(unittest.TestCase):
    def test_parsing_discards_profile_and_preserves_untrusted_text_as_data(self):
        servers = directory.parse_csv(feed(row()), 'Mirror')
        self.assertEqual(len(servers), 1)
        self.assertEqual(servers[0]['operator'], 'Operator <script>')
        self.assertEqual(servers[0]['ip'], '198.51.100.2')
        self.assertEqual(servers[0]['sources'], ['Mirror'])
        self.assertFalse(servers[0]['profilePreflight'])
        self.assertNotIn('config', servers[0])
        self.assertNotIn(profile(), repr(servers))

    def test_format_check_runs_without_exposing_profile(self):
        from tests.test_openvpn_profile import IP, PROFILE
        result = directory.parse_csv(feed(row(ip=IP, config=profile(PROFILE))), 'test')
        self.assertTrue(result[0]['profilePreflight'])
        self.assertNotIn(PROFILE, repr(result))
        self.assertNotIn('PRIVATE KEY', repr(result))
        bad = PROFILE + 'up evil.bat\n'
        result = directory.parse_csv(feed(row(ip=IP, config=profile(bad))), 'test')
        self.assertFalse(result[0]['profilePreflight'])
        self.assertNotIn('evil.bat', repr(result))

    def test_reordered_header_and_csv_quoted_values(self):
        values = dict(zip(directory.COLUMNS, row(operator='A, B')))
        columns = list(reversed(directory.COLUMNS))
        buf = io.StringIO(newline='')
        writer = csv.writer(buf)
        writer.writerow(['#' + columns[0], *columns[1:]])
        writer.writerow([values[name] for name in columns])
        self.assertEqual(directory.parse_csv(buf.getvalue(), 'x')[0]['operator'], 'A, B')

    def test_bad_rows_are_ignored_and_no_profile_is_a_safety_verdict(self):
        bad = [row(ip='http://localhost'), row(config='not-base64'), row(config=profile('client\n')),
               row(config=profile('client\nremote x\nproto udp\nca /tmp/untrusted\n'))]
        # A minimally recognisable profile with an unsafe path can be listed, never executed.
        rows = directory.parse_csv(feed(*bad), 'x')
        self.assertEqual(len(rows), 1)
        self.assertNotIn('/tmp/untrusted', repr(rows))

    def test_invalid_header_duplicate_columns_and_invalid_csv_fail_closed(self):
        with self.assertRaises(directory.DirectoryError):
            directory.parse_csv('<html>oops</html>', 'x')
        with self.assertRaises(directory.DirectoryError):
            directory.parse_csv('#IP,IP,OpenVPN_ConfigData_Base64\n', 'x')
        with self.assertRaises(directory.DirectoryError):
            directory.parse_csv('#IP,OpenVPN_ConfigData_Base64\n"bad', 'x')
        with self.assertRaises(directory.DirectoryError):
            directory.parse_csv('x' * (directory.MAX_BYTES + 1), 'x')

    def test_limits_invalid_numbers_and_server_count(self):
        value = row(operator='A\nB' + 'X' * 1000)
        value[2] = '-999'
        result = directory.parse_csv(feed(*([value] * (directory.MAX_ROWS + 5))), 'x')
        self.assertEqual(len(result), directory.MAX_ROWS)
        self.assertEqual(result[0]['score'], 0)
        self.assertNotIn('\n', result[0]['operator'])
        self.assertLessEqual(len(result[0]['operator']), 160)

    def test_merge_by_ip_and_partial_failure(self):
        def fetch(source, deadline):
            payload = feed(row())
            return payload, len(payload)
        result = directory.fetch_directory(fetch)
        self.assertTrue(result['ok'])
        self.assertEqual(len(result['servers']), 1)
        self.assertEqual(result['servers'][0]['sources'], ['VPN Gate', 'Community mirror'])
        def partial(source, deadline):
            if source == directory.SOURCES[0]:
                raise directory.DirectoryError('offline')
            return fetch(source, deadline)
        result = directory.fetch_directory(partial)
        self.assertTrue(result['ok'])
        self.assertFalse(result['sources'][0]['ok'])
        self.assertTrue(result['sources'][1]['ok'])
        self.assertEqual(result['servers'][0]['sources'], ['Community mirror'])

    def test_no_sources_succeed_and_untrusted_source_is_rejected(self):
        fail = Mock(side_effect=directory.DirectoryError('bad'))
        result = directory.fetch_directory(fail)
        self.assertFalse(result['ok'])
        self.assertEqual(result['servers'], [])
        with self.assertRaises(directory.DirectoryError):
            directory._download(directory.Source('evil', 'http://127.0.0.1/'), 999999999)

    def test_redirect_is_not_followed(self):
        self.assertIsNone(directory._NoRedirect().redirect_request(None, None, 302, '', {}, 'http://127.0.0.1/'))

    def test_download_size_limit_and_deadline(self):
        class Response:
            headers = {}
            def __enter__(self): return self
            def __exit__(self, *_): pass
            def read1(self, amount): return b'x' * amount
        opener = Mock()
        opener.open.return_value = Response()
        with patch.object(directory, 'build_opener', return_value=opener):
            with self.assertRaises(directory.DirectoryError):
                directory._download(directory.SOURCES[0], directory.time.monotonic() + 30)
        with self.assertRaises(directory.DirectoryError):
            directory._download(directory.SOURCES[0], directory.time.monotonic() - 1)


if __name__ == '__main__':
    unittest.main()
