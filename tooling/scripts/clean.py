#!/usr/bin/env python3
"""Remove managed development caches without deleting reports or evidence."""
import fcntl
import os
from pathlib import Path
import re
import shutil
import sys
import dev
from run import Configuration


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
        cache = build / 'dev'
        if cache.is_symlink():
            raise RuntimeError('Refusing symlinked development cache')
        if not cache.is_dir():
            return 0
        config = Configuration(build.parent)
        branches = os.environ.get('BRANCHES', '').split()
        keys = {dev.checkout_key(ref if ref.startswith('refs/') or re.fullmatch(r'[0-9a-f]{40,64}', ref) else 'refs/heads/' + ref,
                                 runtime=config.runtime, studio=config.studio) for ref in branches}
        for path in cache.iterdir():
            if (branches and path.name not in keys) or not dev.managed_cache(path):
                continue
            shutil.rmtree(path)
            dev.remove_cargo_cache(config.runtime, config.env, path.name)
    return 0


if __name__ == '__main__':
    sys.exit(main())
