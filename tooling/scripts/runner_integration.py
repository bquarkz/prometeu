"""Tooling operations for integration."""

from runner_shared import *


class RunnerIntegration:
    def compiler_test_properties(self):
        examples = self.runtime_build_target() / "debug/examples"
        return [
            f"-PstudioRuntimeInstall={self.runtime_install}",
            f"-PrustBackendExecutable={self.runtime_install / 'prometeu'}",
            f"-PpbxInspectorExecutable={examples / 'pbx_inspect'}",
            f"-PpbxFixtureExecutable={examples / 'pbx_catalog_fixtures'}",
            f"-PpbxRegistryFixtureExecutable={examples / 'pbx_registry_fixtures'}",
        ]

    def build_pbx_inspector(self):
        cache = self.runtime_build_target()
        self.step(
            "build-pbx-inspector",
            [
                "cargo",
                "build",
                "-p",
                "prometeu-irbackend",
                "--example",
                "pbx_inspect",
                "--example",
                "pbx_catalog_fixtures",
                "--example",
                "pbx_registry_fixtures",
            ],
            self.c.runtime,
            {"CARGO_TARGET_DIR": str(cache)},
        )
        if not self.c.dry:
            for directory in (cache / "debug", cache / "debug/examples"):
                if directory.is_symlink():
                    raise Failure(f"Refusing symlinked PBX inspector cache directory: {directory}")
            executables = {}
            for name in ("pbx_inspect", "pbx_catalog_fixtures", "pbx_registry_fixtures"):
                source = cache / "debug/examples" / name
                if source.is_symlink() or not source.is_file() or not os.access(source, os.X_OK):
                    raise Failure(f"Missing or unsafe PBX inspector executable: {source}")
                executables[name] = {"path": str(source)}
            self.manifest["artifacts"]["pbxInspector"] = {"executables": executables}
            self.save()

    def irbackend_contract(self):
        project = self.c.studio.parent / "integration-tests"
        self.step(
            "irbackend-java-fixture",
            [
                self.c.studio / "gradlew",
                "-p",
                project,
                "exportInteropFixture",
                f"-PstudioRoot={self.c.studio}",
                "--no-daemon",
                "--no-parallel",
                "--console=plain",
            ],
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        fixture = project / "build/interop-fixtures"
        if not self.c.dry:
            archived_fixture = self.run / "irbackend-fixtures"
            archived_fixture.mkdir()
            fixture_files = (
                "assembled.pb",
                "assembled.oracle.json",
                "closure.pb",
                "closure.oracle.json",
                "array-copy.pb",
                "array-copy.oracle.json",
                "array-copy-fault.pb",
                "identity.pb",
                "identity.oracle.json",
                "dynamic-array.pb",
                "dynamic-array.oracle.json",
                "trait-call.pb",
                "trait-call.oracle.json",
                "arithmetic.pb",
                "arithmetic.oracle.json",
                "rom-operations.pb",
                "rom-operations.oracle.json",
                "calls-traps.pb",
                "calls-traps.oracle.json",
            )
            for name in fixture_files:
                shutil.copyfile(fixture / name, archived_fixture / name)
            fixture = archived_fixture
        record = self.step(
            "irbackend-rust-interop",
            [
                "cargo",
                "test",
                "--locked",
                "--manifest-path",
                self.c.studio.parent / "integration-tests/irbackend/Cargo.toml",
                "--test",
                "interop",
                "--",
                "--include-ignored",
            ],
            self.c.runtime,
            {
                "CARGO_TARGET_DIR": str(self.runtime_build_target()),
                "IRBACKEND_JAVA_FIXTURE": str(fixture),
            },
        )
        if not self.c.dry:
            summary = rust_summary(record["log"], strict=False)
            record["rust"] = summary
            self.save()

    def integration_gate(self, include_packer=True):
        integration_target = self.runtime_build_target()
        if include_packer:
            self.step(
                "native-packer-contract",
                ["cargo", "test", "-p", "prometeu-packer", "--tests"],
                self.c.runtime,
                {"CARGO_TARGET_DIR": str(integration_target)},
            )
        self.rust_tests("runtime-integration", ["make", "test-integration"], integration_target)
        self.step(
            "prepare-integration-classpath",
            [
                self.c.studio / "gradlew",
                ":prometeu-app:prepareDevClasspath",
                "-PprometeuDevVersion=true",
                "--no-daemon",
                "--console=plain",
            ],
            self.c.studio,
        )
        self.irbackend_contract()
        self.integration_project_tests()
        self.rust_tests(
            "runtime-installed-cli",
            [
                "cargo",
                "test",
                "-p",
                "prometeu-cli",
                "--features",
                "studio-frame-profile,dev-version",
                "--test",
                "automation_process",
                "--",
                "--include-ignored",
            ],
            integration_target,
        )
        self.rust_tests(
            "runtime-debugger-sockets", ["make", "test-debugger-socket"], integration_target
        )

    def desktop_tests(self):
        self.gradle_tests(
            "studio-desktop",
            [
                ":prometeu-studio-ui-javafx:playComponentsDesktopTest",
                ":prometeu-app:beaconInspectorDesktopTest",
            ],
            False,
            [
                "p.studio.ui.javafx.play.PlayComponentsDesktopTest",
                "p.studio.app.BeaconInspectorDesktopTest",
            ],
        )

    def integration_project_tests(self):
        project = self.c.studio.parent / "integration-tests"
        record = self.step(
            "cross-component-tests",
            [
                self.c.studio / "gradlew",
                "-p",
                project,
                "test",
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                f"-PprotocolFixtures={self.c.runtime / 'devtools/studio-protocol/fixtures'}",
                *self.compiler_test_properties(),
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ],
            project,
        )
        if not self.c.dry:
            reports = project / "build/test-results/test"
            if list(reports.rglob("TEST-*.xml")):
                record["junit"] = junit_summary(reports, strict=False)
                self.save()
