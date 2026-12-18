"""Standalone qualification evidence must retain identity and artifact integrity."""

import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest

spec = importlib.util.spec_from_file_location(
    "runner_promotion", Path(__file__).resolve().parents[1] / "scripts/run.py"
)
runner = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = runner
spec.loader.exec_module(runner)


class QualificationEvidenceTest(unittest.TestCase):
    def test_detects_changed_capacity_and_scene_artifacts(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            capacity = root / "capacity.json"
            capacity.write_bytes(b"capacity")
            scene = root / "scene.json"
            identities = {"prometeu": "a", "prometeu-runtime": "b", "prometeu-headless": "c"}
            record = {
                "abi": "scene-arena-v1-generated-link",
                "executables": identities,
                "capacityEvidenceSha256": runner.digest(capacity),
            }
            for suffix, key in (
                (".pbx", "programSha256"),
                (".xml", "junitSha256"),
                ("-manifest.json", "manifestSha256"),
            ):
                path = Path(str(scene.with_suffix("")) + suffix)
                path.write_text(suffix)
                record[key] = runner.digest(path)
            scene.write_text(json.dumps(record))
            self.assertEqual(record, runner.validate_scene_evidence(scene, capacity, identities))
            capacity.write_bytes(b"changed")
            with self.assertRaises(runner.Failure):
                runner.validate_scene_evidence(scene, capacity, identities)
            capacity.write_bytes(b"capacity")
            scene.with_suffix(".pbx").write_bytes(b"changed")
            with self.assertRaises(runner.Failure):
                runner.validate_scene_evidence(scene, capacity, identities)
