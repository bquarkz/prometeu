#!/usr/bin/env python3
"""Shared context and domain operations used by Make actions."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from runner_shared import *
from runner_base import RunnerBase
from runner_build import RunnerBuild
from runner_tests import RunnerTests
from runner_integration import RunnerIntegration


class Runner(RunnerBase, RunnerBuild, RunnerTests, RunnerIntegration):
    pass
