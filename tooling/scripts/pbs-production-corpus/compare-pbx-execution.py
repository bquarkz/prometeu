#!/usr/bin/env python3
"""Execute Java and Rust PBX from a completed Protobuf corpus under the same runtime."""

import argparse
import importlib.util
import json
from pathlib import Path
import shutil
import struct
import subprocess

spec = importlib.util.spec_from_file_location("corpus_runner", Path(__file__).with_name("run.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


def comparable(result):
    # PC and diagnostic text can differ across independently emitted programs.
    fault = result.get("fault") or {}
    if "fault" in fault:
        fault = fault["fault"] or {}
    state = result.get("state") or {}
    advance = result.get("advance") or {}
    return {
        "observedRuntime": result["observedRuntime"],
        "workerTerminated": result.get("workerTerminated"),
        "advance": advance,
        "boot": result.get("boot"),
        "state": {k: v for k, v in state.items() if k != "pc"},
        "fault": {k: v for k, v in fault.items() if k not in ("pc", "summary")},
    }


def byte_difference(left, right):
    offset = next((i for i, (a, b) in enumerate(zip(left, right)) if a != b), None)
    if offset is None and len(left) != len(right):
        offset = min(len(left), len(right))
    return {
        "identical": left == right,
        "javaLength": len(left),
        "rustLength": len(right),
        "firstDifferentOffset": offset,
    }


def sections(data):
    """Diagnostic PBX v0 directory reader; runtime remains the authoritative validator."""
    if len(data) < 32 or data[:7] != b"PBX\0\0\0\0":
        raise ValueError("Invalid or truncated PBX header")
    count = struct.unpack_from("<I", data, 8)[0]
    end = 32 + count * 12
    if end > len(data):
        raise ValueError("Truncated PBX directory")
    found = {}
    for i in range(count):
        kind, offset, length = struct.unpack_from("<III", data, 32 + i * 12)
        if kind in found or offset < end or offset + length > len(data):
            raise ValueError("Invalid PBX section bounds or duplicate")
        if length and any(
            size and offset < start + size and start < offset + length
            for start, size in (v[:2] for v in found.values())
        ):
            raise ValueError("Overlapping PBX sections")
        found[kind] = (offset, length, data[offset : offset + length])
    return found


def section_difference(left, right):
    a, b = sections(left), sections(right)
    return {
        str(kind): {
            "javaOffset": a[kind][0] if kind in a else None,
            "rustOffset": b[kind][0] if kind in b else None,
            "payload": byte_difference(a[kind][2], b[kind][2]) if kind in a and kind in b else None,
        }
        for kind in sorted(a.keys() | b.keys())
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("corpus-output", "rust-emitter", "runtime-headless", "output"):
        parser.add_argument("--" + option, required=True, type=Path)
    parser.add_argument(
        "--pbx-compare",
        type=Path,
        help="Optional authoritative PBX structural comparison executable",
    )
    args = parser.parse_args()
    corpus = args.corpus_output.resolve(strict=True)
    emitter = args.rust_emitter.resolve(strict=True)
    runtime = args.runtime_headless.resolve(strict=True)
    inspector = args.pbx_compare.resolve(strict=True) if args.pbx_compare else None
    output = args.output.resolve()
    if output.exists() or output == corpus or corpus in output.parents:
        parser.error("Output must be a new directory outside corpus evidence")
    summary = json.loads((corpus / "summary.json").read_text())
    if not summary.get("passed") or summary.get("executionCount") != 108:
        parser.error("A complete passing 108-execution corpus is required")
    entries = summary["execution"]
    if (
        len(entries) != 108
        or len({(e["origin"], e["caseId"], e["variant"]) for e in entries}) != 108
    ):
        parser.error("Corpus execution identities are incomplete or duplicated")
    output.mkdir(parents=True)
    runner.write(
        output / "provenance.json",
        {
            "corpusSummarySha256": runner.sha(corpus / "summary.json"),
            "emitter": str(emitter),
            "emitterSha256": runner.sha(emitter),
            "runtime": str(runtime),
            "runtimeSha256": runner.sha(runtime),
            "inspector": str(inspector) if inspector else None,
            "inspectorSha256": runner.sha(inspector) if inspector else None,
            "scriptSha256": runner.sha(__file__),
        },
    )
    results = []
    for entry in entries:
        origin, case, variant = (entry[k] for k in ("origin", "caseId", "variant"))
        artifact = corpus / "artifacts" / origin / case / variant
        java = corpus / "artifacts" / origin / case / "unoptimized"
        target = output / "cases" / origin / case / variant
        target.mkdir(parents=True)
        result = {"origin": origin, "caseId": case, "variant": variant, "passed": False}
        try:
            envelope = artifact / "irbackend.pb"
            result["envelopeSha256"] = runner.sha(envelope)
            result["javaPbxSha256"] = runner.sha(java / "program.pbx")
            for name in ("java", "rust"):
                cart = target / name
                cart.mkdir()
                shutil.copyfile(java / "manifest.json", cart / "manifest.json")
            shutil.copyfile(java / "program.pbx", target / "java/program.pbx")
            run = subprocess.run(
                [str(emitter), str(envelope), str(target / "rust/program.pbx")],
                capture_output=True,
                text=True,
                timeout=60,
            )
            result["emitter"] = {
                "exitCode": run.returncode,
                "stdout": run.stdout,
                "stderr": run.stderr,
            }
            if run.returncode:
                raise RuntimeError("Rust emitter failed")
            result["rustPbxSha256"] = runner.sha(target / "rust/program.pbx")
            result["byteComparison"] = byte_difference(
                (target / "java/program.pbx").read_bytes(),
                (target / "rust/program.pbx").read_bytes(),
            )
            result["sectionComparison"] = section_difference(
                (target / "java/program.pbx").read_bytes(),
                (target / "rust/program.pbx").read_bytes(),
            )
            if inspector:
                inspection = subprocess.run(
                    [
                        str(inspector),
                        str(target / "java/program.pbx"),
                        str(target / "rust/program.pbx"),
                    ],
                    capture_output=True,
                    text=True,
                    timeout=60,
                )
                result["structuralComparison"] = {
                    "exitCode": inspection.returncode,
                    "stderr": inspection.stderr,
                    "output": json.loads(inspection.stdout) if inspection.stdout else None,
                }
                if inspection.returncode:
                    raise RuntimeError("PBX structural inspector failed")
            for name in ("java", "rust"):
                result[name] = runner.execute(
                    runtime, str(target / name), target / (name + "-execution")
                )
            left, right = comparable(result["java"]), comparable(result["rust"])
            expected = json.loads((corpus / entry["report"]).read_text())["expectedRuntime"]
            result["expectedRuntime"] = expected
            result["comparison"] = {"java": left, "rust": right}
            result["passed"] = (
                left == right
                and left["observedRuntime"] == expected
                and left["workerTerminated"]
                and (
                    expected != "fault"
                    or (
                        left["fault"].get("kind") == "vm_trap"
                        and (left["fault"].get("trap") or {}).get("code") == 10
                    )
                )
            )
        except (OSError, ValueError, KeyError, subprocess.TimeoutExpired, RuntimeError) as error:
            result["error"] = str(error)
        runner.write(target / "result.json", result)
        results.append(
            {
                **{k: result[k] for k in ("origin", "caseId", "variant", "passed")},
                "report": str((target / "result.json").relative_to(output)),
            }
        )
        print(origin, case, variant, result["passed"], flush=True)
    passed = len(results) == 108 and all(r["passed"] for r in results)
    runner.write(
        output / "summary.json", {"count": len(results), "passed": passed, "results": results}
    )
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
