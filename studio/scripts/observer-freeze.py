"""Complete benchmark input enumeration; no credentials or operational AIE state."""
import hashlib
import json
import os
from pathlib import Path

EXCLUDED = {'.git', '.ai-engineering', '.gradle', 'node_modules', 'build', 'target', '__pycache__'}


def digest(path):
    if Path(path).is_symlink():
        return hashlib.sha256(('symlink:' + os.readlink(path)).encode()).hexdigest()
    with Path(path).open('rb') as stream:
        h = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def tree(root, source=False):
    root = Path(root).resolve(strict=True)
    result = {}
    for directory, dirs, files in os.walk(root, followlinks=False):
        dirs[:] = sorted(d for d in dirs if not (source and (d in EXCLUDED or d.startswith('.'))))
        for name in list(dirs):
            path = Path(directory) / name
            if path.is_symlink():
                result[str(path)] = digest(path)
                dirs.remove(name)
        for name in sorted(files):
            path = Path(directory) / name
            if path.is_symlink():
                result[str(path)] = digest(path)
                continue
            if path.is_file():
                result[str(path)] = digest(path)
    return result


def inventory(command, source_roots, corpus, index):
    if not command or '-cp' not in command or command[-1] != 'p.studio.app.StudioEditorBenchmark':
        raise ValueError('Expected explicit Java -cp benchmark command')
    java = Path(command[0]).resolve(strict=True)
    result = {str(java): digest(java)}
    for entry in command[command.index('-cp') + 1].split(os.pathsep):
        path = Path(entry).resolve(strict=True)
        if path.is_dir():
            result.update(tree(path))
        elif path.is_file():
            result[str(path)] = digest(path)
        else:
            raise ValueError('Unsupported classpath entry')
    if not source_roots:
        raise ValueError('Source roots required')
    for source in source_roots:
        result.update(tree(source, source=True))
    result.update(tree(corpus))
    index_path = Path(index).resolve(strict=True)
    result[str(index_path)] = digest(index_path)
    return result


def fingerprint(files):
    return hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()


def identity(manifest):
    value = {key: manifest.get(key) for key in ('candidateFiles', 'command', 'protocol', 'expectedRoi', 'expectedHost', 'batchBudgetMinutes')}
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


def verify(manifest):
    actual = inventory(manifest['command'], manifest['sourceRoots'], manifest['corpusDirectory'], manifest['corpusIndex'])
    if actual != manifest['candidateFiles']:
        changed = sorted(k for k in actual.keys() | manifest['candidateFiles'].keys()
                         if actual.get(k) != manifest['candidateFiles'].get(k))
        raise ValueError('Candidate inventory drift: ' + ', '.join(changed[:10]))
    for path, sha in manifest['frozenFiles'].items():
        if digest(path) != sha:
            raise ValueError('Frozen input drift: ' + path)
    return identity(manifest)
