#!/usr/bin/env python3
"""Run one tooling action."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from action_context import action

with action() as r:
    r.doctor()
    if r.target in ("build", "build-runtime", "build-studio", "qualify-runtime"):
        r.manifest["sourcesBefore"] = {
            name: r.snapshot_source(path)
            for name, path in (("runtime", r.c.runtime), ("studio", r.c.studio))
        }
        r.manifest["toolingSource"] = r.snapshot_source(r.c.root)
