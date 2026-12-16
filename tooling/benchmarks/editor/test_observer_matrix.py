"""Offline safety regressions: no JavaFX or native input."""
import csv
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('matrix', Path(__file__).with_name('run-observer-matrix.py'))
matrix = importlib.util.module_from_spec(spec)
spec.loader.exec_module(matrix)


class MatrixTest(unittest.TestCase):
    def test_complete_batch_with_real_inventory_and_control_receipts(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            source, classes, corpus = (root / n for n in ('src', 'classes', 'corpus'))
            for p in (source, classes, corpus):
                p.mkdir()
            (source / 'linked-fixture').symlink_to(classes, target_is_directory=True)
            (classes / 'Fixture.class').write_bytes(b'fake compiled class')
            (corpus / 'document').write_text('immutable document')
            java, index = root / 'java', root / 'index'
            java.write_text('fake executable')
            index.write_text('immutable index')
            command = [str(java), '-Dstudio.benchmark.stopEpochMs=9999999999999', '-cp', str(classes), 'p.studio.app.StudioEditorBenchmark']
            files = matrix.freeze.inventory(command, [str(source)], corpus, index)
            manifest = dict(protocol=matrix.PROTOCOL, cohort='test-complete', command=command,
                            sourceRoots=[str(source)], corpusDirectory=str(corpus), corpusIndex=str(index),
                            candidateFiles=files, frozenFiles=dict(files), controls={})
            candidate = matrix.freeze.identity(manifest)
            for name in matrix.CONTROLS:
                directory = root / name
                directory.mkdir()
                receipt = directory / 'process.json'
                receipt.write_text(json.dumps(dict(candidateFingerprint=candidate)))
                manifest['controls'][name] = str(directory)
                manifest['frozenFiles'][str(receipt)] = matrix.digest(receipt)
            def qualified(path):
                receipt = path / 'process.json'
                return dict(control=path.name, passed=True, inputs={str(receipt): matrix.digest(receipt)})
            calls = []
            def runner(args, **kwargs):
                calls.append(args)
                self.assertEqual(args[-2], 'none')
                return subprocess.CompletedProcess(args, 0)
            output = root / 'batch'
            with patch.object(matrix.controls, 'analyze', side_effect=qualified):
                matrix.run(manifest, output, runner=runner, validator=lambda cell, entry: {'slots': 100})
            self.assertEqual(len(calls), 280)
            self.assertTrue(json.loads((output / 'completion.json').read_text())['complete'])
            receipts = [json.loads(p.read_text()) for p in sorted(output.glob('*/process.json'))]
            self.assertEqual([(r['condition'], r['repetition']) for r in receipts],
                             [(r['condition'], r['repetition']) for r in matrix.schedule()])

    def test_frozen_file_and_directory_links_use_inventory_semantics(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            directory = root / 'target'
            directory.mkdir()
            target = directory / 'data'
            target.write_text('before')
            file_link, directory_link = root / 'file-link', root / 'directory-link'
            file_link.symlink_to(target)
            directory_link.symlink_to(directory, target_is_directory=True)
            manifest = dict(cohort='test', frozenFiles={str(p): matrix.freeze.digest(p)
                                                       for p in (file_link, directory_link)})
            matrix.verify_frozen(manifest)
            # Link targets are not followed. Compiled inputs have their own inventory.
            target.write_text('changed target content')
            matrix.verify_frozen(manifest)
            directory_link.unlink()
            directory_link.symlink_to(root, target_is_directory=True)
            with self.assertRaisesRegex(ValueError, 'drift'):
                matrix.verify_frozen(manifest)

    def test_native_deadline_covers_batch_before_output_or_launch(self):
        now = 1796477223.5823302
        # Actual v12 deadline left only 68 minutes of the 210-minute batch.
        manifest = dict(command=['java', '-Dstudio.benchmark.stopEpochMs=1796481317602'],
                        batchBudgetMinutes=210)
        with self.assertRaisesRegex(ValueError, 'full batch budget'):
            matrix.batch_deadline(manifest, now)
        for command in (['java'], ['java', '-Dstudio.benchmark.stopEpochMs=1',
                                   '-Dstudio.benchmark.stopEpochMs=2']):
            with self.assertRaisesRegex(ValueError, 'Exactly one'):
                matrix.batch_deadline(dict(manifest, command=command), now)
        manifest['command'] = ['java', '-Dstudio.benchmark.stopEpochMs=1796490000000']
        self.assertEqual(matrix.batch_deadline(manifest, now), now + 210 * 60)

    def test_population_and_paired_order(self):
        rows = matrix.schedule()
        self.assertEqual(len(rows), 280)
        self.assertEqual(sum(r['warmup'] for r in rows), 40)
        self.assertEqual([r['condition'] for r in rows[8:16]], [1, 0, 7, 6, 5, 4, 3, 2])
        for repetition in range(-5, 30):
            block = [r for r in rows if r['repetition'] == repetition]
            self.assertEqual(sorted(r['condition'] for r in block), list(range(8)))

    def test_failed_or_interrupted_process_preserves_receipt_and_never_resumes(self):
        for failure in (False, True):
            with self.subTest(timeout=failure), tempfile.TemporaryDirectory() as temp:
                root = Path(temp).resolve()
                corpus = root / 'source'
                corpus.mkdir()
                index = root / 'index'
                index.write_text('frozen')
                manifest = dict(protocol=matrix.PROTOCOL, cohort='test', command=['fake-java', '-Dstudio.benchmark.stopEpochMs=9999999999999'], corpusDirectory=str(corpus),
                                corpusIndex=str(index), frozenFiles={str(index): matrix.digest(index)},
                                controls={name: str(root / name) for name in matrix.CONTROLS})
                manifest['candidateFiles'] = dict(manifest['frozenFiles'])
                for name in matrix.CONTROLS:
                    directory = root / name
                    directory.mkdir()
                    (directory / 'process.json').write_text(json.dumps(dict(candidateFingerprint=matrix.candidate_fingerprint(manifest))))
                def analyze(path):
                    return dict(control=path.name, passed=True, inputs={str(index): matrix.digest(index)})
                calls = []
                def runner(command, **kwargs):
                    calls.append(command)
                    if failure:
                        raise subprocess.TimeoutExpired(command, 1)
                    return subprocess.CompletedProcess(command, 1)
                output = root / 'cohort'
                with patch.object(matrix.freeze, 'verify', return_value=matrix.candidate_fingerprint(manifest)), patch.object(matrix.controls, 'analyze', side_effect=analyze):
                    with self.assertRaises((RuntimeError, subprocess.TimeoutExpired)):
                        matrix.run(manifest, output, runner=runner)
                    self.assertEqual(len(calls), 1)
                    self.assertFalse(json.loads((output / 'completion.json').read_text())['complete'])
                    receipt = json.loads(next(output.glob('*/process.json')).read_text())
                    self.assertIn('error', receipt)
                    with self.assertRaises(FileExistsError):
                        matrix.run(manifest, output, runner=runner)
                    self.assertEqual(len(calls), 1)

    def test_drift_or_failed_control_prevents_any_process(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            frozen = root / 'file'
            frozen.write_text('before')
            manifest = dict(protocol=matrix.PROTOCOL, cohort='test', frozenFiles={str(frozen): matrix.digest(frozen)},
                            controls={n: str(root / n) for n in matrix.CONTROLS})
            frozen.write_text('after')
            with self.assertRaisesRegex(ValueError, 'drift'):
                matrix.run(manifest, root / 'output')
            manifest['frozenFiles'][str(frozen)] = matrix.digest(frozen)
            manifest['candidateFiles'] = dict(manifest['frozenFiles'])
            with patch.object(matrix.freeze, 'verify', return_value=matrix.candidate_fingerprint(manifest)), patch.object(matrix.controls, 'analyze', return_value=dict(control='negative', passed=False)):
                with self.assertRaisesRegex(ValueError, 'Unqualified'):
                    matrix.run(manifest, root / 'output')
            self.assertFalse((root / 'output').exists())

    @patch.object(matrix.session, 'analyze', return_value={'slots': 100})
    def test_censoring_and_missed_slots_remain_but_bad_ack_and_focus_stop(self, raw):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            scratch = root / 'sessions/observer/pbs'
            scratch.mkdir(parents=True)
            (scratch / 'abort.txt').write_text('reason=\natNs=0\n')
            rows = [dict(input=i, actionId=str(i), repetition=0, warmup='false',
                         outcome='capture_disabled', correctness='ok', accepted=100, ack=200,
                         ackOutcome='exact', keyDispatch=90) for i in range(100)]
            rows[1].update(outcome='missed_slot', accepted=0, ack=0, keyDispatch=0)
            rows[2]['outcome'] = 'visual_censored'
            def write():
                with (root / 'cell.csv').open('w', newline='') as stream:
                    writer = csv.DictWriter(stream, fieldnames=rows[0])
                    writer.writeheader()
                    writer.writerows(rows)
            write()
            self.assertEqual(matrix.validate_cell(root, dict(repetition=0, warmup=False, condition=0))['slots'], 100)
            rows[3]['ackOutcome'] = 'timeout'
            write()
            with self.assertRaisesRegex(ValueError, 'ACK'):
                matrix.validate_cell(root, dict(repetition=0, warmup=False, condition=0))
            rows[3]['ackOutcome'] = 'coalesced'
            rows[4]['outcome'] = 'aborted_stage_focus_lost'
            write()
            with self.assertRaisesRegex(ValueError, 'Unsafe'):
                matrix.validate_cell(root, dict(repetition=0, warmup=False, condition=0))


if __name__ == '__main__':
    unittest.main()
