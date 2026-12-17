# Verification guarantee inventory

Baseline: successful `verify` manifest `20261217T113103Z-b314b1c2`, 24
steps. Times below are elapsed seconds in that run, not performance targets.
This inventory records guarantees to retain when introducing smaller commands.

| Priority | Baseline stages (seconds) | Guarantee to retain |
| --- | --- | --- |
| 1 | runtime-unit-gate (28), native-packer-contract (6) | Domain tests and native packer contract both execute successfully. |
| 1 | studio-unit-gate (110) | All Studio test tasks execute; required packer JUnit report exists; no missing, failed, errored or skipped JUnit suites; JaCoCo execution data retained. |
| 1 | runtime-coverage-gate (95), runtime-domain-audit (0.4) | Instrumented domain coverage and domain audit both pass. |
| 1 | studio-coverage-gate (13) | Same unit execution data survives integration; consolidated XML and HTML exist; class, method, line and instruction floors are 50%, branch floor 40%. |
| 1 | typed-rom-fixtures (13), typed-rom-firmware (5), compiler-fixtures (34) | Required JUnit suites and firmware fixtures execute. |
| 1 | pbx-catalog-fixtures (0.1), pbx-registry-fixtures (0.1), installed-pbx-producers (167), pbx-conformance (71) | Generated catalog and registry fixtures, installed producer suites and conformance execute. |
| 1 | irbackend-java-fixture (10), irbackend-rust-interop (7) | Archived Java fixtures feed Rust interop including ignored tests. |
| 1 | runtime-integration (133), runtime-installed-cli (3), runtime-debugger-sockets (16), studio-headless (55) | Runtime integration, installed CLI, socket and required headless suites execute. |
| 1 | qualify-runtime (11), qualify-sceneplay (37), admit-sceneplay (42) | Runtime and scene qualification and admission validate the run's installed artifacts. |
| 2 | prepare-development (8), build-pbx-inspector (0.8) | One coherent development installation and run-owned inspector executables serve the verification. |

Tests may be classified into granular lanes only if their full set remains in
`verify`, including all above evidence checks and coverage floors. Independent
lanes must report their own actual prerequisites and must not silently skip
tests. Generated run reports remain outside version control.

The local Studio classification was exercised on an isolated source copy with
no installed native runtime or backend. After excluding the classes listed in
`scripts/studio-unit.init.gradle`, the earlier run including benchmark sources
executed 1,410 tests across 264 suites with no skips or failures in 117 seconds.
The baseline full Studio
test stage took 110 seconds and contained 1,578 tests across 286 suites. The
22 excluded suites contained 168 tests in that baseline. Two mixed packer classes
have since been split by method; their revised selection still requires a
focused run. The other classes also warrant method-level review. These timings describe individual runs and are not
a controlled benchmark. The contract gate runs the full Studio test task,
including the classes excluded from the local lane.
The Rust repack and packer qualification tests share the versioned Beacon
Workshop fixture under `runtime/test-fixtures/beacon-workshop`; its README
records its Studio origin and the unchanged Java reference hash. This retains
the original multibank assertions without needing the Studio checkout.

## Migration and dependency matrix

Priority 1 entries preserve delivery-blocking behavior; priority 2 entries
provide preparation or faster feedback. Times are the baseline above. Disk
costs are observed host figures or relative estimates, not quotas. Generated
outputs go under each run unless explicitly identified as reusable caches.

