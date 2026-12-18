# Cross-component integration

The previous integration suites have been removed while the project is reset.
The Java `InteropFixtureExporter` and Rust interoperability tests remain to
check the compiler's cross-language contract.

Prepare the Studio development classpath and run the interoperability checks
through `make -C tooling integration-tests` or `make -C tooling verify`.
The exporter uses the Java toolchain configured in `studio/gradle.properties`.
