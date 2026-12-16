#!/usr/bin/env python3
"""Clean tooling build outputs while excluding concurrent orchestrators."""
import fcntl
from pathlib import Path
import shutil
import sys


def main():
    build = Path(__file__).resolve().parents[1] / 'build'
    if not build.exists():
        return 0
    with (build / 'orchestrator.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print('Cannot clean: another tooling command is running', file=sys.stderr)
            return 1
        for path in build.iterdir():
            if path.name == 'orchestrator.lock':
                continue
            if path.is_dir() and not path.is_symlink():
                shutil.rmtree(path)
            else:
                path.unlink()
    return 0


if __name__ == '__main__':
    sys.exit(main())
