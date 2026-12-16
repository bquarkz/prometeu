# IRBackend consumer dependencies

| Dependency | Use | License |
|---|---|---|
| `protobuf` 3.7.2 | Protobuf decoding and reflection | MIT |
| `protobuf-codegen` 3.7.2 | Build-time code generation from the shared schema | MIT |
| `sha2` 0.10.x | Verify catalog fingerprints | MIT OR Apache-2.0 |
| `serde_json` 1.x | Structured compiler diagnostics and Java semantic-oracle tests | MIT OR Apache-2.0 |

The workspace `Cargo.lock` records exact versions and transitive dependencies.
The consumer is a compiler tool; it is not a dependency of the PVM or runtime
execution crates. The crate's own license is Apache-2.0.
