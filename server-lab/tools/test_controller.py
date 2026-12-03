"""Safety gate checks; never runs Java or accepts the Minecraft EULA."""
import argparse
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import server_controller as controller

class ControllerSafetyTests(unittest.TestCase):
    def test_missing_or_false_eula_blocks_before_process_launch(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(controller, 'RUNTIME', Path(directory)), patch.object(controller.subprocess, 'Popen') as launch:
            args = argparse.Namespace(port=25576)
            with self.assertRaisesRegex(SystemExit, 'BLOCKED'): controller.start(args)
            (Path(directory) / 'eula.txt').write_text('eula=false\n', encoding='utf-8')
            with self.assertRaisesRegex(SystemExit, 'BLOCKED'): controller.start(args)
            launch.assert_not_called()
    def test_no_plugin_prepare_keeps_online_mode_and_requires_eula(self):
        import json
        with tempfile.TemporaryDirectory() as directory, patch.object(controller, 'RUNTIME', Path(directory) / 'runtime'):
            root = Path(directory)
            source = root / 'fake-server.jar'
            source.write_bytes(b'UNIT_TEST_NOT_A_SERVER')
            args = argparse.Namespace(server_jar=source, implementation='no-plugin', offline_loopback=False, confirm_eula=False)
            controller.prepare(args)
            runtime = controller.RUNTIME
            self.assertEqual([], list((runtime / 'plugins').iterdir()))
            self.assertIn('online-mode=true', (runtime / 'server.properties').read_text())
            self.assertIn('eula=false', (runtime / 'eula.txt').read_text())
            self.assertFalse((runtime / 'ops.json').exists())
            self.assertIsNone(json.loads((runtime / 'fixture-manifest.json').read_text())['plugin'])

    def test_public_bind_blocks_even_with_preexisting_acceptance(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(controller, 'RUNTIME', Path(directory)), patch.object(controller.subprocess, 'Popen') as launch:
            root = Path(directory)
            # This is temporary fake unit test input, not real server acceptance.
            (root / 'eula.txt').write_text('eula=true\n', encoding='utf-8')
            (root / 'server.properties').write_text('server-ip=0.0.0.0\nenable-rcon=false\n', encoding='utf-8')
            with self.assertRaisesRegex(SystemExit, 'loopback'): controller.start(argparse.Namespace(port=25576))
            launch.assert_not_called()

if __name__ == '__main__': unittest.main()
