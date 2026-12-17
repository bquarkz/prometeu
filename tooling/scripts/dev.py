#!/usr/bin/env python3
"""Build local runtime executables and launch Studio from its Gradle classpath."""
import os
import json
from pathlib import Path
import shutil
import subprocess
import sys

root = Path(__file__).resolve().parents[2]
output = root / "tooling" / "build" / "dev"
checkout = root / "runtime"
target = Path(os.environ.get("CARGO_TARGET_DIR") or "target")
target = (target if target.is_absolute() else checkout / target).resolve()
runtime = output / "runtime"
home = output / "home"
env = os.environ.copy()
env["CARGO_TARGET_DIR"] = str(target)
subprocess.run(["cargo", "build", "--release", "-p", "prometeu-cli", "--bins",
                "--features", "studio-frame-profile,dev-version"], cwd=checkout, env=env, check=True)
runtime.mkdir(parents=True, exist_ok=True)
suffix = ".exe" if os.name == "nt" else ""
for name in ("prometeu", "prometeu-runtime", "prometeu-headless"):
    shutil.copy2(target / "release" / (name + suffix), runtime / (name + suffix))
settings = home / ".prometeu-studio" / "runtime-settings.json"
settings.parent.mkdir(parents=True, exist_ok=True)
settings.write_text(json.dumps({"runtimePath": str(runtime)}) + "\n", encoding="utf-8")
gradle = "gradlew.bat" if os.name == "nt" else "./gradlew"
subprocess.run([gradle, ":prometeu-app:run", "-PprometeuDevVersion=true", "-PprometeuDevHome=" + str(home),
                *sys.argv[1:]], cwd=root / "studio", env=env, check=True)
