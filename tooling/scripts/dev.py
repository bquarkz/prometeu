#!/usr/bin/env python3
"""Prepare development artifacts and optionally launch a product."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import re
import shlex
from contextlib import nullcontext

root = Path(__file__).resolve().parents[2]
tooling = root / 'tooling'
runtime_source = Path(os.environ.get('PROMETEU_RUNTIME_DIR', root / 'runtime')).resolve()
studio_source = Path(os.environ.get('PROMETEU_STUDIO_DIR', root / 'studio')).resolve()
CACHE_LIMIT = 8
MARKER = '.prometeu-dev-cache'


def file_hash(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.digest()


def managed_cache(path):
    if path.is_symlink() or not path.is_dir() or not re.fullmatch(r'[0-9a-f]{64}', path.name):
        return False
    marker = path / MARKER
    if marker.is_symlink() or not marker.is_file() or marker.read_text() != '1\n':
        return False
    allowed = {MARKER, 'runtime', 'runtime/prometeu', 'runtime/prometeu-runtime',
               'runtime/prometeu-headless', 'home', 'home/.prometeu-studio',
               'home/.prometeu-studio/runtime-settings.json', 'runtime/headless-protocol',
               'runtime/headless-protocol/invalid-requests.json', 'runtime/headless-protocol/request.schema.json',
               'runtime/headless-protocol/requests.json', 'runtime/headless-protocol/response.schema.json',
               'runtime/11a-headless-automation-protocol.md'}
    return all(not entry.is_symlink() and entry.relative_to(path).as_posix() in allowed for entry in path.rglob('*'))


def check_cache_capacity(cache_root, current):
    """Require explicit clean before creating a ninth managed cache."""
    if not current.exists() and sum(managed_cache(path) for path in cache_root.iterdir()) >= CACHE_LIMIT:
        raise RuntimeError('Development cache limit reached; use make clean BRANCHES="branch" to remove an unused branch cache')


def remove_cargo_cache(source, env, key):
    path = cargo_target(source, env, key)
    marker = path / MARKER
    if path.parent.is_symlink() or path.is_symlink() or marker.is_symlink() or not marker.is_file() or marker.read_text() != '1\n':
        return
    shutil.rmtree(path)

def checkout_key(ref=None, runtime=None, studio=None):
    if ref is None:
        try:
            ref = subprocess.check_output(['git', '-C', str(root), 'symbolic-ref', '-q', 'HEAD'], stderr=subprocess.DEVNULL, text=True).strip()
        except subprocess.CalledProcessError:
            ref = subprocess.check_output(['git', '-C', str(root), 'rev-parse', 'HEAD'], text=True).strip()
    paths = (root.resolve(), Path(runtime or root / 'runtime').resolve(), Path(studio or root / 'studio').resolve())
    return hashlib.sha256(os.fsencode('\0'.join([*(str(path) for path in paths), ref]))).hexdigest()


def cargo_target(source, env, key):
    target = Path(env.get('CARGO_TARGET_DIR') or 'target')
    target = (target if target.is_absolute() else source / target).resolve()
    return target / 'prometeu-dev' / key


def copy_if_changed(source, destination):
    if not destination.is_file() or source.stat().st_size != destination.stat().st_size or file_hash(source) != file_hash(destination):
        temporary = destination.with_name(destination.name + '.tmp')
        shutil.copy2(source, temporary)
        temporary.replace(destination)


def prepare_protocol_files(source, destination):
    protocol = destination / 'headless-protocol'
    protocol.mkdir(exist_ok=True)
    for path in (source / 'devtools/headless-protocol').glob('*.json'):
        copy_if_changed(path, protocol / path.name)
    copy_if_changed(source.parent / 'docs/specs/runtime/11a-headless-automation-protocol.md',
                    destination / '11a-headless-automation-protocol.md')

def main():
    # Share the dispatcher's literal .env parser and environment precedence.
    from run import Configuration
    config = Configuration(tooling)
    runtime_source, studio_source = config.runtime, config.studio
    mode = sys.argv[1] if len(sys.argv) > 1 else 'dev'
    if mode not in ('dev', 'studio', 'os'):
        raise SystemExit('expected dev, studio or os')
    base = tooling / 'build' / 'dev' / checkout_key(runtime=runtime_source, studio=studio_source)
    target = cargo_target(runtime_source, config.env, base.name)
    env = config.env.copy()
    env['CARGO_TARGET_DIR'] = str(target)
    (tooling / 'build').mkdir(parents=True, exist_ok=True)
    with (nullcontext(None) if env.get('PROMETEU_ORCHESTRATOR_LOCKED') == '1' else (tooling / 'build' / 'orchestrator.lock').open('a')) as lock:
        if lock is not None:
            fcntl.flock(lock, fcntl.LOCK_EX)
        cache_root = base.parent
        if cache_root.is_symlink() or base.is_symlink():
            raise RuntimeError('Refusing symlinked development cache')
        cache_root.mkdir(parents=True, exist_ok=True)
        check_cache_capacity(cache_root, base)
        base.mkdir(parents=True, exist_ok=True)
        if any(path.is_symlink() for path in base.rglob('*')) or target.parent.is_symlink() or target.is_symlink():
            raise RuntimeError('Refusing symlinked development cache contents')
        (base / MARKER).write_text('1\n')
        target.mkdir(parents=True, exist_ok=True)
        (target / MARKER).write_text('1\n')
        os.utime(base, None)
        subprocess.run(['cargo', 'build', '--release', '-p', 'prometeu-cli', '--bins', '--features', 'studio-frame-profile,dev-version'], cwd=runtime_source, env=env, check=True)
        subprocess.run([str(studio_source / 'gradlew'), ':prometeu-app:prepareDevClasspath', '-PprometeuDevVersion=true', '--no-daemon', '--console=plain'], cwd=studio_source, env=env, check=True)
        runtime = base / 'runtime'
        runtime.mkdir(exist_ok=True)
        for name in ('prometeu', 'prometeu-runtime', 'prometeu-headless'):
            source = target / 'release' / name
            destination = runtime / name
            copy_if_changed(source, destination)
        prepare_protocol_files(runtime_source, runtime)
        home = tooling / 'build' / 'dev' / 'home'
        if home.is_symlink():
            raise RuntimeError('Refusing symlinked development home')
        home.mkdir(parents=True, exist_ok=True)
        if mode in ('studio', 'os'):
            snapshot = Path(tempfile.mkdtemp(prefix='prometeu-studio-run-'))
            try:
                shutil.copytree(runtime, snapshot / 'runtime')
                if mode == 'studio':
                    shutil.copytree(studio_source / 'prometeu-app/build/dev-classpath/lib', snapshot / 'lib')
                    settings = snapshot / 'runtime-settings.json'
                    settings.parent.mkdir(parents=True, exist_ok=True)
                    settings.write_text(json.dumps({'runtimePath': str(snapshot / 'runtime')}) + '\n')
                    # The prior development home is isolated; expose the user's installed
                    # adapter there without replacing an explicitly configured adapter.
                    source = Path(env['HOME']) / '.prometeu-studio/bin/codex-acp' if env.get('HOME') else None
                    adapter = home / '.prometeu-studio/bin/codex-acp'
                    if source and source.is_file() and not adapter.exists() and not adapter.is_symlink():
                        adapter.parent.mkdir(parents=True, exist_ok=True)
                        adapter.symlink_to(source)
            except BaseException:
                shutil.rmtree(snapshot)
                raise
    print('Development runtime:', runtime, flush=True)
    if mode == 'studio':
        try:
            java = str(Path(env['JAVA_HOME']) / 'bin/java') if env.get('JAVA_HOME') else 'java'
            subprocess.run([java, '--enable-native-access=ALL-UNNAMED', '-Duser.home=' + str(home), '-Djava.util.prefs.PreferencesFactory=p.infra.preferences.DevPreferencesFactory', '-Dprometeu.dev.preferences=' + str(home), '-Dprometeu.runtime.settings=' + str(settings), '-cp', str(snapshot / 'lib/*'), 'p.studio.app.StudioLauncher', *shlex.split(env.get('PROMETEU_STUDIO_ARGS', '')), *sys.argv[2:]], cwd=studio_source, env=env, check=True)
        finally:
            shutil.rmtree(snapshot)
    elif mode == 'os':
        try:
            subprocess.run([str(snapshot / 'runtime/prometeu-runtime'), *shlex.split(env.get('PROMETEU_OS_ARGS', '')), *sys.argv[2:]], cwd=tooling, env=env, check=True)
        finally:
            shutil.rmtree(snapshot)

if __name__ == '__main__':
    main()
