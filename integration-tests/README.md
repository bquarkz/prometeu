# Cross-component integration tests

These Spock tests exercise Studio and the native Runtime together. They run separately from the Studio unit tests and use Studio's Gradle wrapper and Java toolchain version from `studio/gradle.properties`.

Build the development Runtime first, then run:

```sh
python3 tooling/scripts/dev.py dev
./integration-tests/run.sh
```

The default Runtime location is `runtime/target/release`, the development build output. To select a different development Runtime directory, use an absolute path:

```sh
./integration-tests/run.sh -PruntimeInstall=/absolute/path/to/runtime
```

Alternatively, `make -C tooling integration-tests-project` prepares the development Runtime and Studio classpath and runs this focused project without the full integration gate.

The script prepares Studio's development classpath before running the tests. The selected Runtime must match Studio's development product version and include the native CLI and interactive runtime. The Play spec builds a disposable temporary project, then checks pause before start, frame delivery after resume, and clean stop through the production gateway. No display is required.

Desktop Play checks require a graphical session and are opt-in:

```sh
./integration-tests/run.sh -Pprometeu.desktop=true --tests p.studio.app.DesktopPlaySpec
```
