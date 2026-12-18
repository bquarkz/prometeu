#!/usr/bin/env python3
"""Prepare the environment and dispatch producer-owned builds and test suites."""
import argparse
import datetime
import concurrent.futures
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
import threading
import uuid
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import quality_report

ROOT = Path(__file__).resolve().parents[1]
BINARIES = ("prometeu", "prometeu-runtime", "prometeu-headless")
RUNTIME_PACKAGES = (
    "prometeu-cli",
    "prometeu-host-desktop-winit",
    "pbxgen-dummy-boy",
    "pbxgen-stress",
)
# headlessProcessTest runs once in installed-pbx-producers, before PBX conformance.
HEADLESS_PROCESS_SUITES = (
    "p.studio.app.runtime.HeadlessInstalledRuntimeTest",
    "p.studio.app.runtime.GuestTestsInstalledRuntimeTest",
    "p.studio.app.runtime.HeadlessTaskIntegrationTest",
    "p.studio.app.runtime.PongSceneInstalledRuntimeTest",
    "p.studio.app.runtime.PongPrefabLifecycleRuntimeTest",
    "p.studio.app.runtime.PbsArenaLifecycleInstalledRuntimeTest",
    "p.studio.app.animation.AnimationInstalledRuntimeTest",
    "p.studio.app.animation.BeaconWorkshopInstalledRuntimeTest",
    "p.studio.app.packer.NativePackInstalledTest",
)
HEADLESS_TASKS = (
    "memcardProcessTest",
    "assetCapacityProcessTest",
    "sceneAbiQualificationTest",
)
HEADLESS_SUITES = tuple(
    "p.studio.app.runtime." + name for name in (
        "MemcardInstalledRuntimeTest",
        "AssetCapacityInstalledRuntimeTest",
        "AssetManagedBuildInstalledRuntimeTest",
        "SceneAbiQualificationTest",
    )
) + (
                      "p.studio.app.assets.GlyphBanksRuntimeTest",
                      "p.studio.app.assets.TilemapLoadingRuntimeTest",
                  )
PLAY_SUITES = (
    "p.integration.PlaySpec",
    "p.integration.ScenePlaySpec",
    "p.integration.PlayScenariosSpec",
    "p.studio.app.runtime.studio.PlayProcessSpec",
)
TARGETS = (
    "build",
    "build-runtime",
    "build-studio",
    "qualify-runtime",
    "verify",
    "unit-tests-runtime",
    "unit-tests-studio",
    "unit-tests",
    "integration-tests",
    "integration-tests-project",
    "desktop-tests",
    "tests",
    "coverage",
)


class Failure(RuntimeError):
    pass


def digest(path):
    hasher = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(block)
    return hasher.hexdigest()


def load_environment(root, inherited):
    """Literal dotenv data, never sourced/evaluated by a shell. Inherited values win."""
    file = Path(inherited.get("PROMETEU_ENV_FILE", ".env"))
    if not file.is_absolute():
        file = root / file
    values = {}
    if file.exists():
        for number, line in enumerate(file.read_text(encoding="utf-8").splitlines(), 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("export "):
                line = line[7:].lstrip()
            key, separator, value = line.partition("=")
            key, value = key.strip(), value.strip()
            if not separator or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key):
                raise Failure(f"Invalid environment assignment at {file}:{number}")
            if key in ("HOME", "CODEX_HOME"):
                raise Failure(
                    f"{key} must remain inherited; configure test-specific paths "
                    f"instead",
                )
            if value.startswith(("'", '"')):
                if len(value) < 2 or value[-1] != value[0]:
                    raise Failure(f"Unclosed quoted value at {file}:{number}")
                value = value[1:-1]
            values[key] = value
    elif "PROMETEU_ENV_FILE" in inherited:
        raise Failure(f"Configured environment file does not exist: {file}")
    values.update(inherited)
    return values


def java_version(output):
    # java may echo JAVA_TOOL_OPTIONS before its version; retain only the version
    # line, and never mistake a user-supplied option for the actual JDK version.
    match = re.search(
        r'^(?:openjdk|java) version "25(?:\.[^"\n]*|)"[^\n]*',
        output,
        re.M,
    )
    if match is None:
        raise Failure("Studio requires Java 25; set JAVA_HOME to a JDK 25 installation")
    return match.group(0)


class Configuration:
    def __init__(self, root=ROOT, inherited=None):
        self.root = Path(root).resolve()
        self.env = load_environment(
            self.root,
            dict(os.environ if inherited is None else inherited),
        )
        self.runtime = self.path("PROMETEU_RUNTIME_DIR", "../runtime")
        self.studio = self.path("PROMETEU_STUDIO_DIR", "../studio")
        self.reports = self.path("PROMETEU_REPORTS_DIR", "build/runs")
        try:
            self.timeout = int(self.env.get("PROMETEU_COMMAND_TIMEOUT", "1800"))
            if self.timeout <= 0:
                raise ValueError()
        except ValueError:
            raise Failure(
                "PROMETEU_COMMAND_TIMEOUT must be a positive number of seconds",
            )
        self.target = self.env.get("PROMETEU_RUNTIME_TARGET", "")
        self.dry = self.env.get("PROMETEU_DRY_RUN", "0") == "1"
        if self.env.get("JAVA_HOME"):
            java = Path(self.env["JAVA_HOME"]) / "bin"
            self.env["PATH"] = str(java) + os.pathsep + self.env.get("PATH", "")

    def path(self, key, default):
        path = Path(self.env.get(key, default))
        return (path if path.is_absolute() else self.root / path).resolve()


