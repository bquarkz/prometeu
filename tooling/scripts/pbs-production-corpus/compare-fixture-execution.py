#!/usr/bin/env python3
"""Compare execution of exporter fixture PBXs using an existing corpus manifest."""

import argparse
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(filename))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


runner = load("runner", "run.py")
comparison = load("comparison", "compare-pbx-execution.py")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("fixtures", "manifest", "emitter", "runtime-headless", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    fixtures = args.fixtures.resolve(strict=True)
    manifest = args.manifest.resolve(strict=True)
    emitter = args.emitter.resolve(strict=True)
    runtime = args.runtime_headless.resolve(strict=True)
    output = args.output.resolve()
    if output.exists():
        parser.error("Output must be a new directory")
    payloads = sorted(fixtures.glob("*.pb"))
    if not payloads or any(not p.with_suffix(".pb.pbx").is_file() for p in payloads):
        parser.error("Every fixture must have a Java-produced PBX")
    output.mkdir(parents=True)
    runner.write(
        output / "provenance.json",
        {
            "manifestSha256": runner.sha(manifest),
            "emitterSha256": runner.sha(emitter),
            "runtimeSha256": runner.sha(runtime),
            "scriptSha256": runner.sha(__file__),
        },
    )
    results = []
    for payload in payloads:
        directory = output / payload.stem
        directory.mkdir()
        item = {
            "fixture": payload.stem,
            "envelopeSha256": runner.sha(payload),
            "javaPbxSha256": runner.sha(payload.with_suffix(".pb.pbx")),
        }
        try:
            for name in ("java", "rust"):
                cart = directory / name
                cart.mkdir()
                shutil.copyfile(manifest, cart / "manifest.json")
            shutil.copyfile(payload.with_suffix(".pb.pbx"), directory / "java/program.pbx")
            emit = subprocess.run(
                [str(emitter), str(payload), str(directory / "rust/program.pbx")],
                capture_output=True,
                text=True,
                timeout=60,
            )
            item["emitter"] = {
                "exitCode": emit.returncode,
                "stdout": emit.stdout,
                "stderr": emit.stderr,
            }
            if emit.returncode:
                raise RuntimeError("Emitter failed")
            item["rustPbxSha256"] = runner.sha(directory / "rust/program.pbx")
            for name in ("java", "rust"):
                item[name] = runner.execute(
                    runtime, str(directory / name), directory / (name + "-execution")
                )
            a, b = comparison.comparable(item["java"]), comparison.comparable(item["rust"])
            item["comparison"] = {"java": a, "rust": b}
            item["observationsEqual"] = a == b and item["java"].get("exception") == item[
                "rust"
            ].get("exception")
            item["bothObserved"] = all(
                item[name]["observedRuntime"] != "infrastructure_failure"
                for name in ("java", "rust")
            )
            item["bothCompleted"] = (
                a["observedRuntime"] == b["observedRuntime"] == "passed"
                and a["workerTerminated"]
                and b["workerTerminated"]
            )

            # This admission fixture deliberately names an unavailable host import.
            def expected_unavailable(name):
                messages = item[name].get("transcript", [])
                for entry in messages:
                    error = entry.get("message", {}).get("error", {})
                    binding = (
                        error.get("details", {})
                        .get("fault", {})
                        .get("initError", {})
                        .get("binding", {})
                    )
                    if binding == {
                        "module": "gfx2d",
                        "name": "draw_pixel",
                        "version": 1,
                        "reason": "unknown_syscall",
                    }:
                        return True
                return False

            item["expectedUnavailable"] = payload.stem == "calls-traps" and all(
                expected_unavailable(name) for name in ("java", "rust")
            )
        except (OSError, ValueError, KeyError, RuntimeError, subprocess.TimeoutExpired) as error:
            item["error"] = str(error)
            item["observationsEqual"] = False
            item["bothCompleted"] = False
            item["bothObserved"] = False
            item["expectedUnavailable"] = False
        runner.write(directory / "result.json", item)
        results.append(
            {
                k: item[k]
                for k in (
                    "fixture",
                    "observationsEqual",
                    "bothObserved",
                    "bothCompleted",
                    "expectedUnavailable",
                )
            }
        )
        print(
            item["fixture"],
            item.get("java", {}).get("observedRuntime"),
            item.get("rust", {}).get("observedRuntime"),
            item["observationsEqual"],
            flush=True,
        )
    runner.write(output / "summary.json", {"count": len(results), "results": results})
    return (
        0
        if all(
            x["observationsEqual"] and (x["bothObserved"] or x["expectedUnavailable"])
            for x in results
        )
        else 1
    )


if __name__ == "__main__":
    raise SystemExit(main())
