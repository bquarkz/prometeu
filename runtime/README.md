# PROMETEU Runtime

PROMETEU is an educational and experimental fantasy handheld / fantasy console.
This repository contains the Rust runtime workspace for the machine: VM-facing components, virtual peripherals, firmware/system services, host integration, CLI entrypoints, and development utilities.

The VM is only one subsystem of the machine. The canonical documentation distinguishes:

- machine-level specs;
- VM/runtime internal architecture;
- implementation crates.

## What This Repository Contains

- `crates/console/`: core machine/runtime crates such as `prometeu-vm`, `prometeu-system`, `prometeu-hal`, `prometeu-drivers`, and `prometeu-firmware`
- `crates/host/`: host-side execution surfaces, currently including `prometeu-host-desktop-winit`
- `crates/tools/`: user-facing and support binaries such as `prometeu` and `pbxgen-stress`
- `crates/dev/`: test support, layer tests, and quality-check utilities
- `../docs/specs/runtime/`: canonical PROMETEU machine specs
- `docs/vm-arch/`: runtime engineering and measurement materials
- `devtools/`: debugger protocol material
- `test-cartridges/`: cartridge fixtures used for validation and manual runs

## Canonical Documentation

Use these entrypoints instead of inferring the model from isolated source files:

- [Machine specs](../docs/specs/runtime/README.md): authoritative contract for the PROMETEU machine, peripherals, firmware, cartridge format, timing, and host ABI
- [VM architecture](../docs/architecture/ARCHITECTURE.md): authoritative internal architecture for VM/runtime invariants
- [ISA reference](../docs/specs/ISA_CORE.md): bytecode-level instruction set authority

See the [workspace README](../README.md) for the other projects and shared
validation tooling.

## Workspace Layout

This repository is a Rust workspace rooted at [Cargo.toml](Cargo.toml) with members in:

- `crates/console`
- `crates/host`
- `crates/tools`
- `crates/dev`

The main user-facing dispatcher binary is `prometeu`, built from `crates/tools/prometeu-cli`.
The same package also builds `prometeu-runtime`, which embeds the current desktop host runtime.

Current CLI surface:

- `prometeu run <cart>`
- `prometeu debug <cart> --port <port>`

The dispatcher forwards runtime execution to `prometeu-runtime`.
For lower-level local runs, `prometeu-runtime` also accepts:

- `--run <cart>`
- `--debug <cart> --port <port>`
- `--fs-root <path>`
- `--cap <path>`

Other ecosystem commands, such as build, pack, and verification tooling, are not part of the current dispatcher surface in this workspace.

## Requirements

- Rust **1.98.1**, pinned in [rust-toolchain.toml](rust-toolchain.toml)
- `rustup` for toolchain installation and management
- `cargo-llvm-cov` for coverage targets such as `make coverage` and `make ci-domains`
- a local graphical environment for desktop runtime commands

From the repository root, install and verify the pinned toolchain:

```bash
rustup toolchain install 1.98.1 --profile minimal --component rustfmt,clippy
rustc --version
```

Rustup selects the pinned version automatically for commands run in this repository.
CI installs the toolchain from the same file.

## Quick Start

Build the workspace:

```bash
cargo build
```

Inspect the CLI:

```bash
cargo run -q -p prometeu-cli --bin prometeu -- --help
```

Run the current stress cartridge fixture:

```bash
cargo run -q -p prometeu-cli --bin prometeu -- run test-cartridges/stress-console.pgc
```

Run the embedded runtime binary directly:

```bash
cargo run -q -p prometeu-cli --bin prometeu-runtime -- --run test-cartridges/stress-console.pgc
```

Regenerate and run the stress cartridge fixture:

```bash
./scripts/run-stress.sh
```

The desktop runtime opens a native window through the host layer, so runtime commands are intended for a local graphical environment.

## Validation

Format, lint, and test the workspace:

```bash
make test
```

Run the shared strict CI gate (`make ci` is an alias):

```bash
make ci
```

The authoritative runtime quality-gate target is:

```bash
make ci-domains
```

`make test-unit` selects library and binary unit-test harnesses with
`--lib --bins --all-features`; `test-local` remains an alias. Both `make test`
and `make ci-domains` run only this suite. Integration targets under `tests/`,
installed-process qualification and the five ignored debugger socket tests are
excluded from the pipeline. They remain available explicitly through
`make test-integration` and `make test-debugger-socket`, orchestrated by
`../tooling`. Tests and fixtures stay in this repository. Physical audio and manual probes remain opt-in. See
[quality-gate prerequisites and commands](docs/vm-arch/COVERAGE_DOMAINS.md#commands-and-ci).

## Coverage Governance

The repository uses a two-layer runtime-edge coverage model:

- a mandatory CI gate based on canonical runtime-edge domains;
- domain-oriented review evidence for the canonical runtime-edge domains.

The fifteen canonical domains and fixed floors are defined in
[the repository configuration](files/config/runtime-edge-coverage-domains.json).
Use `make coverage-domain-list` or the [ownership documentation](docs/vm-arch/COVERAGE_DOMAINS.md)
to inspect the current map.

Global coverage artifacts:

```bash
make ci-domains
```

This produces:

- `target/llvm-cov/html`
- `target/llvm-cov/report.json`
- `target/llvm-cov/summary.json`
- `target/llvm-cov/cobertura.xml`

Domain-oriented evidence helpers:

```bash
make coverage-domain-list
make coverage-domain-evidence DOMAIN=firmware
make coverage-domain-evidence DOMAIN=host-dependent
make coverage-domain-evidence DOMAIN=host/headless
```

`make ci-domains` runs formatting, strict workspace/all-target/all-feature Clippy,
library/binary unit tests, fresh unit-only coverage and every domain
ownership/evidence gate. The tooling dispatcher records the run and its logs.
A failing run never lowers a configured floor; local and CI checks use the same
repository-owned commands. Reports identify their revision, source/configuration
and actual execution platform.

When a PR changes the observable contract of a canonical domain, it is expected to:

- add or adjust tests for that domain; or
- justify explicitly why the observable contract did not change.

Improving the global percentage alone is not sufficient review evidence when the changed behavior belongs to a canonical domain.

## Current State

The project is still in active architectural and implementation convergence.

- the machine contract is being clarified through the specifications;
- the workspace already contains concrete runtime and host code;
- the CLI dispatcher currently exposes the runtime paths that are backed by binaries in this workspace.

Treat APIs, file formats, and execution flows as evolving unless the relevant spec explicitly defines them as stable.

## License

Original runtime code controlled by the project owner is available under the
[Mozilla Public License 2.0](../LICENSE-MPL-2.0.txt). Earlier MIT grants
remain in effect; see the [historical MIT license](LICENSE-MIT-HISTORICAL.txt). The
[licensing guide](../LICENSING.md) explains scope and third-party material.
