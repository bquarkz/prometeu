#!/usr/bin/env python3
"""Run the preregistered observer blocks only after all controls qualify.

The JSON manifest supplies command (Java + flags + classpath + main class),
sourceRoots, corpusDirectory, corpusIndex, candidateFiles and frozenFiles
(absolute path -> SHA256), protocol, cohort, expectedRoi/expectedHost,
batchBudgetMinutes and controls (six immutable directories). See
README-editor-benchmark.md for inventory construction. Output must not exist. No resume.
The manifest and all referenced inputs must be frozen before collection.
"""
import argparse
import csv
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import time

PROTOCOL = 'wrk0005-observer-v7'
CONTROLS = ('negative', 'positive', 'delay', 'omission', 'stage-focus', 'editor-focus')
spec = importlib.util.spec_from_file_location('controls', Path(__file__).with_name('analyze-observer-control.py'))
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)
spec = importlib.util.spec_from_file_location('observer_session', Path(__file__).with_name('analyze-observer-session.py'))
session = importlib.util.module_from_spec(spec)
spec.loader.exec_module(session)


spec = importlib.util.spec_from_file_location('observer_freeze', Path(__file__).with_name('observer-freeze.py'))
freeze = importlib.util.module_from_spec(spec)
spec.loader.exec_module(freeze)


spec = importlib.util.spec_from_file_location('observer_resources', Path(__file__).with_name('analyze-observer-resources.py'))
resources = importlib.util.module_from_spec(spec)
spec.loader.exec_module(resources)


def schedule():
    # Block number includes the five warmups; repetition retains its original identity.
    return [dict(block=b, repetition=b-5, warmup=b < 5, condition=(b+i if b % 2 == 0 else b-i) % 8)
            for b in range(35) for i in range(8)]


def digest(path):
    return freeze.digest(path)


def verify_frozen(manifest):
    if not manifest.get('frozenFiles') or not manifest.get('cohort'):
        raise ValueError('Missing cohort/frozen files')
    for path, expected in manifest['frozenFiles'].items():
        if not Path(path).is_absolute() or digest(path) != expected:
            raise ValueError('Frozen input drift: ' + path)


def candidate_fingerprint(manifest):
    """Identity shared by the freeze and every control receipt, before any matrix run."""
    files = manifest.get('candidateFiles', {})
    if not files or any(manifest['frozenFiles'].get(p) != sha for p, sha in files.items()):
        raise ValueError('Candidate files must be frozen')
    return freeze.identity(manifest)


def batch_deadline(manifest, now):
    budget = manifest.get('batchBudgetMinutes', 210)
    if not isinstance(budget, int) or isinstance(budget, bool) or not 1 <= budget <= 210:
        raise ValueError('Invalid preregistered batch budget')
    flags = [arg.split('=', 1)[1] for arg in manifest['command']
             if arg.startswith('-Dstudio.benchmark.stopEpochMs=')]
    if len(flags) != 1:
        raise ValueError('Exactly one frozen native safety deadline required')
    deadline = now + budget * 60
    if int(flags[0]) / 1000 < deadline:
        raise ValueError('Frozen native safety deadline cannot cover the full batch budget; qualify a new cohort')
    return deadline


def validate_cell(output, entry):
    raw = session.analyze(output, bool(entry['condition'] & 2))
    with (output / 'cell.csv').open(newline='') as stream:
        rows = list(csv.DictReader(stream))
    if len(rows) != 100 or {int(r['input']) for r in rows} != set(range(100)):
        raise ValueError('Incomplete/duplicate slot population')
    if len({r['actionId'] for r in rows}) != 100:
        raise ValueError('Duplicate action identity')
    if any(int(r['repetition']) != entry['repetition'] or (r['warmup'] == 'true') != entry['warmup'] for r in rows):
        raise ValueError('Wrong repetition/warmup identity')
    # Scheduler losses and visual censoring remain data, never failures recoded as successes.
    if any(r['outcome'] in ('pending', 'focus_lost', 'capture_error', 'harness_error', 'unexpected_positive')
           or r['outcome'].startswith('aborted_') or r['correctness'] != 'ok' for r in rows):
        raise ValueError('Unsafe or corrupt condition; stop matrix')
    if any(int(r['accepted']) and (r['ackOutcome'] not in ('exact', 'coalesced') or not int(r['ack'])) for r in rows):
        raise ValueError('Accepted edit lacks durable ACK')
    abort = output / 'sessions/observer/pbs/abort.txt'
    if 'reason=\n' not in abort.read_text():
        raise ValueError('Session aborted')
    return {'raw': raw, 'resources': resources.analyze(output), 'slots': len(rows), 'dispatched': sum(int(r['keyDispatch']) != 0 for r in rows),
            'cellSha256': digest(output / 'cell.csv')}


