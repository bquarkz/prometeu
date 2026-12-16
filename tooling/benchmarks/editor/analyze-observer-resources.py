"""Report telemetry coverage and same-clock overlap; overlap is never a causal verdict."""
import csv
from pathlib import Path


def analyze(root):
    scratch = Path(root) / 'sessions/observer/pbs'
    path = scratch / 'resources.tsv'
    if not path.exists():
        return {'enabled': False, 'visualFloor': 'minimal action/focus/capture/ACK records remain enabled'}
    rows = [line.split('\t') for line in path.read_text().splitlines()]
    resources = [r for r in rows if r[0] == 'resource']
    clocks = [r for r in rows if r[0] == 'clock']
    gc = [r for r in rows if r[0] == 'gc']
    processes = [r for r in rows if r[0] == 'process_cpu']
    coverage = dict(line.split('=', 1) for line in Path(str(path) + '.coverage.txt').read_text().splitlines() if '=' in line)
    def bracket(row):
        before, after = int(row[1]), int(row[2])
        if after < before:
            raise ValueError('Reversed resource clock bracket')
        return before, after
    for row in rows:
        bracket(row)
    with (Path(root) / 'cell.csv').open(newline='') as stream:
        actions = list(csv.DictReader(stream))
    correlations = []
    for action in actions:
        start, end = int(action['scheduled']), int(action['finished'])
        overlaps = [i for i, r in enumerate(resources) if int(r[1]) <= end and int(r[2]) >= start] if end else []
        correlations.append({'actionId': action['actionId'], 'resourceOverlaps': overlaps,
                             'gcAssociation': 'indeterminate: uptime resolution contributes >=1ms plus bracket error'})
    return {'enabled': True, 'samples': len(resources), 'errors': sum(r[0] == 'sample_error' for r in rows),
            'dropped': int(coverage['dropped']), 'pressure': coverage.get('pressure'),
            'maxSampleWorkMs': max(((int(r[2])-int(r[1]))/1e6 for r in resources), default=None),
            'maxSampleLatenessMs': max((max(0,int(r[1])-int(r[3]))/1e6 for r in resources), default=None),
            'maxInterSampleGapMs': max(((int(b[1])-int(a[1]))/1e6 for a,b in zip(resources,resources[1:])), default=None),
            'clockReadErrorNs': [(int(r[2])-int(r[1]))/2+1_000_000 for r in clocks],
            'gcNotifications': len(gc), 'processSnapshots': len(processes),
            'processesWithoutCpu': sum(int(r[4]) for r in processes),
            'actions': correlations, 'causalVerdict': 'not established by temporal overlap'}
