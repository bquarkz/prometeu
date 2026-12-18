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

    def generate_pbx_catalog(self):
        examples = self.runtime_build_target() / "debug/examples"
        self.step(
            "pbx-catalog-fixtures",
            [
                examples / "pbx_catalog_fixtures",
                self.c.studio
                / "prometeu-compiler/prometeu-build-pipeline/build/registry-conformance",
            ],
            self.c.runtime,
        )
        self.step(
            "pbx-registry-fixtures",
            [
                examples / "pbx_registry_fixtures",
                self.c.studio
                / "prometeu-compiler/prometeu-build-pipeline/build/registry-conformance",
            ],
            self.c.runtime,
        )

    def run_pbx_conformance(self):
        self.step(
            "pbx-conformance",
            [
                sys.executable,
                self.c.root / "scripts/pbx-conformance/run.py",
                "--studio",
                self.c.studio,
                "--runtime",
                self.c.runtime,
            ],
            self.c.root,
            {"CARGO_TARGET_DIR": str(self.runtime_build_target())},
        )

    def installed_pbx_producers(self):
        knowledge = "p.studio.app.compiler.InstalledKnowledgeTest"
        project = self.c.studio.parent / "integration-tests"
        record = self.step(
            "installed-pbx-producers",
            [
                self.c.studio / "gradlew",
                "-p",
                project,
                "test",
                "--tests",
                knowledge,
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                *self.compiler_test_properties(),
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ],
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(project / "build/test-results/test", [knowledge])
            self.save()
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in HEADLESS_PROCESS_SUITES:
            args.extend(["--tests", suite])
        args.extend(
            [
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ]
        )
        record = self.step(
            "installed-headless-producers",
            args,
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            summary = junit_summary(project / "build/test-results/test", HEADLESS_PROCESS_SUITES)
            record["junit"] = summary
            self.save()

    def clear_pbx_fixtures(self):
        if self.c.dry:
            return
        path = (
            self.c.studio / "prometeu-compiler/prometeu-build-pipeline/build/registry-conformance"
        )
        if path.is_symlink():
            raise Failure(f"Refusing symlinked PBX fixture directory: {path}")
        if path.exists():
            shutil.rmtree(path)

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
            summary = rust_summary(record["log"])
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
        project = self.c.studio.parent / "integration-tests"
        rom_suites = [
            "p.studio.app.compiler." + name
            for name in (
                "TypedRomAssetTest",
                "ExecutionSourceBuildTest",
                "TargetBuildIntegrationTest",
            )
        ]
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in rom_suites:
            args.extend(["--tests", suite])
        args.extend(
            [
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                f"-PromConformanceDirectory={self.run / 'typed-rom-fixtures/cartridges'}",
                *self.compiler_test_properties(),
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ]
        )
        record = self.step(
            "typed-rom-fixtures", args, project, {"JAVA_TOOL_OPTIONS": self.java_options(True)}
        )
        if not self.c.dry:
            record["junit"] = junit_summary(project / "build/test-results/test", rom_suites)
            self.save()
        self.step(
            "typed-rom-firmware",
            [
                sys.executable,
                self.c.root / "scripts/pbx-conformance/run.py",
                "--studio",
                self.c.studio,
                "--runtime",
                self.c.runtime,
                "--rom-only",
                "--fixtures",
                self.run / "typed-rom-fixtures/cartridges",
            ],
            self.c.root,
            {"CARGO_TARGET_DIR": str(integration_target)},
        )
        self.clear_pbx_fixtures()
        studio_integration_suites = (
            "p.studio.app.animation.AnimationIntegrationTest",
            "p.studio.app.animation.AssetBatchIntegrationTest",
            "p.studio.app.assets.GlyphBanksIntegrationTest",
            "p.studio.app.evidence.EvidenceIntegrationTest",
            "p.studio.app.lsp.AutomationLspQueriesTest",
            "p.studio.app.lsp.InProcessLanguageWorkspaceTest",
            "p.studio.app.lsp.LanguageFailureContractTest",
            "p.studio.app.mcp.IntegratedAiMcpTest",
            "p.studio.app.mcp.McpTaskToolsTest",
        )
        compiler_suites = [
            "p.packer.services.PackerAssetContractTestNativeIntegration",
            "p.packer.services.FileSystemPackerWorkspaceServiceTestNativeIntegration",
            "p.studio.architecture.CommonBackendPbsPrefixScanTest",
            "p.studio.app.runtime.GuestLogWireConformanceTest",
            "p.studio.app.animation.BeaconDenseGlyphBuildTest",
            "p.studio.app.animation.AnimationIntegrationTestNativeIntegration",
            "p.studio.app.assets.SoundAssetPublicationTest",
            "p.studio.app.assets.GlyphAssetPublicationTest",
            "p.studio.app.assets.GlyphBanksIntegrationTestNativeIntegration",
            "p.studio.app.assets.GlyphBankRelocationIntegrationTest",
            "p.studio.app.assets.ProjectDataTest",
            "p.studio.app.mcp.McpTaskToolsTestNativeIntegration",
            "p.studio.app.mcp.StructuredDiagnosticsIntegrationTest",
            "p.studio.compiler.workspaces.AssetSurfaceContextLoaderTestNativeIntegration",
            "p.studio.compiler.backend.registry.PbxRegistryConformanceTest",
            "p.studio.compiler.backend.irvm.RuntimeCatalogPipelineTest",
            "p.studio.compiler.integration.SyntheticFrontendPipelineTest",
            "p.studio.compiler.integration.PongProjectPipelineIntegrationTestNativeIntegration",
            "p.studio.test.RustDiagnosticIntegrationTest",
            "p.studio.compiler.backend.irvm.RuntimeCatalogPipelineTestNativeIntegration",
            "p.studio.compiler.backend.registry.ArrayCopyPipelineTest",
            "p.studio.compiler.backend.registry.IdentityHashingPipelineTestNativeIntegration",
            "p.studio.compiler.backend.registry.StoragePublicationPipelineTest",
            "p.studio.compiler.backend.registry.TypedCommonPipelineTest",
        ]
        compiler_suites.extend(studio_integration_suites)
        compiler_suites.extend(
            "p.studio.compiler.backend.irvm." + name
            for name in (
                "PbsClosuresTest",
                "PbsGenericContractsTest",
                "PbsGenericStructsTest",
                "PbsGuestLifecycleTest",
                "PbsIdentityHashingTest",
                "PbsLinkedTest",
                "PbsListCursorTest",
                "PbsMapKeyvalTest",
                "PbsMemcardTest",
                "PbsResultTest",
                "PbsRuntimeAlignmentTest",
                "PbsRuntimeMathTest",
                "PbsRuntimeRandomTest",
                "PbsSceneReferenceTest",
                "PbsSetTest",
                "PbsSpriteAnimationTest",
                "PbsStackQueueTest",
                "PbsStructuredValuesTest",
            )
        )
        args = [self.c.studio / "gradlew", "-p", project, "test", "-PexcludeDesktop=true"]
        for pattern in (
            *studio_integration_suites,
            "p.studio.compiler.*",
            "p.studio.test.*",
            "p.studio.architecture.CommonBackendPbsPrefixScanTest",
            "p.packer.services.*NativeIntegration",
            "p.studio.app.animation.BeaconDenseGlyphBuildTest",
            "p.studio.app.animation.AnimationIntegrationTestNativeIntegration",
            "p.studio.app.assets.SoundAssetPublicationTest",
            "p.studio.app.assets.GlyphAssetPublicationTest",
            "p.studio.app.assets.ProjectDataTest",
            "p.studio.app.assets.GlyphBanksIntegrationTestNativeIntegration",
            "p.studio.app.assets.GlyphBankRelocationIntegrationTest",
            "p.studio.app.runtime.GuestLogWireConformanceTest",
            "p.studio.app.mcp.StructuredDiagnosticsIntegrationTest",
            "p.studio.app.mcp.McpTaskToolsTestNativeIntegration",
        ):
            args.extend(["--tests", pattern])
        args.extend(
            [
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                f"-PprotocolFixtures={self.c.runtime / 'devtools/studio-protocol/fixtures'}",
                *self.compiler_test_properties(),
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ]
        )
        record = self.step(
            "cross-component-compiler-fixtures",
            args,
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                compiler_suites,
                ["p.studio.app.DesktopPlaySpec"],
            )
            self.save()
        self.generate_pbx_catalog()
        self.installed_pbx_producers()
        self.run_pbx_conformance()
        self.irbackend_contract()
        project = self.c.studio.parent / "integration-tests"
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in HEADLESS_SUITES:
            args.extend(["--tests", suite])
        args.extend(
            [
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ]
        )
        record = self.step(
            "studio-headless", args, project, {"JAVA_TOOL_OPTIONS": self.java_options(True)}
        )
        if not self.c.dry:
            record["junit"] = junit_summary(project / "build/test-results/test", HEADLESS_SUITES)
            self.save()
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in PLAY_SUITES:
            args.extend(["--tests", suite])
        args.extend(
            [
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ]
        )
        record = self.step(
            "play-headless", args, project, {"JAVA_TOOL_OPTIONS": self.java_options(True)}
        )
        if not self.c.dry:
            record["junit"] = junit_summary(project / "build/test-results/test", PLAY_SUITES)
            self.save()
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
            [":prometeu-studio-ui-javafx:playComponentsDesktopTest"],
            False,
            ["p.studio.ui.javafx.play.PlayComponentsDesktopTest"],
        )
        project = self.c.studio.parent / "integration-tests"
        record = self.step(
            "play-desktop",
            [
                self.c.studio / "gradlew",
                "-p",
                project,
                "test",
                "--tests",
                "p.studio.app.DesktopPlaySpec",
                "-Pprometeu.desktop=true",
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ],
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(False)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test", ["p.studio.app.DesktopPlaySpec"]
            )
            self.save()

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
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                [
                    "p.studio.app.compiler.TypedRomAssetTest",
                    "p.studio.app.compiler.ExecutionSourceBuildTest",
                    "p.studio.app.compiler.TargetBuildIntegrationTest",
                ],
                ["p.studio.app.DesktopPlaySpec"],
            )
            self.save()
