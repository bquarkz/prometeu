# Coverage domains

Function: repository coverage ownership and CI operations.


Coverage domains assign crate source code to a responsible area. Unit,
integration and cross-layer tests keep their Cargo targets and contribute to
the domains containing the implementation they exercise. Test files do not
need to move into domain directories.

The authorities are
[runtime-edge-coverage-domains.json](../../files/config/runtime-edge-coverage-domains.json),
[the ownership auditor](../../scripts/audit-coverage-domains.py) and
[the evidence/gate helper](../../scripts/coverage-domain-evidence.sh).
The configuration retains its original runtime-edge filename and includes
the core workspace responsibilities as well.

## Ownership

Every Rust file under a repository crate src tree has exactly one owner.
Inclusive paths use repository-relative prefixes; optional exclude_paths
use the same semantics and win within their domain. A file without a domain
or with two domains fails the ownership audit. Sources with no executable
LLVM lines still need an owner.

| Domain | Source responsibility |
| --- | --- |
| system/os | OS facades, process and task services |
| system/runtime | System-side VM lifecycle, scheduling and render integration |
| system/fs | Runtime filesystem, memcard.rs and the complete memcard/ module tree |
| system/programs | Resident system programs |
| system/core | Remaining system sources, excluding the four specialized owners |
| asset/bank | HAL asset/cartridge prefixes, driver asset.rs and the complete driver asset/ module tree |
| firmware | Firmware state and transitions |
| host-dependent | Desktop host and shared host raster acceleration |
| host/headless | Headless host and automation implementation |
| vm/core | VM execution, values, heap, verifier, admission, intrinsics and math |
| bytecode | PBX/Registry encodings, ISA, assembler, decoder and binary admission |
| hal/core | HAL contracts and helpers, excluding existing asset/bank ownership |
| drivers/core | Peripheral/render implementations, excluding the asset driver |
| tooling | CLI and dummy/stress PBX producers |
| dev/test-support | Shared test-program construction and development infrastructure source stubs |

Existing specialized paths retain their original ownership.
Both module entry files and sibling module directories need explicit prefixes.
Memcard and asset-driver descendants, including future nested modules, retain
their specialized owner even when absent from the coverage report or reporting
zero executable lines. The corresponding residual exclusions cover both forms.
Residual domains use broad crate source prefixes with explicit exclusions,
so a new module inherits the appropriate owner. A new crate or conflicting
prefix must be assigned before the ownership audit can pass.

## How test suites contribute

The current repository pipeline executes and measures only library/binary unit
tests (`--lib --bins`). Integration targets under `tests/`, debugger socket tests,
installed qualification and physical-device checks are excluded. Selected suites
are orchestrated by `../tooling`; their tests and fixtures stay in this repository.
Selecting them explicitly is separate from the unit quality gate.
The cross-suite contribution descriptions and previous measurements below retain
historical context; they do not imply integration execution in the current gate.

VM unit/integration tests, including numeric_contract and the portable
MPFR-generated fixture, exercise vm/core. Bytecode round-trip and Registry
admission tests exercise bytecode; end-to-end loading can also exercise
vm/core. HAL/drivers suites contribute to their corresponding implementation
owners. Headless/CLI integration and development cross-layer suites can
contribute to several domains in one run.

Quality tests remain in prometeu-quality-checks/tests. They enforce the map
and drive the auditor/helper with independent source/report fixtures,
including omitted/overlapping owners, exclusions, absolute/relative filenames,
absent/empty evidence, invalid statistics and percentage regression.
Expected-owner tests use the auditor's ownership function for entry files,
every existing descendant and future nested paths. Synthetic reports also
check absent and zero-line descendants. Exclusive residual fallback is not
sufficient: it can silently transfer specialized code into the wrong gate.
The empty quality/layer library stubs inherit infrastructure ownership;
they do not create separate gates with zero executable lines.

Only crate src paths participate in this domain denominator; integration
test directories, examples, benches, external dependencies and standalone
Python oracle code are outside it. The LLVM instrumentation/report remains
the workspace all-features default-profile, library/binary-unit measurement. Unit tests
colocated in src retain the tool's existing reporting behavior.

The standalone MPFR precision/bit comparison remains complementary numeric
qualification. It is not replaced by line coverage and is not newly required
by make ci-domains.

## Evidence and gate rules

Reports may use absolute or repository-relative source paths. The auditor
normalizes these names before assigning ownership; evidence display and
percentage checks consume its same domain statistics. This prevents path
aliases or separate matching implementations from disagreeing about totals.
The verbose file lists use normalized repository-relative names.

Each report source within scope must exist in the repository and appear once.
Every configured domain must have a positive aggregate instrumented-line
count. Missing reports, unknown sources, duplicate records, invalid counts
and empty domains fail validation. A zero baseline cannot make missing or
empty evidence pass.

The gate compares covered instrumented lines to total instrumented lines,
truncating the percentage downward to two decimals. A domain passes when
this percentage is at least baseline_percent. Counts for functions and
regions remain supporting evidence. Scenario/contract assertions continue
to govern behavior; a percentage does not replace them.

