---
name: prometeu-quality-gate
description: "Select Prometeu validation, investigate test or gate failures, and assess delivery evidence across runtime, Studio and tooling."
---

# Prometeu quality gate

Use the root [engineering protocol](../../../AGENTS.md) for the applicable final gate and explicit user directions. The [tooling guide](../../../tooling/README.md) describes the actual stages, prerequisites and reports. Choose focused tests in the owning product during development. For prerequisites use `make -C tooling doctor` when helpful.

When the final gate is authorized and due, run `make -C tooling verify` from the workspace root. Inspect its actual manifest, stage logs and results. Reports normally live at `tooling/build/runs/<timestamp-id>/manifest.json`, but the reports directory can be overridden. Record its path, final status and source revisions or fingerprints, including shared workspace specifications and skills when they are part of the delivered state. Dry runs, incomplete or failed runs, skipped required suites and evidence from a different source state do not establish success. Follow the protocol for reruns after changes and for explicit human exemptions.

For failures, inspect the failing stage and producer output, distinguish environment prerequisites from product defects, and repair the actual cause. Preserve required suites and coverage floors. Inspect source and run state after an interruption before retrying. Human QA and work completion remain with the human.
