# Editor benchmark tools

These tools operate on isolated fixture projects. Native collectors require an
exclusive desktop. `prepare` and the Gradle launcher task do not type into the
editor. The positive, delay, omission and focus controls send native keys.

Build the launcher from the workspace root:

```sh
cd studio
./gradlew --init-script ../tooling/scripts/editor-benchmark.init.gradle :prometeu-app:studioEditorBenchmarkLauncher
```

The generated `prometeu-app/build/editor-benchmark/java.args` contains the exact
classpath and main class. Invoke that main class with `prepare OUTPUT` to create
the deterministic corpus. Keep all operational outputs outside source roots.

## Freeze and qualification

`observer-freeze.py` exports `inventory(command, source_roots, corpus, index)`,
`identity(manifest)` and `verify(manifest)`. Load this module with `importlib` as
shown in its regression test. `inventory` hashes every classpath file, source
file, corpus file and the corpus index. Source symlinks are hashed by their link
target text and are not followed. Compiled output directories are excluded from
source scans and included through the explicit classpath instead.

For a new cohort, include both the Studio checkout and `tooling/` in
`sourceRoots`. The tooling root covers the relocated benchmark sources and
`tooling/scripts/editor-benchmark.init.gradle`. Keep historical frozen manifests
unchanged.

A manifest contains:

- `command`: Java executable, flags, explicit `-cp`, classpath, main class.
- `sourceRoots`, `corpusDirectory`, `corpusIndex`: absolute input locations.
- `candidateFiles`: the complete `inventory` result.
- `frozenFiles`: candidate inputs plus immutable qualified control inputs.
- `protocol`, `cohort`: versioned protocol and separate cohort identity.
- `expectedRoi`, `expectedHost`: calibration geometry. Freeze these before controls.
- `batchBudgetMinutes`: preregistered total budget, at most 210 minutes.
- `controls`: the six qualified control directories, keyed by control name.

Set `studio.benchmark.stageX` and `stageY` explicitly to avoid window centering
changing with the OS work area. For initial calibration, run
`run-observer-controls.py MANIFEST OUTPUT --setup`. It records the actual ROI,
Stage geometry and output scale. Before controls, add `expectedRoi` and
`expectedHost` to the manifest and the Java properties
`studio.benchmark.expectedRoi` and `studio.benchmark.expectedGeometry`
(`x,y,width,height|scaleX,scaleY`) to `command`. Set the absolute
`studio.benchmark.stopEpochMs` safety deadline before freezing the final identity.
The deadline must still cover the entire `batchBudgetMinutes` at matrix launch,
after controls and input verification. Preflight rejects an insufficient or missing
deadline before creating output or launching a JVM. An expired identity requires
a new cohort, freeze and qualification; never extend a deadline in a qualified
manifest or resume a partial batch. Reserve time for qualification when setting
the absolute deadline; the matrix retains its own 210-minute maximum.

Run `run-observer-controls.py MANIFEST OUTPUT` to qualify all six controls.
Every receipt must identify the same `identity(manifest)`. Freeze all files listed
by each control analysis before invoking `run-observer-matrix.py --manifest
MANIFEST --output OUTPUT`. The matrix creates 35 blocks of eight conditions;
the first five blocks are warmups. Every condition uses a fresh JVM. No collector
resumes an existing output or recovers focus after arming.

Protocol `wrk0005-observer-v6` counts all 89 slots after the deliberate focus
request as undispatched and unaccepted. Depending on when the native event
arrives, the first such slot may be `focus_lost`; the rest must carry the owned
abort reason. Every key dispatch must precede the irreversible latch timestamp.
The earlier cohort's rejected validation remains preserved separately.
Protocol `wrk0005-observer-v7` also uses the inventory's symlink digest semantics
in the matrix preflight: hash the link target text without following file or
directory links. A retargeted link fails verification.

## Reading results

`replay-editor-benchmark.py` reads historical cell/capture files;
`verify-historical-editor-benchmark.py` authenticates and replays its two specific
historical archives without extracting arbitrary members.

`analyze-observer-session.py` checks the fixed schedule, ownership, native
intervals and missing attempts. `analyze-observer-control.py` also checks native
PNG classifications against known reference states. Its separate qualification
audit may observe a controlled change after the fixed window, but never changes
the fixed observer's censored outcome or `paint=0`. That audit does not run in the
matrix. Probe delays occur on the controller before enqueueing JavaFX work.

`analyze-observer-resources.py` reports sampling coverage, work, gaps and overlaps.
Free physical memory is not memory pressure. Unavailable counters and GC clock
alignment gaps remain explicit. Temporal overlap alone is not causal evidence.
Keep warmups, conditions and cohorts separate; preserve missed, omitted, censored
and aborted rows. A capture-disabled endpoint is unavailable, never zero latency.

After a focus stop, `focus-diagnostic.txt` contains a passive post-latch snapshot
before teardown. Application identity after loss is not proof of what caused it.
It contains no process arguments or environment. The diagnostic cannot reenable
input. The observed loss, all partial records and all remaining slots stay in the
output even if the foreground later changes.
