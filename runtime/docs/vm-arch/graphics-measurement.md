# Graphics measurement

The fixed machine target is 640×360 RGBA8888 at 60 Hz, defined by
`prometeu_hal::graphics_contract`. A frame is 921,600 bytes; this is not the total
graphics memory cost. The desktop constructs hardware and an asynchronous local
backend, each with front/back storage. Those four surfaces alone occupy
3,686,400 bytes before published frames, CPU staging, caches, assets and GPU memory.

Measure three different quantities:

| Quantity | Meaning |
|---|---|
| Host ticks and completed VM frames | Logic scheduling; a logical frame can span several host ticks |
| New published frames | Newly produced images identified by frame ID and ownership/epoch; identical pixels still count as new production |
| First presentations and repeats | Host submission of a new identity or the same identity; neither proves physical scanout time or display refresh |

The desktop title labels its existing slice counter as host ticks/s. Successful
worker presentations classify identities including ownership, so frame zero in a
new session is not a repeat. Occluded surface acquisition and failed render calls
do not mark a successful presentation. Existing bounded handoff, frame repetition
and VM pacing remain unchanged.

For opt-in desktop diagnostics set `PROMETEU_GRAPHICS_METRICS` to an output JSON
path and close the application normally. Host statistics export API presentation
latency; the render worker appends `.renderer.jsonl` records containing counters
and bounded `(frame_id, render_us, publish_us)` samples on shutdown. Render time
includes the backend's owned-frame copy; sink publication is separate. Sampling
retains at most the last 16,384 measurements. Clock/storage overhead is present
only when detailed sampling is enabled, except for the host API timer. API timing
includes upload/submit/present calls, not physical scanout latency. A synchronous
headless or Studio path is not an asynchronous worker measurement.

The current session-based desktop also composes synchronously: the worker is
installed on the OS's global runtime, while guest sessions own separate runtimes.
Consequently its worker report can correctly contain zero submissions even when
the active session produces images. Do not interpret those zeros as renderer FPS.
The desktop observes the hardware's completed front-buffer swap count for local
redraw, including native Hub/Shell publications that execute no VM frame, and
host presentation counters cover both the synchronous surface and worker frames.
Connecting the worker to session lifecycles is a separate architectural change.

For a bounded run of the actual desktop runner (including boot, without discarded
warmup), build and run the measurement executable from `runtime/`:

```sh
cargo build --release -p prometeu-host-desktop-winit --example desktop_measure
PROMETEU_GRAPHICS_METRICS=/tmp/desktop.json ./target/release/examples/desktop_measure test-cartridges/dummy-boy 10
```

The duration controls only termination of this example, not VM timing. It uses
the production host implementation and normal teardown to flush diagnostics.
On macOS it activates its window to permit visible-surface measurement. The
summary reports active-session completed frames and synchronous publications;
`desktop.json` reports first/repeated API submissions and presentation latency.
An occluded window may make API calls without submitting an image: compare the
counters, and do not report those calls as successful presentations. Repeated
physical scanouts of a retained image are not observable with these counters.

The reproducible controlled scenario and headless VM harness are invoked through
`tooling/scripts/graphics-measure.py` from the workspace. The wrapper builds
release, emits JSON/CSV, records source/environment, and uses `wait4` for the exact
measured process's peak resident memory (not the compiler's peak). Allocation
instrumentation in the controlled executable measures requested live/peak heap
bytes and allocations, not allocator overhead or GPU memory.

The controlled scenario renders four tile layers, 512 accepted sprites distributed
across the target, and an overlay. It times rasterization, owned publication, RGBA
staging and their total including cache materialization. It deliberately
materializes the cache fully to keep the workload reproducible; this is not a
claim about normal incremental-cache throughput. The optional mixed scenario
uses 8/16/32/8 tiles. Warmup is 120 frames; the default measured count is 600.
`--incremental` instead applies the resolver's refresh requests after moving each
cache window. `--no-tilemap` draws the same 512 submitted sprites on black,
with the same overlay, but does not run the resolver. The trajectory is
`(frame % 71, frame % 43)` including warmup; its periodic wrap is a deliberate
discontinuity, not a steady single-direction scroll. The tilemap and no-tilemap
images differ by design; compare their work, not their pixels.

For a separate correctness run, combine `--incremental --verify` (optionally
with `--mixed`). Each warmup and measured frame is compared pixel for pixel
against a second fully materialized cache. Verification does extra work and its
timings and allocation totals must not be used as reference performance data.
Controlled JSON includes per-frame nanosecond samples in acquisition order and
per-frame FNV-1a word checksums; checksums help identify mismatches but do not
replace a byte comparison. The `total` interval includes cache preparation,
raster, owned publication, staging and the existing sampled-pixel checksum;
its stages are nested within it and must not be added to it. Full-frame hashes
and verification execute after this interval. Allocation counters include
warmup and fixture setup. Rendered-sprite counts are not independently observed.
Use the same arguments and executable when comparing runs, collect independent
repetitions and alternate paired scenario order. For example:

```sh
python3 tooling/scripts/graphics-measure.py --output /tmp/full --frames 600
python3 tooling/scripts/graphics-measure.py --output /tmp/scroll --frames 600 --incremental
python3 tooling/scripts/graphics-measure.py --output /tmp/sprites --frames 600 --no-tilemap
python3 tooling/scripts/graphics-measure.py --output /tmp/check --frames 600 --incremental --verify
```

