---
name: prometeu-pbs-compiler
description: "Develop PBS syntax, semantic analysis, SDK contracts, lowering, compiler diagnostics or language-server support."
---

# prometeu-pbs-compiler

Read the relevant [PBS language specifications](../../../docs/specs/compiler-languages/pbs/README.md) and [compiler specifications](../../../docs/specs/compiler/README.md). Locate modules and tasks in [settings.gradle.kts](../../../studio/settings.gradle.kts). Consult the runtime ISA and machine contracts when changing emitted bytecode or host bindings.

Trace a language feature through the [PBS frontend](../../../studio/prometeu-compiler/frontends/prometeu-frontend-pbs/), semantic analysis and executable lowering, then through the compiler backend and LSP when their behavior is affected. For struct defaults, [PbsStructDefaultsParserTest](../../../studio/prometeu-compiler/frontends/prometeu-frontend-pbs/src/test/java/p/studio/compiler/pbs/parser/PbsStructDefaultsParserTest.java) shows parser coverage and [PbsStructuredValuesTest](../../../studio/prometeu-architecture-tests/src/test/java/p/studio/compiler/backend/irvm/PbsStructuredValuesTest.java) exercises structured values through the backend. Check existing semantics, SDK declarations and diagnostics for the feature before changing any of them.

For managed Scene Play, the generated entry points drive the lifecycle and dispatch the hooks implemented by the objects. Keep game actions and visual effects in their attached behaviours. Apply this boundary to changes in the Core, the bootstrap and the generated ROM. [Scene lifecycle and object behaviours](../prometeu-studio-development/SKILL.md#scene-lifecycle-and-object-behaviours)

Use focused positive and negative source cases for changed rules, including executable behavior where applicable. When execution crosses into the runtime, the [PBX conformance harness](../../../tooling/scripts/pbx-conformance/README.md) and [PBS production corpus](../../../tooling/scripts/pbs-production-corpus/README.md) document cross-product checks and their prerequisites. PBX conformance currently lacks its fixture producers; do not report the historical workflow as executed.
