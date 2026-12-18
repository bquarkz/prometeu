#!/usr/bin/env python3
"""Record generated native ScenePlay evidence for one installed bundle.

Runs one focused installed-process test; publishes only into the supplied Studio
build output. Capacity boundary evidence must identify the same executables.
"""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

from qualify import identities, sha, prepare_resources, validate_report

ABI = "scene-arena-v1-generated-link"
TEST_CLASS = "p.studio.app.runtime.SceneAbiQualificationTest"
TEST_METHOD = "qualifiesAuthoredNativeSceneOnSelectedRuntime"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--studio", required=True, type=Path)
    parser.add_argument("--runtime", required=True, type=Path)
    parser.add_argument("--resources", type=Path)
    args = parser.parse_args()
    studio = args.studio.resolve(strict=True)
    runtime = args.runtime.resolve(strict=True)
    resources = prepare_resources(studio, args.resources)
    executables = identities(runtime)
    evidence_root = resources / "asset-capacity/evidence"
    capacity = (evidence_root / "native-capacity-boundaries.json").read_bytes()
    validate_report(json.loads(capacity), executables)
    result_path = evidence_root / "scene-arena.json"
    pbx_path = evidence_root / "scene-arena.pbx"
    junit_path = evidence_root / "scene-arena.xml"
    manifest_path = evidence_root / "scene-arena-manifest.json"
    if any(p.exists() for p in (result_path, pbx_path, junit_path, manifest_path)):
        raise ValueError("Scene evidence already exists; preserve it")
    with tempfile.TemporaryDirectory(prefix="scene-abi-") as tmpdir:
        tmp = Path(tmpdir)
        env = os.environ.copy()
        env["PROMETEU_SCENE_ABI_EVIDENCE"] = str(tmp / "captured")
        project = studio.parent / "integration-tests"
        junit_file = project / f"build/test-results/test/TEST-{TEST_CLASS}.xml"
        junit_file.unlink(missing_ok=True)
        subprocess.run(
            [
                str(studio / "gradlew"),
                ":prometeu-app:prepareDevClasspath",
                "--no-daemon",
                "--console=plain",
            ],
            cwd=studio,
            env=env,
            check=True,
        )
        subprocess.run(
            [
                str(studio / "gradlew"),
                "-p",
                str(project),
                "test",
                "--tests",
                f"{TEST_CLASS}.{TEST_METHOD}",
                f"-PstudioRoot={studio}",
                f"-PruntimeInstall={runtime}",
                "--no-daemon",
                "--console=plain",
                "--rerun-tasks",
            ],
            cwd=project,
            env=env,
            check=True,
        )
        junit = junit_file.read_bytes()
        suite = ET.fromstring(junit)
        if (
            suite.get("tests") != "1"
            or any(int(suite.get(k, "0")) for k in ("failures", "errors", "skipped"))
            or not any(
                c.get("name", "").startswith(TEST_METHOD + "(") for c in suite.findall("testcase")
            )
        ):
            raise ValueError("ScenePlay integration test did not pass exactly once")
        pbx = (tmp / "captured/program.pbx").read_bytes()
        manifest = (tmp / "captured/manifest.json").read_bytes()
        if not all(
            symbol in pbx
            for symbol in (b"scene_arena", b"loading_epoch", b"renderer_create", b"paint")
        ) or not {"scene", "composer"}.issubset(json.loads(manifest)["capabilities"]):
            raise ValueError("Generated native ScenePlay was not exercised")
        if identities(runtime) != executables:
            raise ValueError("Runtime changed during test")
        if (evidence_root / "native-capacity-boundaries.json").read_bytes() != capacity:
            raise ValueError("Capacity evidence changed during test")
        record = {
            "schemaVersion": 1,
            "abi": ABI,
            "executables": executables,
            "capacityEvidenceSha256": sha(capacity),
            "test": f"{TEST_CLASS}.{TEST_METHOD}",
            "junitSha256": sha(junit),
            "programSha256": sha(pbx),
            "manifestSha256": sha(manifest),
            "scope": "authored ScenePlay linkage and visible sprite on the tested runtime",
        }
        data = (json.dumps(record, indent=2) + "\n").encode()
        created = []
        try:
            for path, content in (
                (result_path, data),
                (pbx_path, pbx),
                (junit_path, junit),
                (manifest_path, manifest),
            ):
                with path.open("xb") as output:
                    created.append(path)
                    output.write(content)
            if (
                identities(runtime) != executables
                or (evidence_root / "native-capacity-boundaries.json").read_bytes() != capacity
            ):
                raise ValueError("Runtime or capacity evidence changed before publication")
        except BaseException:
            for path in created:
                path.unlink(missing_ok=True)
            raise
        print(f"ScenePlay evidence: {result_path}")


if __name__ == "__main__":
    main()
