#!/usr/bin/env python3
"""Record native capacity boundary evidence for an installed bundle.

Consumes an installation produced by tooling. Never builds
or modifies the native installation and never bypasses managed execution guards.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

EXECUTABLES = ("prometeu", "prometeu-headless", "prometeu-runtime")
BANK_TYPES = ("glyph", "scene", "sound")
TEST = "p.studio.app.runtime.AssetCapacityInstalledRuntimeTest"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def identities(installation):
    suffix = ".exe" if os.name == "nt" else ""
    result = {}
    for name in EXECUTABLES:
        path = installation / (name + suffix)
        if not path.is_file() or not os.access(path, os.X_OK):
            raise ValueError(f"Missing executable: {path}")
        result[name] = sha(path.read_bytes())
    return result


def validate_report(report, expected):
    if report["executables"] != expected or not report.get("runtimeVersion"):
        raise ValueError("Native evidence does not identify the selected bundle")
    observations = report["observations"]
    if len(observations) != 2 * len(BANK_TYPES) or {
        (o["bankType"], o["preloads"]) for o in observations
    } != {(bank, count) for bank in BANK_TYPES for count in (16, 17)}:
        raise ValueError("Qualification must cover all exact 16/17 boundaries")
    for observation in observations:
        if observation["preloads"] == 16:
            if (
                observation.get("outcome") != "SUCCEEDED"
                or observation.get("expected") != "accepted"
            ):
                raise ValueError("Native pool did not accept sixteen preloads")
        else:
            error = observation.get("failure", {}).get("runtimeError", {})
            fault = error.get("details", {}).get("fault", {})
            if (
                observation.get("expected") != "rejected"
                or error.get("code") != "boot_failed"
                or fault.get("kind") != "vm_panic"
                or fault.get("message") != "Cartridge preload failed: BackendError"
            ):
                raise ValueError("Seventeenth preload lacks the expected native rejection")


def prepare_resources(studio, location):
    resources = (
        location.resolve() if location else studio / "prometeu-app/build/qualification-resources"
    )
    (resources / "asset-capacity/evidence").mkdir(parents=True, exist_ok=True)
    return resources


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--studio", required=True, type=Path, help="Studio source checkout directory"
    )
    parser.add_argument(
        "--runtime", required=True, type=Path, help="Extracted prometeu-cli installation directory"
    )
    parser.add_argument("--resources", type=Path, help="Qualification resource directory")
    args = parser.parse_args()
    studio = args.studio.resolve(strict=True)
    resources = prepare_resources(studio, args.resources)
    installation = args.runtime.resolve(strict=True)
    before = identities(installation)
    project = studio.parent / "integration-tests"
    output = project / "build/asset-authoring-qualification/native-capacity-boundaries.json"
    junit = project / f"build/test-results/test/TEST-{TEST}.xml"
    evidence = resources / "asset-capacity/evidence/native-capacity-boundaries.json"
    # A failed invocation must never publish a stale successful report.
    output.unlink(missing_ok=True)
    junit.unlink(missing_ok=True)
    evidence.unlink(missing_ok=True)
    subprocess.run(
        [
            str(studio / "gradlew"),
            ":prometeu-app:prepareDevClasspath",
            "--no-daemon",
            "--console=plain",
        ],
        cwd=studio,
        check=True,
    )
    subprocess.run(
        [
            str(studio / "gradlew"),
            "-p",
            str(project),
            "test",
            "--tests",
            TEST,
            f"-PstudioRoot={studio}",
            f"-PruntimeInstall={installation}",
            "--no-daemon",
            "--console=plain",
            "--rerun-tasks",
        ],
        cwd=project,
        check=True,
    )
    suite = ET.parse(junit).getroot()
    if int(suite.attrib["tests"]) < 1 or any(
        int(suite.attrib.get(key, "0")) for key in ("failures", "errors", "skipped")
    ):
        raise ValueError("Native qualification did not execute successfully")
    data = output.read_bytes()
    report = json.loads(data)
    if identities(installation) != before:
        raise ValueError(
            "Installation changed during qualification; retry with a stable installation"
        )
    validate_report(report, before)
    evidence.write_bytes(data)
    print(f"Capacity boundary evidence: {evidence}")


if __name__ == "__main__":
    main()
