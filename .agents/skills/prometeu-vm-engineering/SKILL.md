---
name: prometeu-vm-engineering
description: "Develop or diagnose the Prometeu Rust VM, bytecode, ISA, values, memory, scheduling or runtime execution."
---

# Prometeu VM engineering

Read [runtime architecture](../../../docs/architecture/ARCHITECTURE.md), [ISA core](../../../docs/specs/ISA_CORE.md) and the affected [runtime specifications](../../../docs/specs/runtime/README.md). Consult the values and calling convention, memory, concurrency and host ABI specifications where relevant.

- For instruction or representation changes, trace the compiler producer through `prometeu-bytecode` decoding and registry verification into `prometeu-vm` execution. [Bytecode roundtrip tests](../../../runtime/crates/console/prometeu-bytecode/tests/roundtrip.rs), [VM execution regressions](../../../runtime/crates/console/prometeu-vm/tests/execution_regressions.rs) provide different evidence. [PBX conformance](../../../tooling/scripts/pbx-conformance/README.md) describes a historical cross-product workflow whose fixture producers are currently absent. Select tests that execute the affected behavior, including the producer when its contract changes.
- For scheduling, allocation or syscall behavior, follow the VM into the relevant `prometeu-system` service and `prometeu-hal` contract. Preserve specified value semantics, calling conventions, GC, cooperative scheduling, faults and timing. [Runtime coverage domains](../../../runtime/docs/vm-arch/COVERAGE_DOMAINS.md) map affected areas to evidence.

Follow the workspace [engineering protocol](../../../AGENTS.md) and explicit user instructions when choosing delivery validation.
