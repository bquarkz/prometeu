# Cross-component integration

The Spock suites exercise the VFS, editor documents, and other Studio integration
paths. The Java `InteropFixtureExporter` and Rust interoperability tests check
the compiler's cross-language contract.

Run the standalone VFS integration tests directly from the repository root:

```sh
./integration-tests/gradlew -p integration-tests vfsTest
```

This uses the configured JDK and the host filesystem; Docker is not required.
For tests that exercise Studio services, prepare the development classpath first:

```sh
./studio/gradlew -p studio :prometeu-app:prepareDevClasspath -PprometeuDevVersion=true
./integration-tests/gradlew -p integration-tests test --tests p.studio.core.session.WatchedDocumentsSpec
```

Desktop tests additionally require a graphical session. Linux ACL scenarios use
`setfacl` and `getfacl` when available and report a skip if those tools or the
filesystem capability are unavailable. A container can optionally be used to
test a different operating system; it is not part of the test runner.

Prepare the Studio development classpath and run the interoperability checks
through `make -C tooling integration-tests` or `make -C tooling verify`.
The exporter uses the Java toolchain configured in `studio/gradle.properties`.
