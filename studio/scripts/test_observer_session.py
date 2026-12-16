import csv
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('session', Path(__file__).with_name('analyze-observer-session.py'))
session = importlib.util.module_from_spec(spec)
spec.loader.exec_module(session)


def write(path, rows, sep):
    with path.open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=rows[0], delimiter=sep)
        writer.writeheader()
        writer.writerows(rows)


class SessionTest(unittest.TestCase):
    def test_partial_native_error_censoring_and_aborted_attempts(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            scratch = root / 'sessions/observer/pbs'
            scratch.mkdir(parents=True)
            cell, schedule, captures = [], [], []
            for i in range(100):
                cell.append(dict(input=i, actionId=str(i), scheduled=1_000_000_000+i*100_000_000,
                                 attempts=2 if i == 0 else 0, keyDispatch=1 if i == 0 else 0,
                                 paint=0, outcome='visual_censored' if i == 0 else 'aborted_harness_error'))
                for n in (1, 2, 3):
                    deadline = cell[-1]['scheduled']+n*20_000_000
                    native = i == 0
                    schedule.append(dict(actionId=str(i), attempt=n, deadline=deadline,
                                         queued=deadline if native else 0, nativeStart=deadline if native else 0,
                                         nativeEnd=deadline+1 if native else 0,
                                         outcome=('observed' if n < 3 else 'native_error') if native else 'unattempted_aborted_harness_error'))
                    if native and n < 3:
                        captures.append(dict(actionId=str(i), attempt=n, start=deadline, end=deadline+1))
            write(root / 'cell.csv', cell, ',')
            write(scratch / 'attempt-schedule.tsv', schedule, '\t')
            write(scratch / 'captures.tsv', captures, '\t')
            result = session.analyze(root, True)
            self.assertEqual((result['slots'], result['plannedAttempts'], result['attemptedNative']), (100, 300, 3))
            self.assertEqual(result['outcomes']['aborted_harness_error'], 99)
            write(scratch / 'attempt-schedule.tsv', schedule[:-1], '\t')
            with self.assertRaisesRegex(ValueError, 'Missing'):
                session.analyze(root, True)
            write(scratch / 'attempt-schedule.tsv', schedule, '\t')
            captures[0]['end'] += 10
            write(scratch / 'captures.tsv', captures, '\t')
            with self.assertRaisesRegex(ValueError, 'interval'):
                session.analyze(root, True)


if __name__ == '__main__':
    unittest.main()
