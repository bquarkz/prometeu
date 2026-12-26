---
name: prometeu-quality-gate
description: "Select Prometeu validation, investigate test or gate failures, and assess delivery evidence across runtime, Studio and tooling."
---

# Prometeu quality gate

Use the root [engineering protocol](../../../AGENTS.md) for the applicable final gate and explicit user directions. The [tooling guide](../../../tooling/README.md) describes the actual stages, prerequisites and reports. Choose focused tests in the owning product during development. The full gate checks environment prerequisites in its doctor stage.

When a full delivery gate is appropriate or requested, run `make -C tooling verify` from the workspace root. Inspect its actual manifest, stage logs and results. Reports normally live at `tooling/build/runs/<timestamp-id>/manifest.json`, but the reports directory can be overridden. Record its path, final status and source revisions or fingerprints, including shared workspace specifications and skills when they are part of the delivered state. A dry run records PLANNED, not PASSED; incomplete or failed runs and evidence from a different source state do not establish success. Report unexecuted or unavailable checks explicitly. The current verify workflow does not impose a required suite list or coverage floor.

For failures, inspect the failing stage and producer output, distinguish environment prerequisites from product defects, and repair the actual cause. Do not suppress failures or claim unavailable checks ran. Inspect source and run state after an interruption before retrying, and distinguish automated evidence from human QA.
