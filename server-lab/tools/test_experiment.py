import unittest
from experiment import run, SyntheticFixture, DeclaredModel

class ExperimentTests(unittest.TestCase):
    def test_whole_session_split_and_discrimination(self):
        result, sessions, variants = run()
        self.assertEqual(20, len(sessions))
        self.assertEqual(14, sum(s['split'] == 'train' for s in sessions))
        self.assertEqual('once_permission', result['selected_model'])
        self.assertTrue(result['AB_observable_equivalent_in_this_probe_domain'])
        self.assertEqual(0, result['heldout']['A']['observable_step_mismatches'])
        self.assertEqual(0, result['heldout']['B']['observable_step_mismatches'])
        self.assertGreater(result['heldout']['C']['observable_step_mismatches'], 0)
        self.assertGreater(result['heldout']['A']['naive_baseline_step_mismatches'], 0)
        self.assertFalse(result['live_e2e_verified'])
    def test_live_collection_preserves_complete_sessions_without_truth(self):
        import json
        import tempfile
        from pathlib import Path
        from experiment import collect_live
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            traces = []
            for index in range(2):
                trace = root / f'trace-{index}.jsonl'
                trace.write_text('{"kind":"session_start"}\n{"kind":"session_end","dropped":0}\n')
                traces.append(str(trace))
            result = root / 'result.json'
            result.write_text(json.dumps({'scope': 'real_fabric_client_loopback_spigot_1.21.11', 'cases': [
                {'variant': 'A', 'case': 'A:reconnect', 'trace': traces[-1], 'traces': traces}]}))
            collect_live(result, root / 'dataset')
            manifest = json.loads((root / 'dataset' / 'manifest.json').read_text())
            self.assertEqual(2, len(manifest['sessions']))
            self.assertTrue(all(r['split'] == 'train' and r['dropped'] == 0 for r in manifest['sessions']))
            result.write_text('{"scope":"SYNTHETIC_ONLY"}')
            with self.assertRaises(ValueError): collect_live(result, root / 'rejected')

    def test_reconnect_preserves_single_claim(self):
        for machine in (SyntheticFixture('A'), DeclaredModel()):
            machine.act({'action': 'use'}); machine.act({'action': 'click'})
            machine.act({'action': 'reconnect'}); machine.act({'action': 'use'})
            self.assertEqual(['LAB_ALREADY_CLAIMED'], machine.act({'action': 'click'})['observable'])
    def test_c_cooldown_boundary(self):
        machine = SyntheticFixture('C'); machine.act({'action': 'use'}); machine.act({'action': 'click'})
        machine.act({'action': 'wait', 'ticks': 99})
        self.assertEqual(['LAB_COOLDOWN'], machine.act({'action': 'click'})['observable'])
        machine.act({'action': 'wait', 'ticks': 1})
        self.assertIn('LAB_REWARD', machine.act({'action': 'click'})['observable'])
    def test_negative_hand_item_and_slot(self):
        machine = SyntheticFixture('A')
        for action in [{'action': 'use', 'hand': 'offhand'}, {'action': 'use', 'item': 'stone'}, {'action': 'click'}]:
            self.assertEqual([], machine.act(action)['observable'])
        machine.act({'action': 'use'})
        self.assertEqual([], machine.act({'action': 'click', 'slot': 12})['observable'])

if __name__ == '__main__': unittest.main()
