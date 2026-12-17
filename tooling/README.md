# Prometeu Tooling

`make -C tooling nuke` cleans the selected runtime's Cargo targets and the
selected Studio's Gradle builds and local caches. It also removes **all** data
under `tooling/build`, including run reports and development homes. It preserves
the orchestrator lock and refuses to run while another tooling command holds it.

The workspace entry point for preparing the environment and dispatching builds and
integration tests. Runtime and Studio own their product tests and fixtures;
Cargo and Gradle execute them there. This repository owns the dispatcher,
maintenance checks, cross-product conformance harnesses and qualification scripts.
Runtime and Studio CI
pipelines remain unit-only; this repository explicitly orchestrates integration.

## Quick start

`make -C tooling unit-tests-runtime` runs the Rust workspace library and binary
unit tests without requiring Java, Studio or coverage tools. Formatting, clippy,
native contract tests and coverage remain part of the full verification gate.
`unit-tests-studio` runs Studio's local JVM tests; native-dependent tests
are listed in `scripts/studio-unit.init.gradle` and run in `integration-tests`.
`unit-tests` runs both local suites; `tests` runs units and integration.
`coverage` measures both producers and `verify` remains the delivery gate.
Runtime coverage uses a separate instrumented target and runs in the runtime
checkout; reports are retained per run.

From this directory (or using `make -C /path/to/tooling`):

```sh
cp .env.example .env
# Set local paths / JAVA_HOME in .env when necessary.
make unit-tests
make verify
```

Python 3.9 or newer with the `venv` module is required. Test commands use this
checkout's `.venv` automatically; manual activation is unnecessary.
`make venv` can also prepare it explicitly. The runner and its tests use only the
Python standard library, so setup does not download third-party dependencies.
The environment is local and Git-ignored. Select its initial interpreter with
`make venv PYTHON=/path/to/python3` before the first run. For direct Python commands,
use `.venv/bin/python` or optionally run `source .venv/bin/activate`.

`verify` runs the runtime checks and tests, Studio tests, integration and both
coverage gates. It validates the required packer unit
report, JUnit results, consolidated XML/HTML and the existing coverage floors
(50% classes/methods/lines/instructions, 40% branches). It freezes unit coverage
before building and running headless integration. Unit and integration coverage
are kept separate.

Development and verification use the checkout's standard Cargo target. Set
`CARGO_TARGET_DIR` to change it; relative paths resolve from the selected runtime
checkout. Cargo and Gradle check source changes on preparation. Launches use
the Cargo binaries and Studio classpath directly; Studio preferences and local
settings persist under `build/dev/home` and are preserved by clean. The user's
installed `codex-acp` is linked there if no adapter is already present. Qualification evidence and reports
remain under `build/runs`.

| Command | Behavior |
| --- | --- |
| `make dev` | Prepares the local development runtime and Studio JARs without launching either application. |
| `make studio` / `make os` | Builds and launches Studio / the native runtime. `os` does not build Studio. |
| `make unit-tests-runtime` / `make unit-tests-studio` / `make unit-tests` | Run local producer unit tests, separately or together. |
| `make integration-tests` / `make tests` | Run native and cross-product integration, or units and integration together. |
| `make coverage` | Run producer coverage gates. |
| `make clean` | Runs Cargo clean and removes recognized legacy development caches, preserving home and reports. Refuses to run while the orchestrator is active. |
| `make build-runtime` | Builds the local native distribution and extracts its umbrella ZIP into the current run. |
| `make build-studio` | Runs `:prometeu-app:installDist`; snapshots the installation with bundled Java. |
| `make build` | Builds both products; does not run integration tests. |
| `make qualify-runtime` | Builds the runtime, then invokes the tooling native capacity qualifier against Studio's tests. |
| `make verify` | Prepares development artifacts, then runs producer unit quality gates, typed ROM cartridge builds and firmware checks, and headless integration. |

