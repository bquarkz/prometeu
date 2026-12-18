"""Validation and identities of produced test and distribution evidence."""

import hashlib
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

from configuration import Failure

BINARIES = ("prometeu", "prometeu-runtime", "prometeu-headless")
RUNTIME_PACKAGES = (
    "prometeu-cli",
    "prometeu-host-desktop-winit",
    "pbxgen-dummy-boy",
    "pbxgen-stress",
)


def digest(path):
    hasher = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(block)
    return hasher.hexdigest()


def junit_summary(directory, required=(), allowed_skipped=(), strict=True):
    files = list(Path(directory).rglob("TEST-*.xml"))
    if strict and not files:
        raise Failure(f"No current JUnit reports produced in {directory}")
    total = dict(tests=0, failures=0, errors=0, skipped=0)
    suites = set()
    executed = set()
    unexpected_skips = 0
    for file in files:
        suite = ET.parse(file).getroot()
        suites.add(suite.attrib["name"])
        if suite.attrib["name"] not in allowed_skipped:
            unexpected_skips += int(suite.attrib.get("skipped", "0"))
        if int(suite.attrib.get("tests", "0")) > 0:
            executed.add(suite.attrib["name"])
        for key in total:
            total[key] += int(suite.attrib.get(key, "0"))
    missing = set(required) - executed
    if strict and (
        missing
        or total["tests"] == 0
        or any(total[k] for k in ("failures", "errors"))
        or unexpected_skips
    ):
        raise Failure(f"JUnit gate failed: {total}; missing suites: {sorted(missing)}")
    return dict(total, suites=sorted(suites))


def rust_summary(log, strict=True):
    text = Path(log).read_text(errors="replace")
    rows = re.findall(r"test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;", text)
    if strict and (
        not rows or sum(int(row[0]) for row in rows) == 0 or any(int(row[1]) for row in rows)
    ):
        raise Failure(f"Missing or unsuccessful Rust test summaries: {log}")
    return {"passed": sum(int(p) for p, _, _ in rows), "ignored": sum(int(i) for _, _, i in rows)}


def extract_runtime(archive, output):
    """Extract a fresh installation; reject escaping entries and archived symlinks."""
    output.mkdir(parents=True)
    with zipfile.ZipFile(archive) as zipped:
        for entry in zipped.infolist():
            dest = (output / entry.filename).resolve()
            if (
                not dest.is_relative_to(output.resolve())
                or (entry.external_attr >> 16) & 0o170000 == 0o120000
            ):
                raise Failure("Unsafe runtime archive entry")
            zipped.extract(entry, output)
            if dest.is_file():
                dest.chmod((entry.external_attr >> 16) & 0o777 or 0o644)
    candidates = [p.parent for p in output.rglob("prometeu") if p.is_file()]
    if len(candidates) != 1:
        raise Failure("Distribution must contain one umbrella installation")
    installation = candidates[0]
    for name in BINARIES:
        if not os.access(installation / name, os.X_OK):
            raise Failure(f"Distribution lacks executable {name}")
    return installation


def tree_identity(directory):
    files = {
        str(p.relative_to(directory)): digest(p)
        for p in sorted(directory.rglob("*"))
        if p.is_file()
    }
    return {
        "sha256": hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest(),
        "files": files,
    }


def require_runtime_executables(directory):
    for name in BINARIES:
        path = directory / name
        if path.is_symlink() or not path.is_file() or not os.access(path, os.X_OK):
            raise Failure(f"Runtime installation lacks executable {name}: {directory}")


def validate_distribution(directory, target):
    for package in RUNTIME_PACKAGES:
        archive = directory / f"{package}-{target}.zip"
        checksum = directory / (archive.name + ".sha256")
        if not archive.is_file() or not checksum.is_file():
            raise Failure(f"Missing distribution archive or checksum: {archive}")
        fields = checksum.read_text().split()
        if (
            len(fields) != 2
            or fields[0] != digest(archive)
            or fields[1].lstrip("*") != archive.name
        ):
            raise Failure(f"Invalid distribution checksum: {checksum}")


def validate_scene_evidence(evidence, capacity, identities):
    record = json.loads(evidence.read_text())
    if (
        record.get("executables") != identities
        or record.get("abi") != "scene-arena-v1-generated-link"
        or record.get("capacityEvidenceSha256") != digest(capacity)
    ):
        raise Failure("ScenePlay qualification does not identify this runtime")
    base = evidence.with_suffix("")
    for suffix, key in (
        (".pbx", "programSha256"),
        (".xml", "junitSha256"),
        ("-manifest.json", "manifestSha256"),
    ):
        if digest(Path(str(base) + suffix)) != record[key]:
            raise Failure(f"ScenePlay qualification artifact has changed: {suffix}")
    return record
