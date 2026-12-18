#!/usr/bin/env python3
"""Prepare development artifacts and optionally launch a product."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import shlex
import tempfile

root = Path(__file__).resolve().parents[2]
tooling = root / "tooling"
runtime_source = Path(os.environ.get("PROMETEU_RUNTIME_DIR", root / "runtime")).resolve()
studio_source = Path(os.environ.get("PROMETEU_STUDIO_DIR", root / "studio")).resolve()


def file_hash(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.digest()


def copy_if_changed(source, destination):
    if (
        not destination.is_file()
        or source.stat().st_size != destination.stat().st_size
        or file_hash(source) != file_hash(destination)
    ):
        with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as stream:
            temporary = Path(stream.name)
        try:
            shutil.copy2(source, temporary)
            temporary.replace(destination)
        finally:
            temporary.unlink(missing_ok=True)


def prepare_protocol_files(source, destination):
    protocol = destination / "headless-protocol"
    protocol.mkdir(exist_ok=True)
    for path in (source / "devtools/headless-protocol").glob("*.json"):
        copy_if_changed(path, protocol / path.name)
    copy_if_changed(
        source.parent / "docs/specs/runtime/11a-headless-automation-protocol.md",
        destination / "11a-headless-automation-protocol.md",
    )


def main():
    # Share the dispatcher's literal .env parser and environment precedence.
    from configuration import Configuration

    config = Configuration(tooling)
    runtime_source, studio_source = config.runtime, config.studio
    mode = sys.argv[1] if len(sys.argv) > 1 else "dev"
    if mode not in ("dev", "studio", "os"):
        raise SystemExit("expected dev, studio or os")
    base = tooling / "build" / "dev"
    target = Path(config.env.get("CARGO_TARGET_DIR") or "target")
    target = (target if target.is_absolute() else runtime_source / target).resolve()
    env = config.env.copy()
    env["CARGO_TARGET_DIR"] = str(target)
    (tooling / "build").mkdir(parents=True, exist_ok=True)
    if base.is_symlink() or target.is_symlink():
        raise RuntimeError("Refusing symlinked development paths")
    base.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [
            "cargo",
            "build",
            "--release",
            "-p",
            "prometeu-cli",
            "--bins",
            "--features",
            "studio-frame-profile,dev-version",
        ],
        cwd=runtime_source,
        env=env,
        check=True,
    )
    runtime = target / "release"
    if mode != "os":
        subprocess.run(
            [
                str(studio_source / "gradlew"),
                ":prometeu-app:prepareDevClasspath",
                "-PprometeuDevVersion=true",
                "--no-daemon",
                "--console=plain",
            ],
            cwd=studio_source,
            env=env,
            check=True,
        )
        prepare_protocol_files(runtime_source, runtime)
    if mode == "studio":
        home = base / "home"
        if home.is_symlink():
            raise RuntimeError("Refusing symlinked development home")
        home.mkdir(parents=True, exist_ok=True)
        settings = base / "runtime-settings.json"
        settings.write_text(json.dumps({"runtimePath": str(runtime)}) + "\n")
        source = Path(env["HOME"]) / ".prometeu-studio/bin/codex-acp" if env.get("HOME") else None
        adapter = home / ".prometeu-studio/bin/codex-acp"
        if source and source.is_file() and not adapter.exists() and not adapter.is_symlink():
            adapter.parent.mkdir(parents=True, exist_ok=True)
            adapter.symlink_to(source)
    print("Development runtime:", runtime, flush=True)
    if mode == "studio":
        java = str(Path(env["JAVA_HOME"]) / "bin/java") if env.get("JAVA_HOME") else "java"
        subprocess.run(
            [
                java,
                "--enable-native-access=ALL-UNNAMED",
                "-Duser.home=" + str(home),
                "-Djava.util.prefs.PreferencesFactory=p.infra.preferences.DevPreferencesFactory",
                "-Dprometeu.dev.preferences=" + str(home),
                "-Dprometeu.runtime.settings=" + str(settings),
                "-cp",
                str(studio_source / "prometeu-app/build/dev-classpath/lib/*"),
                "p.studio.app.StudioLauncher",
                *shlex.split(env.get("PROMETEU_STUDIO_ARGS", "")),
                *sys.argv[2:],
            ],
            cwd=studio_source,
            env=env,
            check=True,
        )
    elif mode == "os":
        subprocess.run(
            [
                str(runtime / "prometeu-runtime"),
                *shlex.split(env.get("PROMETEU_OS_ARGS", "")),
                *sys.argv[2:],
            ],
            cwd=tooling,
            env=env,
            check=True,
        )


if __name__ == "__main__":
    main()
