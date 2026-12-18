import importlib.util
import json
import os
import runpy
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
import zipfile

SPEC = importlib.util.spec_from_file_location(
    "tooling_runner", Path(__file__).resolve().parents[1] / "scripts/run.py"
)
runner = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runner)
import dev


def exercise_workflow(run):
    """Exercise the operations used by a workflow without launching producers."""
    try:
        run.doctor()
        if run.target == "build":
            run.build_runtime()
            run.build_studio()
        elif run.target == "qualify-runtime":
            run.build_runtime()
            run.qualify()
            if not run.c.dry:
                run.promote_runtime()
        elif run.target in ("unit-tests-runtime", "unit-tests-studio", "unit-tests"):
            run.local_unit_tests(
                runtime=run.target != "unit-tests-studio", studio=run.target != "unit-tests-runtime"
            )
        elif run.target == "desktop-tests":
            run.prepare_development()
            run.desktop_tests()
        elif run.target in ("verify", "tests", "integration-tests"):
            if run.target == "verify":
                run.tooling_checks()
            if run.target == "tests":
                run.local_unit_tests()
            run.prepare_development()
            if run.target == "verify":
                run.qualify()
                run.build_pbx_inspector()
                run.runtime_unit_gate()
                run.clear_studio_unit_evidence()
                run.studio_unit_gate()
                run.integration_gate(include_packer=False)
                run.coverage_gates()
            else:
                run.build_pbx_inspector()
                run.qualify()
                run.integration_gate()
        run.manifest["status"] = "PLANNED" if run.c.dry else "PASSED"
    except BaseException as error:
        run.manifest["status"] = "FAILED"
        run.manifest["error"] = str(error)
        raise
    finally:
        run.save()


