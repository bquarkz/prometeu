#!/usr/bin/env python3
"""Replay the two WRK-0001 PBS EDIT100 cohorts from authenticated archives.

Usage: verify-historical-editor-benchmark.py WINDOW.tar.gz FOURTH.tar.gz
Restore archives using WRK-0001/ART-0073 and ART-0212 first. No desktop needed.
Only named regular members are read; archives are never extracted to source.
"""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import tarfile
import tempfile

spec = importlib.util.spec_from_file_location("replay", Path(__file__).with_name("replay-editor-benchmark.py"))
replay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(replay)

COHORTS = [
    ("window", "window", "ART-0073",
     "3e7f65a4abdce516e1a7c3a2ae80d2af7401181dc088982479b0f8e3546a39bc",
     "574631092e71bc27d6badfb5b4f6f300219e95a1fb483f58a2160c2975cf4dc7"),
    ("fourth", "extra-window", "ART-0212",
     "16260761533eb970a542627d70f1dac5b790d3b343f63481f9b722d84b8ba0b4",
     "dd0463881520ac20aa1805852c924dbe33130e5c751b8cbcdff333b14487283c"),
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def verify(path, cohort):
    name, prefix, index, archive_sha, cell_sha = cohort
    require(sha(path.read_bytes()) == archive_sha, f"{name}: archive SHA256 mismatch ({index})")
    provenance = {"work": "WRK-0001", "index": index, "archiveSha256": archive_sha,
                  "report": "ART-0213", "reviewMap": "ART-0216", "cohort": name}
    with tarfile.open(path, "r:gz") as archive, tempfile.TemporaryDirectory() as directory:
        members = {member.name: member for member in archive.getmembers()}
        require(len(members) == len(archive.getmembers()), "duplicate archive members")

        def member(relative):
            key = f"{prefix}/{relative}"
            item = members[key]
            require(item.isfile(), f"not a regular member: {key}")
            data = archive.extractfile(item).read()
            provenance.setdefault("members", {})[relative] = sha(data)
            return data

        cell = member("pbs-EDIT-100/cell.csv")
        require(sha(cell) == cell_sha, f"{name}: cell hash differs from ART-0213")
        captures = member("pbs-EDIT-100/sessions/cell-EDIT-100/pbs/captures.tsv")
        manifest = json.loads(member("frozen-manifest.json"))
        harness = member("StudioEditorBenchmark.java")
        provenance.update(revision=manifest["revision"], protocol=manifest["scope"],
                          schemaVersion=manifest["schemaVersion"], warm=manifest["warm"],
                          harnessSha256=sha(harness), launcher=manifest["launcher"]["sha256"])
        root = Path(directory)
        (root / "cell.csv").write_bytes(cell)
        (root / "captures.tsv").write_bytes(captures)
        result = replay.replay(root / "cell.csv", root / "captures.tsv")
        rows = replay.read(root / "cell.csv", ",")
        require({(int(r["repetition"]), int(r["input"])) for r in rows}
                == {(r, i) for r in range(-5, 30) for i in range(100)}, "slot population changed")
        require(all((r["warmup"] == "true") == (int(r["repetition"]) < 0)
                    and r["schemaVersion"] == "2" for r in rows), "schema/warmup changed")
    require((result["slots"], result["measuredSlots"]) == (3500, 3000), "denominator changed")
    action = next(a for a in result["actions"] if a["actionId"] == "pbs:EDIT:100:10:63")
    losses = [a for a in result["actions"] if a["outcome"] != "ok"]
    if name == "window":
        require(action["visualMs"] == [19.209625, 531.732666], "historical visual interval changed")
        require(action["captures"][0]["matched"] == "false"
                and action["captures"][0]["nativeMs"] == 494.904708, "negative capture changed")
        require([a["actionId"] for a in losses] == [f"pbs:EDIT:100:10:{i}" for i in range(64, 69)],
                "five historical losses changed")
        require(all(a["outcome"] == "missed_slot" and a["dispatchNs"] == a["acceptedNs"] == 0
                    and a["visualMs"] is None and not a["captures"] for a in losses), "loss reclassified")
        require(result["observedMeasured"] == 2995, "observed denominator changed")
        require(result["conditionalP95UpperMs"] == 45.292375, "original conditional percentile changed")
    else:
        require(not losses and result["observedMeasured"] == 3000, "repeat population changed")
        require(result["conditionalP95UpperMs"] == 42.725042, "repeat percentile changed")
        require(result["maxNativeCaptureMs"] == 15.440333, "repeat native maximum changed")
    result.pop("actions")
    result.pop("inputs")  # Temporary filenames are not durable provenance.
    result.update(provenance=provenance, historicalAction=action, losses=losses)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("window", type=Path)
    parser.add_argument("fourth", type=Path)
    args = parser.parse_args()
    print(json.dumps({"scope": "Historical regression only; cohorts never pooled; no causal attribution",
                      "results": [verify(path, cohort) for path, cohort in
                                  zip((args.window, args.fourth), COHORTS)]}, indent=2))


if __name__ == "__main__":
    main()
