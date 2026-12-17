#!/usr/bin/env python3
"""Clean Cargo output and old managed development caches; retain home and reports."""
import fcntl
from pathlib import Path
import shutil
import subprocess
import sys
from run import Configuration


def legacy_cache(path):
    marker = path / '.prometeu-dev-cache'
    if path.is_symlink() or not path.is_dir() or marker.is_symlink() or not marker.is_file() or marker.read_text() != '1\n':
        return False
    allowed = {'.prometeu-dev-cache', 'runtime', 'runtime/prometeu', 'runtime/prometeu-runtime',
               'runtime/prometeu-headless', 'runtime/headless-protocol',
               'runtime/headless-protocol/invalid-requests.json', 'runtime/headless-protocol/request.schema.json',
               'runtime/headless-protocol/requests.json', 'runtime/headless-protocol/response.schema.json',
               'runtime/11a-headless-automation-protocol.md', 'runtime-settings.json', 'home',
               'home/.prometeu-studio', 'home/.prometeu-studio/runtime-settings.json'}
    return all(not entry.is_symlink() and entry.relative_to(path).as_posix() in allowed for entry in path.rglob('*'))


def main():
    build = Path(__file__).resolve().parents[1] / 'build'
    build.mkdir(parents=True, exist_ok=True)
    with (build / 'orchestrator.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print('Cannot clean: another tooling command is running', file=sys.stderr)
            return 1
        config = Configuration(build.parent)
        subprocess.run(['cargo', 'clean'], cwd=config.runtime, env=config.env, check=True)
        caches = build / 'cache'
        if caches.is_symlink():
            raise RuntimeError('Refusing symlinked tooling cache')
        for name in ('runtime', 'coverage', 'coverage-source'):
            path = caches / name
            if path.is_symlink():
                raise RuntimeError(f'Refusing symlinked tooling cache: {path}')
            if path.is_dir():
                shutil.rmtree(path)
        cache = build / 'dev'
        if cache.is_symlink():
            raise RuntimeError('Refusing symlinked development cache')
        if cache.is_dir():
            for path in cache.iterdir():
                if legacy_cache(path):
                    shutil.rmtree(path)
            settings = cache / 'runtime-settings.json'
            if settings.is_file() and not settings.is_symlink():
                settings.unlink()
    return 0


if __name__ == '__main__':
    sys.exit(main())