Dispatcher commands create their own run directory. Integration always prepares fresh
candidate installations; it does not pick up a manually copied debug runtime.
Explicit distribution builds run cargo-dist in a fresh workspace for each run. Their manifest records
the distribution archives, SDK files, extracted installation and their hashes.
Use the printed installation path when selecting a runtime in Studio. Run
`make qualify-runtime` to build and qualify a candidate, then publish an immutable
read-only copy under `tooling/installations/runtime/<sha256>` and atomically update
`tooling/installations/runtime/current`. This directory survives `make clean`.
The manifest records both paths. Alternatively run
`scripts/qualify.py` with the installation path to qualify an existing candidate.
Candidates are retained under the run directory; `make clean` preserves them.
Other build and integration commands do not update the current pointer; tooling
does not replace an existing user installation or modify Studio configuration.
The local mode produces target archives and checksums; it does not produce global
release artifacts.

Release publication is planned for tooling and is not implemented yet. The
runtime's cargo-dist configuration builds native artifacts without publishing them.

## Environment

`.env` is local and Git-ignored. `PROMETEU_ENV_FILE` selects a different file;
relative paths resolve from this tooling checkout. The file accepts literal
`KEY=VALUE`, optional quotes, `export`, blank lines and whole-line comments.
Shell commands, `$VARIABLE` expansion and inline comments are not evaluated.
Existing environment values override the file, including assignments supplied to
Make, for example:

```sh
make integration-tests PROMETEU_STUDIO_DIR="/workspace/Prometeu Studio"
PROMETEU_ENV_FILE=/workspace/integration.env make integration-tests
PROMETEU_DRY_RUN=1 make integration-tests
```

| Variable | Default / meaning |
| --- | --- |
| `PROMETEU_RUNTIME_DIR` | `../runtime` source checkout |
| `PROMETEU_STUDIO_DIR` | `../studio` source checkout |
| `PROMETEU_REPORTS_DIR` | `build/runs` |
| `PROMETEU_COMMAND_TIMEOUT` | `1800` seconds per command |
| `PROMETEU_RUNTIME_TARGET` | Local `rustc -vV` host; cross-target execution is rejected |
| `JAVA_HOME` | Optional JDK 25; its `bin` is prepended to the child PATH |
| `PROMETEU_DRY_RUN` | `1` prints a plan, creates no build/test processes and records `PLANNED`, never `PASSED` |
| `PROMETEU_STUDIO_ARGS` / `PROMETEU_OS_ARGS` | Arguments for `make studio` / `make os`; shell-style quotes group arguments without expansion or command execution. |

The development and launch commands use the same `.env`, checkout paths and
environment precedence as the dispatcher. Arguments may also be supplied as
`PROMETEU_STUDIO_ARGS='...' make studio` or `PROMETEU_OS_ARGS='...' make os`.
The OS starts in the tooling directory, so setting
`PROMETEU_OS_ARGS=--games-root ../runtime/test-cartridges` in `.env` shows the
packaged Dummy Boy and Stress Console test cartridges in its library. Without
that setting the default library may be empty. Use an absolute path for a
cartridge collection outside this workspace.

Other inherited/local variables are passed to producer commands. The runner does
not dump the environment into reports. `HOME` and `CODEX_HOME` remain inherited.
Integration sets the Java headless flag according to the selected mode while
preserving other `JAVA_TOOL_OPTIONS`. The first dispatcher targets POSIX hosts
(macOS/Linux); the current producer scripts require bash. Desktop presence on
macOS is confirmed by the actual JavaFX tests, not inferred from `DISPLAY`.

## Selected integration suites

The first slice calls existing producer entry points. It does not claim to run
every integration-tagged test in the workspace.

* Shared preparation runs the existing PBS/backend conformance tests through an
  additive Gradle init script to regenerate the runtime's compiler corpus.
* Headless runs `make test-integration`, the packaged CLI `automation_process`
  suite including its installed-only cases, and `make test-debugger-socket`.
  Cargo's ordinary harnesses use their own test-profile binaries; installed-only
  cases consume the recorded release candidate. Counts from these invocations
  may overlap and must not be added as unique scenarios.
* Studio headless calls `headlessProcessTest`, `memcardProcessTest`,
  `assetCapacityProcessTest`, and `studioPlayProcessTest` with explicit release
  installation and native host paths. Its visual evidence pilot uses a disposable
  copy of Studio's `test-projects/pong`; no external game or port checkout is required.
