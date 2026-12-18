"""Publication prerequisites: incomplete or unrelated native failures never qualify."""

import copy
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location(
    "tooling_qualify", Path(__file__).resolve().parents[1] / "scripts/qualify.py"
)
qualify = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(qualify)
validate_report = qualify.validate_report


class QualificationEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.identities = {
            "prometeu": "cli",
            "prometeu-headless": "headless",
            "prometeu-runtime": "runtime",
        }
        self.report = {
            "executables": self.identities.copy(),
            "runtimeVersion": "test",
            "observations": [],
        }
        for bank in ("glyph", "scene", "sound"):
            self.report["observations"].extend(
                [
                    {
                        "bankType": bank,
                        "preloads": 16,
                        "outcome": "SUCCEEDED",
                        "expected": "accepted",
                    },
                    {
                        "bankType": bank,
                        "preloads": 17,
                        "expected": "rejected",
                        "failure": {
                            "runtimeError": {
                                "code": "boot_failed",
                                "details": {
                                    "fault": {
                                        "kind": "vm_panic",
                                        "message": "Cartridge preload failed: BackendError",
                                    }
                                },
                            }
                        },
                    },
                ]
            )

    def test_accepts_complete_matching_native_evidence(self):
        validate_report(self.report, self.identities)

    def test_runs_focused_integration_test_and_publishes_fresh_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            studio, runtime = root / "studio", root / "runtime"
            studio.mkdir()
            runtime.mkdir()
            project = root / "integration-tests"
            calls = []

            def execute(args, cwd, check):
                calls.append(args)
                if len(calls) == 1:
                    self.assertEqual(cwd, studio)
                    self.assertIn(":prometeu-app:prepareDevClasspath", args)
                    return
                self.assertEqual(cwd, project)
                self.assertEqual(args[args.index("--tests") + 1], qualify.TEST)
                self.assertIn(f"-PstudioRoot={studio}", args)
                self.assertIn(f"-PruntimeInstall={runtime}", args)
                output = (
                    project / "build/asset-authoring-qualification/native-capacity-boundaries.json"
                )
                output.parent.mkdir(parents=True)
                output.write_text(json.dumps(self.report))
                junit = project / f"build/test-results/test/TEST-{qualify.TEST}.xml"
                junit.parent.mkdir(parents=True)
                junit.write_text('<testsuite tests="1" failures="0" errors="0" skipped="0"/>')

            with (
                patch.object(
                    sys, "argv", ["qualify.py", "--studio", str(studio), "--runtime", str(runtime)]
                ),
                patch.object(qualify, "identities", return_value=self.identities),
                patch.object(qualify.subprocess, "run", side_effect=execute),
            ):
                qualify.main()
            self.assertEqual(len(calls), 2)
            evidence = (
                studio
                / "prometeu-app/build/qualification-resources/asset-capacity/evidence/native-capacity-boundaries.json"
            )
            self.assertEqual(json.loads(evidence.read_text()), self.report)

    def test_rejects_changed_backend_identity(self):
        self.report["executables"]["prometeu-headless"] = "different"
        with self.assertRaises(ValueError):
            validate_report(self.report, self.identities)

    def test_rejects_missing_or_duplicate_boundary(self):
        for observations in (self.report["observations"][:3], self.report["observations"][:2] * 2):
            with self.subTest(observations=observations), self.assertRaises(ValueError):
                validate_report(dict(self.report, observations=observations), self.identities)

    def test_rejects_failure_at_sixteen_or_unrelated_failure_at_seventeen(self):
        for index, key, value in ((0, "outcome", "FAILED"), (1, "failure", {})):
            report = copy.deepcopy(self.report)
            report["observations"][index][key] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                validate_report(report, self.identities)


if __name__ == "__main__":
    unittest.main()
