import json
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
                {"steps": [{"name": "test <suite>", "log": "/tmp/test.log", "status": "PASSED"}]},
            )
            result = (run / "index.html").read_text()
            for expected in (
                "30 / 40",
                "75.00%",
                "2 / 5",
                "40.00%",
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


if __name__ == "__main__":
    unittest.main()
