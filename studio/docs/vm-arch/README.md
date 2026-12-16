# VM Architecture References

The runtime owns VM execution semantics. The shared [VM architecture](../../../docs/architecture/ARCHITECTURE.md) and [Core ISA](../../../docs/specs/ISA_CORE.md) are the canonical references.

The runtime-generated catalogs are shared at `../docs/specs/INTRINSICS.csv` and
`../docs/specs/BUILTIN_CONSTANTS.csv`; there are no per-product copies.

Compiler-owned transformation contracts remain under `docs/specs/compiler`.
Those specifications define `IRBackend -> IRVM -> PBX` emission, but they MUST
conform to the runtime-owned PBX and ISA contracts and MUST NOT redefine runtime
execution semantics.

## Catalog provenance

The source `runtime-catalog.properties` records the historical provider revision.
The build generates SHA-256 properties from the current shared CSV bytes and
packages the resulting properties with both catalogs under the compiler and PBS
SDK resource namespaces. The historical revision identifies the original import,
not a claim that later regenerated catalogs came from that revision. Catalog parity does not claim that all PBS facades are implemented.

Run the explicit source/exporter verification from the Studio root:

```sh
../tooling/.venv/bin/python ../tooling/scripts/runtime-catalog/verify.py --studio . --runtime ../runtime
```

This command prints the shared catalog hashes and runs the current runtime
exporter parity test with build output in a temporary directory. Missing or
different catalog data fails explicitly. Ordinary builds and local catalog tests never invoke this command.

The manual port and consumer requirements are defined in
[Runtime catalog support](../../../docs/specs/compiler/24.%20Runtime%20Catalog%20Support%20Specification.md).

The selected provider publishes intrinsic schema 2 (25 columns). Manual compiler
metadata must retain every nullable bit, invocation/scratch/context profile and
cost parameter, including entries without PBS source facades. Storage producer
qualification uses the minimal ISA: ARRAY_LEN and ARRAY_COPY remain; 0xA7, 0xA8,
0xAA and 0xAB are unsupported. Compiler/SDK conformance must be regenerated for
the selected revision rather than reusing evidence from earlier providers.
