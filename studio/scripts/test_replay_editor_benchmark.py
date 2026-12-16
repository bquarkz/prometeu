"""Offline regression tests; no desktop or JavaFX required."""

import csv
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("replay", Path(__file__).with_name("replay-editor-benchmark.py"))
replay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(replay)


class ReplayTest(unittest.TestCase):
    def test_partial_abort_and_censoring_remain_in_population(self):
        rows = [dict(frontend="pbs", mode="EDIT", kib="100", actionId=str(i),
                     keyDispatch=str(dispatch), activation="0", accepted=str(dispatch),
                     paint=str(paint), negativeStart="0", warmup="false", outcome=outcome)
                for i, (dispatch, paint, outcome) in enumerate([
                    (1000000, 4000000, "ok"), (5000000, 0, "timeout"),
                    (0, 0, "missed_slot"), (0, 0, "focus_lost")])]
        attempts = [dict(actionId="0", attempt=str(i), start=str(start), end=str(end), matched=matched)
                    for i, start, end, matched in [(1, 1500000, 2000000, "false"),
                                                  (2, 3000000, 4000000, "true")]]
        with tempfile.TemporaryDirectory() as directory:
            cell, captures = Path(directory) / "cell.csv", Path(directory) / "captures.tsv"
            for path, data, sep in [(cell, rows, ","), (captures, attempts, "\t")]:
                with path.open("w", newline="") as stream:
                    writer = csv.DictWriter(stream, fieldnames=data[0], delimiter=sep)
                    writer.writeheader()
                    writer.writerows(data)
            result = replay.replay(cell, captures)
            self.assertEqual((result["slots"], result["measuredSlots"], result["observedMeasured"]), (4, 4, 1))
            self.assertEqual(result["outcomes"], {"ok": 1, "timeout": 1, "missed_slot": 1, "focus_lost": 1})
            self.assertEqual(result["conditionalP95UpperMs"], 3)
            self.assertEqual(result["actions"][0]["visualMs"], [0, 3])
            self.assertEqual(len(result["actions"][0]["captures"]), 2)
            self.assertTrue(all(a["visualMs"] is None for a in result["actions"][1:]))
            self.assertEqual(result["actions"][2]["dispatchNs"], 0)
            self.assertEqual(result["maxNativeCaptureMs"], 1)
            self.assertEqual(len(result["inputs"][0]["sha256"]), 64)
            # Orphan attempts must fail instead of silently vanishing from the replay.
            with captures.open("a") as stream:
                stream.write("unknown\t1\t1\t2\tfalse\n")
            with self.assertRaisesRegex(ValueError, "orphan"):
                replay.replay(cell, captures)


if __name__ == "__main__":
    unittest.main()
