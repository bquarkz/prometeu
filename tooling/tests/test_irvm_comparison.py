import importlib.util
from pathlib import Path
import unittest


PATH = Path(__file__).resolve().parents[1] / "scripts/pbs-production-corpus/compare-irvm.py"
SPEC = importlib.util.spec_from_file_location("compare_irvm", PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class IrvmComparisonTest(unittest.TestCase):
    def test_equal_nested_projections_match(self):
        value = {"functions": [{"instructions": [{"immediate": 0, "second": None}]}]}
        self.assertIsNone(MODULE.difference(value, value))

    def test_presence_type_and_nested_operand_differences_are_reported(self):
        left = {"functions": [{"instructions": [{"immediate": 0, "second": None}]}]}
        right = {"functions": [{"instructions": [{"immediate": 0, "second": 0}]}]}
        self.assertIn("second", MODULE.difference(left, right)["path"])
        self.assertIsNotNone(MODULE.difference({"value": True}, {"value": 1}))
        self.assertIsNotNone(MODULE.difference({"value": 0}, {}))


if __name__ == "__main__":
    unittest.main()
