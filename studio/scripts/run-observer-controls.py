#!/usr/bin/env python3
"""Run setup or the six preregistered controls. A failed control stops the series.

Uses the same complete frozen manifest as run-observer-matrix.py. Each output is
new, every condition starts a fresh JVM, and there is no retry or focus recovery.
"""
import argparse
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import time

spec = importlib.util.spec_from_file_location('observer_matrix', Path(__file__).with_name('run-observer-matrix.py'))
matrix = importlib.util.module_from_spec(spec)
spec.loader.exec_module(matrix)


def run_one(manifest, output, control):
    candidate = matrix.freeze.verify(manifest)
    output.mkdir()
    shutil.copytree(manifest['corpusDirectory'], output/'corpus')
    shutil.copyfile(manifest['corpusIndex'], output/'corpus-sha256.tsv')
    condition = 2 if control == 'negative' else 3
    command = manifest['command'] + ['observer', str(output), str(condition), control]
    record = dict(control=control, condition=condition, candidateFingerprint=candidate,
                  cohort=manifest['cohort'], startEpoch=time.time(), command=command)
    (output/'process.json').write_text(json.dumps(record, indent=2))
    try:
        with (output/'process.log').open('w') as stream:
            process = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT, timeout=180)
        record['returncode'] = process.returncode
    except BaseException as error:
        record['returncode'] = 'interrupted'
        record['error'] = str(error)
        raise
    finally:
        record['endEpoch'] = time.time()
        (output/'process.json').write_text(json.dumps(record, indent=2))
    matrix.freeze.verify(manifest)
    if control == 'freeze':
        if process.returncode != 0:
            raise RuntimeError('Setup failed; stop')
        return record
    result = matrix.controls.analyze(output)
    (output/'validation.json').write_text(json.dumps(result, indent=2))
    if not result['passed']:
        raise RuntimeError('Control failed: ' + control + '; ' + ', '.join(result['failures']))
    return result


def run(manifest, output, setup=False):
    matrix.freeze.verify(manifest)
    if not setup and (not manifest.get('expectedRoi') or not manifest.get('expectedHost')):
        raise ValueError('Setup geometry must be frozen before controls')
    output.mkdir()
    (output/'manifest.json').write_text(json.dumps(manifest, indent=2))
    completed = []
    try:
        for control in ('freeze',) if setup else matrix.CONTROLS:
            completed.append(run_one(manifest, output/control, control))
    finally:
        (output/'completion.json').write_text(json.dumps(dict(completed=completed, noResume=True), indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--setup', action='store_true')
    args = parser.parse_args()
    run(json.loads(args.manifest.read_text()), args.output, args.setup)
