import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace

spec = importlib.util.spec_from_file_location('remote_release', Path(__file__).with_name('remote_release.py'))
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class DeploymentValidationTest(unittest.TestCase):
    def test_backup_cannot_start_during_shutdown(self):
        with patch.object(release.subprocess, 'run', return_value=SimpleNamespace(stdout='ActiveState=deactivating\nMainPID=123\n')):
            with self.assertRaises(RuntimeError): release.stopped('jarvis.service')
        with patch.object(release.subprocess, 'run', return_value=SimpleNamespace(stdout='ActiveState=inactive\nMainPID=0\n')):
            release.stopped('jarvis.service')
    def test_examples_are_disabled_and_valid(self):
        config = release.validate(Path(__file__).with_name('application-remote.properties.example'))
        self.assertEqual(config['jarvis.remote.enabled'], 'false')

    def test_rejects_spoofing_and_incomplete_activation(self):
        source = Path(__file__).with_name('application-remote.properties.example').read_text()
        for bad in (source.replace('=none', '=framework'), source.replace('=false', '=true'),
                    source.replace('https://jarvis.example.invalid', 'http://example.test'),
                    source.replace('127.0.0.1,::1', '0.0.0.0/0'),
                    source + '\njarvis.remote.enabled=true\n'):
            with self.subTest(config=bad), tempfile.TemporaryDirectory() as folder:
                path = Path(folder) / 'config.properties'; path.write_text(bad)
                with self.assertRaises(ValueError): release.validate(path)

    def test_path_escape_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with self.assertRaises(ValueError): release.contained(root, root / '..' / 'escape')
            with self.assertRaises(ValueError): release.contained(root, root)
            self.assertEqual(release.contained(root, root / 'releases' / 'safe'), root.resolve() / 'releases' / 'safe')


if __name__ == '__main__': unittest.main()