The headless scenario instead boots a real cartridge, advances logical frames and
captures owned output without realtime pacing. It does not measure a GPU.

Compare matching workloads/builds and report mean, p95, p99, maximum, counts over
the approximately 16.67 ms budget, process memory, buffer bytes and limitations.
Do not infer battery life, physical display frequency, ARM64 handheld qualification
or universal performance from desktop results. H700/RK3566 remain future physical
qualification candidates. The existing cartridge stress generator is only
minimally adapted to this target; its broader redesign is separate work. Its
requested sprite count exceeds the 512 accepted slots, so requests must not be
reported as rendered sprites.

A separate bounded presentation-sampling mode is available in the same desktop
example. It retains the normal event loop and API presentation path. Set a
sufficient timeout for boot and 720 successful Game submissions:

```sh
cargo build --release -p prometeu-host-desktop-winit --example desktop_measure
PROMETEU_GRAPHICS_METRICS=/tmp/desktop-api.json ./target/release/examples/desktop_measure /path/to/cartridge 60 samples > /tmp/desktop-samples.json
```

The first 120 successful Game submissions with verified ownership are warmup;
the next 600 are measured. Other app modes, missing identities, render errors and calls
where the render callback did not run do not advance that count: their reason,
duration and whether they occurred during warmup are recorded separately.
The example opts in to recording the ownership and frame ID of each coherent
Hardware submission at the front-buffer swap. A direct swap clears this metadata.
The sampler accepts a synchronous publication only when that captured ownership
matches the currently active session; missing or mismatched metadata is rejected.
Worker identities are already carried by their owned frames. Earlier runs made
before this identity capture cannot be retrospectively qualified. `no_render`
does not prove a specific cause such as occlusion. A timeout,
window close or render error may leave the sequence incomplete; the example
prints its partial report and exits unsuccessfully in that case. Its report
contains ordered per-submission API durations, ownership epoch, app ID, source,
identity and whether the same identity was previously submitted, plus mean,
P50/P95/P99, maximum and count over 1/60 second. Accepted samples use the actual
submission frame ID and identify whether it came from the worker or the
synchronous path. A repetition means the same source, ownership and frame ID
was previously accepted since sampling began, including warmup, even if other
frames were presented in between. Global
host and legacy metrics still include boot and are not restricted to this
window. API timing excludes physical scanout and does not establish refresh,
photon timing or physical deadline misses. Run on a visible surface and record
host/desktop conditions; no GUI run is implied by implementing the protocol.

The headless cartridge JSON includes ordered measured `advance_ns` and
`capture_ns` values with logical frame index, frame ID and ownership, and P50
alongside the existing statistics. Building the per-frame report happens outside
the measured intervals but can affect subsequent frames. Advance remains an
inclusive VM/render/publication interval; capture remains separate.

The replay can also measure the local backend's actual front-buffer `to_vec()`
allocation and copy independently of its composition callback. This is a
separate diagnostic timing run, not the controlled fixture's publication time:

```sh
cargo build --release -p prometeu-host-headless --features raster-measure --example blit_replay
BLIT_EXTENDED=1 BLIT_VARIANT=normal BLIT_SAMPLES=240 ./target/release/examples/blit_replay copy /path/to/oracle > /tmp/replay-copy.json
```

It checks each selected packet against the existing oracle before timing and
retains the raw ordered copy samples after 120 warmups. The interval excludes
the front/back swap and owned-frame construction, but includes observer clocks.
Use the same frames, flags, backend and independent runs for comparison; do not
sum or subtract percentiles from this and composition runs.

The opt-in desktop sample protocol also records a conservative synchronous
frame timeline when the boundaries can be correlated. Before each Game tick,
the host arms the current ownership and logical frame index. `begin` is taken
at Hardware's `begin_frame`, and survives additional slices for that same
logical frame. `raster_begin` is taken immediately before Hardware consumes the
coherent submission; `published` is taken immediately after its front-buffer
swap. A begin token is consumed at most once by a coherent Game submission with
the same ownership; the published metadata must still match the front buffer
and active session at redraw. The logical index and submission frame ID are
independent and both are retained, without comparing their numeric values. A
transition, rejected submission, interrupted logical frame or missing boundary
is excluded. No timeline clocks are read when this probe is disabled.

At redraw, `staging` begins before the synchronous RGBA conversion; `api_start`
is immediately before `pixels.render_with`, and `api_end` is after it returns.
The staging interval includes viewport setup. For each accepted, non-repeated
measured identity the report retains the ordered component durations and
`begin_to_present_return_ns`, plus P50/P95/P99, maximum, over-60Hz count and
`timeline_count` denominator. `timeline_missing`, `timeline_repeats` and
`timeline_nonmonotonic` describe measured submissions excluded from that
sequence. `timeline_superseded` counts captured synchronous publications
replaced before acknowledgement; `timeline_unmatched_begin` counts starts that
lost correlation. These latter counters include warmup. A successful 600-API
sample run can still have fewer than 600 valid timelines; use the reported
denominators and do not infer missing data. `timeline_reconciled` checks that
valid timelines plus missing, repeated and nonmonotonic samples equal the API
sample count; `timeline_complete` requires the full target of valid timelines.
Timing includes observer overhead,
queueing and any time spanning slices. API return is not physical scanout or
photon timing. Worker frames lack this synchronous timeline and are counted as
missing when applicable.
