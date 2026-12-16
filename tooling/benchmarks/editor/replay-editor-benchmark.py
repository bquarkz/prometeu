#!/usr/bin/env python3
"""Read historical cell/capture CSVs without changing or pooling their cohorts.

Usage: replay-editor-benchmark.py CELL.csv CAPTURES.tsv
Output contains input fingerprints, denominators, missing actions and intervals.
Fingerprints identify the files read; provenance must be verified separately.
"""

import argparse
import collections
import csv
import hashlib
import json
import math
from pathlib import Path


def read(path, delimiter):
    with path.open(newline="") as stream:
        return list(csv.DictReader(stream, delimiter=delimiter))


def fingerprint(path):
    return {"path": str(path.resolve()), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}


def replay(cell, captures):
    rows = read(cell, ",")
    attempts = read(captures, "\t")
    if not rows:
        raise ValueError("empty cell")
    keys = {(r["frontend"], r["mode"], r["kib"]) for r in rows}
    ids = {r["actionId"] for r in rows}
    if len(keys) != 1 or len(ids) != len(rows):
        raise ValueError("mixed cells or duplicate action IDs")
    if any(c["actionId"] not in ids or int(c["end"]) < int(c["start"]) for c in attempts):
        raise ValueError("orphan capture or reversed timestamps")
    by_action = collections.defaultdict(list)
    for c in attempts:
        by_action[c["actionId"]].append(c)
    actions = []
    upper = []
    for r in rows:
        start = int(r["keyDispatch"] if r["mode"] == "EDIT" else r["activation"])
        paint, negative = int(r["paint"]), int(r["negativeStart"])
        interval = None
        if start and paint:
            if paint < start or negative > paint:
                raise ValueError("invalid visual interval")
            interval = [max(0, negative - start) / 1e6, (paint - start) / 1e6]
        if r["warmup"] == "false" and r["outcome"] == "ok" and interval:
            upper.append(interval[1])
        actions.append({"actionId": r["actionId"], "warmup": r["warmup"] == "true",
                        "outcome": r["outcome"], "dispatchNs": start,
                        "acceptedNs": int(r["accepted"]), "visualMs": interval,
                        "captures": [{"attempt": c["attempt"], "startNs": int(c["start"]),
                                      "endNs": int(c["end"]), "matched": c["matched"],
                                      "nativeMs": (int(c["end"]) - int(c["start"])) / 1e6}
                                     for c in by_action[r["actionId"]]]})
    upper.sort()
    return {"schemaVersion": 1, "provenance": "unverified; hashes identify current inputs only",
            "inputs": [fingerprint(cell), fingerprint(captures)], "cell": list(next(iter(keys))),
            "slots": len(rows), "measuredSlots": sum(not a["warmup"] for a in actions),
            "outcomes": dict(collections.Counter(a["outcome"] for a in actions)),
            "observedMeasured": len(upper),
            "conditionalP95UpperMs": upper[math.ceil(.95 * len(upper)) - 1] if upper else None,
            "maxNativeCaptureMs": max((c["nativeMs"] for a in actions for c in a["captures"]), default=None),
            "actions": actions}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cell", type=Path)
    parser.add_argument("captures", type=Path)
    args = parser.parse_args()
    print(json.dumps(replay(args.cell, args.captures), indent=2))


if __name__ == "__main__":
    main()
