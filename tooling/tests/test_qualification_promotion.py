"""Compact distribution metadata must follow verification of the original evidence."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('runner_promotion', Path(__file__).resolve().parents[1] / 'scripts/run.py')
runner = importlib.util.module_from_spec(spec)
import sys
sys.modules[spec.name] = runner
spec.loader.exec_module(runner)


class QualificationPromotionTest(unittest.TestCase):
    def test_promotes_only_checked_evidence_and_does_not_ship_reports(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            resources, destination = root / 'resources', root / 'distribution'
            evidence = resources / 'asset-capacity/evidence/capacity.json'
            evidence.parent.mkdir(parents=True)
            evidence.write_bytes(b'validated record')
            bundle = {'executables': {}, 'profile': {'evidence': [{'evidencePath': 'asset-capacity/evidence/capacity.json', 'evidenceSha256': runner.digest(evidence)}]}}
            catalog = resources / 'asset-capacity/catalog.json'
            catalog.write_text(json.dumps({'schemaVersion': 2, 'profiles': [bundle]}))
            evidence.write_bytes(b'tampered')
            with self.assertRaises(runner.Failure):
                runner.promote_qualification_resources(resources, destination)
            self.assertFalse(destination.exists())
            evidence.write_bytes(b'validated record')
            runner.promote_qualification_resources(resources, destination)
            result = json.loads((destination / 'asset-capacity/catalog.json').read_text())
            self.assertTrue(result['profiles'][0]['retainedAttestation'])
            self.assertEqual([destination / 'asset-capacity/catalog.json'], list(destination.rglob('*.json')))
            self.assertFalse(json.loads(catalog.read_text())['profiles'][0].get('retainedAttestation', False))


if __name__ == '__main__':
    unittest.main()
