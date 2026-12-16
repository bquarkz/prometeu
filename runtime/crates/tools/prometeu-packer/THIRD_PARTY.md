# Native Packer dependencies

| Dependency | Use | License |
|---|---|---|
| `md-5` 0.10.x | Legacy UUID v3 identity compatibility for audio banks | MIT OR Apache-2.0 |
| `png` 0.17.x | Decode glyph source images | MIT OR Apache-2.0 |
| `serde_json` 1.x | Read existing asset declarations and emit diagnostics | MIT OR Apache-2.0 |
| `sha2` 0.10.x | Verify asset fingerprints | MIT OR Apache-2.0 |

The workspace `Cargo.lock` records exact versions and transitive dependencies.
The crate's own license is MPL-2.0. It is a CLI tool and is not required by the
PVM or runtime execution crates.
