# Engineering protocol

## Generated execution evidence

Do not commit generated test or qualification results, delivery reports,
compiled test cartridges, benchmark results, execution manifests or logs.
Keep executable tests, reproducible inputs and canonical configuration in Git;
place generated outputs in ignored build directories or CI artifacts.

Read the applicable repository instructions before engineering work. Respect
explicit user directions, repository-specific boundaries and the operating
system sandbox. After an interruption, inspect the actual source effects before
retrying; cancellation does not roll back files.

## Final quality gate

The project's final quality gate is `make -C tooling verify` from the workspace
root. Every work item requires a successful complete run covering the delivered
state before technical completion and delivery, unless the human explicitly
exempts it. Use focused checks during implementation; run the full gate at delivery
readiness. Record the manifest path, result and source revisions or fingerprints
as evidence. An earlier run or selected suites do not replace the final gate.

If subsequent changes affect the validated delivery, rerun the gate. A failed or
incomplete run prevents technical completion; correct it without skipping suites
or weakening checks. Record any explicit human exemption and its scope. The human
performs QA and completes the work.
