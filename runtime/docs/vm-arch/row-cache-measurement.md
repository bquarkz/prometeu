# Tile row cache probes

The `row_cache_measure` example exercises the same `TileRowCache::draw` used by
the layer rasterizer through a feature-gated fixture. It uses 8, 16 and 32 pixel
tiles with transparent, opaque and mixed palettes. Each 32-probe batch is
prepared before timing and each probe is called once. Ten warmup batches precede
100 measured batches per case in the retained three release process runs:
`graphics-baseline-wrk002f/data/row-cache{0,1,2}.json`. Raw values are batch
nanoseconds; means are also given per probe. These runs are exploratory, use fixed
case order, and do not establish clock, temperature or physical handheld behavior.

Scenarios are cold (including initial 32-slot allocation), an empty-slot miss
after allocation, a collision at slot zero, first repeat with decode/preparation,
a prepared hit clipped out of view, a prepared visible hit, and low-reuse bypass
after 64 misses. Setup, validation, and destruction occur outside the timed
interval; the measured batch includes the call loop and boolean accumulation.
The offscreen successful hits still execute clipping, so they are not pure hash
lookup. Preparation includes resizing/allocating decoded storage, palette
lookup, both forward and flipped rows, and alpha coverage classification. The
visible case uses the scalar row blender and includes clipping and raster.
Compare means of matched scenarios with caution; their differences also contain
branch, memory and loop effects. Batch percentiles cannot be subtracted to form
a percentile of differences. Actual layer traversal, uniform-fill
classification, other operators, sprite rendering and synchronization are not
included.

Each executable validates visible pixels against an independent wide-integer
source-over calculation and checks that offscreen probes preserve the destination.
The separate diagnostic build resets thread-local counters after setup, asserts
the expected miss/collision/hit/prepared-byte/bypass state and writes
`row-cache-diagnostic.json`; it refuses timing mode. The normal timing build
refuses diagnostic mode. Rebuild when changing features because both builds use
the same executable path:

```sh
cd runtime
cargo test -p prometeu-host-headless --features raster-measure --example row_cache_measure
cargo build --release -p prometeu-host-headless --features raster-diagnostics --example row_cache_measure
./target/release/examples/row_cache_measure diagnostic > /tmp/row-cache-diagnostic.json
cargo build --release -p prometeu-host-headless --features raster-measure --example row_cache_measure
./target/release/examples/row_cache_measure measure 100 > /tmp/row-cache.json
```

For example, the 16-pixel mixed case produced mean nanoseconds per probe across
the three runs: cold 99.1–100.9, miss 5.8–6.1, collision 6.8–14.0, first repeat
329.6–445.7, prepared offscreen hit 6.4–6.6, visible hit 530.5–556.6 and bypass
3.9–4.2. These small timings include loop overhead and exhibited variation;
they must not be interpreted as isolated hardware latencies or directly summed
with the scene P95. Use the actual per-scene distributions, costs and separately
collected diagnostic counts when constructing a model, and compare its mean
against the same replay's inclusive mean; disclose unmatched span lengths,
alpha, cache warmth and residual unmeasured stages.

## Clipping, flips and working set

`row_cache_spatial` exercises `TileRowCache::draw` itself with the scalar blender.
For each of 8, 16 and 32 pixel tiles, it compares the complete destination
against a separate integer source-over reference for all 49 pairs of positions
at fully outside, one pixel visible, edge, inside and the opposite edges, with
all four horizontal/vertical flip combinations: 588 cases. Each reference
uses source coordinates derived independently of the cache. A prewarmed glyph
has a deterministic, nonuniform pattern. This validates the cache's clipping
and flipped source lookup; it does not exercise sprite clipping, the host NEON
blender, the uniform-fill shortcut or the full layer pipeline.

The retained `row-spatial{0,1,2}.json` contain three release processes with ten
warmup batches and 100 measured batches per case. The seven reported positions
include inside, each edge, corner and fully outside with all flips; each batch
contains 32 separately prewarmed cache objects. Setup, validation and destruction
are outside the timer; boolean accumulation and call-loop overhead are inside.
Each working-set sequence starts from an empty cache and draws 4, 16, 32, 33
or 64 distinct keys in ascending order for four passes, offscreen, so the
measurement contains actual lookup, cache allocation and preparation but no
visible raster. `row-spatial-diagnostic.json` is a separate instrumented build;
it asserts the expected miss, collision, hit and bypass counts. Use distinct
builds for timing and diagnostics, as in the earlier probe:

```sh
cargo test -p prometeu-host-headless --features raster-measure --example row_cache_spatial
cargo build --release -p prometeu-host-headless --features raster-diagnostics --example row_cache_spatial
./target/release/examples/row_cache_spatial diagnostic > /tmp/row-spatial-diagnostic.json
cargo build --release -p prometeu-host-headless --features raster-measure --example row_cache_spatial
./target/release/examples/row_cache_spatial measure 100 > /tmp/row-spatial.json
```

For 16-pixel tiles, four passes over 33 keys produced 32 empty misses, seven
collisions, 31 first-hit preparations, 62 prepared hits and no bypass. With 64
keys, the first 64 accesses had no hits (32 misses and 32 collisions), so the
next 192 attempts bypassed cache lookup. Mean sequence times across the three
runs were 10.126–10.360 µs for 33 keys and 0.971–0.994 µs for 64 keys. **The
latter does not mean the real 64-key renderer is faster:** on a miss or bypass
this isolated fixture deliberately does not execute the external indexed
fallback, which is essential work in the actual renderer. Differences also
include different numbers of calls, allocation and preparation. The key order,
cache size and 64-probe threshold are part of the workload; other reuse patterns
can behave differently. These are exploratory host measurements, not timings
for sprites, a full scene, or physical handheld hardware.
