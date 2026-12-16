---
name: prometeu-graphics-pipeline
description: "Work on Prometeu graphics memory, sprites, tilemaps, frame composition, rendering or host presentation."
---

# Graphics pipeline work

Start with the [graphics peripheral specification](../../../docs/specs/runtime/04-gfx-peripheral.md) and the relevant timing, asset and host contracts. Verify the current graphics contract before relying on resolution or frame-rate assumptions.

- For a behaviour-driven background, the owning Arena behaviour can call `Composer.set_background` from its blit hook. [Scene lifecycle and object behaviours](../prometeu-studio-development/SKILL.md#scene-lifecycle-and-object-behaviours)
- For resident sprites, trace the [native Scene store](../../../runtime/crates/console/prometeu-system/src/services/vm_runtime/scene_arena.rs) through Arena blit and the composer; arbitrary behaviour blits and UI follow separate paths. See the [platform architecture](../../../docs/architecture/platform.md#blit-and-assets).
- For rendering and ordering, trace the [HAL graphics bridge](../../../runtime/crates/console/prometeu-hal/src/gfx_bridge.rs), [frame composer](../../../runtime/crates/console/prometeu-drivers/src/frame_composer.rs), [local renderer](../../../runtime/crates/console/prometeu-drivers/src/local_render_backend.rs) and affected graphics resources. Check alpha, ordering, ownership epochs and buffer lifetime, and select affected [native graphics tests](../../../runtime/crates/console/prometeu-drivers/src/native_graphics_tests.rs) or host tests.
- For performance or presentation, select the relevant controlled, mixed or cartridge workload described in [graphics measurement](../../../runtime/docs/vm-arch/graphics-measurement.md) and [tooling](../../../tooling/README.md). Compare matching workloads and builds, with p95, p99 and budget misses where applicable. Distinguish host ticks, logical frames, publications and presentations. State whether the evidence is headless, desktop API timing or physical display qualification.
