#!/usr/bin/env python3
"""Prepare the environment and dispatch producer-owned builds and test suites."""

import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import uuid
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
import quality_report
from process import run_step
from configuration import Configuration, Failure, java_version, load_environment
from evidence import (
    digest,
    extract_runtime,
    junit_summary,
    require_runtime_executables,
    rust_summary,
    tree_identity,
    validate_distribution,
    validate_scene_evidence,
)

ROOT = Path(__file__).resolve().parents[1]
BINARIES = ("prometeu", "prometeu-runtime", "prometeu-headless")
RUNTIME_PACKAGES = (
    "prometeu-cli",
    "prometeu-host-desktop-winit",
    "pbxgen-dummy-boy",
    "pbxgen-stress",
)
# headlessProcessTest runs once in installed-pbx-producers, before PBX conformance.
HEADLESS_PROCESS_SUITES = (
    "p.studio.app.runtime.HeadlessInstalledRuntimeTest",
    "p.studio.app.runtime.GuestTestsInstalledRuntimeTest",
    "p.studio.app.runtime.HeadlessTaskIntegrationTest",
    "p.studio.app.runtime.PongSceneInstalledRuntimeTest",
    "p.studio.app.runtime.PongPrefabLifecycleRuntimeTest",
    "p.studio.app.runtime.PbsArenaLifecycleInstalledRuntimeTest",
    "p.studio.app.animation.AnimationInstalledRuntimeTest",
    "p.studio.app.animation.BeaconWorkshopInstalledRuntimeTest",
    "p.studio.app.packer.NativePackInstalledTest",
)
HEADLESS_TASKS = ("memcardProcessTest", "assetCapacityProcessTest", "sceneAbiQualificationTest")
HEADLESS_SUITES = tuple(
    "p.studio.app.runtime." + name
    for name in (
        "MemcardInstalledRuntimeTest",
        "AssetCapacityInstalledRuntimeTest",
        "AssetManagedBuildInstalledRuntimeTest",
        "SceneAbiQualificationTest",
    )
) + ("p.studio.app.assets.GlyphBanksRuntimeTest", "p.studio.app.assets.TilemapLoadingRuntimeTest")
PLAY_SUITES = (
    "p.integration.PlaySpec",
    "p.integration.ScenePlaySpec",
    "p.integration.PlayScenariosSpec",
    "p.studio.app.runtime.studio.PlayProcessSpec",
)
TARGETS = (
    "build",
    "build-runtime",
    "build-studio",
    "qualify-runtime",
    "verify",
    "unit-tests-runtime",
    "unit-tests-studio",
    "unit-tests",
    "integration-tests",
    "integration-tests-project",
    "desktop-tests",
    "tests",
    "coverage",
)
