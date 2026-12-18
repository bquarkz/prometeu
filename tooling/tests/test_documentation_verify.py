import contextlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "scripts/documentation/verify.py"
SPEC = importlib.util.spec_from_file_location("documentation_verify", SCRIPT)
verifier = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(verifier)


class DocumentationVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        return path

    def check(self, *args, **kwargs):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            failed = verifier.verify(self.root, None, *args, **kwargs)
        return failed, output.getvalue()

    def test_collection_checks_targets_and_anchors_but_not_fenced_examples(self):
        self.write(
            "docs/index.md", "[good](target.md#title-1)\n```md\n[example](missing.md)\n```\n"
        )
        self.write("docs/target.md", '# Title\n# Title\n```\n<span id="hidden"></span>\n```\n')
        self.write("history/old.md", "[old](missing.md)\n")
        failed, output = self.check(["docs"])
        self.assertFalse(failed, output)
        self.write("docs/index.md", "[bad](target.md#hidden)\n[missing](missing.md)\n")
        failed, output = self.check(["docs"])
        self.assertTrue(failed)
        self.assertIn("missing anchor", output)
        self.assertIn("missing target", output)
        failed, output = self.check()
        self.assertTrue(failed)
        self.assertIn("history/old.md", output)

    def test_invalid_collection_is_not_silently_ignored(self):
        failed, output = self.check(["missing"])
        self.assertTrue(failed)
        self.assertIn("Invalid or missing collection", output)

    def test_installed_page_id_and_anchor_use_generated_index(self):
        self.write("docs/index.md", "[page](doc:page/pbs%3Aspec%3A5#scene)\n")
        self.write("generated/pbs-knowledge/specs/five.md", "# Scene\n")
        index = self.write(
            "generated/pbs-knowledge/index.json",
            json.dumps(
                {"references": [{"id": "pbs:spec:5", "resource": "pbs-knowledge/specs/five.md"}]}
            ),
        )
        failed, output = self.check(["docs"], reference_index=index)
        self.assertFalse(failed, output)
        self.write(
            "docs/index.md",
            "[bad](doc:page/pbs%3Aspec%3A5#absent)\n[missing](doc:page/pbs%3Aspec%3A99)\n",
        )
        failed, output = self.check(["docs"], reference_index=index)
        self.assertTrue(failed)
        self.assertIn("missing installed anchor", output)
        self.assertIn("missing installed page", output)


if __name__ == "__main__":
    unittest.main()
