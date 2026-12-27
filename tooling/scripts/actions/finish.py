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
        r.manifest["status"] = "PASSED"
        quality_report.generate(r.run, r.c.studio, r.manifest)
        r.manifest["qualityReport"] = str(r.run / "index.html")
    if "sourcesBefore" in r.manifest:
        paths = {"runtime": r.c.runtime, "studio": r.c.studio}
        r.manifest["sourcesAfter"] = {
            name: r.snapshot_source(paths[name]) for name in r.manifest["sourcesBefore"]
        }
    r.manifest["status"] = "PLANNED" if r.c.dry else "PASSED"
    r.save()
    if r.target == "verify":
        print(f"VERIFY: {r.manifest['status']}", flush=True)
        if not r.c.dry:
            overall = quality_report.overall_coverage(quality_report.coverage_counts(r.run))
            if overall is None:
                print("Overall unit line coverage (Runtime + Studio): unavailable", flush=True)
            else:
                covered, total = overall
                print(
                    f"Overall unit line coverage (Runtime + Studio): {covered * 100 / total:.2f}% ({covered}/{total})",
                    flush=True,
                )
            print(f"HTML report: {r.run / 'index.html'}", flush=True)
    print(f"Report: {r.run / 'manifest.json'}", flush=True)
