# Prometeu

For a local development session, run `make -C tooling dev`. This incrementally
builds the three release runtime executables with Studio frame profiling, copies
them to `tooling/build/dev/runtime`, and builds and launches Studio via Gradle.
It requires Rust, Cargo and Studio's JDK 25; it does not create an installer.
Studio uses the isolated home `tooling/build/dev/home`; each launch sets
its default runtime to these executables. Project-local settings remain in the
project and a project runtime override takes precedence over that default.
The home persists between launches and is removed by `make -C tooling clean`.
Studio and the selected runtime executables must have the same product version.
The shared base version is in `product-version.txt`; development builds append
`-dev` while still building the Rust executables in release mode.

Prometeu is an educational and experimental fantasy console and its development
environment. Create games in PBS with Prometeu Studio, package code and assets
into a cartridge, and run it on the Prometeu virtual machine.

Studio contains the editor, PBS compiler and asset packer. The Rust runtime
provides the virtual machine, peripherals, firmware and desktop host. Shared
tooling builds and validates the products together. For a tour of how a scene
becomes a frame, see the [platform architecture](docs/architecture/platform.md).

## Start here

| I want to… | Start with |
| --- | --- |
| Open and play an example game | [Pong](studio/test-projects/pong/README.md) and the [Studio setup guide](docs/engineering/studio-development.md) |
| Learn PBS and its SDK | [PBS quickstart and language index](docs/specs/compiler-languages/pbs/README.md#installed-quickstart-informative) |
| Work with cartridge data | [Typed ROM asset guide](docs/guides/typed-rom-assets.md) and [cartridge specification](docs/specs/cartridge/13-cartridge.md) |
| Understand the machine | [Machine specifications](docs/specs/runtime/README.md) and [VM architecture](docs/architecture/ARCHITECTURE.md) |
| Build or contribute to the project | [Getting started](#getting-started), [project directories](#project-directories) and [validation](#validation) |
| Find a specification or engineering guide | [Documentation index](docs/README.md) |

## Getting started

The checkout contains the runtime, Studio and tooling in one tree. To work on
all three, install Rust through `rustup`, JDK 25, and Python 3.9 or newer with
`venv`. The [runtime toolchain file](runtime/rust-toolchain.toml) pins Rust;
Studio includes its Gradle wrapper. A graphical desktop is required to run
Studio, and playing a game also requires a qualified native runtime installation.
See the product guides for platform-specific prerequisites.

To check the workspace environment:

```bash
make -C tooling doctor
```

To launch Studio from the workspace root:

```bash
cd studio
./gradlew :prometeu-app:run
```

Open the [Pong project](studio/test-projects/pong/README.md), select a qualified
runtime installation and press Play. The [Studio development guide](docs/engineering/studio-development.md)
explains installation and runtime qualification. For runtime development, see
the [runtime README](runtime/README.md); for workspace setup and build commands,
see the [tooling README](tooling/README.md).

## Project directories

| Directory | Responsibility | Technology |
| --- | --- | --- |
| [runtime](runtime/README.md) | Virtual machine, peripherals, firmware, host integration and command-line tools | Rust |
| [studio](studio/README.md) | Desktop editor, compiler, asset packing and runtime integration | Java, JavaFX and Gradle |
| [tooling](tooling/README.md) | Environment checks, build orchestration and cross-product validation | Python and Make |
| [docs](docs/README.md) | Guides, architecture and canonical specifications | Markdown |

## Documentation

The [documentation index](docs/README.md) organizes guides, architecture and
engineering references. Each specification index provides its own reading order;
the specifications define the contracts within their respective scopes.

| Topic | Documentation |
| --- | --- |
| Machine, peripherals and host ABI | [Runtime specifications](docs/specs/runtime/README.md) |
| Cartridge and assets | [Cartridge](docs/specs/cartridge/13-cartridge.md), [asset management](docs/specs/runtime/15-asset-management.md), [packer](docs/specs/packer/README.md) |
| Language and compilation | [PBS language and SDK](docs/specs/compiler-languages/pbs/README.md), [compiler](docs/specs/compiler/README.md) |
| Editor and execution | [Studio specifications](docs/specs/studio/README.md), [Studio development](docs/engineering/studio-development.md) |
| Architecture | [Platform overview](docs/architecture/platform.md), [VM architecture](docs/architecture/ARCHITECTURE.md) |

See the [specification guide](docs/specs/README.md) for contract ownership and
the [documentation link checks](docs/README.md#check-documentation-links) for
verifying navigation.

## Validation

The complete workspace quality gate runs product checks, builds and selected
headless integration suites:

```bash
make -C tooling verify
```

See the [tooling README](tooling/README.md) for prerequisites, focused checks,
suite selection and run manifests. The [engineering instructions](AGENTS.md)
describe the delivery gate.

## Licensing

Original runtime and Studio application code controlled by the project owner is
available under MPL-2.0. The compiler, toolchain, shared authoring modules and
PBS SDK are available under Apache-2.0. Scope, historical grants and third-party
material are described in [LICENSING.md](LICENSING.md).