def junit_summary(directory, required=(), allowed_skipped=()):
    files = list(Path(directory).rglob("TEST-*.xml"))
    if not files:
        raise Failure(f"No current JUnit reports produced in {directory}")
    total = dict(tests=0, failures=0, errors=0, skipped=0)
    suites = set()
    executed = set()
    unexpected_skips = 0
    for file in files:
        suite = ET.parse(file).getroot()
        suites.add(suite.attrib["name"])
        if suite.attrib["name"] not in allowed_skipped:
            unexpected_skips += int(suite.attrib.get("skipped", "0"))
        if int(suite.attrib.get("tests", "0")) > 0:
            executed.add(suite.attrib["name"])
        for key in total:
            total[key] += int(suite.attrib.get(key, "0"))
    missing = set(required) - executed
    if missing or total["tests"] == 0 or any(
            total[k] for k in ("failures", "errors")
    ) or unexpected_skips:
        raise Failure(f"JUnit gate failed: {total}; missing suites: {sorted(missing)}")
    return dict(total, suites=sorted(suites))


def rust_summary(log):
    text = Path(log).read_text(errors="replace")
    rows = re.findall(
        r"test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;",
        text,
    )
    if not rows or sum(int(row[0]) for row in rows) == 0 or any(
            int(row[1]) for row in rows
    ):
        raise Failure(f"Missing or unsuccessful Rust test summaries: {log}")
    return {
        "passed": sum(int(p) for p, _, _ in rows),
        "ignored": sum(int(i) for _, _, i in rows),
    }


def extract_runtime(archive, output):
    """Extract a fresh installation; reject escaping entries and archived symlinks."""
    output.mkdir(parents=True)
    with zipfile.ZipFile(archive) as zipped:
        for entry in zipped.infolist():
            dest = (output / entry.filename).resolve()
            if not dest.is_relative_to(output.resolve()) or (
                    entry.external_attr >> 16) & 0o170000 == 0o120000:
                raise Failure("Unsafe runtime archive entry")
            zipped.extract(entry, output)
            if dest.is_file():
                dest.chmod((entry.external_attr >> 16) & 0o777 or 0o644)
    candidates = [p.parent for p in output.rglob("prometeu") if p.is_file()]
    if len(candidates) != 1:
        raise Failure("Distribution must contain one umbrella installation")
    installation = candidates[0]
    for name in BINARIES:
        if not os.access(installation / name, os.X_OK):
            raise Failure(f"Distribution lacks executable {name}")
    return installation


def tree_identity(directory):
    files = {str(p.relative_to(directory)): digest(p) for p in
        sorted(directory.rglob("*")) if p.is_file()}
    return {
        "sha256": hashlib.sha256(
            json.dumps(files, sort_keys=True).encode(),
        ).hexdigest(),
        "files": files,
    }


def require_runtime_executables(directory):
    for name in BINARIES:
        path = directory / name
        if path.is_symlink() or not path.is_file() or not os.access(path, os.X_OK):
            raise Failure(f"Runtime installation lacks executable {name}: {directory}")


def validate_distribution(directory, target):
    for package in RUNTIME_PACKAGES:
        archive = directory / f"{package}-{target}.zip"
        checksum = directory / (archive.name + ".sha256")
        if not archive.is_file() or not checksum.is_file():
            raise Failure(f"Missing distribution archive or checksum: {archive}")
        fields = checksum.read_text().split()
        if len(fields) != 2 or fields[0] != digest(archive) or fields[1].lstrip(
                "*",
        ) != archive.name:
            raise Failure(f"Invalid distribution checksum: {checksum}")


def validate_scene_evidence(evidence, capacity, identities):
    record = json.loads(evidence.read_text())
    if (record.get("executables") != identities or record.get(
            "abi",
    ) != "scene-arena-v1-generated-link"
            or record.get("capacityEvidenceSha256") != digest(capacity)):
        raise Failure("ScenePlay qualification does not identify this runtime")
    base = evidence.with_suffix("")
    for suffix, key in (
            (".pbx", "programSha256"), (".xml", "junitSha256"),
            ("-manifest.json", "manifestSha256"),
    ):
        if digest(Path(str(base) + suffix)) != record[key]:
            raise Failure(f"ScenePlay qualification artifact has changed: {suffix}")
    return record


