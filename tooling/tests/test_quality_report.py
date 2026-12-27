import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import quality_report as report


class QualityReportTest(unittest.TestCase):
    def test_report_uses_product_totals_and_links(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            runtime = run / "runtime-coverage"
            (runtime / "html").mkdir(parents=True)
            (runtime / "summary.json").write_text(
                json.dumps({"data": [{"totals": {"lines": {"covered": 30, "count": 40}}}]})
            )
            (runtime / "html/index.html").touch()
            (run / "studio-unit-jacoco.xml").write_text(
                '<report><counter type="LINE" covered="2" missed="3"/></report>'
            )
            (run / "studio-coverage").mkdir()
            (run / "studio-coverage/index.html").touch()
            report.generate(
                run,
                run,
                {
                    "status": "PASSED",
                    "steps": [{"name": "test <suite>", "log": "/tmp/test.log", "status": "PASSED"}],
                },
            )
            result = (run / "index.html").read_text()
            for expected in (
                "30 / 40",
                "75.00%",
                "2 / 5",
                "40.00%",
                "32 / 45",
                "71.11%",
                "Status: PASSED",
                "runtime-coverage/html/index.html",
                "studio-coverage/index.html",
                "test &lt;suite&gt;",
                "test.log",
            ):
                self.assertIn(expected, result)
            self.assertNotIn("weighted", result)

    def test_missing_and_empty_data_are_reported_without_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            (run / "runtime-coverage").mkdir()
            (run / "runtime-coverage/summary.json").write_text('{"data": []}')
            (run / "studio-unit-jacoco.xml").write_text(
                '<report><counter type="LINE" covered="0" missed="0"/></report>'
            )
            report.generate(run, run, {})
            result = (run / "index.html").read_text()
            self.assertIn("Unavailable", result)
            self.assertIn("0 / 0", result)
            self.assertIn("N/A", result)
            self.assertIsNone(report.overall_coverage(report.coverage_counts(run)))

    def test_overall_requires_both_reports_and_nonzero_total(self):
        self.assertIsNone(report.overall_coverage({"Runtime": (1, 2), "Studio": None}))
        self.assertIsNone(report.overall_coverage({"Runtime": (0, 0), "Studio": (0, 0)}))
        self.assertIsNone(report.overall_coverage({"Runtime": (0, 0), "Studio": (2, 3)}))
        self.assertEqual((3, 5), report.overall_coverage({"Runtime": (1, 2), "Studio": (2, 3)}))

    def test_latest_verify_selects_completed_real_run_and_preserves_manifest(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, status, target, dry, timestamp in (
                ("old", "PASSED", "verify", False, 1),
                ("latest", "FAILED", "verify", False, 2),
                ("running", "RUNNING", "verify", False, 3),
                ("planned", "PLANNED", "verify", True, 4),
                ("other", "PASSED", "coverage", False, 5),
            ):
                path = root / name / "manifest.json"
                path.parent.mkdir()
                path.write_text(json.dumps({"target": target, "status": status, "dryRun": dry}))
                os.utime(path, (timestamp, timestamp))
            path, manifest = report.latest_verify(root)
            self.assertEqual("latest", path.parent.name)
            before = path.read_bytes()
            report.generate(path.parent, root, manifest)
            self.assertEqual(before, path.read_bytes())
            self.assertIn("Status: FAILED", (path.parent / "index.html").read_text())

    def test_latest_verify_without_valid_run(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "broken").mkdir()
            (root / "broken/manifest.json").write_text("not json")
            self.assertIsNone(report.latest_verify(root))


if __name__ == "__main__":
    unittest.main()
