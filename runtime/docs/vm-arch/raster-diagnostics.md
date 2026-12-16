# Opt-in raster diagnostics

This diagnostic build adds thread-local counters in the real tile row cache and
host row blender. It is separate from the timing build and its counters perturb
execution. Build and run only against an existing, preserved replay oracle:

```sh
cd runtime
cargo build --release -p prometeu-host-headless --features raster-diagnostics --example blit_replay
BLIT_EXTENDED=1 BLIT_VARIANT=normal ./target/release/examples/blit_replay check /path/to/oracle > /tmp/diagnostics.json
```

The diagnostic executable rejects `record` and `measure`; it compares every
selected frame byte for byte before reporting counts per scene. Select the same
scenes, packet sequence and row blender as the separate timing run. `BLIT_SCALAR=1`
selects the driver's scalar blender; without it the host hook uses NEON only when
compiled for AArch64 with NEON, otherwise the host scalar fallback. The output's
`row_blender` describes the selected hook, not proof of actual NEON execution.
Rebuild without `raster-diagnostics` before timing: Cargo writes both versions to
the same example path. Never compare timings from the diagnostic executable.

Cache probes count attempted lookups before a key comparison; empty misses and
collisions distinguish an unoccupied slot from a different key in the 32-slot
direct-mapped table. Hits are split by whether decoded rows already existed;
a first hit can still fail preparation. Prepared bytes count both decoded and
flipped rows allocated after a successful preparation, not allocator overhead.
Bypasses count tile attempts after the low-reuse threshold; `non_cache_tiles`
counts all tiles sent to the alternative path, including uniform fills and cases
where caching is disabled, not just indexed fallbacks. Empty/full/mixed row
counts describe visible rows visited from successfully prepared entries, before
row drawing; full means an opaque copy and mixed means the configured blender.
These are counts of repeated raster work, not unique screen pixels.

NEON groups count four-pixel groups actually processed by vector instructions;
alpha fallback groups count four-pixel groups sent to scalar because at least
one destination alpha is not opaque. Tail pixels count remaining pixels sent to
scalar after complete groups. `host_scalar_backend_pixels` counts the fallback
host hook on builds without NEON. These numbers only cover the host blend hook:
selecting the driver's scalar function directly does not increment them. All
counters cover only the calling thread, aggregate all selected frames in a scene,
and reset between scenes. They do not measure other workers, sprites, uniform
fills, total cache lookup time, source/destination bytes, hardware cache misses,
per-pixel writes, exact indexed fallbacks or physical display behavior. Zero
NEON on a scene can mean no mixed rows reached the hook, not lack of support.

Each scene also reports four `layers` records for tilemap rasterization.
`candidate_pixels` sums full cell areas across each valid cache grid before
viewport culling, including inactive and offscreen cells; this is a conservative
candidate workload, not unique pixels. The three `*_examined` counters partition
visible active tile area by successful row-cache, indexed fallback and uniform
fill path. They include transparent source pixels and repeated layer writes.
`cache_writes` counts destination elements in nonempty prepared rows; indexed
and fill writes count assignments in their respective visible spans, including
assignments that leave an identical value. These are source-level logical
assignments, not hardware stores or changed pixels. Tile counts distinguish
indexed fallback from uniform fill. Counts do not cover sprites, HUD, background
clear, effects, and non-tilemap rendering; they are not whole-frame pixel counts.
A cache row classified mixed for its full width can have an empty clipped span;
its visible pixels are still counted as examined and assigned by the blender.

Sprite observations are restricted to Game 2D sprite buckets, excluding HUD
and other primitives. `hardware_requested`, `hardware_accepted` and
`hardware_bank_rejected` count the `Hardware` composer boundary; the separate
`controller_requested` and `controller_accepted` count calls that reach the
`SpriteController`. Hardware can reject a bank before the controller; neither
counter covers callers that take another route or syscall argument validation.
`packet_sprites` and `loaded_sprites` count inputs to Gfx and those fitting its
512 slots. A replay constructs packets directly and does not issue controller
requests, so its request counts are zero and must not be interpreted as guest
requests.

`attempts` counts bucket entries; missing bank and glyph are separate. A
`visible_processed` sprite has a valid glyph and intersects the viewport; it
may be entirely transparent and is not necessarily visibly different in the
final composite. Candidate pixels are the full glyph bounds for known glyphs;
examined pixels are the clipped area. Nontransparent pixels are source pixels
with nonzero alpha; unknown alpha records failed palette resolution. Logical
assignments count destination elements touched by the selected raster path,
including transparent assignments in the prepared writer. The scalar
unprepared path skips transparent pixels. `sum_unique_pixels_per_frame` resets a
diagnostic bitmap for each rasterized frame and sums the union of sprite
assignment positions within each frame; it excludes tiles, HUD, clear and other
primitives and is not a union across the whole run. The bitmap and extra alpha
inspection execute only in `raster-diagnostics` builds and perturb performance.

The `nominal_*_read_bytes_upper` fields assume one byte per examined index, four
per palette color and four for destination, or eight bytes per written cache
pixel for source plus destination. The cache estimate includes full rows that
need no destination read. Writes assume four bytes per logical assignment.
These are conservative operation-model counts, not measured memory traffic,
cache-line transfers or compiler instruction counts. They omit metadata,
classifier, glyph lookup and other stages.

`layer-sprite-diagnostics.json` and `layer-sprite-control-diagnostics.json` are
new normal and control opt-in replays; both checked all 112 preserved frames.
`layer-diagnostics.json` remains the earlier normal receipt. Comparing all old
per-layer fields between the two normal receipts produced no differences, so the
existing `uniform8` model's tile counts remain unchanged. The diagnostic was
corrected to count scalar indexed writes only after the alpha-zero skip; earlier
instrumentation would overcount those writes for the unprepared control path.
For example the new control `alpha` scene examines 6,889,464 indexed pixels and
assigns 6,472,699 over eight packets. Do not retroactively alter earlier timing
results. In the new normal `sprites256` scene, eight packets contain 2,048
sprites, 1,960 have visible raster bounds, 478,496 pixels are examined and the
sum of per-frame unique sprite assignment positions is 427,872. These are
repeated work and per-frame unions, respectively, not per-second rates.

`sprite-acceptance-diagnostic.json` is a separate untimed Hardware fixture: one
invalid bank, 512 accepted requests and one capacity rejection. It does not
represent a full VM syscall workload. To reproduce it after building the
instrumented headless examples:

```sh
cargo build --release -p prometeu-host-headless --features raster-diagnostics --example blit_replay --example sprite_diagnostics
./target/release/examples/sprite_diagnostics > /tmp/sprite-acceptance-diagnostic.json
BLIT_EXTENDED=1 BLIT_VARIANT=normal ./target/release/examples/blit_replay check /path/to/oracle > /tmp/layer-sprite-diagnostics.json
BLIT_EXTENDED=1 BLIT_VARIANT=control ./target/release/examples/blit_replay check /path/to/oracle > /tmp/layer-sprite-control-diagnostics.json
```