class EnvironmentTest(unittest.TestCase):
    def test_preparation_uses_development_artifacts_directly(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            config = runner.Configuration(
                root, {"PROMETEU_STUDIO_DIR": "studio", "PROMETEU_RUNTIME_DIR": "runtime"}
            )
            runtime = root / "runtime/target/release"
            runtime.mkdir(parents=True)
            for name in runner.BINARIES:
                (runtime / name).write_text("runtime")
            classpath = config.studio / "prometeu-app/build/dev-classpath"
            (classpath / "lib").mkdir(parents=True)
            (classpath / "lib/app.jar").write_text("jar")
            run = runner.Runner(config, "verify")
            with patch.object(run, "step"), patch.object(runner.shutil, "copytree") as copy:
                run.prepare_development()
            copy.assert_not_called()
            self.assertEqual(runtime, run.runtime_install)
            self.assertEqual(classpath, run.studio_install)
            self.assertEqual(str(runtime), run.manifest["artifacts"]["runtime"]["installation"])

    def test_runtime_unit_doctor_does_not_require_java_or_studio(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            runtime = root / "runtime"
            runtime.mkdir()
            (runtime / "Cargo.toml").touch()
            config = runner.Configuration(root, {"PROMETEU_RUNTIME_DIR": str(runtime)})
            instance = runner.Runner(config, "unit-tests-runtime")
            with patch.object(
                runner.shutil, "which", side_effect=lambda tool, **kwargs: "/bin/" + tool
            ) as which:
                instance.doctor()
            self.assertEqual(["cargo", "rustc"], [call.args[0] for call in which.call_args_list])

    def make_protocol_fixture(self, root):
        protocol = root / "runtime/devtools/headless-protocol"
        protocol.mkdir(parents=True, exist_ok=True)
        (protocol / "request.schema.json").write_text("request")
        doc = root / "docs/specs/runtime/11a-headless-automation-protocol.md"
        doc.parent.mkdir(parents=True, exist_ok=True)
        doc.write_text("protocol")

    def test_development_protocol_files_update_when_sources_change(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.make_protocol_fixture(root)
            output = root / "installation"
            output.mkdir()
            dev.prepare_protocol_files(root / "runtime", output)
            self.assertEqual(
                "request", (output / "headless-protocol/request.schema.json").read_text()
            )
            (root / "runtime/devtools/headless-protocol/request.schema.json").write_text("changed")
            dev.prepare_protocol_files(root / "runtime", output)
            self.assertEqual(
                "changed", (output / "headless-protocol/request.schema.json").read_text()
            )
            self.assertEqual(
                "protocol", (output / "11a-headless-automation-protocol.md").read_text()
            )

    def test_development_rebuilds_and_refreshes_changed_sources(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tooling = root / "tooling"
            tooling.mkdir()
            source = root / "runtime"
            source.mkdir()
            self.make_protocol_fixture(root)
            (root / "studio").mkdir()
            revision = source / "revision"
            revision.write_text("one")
            calls = []

            def build(argv, **kwargs):
                calls.append(argv)
                if argv[0] == "cargo":
                    output = Path(kwargs["env"]["CARGO_TARGET_DIR"]) / "release"
                    output.mkdir(parents=True, exist_ok=True)
                    for name in runner.BINARIES:
                        (output / name).write_text(revision.read_text())

            with (
                patch.object(dev, "root", root),
                patch.object(dev, "tooling", tooling),
                patch.object(sys, "argv", ["dev.py", "dev"]),
                patch.dict(os.environ, {}, clear=True),
                patch.object(dev.subprocess, "run", side_effect=build),
            ):
                dev.main()
                installed = source / "target/release/prometeu"
                self.assertEqual("one", installed.read_text())
                revision.write_text("two")
                dev.main()
                self.assertEqual("two", installed.read_text())
            self.assertEqual(4, len(calls))
            self.assertEqual("cargo", calls[0][0])
            self.assertIn(":prometeu-app:prepareDevClasspath", calls[1])

    def test_clean_removes_legacy_caches_and_preserves_home_and_reports(self):
        spec = importlib.util.spec_from_file_location(
            "tooling_clean", runner.ROOT / "scripts/clean.py"
        )
        clean = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(clean)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tooling = root / "tooling"
            cache = tooling / "build/dev"
            cache.mkdir(parents=True)
            report = tooling / "build/runs/evidence.json"
            report.parent.mkdir()
            report.write_text("keep")
            home = cache / "home"
            home.mkdir()
            (home / "preferences").write_text("keep")
            for name in ("one", "two"):
                path = cache / name
                path.mkdir()
                (path / ".prometeu-dev-cache").write_text("1\n")
            with (
                patch.object(clean, "__file__", str(tooling / "scripts/clean.py")),
                patch.object(clean.subprocess, "run") as cargo,
            ):
                self.assertEqual(0, clean.main())
            self.assertEqual(["cargo", "clean"], cargo.call_args.args[0])
            self.assertFalse((cache / "one").exists())
            self.assertFalse((cache / "two").exists())
            self.assertEqual("keep", report.read_text())
            self.assertEqual("keep", (home / "preferences").read_text())

    def test_launch_uses_dotenv_arguments_with_environment_override(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tooling = root / "tooling"
            tooling.mkdir()
            (root / "runtime").mkdir()
            self.make_protocol_fixture(root)
            (root / "studio").mkdir()
            (tooling / ".env").write_text('PROMETEU_OS_ARGS=--file "from file"\n')
            calls = []

            def invoke(argv, **kwargs):
                calls.append(argv)
                if argv[0] == "cargo":
                    output = Path(kwargs["env"]["CARGO_TARGET_DIR"]) / "release"
                    output.mkdir(parents=True, exist_ok=True)
                    for name in runner.BINARIES:
                        (output / name).write_text("binary")
                elif argv[0].endswith("/target/release/prometeu-runtime"):
                    self.assertEqual(tooling, kwargs["cwd"])

            with (
                patch.object(dev, "root", root),
                patch.object(dev, "tooling", tooling),
                patch.object(sys, "argv", ["dev.py", "os"]),
                patch.dict(
                    os.environ, {"PROMETEU_OS_ARGS": '--file "from environment"'}, clear=True
                ),
                patch.object(dev.subprocess, "run", side_effect=invoke),
            ):
                dev.main()
            self.assertEqual(["--file", "from environment"], calls[-1][1:])
            self.assertTrue(Path(calls[-1][0]).exists())
            self.assertEqual(2, len(calls))

    def test_studio_keeps_preferences_and_uses_direct_artifacts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tooling = root / "tooling"
            tooling.mkdir()
            (root / "runtime").mkdir()
            self.make_protocol_fixture(root)
            jars = root / "studio/prometeu-app/build/dev-classpath/lib"
            jars.mkdir(parents=True)
            (jars / "app.jar").write_text("jar")
            source = root / "real-home/.prometeu-studio/bin/codex-acp"
            source.parent.mkdir(parents=True)
            source.write_text("adapter")
            launches = []

            def invoke(argv, **kwargs):
                if argv[0] == "cargo":
                    output = Path(kwargs["env"]["CARGO_TARGET_DIR"]) / "release"
                    output.mkdir(parents=True, exist_ok=True)
                    for name in runner.BINARIES:
                        (output / name).write_text("binary")
                elif "-cp" in argv:
                    pref = Path(
                        next(
                            arg.split("=", 1)[1]
                            for arg in argv
                            if arg.startswith("-Dprometeu.dev.preferences=")
                        )
                    )
                    home = Path(
                        next(arg.split("=", 1)[1] for arg in argv if arg.startswith("-Duser.home="))
                    )
                    settings_path = Path(
                        next(
                            arg.split("=", 1)[1]
                            for arg in argv
                            if arg.startswith("-Dprometeu.runtime.settings=")
                        )
                    )
                    settings = json.loads(settings_path.read_text())
                    self.assertTrue(Path(settings["runtimePath"], "prometeu-runtime").exists())
                    self.assertEqual(
                        source.resolve(), (home / ".prometeu-studio/bin/codex-acp").resolve()
                    )
                    launches.append((pref, home, settings["runtimePath"], settings_path))
                    (pref / "saved").write_text("persistent")

            with (
                patch.object(dev, "root", root),
                patch.object(dev, "tooling", tooling),
                patch.object(sys, "argv", ["dev.py", "studio"]),
                patch.dict(os.environ, {"HOME": str(root / "real-home")}, clear=True),
                patch.object(dev.subprocess, "run", side_effect=invoke),
            ):
                dev.main()
                dev.main()
            self.assertEqual(launches[0][0], launches[1][0])
            self.assertEqual(launches[0][2], launches[1][2])
            self.assertEqual("persistent", (launches[0][0] / "saved").read_text())
            self.assertEqual(launches[0][1], launches[1][1])
            self.assertTrue(launches[0][3].exists())

    def test_standalone_pbx_routes_cargo_from_selected_runtime(self):
        script = runner.ROOT / "scripts/pbx-conformance/run.py"
        runtime = runner.ROOT.parent / "runtime"
        studio = runner.ROOT.parent / "studio"
        with (
            patch.dict(os.environ, {"CARGO_TARGET_DIR": "custom"}),
            patch.object(
                sys, "argv", [str(script), "--runtime", str(runtime), "--studio", str(studio)]
            ),
            patch("platform.platform", return_value="stub"),
            patch("subprocess.check_output", return_value="stub"),
            patch("subprocess.run") as call,
            patch("builtins.print"),
        ):
            runpy.run_path(str(script), run_name="__main__")
            self.assertEqual(str(runtime / "custom"), os.environ["CARGO_TARGET_DIR"])
        self.assertEqual(runtime, call.call_args.kwargs["cwd"])

    def test_java_version_ignores_echoed_options_and_requires_actual_jdk25(self):
        output = 'Picked up JAVA_TOOL_OPTIONS: -Dprivate=hidden\nopenjdk version "25.0.4" LTS\n'
        self.assertEqual('openjdk version "25.0.4" LTS', runner.java_version(output))
        with self.assertRaises(runner.Failure):
            runner.java_version(
                'Picked up JAVA_TOOL_OPTIONS: version "25.0.4"\nopenjdk version "21.0.4"\n'
            )

    def test_literal_values_spaces_and_inherited_precedence(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ".env").write_text(
                "# comment\nexport CUSTOM='value with spaces'\nPRIORITY=file\nLITERAL=$(touch never)\n"
            )
            env = runner.load_environment(root, {"PRIORITY": "environment"})
            self.assertEqual("value with spaces", env["CUSTOM"])
            self.assertEqual("environment", env["PRIORITY"])
            self.assertEqual("$(touch never)", env["LITERAL"])
            self.assertFalse((root / "never").exists())

    def test_missing_explicit_file_and_malformed_values_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(runner.Failure):
                runner.load_environment(root, {"PROMETEU_ENV_FILE": "missing.env"})
            for contents in ("broken", "TOKEN='unfinished", "HOME=/tmp/repurposed"):
                (root / ".env").write_text(contents)
                with self.subTest(contents=contents), self.assertRaises(runner.Failure):
                    runner.load_environment(root, {})

    def test_paths_resolve_from_tooling_and_timeout_is_validated(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            config = runner.Configuration(root, {"PROMETEU_RUNTIME_DIR": "../runtime with spaces"})
            self.assertEqual((root / "../runtime with spaces").resolve(), config.runtime)
            for value in ("0", "-1", "oops"):
                with self.subTest(value=value), self.assertRaises(runner.Failure):
                    runner.Configuration(root, {"PROMETEU_COMMAND_TIMEOUT": value})


class EvidenceTest(unittest.TestCase):
    def test_version_generation_preserves_timestamp_until_content_changes(self):
        script = runner.ROOT.parent / "runtime/scripts/gen-version.sh"
        with tempfile.TemporaryDirectory() as directory:
            parent = Path(directory)
            root = parent / "runtime"
            root.mkdir()
            product = parent / "product-version.txt"
            product.write_text("1.2.3\n")
            subprocess.run(["bash", str(script)], cwd=root, check=True, capture_output=True)
            version = root / "VERSION.txt"
            os.utime(version, ns=(1_000_000_000, 1_000_000_000))
            subprocess.run(["bash", str(script)], cwd=root, check=True, capture_output=True)
            self.assertEqual(1_000_000_000, version.stat().st_mtime_ns)
            product.write_text("2.0.0\n")
            subprocess.run(["bash", str(script)], cwd=root, check=True, capture_output=True)
            self.assertEqual("2.0.0\n", version.read_text())
            self.assertNotEqual(1_000_000_000, version.stat().st_mtime_ns)

    def test_distribution_requires_all_archives_with_matching_checksums(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for package in runner.RUNTIME_PACKAGES:
                archive = root / f"{package}-host.zip"
                archive.write_bytes(package.encode())
                (root / (archive.name + ".sha256")).write_text(
                    f"{runner.digest(archive)}  {archive.name}\n"
                )
            runner.validate_distribution(root, "host")
            (root / "pbxgen-stress-host.zip").write_bytes(b"corrupt")
            with self.assertRaises(runner.Failure):
                runner.validate_distribution(root, "host")

    def test_missing_skipped_failed_and_incomplete_junit_cannot_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(runner.Failure):
                runner.junit_summary(root)
            xml = root / "TEST-suite.xml"
            for attributes in ('tests="0"', 'tests="1" skipped="1"', 'tests="1" failures="1"'):
                xml.write_text(f'<testsuite name="actual" {attributes}/>')
                with self.subTest(attributes=attributes), self.assertRaises(runner.Failure):
                    runner.junit_summary(root)
            xml.write_text('<testsuite name="actual" tests="2"/>')
            with self.assertRaises(runner.Failure):
                runner.junit_summary(root, ["missing"])
            self.assertEqual(2, runner.junit_summary(root, ["actual"])["tests"])

    def test_rust_requires_an_executed_successful_harness(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "run.log"
            for text in (
                "Finished compilation only",
                "test result: ok. 0 passed; 0 failed; 0 ignored;",
                "test result: FAILED. 2 passed; 1 failed;",
            ):
                log.write_text(text)
                with self.subTest(text=text), self.assertRaises(runner.Failure):
                    runner.rust_summary(log)
            log.write_text("test result: ok. 3 passed; 0 failed; 2 ignored;")
            self.assertEqual({"passed": 3, "ignored": 2}, runner.rust_summary(log))

    def test_distribution_extraction_rejects_escape_and_preserves_executables(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive = root / "bundle.zip"
            with zipfile.ZipFile(archive, "w") as zipped:
                zipped.writestr("../escape", "bad")
            with self.assertRaises(runner.Failure):
                runner.extract_runtime(archive, root / "bad")
            self.assertFalse((root / "escape").exists())
            with zipfile.ZipFile(archive, "w") as zipped:
                for name in runner.BINARIES:
                    info = zipfile.ZipInfo("bundle/" + name)
                    info.external_attr = 0o100755 << 16
                    zipped.writestr(info, "native executable")
            installed = runner.extract_runtime(archive, root / "good")
            self.assertEqual(root / "good/bundle", installed)
            self.assertTrue(all(os.access(installed / name, os.X_OK) for name in runner.BINARIES))


class DispatchTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="tooling path with spaces ")
        self.root = Path(self.temp.name)
        (self.root / "dist-workspace.toml").write_text(
            (runner.ROOT / "dist-workspace.toml").read_text()
        )
        self.config = runner.Configuration(
            self.root, {"PROMETEU_RUNTIME_DIR": "runtime", "PROMETEU_STUDIO_DIR": "studio"}
        )

    def tearDown(self):
        for path in self.root.rglob("*"):
            if path.is_dir() and not path.is_symlink():
                path.chmod(path.stat().st_mode | 0o700)
        self.temp.cleanup()

    def manifest(self, run):
        return json.loads((run.run / "manifest.json").read_text())

    def test_failed_producer_aborts_pipeline_and_persists_logs(self):
        run = runner.Runner(self.config, "build")

        def failed_build():
            run.step(
                "native-build",
                [sys.executable, "-c", "print('build failed');raise SystemExit(23)"],
                self.root,
            )

        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(run, "build_runtime", side_effect=failed_build),
            patch.object(run, "build_studio") as studio,
        ):
            with self.assertRaises(runner.Failure):
                exercise_workflow(run)
            studio.assert_not_called()
        result = self.manifest(run)
        self.assertEqual("FAILED", result["status"])
        self.assertEqual(23, result["steps"][0]["exitCode"])
        self.assertIn("build failed", Path(result["steps"][0]["log"]).read_text())

    def test_arguments_with_shell_metacharacters_are_literal(self):
        run = runner.Runner(self.config, "doctor")
        value = "literal $(touch NEVER) ; path with spaces"
        step = run.step(
            "argv", [sys.executable, "-c", "import sys; print(sys.argv[1])", value], self.root
        )
        self.assertEqual(value, Path(step["log"]).read_text().strip())
        self.assertFalse((self.root / "NEVER").exists())

    def test_timeout_terminates_its_owned_descendant(self):
        self.config.timeout = 1
        run = runner.Runner(self.config, "doctor")
        marker = self.root / "leaked-child"
        child = f"import time;from pathlib import Path;time.sleep(2);Path({str(marker)!r}).write_text('leaked')"
        parent = f"import subprocess,sys,time;subprocess.Popen([sys.executable,'-c',{child!r}]);time.sleep(30)"
        with self.assertRaises(subprocess.TimeoutExpired):
            run.step("timeout", [sys.executable, "-c", parent], self.root)
        time.sleep(1.5)
        self.assertFalse(marker.exists(), "Grandchild survived the owned process-group timeout")
        self.assertEqual("FAILED", self.manifest(run)["steps"][0]["status"])

    def test_dry_run_never_executes_or_reports_passed(self):
        self.config.dry = True
        run = runner.Runner(self.config, "build")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(runner.subprocess, "Popen") as child,
        ):
            exercise_workflow(run)
            child.assert_not_called()
        result = self.manifest(run)
        self.assertEqual("PLANNED", result["status"])
        self.assertEqual({"PLANNED"}, {step["status"] for step in result["steps"]})

    def test_headless_plan_needs_only_producer_checkouts(self):
        self.config.dry = True
        run = runner.Runner(self.config, "integration-tests")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(runner.subprocess, "Popen") as child,
        ):
            exercise_workflow(run)
            child.assert_not_called()
        result = self.manifest(run)
        self.assertEqual("PLANNED", result["status"])
        args = [arg for step in result["steps"] for arg in step["argv"]]
        early = next(
            step for step in result["steps"] if step["name"] == "installed-headless-producers"
        )
        later = next(step for step in result["steps"] if step["name"] == "studio-headless")
        for suite in runner.HEADLESS_PROCESS_SUITES:
            self.assertEqual(1, args.count(suite))
            self.assertIn(suite, early["argv"])
        for suite in runner.HEADLESS_SUITES:
            self.assertIn(suite, later["argv"])
        play = next(step for step in result["steps"] if step["name"] == "play-headless")
        for suite in runner.PLAY_SUITES:
            self.assertIn(suite, play["argv"])
        self.assertFalse(any("zelda" in arg.lower() or "ports/nes" in arg for arg in args))

    def test_desktop_plan_runs_both_play_suites(self):
        self.config.dry = True
        run = runner.Runner(self.config, "desktop-tests")
        with patch.object(run, "doctor"):
            exercise_workflow(run)
        steps = {step["name"]: step for step in self.manifest(run)["steps"]}
        self.assertIn(
            ":prometeu-studio-ui-javafx:playComponentsDesktopTest", steps["studio-desktop"]["argv"]
        )
        self.assertIn("p.studio.app.DesktopPlaySpec", steps["play-desktop"]["argv"])
        self.assertIn("-Pprometeu.desktop=true", steps["play-desktop"]["argv"])

    def test_installed_producers_require_each_suite_in_integration_reports(self):
        run = runner.Runner(self.config, "verify")
        reports = self.config.studio.parent / "integration-tests/build/test-results/test"
        reports.mkdir(parents=True)
        knowledge = "p.studio.app.compiler.InstalledKnowledgeTest"
        (reports / ("TEST-" + knowledge + ".xml")).write_text(
            f'<testsuite name="{knowledge}" tests="1" failures="0" errors="0" skipped="0"/>'
        )
        for name in runner.HEADLESS_PROCESS_SUITES:
            (reports / ("TEST-" + name + ".xml")).write_text(
                f'<testsuite name="{name}" tests="1" failures="0" errors="0" skipped="0"/>'
            )
        record = {}
        with patch.object(run, "gradle_tests"), patch.object(run, "step", return_value=record):
            run.installed_pbx_producers()
        self.assertEqual(len(runner.HEADLESS_PROCESS_SUITES) + 1, record["junit"]["tests"])
        (reports / ("TEST-" + runner.HEADLESS_PROCESS_SUITES[0] + ".xml")).unlink()
        with patch.object(run, "gradle_tests"), patch.object(run, "step", return_value={}):
            with self.assertRaisesRegex(runner.Failure, "missing suites"):
                run.installed_pbx_producers()

    def test_verify_orders_coverage_after_integration_and_suppresses_eager_jacoco(self):
        self.config.dry = True
        run = runner.Runner(self.config, "verify")
        with patch.object(run, "doctor"), patch.object(run, "snapshot_source", return_value={}):
            exercise_workflow(run)
        steps = run.manifest["steps"]
        names = [step["name"] for step in steps]
        self.assertLess(names.index("studio-unit-gate"), names.index("studio-headless"))
        self.assertLess(
            names.index("cross-component-compiler-fixtures"), names.index("irbackend-java-fixture")
        )
        self.assertLess(
            names.index("cross-component-compiler-fixtures"), names.index("pbx-conformance")
        )
        compiler_args = steps[names.index("cross-component-compiler-fixtures")]["argv"]
        self.assertIn("p.studio.compiler.*", compiler_args)
        self.assertTrue(any(arg.startswith("-PrustBackendExecutable=") for arg in compiler_args))
        self.assertTrue(any(arg.startswith("-PpbxInspectorExecutable=") for arg in compiler_args))
        self.assertLess(
            names.index("irbackend-java-fixture"), names.index("irbackend-rust-interop")
        )
        exporter = steps[names.index("irbackend-java-fixture")]["argv"]
        self.assertEqual(str(self.config.studio / "gradlew"), exporter[0])
        self.assertEqual(
            ["-p", str(self.config.studio.parent / "integration-tests"), "exportInteropFixture"],
            exporter[1:4],
        )
        self.assertLess(names.index("irbackend-rust-interop"), names.index("studio-headless"))
        self.assertLess(names.index("studio-headless"), names.index("runtime-coverage-gate"))
        self.assertLess(names.index("runtime-coverage-gate"), names.index("studio-coverage-gate"))
        self.assertEqual(
            ["make", "ci-domain-tests"], steps[names.index("runtime-unit-gate")]["argv"]
        )
        self.assertEqual(
            ["make", "ci-domain-coverage"], steps[names.index("runtime-coverage-gate")]["argv"]
        )
        self.assertIn("jacocoTestReport", steps[names.index("studio-unit-gate")]["argv"])
        self.assertIn("-x", steps[names.index("studio-unit-gate")]["argv"])
        self.assertIn("-x", steps[names.index("studio-coverage-gate")]["argv"])
        no_coverage = str(self.config.root / "scripts/studio-no-coverage.init.gradle")
        self.assertNotIn(no_coverage, steps[names.index("studio-headless")]["argv"])
        self.assertNotIn(no_coverage, steps[names.index("studio-unit-gate")]["argv"])
        for name in (
            "tooling-checks",
            "runtime-unit-gate",
            "studio-unit-gate",
            "native-packer-contract",
            "irbackend-rust-interop",
            "runtime-integration",
            "runtime-coverage-gate",
            "studio-coverage-gate",
        ):
            self.assertEqual(1, names.count(name), name)

    def test_tests_route_combines_units_and_integration_once_without_coverage(self):
        self.config.dry = True
        run = runner.Runner(self.config, "tests")
        with patch.object(run, "doctor"), patch.object(run, "snapshot_source", return_value={}):
            exercise_workflow(run)
        names = [step["name"] for step in run.manifest["steps"]]
        for name in (
            "prepare-development",
            "runtime-unit-tests",
            "studio-local-unit-tests",
            "native-packer-contract",
            "irbackend-rust-interop",
            "runtime-integration",
        ):
            self.assertEqual(1, names.count(name), name)
        self.assertNotIn("runtime-coverage-gate", names)
        self.assertNotIn("studio-coverage-gate", names)

    def test_verify_failure_before_coverage_stops_coverage_and_report(self):
        self.config.dry = True
        run = runner.Runner(self.config, "verify")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(run, "prepare_development", side_effect=runner.Failure("build failed")),
            patch.object(run, "coverage_gates") as coverage,
        ):
            with self.assertRaises(runner.Failure):
                exercise_workflow(run)
        coverage.assert_not_called()
        self.assertEqual("FAILED", self.manifest(run)["status"])

    def test_runtime_coverage_failure_stops_studio_coverage(self):
        run = runner.Runner(self.config, "verify")
        for name in ("runtime", "docs", "contracts"):
            (self.root / name).mkdir()
        (self.root / "product-version.txt").write_text("1")
        with patch.object(run, "step", side_effect=runner.Failure("coverage failed")) as step:
            with self.assertRaisesRegex(runner.Failure, "coverage failed"):
                run.coverage_gates()
        self.assertEqual(["runtime-coverage-gate"], [call.args[0] for call in step.call_args_list])
        self.assertEqual(self.config.runtime, step.call_args.args[2])

    def test_integration_route_prepares_and_runs_integration(self):
        run = runner.Runner(self.config, "integration-tests")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(run, "prepare_development") as prepare,
            patch.object(run, "build_pbx_inspector"),
            patch.object(run, "qualify"),
            patch.object(run, "integration_gate") as integration,
        ):
            exercise_workflow(run)
        prepare.assert_called_once()
        integration.assert_called_once()

    def test_local_unit_route_uses_runtime_target_without_studio(self):
        run = runner.Runner(self.config, "unit-tests-runtime")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}) as snapshot,
            patch.object(run, "step") as step,
        ):
            exercise_workflow(run)
        snapshot.assert_not_called()
        self.assertEqual(
            str(run.runtime_build_target()), step.call_args.args[3]["CARGO_TARGET_DIR"]
        )

    def test_unit_junit_is_preserved_before_integration(self):
        run = runner.Runner(self.config, "verify")
        report = (
            self.config.studio
            / "prometeu-packer/prometeu-packer-v1/build/test-results/test/TEST-p.packer.services.PackerAssetDeclarationParserTest.xml"
        )
        report.parent.mkdir(parents=True)
        report.write_text('<testsuite name="unit" tests="1"/>')
        data = self.config.studio / "module/build/jacoco/test.exec"
        data.parent.mkdir(parents=True)
        data.write_bytes(b"unit tests")
        with patch.object(run, "step"):
            run.unit_gates()
        report.write_text("replaced")
        saved = run.run / "studio-unit-junit" / report.relative_to(self.config.studio)
        self.assertEqual('<testsuite name="unit" tests="1"/>', saved.read_text())
        self.assertEqual(1, run.manifest["unitGate"]["tests"])

    def test_selective_studio_cleanup_preserves_classes_and_rejects_symlinks(self):
        studio = self.config.studio
        (studio / "build.gradle.kts").parent.mkdir(parents=True)
        (studio / "build.gradle.kts").write_text("")
        build = studio / "build"
        for name in (
            "classes/java/main/Thing.class",
            "test-results/test/TEST-old.xml",
            "jacoco/test.exec",
            "reports/jacoco/old.xml",
        ):
            path = build / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("old")
        run = runner.Runner(self.config, "verify")
        run.clear_studio_unit_evidence()
        self.assertTrue((build / "classes/java/main/Thing.class").exists())
        self.assertFalse((build / "test-results/test").exists())
        self.assertFalse((build / "jacoco/test.exec").exists())
        self.assertFalse((build / "reports/jacoco").exists())
        (build / "test-results/test").symlink_to(self.root, target_is_directory=True)
        with self.assertRaisesRegex(runner.Failure, "symlinked"):
            run.clear_studio_unit_evidence()
        self.assertTrue((self.root / "dist-workspace.toml").exists())

    def test_removed_module_evidence_is_cleared_even_in_hidden_directory(self):
        studio = self.config.studio
        build = studio / ".archived/removed-module/build"
        for name in (
            "test-results/test/TEST-stale.xml",
            "jacoco/test.exec",
            "classes/java/main/Kept.class",
        ):
            path = build / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("stale")
        run = runner.Runner(self.config, "verify")
        run.clear_studio_unit_evidence()
        self.assertFalse((build / "test-results/test").exists())
        self.assertFalse((build / "jacoco/test.exec").exists())
        self.assertTrue((build / "classes/java/main/Kept.class").exists())

    def test_make_verify_orders_studio_and_coverage_after_integration(self):
        tooling = Path(__file__).resolve().parents[1]
        plan = subprocess.check_output(["make", "-n", "verify"], cwd=tooling, text=True)
        steps = [
            line.split("scripts/actions/")[1].split(".py")[0]
            for line in plan.splitlines()
            if "scripts/actions/" in line
        ]
        self.assertLess(steps.index("studio-unit-gate"), steps.index("integration-gate"))
        self.assertLess(steps.index("integration-gate"), steps.index("runtime-coverage"))
        self.assertLess(steps.index("runtime-coverage"), steps.index("studio-coverage"))

    def test_runtime_plan_uses_a_fresh_tooling_workspace(self):
        self.config.dry = True
        self.config.target = "example-target"
        run = runner.Runner(self.config, "build-runtime")
        run.build_runtime()
        workspace = run.run / "runtime-distribution"
        self.assertIn(
            "cargo:" + str(self.config.runtime), (workspace / "dist-workspace.toml").read_text()
        )
        build = run.manifest["steps"][-1]
        self.assertEqual(str(workspace), build["cwd"])
        self.assertEqual("dist", build["argv"][0])
        self.assertFalse(any("dist-staging" in arg for arg in build["argv"]))

    def test_build_keeps_sdk_and_extracted_installation_separate(self):
        self.config.target = "host"
        source = self.config.runtime
        for name in (
            "devtools/debugger-protocol/protocol.json",
            "devtools/headless-protocol/requests.json",
            "../docs/specs/runtime/11a-headless-automation-protocol.md",
            "VERSION.txt",
        ):
            path = source / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fixture")
        run = runner.Runner(self.config, "build-runtime")

        def fake_step(name, argv, cwd, extra=None):
            if name != "build-runtime":
                return
            output = cwd / "target/distrib"
            output.mkdir(parents=True)
            for package in runner.RUNTIME_PACKAGES:
                archive = output / f"{package}-host.zip"
                with zipfile.ZipFile(archive, "w") as zipped:
                    for executable in runner.BINARIES:
                        info = zipfile.ZipInfo("bundle/" + executable)
                        info.external_attr = 0o100755 << 16
                        zipped.writestr(info, "native executable")
                (output / (archive.name + ".sha256")).write_text(
                    f"{runner.digest(archive)}  {archive.name}\n"
                )

        with patch.object(run, "step", side_effect=fake_step):
            run.build_runtime()
        self.assertTrue((run.runtime_install / "prometeu").is_file())
        self.assertTrue(
            (run.run / "artifacts/runtime/sdk/devtools/headless-protocol/requests.json").is_file()
        )
        self.assertEqual(
            "fixture",
            (
                run.run / "artifacts/runtime/sdk/docs/runtime/11a-headless-automation-protocol.md"
            ).read_text(),
        )
        distribution = Path(run.manifest["artifacts"]["runtime"]["distribution"])
        self.assertTrue(distribution.is_relative_to(run.run))
        self.assertEqual(
            runner.tree_identity(distribution),
            run.manifest["artifacts"]["runtime"]["distributionFiles"],
        )

    def test_runtime_cache_is_reused_isolated_and_never_reuses_old_distribution(self):
        self.config.target = "host"
        source = self.config.runtime
        for name in (
            "devtools/debugger-protocol/protocol.json",
            "devtools/headless-protocol/requests.json",
            "../docs/specs/runtime/11a-headless-automation-protocol.md",
            "VERSION.txt",
        ):
            path = source / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fixture")
        targets = []

        def fake_step(name, argv, cwd, extra=None):
            if name != "build-runtime":
                return
            cache = Path(extra["CARGO_TARGET_DIR"])
            targets.append(cache)
            output = cwd / "target/distrib"
            self.assertFalse(output.exists())
            output.mkdir(parents=True)
            for package in runner.RUNTIME_PACKAGES:
                archive = output / f"{package}-host.zip"
                with zipfile.ZipFile(archive, "w") as zipped:
                    for executable in runner.BINARIES:
                        info = zipfile.ZipInfo("bundle/" + executable)
                        info.external_attr = 0o100755 << 16
                        zipped.writestr(info, str(len(targets)))
                (output / (archive.name + ".sha256")).write_text(
                    f"{runner.digest(archive)}  {archive.name}\n"
                )

        first = runner.Runner(self.config, "build-runtime")
        with patch.object(first, "step", side_effect=fake_step):
            first.build_runtime()
        artifact = Path(first.manifest["artifacts"]["runtime"]["archive"])
        original = runner.digest(artifact)
        (targets[0] / "retained").write_text("cache")
        second = runner.Runner(self.config, "build-runtime")
        with patch.object(second, "step", side_effect=fake_step):
            second.build_runtime()
        self.assertEqual(targets[0], targets[1])
        self.assertEqual("cache", (targets[1] / "retained").read_text())
        self.assertEqual(original, runner.digest(artifact))
        self.assertNotEqual(
            original, runner.digest(second.manifest["artifacts"]["runtime"]["archive"])
        )
        self.config.dry = True
        for runtime, target in ((source, "other"), (self.root / "other-checkout", "host")):
            self.config.runtime, self.config.target = runtime, target
            probe = runner.Runner(self.config, "build-runtime")
            with patch.object(probe, "step") as step:
                probe.build_runtime()
            self.assertNotEqual(str(targets[0]), step.call_args.args[3]["CARGO_TARGET_DIR"])

    def test_inspector_uses_cargo_output(self):
        self.config.target = "host"
        targets = []
        names = ("pbx_inspect", "pbx_catalog_fixtures", "pbx_registry_fixtures")

        def fake_step(name, argv, cwd, extra=None):
            self.assertEqual("build-pbx-inspector", name)
            cache = Path(extra["CARGO_TARGET_DIR"])
            targets.append(cache)
            examples = cache / "debug/examples"
            examples.mkdir(parents=True, exist_ok=True)
            for executable in names:
                path = examples / executable
                path.write_text(str(len(targets)))
                path.chmod(0o755)

        first = runner.Runner(self.config, "verify")
        with patch.object(first, "step", side_effect=fake_step):
            first.build_pbx_inspector()
        original = targets[0] / "debug/examples/pbx_inspect"
        self.assertEqual("1", original.read_text())
        second = runner.Runner(self.config, "verify")
        with patch.object(second, "step", side_effect=fake_step):
            second.build_pbx_inspector()
        self.assertEqual(targets[0], targets[1])
        self.assertEqual("2", original.read_text())
        self.assertEqual(
            str(original),
            second.manifest["artifacts"]["pbxInspector"]["executables"]["pbx_inspect"]["path"],
        )
        self.config.dry = True
        for runtime, target in ((self.root / "other-checkout", "host"),):
            self.config.runtime, self.config.target = runtime, target
            probe = runner.Runner(self.config, "verify")
            with patch.object(probe, "step") as step:
                probe.build_pbx_inspector()
            self.assertNotEqual(str(targets[0]), step.call_args.args[3]["CARGO_TARGET_DIR"])

    def test_shared_runtime_target_and_override(self):
        run = runner.Runner(self.config, "verify")
        self.assertEqual(self.config.runtime / "target", run.runtime_build_target())
        self.config.env["CARGO_TARGET_DIR"] = "custom target"
        self.assertEqual(self.config.runtime / "custom target", run.runtime_build_target())
        with patch.object(run, "step") as step:
            run.runtime_unit_gate()
            self.assertTrue(
                all(
                    call.args[3]["CARGO_TARGET_DIR"] == str(run.runtime_build_target())
                    for call in step.call_args_list
                )
            )
            run.run_pbx_conformance()
            self.assertEqual(
                str(run.runtime_build_target()), step.call_args.args[3]["CARGO_TARGET_DIR"]
            )
            self.config.dry = True
            run.rust_tests("integration", ["make", "test-integration"])
            self.assertEqual(
                str(run.runtime_build_target()), step.call_args.args[3]["CARGO_TARGET_DIR"]
            )
        self.config.env["CARGO_TARGET_DIR"] = str(self.root / "absolute")
        self.assertEqual((self.root / "absolute").resolve(), run.runtime_build_target())
        (self.root / "linked").symlink_to(self.root, target_is_directory=True)
        self.config.env["CARGO_TARGET_DIR"] = str(self.root / "linked")
        with self.assertRaises(runner.Failure):
            run.runtime_build_target()
        self.config.env["CARGO_TARGET_DIR"] = str(self.root / "absolute")
        self.config.dry = True
        with patch.object(run, "step") as step:
            run.coverage_gates()
            self.assertEqual(
                str(run.runtime_build_target() / "coverage-build"),
                step.call_args_list[0].args[3]["CARGO_TARGET_DIR"],
            )

    def test_inspector_cache_rejects_symlinked_artifact(self):
        self.config.target = "host"
        run = runner.Runner(self.config, "verify")

        def fake_step(name, argv, cwd, extra=None):
            examples = Path(extra["CARGO_TARGET_DIR"]) / "debug/examples"
            examples.mkdir(parents=True)
            (examples / "pbx_inspect").symlink_to(self.root / "untrusted")

        with patch.object(run, "step", side_effect=fake_step):
            with self.assertRaisesRegex(runner.Failure, "unsafe PBX inspector"):
                run.build_pbx_inspector()

    def test_promotion_is_content_addressed_and_failure_preserves_current(self):
        run = runner.Runner(self.config, "qualify-runtime")
        run.runtime_install.mkdir(parents=True)
        for binary in runner.BINARIES:
            path = run.runtime_install / binary
            path.write_text("first")
            path.chmod(0o755)
        run.manifest["artifacts"]["runtime"] = {}
        run.promote_runtime()
        current = self.root / "installations/runtime/current"
        first = os.readlink(current)
        self.assertEqual("first", (current / "prometeu").read_text())
        self.assertEqual(0, (current / "prometeu").stat().st_mode & 0o222)
        (run.runtime_install / "prometeu").write_text("second")
        with patch.object(runner.shutil, "copytree", side_effect=OSError("copy failed")):
            with self.assertRaises(OSError):
                run.promote_runtime()
        self.assertEqual(first, os.readlink(current))
        self.assertEqual("first", (current / "prometeu").read_text())
        run.promote_runtime()
        self.assertNotEqual(first, os.readlink(current))
        self.assertEqual("second", (current / "prometeu").read_text())

    def test_promotion_refuses_unmanaged_pointer(self):
        run = runner.Runner(self.config, "qualify-runtime")
        run.runtime_install.mkdir(parents=True)
        for binary in runner.BINARIES:
            path = run.runtime_install / binary
            path.write_text("candidate")
            path.chmod(0o755)
        run.manifest["artifacts"]["runtime"] = {}
        root = self.root / "installations/runtime"
        root.mkdir(parents=True)
        (root / "current").symlink_to(self.root)
        with self.assertRaises(runner.Failure):
            run.promote_runtime()
        self.assertEqual(str(self.root), os.readlink(root / "current"))

    def test_promotion_refuses_existing_installation_with_non_executable_binary(self):
        run = runner.Runner(self.config, "qualify-runtime")
        run.runtime_install.mkdir(parents=True)
        for binary in runner.BINARIES:
            path = run.runtime_install / binary
            path.write_text(binary)
            path.chmod(0o755)
        run.manifest["artifacts"]["runtime"] = {}
        run.promote_runtime()
        current = self.root / "installations/runtime/current"
        pointer = os.readlink(current)
        (current / "prometeu").chmod(0o444)
        with self.assertRaises(runner.Failure):
            run.promote_runtime()
        self.assertEqual(pointer, os.readlink(current))

    def test_qualify_runtime_retains_evidence_after_admission(self):
        run = runner.Runner(self.config, "qualify-runtime")
        identities = {"prometeu": "a", "prometeu-headless": "b", "prometeu-runtime": "c"}
        run.manifest["artifacts"]["runtime"] = {"executables": identities}
        resources = run.run / "qualification-resources/asset-capacity"
        evidence = resources / "evidence"
        evidence.mkdir(parents=True)
        capacity = evidence / "native-capacity-boundaries.json"
        capacity.write_text(json.dumps({"executables": identities}))
        scene = evidence / "scene-arena.json"
        for suffix in (".pbx", ".xml", "-manifest.json"):
            Path(str(scene.with_suffix("")) + suffix).write_text(suffix)
        record = {
            "executables": identities,
            "capacityEvidenceSha256": runner.digest(capacity),
            "abi": "scene-arena-v1-generated-link",
        }
        for suffix, key in (
            (".pbx", "programSha256"),
            (".xml", "junitSha256"),
            ("-manifest.json", "manifestSha256"),
        ):
            record[key] = runner.digest(Path(str(scene.with_suffix("")) + suffix))
        scene.write_text(json.dumps(record))
        reports = self.config.studio.parent / "integration-tests/build/test-results/test"
        reports.mkdir(parents=True)
        (reports / "TEST-p.integration.PlayScenariosSpec.xml").write_text(
            '<testsuite name="p.integration.PlayScenariosSpec" tests="1" failures="0" errors="0" skipped="0"/>'
        )
        with patch.object(run, "step"):
            run.qualify()
        retained = run.run / "scene-qualification/record.json"
        self.assertEqual(record, json.loads(retained.read_text()))
        self.assertEqual(
            str(retained.parent), run.manifest["artifacts"]["sceneQualification"]["path"]
        )

    def test_qualification_uses_runtime_version_for_all_gradle_invocations(self):
        for target, version in (("qualify-runtime", "false"), ("verify", "true")):
            with self.subTest(target=target):
                run = runner.Runner(self.config, target)
                run.c.dry = True
                with patch.object(run, "step") as step:
                    run.qualify()
                for call in step.call_args_list:
                    self.assertEqual(version, call.args[3]["ORG_GRADLE_PROJECT_prometeuDevVersion"])

    def test_failed_qualification_never_promotes(self):
        run = runner.Runner(self.config, "qualify-runtime")
        with (
            patch.object(run, "doctor"),
            patch.object(run, "snapshot_source", return_value={}),
            patch.object(run, "build_runtime"),
            patch.object(run, "qualify", side_effect=runner.Failure("qualification failed")),
            patch.object(run, "promote_runtime") as promote,
        ):
            with self.assertRaises(runner.Failure):
                exercise_workflow(run)
            promote.assert_not_called()


if __name__ == "__main__":
    unittest.main()
