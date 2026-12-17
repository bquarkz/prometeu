#!/usr/bin/env python3
"""Clean runtime and Studio builds and remove all tooling/build data."""
import fcntl
from pathlib import Path
import shutil
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from run import Configuration


def remove_readonly(function, name, error):
    if not isinstance(error[1], PermissionError):
        raise error[1]
    path = Path(name)
    parent = path.parent
    if parent.is_symlink():
        raise RuntimeError(f"Refusing symlinked cleanup parent: {parent}")
    parent.chmod(parent.stat().st_mode | 0o700)
    if path.is_dir() and not path.is_symlink():
        path.chmod(path.stat().st_mode | 0o700)
    function(name)


def nuke(build):
    if build.is_symlink():
        raise RuntimeError("Refusing symlinked tooling build directory")
    build.mkdir(parents=True, exist_ok=True)
    lock_path = build / "orchestrator.lock"
    if lock_path.is_symlink():
        raise RuntimeError("Refusing symlinked orchestrator lock")
    with lock_path.open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError("Cannot nuke: another tooling command is running")
        config = Configuration(build.parent)
        print("Cleaning runtime and Studio builds and all tooling/build data, including reports and development homes", flush=True)
        subprocess.run(['bash', 'scripts/clean-all.sh'], cwd=config.runtime, env=config.env, check=True)
        target = Path(config.env.get('CARGO_TARGET_DIR') or 'target')
        target = (target if target.is_absolute() else config.runtime / target).resolve()
        default = (config.runtime / 'target').resolve()
        if target != default:
            subprocess.run(['bash', 'scripts/clean-all.sh'], cwd=config.runtime,
                           env=dict(config.env, CARGO_TARGET_DIR=str(default)), check=True)
        subprocess.run([str(config.studio / 'gradlew'), 'clean', '--no-daemon', '--console=plain'],
                       cwd=config.studio, env=config.env, check=True)
        for path in (config.studio / '.gradle', config.studio / 'buildSrc/.gradle', config.studio / 'buildSrc/build'):
            if path.is_symlink():
                path.unlink()
            elif path.is_dir():
                shutil.rmtree(path, onerror=remove_readonly)
        for path in build.iterdir():
            if path == lock_path:
                continue
            if path.is_dir() and not path.is_symlink():
                shutil.rmtree(path, onerror=remove_readonly)
            else:
                path.unlink()


if __name__ == "__main__":
    try:
        nuke(Path(__file__).resolve().parents[1] / "build")
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
