import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
spec = importlib.util.spec_from_file_location('controls_runner', Path(__file__).with_name('run-observer-controls.py'))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class ControlsRunnerTest(unittest.TestCase):
    def test_first_failed_control_ends_series_without_next_control(self):
        with tempfile.TemporaryDirectory() as temp:
            output=Path(temp)/'series'
            manifest=dict(expectedRoi='roi', expectedHost='host')
            with patch.object(runner.matrix.freeze,'verify',return_value='candidate'), patch.object(runner,'run_one',side_effect=RuntimeError('focus loss')) as run:
                with self.assertRaisesRegex(RuntimeError,'focus loss'):
                    runner.run(manifest,output)
                self.assertEqual(run.call_count,1)
                self.assertEqual(run.call_args.args[2],'negative')
                self.assertTrue(json.loads((output/'completion.json').read_text())['noResume'])
                with self.assertRaises(FileExistsError):
                    runner.run(manifest,output)
                self.assertEqual(run.call_count,1)


if __name__ == '__main__':
    unittest.main()
