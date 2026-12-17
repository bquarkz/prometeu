# PBS production corpus qualification

The maintained runner preserves the frozen 28-case inputs and expected source diagnostics and runtime outcomes. It compiles each case through the production Rust backend in a fresh project and JVM, then runs the resulting cartridges under the supplied headless runtime. The Java frontend and adapter still provide analysis and the shared Protobuf boundary; the retired Java backend and optimizer are not used.

From the Studio checkout, provide the candidate distribution, Rust compiler executable, adapter and Protobuf runtime classpath, and a new output directory:

```bash
../tooling/.venv/bin/python ../tooling/scripts/pbs-production-corpus/run.py --studio . --corpus prometeu-compiler/frontends/prometeu-frontend-pbs/src/test/resources/production-regressions/cases.json --distribution prometeu-app/build/install/prometeu-app --protobuf-classpath /absolute/adapter.jar:/absolute/protobuf.jar --rust-backend /absolute/prometeu --runtime-headless /absolute/prometeu-headless --output build/pbs-production-corpus/new-run
```

The full run expects 56 compilation observations (28 cases in checkout and installed modes) and 54 executions, including two deliberate trap controls. Structured source rejection and fault codes remain required. Use `--select` or `--origins` for focused investigation. Output is generated evidence and must not be committed. The runner records source, executable, distribution and runtime provenance and protocol transcripts. Checkout classes must be built before running.

The material below documents historical comparison procedures and installed contracts. Java artifacts, optimizer configurations and IRVM projections mentioned in those procedures are frozen historical references; the current runner does not generate them. Historical comparisons require separately retained evidence from the original run.

## Installed authoring contracts

The existing installed reference corpus includes `production/GUIDE.md` and 21
complete positive/negative projects covering eight authoring scenarios. Run
`:prometeu-app:installedKnowledgeTest` first; it compiles their actual installed
resources outside the checkout and emits artifacts and source/JAR/catalog hashes
under `prometeu-compiler/prometeu-build-pipeline/build/registry-conformance/production-contracts`.
Then qualify their behavioral assertions and exact bounds faults using the same
headless protocol harness as the original corpus:

```bash
../tooling/.venv/bin/python ../tooling/scripts/pbs-production-corpus/qualify-installed-contracts.py --artifacts prometeu-compiler/prometeu-build-pipeline/build/registry-conformance/production-contracts --distribution prometeu-app/build/install/prometeu-app --runtime-headless /absolute/existing/prometeu-headless --output build/pbs-installed-contracts/new-run
```

The qualifier rejects a distribution whose JAR hashes differ from the compilation
record. It preserves separate discovery/compilation/rejection/execution results,
checks fault code 3 rather than accepting any trap, and verifies worker termination.
Gfx is qualified for installed API compilation; graphical execution and pixel
output are not claimed. Existing runtime binaries are executed without writing
their repository. The original frozen corpus and its matrix remain unchanged.

## Manifest and protocol revision

The production and focused fixture manifests use project manifest version 2 with
stable UUIDv4 identities. Each case retains `previousSourceSha256` for the
pre-migration file set; `sourceSha256` identifies the revised file set. The PBS
sources, case identities and expected behavior were retained. Existing failed
qualification evidence must remain separate from any new run. The runner uses
headless protocol 2.0, as defined in
`docs/specs/runtime/11a-headless-automation-protocol.md`; source-rejection controls
are checked by diagnostic code and source, and the runtime fault control requires
its expected VM trap code.

## Experimental cross-backend execution

After a complete passing corpus run with `--protobuf-classpath`, run
`compare-pbx-execution.py --corpus-output <run-directory> --rust-emitter <emitter-binary> --runtime-headless <headless-binary> --output <new-directory> [--pbx-compare <inspector-binary>]`.
The emitter receives the envelope path and destination PBX path. For each of the
108 exported envelopes the qualifier runs both the Rust PBX and the corresponding
Java unoptimized PBX, with identical manifest and three-frame headless input. It
compares completion, state and structured fault, excluding PC and fault summary;
complete protocol transcripts are retained. Byte and section differences are
informational diagnostics, not a format contract or a requirement for equal
bytes. The optional Rust inspector provides authoritative structural comparison.
The probe does not claim graphical output or host calls absent from the headless
responses it collects.

For exporter fixtures, `compare-fixture-execution.py --fixtures <export-dir>
--manifest <corpus-manifest.json> --emitter <emitter-binary> --runtime-headless
<headless-binary> --output <new-directory>` records Java and Rust outcomes
independently. Equal faults and incomplete executions are reported as such, not
as completed frames. The synthetic `calls-traps` fixture references the
unavailable `gfx2d.draw_pixel` syscall and cannot boot in this runtime; its
expected loader rejection is reported separately from executable observations.
