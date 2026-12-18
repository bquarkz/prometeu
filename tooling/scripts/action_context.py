"""Shared execution context for individual Make actions."""

from contextlib import contextmanager
import os
import sys

from configuration import Configuration, Failure
from run import Runner


@contextmanager
def action():
    runner = None
    try:
        config = Configuration()
        target = os.environ["PROMETEU_WORKFLOW"]
        if target in (
            "verify",
            "tests",
            "integration-tests",
            "integration-tests-project",
            "desktop-tests",
            "coverage",
        ):
            config.env["ORG_GRADLE_PROJECT_prometeuDevVersion"] = "true"
        runner = Runner(config, target, os.environ["PROMETEU_RUN_DIR"])
        yield runner
        runner.save()
    except KeyboardInterrupt:
        if runner:
            runner.cancel()
            runner.manifest["status"] = "FAILED"
            runner.manifest["error"] = "Interrupted"
            runner.save()
        raise SystemExit(130)
    except Exception as error:
        if runner:
            runner.manifest["status"] = "FAILED"
            runner.manifest["error"] = str(error)
            runner.save()
        print(f"Tooling action failed: {error}", file=sys.stderr)
        raise SystemExit(1)
