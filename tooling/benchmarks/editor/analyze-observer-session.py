#!/usr/bin/env python3
"""Validate fixed-attempt raw data without pooling sessions or imputing latency."""
import argparse
import collections
import importlib.util
import json
from pathlib import Path

spec = importlib.util.spec_from_file_location('observer_controls', Path(__file__).with_name('analyze-observer-control.py'))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)


def analyze(root, capturing):
    cell = base.rows(root / 'cell.csv', ',')
    scratch = root / 'sessions/observer/pbs'
    schedule = base.rows(scratch / 'attempt-schedule.tsv', '\t')
    captures = base.rows(scratch / 'captures.tsv', '\t') if (scratch / 'captures.tsv').exists() else []
    ids = {r['actionId']: r for r in cell}
    if len(cell) != 100 or len(ids) != 100 or {int(r['input']) for r in cell} != set(range(100)):
        raise ValueError('Expected 100 unique planned actions')
    attempts = {}
    for r in schedule:
        key = (r['actionId'], int(r['attempt']))
        if r['actionId'] not in ids or key in attempts or key[1] not in (1, 2, 3):
            raise ValueError('Duplicate/orphan attempt')
        attempts[key] = r
        if int(r['deadline']) != int(ids[key[0]]['scheduled']) + key[1] * 20_000_000:
            raise ValueError('Wrong attempt deadline')
        start, end = int(r['nativeStart']), int(r['nativeEnd'])
        if start and (end < start or int(r['queued']) > start):
            raise ValueError('Invalid native interval')
        if r['outcome'] == 'observed' and not start:
            raise ValueError('Observed attempt without native interval')
        if r['outcome'].startswith('unattempted_') and (start or end or int(r['queued'])):
            raise ValueError('Unattempted record contains native work')
    expected = {(action, n) for action in ids for n in (1, 2, 3)} if capturing else set()
    if set(attempts) != expected:
        raise ValueError('Missing/excess planned attempts')
    observed = {}
    for r in captures:
        key = (r['actionId'], int(r['attempt']))
        if key in observed or key not in attempts or attempts[key]['outcome'] != 'observed':
            raise ValueError('Duplicate/orphan native capture')
        scheduled = attempts[key]
        if (int(r['start']), int(r['end'])) != (int(scheduled['nativeStart']), int(scheduled['nativeEnd'])):
            raise ValueError('Native interval does not match schedule')
        observed[key] = r
    if set(observed) != {k for k, r in attempts.items() if r['outcome'] == 'observed'}:
        raise ValueError('Observed attempt missing capture')
    for action, row in ids.items():
        rows = [r for (owner, _), r in observed.items() if owner == action]
        if len(rows) != int(row['attempts']):
            raise ValueError('Action capture count mismatch')
        if row['outcome'].startswith('aborted_') and int(row['keyDispatch']):
            raise ValueError('Aborted action dispatched')
        if not capturing and int(row['paint']):
            raise ValueError('Capture disabled cannot report visual endpoint')
    return dict(slots=len(cell), outcomes=dict(collections.Counter(r['outcome'] for r in cell)),
                plannedAttempts=len(expected), attemptedNative=sum(int(r['nativeStart']) != 0 for r in schedule),
                attemptOutcomes=dict(collections.Counter(r['outcome'] for r in schedule)),
                visualEndpoint='interval only; never infer latency from absent capture')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('--capture-off', action='store_true')
    args = parser.parse_args()
    print(json.dumps(analyze(args.root, not args.capture_off), indent=2))
