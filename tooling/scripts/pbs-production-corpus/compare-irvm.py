#!/usr/bin/env python3
"""Compare Rust lowering with the corpus's Java unoptimized IRVM projections."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def difference(a, b, path="$."):
    if type(a) is not type(b):
        return {"path": path, "javaType": type(a).__name__, "rustType": type(b).__name__}
    if isinstance(a, dict):
        if a.keys() != b.keys():
            return {"path": path, "javaKeys": sorted(a), "rustKeys": sorted(b)}
        for key in a:
            if result := difference(a[key], b[key], path + key + "."):
                return result
    elif isinstance(a, list):
        if len(a) != len(b):
            return {"path": path, "javaLength": len(a), "rustLength": len(b)}
        for index, (left, right) in enumerate(zip(a, b)):
            if result := difference(left, right, f"{path}[{index}]."):
                return result
    elif a != b:
        return {"path": path, "java": a, "rust": b}
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus-output", type=Path, required=True)
    parser.add_argument("--rust-example", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    corpus = args.corpus_output.resolve(strict=True)
    binary = args.rust_example.resolve(strict=True)
    output = args.output.resolve()
    if output.exists():
        parser.error("Output must be a new file")
    summary = json.loads((corpus / "summary.json").read_text())
    if not summary.get("passed"):
        parser.error("Corpus qualification did not pass")
    payloads = sorted((corpus / "artifacts").rglob("irbackend.pb"))
    if len(payloads) != summary["executionCount"]:
        parser.error("Missing or extra protobuf corpus payloads")
    results = []
    for payload in payloads:
        projection = payload.with_name("irvm.json")
        name = str(payload.relative_to(corpus))
        try:
            java = json.loads(projection.read_text())
            run = subprocess.run(
                [str(binary), str(payload)], capture_output=True, text=True, timeout=30
            )
            if run.returncode:
                results.append({"case": name, "passed": False, "error": run.stderr[-4000:]})
                continue
            mismatch = difference(java, json.loads(run.stdout))
            results.append({"case": name, "passed": mismatch is None, "difference": mismatch})
        except (OSError, ValueError, subprocess.TimeoutExpired) as error:
            results.append({"case": name, "passed": False, "error": str(error)})
    failures = [r for r in results if not r["passed"]]
    report = {
        "passed": not failures and len(results) == len(payloads),
        "comparisons": len(results),
        "failures": failures,
        "rustExampleSha256": hashlib.sha256(binary.read_bytes()).hexdigest(),
        "corpusSummarySha256": hashlib.sha256((corpus / "summary.json").read_bytes()).hexdigest(),
        "results": results,
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    print(
        f"Compared {len(results)} Java/Rust unoptimized IRVM projections; failures={len(failures)}"
    )
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
