"""Desktop tab groups: profile persistence, management, reconciliation and Ghost."""
from __future__ import annotations

import json
import unittest
from pathlib import Path

from tests.test_browser import make, scratch
from phormi_desktop import persistence, tab_groups


class TabGroupTest(unittest.TestCase):
    def setUp(self):
        self.base = scratch('phormi-groups-')
        _, self.app, _ = make(base=self.base)
        self.assertTrue(self.app.start().ok)

    def tearDown(self):
        self.app.shutdown()

    def test_name_validation_and_edit(self):
        self.assertFalse(self.app.create_group('  ')['ok'])
        self.assertFalse(self.app.create_group('a' * 41)['ok'])
        self.assertTrue(self.app.create_group(' Work ')['ok'])
        self.assertFalse(self.app.create_group('work')['ok'])
        group = self.app.groups[0]
        self.assertTrue(self.app.edit_group(group.id, 'Study', '  read papers  ', 4)['ok'])
        self.assertFalse(self.app.edit_group(group.id, 'Study', 'x', 6)['ok'])
        self.assertEqual(('Study', 'read papers', 4), (group.name, group.note, group.color))

    def test_membership_persists_by_tab_position_across_restart(self):
        self.app.navigate(self.app.tabs[0].tab_id, 'https://one.example')
        self.app.open_tab('https://two.example')
        self.app.create_group('Research')
        group_id = self.app.groups[0].id
        self.app.edit_group(group_id, 'Research', 'papers', 2)
        self.app.assign_group(self.app.tabs[0].tab_id, group_id)
        self.app.group_action(group_id, 'collapse')
        self.app.shutdown()
        _, self.app, _ = make(base=self.base)
        self.assertTrue(self.app.start().ok)
        state = self.app.state()
        self.assertEqual(['https://one.example', 'https://two.example'], [t['url'] for t in state['tabs']])
        self.assertEqual([group_id, None], [t['groupId'] for t in state['tabs']])
        self.assertEqual(('Research', 'papers', 2, True, 1),
                         tuple(state['groups'][0][k] for k in ('name', 'note', 'color', 'collapsed', 'count')))

    def test_moving_last_member_retires_old_group_but_empty_new_group_survives(self):
        self.app.create_group('One')
        self.app.create_group('Two')
        first, second = (g.id for g in self.app.groups)
        tab = self.app.tabs[0].tab_id
        self.app.assign_group(tab, first)
        self.app.assign_group(tab, second)
        self.assertEqual([second], [g.id for g in self.app.groups])
        self.assertEqual(second, self.app.tabs[0].group_id)
        self.app.assign_group(tab, None)
        self.assertEqual([], self.app.groups)

    def test_close_group_leaves_others_or_opens_new_tab_and_delete_keeps_tabs(self):
        self.app.create_group('One')
        group = self.app.groups[0].id
        self.app.assign_group(self.app.tabs[0].tab_id, group)
        self.app.open_tab('https://two.example')
        self.app.assign_group(self.app.tabs[1].tab_id, group)
        self.assertTrue(self.app.group_action(group, 'delete')['ok'])
        self.assertEqual(2, len(self.app.tabs))
        self.assertTrue(all(tab.group_id is None for tab in self.app.tabs))
        self.app.create_group('Two')
        group = self.app.groups[0].id
        for tab in list(self.app.tabs):
            self.app.assign_group(tab.tab_id, group)
        self.assertTrue(self.app.group_action(group, 'close')['ok'])
        self.assertEqual(1, len(self.app.tabs))
        self.assertEqual([], self.app.groups)
        self.assertTrue(self.app.tabs[0].url.startswith('phormi:'))

    def test_empty_groups_reorder_and_explicit_new_tab_stays_ungrouped(self):
        self.app.create_group('One')
        self.app.create_group('Two')
        first, second = (g.id for g in self.app.groups)
        self.app.group_action(second, 'up')
        self.assertEqual([second, first], [g.id for g in self.app.groups])
        self.app.assign_group(self.app.tabs[0].tab_id, first)
        self.app.open_tab()
        self.assertIsNone(self.app.tabs[-1].group_id)
        self.app.shutdown()
        _, self.app, _ = make(base=self.base)
        self.app.start()
        self.assertEqual([second, first], [g.id for g in self.app.groups])

    def test_ghost_never_loads_or_writes_groups(self):
        self.app.create_group('Private?')
        normal_session = Path(persistence.session_file(self.app.profile_folder))
        before = normal_session.read_bytes()
        _, ghost, _ = make(base=self.base, ghost=True)
        self.assertTrue(ghost.start().ok)
        self.assertEqual([], ghost.state()['groups'])
        self.assertFalse(ghost.create_group('No')['ok'])
        self.assertFalse(ghost.assign_group(ghost.tabs[0].tab_id, None)['ok'])
        ghost.shutdown()
        self.assertEqual(before, normal_session.read_bytes())

    def test_invalid_stored_membership_and_corrupt_groups_are_ignored(self):
        path = persistence.session_file(self.app.profile_folder)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({'tabs': [{'url': 'https://one.example', 'group_id': 'missing'}],
                                    'groups': [{'id': 'bad', 'name': ''}, None]}))
        record = persistence.read(self.app.profile_folder)
        self.assertEqual([], record.groups)
        self.assertIsNone(record.tabs[0].group_id)
        path.write_text(json.dumps({'tabs': None, 'groups': {}}))
        self.assertEqual([], persistence.read(self.app.profile_folder).tabs)

    def test_parse_discards_duplicate_ids_and_names(self):
        result = tab_groups.parse_groups([{'id': '1', 'name': 'Work'}, {'id': '1', 'name': 'Other'},
                                          {'id': '2', 'name': 'work'}, {'id': '3', 'name': 'Home', 'color': -1}])
        self.assertEqual([('1', 'Work', 0), ('3', 'Home', 0)], [(g.id, g.name, g.color) for g in result])
