"""Tooling operations for tests."""

from runner_shared import *


class RunnerTests:
    def gradle_tests(self, name, tasks, headless, required):
        reports = self.run / name
        args = [
            self.c.studio / "gradlew",
            "--init-script",
            self.c.root / "scripts/integration.init.gradle",
            "--init-script",
            self.c.root / "scripts/studio-no-coverage.init.gradle",
            *tasks,
            *self.compiler_test_properties(),
            f"-PstudioPlayHost={self.runtime_install / 'prometeu-runtime'}",
            "--no-daemon",
            "--no-parallel",
            "--console=plain",
        ]
        record = self.step(
            name,
            args,
            self.c.studio,
            {
                "JAVA_TOOL_OPTIONS": self.java_options(headless),
                "PROMETEU_STAGE_REPORTS": str(reports),
                "PROMETEU_STUDIO_INSTALL": str(self.studio_install),
                "PROMETEU_NATIVE_CARTRIDGE": str(self.c.runtime / "test-cartridges/dummy-boy"),
                "PROMETEU_PROTOCOL_FIXTURES": str(
                    self.c.runtime / "devtools/studio-protocol/fixtures"
                ),
                "PROMETEU_TEST_TASKS": ",".join(task.rsplit(":", 1)[-1] for task in tasks),
                "PROMETEU_TEST_HEADLESS": str(headless).lower(),
            },
        )
        if not self.c.dry:
            summary = junit_summary(reports, required)
            record["junit"] = summary
            self.save()
        return record

    def rust_tests(self, name, args, target_dir=None):
        env = {"PROMETEU_PROTOCOL_TEST_INSTALL": str(self.runtime_install)}
        env["CARGO_TARGET_DIR"] = str(target_dir or self.runtime_build_target())
        record = self.step(name, args, self.c.runtime, env)
        if not self.c.dry:
            summary = rust_summary(record["log"])
            record["rust"] = summary
            self.save()

    def unit_gates(self):
        self.runtime_unit_gate()
        self.studio_unit_gate()

    def tooling_checks(self):
        self.step(
            "tooling-checks",
            [sys.executable, "-m", "unittest", "discover", "-s", "tests"],
            self.c.root,
        )

    def local_unit_tests(self, runtime=True, studio=True):
        if runtime:
            self.step(
                "runtime-unit-tests",
                [
                    "cargo",
                    "test",
                    "--workspace",
                    "--lib",
                    "--bins",
                    "--all-features",
                    "--no-fail-fast",
                ],
                self.c.runtime,
                {"CARGO_TARGET_DIR": str(self.runtime_build_target())},
            )
        if studio:
            reports = self.run / "studio-unit-junit"
            record = self.step(
                "studio-local-unit-tests",
                [
                    self.c.studio / "gradlew",
                    "--init-script",
                    self.c.root / "scripts/studio-unit.init.gradle",
                    "test",
                    "-x",
                    "jacocoTestReport",
                    "--continue",
                    "--parallel",
                    "--max-workers=2",
                    "--no-daemon",
                    "--console=plain",
                ],
                self.c.studio,
                {
                    "PROMETEU_UNIT_REPORTS": str(reports),
                    "JAVA_TOOL_OPTIONS": self.java_options(True),
                    "JAVA_OPTS": "-Xmx2g",
                },
            )
            if not self.c.dry:
                record["junit"] = junit_summary(
                    reports, ["p.packer.services.PackerAssetDeclarationParserTest"]
                )

    def runtime_unit_gate(self):
        env = {"CARGO_TARGET_DIR": str(self.runtime_build_target())}
        self.step("runtime-unit-gate", ["make", "ci-domain-tests"], self.c.runtime, env)
        self.step(
            "native-packer-contract",
            ["cargo", "test", "-p", "prometeu-packer", "--tests"],
            self.c.runtime,
            env,
        )

    def studio_build_directories(self):
        for root, dirs, files in os.walk(self.c.studio, followlinks=False):
            parent = Path(root)
            build = parent / "build"
            if "build" in dirs or "build" in files:
                if build.is_symlink():
                    raise Failure(f"Refusing symlinked Studio evidence path: {build}")
                if build.is_dir():
                    yield build
            dirs[:] = [
                name for name in dirs if name != "build" and not (parent / name).is_symlink()
            ]

    def clear_studio_unit_evidence(self):
        if self.c.dry:
            return
        for build in self.studio_build_directories():
            for relative in (
                "test-results/test",
                "reports/tests/test",
                "jacoco/test.exec",
                "reports/jacoco",
            ):
                path = build / relative
                for item in (
                    build,
                    *[
                        build.joinpath(*Path(relative).parts[:i])
                        for i in range(1, len(Path(relative).parts) + 1)
                    ],
                ):
                    if item.is_symlink():
                        raise Failure(f"Refusing symlinked Studio evidence path: {item}")
                if path.is_dir():
                    shutil.rmtree(path)
                elif path.exists():
                    path.unlink()

    def studio_unit_gate(self, instrumented=True):
        init = (
            []
            if instrumented
            else ["--init-script", self.c.root / "scripts/studio-no-coverage.init.gradle"]
        )
        self.step(
            "studio-unit-gate",
            [
                self.c.studio / "gradlew",
                *init,
                "test",
                "-x",
                "jacocoTestReport",
                "--continue",
                "--parallel",
                "--max-workers=2",
                "--build-cache",
                "--no-daemon",
                "--console=plain",
            ],
            self.c.studio,
            {"JAVA_TOOL_OPTIONS": self.java_options(True), "JAVA_OPTS": "-Xmx2g"},
        )
        if not self.c.dry:
            reports = [
                report
                for build in self.studio_build_directories()
                for report in (build / "test-results/test").glob("TEST-*.xml")
            ]
            suites = [ET.parse(p).getroot() for p in reports]
            if not suites or any(
                int(s.attrib.get(k, "0")) for s in suites for k in ("failures", "errors", "skipped")
            ):
                raise Failure("Studio unit gate produced missing, failed or skipped JUnit evidence")
            required = (
                self.c.studio
                / "prometeu-packer/prometeu-packer-v1/build/test-results/test/TEST-p.packer.services.PackerAssetDeclarationParserTest.xml"
            )
            if not required.is_file():
                raise Failure("Studio unit gate lacks the mandatory packer unit report")
            for report in reports:
                dest = self.run / "studio-unit-junit" / report.relative_to(self.c.studio)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(report, dest)
            if instrumented and not any(
                (build / "jacoco/test.exec").is_file() for build in self.studio_build_directories()
            ):
                raise Failure("Studio unit gate lacks JaCoCo execution data")
            self.manifest["unitGate"] = {"tests": sum(int(s.attrib["tests"]) for s in suites)}
            self.save()

    def coverage_gates(self):
        self.runtime_coverage_gate()
        self.studio_coverage_gate()

    def runtime_coverage_gate(self):
        # Keep llvm-cov's instrumented build separate from normal Cargo builds.
        target = self.runtime_build_target() / "coverage-build"
        self.step(
            "runtime-coverage-gate",
            ["make", "ci-domain-coverage"],
            self.c.runtime,
            {"CARGO_TARGET_DIR": str(target)},
        )
        if not self.c.dry:
            coverage = self.c.runtime / "target/llvm-cov"
            shutil.copytree(coverage, self.run / "runtime-coverage")
            self.step(
                "runtime-domain-audit",
                [
                    sys.executable,
                    self.c.runtime / "scripts/audit-coverage-domains.py",
                    "--report",
                    self.run / "runtime-coverage/report.json",
                    "--json",
                ],
                self.c.runtime,
            )
            shutil.copyfile(
                self.run / "runtime-domain-audit.log", self.run / "runtime-domain-audit.json"
            )

    def studio_coverage_gate(self):
        self.step(
            "studio-coverage-gate",
            [
                self.c.studio / "gradlew",
                "jacocoTestReport",
                "-x",
                "test",
                "--no-daemon",
                "--console=plain",
            ],
            self.c.studio,
            {"JAVA_TOOL_OPTIONS": self.java_options(True), "JAVA_OPTS": "-Xmx2g"},
        )
        if not self.c.dry:
            xml = self.c.studio / "build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml"
            counters = {
                c.attrib["type"]: c.attrib for c in ET.parse(xml).getroot().findall("counter")
            }
            coverage = {}
            for metric, floor in dict(
                CLASS=50, METHOD=50, LINE=50, INSTRUCTION=50, BRANCH=40
            ).items():
                c = counters[metric]
                count = int(c["covered"]) + int(c["missed"])
                if count == 0 or int(c["covered"]) * 100 / count < floor:
                    raise Failure(f"Studio unit coverage below {metric} floor {floor}%")
                coverage[metric] = int(c["covered"]) * 100 / count
            if not (xml.parent / "html/index.html").is_file():
                raise Failure("Studio unit gate lacks consolidated JaCoCo HTML")
            shutil.copyfile(xml, self.run / "studio-unit-jacoco.xml")
            shutil.copytree(xml.parent / "html", self.run / "studio-coverage")
            self.manifest["unitGate"]["coverage"] = coverage
            self.save()
