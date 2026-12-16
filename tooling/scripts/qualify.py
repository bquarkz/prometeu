#!/usr/bin/env python3
"""Qualify an installed umbrella bundle before publishing its capacity profile.

Consumes an installation produced by tooling. Never builds
or modifies the native installation and never bypasses managed execution guards.
"""
import argparse
import hashlib
import json
import os
import shutil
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
    if len(observations) != 2 * len(BANK_TYPES) or {(o["bankType"], o["preloads"]) for o in observations} != {
        (bank, count) for bank in BANK_TYPES for count in (16, 17)
    }:
        raise ValueError("Qualification must cover all exact 16/17 boundaries")
    for observation in observations:
        if observation["preloads"] == 16:
            if observation.get("outcome") != "SUCCEEDED" or observation.get("expected") != "accepted":
                raise ValueError("Native pool did not accept sixteen preloads")
        else:
            error = observation.get("failure", {}).get("runtimeError", {})
            fault = error.get("details", {}).get("fault", {})
            if (observation.get("expected") != "rejected" or error.get("code") != "boot_failed"
                    or fault.get("kind") != "vm_panic"
                    or fault.get("message") != "Cartridge preload failed: BackendError"):
                raise ValueError("Seventeenth preload lacks the expected native rejection")


def prepare_resources(studio, location):
    resources = location.resolve() if location else studio / "prometeu-app/build/qualification-resources"
    catalog = resources / "asset-capacity/catalog.json"
    if not catalog.exists():
        catalog.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(studio / "prometeu-app/src/main/resources/asset-capacity/catalog.json", catalog)
    (resources / "asset-capacity/evidence").mkdir(parents=True, exist_ok=True)
    return resources


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--studio", required=True, type=Path, help="Studio source checkout directory")
    parser.add_argument("--runtime", required=True, type=Path, help="Extracted prometeu-cli installation directory")
    parser.add_argument("--resources", type=Path, help="Qualification resource directory")
    args = parser.parse_args()
    studio = args.studio.resolve(strict=True)
    resources = prepare_resources(studio, args.resources)
    installation = args.runtime.resolve(strict=True)
    before = identities(installation)
    output = studio / "prometeu-app/build/asset-authoring-qualification/native-capacity-boundaries.json"
    junit = studio / f"prometeu-app/build/test-results/assetCapacityProcessTest/TEST-{TEST}.xml"
    # A failed invocation must never publish a stale successful report.
    output.unlink(missing_ok=True)
    junit.unlink(missing_ok=True)
    subprocess.run([str(studio / "gradlew"), ":prometeu-app:assetCapacityProcessTest",
                    "--tests", TEST, f"-PstudioRuntimeInstall={installation}",
                    "--no-daemon", "--console=plain"], cwd=studio, check=True)
    suite = ET.parse(junit).getroot()
    if (int(suite.attrib["tests"]) < 1
            or any(int(suite.attrib.get(key, "0")) for key in ("failures", "errors", "skipped"))):
        raise ValueError("Native qualification did not execute successfully")
    data = output.read_bytes()
    report = json.loads(data)
    if identities(installation) != before:
        raise ValueError("Installation changed during qualification; retry with a stable installation")
    validate_report(report, before)
    catalog_path = resources / "asset-capacity/catalog.json"
    original = catalog_path.read_bytes()
    catalog = json.loads(original)
    if catalog["schemaVersion"] not in (1, 2):
        raise ValueError("Unsupported catalog schema")
    existing = None
    for bundle in catalog["profiles"]:
        if bundle["executables"] == before:
            if bundle.get("retainedAttestation"):
                catalog["profiles"].remove(bundle)
                break
            for item in bundle["profile"]["evidence"]:
                if sha((resources / item["evidencePath"]).read_bytes()) != item["evidenceSha256"]:
                    raise ValueError("Existing qualification evidence has changed")
            existing = bundle
            if not set(BANK_TYPES).issubset(bundle["profile"]["limits"]):
                break
            print(f"Qualified bundle already registered: {bundle['profile']['profileId']}")
            return
    bundle_id = sha(json.dumps(before, sort_keys=True, separators=(",", ":")).encode())
    evidence_path = f"asset-capacity/evidence/native-bundle-{bundle_id}-sound.json"
    profile = {
        "contractVersion": 1, "profileId": f"native-bundle-{bundle_id}",
        "runtimeVersion": report["runtimeVersion"], "executableSha256": before["prometeu"],
        "limits": {bank: 16 for bank in BANK_TYPES},
        "evidence": [{"bankType": bank, "acceptedPreloads": 16, "rejectedPreloads": 17,
                      "evidencePath": evidence_path, "evidenceSha256": sha(data)}
                     for bank in BANK_TYPES],
    }
    if existing is None:
        catalog["profiles"].append({"profile": profile, "executables": before})
    else:
        previous = existing["profile"]
        for item in profile["evidence"]:
            bank = item["bankType"]
            if bank not in previous["limits"]:
                previous["limits"][bank] = profile["limits"][bank]
                previous["evidence"].append(item)
    if catalog_path.read_bytes() != original:
        raise ValueError("Catalog changed during qualification; retry before publishing")
    (resources / evidence_path).write_bytes(data)
    staged = catalog_path.with_suffix(".json.pending")
    staged.write_text(json.dumps(catalog, indent=2) + "\n", encoding="utf-8")
    staged.replace(catalog_path)
    print(f"Published exact qualified bundle: {profile['profileId']}")


if __name__ == "__main__":
    main()
