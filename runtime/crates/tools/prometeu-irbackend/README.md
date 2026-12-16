# Experimental IRBackend consumer

This compiler tool reads the shared `contracts/compiler/irbackend.proto` during
the build and generates Rust Protobuf types in Cargo's output directory. It has
no dependency from the PVM or runtime execution crates. It lowers admitted
graphs to a compiler-internal IRVM and emits PBX; it does not implement an
optimizer.

`admit` accepts an envelope and an explicit VM profile, checks the 64 MiB limit,
rejects unknown fields recursively, validates the profile, PBX version, catalog
fingerprints and executable graph, and returns a read-only admitted graph.
Floating-point constants retain their binary64 bits, including negative zero;
source spans, ROM and diagnostic metadata remain available to the caller.
Catalog identity does not establish installed-runtime or host capabilities.

Run the Rust unit tests from `runtime/` with
`cargo test -p prometeu-irbackend --lib`. The workspace qualification gate first
uses Studio's `:prometeu-compiler:prometeu-irbackend-protobuf:exportInteropFixture`
task to generate Java-produced envelopes and semantic oracles under ignored
build output. It then runs the feature-gated interoperability test with those
fixtures. `cargo run -p prometeu-irbackend --example admit -- <files...>` admits
one or more envelopes under `core-v1` and reports covered instruction variants.

Lowering resolves function and registry IDs and branch byte offsets, and checks
reachable control flow and stack heights. Its diagnostic-only example
`lowering_projection` supports comparisons with unoptimized Java lowering; it
is not an interchange format. The contract and backend remain experimental.
They do not prove complete stack-type or runtime behavior. `compile` admits,
lowers and emits an envelope for an explicit profile. The diagnostic example
`emit` writes a PBX and `pbx_compare` compares two PBXs using the runtime's
authoritative parser. Neither example is a public serialization contract.
Fixture coverage and remaining limits are tracked in the compiler specification.

The local compiler entry point is `prometeu compile --input FILE --output FILE
--profile PROFILE`. It reads at most 64 MiB and atomically replaces the output
only after successful compilation. Success exits 0 with no output. Failures emit
one JSON object on stderr with `version` 1, `code`, `message`, `path`, and
`diagnostic` (null when unavailable). Exit codes are 2 for arguments, 3 for I/O,
and 4 for compilation. Diagnostic context includes attribution, span,
function_name, pc, and semantic_facts. Attribution is `source` for an instruction
detection, `source-context` for a declared source anchor used as context,
`generated` for a synthetic anchor, or `unknown`. A PC is absent before lowering.
Semantic facts are ordered entries with
`key` and `value`; values have `kind` and `value` fields. Long integers and
double bit patterns are decimal strings, byte sequences are arrays of unsigned
bytes, and nested lists and objects retain their typed values.
