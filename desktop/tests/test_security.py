"""A narrowly scoped WebView2 preference, not a browser lock or a cookie blocker."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from phormi_desktop import security
from tests.test_browser import make


class SecurityPolicyTest(unittest.TestCase):
    def test_profile_preference_persists_and_private_does_not_read_or_write_it(self):
        with tempfile.TemporaryDirectory() as root:
            normal = security.ScriptPolicy(root)
            self.assertTrue(normal.enabled)
            self.assertTrue(normal.save(False))
            path = Path(root, security.FILENAME)
            before = path.read_bytes()
            self.assertFalse(security.ScriptPolicy(root).enabled)
            ghost = security.ScriptPolicy(root, private=True)
            self.assertTrue(ghost.enabled)
            self.assertTrue(ghost.save(False))
            self.assertEqual(before, path.read_bytes())
            self.assertTrue(security.ScriptPolicy(root, private=True).enabled)

    def test_corruption_and_failed_writes_do_not_overwrite_or_change_choice(self):
        with tempfile.TemporaryDirectory() as root:
            store = security.ScriptPolicy(root)
            with patch('phormi_desktop.security.os.replace', side_effect=OSError('disk full')):
                self.assertFalse(store.save(False))
            self.assertTrue(store.enabled)
            path = Path(root, security.FILENAME)
            for raw in ('{broken', '{"version":true,"scripts":false}', '{"version":1,"scripts":"false"}'):
                path.write_text(raw, encoding='utf-8')
                bad = security.ScriptPolicy(root)
                self.assertTrue(bad.enabled)
                self.assertTrue(bad.error)
                self.assertFalse(bad.save(False))
                self.assertEqual(raw, path.read_text(encoding='utf-8'))

    def test_browser_applies_before_tabs_and_rolls_back_on_save_failure(self):
        with tempfile.TemporaryDirectory() as root:
            backend, app, _ = make(base=root)
            self.assertTrue(app.start().ok)
            self.assertTrue(app.set_website_scripts(False)['ok'])
            self.assertFalse(backend.scripts_enabled)
            self.assertFalse(app.state()['websiteScripts'])
            self.assertTrue(all(page.js_api is None for page in backend.page_windows()))
            with patch.object(app.script_policy, 'save', return_value=False):
                result = app.set_website_scripts(True)
            self.assertFalse(result['ok'])
            self.assertIn('restored', result['message'])
            self.assertFalse(backend.scripts_enabled)
            self.assertFalse(app.set_website_scripts('false')['ok'])
            backend.script_apply_success = False
            self.assertFalse(app.set_website_scripts(True)['ok'])
            self.assertFalse(app.state()['websiteScripts'])
            backend.script_apply_success = True
            app.shutdown()
            other_backend, reopened, _ = make(base=root)
            self.assertTrue(reopened.start().ok)
            self.assertFalse(other_backend.scripts_enabled)
            self.assertFalse(reopened.state()['websiteScripts'])
            reopened.shutdown()

    def test_private_change_is_memory_only_and_unsupported_renderers_refuse(self):
        with tempfile.TemporaryDirectory() as root:
            normal_backend, normal, _ = make(base=root)
            normal.start()
            normal.set_website_scripts(False)
            path = Path(normal.profile_folder, security.FILENAME)
            before = path.read_bytes()
            normal.shutdown()
            ghost_backend, ghost, _ = make(base=root, ghost=True)
            self.assertTrue(ghost.start().ok)
            self.assertTrue(ghost.state()['websiteScripts'])
            self.assertTrue(ghost.set_website_scripts(False)['ok'])
            self.assertEqual(before, path.read_bytes())
            ghost_backend.scripts_available = False
            self.assertFalse(ghost.set_website_scripts(True)['ok'])
            ghost.shutdown()


class LazyWindowsBackendTest(unittest.TestCase):
    def test_saved_script_policy_can_be_set_after_renderer_resolution_before_windows(self):
        import dataclasses
        from phormi_desktop import session
        from phormi_desktop.backend_pywebview import PyWebViewBackend
        initial = session.parse_args([], renderer=None)
        with patch('phormi_desktop.backend_pywebview.sys.platform', 'win32'):
            backend = PyWebViewBackend(initial, module=object())
            self.assertIsNone(backend._shell)
            backend.session = dataclasses.replace(initial, renderer='edgechromium')
            self.assertTrue(backend.script_control_available())
            self.assertTrue(backend.set_website_script_enabled(False))
            self.assertFalse(backend._website_script_enabled)
            self.assertIsNone(backend._shell.form)


class ClearSiteDataTest(unittest.TestCase):
    def test_confirmation_active_profile_and_failures(self):
        backend, app, _ = make()
        app.start()
        bridge = backend.chrome_window().js_api
        for value in (False, None, 'true', 1):
            self.assertFalse(bridge.clear_site_data(value)['ok'])
        self.assertEqual([], backend.cleared_site_data)
        active = app.active_tab().handle
        self.assertTrue(bridge.clear_site_data(True)['ok'])
        self.assertEqual([active], backend.cleared_site_data)
        self.assertTrue(all(page.js_api is None for page in backend.page_windows()))
        backend.clear_site_data = lambda handle: {'ok': False, 'message': 'Clear not confirmed.'}
        self.assertFalse(bridge.clear_site_data(True)['ok'])
        app.shutdown()

    def test_refuses_without_open_page(self):
        _, app, _ = make()
        self.assertFalse(app.clear_site_data(True)['ok'])
