#!/usr/bin/env python3
"""Fresh-process production builds of a real project with the Rust backend."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import random
import shutil
import statistics
import subprocess
import tempfile
import time


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for arg in ("project", "java", "javac", "rust-backend", "output"):
        p.add_argument("--" + arg, type=Path, required=True)
    p.add_argument("--classpath", required=True, help="Candidate Studio classes and dependencies, separated by the platform classpath separator")
    p.add_argument("--samples", type=int, default=10)
    p.add_argument("--warmups", type=int, default=2)
    p.add_argument("--seed", type=int, default=1234)
    args = p.parse_args()
    if args.samples < 1 or args.warmups < 0:
        p.error("samples must be positive and warmups nonnegative")
    project, java, javac, rust = [x.resolve(strict=True) for x in (args.project, args.java, args.javac, args.rust_backend)]
    output = args.output.resolve()
    if output.exists() or output == project or project in output.parents:
        p.error("output must be a new directory outside the project")
    entries = [Path(x).resolve(strict=True) for x in args.classpath.split(os.pathsep)]
    cp = os.pathsep.join(map(str, entries))
    output.mkdir(parents=True)
    probe = Path(__file__).with_name("PbsBackendTimingProbe.java")
    results = []
    rng = random.Random(args.seed)
    with tempfile.TemporaryDirectory(prefix="pbs-build-benchmark-") as tmp:
        scratch = Path(tmp)
        classes = scratch / "classes"
        classes.mkdir()
        subprocess.run([str(javac), "-proc:none", "-cp", cp, "-d", str(classes), str(probe)], check=True)
        for iteration in range(args.warmups + args.samples):
            order = ["rust"]
            rng.shuffle(order)
            for backend in order:
                root = scratch / f"{iteration}-{backend}"
                shutil.copytree(project, root, ignore=shutil.ignore_patterns(".git", "build", ".gradle"))
                artifact = output / f"{iteration}-{backend}.pbx"
                command = [str(java), "-cp", str(classes) + os.pathsep + cp, "PbsBackendTimingProbe", str(root), backend, str(rust), str(artifact)]
                start = time.monotonic_ns()
                proc = subprocess.run(command, capture_output=True, text=True, timeout=120)
                elapsed = time.monotonic_ns() - start
                if proc.returncode or not artifact.is_file():
                    raise RuntimeError(f"{backend} build failed: {proc.stderr}\n{proc.stdout}")
                build_ns, serialize_ns, process_ns, retrieve_ns = map(int, proc.stdout.split())
                results.append({"serializeNs": serialize_ns, "backendProcessNs": process_ns, "retrieveNs": retrieve_ns, "iteration": iteration, "backend": backend, "warmup": iteration < args.warmups,
                                "processNs": elapsed, "buildNs": build_ns,
                                "pbxBytes": artifact.stat().st_size, "pbxSha256": sha(artifact), "stderr": proc.stderr})
    files = {str(path.relative_to(project)): sha(path) for path in sorted(project.rglob('*')) if path.is_file() and not any(part in ('.git', 'build', '.gradle') for part in path.relative_to(project).parts)}
    summary = {backend: {metric: statistics.median(r[metric] for r in results if r['backend'] == backend and not r['warmup']) for metric in ('processNs', 'buildNs', 'pbxBytes')} for backend in ('rust',)}
    report = {"schemaVersion": 1, "project": str(project), "projectFilesSha256": files,
              "platform": platform.platform(), "java": str(java), "javaSha256": sha(java),
              "rustBackend": str(rust), "rustBackendSha256": sha(rust), "classpath": [str(e) for e in entries],
              "classpathFileSha256": {str(f): sha(f) for e in entries for f in ([e] if e.is_file() else sorted(e.rglob("*.class")))},
              "probeSha256": sha(probe), "runnerSha256": sha(Path(__file__)), "seed": args.seed,
              "samples": args.samples, "warmups": args.warmups, "summary": summary, "results": results}
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