class Runner:
    def __init__(self, config, target):
        self.c, self.target = config, target
        self.lock = threading.RLock()
        self.cancelled = threading.Event()
        self.processes = set()
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        self.run = config.reports / (stamp + "-" + uuid.uuid4().hex[:8])
        self.run.mkdir(parents=True)
        self.manifest = {
            "schemaVersion": 1,
            "target": target,
            "status": "RUNNING",
            "dryRun": config.dry,
            "runtimeSource": str(config.runtime),
            "studioSource": str(config.studio),
            "steps": [],
            "artifacts": {},
        }
        self.runtime_install = self.run / "artifacts/runtime/installation"
        self.studio_install = self.run / "artifacts/studio"
        self.save()

    def save(self):
        with self.lock:
            path = self.run / "manifest.json"
            staged = path.with_suffix(".pending")
            staged.write_text(
                json.dumps(self.manifest, indent=2) + "\n",
                encoding="utf-8",
            )
            staged.replace(path)

    def cancel(self):
        with self.lock:
            self.cancelled.set()
            processes = tuple(self.processes)
            self.processes.clear()
            for process in processes:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass

    def java_options(self, headless):
        return (self.c.env.get(
            "JAVA_TOOL_OPTIONS",
            "",
        ) + f" -Djava.awt.headless={str(headless).lower()}").strip()

    def step(self, name, argv, cwd, extra=None):
        log = self.run / (name + ".log")
        record = {
            "name": name,
            "argv": [str(a) for a in argv],
            "cwd": str(cwd),
            "log": str(log),
            "status": "RUNNING",
        }
        with self.lock:
            if self.cancelled.is_set():
                raise Failure("Verification cancelled")
            self.manifest["steps"].append(record)
            self.save()
        print(f"[{name}] {' '.join(record['argv'])}", flush=True)
        if self.c.dry:
            with self.lock:
                record["status"] = "PLANNED"
                self.save()
            return record
        started = time.monotonic()
        process = None
        try:
            with log.open("wb") as stream:
                with self.lock:
                    if self.cancelled.is_set():
                        raise Failure("Verification cancelled")
                    process = subprocess.Popen(
                        record["argv"], cwd=cwd, env=dict(self.c.env, **(extra or {})),
                        stdout=stream, stderr=subprocess.STDOUT, start_new_session=True,
                    )
                    self.processes.add(process)
                exit_code = process.wait(timeout=self.c.timeout)
            with self.lock:
                record["exitCode"] = exit_code
                if exit_code != 0:
                    raise Failure(f"{name} exited {exit_code}; see {log}")
                record["status"] = "PASSED"
        except BaseException as error:
            with self.lock:
                record["status"] = "FAILED"
                record["error"] = "timeout" if isinstance(
                    error,
                    subprocess.TimeoutExpired,
                ) else str(error)
            raise
        finally:
            # Only this command's owned process group; never kill by executable name.
            if process is not None:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                    try:
                        process.wait(timeout=3)
                    except subprocess.TimeoutExpired:
                        pass
                    try:
                        os.killpg(process.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                except ProcessLookupError:
                    pass
                process.wait()
            with self.lock:
                self.processes.discard(process)
                record["seconds"] = round(time.monotonic() - started, 3)
                self.save()
        return record

    def doctor(self):
        if self.target in ("unit-tests-runtime", "unit-tests-studio", "unit-tests"):
            runtime = self.target != "unit-tests-studio"
            studio = self.target in ("unit-tests-studio", "unit-tests")
            for path in ([self.c.runtime / "Cargo.toml"] if runtime else []) + (
                    [self.c.studio / "gradlew"] if studio else []):
                if not path.is_file():
                    raise Failure(f"Producer checkout missing: {path}")
            for tool in (("cargo", "rustc") if runtime else ()) + (
                    ("java",) if studio else ()):
                if not shutil.which(tool, path=self.c.env.get("PATH")):
                    raise Failure(f"Missing required tool: {tool}")
            if studio:
                self.manifest["javaVersion"] = java_version(
                    subprocess.check_output(
                        ["java", "-version"],
                        env=self.c.env,
                        stderr=subprocess.STDOUT,
                        text=True,
                        timeout=15,
                    ),
                )
            return
        paths = [self.c.runtime / "Cargo.toml", self.c.studio / "gradlew"]
        if self.target in ("build", "build-runtime", "build-studio", "qualify-runtime"):
            paths.extend((
                self.c.runtime / "scripts/gen-version.sh",
                self.c.root / "dist-workspace.toml",
            ))
        for path in paths:
            if not path.is_file():
                raise Failure(f"Producer checkout missing: {path}")
        if os.name != "posix":
            raise Failure(
                "This first runner supports POSIX hosts (producer build scripts "
                "require bash)",
            )
        for tool in (("bash", "make", "cargo", "rustc", "java") if self.target in (
                "verify",
                "integration-tests",
                "integration-tests-project",
                "desktop-tests",
                "tests",
                "coverage",
        ) else (
                "bash",
                "make",
                "cargo",
                "rustc",
                "dist",
                "java",
        )):
            if not shutil.which(tool, path=self.c.env.get("PATH")):
                raise Failure(f"Missing required tool: {tool}")

        def probe(argv):
            return subprocess.check_output(
                argv,
                env=self.c.env,
                stderr=subprocess.STDOUT,
                text=True,
                timeout=15,
            )

        java = probe(["java", "-version"])
        version = java_version(java)
        host = re.search(r"^host: (\S+)", probe(["rustc", "-vV"]), re.M).group(1)
        if self.c.target and self.c.target != host:
            raise Failure("Integration must execute on the local Rust host target")
        self.c.target = host
        self.manifest["hostTarget"] = host
        self.manifest["javaVersion"] = version
        self.save()

    def snapshot_source(self, directory):
        def git(*args):
            return subprocess.check_output(
                ["git", "-C", str(directory), *args],
                stderr=subprocess.STDOUT,
            )

        return {
            "head": git("rev-parse", "HEAD").decode().strip(),
            "dirty": bool(git("status", "--porcelain")),
            "diffSha256": hashlib.sha256(git("diff", "HEAD", "--binary")).hexdigest(),
            "untracked": {name: digest(directory / name) for name in
                git("ls-files", "--others", "--exclude-standard").decode().splitlines()
                if (directory / name).is_file()},
        }

    def runtime_cache(self, kind):
        source_key = (
            hashlib.sha256(os.fsencode(str(self.c.runtime.resolve()))).hexdigest()
        )
        target_key = hashlib.sha256(self.c.target.encode()).hexdigest()
        cache_root = self.c.root / "build/cache" / kind
        target_dir = cache_root / source_key / target_key
        if not self.c.dry:
            for directory in (
                    self.c.root / "build",
                    self.c.root / "build/cache",
                    cache_root,
                    target_dir.parent,
                    target_dir,
            ):
                if directory.is_symlink():
                    raise Failure(
                        f"Refusing symlinked runtime cache directory: {directory}",
                    )
                directory.mkdir(mode=0o700, exist_ok=True)
                if directory != self.c.root / "build":
                    directory.chmod(0o700)
        return target_dir

    def runtime_build_target(self):
        # Resolve relative Cargo overrides from the runtime checkout consistently,
        # including for subprocesses whose working directory is elsewhere.
        target = Path(self.c.env.get("CARGO_TARGET_DIR") or "target")
        target = target if target.is_absolute() else self.c.runtime / target
        if target.is_symlink():
            raise Failure(f"Refusing symlinked runtime target directory: {target}")
        target = target.resolve()
        return target

    def build_runtime(self):
        workspace = self.run / "runtime-distribution"
        workspace.mkdir()
        config = (self.c.root / "dist-workspace.toml").read_text()
        (workspace / "dist-workspace.toml").write_text(
            config.replace('"cargo:."', json.dumps("cargo:" + str(self.c.runtime))),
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
            [
                "dist",
                "build",
                "--artifacts=local",
                "--target",
                self.c.target,
                "--allow-dirty",
            ],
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
            for source in (self.c.runtime / "devtools/headless-protocol").glob(
                    "*.json",
            ):
                shutil.copyfile(source, headless / source.name)
            for protocol in ("debugger-protocol", "headless-protocol"):
                shutil.copyfile(
                    self.c.runtime / "VERSION.txt",
                    sdk / "devtools" / protocol / "VERSION.txt",
                )
            self.runtime_install = extract_runtime(
                archive,
                self.run / "artifacts/runtime/installation",
            )
            self.manifest["artifacts"]["runtime"] = {
                "archive": str(archive), "archiveSha256": digest(archive),
                "distribution": str(distrib),
                "distributionFiles": tree_identity(distrib), "sdk": str(sdk),
                "sdkFiles": tree_identity(sdk),
                "version": (self.c.runtime / "VERSION.txt").read_text().strip(),
                "installation": str(self.runtime_install),
                "executables": {name: digest(self.runtime_install / name) for name
                    in BINARIES},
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
            if not (source / "runtime/bin/java").is_file() or not (
                    source / "lib").is_dir():
                raise Failure(
                    "Studio installation lacks bundled Java or application libraries",
                )
            shutil.copytree(source, self.studio_install)
            self.manifest["artifacts"]["studio"] = dict(
                tree_identity(self.studio_install),
                installation=str(self.studio_install),
            )
            self.save()

    def prepare_development(self):
        self.step(
            "prepare-development",
            [sys.executable, self.c.root / "scripts/dev.py", "dev"],
            self.c.root,
            {"PROMETEU_ORCHESTRATOR_LOCKED": "1"},
        )
        if not self.c.dry:
            self.runtime_install = self.runtime_build_target() / "release"
            self.studio_install = self.c.studio / "prometeu-app/build/dev-classpath"
            self.manifest["artifacts"]["runtime"] = {
                "installation": str(self.runtime_install),
            }
            self.manifest["artifacts"]["studio"] = {
                "installation": str(self.studio_install),
            }
            self.save()

    def qualify(self):
        version_env = {
            "ORG_GRADLE_PROJECT_prometeuDevVersion": "false" if self.target ==
                                                                "qualify-runtime"
            else "true",
        }
        self.step(
            "qualify-runtime", [
                sys.executable,
                self.c.root / "scripts/qualify.py",
                "--studio",
                self.c.studio,
                "--runtime",
                self.runtime_install,
                "--resources",
                self.run / "qualification-resources",
            ], self.c.root,
            dict(version_env, JAVA_TOOL_OPTIONS=self.java_options(True)),
        )
        if not self.c.dry:
            # Retain provider-produced qualification evidence alongside the
            # invocation log.
            source = (
                self.run / "qualification-resources/asset-capacity/evidence/native"
                           "-capacity-boundaries.json"
            )
            evidence = json.loads(source.read_text())
            identities = (self.manifest["artifacts"]["runtime"][
                              "executables"
                          ] if self.target == "qualify-runtime"
                          else {name: digest(self.runtime_install / name) for name in
                BINARIES})
            if evidence["executables"] != identities:
                raise Failure(
                    "Qualification evidence does not identify this runtime build",
                )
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
            ], self.c.root,
            dict(version_env, JAVA_TOOL_OPTIONS=self.java_options(True)),
        )
        if not self.c.dry:
            resources = self.run / "qualification-resources"
            evidence = resources / "asset-capacity/evidence/scene-arena.json"
            capacity = (
                resources / "asset-capacity/evidence/native-capacity-boundaries.json"
            )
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
                    raise Failure(
                        f"ScenePlay qualification artifact has changed: {name}",
                    )
                shutil.copyfile(source, evidence_dir / name)
            self.manifest["artifacts"]["sceneQualification"] = (
                dict(tree_identity(evidence_dir), path=str(evidence_dir))
                if self.target == "qualify-runtime" else {"path": str(evidence_dir)}
            )
        self.step(
            "prepare-play-classpath", [
                self.c.studio / "gradlew", ":prometeu-app:prepareDevClasspath",
                "--no-daemon", "--console=plain",
            ], self.c.studio, version_env,
        )
        project = self.c.studio.parent / "integration-tests"
        self.step(
            "admit-sceneplay", [
                self.c.studio / "gradlew",
                "-p",
                project,
                "test",
                "--tests",
                "p.integration.PlayScenariosSpec.generated scene uses only an "
                "explicitly paired native target",
                f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ], project,
            dict(
                version_env,
                JAVA_TOOL_OPTIONS=self.java_options(True),
                PROMETEU_TEST_NATIVE_SCENE_REQUIRED="1",
            ),
        )
        if not self.c.dry:
            junit_summary(
                project / "build/test-results/test",
                ["p.integration.PlayScenariosSpec"],
            )
        if not self.c.dry:
            self.save()

    def promote_runtime(self):
        """Publish a qualified, immutable candidate without changing user
        configuration."""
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
            if not re.fullmatch(r"[0-9a-f]{64}", target) or not (
                    installations / target).is_dir() or (
                    installations / target).is_symlink():
                raise Failure(
                    f"Refusing to replace unmanaged installation pointer: {current}",
                )
        elif current.exists():
            raise Failure(
                f"Refusing to replace non-symlink installation pointer: {current}",
            )
        if destination.exists() or destination.is_symlink():
            if destination.is_symlink() or not destination.is_dir() or tree_identity(
                    destination,
            ) != identity:
                raise Failure(
                    f"Existing installation does not match candidate: {destination}",
                )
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
        print(
            f"Qualified runtime: {destination}\nCurrent runtime: {current}",
            flush=True,
        )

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
            name, args, self.c.studio, {
                "JAVA_TOOL_OPTIONS": self.java_options(headless),
                "PROMETEU_STAGE_REPORTS": str(reports),
                "PROMETEU_STUDIO_INSTALL": str(self.studio_install),
                "PROMETEU_NATIVE_CARTRIDGE": str(
                    self.c.runtime / "test-cartridges/dummy-boy",
                ),
                "PROMETEU_PROTOCOL_FIXTURES": str(
                    self.c.runtime / "devtools/studio-protocol/fixtures",
                ),
                "PROMETEU_TEST_TASKS": ",".join(
                    task.rsplit(":", 1)[-1] for task in tasks
                ),
                "PROMETEU_TEST_HEADLESS": str(headless).lower(),
            },
        )
        if not self.c.dry:
            summary = junit_summary(reports, required)
            with self.lock:
                record["junit"] = summary
                self.save()
        return record

    def rust_tests(self, name, args, target_dir=None):
        env = {"PROMETEU_PROTOCOL_TEST_INSTALL": str(self.runtime_install)}
        env["CARGO_TARGET_DIR"] = str(target_dir or self.runtime_build_target())
        record = self.step(name, args, self.c.runtime, env)
        if not self.c.dry:
            summary = rust_summary(record["log"])
            with self.lock:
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
                self.c.runtime, {"CARGO_TARGET_DIR": str(self.runtime_build_target())},
            )
        if studio:
            reports = self.run / "studio-unit-junit"
            record = self.step(
                "studio-local-unit-tests", [
                    self.c.studio / "gradlew", "--init-script",
                    self.c.root / "scripts/studio-unit.init.gradle", "test",
                    "-x", "jacocoTestReport", "--continue", "--parallel",
                    "--max-workers=2", "--no-daemon", "--console=plain",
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
                    reports,
                    ["p.packer.services.PackerAssetDeclarationParserTest"],
                )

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
            self.c.runtime, {"CARGO_TARGET_DIR": str(cache)},
        )
        if not self.c.dry:
            for directory in (cache / "debug", cache / "debug/examples"):
                if directory.is_symlink():
                    raise Failure(
                        f"Refusing symlinked PBX inspector cache directory: "
                        f"{directory}",
                    )
            executables = {}
            for name in (
                    "pbx_inspect",
                    "pbx_catalog_fixtures",
                    "pbx_registry_fixtures",
            ):
                source = cache / "debug/examples" / name
                if source.is_symlink() or not source.is_file() or not os.access(
                        source,
                        os.X_OK,
                ):
                    raise Failure(
                        f"Missing or unsafe PBX inspector executable: {source}",
                    )
                executables[name] = {"path": str(source)}
            self.manifest["artifacts"]["pbxInspector"] = {"executables": executables}
            self.save()

    def generate_pbx_catalog(self):
        examples = self.runtime_build_target() / "debug/examples"
        self.step(
            "pbx-catalog-fixtures", [
                examples / "pbx_catalog_fixtures",
                self.c.studio / "prometeu-compiler/prometeu-build-pipeline/build"
                                "/registry-conformance",
            ],
            self.c.runtime,
        )
        self.step(
            "pbx-registry-fixtures", [
                examples / "pbx_registry_fixtures",
                self.c.studio / "prometeu-compiler/prometeu-build-pipeline/build"
                                "/registry-conformance",
            ],
            self.c.runtime,
        )

    def run_pbx_conformance(self):
        self.step(
            "pbx-conformance", [
                sys.executable, self.c.root / "scripts/pbx-conformance/run.py",
                "--studio", self.c.studio, "--runtime", self.c.runtime,
            ], self.c.root,
            {"CARGO_TARGET_DIR": str(self.runtime_build_target())},
        )

    def installed_pbx_producers(self):
        knowledge = "p.studio.app.compiler.InstalledKnowledgeTest"
        project = self.c.studio.parent / "integration-tests"
        record = self.step(
            "installed-pbx-producers", [
                self.c.studio / "gradlew", "-p", project, "test",
                "--tests", knowledge, f"-PstudioRoot={self.c.studio}",
                f"-PruntimeInstall={self.runtime_install}",
                *self.compiler_test_properties(), "--no-daemon",
                "--console=plain", "--rerun-tasks",
            ], project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                [knowledge],
            )
            self.save()
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in HEADLESS_PROCESS_SUITES:
            args.extend(["--tests", suite])
        args.extend([
            f"-PstudioRoot={self.c.studio}", f"-PruntimeInstall={self.runtime_install}",
            "--no-daemon", "--console=plain", "--rerun-tasks",
        ])
        record = self.step(
            "installed-headless-producers", args, project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            summary = junit_summary(
                project / "build/test-results/test",
                HEADLESS_PROCESS_SUITES,
            )
            with self.lock:
                record["junit"] = summary
                self.save()

    def clear_pbx_fixtures(self):
        if self.c.dry:
            return
        path = (
            self.c.studio / "prometeu-compiler/prometeu-build-pipeline/build/registry"
                            "-conformance"
        )
        if path.is_symlink():
            raise Failure(f"Refusing symlinked PBX fixture directory: {path}")
        if path.exists():
            shutil.rmtree(path)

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
            dirs[:] = [name for name in dirs if
                name != "build" and not (parent / name).is_symlink()]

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
                        build, *[build.joinpath(*Path(relative).parts[:i]) for i in
                        range(1, len(Path(relative).parts) + 1)],
                ):
                    if item.is_symlink():
                        raise Failure(
                            f"Refusing symlinked Studio evidence path: {item}",
                        )
                if path.is_dir():
                    shutil.rmtree(path)
                elif path.exists():
                    path.unlink()

    def studio_unit_gate(self, instrumented=True):
        init = [] if instrumented else [
            "--init-script",
            self.c.root / "scripts/studio-no-coverage.init.gradle",
        ]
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
            reports = [report for build in self.studio_build_directories()
                for report in (build / "test-results/test").glob("TEST-*.xml")]
            suites = [ET.parse(p).getroot() for p in reports]
            if not suites or any(
                    int(s.attrib.get(k, "0")) for s in suites for k in
                            ("failures", "errors", "skipped")
            ):
                raise Failure(
                    "Studio unit gate produced missing, failed or skipped JUnit "
                    "evidence",
                )
            required = (
                self.c.studio /
                "prometeu-packer/prometeu-packer-v1/build/test-results/test/TEST-p"
                ".packer.services.PackerAssetDeclarationParserTest.xml"
            )
            if not required.is_file():
                raise Failure("Studio unit gate lacks the mandatory packer unit report")
            for report in reports:
                dest = (
                    self.run / "studio-unit-junit" / report.relative_to(self.c.studio)
                )
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(report, dest)
            if instrumented and not any(
                    (build / "jacoco/test.exec").is_file() for build in
                            self.studio_build_directories()
            ):
                raise Failure("Studio unit gate lacks JaCoCo execution data")
            with self.lock:
                self.manifest["unitGate"] = {
                    "tests": sum(int(s.attrib["tests"]) for s in suites),
                }
                self.save()

    def coverage_gates(self):
        self.runtime_coverage_gate()
        self.studio_coverage_gate()

    def runtime_coverage_gate(self):
        # Keep llvm-cov's instrumented build separate from normal Cargo builds.
        target = self.runtime_build_target() / "coverage-build"
        self.step(
            "runtime-coverage-gate", ["make", "ci-domain-coverage"], self.c.runtime,
            {"CARGO_TARGET_DIR": str(target)},
        )
        if not self.c.dry:
            coverage = self.c.runtime / "target/llvm-cov"
            shutil.copytree(coverage, self.run / "runtime-coverage")
            self.step(
                "runtime-domain-audit", [
                    sys.executable,
                    self.c.runtime / "scripts/audit-coverage-domains.py",
                    "--report",
                    self.run / "runtime-coverage/report.json",
                    "--json",
                ],
                self.c.runtime,
            )
            shutil.copyfile(
                self.run / "runtime-domain-audit.log",
                self.run / "runtime-domain-audit.json",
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
            xml = (
                self.c.studio /
                "build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml"
            )
            counters = {c.attrib["type"]: c.attrib for c in
                ET.parse(xml).getroot().findall("counter")}
            coverage = {}
            for metric, floor in dict(
                    CLASS=50,
                    METHOD=50,
                    LINE=50,
                    INSTRUCTION=50,
                    BRANCH=40,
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

    def irbackend_contract(self):
        project = self.c.studio / "prometeu-compiler/prometeu-irbackend-protobuf"
        self.step(
            "irbackend-java-fixture",
            [
                self.c.studio / "gradlew",
                "-p", self.c.studio,
                ":prometeu-compiler:prometeu-irbackend-protobuf:exportInteropFixture",
                "--no-daemon", "--no-parallel", "--console=plain",
            ],
            self.c.studio,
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
            "irbackend-rust-interop", [
                "cargo", "test", "--locked", "--manifest-path",
                self.c.studio.parent / "integration-tests/irbackend/Cargo.toml",
                "--test", "interop", "--", "--include-ignored",
            ], self.c.runtime,
            {
                "CARGO_TARGET_DIR": str(self.runtime_build_target()),
                "IRBACKEND_JAVA_FIXTURE": str(fixture),
            },
        )
        if not self.c.dry:
            summary = rust_summary(record["log"])
            with self.lock:
                record["rust"] = summary
                self.save()

    def integration_gate(self, studio_done=None):
        integration_target = self.runtime_build_target()
        if studio_done is None:
            self.step(
                "native-packer-contract",
                ["cargo", "test", "-p", "prometeu-packer", "--tests"],
                self.c.runtime,
                {"CARGO_TARGET_DIR": str(integration_target)},
            )
        self.rust_tests(
            "runtime-integration",
            ["make", "test-integration"],
            integration_target,
        )
        if studio_done is not None:
            studio_done.wait()
        if self.cancelled.is_set():
            raise Failure("Verification cancelled")
        self.step(
            "prepare-integration-classpath", [
                self.c.studio / "gradlew", ":prometeu-app:prepareDevClasspath",
                "-PprometeuDevVersion=true", "--no-daemon", "--console=plain",
            ],
            self.c.studio,
        )
        project = self.c.studio.parent / "integration-tests"
        rom_suites = ["p.studio.app.compiler." + name for name in
            (
                "TypedRomAssetTest",
                "ExecutionSourceBuildTest",
                "TargetBuildIntegrationTest",
            )]
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in rom_suites:
            args.extend(["--tests", suite])
        args.extend([
            f"-PstudioRoot={self.c.studio}", f"-PruntimeInstall={self.runtime_install}",
            f"-PromConformanceDirectory={self.run / 'typed-rom-fixtures/cartridges'}",
            *self.compiler_test_properties(),
            "--no-daemon", "--console=plain", "--rerun-tasks",
        ])
        record = self.step(
            "typed-rom-fixtures",
            args,
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                rom_suites,
            )
            self.save()
        self.step(
            "typed-rom-firmware", [
                sys.executable, self.c.root / "scripts/pbx-conformance/run.py",
                "--studio", self.c.studio, "--runtime", self.c.runtime, "--rom-only",
                "--fixtures", self.run / "typed-rom-fixtures/cartridges",
            ], self.c.root,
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
            "p.studio.compiler.workspaces"
            ".AssetSurfaceContextLoaderTestNativeIntegration",
            "p.studio.compiler.backend.registry.PbxRegistryConformanceTest",
            "p.studio.compiler.backend.irvm.RuntimeCatalogPipelineTest",
            "p.studio.compiler.integration.SyntheticFrontendPipelineTest",
            "p.studio.compiler.integration"
            ".PongProjectPipelineIntegrationTestNativeIntegration",
            "p.studio.test.RustDiagnosticIntegrationTest",
            "p.studio.compiler.backend.irvm"
            ".RuntimeCatalogPipelineTestNativeIntegration",
            "p.studio.compiler.backend.registry.ArrayCopyPipelineTest",
            "p.studio.compiler.backend.registry"
            ".IdentityHashingPipelineTestNativeIntegration",
            "p.studio.compiler.backend.registry.StoragePublicationPipelineTest",
            "p.studio.compiler.backend.registry.TypedCommonPipelineTest",
        ]
        compiler_suites.extend(studio_integration_suites)
        compiler_suites.extend(
            "p.studio.compiler.backend.irvm." + name for name in (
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
        args = [
            self.c.studio / "gradlew",
            "-p",
            project,
            "test",
            "-PexcludeDesktop=true",
        ]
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
        args.extend([
            f"-PstudioRoot={self.c.studio}",
            f"-PruntimeInstall={self.runtime_install}",
            f"-PprotocolFixtures="
            f"{self.c.runtime / 'devtools/studio-protocol/fixtures'}",
            *self.compiler_test_properties(),
            "--no-daemon",
            "--console=plain",
            "--rerun-tasks",
        ])
        record = self.step(
            "cross-component-compiler-fixtures", args, project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test", compiler_suites,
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
        args.extend([
            f"-PstudioRoot={self.c.studio}", f"-PruntimeInstall={self.runtime_install}",
            "--no-daemon", "--console=plain", "--rerun-tasks",
        ])
        record = self.step(
            "studio-headless",
            args,
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                HEADLESS_SUITES,
            )
            self.save()
        args = [self.c.studio / "gradlew", "-p", project, "test"]
        for suite in PLAY_SUITES:
            args.extend(["--tests", suite])
        args.extend([
            f"-PstudioRoot={self.c.studio}", f"-PruntimeInstall={self.runtime_install}",
            "--no-daemon", "--console=plain", "--rerun-tasks",
        ])
        record = self.step(
            "play-headless",
            args,
            project,
            {"JAVA_TOOL_OPTIONS": self.java_options(True)},
        )
        if not self.c.dry:
            record["junit"] = junit_summary(
                project / "build/test-results/test",
                PLAY_SUITES,
            )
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
            ], integration_target,
        )
        self.rust_tests(
            "runtime-debugger-sockets",
            ["make", "test-debugger-socket"],
            integration_target,
        )

    def verify_parallel(self):
        self.clear_studio_unit_evidence()
        studio_done = threading.Event()
        failures = []

        def run_front(front, is_studio=False):
            try:
                front()
            except BaseException as error:
                with self.lock:
                    if not failures:
                        failures.append(error)
                    self.cancel()
                raise
            finally:
                if is_studio:
                    studio_done.set()

        executor = concurrent.futures.ThreadPoolExecutor(max_workers=3)
        futures = [
            executor.submit(run_front, self.runtime_unit_gate),
            executor.submit(run_front, self.studio_unit_gate, True),
            executor.submit(run_front, lambda: self.integration_gate(studio_done)),
        ]
        try:
            for future in concurrent.futures.as_completed(futures):
                future.result()
        except Exception:
            self.cancel()
        except BaseException:
            self.cancel()
            raise
        finally:
            executor.shutdown(wait=True, cancel_futures=True)
        if failures:
            raise failures[0]

    def execute(self):
        try:
            if self.target == "verify":
                self.c.env["ORG_GRADLE_PROJECT_prometeuDevVersion"] = "true"
            self.doctor()
            if self.target in ("unit-tests-runtime", "unit-tests-studio", "unit-tests"):
                names = ("runtime",) if self.target == "unit-tests-runtime" else (
                    ("studio",) if self.target == "unit-tests-studio" else (
                        "runtime",
                        "studio",
                    ))
                self.local_unit_tests(
                    runtime="runtime" in names,
                    studio="studio" in names,
                )
                self.manifest["status"] = "PLANNED" if self.c.dry else "PASSED"
                return
            if self.target == "desktop-tests":
                self.c.env["ORG_GRADLE_PROJECT_prometeuDevVersion"] = "true"
                self.prepare_development()
                self.gradle_tests(
                    "studio-desktop",
                    [":prometeu-studio-ui-javafx:playComponentsDesktopTest"],
                    False,
                    ["p.studio.ui.javafx.play.PlayComponentsDesktopTest"],
                )
                project = self.c.studio.parent / "integration-tests"
                record = self.step(
                    "play-desktop", [
                        self.c.studio / "gradlew", "-p", project, "test",
                        "--tests", "p.studio.app.DesktopPlaySpec",
                        "-Pprometeu.desktop=true",
                        f"-PstudioRoot={self.c.studio}",
                        f"-PruntimeInstall={self.runtime_install}",
                        "--no-daemon", "--console=plain", "--rerun-tasks",
                    ], project,
                    {"JAVA_TOOL_OPTIONS": self.java_options(False)},
                )
                if not self.c.dry:
                    record["junit"] = junit_summary(
                        project / "build/test-results/test",
                        ["p.studio.app.DesktopPlaySpec"],
                    )
                    self.save()
                self.manifest["status"] = "PLANNED" if self.c.dry else "PASSED"
                return
            if self.target == "integration-tests-project":
                self.c.env["ORG_GRADLE_PROJECT_prometeuDevVersion"] = "true"
                self.prepare_development()
                self.build_pbx_inspector()
                project = self.c.studio.parent / "integration-tests"
                record = self.step(
                    "cross-component-tests", [
                        self.c.studio / "gradlew", "-p", project,
                        "test", f"-PstudioRoot={self.c.studio}",
                        f"-PruntimeInstall={self.runtime_install}",
                        f"-PprotocolFixtures="
                        f"{self.c.runtime / 'devtools/studio-protocol/fixtures'}",
                        *self.compiler_test_properties(),
                        "--no-daemon", "--console=plain", "--rerun-tasks",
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
                self.manifest["status"] = "PLANNED" if self.c.dry else "PASSED"
                return
            if self.target in ("integration-tests", "tests", "coverage"):
                self.c.env["ORG_GRADLE_PROJECT_prometeuDevVersion"] = "true"
                if self.target == "tests":
                    self.local_unit_tests()
                self.prepare_development()
                self.build_pbx_inspector()
                if self.target == "coverage":
                    self.clear_studio_unit_evidence()
                    self.studio_unit_gate()
                    self.coverage_gates()
                else:
                    self.qualify()
                    self.integration_gate()
                self.manifest["status"] = "PLANNED" if self.c.dry else "PASSED"
                return
            if self.target != "verify":
                self.manifest["sourcesBefore"] = {name: self.snapshot_source(path) for
                    name, path in
                    (("runtime", self.c.runtime), ("studio", self.c.studio))}
                self.manifest["toolingSource"] = self.snapshot_source(self.c.root)
            if self.target == "verify":
                self.tooling_checks()
                self.prepare_development()
                self.qualify()
                self.build_pbx_inspector()
                self.verify_parallel()
                self.coverage_gates()
            else:
                if self.target in ("build", "build-runtime", "qualify-runtime"):
                    self.build_runtime()
                if self.target == "qualify-runtime":
                    self.qualify()
                    if not self.c.dry:
                        self.promote_runtime()
                if self.target in ("build", "build-studio"):
                    self.build_studio()
            if not self.c.dry and self.target != "verify":
                if "runtime" in self.manifest["artifacts"]:
                    expected = self.manifest["artifacts"]["runtime"]["executables"]
                    if {name: digest(self.runtime_install / name) for name in
                        BINARIES} != expected:
                        raise Failure("Runtime installation changed during integration")
                    files = self.manifest["artifacts"]["runtime"].get("files")
                    if files is not None and tree_identity(
                            self.runtime_install,
                    ) != files:
                        raise Failure(
                            "Runtime development files changed during integration",
                        )
                if "studio" in self.manifest["artifacts"] and tree_identity(
                        self.studio_install,
                )["sha256"] != \
                        self.manifest["artifacts"]["studio"]["sha256"]:
                    raise Failure("Studio installation changed during integration")
            if self.target == "verify" and not self.c.dry:
                try:
                    quality_report.generate(
                        self.run, self.c.studio, self.manifest
                    )
                except Exception as error:
                    raise Failure(
                        f"Quality report generation failed: {error}"
                    ) from error

                self.manifest["qualityReport"] = str(
                    self.run / "index.html"
                )
            self.manifest["status"] = "PLANNED" if self.c.dry else "PASSED"
        except BaseException as error:
            self.manifest["status"] = "FAILED"
            self.manifest["error"] = str(error) or type(error).__name__
            raise
        finally:
            if "sourcesBefore" in self.manifest:
                try:
                    paths = {"runtime": self.c.runtime, "studio": self.c.studio}
                    self.manifest["sourcesAfter"] = {
                        name: self.snapshot_source(paths[name]) for name in
                        self.manifest["sourcesBefore"]}
                except (OSError, subprocess.SubprocessError) as error:
                    self.manifest["sourceSnapshotError"] = str(error)
            self.save()
            print(f"Report: {self.run / 'manifest.json'}", flush=True)
            if self.manifest.get("qualityReport"):
                print(f"Quality report: {self.manifest['qualityReport']}", flush=True)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=TARGETS)
    args = parser.parse_args()
    try:
        config = Configuration()
        # Serialize this checkout's orchestrators even with different report
        # destinations.
        lock = ROOT / "build/orchestrator.lock"
        lock.parent.mkdir(exist_ok=True)
        with lock.open("w") as stream:
            try:
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise Failure("Another tooling command owns these producer checkouts")
            Runner(config, args.target).execute()
        return 0
    except KeyboardInterrupt:
        print("Interrupted; owned command group terminated", file=sys.stderr)
        return 130
    except (Failure, OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"Integration failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
