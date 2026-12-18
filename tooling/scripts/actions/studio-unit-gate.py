#!/usr/bin/env python3
"""Run one tooling action."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from action_context import action

with action() as r:
    r.clear_studio_unit_evidence()
    r.studio_unit_gate()
