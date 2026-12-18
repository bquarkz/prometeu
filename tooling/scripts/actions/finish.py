#!/usr/bin/env python3
"""Validate final artifacts and finish the execution report."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from action_context import action
from configuration import Failure
from evidence import BINARIES, digest, tree_identity
import quality_report

with action() as r:
    if not r.c.dry and r.target in ("build", "build-runtime", "build-studio", "qualify-runtime"):
        runtime = r.manifest["artifacts"].get("runtime")
        if runtime:
            if {name: digest(r.runtime_install / name) for name in BINARIES} != runtime[
                "executables"
            ]:
                raise Failure("Runtime installation changed during integration")
            if (
                runtime.get("files") is not None
                and tree_identity(r.runtime_install) != runtime["files"]
            ):
                raise Failure("Runtime development files changed during integration")
        studio = r.manifest["artifacts"].get("studio")
        if studio and tree_identity(r.studio_install)["sha256"] != studio["sha256"]:
            raise Failure("Studio installation changed during integration")
    if r.target == "verify" and not r.c.dry:
        quality_report.generate(r.run, r.c.studio, r.manifest)
        r.manifest["qualityReport"] = str(r.run / "index.html")
    if "sourcesBefore" in r.manifest:
        paths = {"runtime": r.c.runtime, "studio": r.c.studio}
        r.manifest["sourcesAfter"] = {
            name: r.snapshot_source(paths[name]) for name in r.manifest["sourcesBefore"]
        }
    r.manifest["status"] = "PLANNED" if r.c.dry else "PASSED"
    print(f"Report: {r.run / 'manifest.json'}", flush=True)
