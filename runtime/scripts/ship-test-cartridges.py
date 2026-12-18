#!/usr/bin/env python3
"""Regenerate the local console's test cartridges through the runtime CLI."""

from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix="prometeu-test-covers-") as temp:
    cover = Path(temp) / "cover.rgb"
    cover.write_bytes(bytes((25, 34, 50)) * (192 * 256))
    for directory, title in (("dummy-boy", "Dummy Boy"), ("stress-console", "Stress Console")):
        subprocess.run(
            [
                "cargo",
                "run",
                "--quiet",
                "-p",
                "prometeu-cli",
                "--bin",
                "prometeu",
                "--",
                "ship",
                str(root / "test-cartridges" / directory),
                str(root / "test-cartridges" / f"{directory}.pgc"),
                "--machine-revision",
                "1",
                "--developer",
                "Prometeu",
                "--description",
                title,
                "--cover-rgb",
                str(cover),
            ],
            cwd=root,
            check=True,
        )