def run(manifest, output, runner=subprocess.run, validator=validate_cell):
    verify_frozen(manifest)
    if manifest.get('protocol') != PROTOCOL:
        raise ValueError('Wrong protocol')
    candidate = candidate_fingerprint(manifest)
    if freeze.verify(manifest) != candidate:
        raise ValueError('Candidate inventory identity mismatch')
    if set(manifest.get('controls', {})) != set(CONTROLS):
        raise ValueError('All six controls required')
    for name in CONTROLS:
        result = controls.analyze(Path(manifest['controls'][name]))
        if result['control'] != name or not result['passed']:
            raise ValueError('Unqualified control: ' + name)
        receipt = json.loads((Path(manifest['controls'][name]) / 'process.json').read_text())
        if receipt.get('candidateFingerprint') != candidate:
            raise ValueError('Control does not qualify this candidate: ' + name)
        # Control outputs must be included in the immutable input set too.
        for path, sha in result['inputs'].items():
            if manifest['frozenFiles'].get(str(Path(path).resolve())) != sha:
                raise ValueError('Control input not frozen: ' + path)
    stop_at = batch_deadline(manifest, time.time())
    output.mkdir()  # Never overwrite/restart an interrupted cohort.
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2))
    (output / 'schedule.json').write_text(json.dumps(schedule(), indent=2))
    completed = 0
    try:
        for ordinal, entry in enumerate(schedule()):
            verify_frozen(manifest)
            freeze.verify(manifest)
            if time.time() >= stop_at:
                raise TimeoutError('Preregistered batch budget exhausted')
            cell = output / f'{ordinal:03d}-b{entry["block"]:02d}-c{entry["condition"]}'
            cell.mkdir()
            shutil.copytree(manifest['corpusDirectory'], cell / 'corpus')
            shutil.copyfile(manifest['corpusIndex'], cell / 'corpus-sha256.tsv')
            command = manifest['command'] + ['observer', str(cell), str(entry['condition']), 'none', str(entry['repetition'])]
            record = dict(entry, cohort=manifest['cohort'], startEpoch=time.time(), command=command)
            try:
                with (cell / 'process.log').open('w') as stream:
                    process = runner(command, stdout=stream, stderr=subprocess.STDOUT,
                                     timeout=min(180, max(1, stop_at-time.time())))
                record['returncode'] = process.returncode
                if process.returncode != 0:
                    raise RuntimeError('Condition failed; no automatic restart')
                verify_frozen(manifest)
                freeze.verify(manifest)
                record['validation'] = validator(cell, entry)
            except BaseException as error:
                record['error'] = type(error).__name__ + ': ' + str(error)
                raise
            finally:
                record['endEpoch'] = time.time()
                (cell / 'process.json').write_text(json.dumps(record, indent=2))
            completed += 1
    finally:
        (output / 'completion.json').write_text(json.dumps({'completedConditions': completed,
            'plannedConditions': 280, 'complete': completed == 280, 'noResume': True}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--schedule-only', action='store_true')
    parser.add_argument('--manifest', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if args.schedule_only:
        print(json.dumps(schedule(), indent=2))
    elif args.manifest and args.output:
        run(json.loads(args.manifest.read_text()), args.output)
    else:
        parser.error('--manifest and --output required unless --schedule-only')
