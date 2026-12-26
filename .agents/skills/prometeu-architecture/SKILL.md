---
name: prometeu-architecture
description: "Investigate Prometeu boundaries and evaluate design choices before changes spanning components or significant tradeoffs."
---

# Architecture

Given the desired behavior and constraints, inspect the current implementation, owning specifications and applicable decisions. Combine this method with the affected domain skills. Trace producers, consumers, state ownership and lifecycle, compatibility and tests where relevant. Identify alternatives only when a real decision exists; explain their consequences and recommend one supported by evidence.

Return a bounded implementation plan with file or symbol references, validation strategy, risks and unresolved questions. Label hypotheses as such and do not infer behavior from names alone. For example, a Studio-to-runtime contract change needs both the authoring and loading paths and the checks that exercise the boundary; consult [contract evolution](../prometeu-contract-evolution/SKILL.md) for domain details.
