"""Explicit provider check; ordinary Studio compilation does not invoke this tool."""

import argparse
import hashlib
import pathlib
import platform
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--studio", type=pathlib.Path, required=True)
    parser.add_argument("--runtime", type=pathlib.Path, required=True)
    args = parser.parse_args()
    studio = args.studio.resolve(strict=True)
    properties = dict(
        line.split("=", 1)
        for line in (studio / "docs/vm-arch/runtime-catalog.properties").read_text().splitlines()
        if line
    )
    runtime = args.runtime.resolve(strict=True)
    if studio.parent != runtime.parent:
        raise SystemExit("Studio and runtime must be in the same workspace")
    catalog = runtime.parent / "docs/specs"
    for name in ("INTRINSICS.csv", "BUILTIN_CONSTANTS.csv"):
        digest = hashlib.sha256((catalog / name).read_bytes()).hexdigest()
        print(f"CATALOG {name} sha256={digest}", flush=True)
    print(
        f"Historical provider {properties['runtime.revision']}; {platform.platform()}; "
        "Cargo test profile, default features",
        flush=True,
    )
    with tempfile.TemporaryDirectory(prefix="studio-catalog-provider-") as target:
        subprocess.run(
            [
                "cargo",
                "test",
                "--locked",
                "--offline",
                "--target-dir",
                target,
                "-p",
                "prometeu-vm",
                "--test",
                "numeric_contract",
                "exported_artifacts_match_the_single_runtime_catalog",
                "--",
                "--exact",
            ],
            cwd=runtime,
            check=True,
        )


if __name__ == "__main__":
    main()
