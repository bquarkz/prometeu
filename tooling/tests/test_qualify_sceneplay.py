"""The ScenePlay marker is committed only after the focused paired test passes."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

scripts = Path(__file__).resolve().parents[1] / 'scripts'
sys.path.insert(0, str(scripts))
spec = importlib.util.spec_from_file_location('qualify_sceneplay_tested', scripts / 'qualify_sceneplay.py')
subject = importlib.util.module_from_spec(spec)
spec.loader.exec_module(subject)


class ScenePlayQualificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.studio, self.runtime = root / 'studio', root / 'runtime'
        self.studio.mkdir(); self.runtime.mkdir()
        self.resources = self.studio / 'prometeu-app/build/qualification-resources'
        self.evidence = self.resources / 'asset-capacity/evidence'
        self.evidence.mkdir(parents=True)
        self.catalog = self.resources / 'asset-capacity/catalog.json'
        self.ids = {'prometeu': 'a', 'prometeu-runtime': 'b', 'prometeu-headless': 'c'}
        data = b'capacity evidence'
        (self.evidence / 'capacity.json').write_bytes(data)
        self.original = (json.dumps({'schemaVersion': 1, 'profiles': [{'executables': self.ids, 'profile': {
            'profileId': 'test', 'limits': {'glyph': 16, 'scene': 16, 'sound': 16},
            'evidence': [{'evidencePath': 'asset-capacity/evidence/capacity.json', 'evidenceSha256': subject.sha(data)}]}}]})+'\n').encode()
        self.catalog.write_bytes(self.original)
        self.argv = ['qualify_sceneplay.py', '--studio', str(self.studio), '--runtime', str(self.runtime)]

    def run_qualifier(self, run, identities=None):
        with patch.object(sys, 'argv', self.argv), patch.object(subject, 'identities', side_effect=identities or [self.ids, self.ids, self.ids]), patch.object(subject.subprocess, 'run', side_effect=run):
            subject.main()

    def fake_success(self, args, cwd, env, check):
        self.assertIn(':prometeu-app:sceneAbiQualificationTest', args)
        self.assertNotIn('verify', args)
        self.assertNotIn('PROMETEU_TEST_NATIVE_SCENE_REQUIRED', env)
        self.assertEqual(self.studio.resolve(), Path(cwd).resolve())
        self.assertEqual(self.original, self.catalog.read_bytes())
        output = Path(env['PROMETEU_SCENE_ABI_EVIDENCE'])
        output.mkdir(parents=True, exist_ok=True)
        (output / 'program.pbx').write_bytes(b'pbx scene_arena loading_epoch renderer_create paint')
        (output / 'manifest.json').write_text('{"capabilities":["scene","composer"]}')
        junit = Path(cwd) / f'prometeu-app/build/test-results/sceneAbiQualificationTest/TEST-{subject.TEST_CLASS}.xml'
        junit.parent.mkdir(parents=True, exist_ok=True)
        junit.write_text(f'<testsuite tests="1" failures="0" errors="0" skipped="0"><testcase name="{subject.TEST_METHOD}()"/></testsuite>')

    def test_publishes_only_paired_passing_test(self):
        self.run_qualifier(self.fake_success)
        marker = json.loads(self.catalog.read_text())['profiles'][0]['nativeSceneAbi']
        data = (self.resources / marker['evidencePath']).read_bytes()
        self.assertEqual(marker['evidenceSha256'], subject.sha(data))
        record = json.loads(data)
        self.assertEqual(self.ids, record['executables'])
        self.assertEqual(subject.sha(b'pbx scene_arena loading_epoch renderer_create paint'), record['programSha256'])

    def test_failure_restores_catalog_without_publishing(self):
        def fail(*args, **kwargs):
            raise subprocess.CalledProcessError(1, args[0])
        with self.assertRaises(subprocess.CalledProcessError): self.run_qualifier(fail)
        self.assertEqual(self.original, self.catalog.read_bytes())
        self.assertEqual(['capacity.json'], sorted(p.name for p in self.evidence.iterdir()))

    def test_changed_runtime_does_not_publish(self):
        with self.assertRaisesRegex(ValueError, 'Runtime changed'):
            self.run_qualifier(self.fake_success, [self.ids, dict(self.ids, prometeu='different')])
        self.assertEqual(self.original, self.catalog.read_bytes())
        self.assertEqual(['capacity.json'], sorted(p.name for p in self.evidence.iterdir()))

    def test_existing_evidence_is_verified_and_reused(self):
        self.run_qualifier(self.fake_success)
        with patch.object(sys, 'argv', self.argv), patch.object(subject, 'identities', return_value=self.ids), \
                patch.object(subject.subprocess, 'run') as run:
            subject.main()
            run.assert_not_called()

    def test_missing_native_binding_does_not_publish(self):
        def missing(*args, **kwargs):
            self.fake_success(*args, **kwargs)
            (Path(kwargs['env']['PROMETEU_SCENE_ABI_EVIDENCE']) / 'program.pbx').write_bytes(b'loading_epoch')
        with self.assertRaisesRegex(ValueError, 'not exercised'):
            self.run_qualifier(missing)
        self.assertEqual(self.original, self.catalog.read_bytes())


if __name__ == '__main__': unittest.main()
