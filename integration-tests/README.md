# Cross-component integration tests

These Spock and JUnit tests exercise Studio and the native Runtime together, including the native compiler. They run separately from the Studio unit tests and use Studio's Gradle wrapper and Java toolchain version from `studio/gradle.properties`.

Build the development Runtime first, then run:

```sh
python3 tooling/scripts/dev.py dev
cargo build --manifest-path runtime/Cargo.toml -p prometeu-irbackend --example pbx_inspect --example pbx_catalog_fixtures --example pbx_registry_fixtures
./integration-tests/run.sh
```

The default Runtime location is `runtime/target/release`, the development build output. To select a different development Runtime directory, use an absolute path:

```sh
./integration-tests/run.sh -PruntimeInstall=/absolute/path/to/runtime
```

Alternatively, `make -C tooling integration-tests-project` prepares the development Runtime and Studio classpath and runs this focused project without the full integration gate.

The script prepares Studio's development classpath before running the tests. The selected Runtime must match Studio's development product version and include the native CLI and interactive runtime. Compiler tests use `prometeu` from that directory and the debug Cargo examples under `runtime/target/debug/examples`; their paths can be overridden with `-PrustBackendExecutable`, `-PpbxInspectorExecutable`, `-PpbxFixtureExecutable` and `-PpbxRegistryFixtureExecutable`. Set `-PromConformanceDirectory=/absolute/path` to select the typed ROM cartridge output directory (default `integration-tests/build/rom-conformance`). PBX conformance artifacts are written to the Studio build-pipeline's `build/registry-conformance` directory. The Play spec builds a disposable temporary project, then checks pause before start, frame delivery after resume, and clean stop through the production gateway. No display is required.

The PBS compiler integration suites use the oracle resources in `studio/prometeu-architecture-tests/src/test/resources`; the build adds that directory to the test classpath so the native and Studio checks share the same vectors. Frontend-only cases remain in Studio's architecture tests.

Desktop Play checks require a graphical session and are opt-in:

```sh
./integration-tests/run.sh -Pprometeu.desktop=true --tests p.studio.app.DesktopPlaySpec
```
