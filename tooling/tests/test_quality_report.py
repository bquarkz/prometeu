import sys
import tempfile
import unittest
from fractions import Fraction
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import quality_report as report


class QualityReportTest(unittest.TestCase):
    def test_score_extremes_and_fixed_weights(self):
        rows = [(n, w, 0, 100) for n, w in {**report.RUNTIME, **report.STUDIO}.items()]
        self.assertEqual(0, report.score(rows))
        self.assertEqual(100, report.score([(n, w, 100, d) for n, w, _, d in rows]))
        self.assertEqual(Fraction(9, 5), report.score([("VM", 18, 10, 100)]))
        self.assertEqual(Fraction(1, 5), report.score([("JavaFX", 2, 10, 100)]))
        with self.assertRaises(ValueError):
            report.score([("missing", 2, 0, 0)])

    def test_promoted_javafx_module_retains_coverage_group(self):
        self.assertEqual("JavaFX", report.studio_group("prometeu-studio-ui-javafx"))
        self.assertEqual(2, report.STUDIO["JavaFX"])

    def test_studio_cross_module_counts_and_ambiguity(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "prometeu-compiler/src/main/java/p/C.java"
            source.parent.mkdir(parents=True)
            source.touch()
            xml = root / "coverage.xml"
            xml.write_text(
                '<report><package name="p"><sourcefile name="C.java"><counter type="LINE" missed="1" covered="2"/></sourcefile></package><counter type="LINE" missed="1" covered="2"/></report>'
            )
            groups, modules, _ = report.studio_counts(root, xml)
            self.assertEqual([2, 1], groups["Compiler"])
            self.assertEqual([2, 1], modules["prometeu-compiler"])
            duplicate = root / "another/src/main/java/p/C.java"
            duplicate.parent.mkdir(parents=True)
            duplicate.touch()
            with self.assertRaises(ValueError):
                report.studio_counts(root, xml)


if __name__ == "__main__":
    unittest.main()