Measured coverage and the acceptance floor are separate values. The historical
margin revision gave every domain at least 5.00 percentage points of headroom
from that recorded local measurement. Its rule was
`new_floor = min(original_floor, measured_percent - 5.00)`, using the same
downward truncation. Floors already providing that margin remain unchanged.
Five percentage points means an 88.56% measurement permits an 83.56% floor;
it is not a relative five-percent reduction.
That historical margin is not a guarantee about later measurements or corrected
ownership. The current map restores the reviewed system/core floor of 87.71%
and preserves every other floor.

Floors remain fixed during CI. A failing run does not automatically lower them.
An intentional scope or floor revision requires explicit review with fresh
measured evidence. New domains also require an explicit floor supported by a
fresh measurement.

## Commands and CI

`make ci-domains` runs the runtime quality gate; `make ci` is an alias. The
workspace tooling invokes it as part of `make -C tooling verify`. Invoke one
gate per checkout at a time.

The ordered checks are:

1. Clean previous LLVM coverage instrumentation and reports.
2. Check formatting.
3. Run workspace Clippy with warnings denied.
4. Run library/binary unit tests across all workspace features (`make test-unit`).
5. Generate unit-only workspace coverage, HTML, full JSON, Cobertura and summary JSON.
6. Audit source ownership/evidence and check every fixed coverage domain floor.

The optional socket command is deliberately restricted and is not part of CI:

```sh
cargo test -p prometeu-host-desktop-winit --lib runner::tests -- --ignored
```

It selects `test_debug_port_opens`, `test_debug_reconnection`,
`test_debug_refuse_second_connection`, `test_get_state_returns_response` and
`test_debug_resume_on_disconnect`. It does not select the audio-device test.
Local sandbox TCP permissions must permit bind/connect; a permission denial is
not evidence of a debugger behavior regression.

The local Make recipe executes child targets serially with `-j1`, even if the outer
invocation uses `-j`. Do not run a separate Cargo,
coverage-clean or report process concurrently in the same checkout: serialized
steps inside one gate cannot protect against an independent process.

### Prerequisites and reports

Use `bash scripts/check-quality-gate-prerequisites.sh` to validate an already
provisioned environment. It must supply a supported Rust toolchain and rustup,
rustfmt, Clippy, llvm-tools-preview and pinned cargo-llvm-cov 0.8.5. The standalone
`bash scripts/provision-quality-gate.sh` helper requires root or sudo on
Debian/Ubuntu and an existing Rust/rustup installation; run it during agent
setup, with Rust tools installed for the job user.

Linux packages include build-essential, pkg-config, libasound2-dev, libudev-dev,
libxkbcommon-dev, libwayland-dev, libx11-dev, libxrandr-dev, libxi-dev, Python 3,
jq, Git, curl and CA certificates. ALSA development files satisfy CPAL's
Linux build dependency; a running audio device is not needed. Non-Linux local
hosts must already provide native compiler/SDK tools, Bash, Make, pkg-config,
Python 3, jq and Git. The provisioning script verifies these commands.

Local execution streams command output and stops at the first failed target.
The tooling dispatcher records stage logs and a run manifest; current coverage
reports are produced under `target/llvm-cov/`. Early failures may leave no report;
later failures can leave partial current reports.

List domains or inspect ownership and existing evidence:

```sh
make coverage-domain-list
python3 scripts/audit-coverage-domains.py
make coverage-domain-audit
make coverage-domain-evidence DOMAIN=vm/core
scripts/coverage-domain-evidence.sh --check --verbose hal/core
```

### Explicit manual qualification

Unit tests and coverage leave ignored device/measurement tests ignored. The shared
target does not opt in to socket tests and does not certify the following manual workloads:

```sh
# Physical desktop audio, exact named test.
cargo test -p prometeu-host-desktop-winit --lib audio::control_tests::desktop_audio_device_smoke -- --ignored --exact --nocapture
# Physical callback duration under host I/O pressure.
cargo test --release -p prometeu-host-desktop-winit --test audio_callback_allocations physical_callback_duration_16_voices_with_io_pressure -- --ignored --exact --nocapture
# Eight-hour active release soak.
cargo run --release -p prometeu-vm --features resource-diagnostics --example resource_qualification -- --seconds 28800
# Packaged installation; set PROMETEU_PROTOCOL_TEST_INSTALL to an extracted distribution first.
cargo test -p prometeu-cli --test automation_process packaged_installation_smoke -- --ignored --exact --nocapture
# File-host commit latency with the production asset decoder.
cargo test --release -p prometeu-system --all-features qualify_file_commits_with_production_asset_decoder -- --ignored --nocapture
# Explicit layout observation.
cargo test --release -p prometeu-bytecode --test registry_v0 reference_map_probe -- --ignored --exact --nocapture
```

Other ignored timing probes remain opt-in by their individual test names.
All-target execution can print ordinary benchmark observations; this does not
establish completion of ignored manual qualification.
