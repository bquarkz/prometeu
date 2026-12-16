---
name: prometeu-audio-pipeline
description: "Work on Prometeu sound and music bank packing, decoding, mixing, sequencing and host audio callbacks."
---

# Audio pipeline work

Use the [audio peripheral](../../../docs/specs/runtime/05-audio-peripheral.md), [bank format](../../../docs/specs/runtime/05a-audio-bank-format.md) and [Studio bank packing](../../../docs/specs/packer/7.%20Audio%20Bank%20Packing%20Specification.md) specifications to establish the affected contract.

- For encoded banks, trace [AudioBankPacker](../../../studio/prometeu-packer/prometeu-packer-v1/src/main/java/p/packer/services/AudioBankPacker.java) to the runtime [bank format](../../../runtime/crates/console/prometeu-drivers/src/audio/bank_format.rs) and decoder. Use [packer tests](../../../studio/prometeu-packer/prometeu-packer-v1/src/test/java/p/packer/services/AudioBankPackerTest.java), shared fixtures and [runtime bank tests](../../../runtime/crates/console/prometeu-drivers/src/audio/bank_tests.rs) for the formats and malformed inputs affected.
- For playback behavior, inspect the [audio engine](../../../runtime/crates/console/prometeu-drivers/src/audio/engine.rs) and [engine tests](../../../runtime/crates/console/prometeu-drivers/src/audio/engine_tests.rs). Check voice allocation, sequencing, loop boundaries, saturation and resource ownership where the change reaches them.
- For desktop callback changes, use [callback allocation tests](../../../runtime/crates/host/prometeu-host-desktop-winit/tests/audio_callback_allocations.rs) and the [audio contract](../../../docs/specs/runtime/05-audio-peripheral.md). Keep callback ownership and real-time constraints intact. Identify synthetic callback measurements separately from actual device playback.
