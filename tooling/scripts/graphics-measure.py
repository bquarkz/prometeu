#!/usr/bin/env python3
"""Build and measure the current native graphics contract; never selects a resolution."""
import argparse
import csv
import json
import os
from pathlib import Path
import platform
import signal
import subprocess
import sys
import tempfile
import time


def terminate_process_group(child, grace_seconds=5):
    """Stop a timed-out measurement, including children, without an unbounded wait."""
    try:
        os.killpg(child.pid, signal.SIGTERM)
    except ProcessLookupError:
        pass
    try:
        child.wait(timeout=grace_seconds)
    except subprocess.TimeoutExpired:
        pass
    # The leader may have exited while descendants ignored SIGTERM. Signal the
    # group even in that case; waiting for the leader alone cannot detect them.
    try:
        os.killpg(child.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass
    child.wait(timeout=grace_seconds)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, default=Path(__file__).resolve().parents[2] / "runtime")
    parser.add_argument("--output", type=Path, required=True, help="Output prefix for JSON/CSV")
    parser.add_argument("--frames", type=int, default=600)
    parser.add_argument("--mixed", action="store_true", help="8/16/32/8 layers instead of four 16px layers")
    parser.add_argument("--incremental", action="store_true", help="Apply resolver refresh requests instead of full cache materialization")
    parser.add_argument("--no-tilemap", action="store_true", help="Render the same sprites without a tilemap")
    parser.add_argument("--verify", action="store_true", help="Compare every incremental frame with full materialization; diagnostic only")
    parser.add_argument("--cartridge", type=Path, help="Measure real unpaced headless VM instead of controlled raster")
    parser.add_argument("--no-build", action="store_true")
    args = parser.parse_args()
    if args.frames <= 0:
        parser.error("--frames must be positive")
    if args.cartridge and (args.mixed or args.incremental or args.no_tilemap or args.verify):
        parser.error("controlled raster options cannot be used with --cartridge")
    if args.incremental and args.no_tilemap:
        parser.error("--incremental requires a tilemap")
    if args.verify and not args.incremental:
        parser.error("--verify requires --incremental")
    runtime = args.runtime.resolve(strict=True)
    example = "graphics_headless_measure" if args.cartridge else "graphics_measure"
    package = "prometeu-host-headless" if args.cartridge else "prometeu-drivers"
    if not args.no_build:
        subprocess.run(["cargo", "build", "--release", "-p", package, "--example", example], cwd=runtime, check=True)
    command = [str(runtime / "target/release/examples" / example)]
    if args.cartridge:
        command.append(str(args.cartridge.resolve(strict=True)))
    command.append(str(args.frames))
    if args.mixed:
        command.append("mixed")
    if args.incremental:
        command.append("incremental")
    if args.no_tilemap:
        command.append("no-tilemap")
    if args.verify:
        command.append("verify")
    # wait4 returns usage of this exact process, not compiler/other child peaks.
    started = time.monotonic()
    with tempfile.TemporaryFile() as output_file:
        child = subprocess.Popen(command, cwd=runtime, stdout=output_file, start_new_session=True)
        try:
            while True:
                pid, status, usage = os.wait4(child.pid, os.WNOHANG)
                if pid:
                    child.returncode = os.waitstatus_to_exitcode(status)
                    break
                if time.monotonic() - started > 120:
                    terminate_process_group(child)
                    raise RuntimeError("measurement timed out; no successful report published")
                time.sleep(0.02)
            output_file.seek(0)
            output = output_file.read().decode()
        finally:
            if child.poll() is None:
                terminate_process_group(child)
    if child.returncode:
        raise subprocess.CalledProcessError(child.returncode, command)
    report = json.loads(output)
    report["environment"] = {"system": platform.platform(), "machine": platform.machine(),
        "python": platform.python_version(), "profile": "release", "command": command,
        "source_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=runtime, text=True).strip(),
        "source_status": subprocess.check_output(["git", "status", "--porcelain"], cwd=runtime, text=True),
        "wall_seconds": time.monotonic()-started}
    report["peak_resident_bytes"] = usage.ru_maxrss if sys.platform == "darwin" else usage.ru_maxrss * 1024
    report["user_cpu_seconds"] = usage.ru_utime
    report["system_cpu_seconds"] = usage.ru_stime
    prefix = args.output.resolve()
    prefix.parent.mkdir(parents=True, exist_ok=True)
    prefix.with_suffix(".json").write_text(json.dumps(report, indent=2)+"\n")
    with prefix.with_suffix(".csv").open("w", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["stage", "mean_us", "p50_us", "p95_us", "p99_us", "max_us", "over_60hz_budget"])
        for stage, values in report.items():
            if isinstance(values, dict) and "mean_us" in values:
                writer.writerow([stage] + [values.get(k, "") for k in ["mean_us", "p50_us", "p95_us", "p99_us", "max_us", "over_60hz_budget"]])
    print(prefix.with_suffix(".json"))


if __name__ == "__main__":
    main()
