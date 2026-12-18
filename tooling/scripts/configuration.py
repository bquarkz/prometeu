"""Configuration and literal environment loading for tooling commands."""

import os
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]


class Failure(RuntimeError):
    pass


def load_environment(root, inherited):
    """Literal dotenv data, never sourced/evaluated by a shell. Inherited values win."""
    file = Path(inherited.get("PROMETEU_ENV_FILE", ".env"))
    if not file.is_absolute():
        file = root / file
    values = {}
    if file.exists():
        for number, line in enumerate(file.read_text(encoding="utf-8").splitlines(), 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("export "):
                line = line[7:].lstrip()
            key, separator, value = line.partition("=")
            key, value = key.strip(), value.strip()
            if not separator or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key):
                raise Failure(f"Invalid environment assignment at {file}:{number}")
            if key in ("HOME", "CODEX_HOME"):
                raise Failure(f"{key} must remain inherited; configure test-specific paths instead")
            if value.startswith(("'", '"')):
                if len(value) < 2 or value[-1] != value[0]:
                    raise Failure(f"Unclosed quoted value at {file}:{number}")
                value = value[1:-1]
            values[key] = value
    elif "PROMETEU_ENV_FILE" in inherited:
        raise Failure(f"Configured environment file does not exist: {file}")
    values.update(inherited)
    return values


def java_version(output):
    # java may echo JAVA_TOOL_OPTIONS before its version; retain only the version
    # line, and never mistake a user-supplied option for the actual JDK version.
    match = re.search(r'^(?:openjdk|java) version "25(?:\.[^"\n]*|)"[^\n]*', output, re.M)
    if match is None:
        raise Failure("Studio requires Java 25; set JAVA_HOME to a JDK 25 installation")
    return match.group(0)


class Configuration:
    def __init__(self, root=ROOT, inherited=None):
        self.root = Path(root).resolve()
        self.env = load_environment(self.root, dict(os.environ if inherited is None else inherited))
        self.runtime = self.path("PROMETEU_RUNTIME_DIR", "../runtime")
        self.studio = self.path("PROMETEU_STUDIO_DIR", "../studio")
        self.reports = self.path("PROMETEU_REPORTS_DIR", "build/runs")
        try:
            self.timeout = int(self.env.get("PROMETEU_COMMAND_TIMEOUT", "1800"))
            if self.timeout <= 0:
                raise ValueError()
        except ValueError:
            raise Failure("PROMETEU_COMMAND_TIMEOUT must be a positive number of seconds")
        self.target = self.env.get("PROMETEU_RUNTIME_TARGET", "")
        self.dry = self.env.get("PROMETEU_DRY_RUN", "0") == "1"
        if self.env.get("JAVA_HOME"):
            java = Path(self.env["JAVA_HOME"]) / "bin"
            self.env["PATH"] = str(java) + os.pathsep + self.env.get("PATH", "")

    def path(self, key, default):
        path = Path(self.env.get(key, default))
        return (path if path.is_absolute() else self.root / path).resolve()
