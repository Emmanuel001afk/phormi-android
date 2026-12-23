"""Android-compatible tab snapshots, bounded and user-controlled."""
import json
import unittest
from unittest.mock import patch

from phormi_desktop import capsules
from tests.test_browser import make


class CapsuleFormatTest(unittest.TestCase):
    def test_android_version_one_import_and_round_trip(self):
        android = json.dumps({'format': 'Phormi Capsule', 'version': 1,
                              'createdAt': 1700000000000, 'note': 'Research', 'activeIndex': 1,
                              'tabs': [{'url': 'https://one.example/a', 'title': 'One'},
                                       {'url': 'https://two.example/?q=2', 'title': 'Two'}]})
        result = capsules.parse(android)
        self.assertEqual(1, result['activeIndex'])
        self.assertEqual('Research', result['note'])
        self.assertEqual('https://two.example/?q=2', result['tabs'][1]['url'])
        exported = capsules.capture(result['tabs'], 1, 'Research')
        self.assertEqual(result['tabs'], capsules.parse(exported)['tabs'])
        self.assertNotIn('cookie', exported.lower())
        self.assertNotIn('password', exported.lower())

    def test_capture_skips_local_and_reindexes_active_tab(self):
        data = capsules.parse(capsules.capture([
            {'url': 'phormi:start', 'title': 'New tab'},
            {'url': 'https://example.com', 'title': 'Valid'},
            {'url': 'file:///secret', 'title': 'File'},
            {'url': 'https://other.example', 'title': 'Active'},
        ], 3, ''))
        self.assertEqual(['Valid', 'Active'], [t['title'] for t in data['tabs']])
        self.assertEqual(1, data['activeIndex'])

    def test_invalid_capsules_are_rejected_before_navigation(self):
        base = {'version': 1, 'createdAt': 0, 'activeIndex': 0, 'note': '',
                'tabs': [{'url': 'https://example.com/', 'title': ''}]}
        cases = [None, '', '{}', json.dumps({**base, 'version': True}),
                 json.dumps({**base, 'activeIndex': True}),
                 json.dumps({**base, 'activeIndex': 2}),
                 json.dumps({**base, 'tabs': []}),
                 json.dumps({**base, 'tabs': base['tabs'] * 51}),
                 json.dumps({**base, 'tabs': [{'url': 'file:///secret'}]}),
                 json.dumps({**base, 'tabs': [{'url': 'https://user:pass@example.com'}]}),
                 json.dumps({**base, 'tabs': [{'url': 'https://example.com/\nHeader'}]}),
                 json.dumps({**base, 'tabs': [{'url': 'https://example.com/', 'title': '\ud800'}]}),
                 'x' * (capsules.MAX_BYTES + 1)]
        for raw in cases:
            with self.subTest(raw=str(raw)[:80]), self.assertRaises(capsules.CapsuleError):
                capsules.parse(raw)

    def test_untrusted_input_is_not_echoed_as_extra_fields(self):
        payload = json.dumps({'version': 1, 'tabs': [{'url': 'https://example.com', 'title': ''}],
                              'activeIndex': 0, 'unknown': {'secret': 'value'}})
        self.assertNotIn('unknown', capsules.parse(payload))


class CapsuleBrowserTest(unittest.TestCase):
    def test_import_keeps_existing_tabs_and_restores_selected_new_tab(self):
        backend, app, _ = make(urls=['https://original.example/'])
        app.start()
        capsule = json.dumps({'version': 1, 'activeIndex': 0, 'note': '', 'createdAt': 0,
                              'tabs': [{'url': 'https://first.example', 'title': 'First'},
                                       {'url': 'https://second.example', 'title': 'Second'}]})
        result = app.capsule_import(capsule)
        self.assertTrue(result['ok'], result['message'])
        self.assertEqual(3, len(app.tabs))
        self.assertEqual('https://original.example/', app.tabs[0].url)
        self.assertEqual('https://first.example', app.active_tab().url)
        output = app.capsule_export('A note')
        self.assertTrue(output['ok'])
        self.assertEqual('A note', capsules.parse(output['data'])['note'])
        app.shutdown()

    def test_import_uses_current_environment_not_standing_default(self):
        backend, app, _ = make(urls=['https://original.example/'])
        app.start()
        app.settings.new_tabs = 'Work'
        capsule = json.dumps({'version': 1, 'tabs': [{'url': 'https://example.com'}]})
        self.assertTrue(app.capsule_import(capsule)['ok'])
        self.assertEqual([], backend.spawned)
        self.assertEqual('Default', app.tabs[-1].environment)
        app.shutdown()

    def test_invalid_or_too_many_tabs_cause_no_changes(self):
        _, app, _ = make(urls=['https://original.example/'])
        app.start()
        capsule = json.dumps({'version': 1, 'tabs': [{'url': 'https://one.example'},
                                                       {'url': 'javascript:alert(1)'}]})
        self.assertFalse(app.capsule_import(capsule)['ok'])
        self.assertEqual(1, len(app.tabs))
        capsule = json.dumps({'version': 1, 'tabs': [{'url': 'https://example.com'}] * 50})
        self.assertFalse(app.capsule_import(capsule)['ok'])
        self.assertEqual(1, len(app.tabs))
        app.shutdown()

    def test_partial_window_failure_is_reported_without_claiming_full_success(self):
        _, app, _ = make(urls=['https://original.example/'])
        app.start()
        capsule = json.dumps({'version': 1, 'tabs': [{'url': 'https://one.example'},
                                                       {'url': 'https://two.example'}]})
        original = app.open_tab
        def fail_second(url, *args, **kwargs):
            if url == 'https://two.example': raise RuntimeError('native view failed')
            return original(url, *args, **kwargs)
        with patch.object(app, 'open_tab', side_effect=fail_second):
            result = app.capsule_import(capsule)
        self.assertFalse(result['ok'])
        self.assertIn('1 of 2', result['message'])
        self.assertEqual(2, len(app.tabs))
        app.shutdown()

    def test_ghost_import_does_not_write_session_list(self):
        _, app, _ = make(ghost=True, urls=['https://private.example/'])
        app.start()
        capsule = json.dumps({'version': 1, 'tabs': [{'url': 'https://new.example'}]})
        self.assertTrue(app.capsule_import(capsule)['ok'])
        from pathlib import Path
        self.assertFalse(Path(app.profile_folder, 'phormi-session.json').exists())
        app.shutdown()
