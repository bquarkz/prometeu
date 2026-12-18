# Verification guarantee inventory

`verify` runs the existing Runtime and Studio tests and generates coverage
reports. The quality report presents each product's overall line coverage from
LLVM and JaCoCo, with links to available HTML reports and execution logs. It
does not require particular suites, domain weights, or coverage floors.

The measurements below are historical and do not define current requirements.

The local Studio classification was exercised on an isolated source copy with
no installed native runtime or backend. After applying the then-current exclusions, an earlier run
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
| 1 / Studio local unit | Studio: ordinary local test task excluding explicit native-dependent tests | Java 25, Studio and workspace specifications; no installed runtime/backend or coverage | `unit-tests-studio`; existing unit fixtures | Run-owned JUnit, no JaCoCo execution files | Earlier isolated run 117 s, 1,410 tests. New native dependencies must be identified rather than silently skipped. |
| 1 / cross-language contracts | Java-produced IRBackend fixtures consumed by Rust; Runtime integration, CLI and debugger tests | Rust, Java and development runtime | `integration-tests` | Run logs and interop fixtures | Removed Studio cross-component suites and PBX producers are not covered. |
| 1 / coverage | Runtime and Studio coverage reports | Rust, cargo llvm-cov and Java | `coverage` and `verify` | Run reports | No minimum coverage threshold or mandatory suite list is imposed by tooling. |
| 2 / checks | Runtime and tooling: formatting, clippy and tooling tests | Rust, make, Python; no Java, native install or coverage | `verify`; existing source-owned check inputs | Run logs and Cargo target | Runtime check cost was included in 28 s baseline. Checks and unit tests serve different purposes and both remain in `verify`. |
| 2 / preparation | Tooling: one coherent development runtime and inspector | Rust, Java, producer sources; no distribution build for development path | Shared preparation used by integration and coverage as needed | Managed development cache and Cargo inspector outputs | Baseline 9 s. Preparation must use the selected source. |

`tests` combines local runtime and Studio tests, native contracts and
integration under one preparation. `verify` retains all
baseline stages, runs tooling checks, and adds both coverage gates. Independent
commands produce separate manifests; the delivery gate must run on the final
source state. Explicit `nuke` removes the entire tooling build tree, including
all of these reports and caches.
