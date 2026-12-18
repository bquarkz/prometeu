"""ScenePlay evidence is published only after the installed-process test passes."""

import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

scripts = Path(__file__).resolve().parents[1] / "scripts"
sys.path.insert(0, str(scripts))
spec = importlib.util.spec_from_file_location(
    "qualify_sceneplay_tested", scripts / "qualify_sceneplay.py"
)
subject = importlib.util.module_from_spec(spec)
spec.loader.exec_module(subject)


class ScenePlayQualificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name).resolve()
        self.studio, self.runtime = root / "studio", root / "runtime"
        self.studio.mkdir()
        self.runtime.mkdir()
        self.evidence = (
            self.studio / "prometeu-app/build/qualification-resources/asset-capacity/evidence"
        )
        self.evidence.mkdir(parents=True)
        self.ids = {"prometeu": "a", "prometeu-runtime": "b", "prometeu-headless": "c"}
        observations = []
        for bank in ("glyph", "scene", "sound"):
            observations.append(
                {"bankType": bank, "preloads": 16, "outcome": "SUCCEEDED", "expected": "accepted"}
            )
            observations.append(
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
                }
            )
        self.capacity = self.evidence / "native-capacity-boundaries.json"
        self.capacity.write_text(
            json.dumps(
                {
                    "executables": self.ids,
                    "runtimeVersion": "0.1.0-dev",
                    "observations": observations,
                }
            )
        )
        self.argv = [
            "qualify_sceneplay.py",
            "--studio",
            str(self.studio),
            "--runtime",
            str(self.runtime),
        ]

    def run_qualifier(self, action, identities=None):
        with (
            patch.object(sys, "argv", self.argv),
            patch.object(subject, "identities", side_effect=identities or [self.ids] * 3),
            patch.object(subject.subprocess, "run", side_effect=action),
        ):
            subject.main()

    def fake_success(self, args, cwd, env, check):
        if ":prometeu-app:prepareDevClasspath" in args:
            self.assertEqual(self.studio, cwd)
            return
        self.assertEqual(self.studio.parent / "integration-tests", cwd)
        self.assertEqual(
            f"{subject.TEST_CLASS}.{subject.TEST_METHOD}", args[args.index("--tests") + 1]
        )
        self.assertIn(f"-PstudioRoot={self.studio}", args)
        self.assertIn(f"-PruntimeInstall={self.runtime}", args)
        output = Path(env["PROMETEU_SCENE_ABI_EVIDENCE"])
        output.mkdir(parents=True, exist_ok=True)
        (output / "program.pbx").write_bytes(b"pbx scene_arena loading_epoch renderer_create paint")
        (output / "manifest.json").write_text('{"capabilities":["scene","composer"]}')
        junit = Path(cwd) / f"build/test-results/test/TEST-{subject.TEST_CLASS}.xml"
        junit.parent.mkdir(parents=True, exist_ok=True)
        junit.write_text(
            f'<testsuite tests="1" failures="0" errors="0" skipped="0"><testcase name="{subject.TEST_METHOD}()"/></testsuite>'
        )

    def test_publishes_passing_evidence(self):
        self.run_qualifier(self.fake_success)
        record = json.loads((self.evidence / "scene-arena.json").read_text())
        self.assertEqual(self.ids, record["executables"])
        self.assertEqual(subject.sha(self.capacity.read_bytes()), record["capacityEvidenceSha256"])
        self.assertEqual(
            subject.sha(b"pbx scene_arena loading_epoch renderer_create paint"),
            record["programSha256"],
        )

    def test_failure_does_not_publish(self):
        def fail(*args, **kwargs):
            raise subprocess.CalledProcessError(1, args[0])

        with self.assertRaises(subprocess.CalledProcessError):
            self.run_qualifier(fail)
        self.assertEqual([self.capacity.name], [p.name for p in self.evidence.iterdir()])

    def test_changed_runtime_does_not_publish(self):
        with self.assertRaisesRegex(ValueError, "Runtime changed"):
            self.run_qualifier(self.fake_success, [self.ids, dict(self.ids, prometeu="different")])
        self.assertFalse((self.evidence / "scene-arena.json").exists())

    def test_existing_evidence_is_preserved(self):
        self.run_qualifier(self.fake_success)
        with self.assertRaisesRegex(ValueError, "already exists"):
            self.run_qualifier(self.fake_success)

    def test_missing_native_binding_does_not_publish(self):
        def missing(*args, **kwargs):
            self.fake_success(*args, **kwargs)
            if "test" in args[0]:
                (Path(kwargs["env"]["PROMETEU_SCENE_ABI_EVIDENCE"]) / "program.pbx").write_bytes(
                    b"loading_epoch"
                )

        with self.assertRaisesRegex(ValueError, "not exercised"):
            self.run_qualifier(missing)
        self.assertFalse((self.evidence / "scene-arena.json").exists())