* Desktop calls `studioPlayDesktopTest`, `headlessMcpDesktopTest` and
  `installedConnectorTest`. The connector consumes the recorded Studio candidate.

Editor desktop checks, legacy authoring windows, physical audio, performance/soak and
other optional suites are outside this slice. Their test code and fixtures remain
in the producers. Versioning, PMC export, automatic commits and pushes are outside
this slice.

## Additional maintenance and conformance checks

Graphics measurements use the current fixed native target, without a resolution
selector. From this checkout:

```bash
python3 scripts/graphics-measure.py --output build/graphics/uniform
python3 scripts/graphics-measure.py --mixed --output build/graphics/mixed
python3 scripts/graphics-measure.py --cartridge ../runtime/test-cartridges/dummy-boy --output build/graphics/headless
```

Each invocation builds its release example unless `--no-build` is supplied and
writes JSON/CSV with source state, environment, timings, buffer/allocation data
where instrumented, and the measured process's peak RSS. These are unpaced
controlled/headless measurements, not physical display or handheld qualification.
The native host's opt-in API/worker diagnostics are described in
[`graphics-measurement.md`](../runtime/docs/vm-arch/graphics-measurement.md).

Maintained workspace tools are grouped under this repository's `scripts/`.
Studio's former VS Code extension has been retired:

| Directory | Purpose |
| --- | --- |
| `scripts/documentation` | Check Markdown links and anchors for an explicit repository root or selected collections. |
| `scripts/runtime-catalog` | Print shared catalog hashes and verify parity with the runtime exporter. |
| [scripts/pbx-conformance](scripts/pbx-conformance/README.md) | Compile and execute the Rust PBX/VM conformance harness against generated Studio fixtures. |
| [scripts/pbs-production-corpus](scripts/pbs-production-corpus/README.md) | Qualify PBS source cases and installed authoring contracts using the Java probe and actual headless runtime. |

For example, from the tooling checkout after `make venv`:

```sh
.venv/bin/python scripts/documentation/verify.py --root ../studio
.venv/bin/python scripts/runtime-catalog/verify.py --studio ../studio --runtime ../runtime
.venv/bin/python scripts/pbx-conformance/run.py --studio ../studio --runtime ../runtime --math-only
```

For the current workspace documentation collections and installed PBS page checks, see the [documentation index](../docs/README.md#check-documentation-links). The unrestricted Studio scan above also reports historical records.

The conformance READMEs document fixture preparation and the complete matrices.
These checks remain explicit opt-in invocations; the `verify` suite selection is
unchanged. Documentation failures and catalog parity mismatches fail the
corresponding check. No existing validation is skipped to make relocation pass.

## Qualification, reports and failures

Before managed integration, the dispatcher calls this repository's
`scripts/qualify.py` with explicit `--studio` and `--runtime` paths. The script runs
Studio's native 16/17 tests and captures their evidence. Its Python unit tests live
in `tests/test_qualify.py`; the Java integration tests and fixtures remain in Studio.
The qualifier writes generated records into the run's ignored
`qualification-resources` directory. The dispatcher checks the evidence and
artifact hashes and retains the records with the run. Studio checks the selected
runtime's product version independently of this evidence. `make build` alone
does not run qualification.

Each `build/runs/<timestamp-id>/manifest.json` records commands, exit codes,
durations, source HEAD/dirty fingerprints, the native archive/executable hashes,
and the Studio installation file hashes. Stage logs and current integration
JUnit XML/HTML stay with that run. The init script only adjusts the invoked
integration tasks, forces fresh execution and redirects their reports; it does
not change producer build files or unit test selection.

A nonzero command, timeout, missing JUnit suite, skipped requested Java tests or
empty Rust harness fails the run. Downstream stages do not execute after failure.
Earlier logs/partial reports remain available. An interruption/timeout terminates
the command's owned POSIX process group; termination never selects processes by
name. Only one dispatcher can own this tooling checkout at a time. Do not launch
independent builds/coverage cleaners in the same producer checkouts concurrently.
The manifest status is authoritative; a successful compile alone is not a passing
integration run.

Read the workspace [engineering instructions](../AGENTS.md) before making changes.
