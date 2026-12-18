import importlib.util
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch


SPEC = importlib.util.spec_from_file_location(
    "nuke", Path(__file__).resolve().parents[1] / "scripts/nuke.py"
)
nuke = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(nuke)


class NukeTest(unittest.TestCase):
    def setUp(self):
        calls = patch.object(nuke.subprocess, "run")
        self.run = calls.start()
        self.addCleanup(calls.stop)
        config = patch.object(
            nuke,
            "Configuration",
            side_effect=lambda root: SimpleNamespace(
                runtime=root / "runtime", studio=root / "studio", env={}
            ),
        )
        config.start()
        self.addCleanup(config.stop)

    def test_removes_build_contents(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory) / "build"
            (build / "runs").mkdir(parents=True)
            (build / "runs" / "manifest.json").write_text("evidence")
            lock = build / "orchestrator.lock"
            lock.touch()
            nuke.nuke(build)
            self.assertEqual([], list(build.iterdir()))
            self.assertEqual(["bash", "scripts/clean-all.sh"], self.run.call_args_list[0].args[0])
            self.assertEqual("clean", self.run.call_args_list[1].args[0][1])

    def test_removes_readonly_build_data(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory) / "build"
            nested = build / "cache" / "nested"
            nested.mkdir(parents=True)
            (nested / "runtime").write_text("runtime")
            (nested / "runtime").chmod(0o444)
            nested.chmod(0o555)
            nested.parent.chmod(0o555)
            nuke.nuke(build)
            self.assertEqual([], list(build.iterdir()))

    def test_removes_studio_local_caches(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ("studio/.gradle", "studio/buildSrc/.gradle", "studio/buildSrc/build"):
                path = root / name
                path.mkdir(parents=True)
                (path / "output").touch()
            nuke.nuke(root / "build")
            for name in ("studio/.gradle", "studio/buildSrc/.gradle", "studio/buildSrc/build"):
                self.assertFalse((root / name).exists())

    def test_cleans_override_and_default_targets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            nuke.Configuration.side_effect = lambda _: SimpleNamespace(
                runtime=root / "runtime", studio=root / "studio", env={"CARGO_TARGET_DIR": "custom"}
            )
            nuke.nuke(root / "build")
            self.assertEqual(3, self.run.call_count)
            self.assertEqual(
                str((root / "runtime/target").resolve()),
                self.run.call_args_list[1].kwargs["env"]["CARGO_TARGET_DIR"],
            )

    def test_failure_retains_tooling_data(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory) / "build"
            build.mkdir()
            report = build / "report"
            report.touch()
            self.run.side_effect = nuke.subprocess.CalledProcessError(1, "clean")
            with self.assertRaises(nuke.subprocess.CalledProcessError):
                nuke.nuke(build)
            self.assertTrue(report.exists())


if __name__ == "__main__":
    unittest.main()