| Priority / suite | Owner and guarantee | Required dependencies; unnecessary dependencies | Local equivalent and fixture | Destination | Cost and risk |
| --- | --- | --- | --- | --- | --- |
| 1 / runtime unit | Runtime: workspace library and binary tests, including multibank repack and packer reference hash | Rust toolchain, canonical runtime inputs; no Java, installed native runtime or coverage | `unit-tests-runtime`; tracked Beacon fixture copied from Studio, preserving reference bytes | Cargo target and run manifest | Baseline 28 s included fmt/clippy; first compile can be substantial. Classifying lib tests as integration would lose coverage. |
| 1 / Studio local unit | Studio: ordinary local test task excluding explicit native-dependent tests | Java 25, Studio and workspace specifications; no installed runtime/backend or coverage | `unit-tests-studio`; existing unit fixtures and tooling benchmark sources | Run-owned JUnit, no JaCoCo execution files | Earlier isolated run 117 s, 1,410 tests. New native dependencies must be identified rather than silently skipped. |
| 1 / native and cross-language contracts | Runtime and Studio: native-dependent Studio tests, packer tests, Java-produced IRBackend fixtures consumed by Rust | Rust, Java, coherent runtime and inspector; no coverage for ordinary tests | `integration-tests`; native-dependent Studio classes, Beacon reference fixture and archived interop fixtures | Run JUnit and `irbackend-fixtures`; Cargo target | Baseline Studio 110 s, native packer 6 s, interop 17 s. JUnit must contain no skips. |
| 1 / compiler and typed ROM fixtures | Studio compiler and runtime: required compiler JUnit suites and firmware consumption of generated cartridges | Rust, Java, development runtime and inspector; no desktop session | `integration-tests`; producer-generated ROM and compiler registry fixtures | Run-owned JUnit and cartridges | Baseline 51 s. Synthetic fixtures supplement, not replace, producer and installed-artifact checks. |
| 1 / PBX conformance and installed producers | Studio and runtime: catalog/registry parity, installed producers and execution conformance | Rust, Java, paired installation and inspector; no desktop session | `integration-tests`; generated catalog, registry and native cartridges | Run evidence and producer build outputs | Baseline 238 s for installed producers and conformance, plus fixture generation. Native identity and fixture freshness matter. |
| 1 / runtime and Studio process integration | Runtime and Studio: workspace integration, installed CLI, sockets and required headless suites | Rust, Java, installed runtime, local sockets; desktop not required | `integration-tests`; process and protocol fixtures | Run logs and JUnit | Baseline 207 s across listed stages, some overlapping. Missing, skipped or stale tests must fail. |
| 1 / qualification and admission | Runtime and Studio: capacity and scene qualification against the same installed runtime | Paired runtime, Studio, Java and native inspector; desktop not required | Included in `integration-tests` and `verify`; producer qualification inputs | Run qualification evidence and artifact fingerprints | Baseline 90 s. Reusing an unrelated or modified installation invalidates evidence. |
| 1 / runtime coverage | Runtime: instrumented domain tests, reports and domain audit | Rust, cargo llvm-cov, runtime inputs, docs/contracts and product version; no Java or Studio checkout | `coverage`; shared Beacon fixture in the runtime checkout | Run report and separate instrumented target | Baseline 95 s. Instrumented builds remain separate from normal Cargo builds; prior run reports are retained. |
| 1 / Studio coverage | Studio: same full Studio execution data, consolidated XML/HTML, 50% class/method/line/instruction and 40% branch floors | Java, Rust, native runtime and inspector; no previous manual test invocation | `coverage`; full instrumented Studio gate | Run JUnit, JaCoCo XML and HTML | Baseline report 13 s plus full unit stage. Reusing stale execution data or lowering floors invalidates the gate. |
| 2 / checks | Runtime and tooling: formatting, clippy and tooling tests | Rust, make, Python; no Java, native install or coverage | `verify`; existing source-owned check inputs | Run logs and Cargo target | Runtime check cost was included in 28 s baseline. Checks and unit tests serve different purposes and both remain in `verify`. |
| 2 / preparation | Tooling: one coherent development runtime and inspector | Rust, Java, producer sources; no distribution build for development path | Shared preparation used by integration and coverage as needed | Managed development cache and Cargo inspector outputs | Baseline 9 s. Preparation must use the selected source. |

`tests` combines local runtime and Studio tests, native contracts and
integration under one preparation. `verify` retains all
baseline stages, runs tooling checks, and adds both coverage gates. Independent
commands produce separate manifests; the delivery gate must run on the final
source state. Explicit `nuke` removes the entire tooling build tree except the
locked orchestrator lock, including all of these reports and caches.
