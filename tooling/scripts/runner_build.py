"""Tooling operations for build."""

from runner_shared import *


class RunnerBuild:
    def build_runtime(self):
        workspace = self.run / "runtime-distribution"
        workspace.mkdir()
        config = (self.c.root / "dist-workspace.toml").read_text()
        (workspace / "dist-workspace.toml").write_text(
            config.replace('"cargo:."', json.dumps("cargo:" + str(self.c.runtime)))
        )
        target_dir = self.runtime_cache("runtime")
        if not self.c.dry:
            distrib = workspace / "target/distrib"
            if distrib.is_symlink():
                raise Failure(f"Refusing symlinked runtime distribution: {distrib}")
            if distrib.exists():
                shutil.rmtree(distrib)
        self.step("runtime-version", ["bash", "scripts/gen-version.sh"], self.c.runtime)
        self.step(
            "build-runtime",
            ["dist", "build", "--artifacts=local", "--target", self.c.target, "--allow-dirty"],
            workspace,
            {"CARGO_TARGET_DIR": str(target_dir)},
        )
        if not self.c.dry:
            validate_distribution(distrib, self.c.target)
            shutil.copytree(distrib, self.run / "artifacts/runtime/distribution")
            distrib = self.run / "artifacts/runtime/distribution"
            validate_distribution(distrib, self.c.target)
            archive = distrib / f"prometeu-cli-{self.c.target}.zip"
            if not archive.is_file():
                raise Failure(f"cargo-dist did not produce {archive}")
            sdk = self.run / "artifacts/runtime/sdk"
            for source, destination in (
                (
                    "devtools/debugger-protocol/protocol.json",
                    "devtools/debugger-protocol/protocol.json",
                ),
                (
                    "../docs/specs/runtime/11a-headless-automation-protocol.md",
                    "docs/runtime/11a-headless-automation-protocol.md",
                ),
            ):
                dest = sdk / destination
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(self.c.runtime / source, dest)
            headless = sdk / "devtools/headless-protocol"
            headless.mkdir(parents=True)
            for source in (self.c.runtime / "devtools/headless-protocol").glob("*.json"):
                shutil.copyfile(source, headless / source.name)
            for protocol in ("debugger-protocol", "headless-protocol"):
                shutil.copyfile(
                    self.c.runtime / "VERSION.txt", sdk / "devtools" / protocol / "VERSION.txt"
                )
            self.runtime_install = extract_runtime(
                archive, self.run / "artifacts/runtime/installation"
            )
            self.manifest["artifacts"]["runtime"] = {
                "archive": str(archive),
                "archiveSha256": digest(archive),
                "distribution": str(distrib),
                "distributionFiles": tree_identity(distrib),
                "sdk": str(sdk),
                "sdkFiles": tree_identity(sdk),
                "version": (self.c.runtime / "VERSION.txt").read_text().strip(),
                "installation": str(self.runtime_install),
                "executables": {name: digest(self.runtime_install / name) for name in BINARIES},
            }
            self.save()
            print(f"Runtime installation: {self.runtime_install}", flush=True)

    def build_studio(self):
        self.step(
            "build-studio",
            [
                self.c.studio / "gradlew",
                ":prometeu-app:installDist",
                "--no-daemon",
                "--console=plain",
            ],
            self.c.studio,
        )
        if not self.c.dry:
            source = self.c.studio / "prometeu-app/build/install/prometeu-app"
            if not (source / "runtime/bin/java").is_file() or not (source / "lib").is_dir():
                raise Failure("Studio installation lacks bundled Java or application libraries")
            shutil.copytree(source, self.studio_install)
            self.manifest["artifacts"]["studio"] = dict(
                tree_identity(self.studio_install), installation=str(self.studio_install)
            )
            self.save()

    def prepare_development(self):
        self.step(
            "prepare-development",
            [sys.executable, self.c.root / "scripts/dev.py", "dev"],
            self.c.root,
        )
        if not self.c.dry:
            self.runtime_install = self.runtime_build_target() / "release"
            self.studio_install = self.c.studio / "prometeu-app/build/dev-classpath"
            self.manifest["artifacts"]["runtime"] = {"installation": str(self.runtime_install)}
            self.manifest["artifacts"]["studio"] = {"installation": str(self.studio_install)}
            self.save()

    def qualify(self):
        version_env = {
            "ORG_GRADLE_PROJECT_prometeuDevVersion": "false"
            if self.target == "qualify-runtime"
            else "true"
        }
        self.step(
            "qualify-runtime",
            [
                sys.executable,
                self.c.root / "scripts/qualify.py",
                "--studio",
                self.c.studio,
                "--runtime",
                self.runtime_install,
                "--resources",
                self.run / "qualification-resources",
            ],
            self.c.root,
            dict(version_env, JAVA_TOOL_OPTIONS=self.java_options(True)),
        )
        if not self.c.dry:
            # Retain provider-produced qualification evidence alongside the invocation log.
            source = (
                self.run
                / "qualification-resources/asset-capacity/evidence/native-capacity-boundaries.json"
            )
            evidence = json.loads(source.read_text())
            identities = (
                self.manifest["artifacts"]["runtime"]["executables"]
                if self.target == "qualify-runtime"
                else {name: digest(self.runtime_install / name) for name in BINARIES}
            )
            if evidence["executables"] != identities:
                raise Failure("Qualification evidence does not identify this runtime build")
            shutil.copyfile(source, self.run / "native-capacity-boundaries.json")
        self.step(
            "qualify-sceneplay",
            [
                sys.executable,
                self.c.root / "scripts/qualify_sceneplay.py",
                "--studio",
                self.c.studio,
                "--runtime",
                self.runtime_install,
                "--resources",
                self.run / "qualification-resources",
            ],
            self.c.root,
            dict(version_env, JAVA_TOOL_OPTIONS=self.java_options(True)),
        )
        if not self.c.dry:
            resources = self.run / "qualification-resources"
            evidence = resources / "asset-capacity/evidence/scene-arena.json"
            capacity = resources / "asset-capacity/evidence/native-capacity-boundaries.json"
            record = validate_scene_evidence(evidence, capacity, identities)
            evidence_dir = self.run / "scene-qualification"
            evidence_dir.mkdir()
            shutil.copyfile(evidence, evidence_dir / "record.json")
            base = evidence.with_suffix("")
            for suffix, key, name in (
                (".pbx", "programSha256", "program.pbx"),
                (".xml", "junitSha256", "junit.xml"),
                ("-manifest.json", "manifestSha256", "manifest.json"),
            ):
                source = Path(str(base) + suffix)
                if digest(source) != record[key]:
                    raise Failure(f"ScenePlay qualification artifact has changed: {name}")
                shutil.copyfile(source, evidence_dir / name)
            self.manifest["artifacts"]["sceneQualification"] = (
                dict(tree_identity(evidence_dir), path=str(evidence_dir))
                if self.target == "qualify-runtime"
                else {"path": str(evidence_dir)}
            )
        self.step(
            "prepare-play-classpath",
            [
                self.c.studio / "gradlew",
                ":prometeu-app:prepareDevClasspath",
                "--no-daemon",
                "--console=plain",
            ],
            self.c.studio,
            version_env,
        )
        project = self.c.studio.parent / "integration-tests"
        self.step(
            "admit-sceneplay",
            [
                self.c.studio / "gradlew",
                "-p",
                project,
                "test",
                "--tests",
                "p.integration.PlayScenariosSpec.generated scene uses only an explicitly paired native target",
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ],
            project,
            dict(
                version_env,
                JAVA_TOOL_OPTIONS=self.java_options(True),
                PROMETEU_TEST_NATIVE_SCENE_REQUIRED="1",
            ),
        )
        if not self.c.dry:
            junit_summary(project / "build/test-results/test", ["p.integration.PlayScenariosSpec"])
        if not self.c.dry:
            self.save()

    def promote_runtime(self):
        """Publish a qualified, immutable candidate without changing user configuration."""
        installations = self.c.root / "installations/runtime"
        if installations.parent.is_symlink() or installations.is_symlink():
            raise Failure("Refusing symlinked installations directory")
        installations.mkdir(parents=True, exist_ok=True)
        require_runtime_executables(self.runtime_install)
        identity = tree_identity(self.runtime_install)
        destination = installations / identity["sha256"]
        current = installations / "current"
        if current.is_symlink():
            target = os.readlink(current)
            if (
                not re.fullmatch(r"[0-9a-f]{64}", target)
                or not (installations / target).is_dir()
                or (installations / target).is_symlink()
            ):
                raise Failure(f"Refusing to replace unmanaged installation pointer: {current}")
        elif current.exists():
            raise Failure(f"Refusing to replace non-symlink installation pointer: {current}")
        if destination.exists() or destination.is_symlink():
            if (
                destination.is_symlink()
                or not destination.is_dir()
                or tree_identity(destination) != identity
            ):
                raise Failure(f"Existing installation does not match candidate: {destination}")
            require_runtime_executables(destination)
        else:
            staged = installations / (".staged-" + uuid.uuid4().hex)
            try:
                shutil.copytree(self.runtime_install, staged)
                if tree_identity(staged) != identity:
                    raise Failure("Runtime changed during promotion")
                require_runtime_executables(staged)
                for path in sorted(staged.rglob("*"), reverse=True):
                    path.chmod(path.stat().st_mode & ~0o222)
                staged.chmod(staged.stat().st_mode & ~0o222)
                staged.rename(destination)
            finally:
                if staged.exists():
                    staged.chmod(staged.stat().st_mode | 0o700)
                    for path in staged.rglob("*"):
                        if path.is_dir():
                            path.chmod(path.stat().st_mode | 0o700)
                    shutil.rmtree(staged)
        pointer = installations / (".current-" + uuid.uuid4().hex)
        try:
            pointer.symlink_to(destination.name, target_is_directory=True)
            pointer.replace(current)
        finally:
            pointer.unlink(missing_ok=True)
        self.manifest["artifacts"]["runtime"]["promotedInstallation"] = str(destination)
        self.manifest["artifacts"]["runtime"]["current"] = str(current)
        self.save()
        print(f"Qualified runtime: {destination}\nCurrent runtime: {current}", flush=True)
