"""Tooling operations for base."""

from runner_shared import *


class RunnerBase:
    def __init__(self, config, target, run_dir=None):
        self.c, self.target = config, target
        self.processes = set()
        session = run_dir
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        self.run = (
            Path(session) if session else config.reports / (stamp + "-" + uuid.uuid4().hex[:8])
        )
        manifest_path = self.run / "manifest.json"
        if manifest_path.exists():
            self.manifest = json.loads(manifest_path.read_text())
            self.target = self.manifest["target"]
            self.c.target = self.manifest.get("hostTarget", self.c.target)
        else:
            self.run.mkdir(parents=True, exist_ok=True)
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
        artifacts = self.manifest["artifacts"]
        self.runtime_install = Path(
            artifacts.get("runtime", {}).get(
                "installation", self.run / "artifacts/runtime/installation"
            )
        )
        self.studio_install = Path(
            artifacts.get("studio", {}).get("installation", self.run / "artifacts/studio")
        )
        self.save()

    def save(self):
        path = self.run / "manifest.json"
        staged = path.with_suffix(".pending")
        staged.write_text(json.dumps(self.manifest, indent=2) + "\n", encoding="utf-8")
        staged.replace(path)

    def cancel(self):
        processes = tuple(self.processes)
        self.processes.clear()
        for process in processes:
            try:
                os.killpg(process.pid, signal.SIGTERM)
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass

    def java_options(self, headless):
        return (
            self.c.env.get("JAVA_TOOL_OPTIONS", "")
            + f" -Djava.awt.headless={str(headless).lower()}"
        ).strip()

    def step(self, name, argv, cwd, extra=None):
        log = self.run / (name + ".log")
        record = {
            "name": name,
            "argv": [str(a) for a in argv],
            "cwd": str(cwd),
            "log": str(log),
            "status": "RUNNING",
        }
        self.manifest["steps"].append(record)
        self.save()
        print(f"[{name}] {' '.join(record['argv'])}", flush=True)
        if self.c.dry:
            record["status"] = "PLANNED"
            self.save()
            return record
        run_step(
            record,
            name,
            log,
            cwd,
            self.c.env,
            extra,
            self.c.timeout,
            self.processes,
            self.save,
        )
        return record

    def doctor(self):
        if self.target in ("unit-tests-runtime", "unit-tests-studio", "unit-tests"):
            runtime = self.target != "unit-tests-studio"
            studio = self.target in ("unit-tests-studio", "unit-tests")
            for path in ([self.c.runtime / "Cargo.toml"] if runtime else []) + (
                [self.c.studio / "gradlew"] if studio else []
            ):
                if not path.is_file():
                    raise Failure(f"Producer checkout missing: {path}")
            for tool in (("cargo", "rustc") if runtime else ()) + (("java",) if studio else ()):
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
                    )
                )
            return
        paths = [self.c.runtime / "Cargo.toml", self.c.studio / "gradlew"]
        if self.target in ("build", "build-runtime", "build-studio", "qualify-runtime"):
            paths.extend(
                (self.c.runtime / "scripts/gen-version.sh", self.c.root / "dist-workspace.toml")
            )
        for path in paths:
            if not path.is_file():
                raise Failure(f"Producer checkout missing: {path}")
        if os.name != "posix":
            raise Failure(
                "This first runner supports POSIX hosts (producer build scripts require bash)"
            )
        for tool in (
            ("bash", "make", "cargo", "rustc", "java")
            if self.target
            in (
                "verify",
                "integration-tests",
                "integration-tests-project",
                "desktop-tests",
                "tests",
                "coverage",
            )
            else ("bash", "make", "cargo", "rustc", "dist", "java")
        ):
            if not shutil.which(tool, path=self.c.env.get("PATH")):
                raise Failure(f"Missing required tool: {tool}")

        def probe(argv):
            return subprocess.check_output(
                argv, env=self.c.env, stderr=subprocess.STDOUT, text=True, timeout=15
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
                ["git", "-C", str(directory), *args], stderr=subprocess.STDOUT
            )

        return {
            "head": git("rev-parse", "HEAD").decode().strip(),
            "dirty": bool(git("status", "--porcelain")),
            "diffSha256": hashlib.sha256(git("diff", "HEAD", "--binary")).hexdigest(),
            "untracked": {
                name: digest(directory / name)
                for name in git("ls-files", "--others", "--exclude-standard").decode().splitlines()
                if (directory / name).is_file()
            },
        }

    def runtime_cache(self, kind):
        source_key = hashlib.sha256(os.fsencode(str(self.c.runtime.resolve()))).hexdigest()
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
                    raise Failure(f"Refusing symlinked runtime cache directory: {directory}")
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
