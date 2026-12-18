#!/usr/bin/env python3
"""Regenerate the fixture through the repository's existing Java audio packer."""

import argparse
import subprocess
import sys
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--studio", type=Path, help="Studio checkout (defaults to sibling checkout)"
    )
    args = parser.parse_args()
    tool = Path(__file__).resolve().parent
    runtime = tool.parents[3]
    studio = (args.studio or runtime.parent / "studio").resolve()
    subprocess.run([sys.executable, str(tool / "arrange_music.py")], check=True)
    result = subprocess.run(
        [
            str(studio / "gradlew"),
            "-I",
            str(tool / "packer-classpath.gradle"),
            ":prometeu-packer:prometeu-packer-v1:stressAudioClasspath",
            "--quiet",
            "--console=plain",
            "--no-daemon",
        ],
        cwd=studio,
        capture_output=True,
        text=True,
    )
    if result.returncode:
        sys.stderr.write(result.stdout + result.stderr)
        result.check_returncode()
    classpath = next(
        line.split("=", 1)[1]
        for line in result.stdout.splitlines()
        if line.startswith("STRESS_CLASSPATH=")
    )
    subprocess.run(
        [
            "java",
            "--class-path",
            classpath,
            str(tool / "PackMusic.java"),
            str(tool.parent / "music"),
        ],
        check=True,
    )


if __name__ == "__main__":
    main()
