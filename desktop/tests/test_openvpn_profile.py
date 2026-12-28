"""Downloaded profiles are hostile data, not executable config files."""
import unittest

from phormi_desktop.openvpn_profile import ProfileError, prepare_profile


IP = '8.8.8.8'
PEM = '-----BEGIN CERTIFICATE-----\nAQID\n-----END CERTIFICATE-----'
KEY = '-----BEGIN PRIVATE KEY-----\nAQID\n-----END PRIVATE KEY-----'
PROFILE = f'''# A public-server-style profile
client
dev tun
proto tcp
remote {IP} 443
cipher AES-128-CBC
data-ciphers AES-128-CBC
auth SHA1
resolv-retry infinite
nobind
persist-key
persist-tun
verb 3
<ca>
{PEM}
</ca>
<cert>
{PEM}
</cert>
<key>
{KEY}
</key>
'''


class ProfileTests(unittest.TestCase):
    def prepare(self, config=PROFILE, ip=IP):
        return prepare_profile(config, ip)

    def test_canonical_profile_drops_comments_and_bounds_execution(self):
        result = self.prepare()
        self.assertTrue(result.config.startswith('script-security 0\n'))
        self.assertNotIn('# A public', result.config)
        self.assertEqual((result.address, result.port, result.transport), (IP, 443, 'tcp'))
        self.assertNotIn(KEY, repr(result))
        self.assertNotIn(PROFILE, repr(result))

    def test_extra_script_or_local_file_options_fail(self):
        for line in ['up C:/evil.bat', 'plugin C:/evil.dll', 'config extra.ovpn', 'log C:/x',
                     'management 127.0.0.1 1234', 'auth-user-pass C:/passwords',
                     'ca C:/ca.pem', 'script-security 3', 'setenv foo bar',
                     'route 0.0.0.0', 'dev-node fake', '--client', 'client # comment',
                     'client\\\nup evil.bat', '"client"', 'client;up cmd']:
            with self.subTest(line=line), self.assertRaises(ProfileError):
                self.prepare(PROFILE + line + '\n')

    def test_remote_must_match_public_ip_and_port(self):
        for ip in ('127.0.0.1', '10.0.0.1', '169.254.169.254', '::1', '192.0.2.10', '224.0.0.1', '2001:4860:4860::8888%eth0'):
            with self.subTest(ip=ip), self.assertRaises(ProfileError):
                self.prepare(PROFILE.replace(IP, ip), ip)
        for remote in ('8.8.4.4 443', 'localhost 443', '8.8.8.8 0', '8.8.8.8 65536',
                       '8.8.8.8 -1', '8.8.8.8 443 udp', '8.8.8.8', '8.8.8.8 ４４３'):
            with self.subTest(remote=remote), self.assertRaises(ProfileError):
                self.prepare(PROFILE.replace(f'{IP} 443', remote))

    def test_ambiguous_or_incomplete_profiles_rejected(self):
        for text in (PROFILE + 'remote 8.8.8.8 80\n', PROFILE + 'proto udp\n',
                     PROFILE.replace('client\n', ''), PROFILE.replace('dev tun\n', 'dev tap\n'),
                     PROFILE.replace('proto tcp\n', 'proto udp6\n'), PROFILE.replace('</ca>', ''),
                     PROFILE.replace('<ca>', '<ca>\n<connection>'),
                     PROFILE + '<connection>\nremote 127.0.0.1 1\n</connection>\n',
                     PROFILE.replace(f'<key>\n{KEY}\n</key>', ''),
                     PROFILE.replace('AQID', '%%%', 1)):
            with self.subTest(prefix=text[:50]), self.assertRaises(ProfileError):
                self.prepare(text)

    def test_secrets_never_in_failure_messages(self):
        config = PROFILE.replace('nobind', 'up secret-must-not-leak')
        with self.assertRaises(ProfileError) as error:
            self.prepare(config)
        self.assertNotIn('secret-must-not-leak', str(error.exception))

    def test_accepts_bom_crlf_and_blank_pem_lines_canonically(self):
        text = '\ufeff' + PROFILE.replace('\n', '\r\n').replace('-----END CERTIFICATE-----', '\r\n-----END CERTIFICATE-----')
        output = self.prepare(text).config
        self.assertNotIn('\r', output)
        self.assertNotIn('\ufeff', output)
        self.assertIn('AQID\n-----END CERTIFICATE-----', output)

    def test_rejects_oversized_and_control_chars(self):
        for text in (PROFILE + 'x' * 100_001, PROFILE + '\x00', PROFILE + ('\n' * 4_100)):
            with self.assertRaises(ProfileError):
                self.prepare(text)


if __name__ == '__main__':
    unittest.main()
