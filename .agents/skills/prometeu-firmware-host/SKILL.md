---
name: prometeu-firmware-host
description: "Develop or diagnose Prometeu firmware, Hub, guest sessions, system services, host ABI or desktop and headless hosts."
---

# Prometeu firmware and host

Read the relevant [runtime specifications](../../../docs/specs/runtime/README.md), especially firmware, boot profiles, portability, host ABI, concurrency and the affected host protocols. Use [runtime architecture](../../../docs/architecture/ARCHITECTURE.md) to locate ownership.

- For boot, guest transitions or cleanup, trace [firmware](../../../runtime/crates/console/prometeu-firmware/src/firmware/firmware.rs) through [VM session ownership](../../../runtime/crates/console/prometeu-system/src/services/vm_session.rs) and the [runtime lifecycle](../../../runtime/crates/console/prometeu-system/src/services/vm_runtime/lifecycle.rs). Select relevant firmware or system tests for launch, termination and resource cleanup.
- For host calls, trace [HAL syscall declarations](../../../runtime/crates/console/prometeu-hal/src/syscalls.rs), capabilities and [runtime dispatch](../../../runtime/crates/console/prometeu-system/src/services/vm_runtime/dispatch.rs) to the affected service or host adapter. Preserve access policies, timing, input and resource ownership across the boundary.
- For session-owned native Scene resources, inspect [SceneArenaStore](../../../runtime/crates/console/prometeu-system/src/services/vm_runtime/scene_arena.rs) together with runtime lifecycle and [platform architecture](../../../docs/architecture/platform.md#scene-objects-and-native-state); validate reference origin, release and reset where affected.
- For automation or Studio play, check the corresponding protocol specification and the relevant [headless host tests](../../../runtime/crates/host/prometeu-host-headless/tests) or [desktop host tests](../../../runtime/crates/host/prometeu-host-desktop-winit/tests). State which host was exercised. A desktop run alone does not establish ARM hardware or WebAssembly behavior.

Keep platform-specific code at the appropriate host boundary and follow the workspace [engineering protocol](../../../AGENTS.md) for delivery validation.
