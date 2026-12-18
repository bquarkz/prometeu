import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "compare", Path(__file__).parents[1] / "scripts/pbs-production-corpus/compare-pbx-execution.py"
)
compare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(compare)


class ComparisonTest(unittest.TestCase):
    def test_byte_difference_reports_content_and_length(self):
        self.assertEqual(compare.byte_difference(b"ab", b"ab")["firstDifferentOffset"], None)
        self.assertEqual(compare.byte_difference(b"ab", b"ac")["firstDifferentOffset"], 1)
        self.assertEqual(compare.byte_difference(b"a", b"ab")["firstDifferentOffset"], 1)

    def test_section_bounds_and_payload_comparison(self):
        import struct

        header = b"PBX\0" + bytes(4) + struct.pack("<I", 1) + bytes(20)
        left = header + struct.pack("<III", 2, 44, 1) + b"x"
        right = header + struct.pack("<III", 2, 44, 1) + b"y"
        self.assertFalse(compare.section_difference(left, right)["2"]["payload"]["identical"])
        with self.assertRaises(ValueError):
            compare.sections(left[:-1])

    def test_runtime_comparison_retains_resource_details(self):
        result = {
            "observedRuntime": "fault",
            "workerTerminated": True,
            "state": {"pc": 2, "logicalFrameIndex": 1},
            "fault": {"kind": "vm_trap", "pc": 2, "trap": {"code": 3, "resource": {"limit": 4}}},
        }
        actual = compare.comparable(result)
        self.assertNotIn("pc", actual["state"])
        self.assertEqual(actual["fault"]["trap"]["resource"]["limit"], 4)


if __name__ == "__main__":
    unittest.main()
