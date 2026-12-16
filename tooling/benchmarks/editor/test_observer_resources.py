import csv
import importlib.util
from pathlib import Path
import tempfile
import unittest
spec = importlib.util.spec_from_file_location('resources', Path(__file__).with_name('analyze-observer-resources.py'))
resources = importlib.util.module_from_spec(spec)
spec.loader.exec_module(resources)


class ResourceTest(unittest.TestCase):
    def test_alignment_and_coverage_gaps_remain_indeterminate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            scratch = root / 'sessions/observer/pbs'
            scratch.mkdir(parents=True)
            self.assertFalse(resources.analyze(root)['enabled'])
            (root/'cell.csv').write_text('actionId,scheduled,finished\na,100,200\n')
            (scratch/'resources.tsv').write_text('clock\t100\t200\t1\t1\tstart\n'
                'resource\t120\t130\t100\t0\t0\t0\t0\t0\t0\t0\t0\t10\n'
                'resource\t400000120\t400000130\t100000100\t0\t0\t0\t0\t0\t0\t0\t0\t10\n'
                'process_cpu\t120\t130\t10\t4\t1:10\n')
            (scratch/'resources.tsv.coverage.txt').write_text('dropped=2\npressure=unavailable\n')
            result = resources.analyze(root)
            self.assertEqual(result['dropped'], 2)
            self.assertEqual(result['maxInterSampleGapMs'], 400)
            self.assertGreater(result['clockReadErrorNs'][0], 1_000_000)
            self.assertEqual(result['actions'][0]['resourceOverlaps'], [0])
            self.assertIn('indeterminate', result['actions'][0]['gcAssociation'])
            self.assertEqual(result['processesWithoutCpu'], 4)


if __name__ == '__main__':
    unittest.main()
