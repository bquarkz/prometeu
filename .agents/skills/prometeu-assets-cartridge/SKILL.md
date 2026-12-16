---
name: prometeu-assets-cartridge
description: "Trace Prometeu asset packing, typed ROM, cartridge loading, bank residency and serialized format changes across Studio and runtime."
---

# Asset and cartridge work

Start with the relevant [packer specifications](../../../docs/specs/packer/README.md), [cartridge contract](../../../docs/specs/cartridge/13-cartridge.md) and [asset management contract](../../../docs/specs/runtime/15-asset-management.md). For PBX or generated asset bindings, also inspect the relevant compiler and registry specifications.

- For an asset packing or residency problem, trace the asset identity and declared resources through [Studio's packer](../../../studio/prometeu-packer/) and asset contracts into the [runtime cartridge loader](../../../runtime/crates/console/prometeu-hal/src/cartridge_loader.rs) and the affected driver. Preserve deterministic packing, versioning, loader bounds and resource lifetime. Check compatibility before changing an existing serialized artifact.
- For typed ROM, start with [TypedRomAssetTest](../../../studio/prometeu-app/src/test/java/p/studio/app/compiler/TypedRomAssetTest.java) and the [typed ROM conformance instructions](../../../tooling/scripts/pbx-conformance/README.md#typed-rom-assets), which run Studio-authored cartridges through firmware. Choose producer and consumer checks for the affected format, including malformed or truncated input when applicable.

- Start documentation work from the [workspace index](../../../docs/README.md) and keep the shared cartridge chapter as the manifest and package authority. Its minimal manifest is exercised by [the loader test](../../../runtime/crates/console/prometeu-hal/src/cartridge_loader.rs); shared title-identity vectors also have runtime and Studio consumers. Distinguish Studio project `prometeu.json` from packaged `manifest.json`, and verify examples against the current loader and producer. Preserve existing links and anchors.
- Check the loader's accepted `app_mode` and capabilities, PBX boot, `assets.pa` prelude and header, and memcard rules before editing examples. Use the existing loader and producer tests for the affected boundary; use the workspace quality gate for delivery as required by the repository instructions.
