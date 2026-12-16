# GFX Peripheral (Graphics System)

Domain: virtual hardware: graphics
Function: normative


## 1. Overview

The **GFX** peripheral is responsible for generating images in PROMETEU.

PROMETEU logical render production is separate from render implementation:

```text
domain buffers during logical frame
-> RenderManager closes buffers
-> RenderSubmission snapshot
-> render surface / implementation consumes submission
-> RGBA8888 surface publication
```

The GFX peripheral remains the classic local raster implementation for
PROMETEU's 2D output. Logical render APIs do not target `Gfx` or the
framebuffer directly.

`RenderSubmission` is the closed snapshot passed across the render boundary. It
MUST contain a frame id, the active app mode, and one typed packet:
`Game2DFramePacket` for `AppMode::Game` or `ShellUiFramePacket` for
`AppMode::Shell`. Once closed, producers MUST treat the submission as
immutable. The runtime backpressure policy is latest-complete-submission-wins;
it MUST NOT accumulate an unbounded frame queue.

The platform layer is the runtime-facing implementation boundary for render
handoff. Runtime and firmware code publish completed frames through typed
platform services such as `RenderSubmissionSink`, and they access Game 2D
composition through `Game2DFrameComposer`. They MUST NOT depend on a monolithic
hardware bridge, mutable `Hardware`, mutable `Gfx`, or live `FrameComposer`
reference as the render handoff contract.

The current 2D graphics model is based on:

- framebuffer
- tilemaps
- tile banks
- priority-based sprites
- composition by drawing order

---

## 2. Resolution and Framebuffer

### Base resolution

- **640 × 360 pixels**
- aspect ratio exactly 16:9
- scalable by the host (nearest-neighbor)

This is the machine's only native target, at **60 Hz**. The authoritative Rust
definitions live in `prometeu_hal::graphics_contract` in the existing HAL crate.
Hosts MUST NOT choose a VM resolution from their physical display dimensions.
No 480×270 compatibility mode, runtime resolution switch or legacy-content
adapter is provided.

A packed native surface contains **230,400 pixels**, **921,600 bytes** and a
stride of **640 pixels / 2,560 bytes**. Stride units remain explicit in each
interface: `OwnedRgba8888Frame::stride_pixels` is measured in pixels.

At 1280×720 the host presents at integer 2×. Otherwise it uses the largest
integer scale that fits, centered with bars, or proportional reduction if the
surface cannot fit 1×. Reduction also uses nearest-neighbor. The aspect ratio
MUST remain 16:9. Physical surface coordinates, including HiDPI and resize,
determine the presentation rectangle and its inverse input transform.

### Pixel format

- **RGBA8888**
- 8 bits Red
- 8 bits Green
- 8 bits Blue
- 8 bits Alpha
- canonical raw channel order: **RGBA**

The framebuffer alpha channel may carry meaningful runtime output. The runtime
MUST NOT force the published front buffer alpha channel to `255` as a blanket
contract.

Color values in the runtime, HAL, host-facing framebuffer, and GFX ABI are
logical RGBA8888 values. RGB565 is not a supported runtime framebuffer,
palette, host presentation, or compatibility contract.

### Published owned frame

The canonical published frame value is `OwnedRgba8888Frame`. It is produced by
either the local synchronous consumer or the asynchronous render worker; the
consumer path does not change the frame contract.

`OwnedRgba8888Frame` contains:

- the logical `FrameId`;
- render ownership metadata;
- width and height in pixels;
- stride in pixels;
- an owned `Vec<u32>` containing packed RGBA8888 pixels in canonical RGBA
  channel order.

The pixel vector is owned by the published frame. Consumers may copy it into a
host upload buffer, retain it as the latest published frame, or repeat it for a
host redraw. Consumers MUST NOT interpret the frame as a native texture,
swapchain image, window handle, or host GPU resource.

---

## 3. Double Buffering

The render surface implementation maintains the concrete buffers needed to
publish a frame. The classic software implementation uses:

- **Back Buffer** — where the frame is built
- **Front Buffer** — where the frame is displayed

Per-frame flow:

1. Game or Shell code mutates mode-specific domain buffers during the logical frame.
2. `RenderManager` closes the active buffers into an immutable `RenderSubmission`.
3. The render surface implementation consumes the submission and rasterizes to its back buffer.
4. The render surface publishes the completed RGBA8888 surface.
5. The host displays the published surface.

This guarantees:

- no tearing
- clear per-frame synchronization
- deterministic behavior

---

## 4. Asynchronous Render Boundary

The asynchronous render boundary applies even when the current implementation
consumes submissions synchronously. See the [render packet](../../../runtime/crates/console/prometeu-hal/src/render_submission.rs)
and [worker implementation](../../../runtime/crates/console/prometeu-hal/src/render_worker.rs).

### 4.1 Complete packet contract

`RenderSubmissionPacket::Game2D` MUST be a complete frame description for the
Game 2D render consumer. The consumer MUST NOT bypass the packet by consulting
live VM state, live `FrameComposer` state, or mutable runtime state.

For Game 2D, the required composition order is:

```text
composer tilemap/layers/sprites/HUD
-> buffered gfx2d primitives
-> publication/present
```

`gfx2d.*` primitives are therefore a final Game 2D overlay. This is true for
both active-tilemap frames and no-tilemap frames.

### 4.2 Resource boundary

Submissions MUST remain small and owned. Heavy resident resources such as glyph
banks, tilemap banks, asset payloads, and viewport cache materializations MUST
NOT be copied into each submission.

Submissions SHALL carry stable resource IDs or handles. The render consumer may
resolve those IDs through read-only resource APIs. Resource installation,
resolver updates, viewport cache refreshes, and bank residency changes belong
to the logical/runtime side before handoff, or to an owning service. They MUST
NOT require the render consumer to hold mutable VM, `Hardware`, `Gfx`, or
`FrameComposer` references.

Read-only resource APIs expose compact lookup by ID. They do not expose mutable
bank state, `Arc` ownership as part of the contract, copies of whole banks, or
snapshot payloads. The implementation may choose its internal sharing mechanism,
but the render boundary contract is ID-based read-only access.

Local host implementations may keep a concrete hardware object internally as a
platform implementation detail. That object is not part of the runtime-facing
render boundary; the boundary is the typed platform service set.

Closing a logical Game frame MUST fix a coherent set of installed TILEMAP and
GLYPH versions for its complete commands. Capture and a concurrent batch of
graphic installations MUST observe either the complete previous set or the
complete next set. The consumer MUST use the captured set for geometry, tile
descriptors, palettes and sprite pixels until drawing finishes. Later installs
MUST NOT change the image of an already closed frame.

A TILEMAP binding follows its slot. READY and a pending commit leave the
previous installed version visible. The first frame closed after installation
in the bound slot MUST use the new version without another bind. Installing in
another slot leaves the current binding unchanged until the game binds that
slot. Missing resources at closure MUST NOT resolve to later installations.

Handles MUST be isolated by render ownership context. Their implementation
retains the captured versions while a submission is pending or being drawn,
without copying bank payloads or blocking the producer on the worker. Synchronous
and worker consumers MUST produce identical pixels for the same closed frame,
regardless of their prior rendering history.

The local implementation captures the complete packet through the platform's
Game frame composer. Installed graphic banks and the glyph dependency index
share one publication boundary. The opaque handle retains only referenced
immutable bank allocations, deduplicating aliases. Consumers read through the
closed handle; they do not hold the publication lock while drawing. Its context
generation is invalidated on cartridge shutdown. Low-level unclosed composer
buffers remain local construction helpers, not runtime handoff snapshots.

### 4.3 Handoff

The first asynchronous Game render model uses a single pending slot with
latest-wins semantics:

- publishing a new submission replaces the previous pending submission;
- replacement before consumption is counted as a render drop;
- the render consumer takes ownership of the pending submission;
- the VM/producer MUST NOT block on render consumption, raster completion, or
  present completion.

Replacing a pending submission releases its resource retention. A submission
already being drawn retains its own captured versions until use ends, including
error paths. Context changes and shutdown MUST release discarded submissions
and prevent their handles from resolving resources in another context. Published
framebuffer ownership MUST NOT prolong the resource retention of the submission
that produced it.

The consumer status is telemetry. It is not a semantic ACK to the VM.

The real render worker consumes owned `RenderSubmission` values from this
single-slot handoff and publishes owned `OwnedRgba8888Frame` values. The
producer path MUST remain non-blocking with respect to worker rasterization and
host present. A slow worker can cause replacement/drop telemetry, but it MUST
NOT create an unbounded queue or stall VM logical frame production.

A local synchronous consumer consumes the same immutable `RenderSubmission`
through the same render backend and publishes the same canonical
`OwnedRgba8888Frame` before returning. It does not use the asynchronous
single-slot handoff and therefore does not weaken or reinterpret the worker's
non-blocking producer contract. A host may select this path when an explicit
synchronous observation boundary is part of its host contract.

### 4.4 Frame pacing

Game logical frames are paced by the runtime frame scheduler, not by render
worker ACK. The intended cadence is one Game logical frame per frame tick and
at most one pending submission ahead of the consumer.

`FRAME_SYNC` remains the canonical end of a VM logical frame. Cycle/time budget
is evidence for certification, watchdog, diagnostics, and overrun reporting; it
MUST NOT be used as the normal mechanism for cutting a logical frame short.

If a Game logical frame overruns the display cadence, logical frames remain
sequential. The render consumer may repeat the last valid frame, and telemetry
records the overrun/repeat. The VM MUST NOT produce catch-up frames to skip
from frame `N` to frame `N+k`.

Repeating a frame means reusing the latest published `OwnedRgba8888Frame`
without recomposing, rerunning VM code, or consuming a new submission. Repeat
behavior is presentation cadence behavior, not guest-visible execution.

### 4.5 AppMode policy

Render execution policy is explicit by pipeline/AppMode:

- `AppMode::Game` is frame-paced and may use a render worker when the
  host/runtime supports it, with local synchronous fallback.
- `AppMode::Shell` is lifecycle-driven and local/synchronous by default.
- Shell VM-backed apps follow Shell lifecycle; they do not declare an
  independent frame-paced game workload under this contract.
- Splash, crash, and hub/system screens follow Shell/local policy unless a
  later decision defines a more specific policy.

### 4.6 Ownership and epoch

Every submission that may cross an asynchronous boundary MUST carry render
ownership metadata: at minimum frame identity, app mode, app identity where
available, and render epoch/generation.

Foreground visual-owner transitions MUST advance the active render epoch or
equivalent generation through a central runtime render manager. The render
consumer MUST check ownership before present and MUST discard stale submissions
whose ownership no longer matches the active owner.

Transitions that invalidate stale render work include:

- Game to Shell/Hub;
- Shell/Hub to Game;
- crash screen takeover;
- splash or system screen takeover;
- cartridge or app swap, even if `AppMode` remains unchanged;
- shutdown/stop.

The same physical surface may be reused by multiple visual owners, but logical
ownership MUST remain explicit.

Game pause/resume, foreground stack behavior, and coexistence of a paused Game
with VM-backed Shell apps are defined by the foreground/lifecycle contract. The
render boundary's responsibility is narrower: foreground owner changes MUST
advance ownership, stale submissions MUST be discarded, and visual return to a
resumed Game MUST wait for a valid submission from the current ownership epoch.

### 4.7 Render telemetry

Asynchronous render is best-effort observable, not a VM-visible handshake.
Render drops, stale epoch discards, repeated presents, render errors, and
present errors MUST be recorded for host diagnostics, debugging, profiling, and
certification evidence. VM program semantics MUST NOT depend on whether a
submission was consumed or presented.

Minimum render telemetry includes:

- produced submissions;
- replaced-before-consume submissions;
- consumed submissions;
- presented frames;
- repeated presents;
- render errors;
- present errors;
- stale epoch discards;
- shutdown discards;
- last produced, consumed, presented, dropped, and error frame IDs;
- active render epoch.

### 4.8 Shutdown and typed failures

Render worker shutdown is bounded and observable. A shutdown request MUST
wake a waiting worker, discard pending submissions that will not be consumed,
and either join within the configured timeout or report a typed shutdown
failure.

Worker backend failures, sink publication failures, stale ownership discards,
panic capture, and shutdown timeout are typed render worker outcomes. They are
recorded through telemetry and diagnostics; they do not become VM-visible ACKs.

---

## 5. PROMETEU Graphical Structure

The graphical world is composed of:

- Up to **16 Tile Banks**
- **4 Tile Layers** (scrollable)
- **1 HUD Layer** (fixed, always on top)
- Sprites with priority between layers

### 5.1 Tile Banks

- There are up to **16 banks**
- V2 tilemap banks have a fixed square size of 8, 16, 32, 64, or 128 pixels.
- V2 sprite and UI banks contain independently sized glyphs with positive
  dimensions in multiples of 8.
- A bank is a graphics library:
  - environment
  - characters
  - UI
  - effects
- `assets.pa` tile-bank payloads use a serialized representation distinct from runtime memory:
  - v2 stores contiguous row-major `u8` indices per glyph, addressed by ID
  - legacy v1 sheets use packed `4bpp` indices expanded to `u8` at decode

### 5.2 Layers

- There are:
  - 4 Tile Layers
  - 1 HUD Layer
- Each layer points to **a single bank**
- Sprites can use **any bank**
- HUD:
  - does not scroll
  - maximum priority
  - generally uses 8×8 tiles

---

## 6. Internal Model of a Tile Layer

A Tile Layer **is not a bitmap of pixels**.  
It is composed of:

- A **logical Tilemap** (tile indices)
- A **Border Cache** (window of visible tiles)
- A **Scroll Offset**

### Structure:

- `bank_id`
- `tile_size`
- `tilemap` (large matrix)
- `scroll_x`, `scroll_y`
- `cache_origin_x`, `cache_origin_y`
- `cache_tiles[w][h]`

---

## 7. Logical Tilemap

The tilemap represents the world:

Each cell contains:

- `tile_id`
- `flip_x`
- `flip_y`
- `priority` (optional)
- `palette_id` (optional)

The tilemap can be much larger than the screen.

---

## 8. Border Cache (Tile Cache)

The cache is a window of tiles around the camera.

Example:

- Screen: 640×360
- 16×16 tiles → approximately 40×23 visible (the last tile row has 8 visible pixels)
- Current runtime cache sizing with 16×16 layers: 45×27 tiles

The final 16×16 tile row has eight visible pixels. With 32×32 tiles the aligned
viewport is 20 columns and 11 complete rows plus eight pixels. With 8×8 tiles it
is 80×45. Camera offsets may expose partial tiles at any edge. Mixed-size layers
remain supported; the resolver's movement threshold must not oscillate between
adjacent anchors when a layer tile is larger than the tilemap's minimum tile.
Native height is always 360, never rounded to 352 or 368.

It stores tiles already resolved from the tilemap.

---

## 9. Cache Update

Every camera update MUST materialize all newly exposed tiles before tilemap
composition. The resolver owns the master anchor, per-layer anchors, hysteresis
and refresh requests; the cache owns the materialized entries and ring mapping.
Tilemap and glyph banks retain their canonical content and resident identity.

### 9.1 Coordinates and numeric domain

`composer.set_camera(x, y)` accepts signed Int32 top-left pixel coordinates,
including negative values, both extremes and positions outside the tilemap. The
requested coordinates remain unchanged in closed Game 2D packets and snapshots.
Clamping a cache anchor MUST NOT clamp the requested camera or its public domain.

Each layer retains the existing parallax transformation:

```text
layer_camera = Int32_saturating(floor(f32(camera) * parallax_factor))
```

This includes the existing f32 quantization and saturating conversion. Finite
negative and large factors remain admitted; asset validation rejects nonfinite
input factors. Changing the multiplication to f64 changes this transformation
and is not part of coordinate-overflow handling. Admitted empty tilemap axes and
u32 tilemap dimensions MUST NOT produce invalid clamp bounds.

Centers, drift, tilemap/cache bounds, pixel-origin products and source offsets
MUST use a sufficiently wide integer representation; the current implementation
uses Int64 for these calculations and for `LayerCopyRequest` source offsets.
The guest ABI, asset layout and Game 2D packet layout remain unchanged.

The Gfx consumer computes tile-local screen coordinates in the wide domain. For
an axis with local tile coordinate `p`, tile size `t` and screen extent `s`, it
discards the tile if `p >= s` or `p + t <= 0`, before narrowing for pixel drawing.
A surviving tile satisfies `-t < p < s`; for the native 640×360 viewport and
tiles up to 32 pixels these local coordinates and subsequent pixel additions
fit Int32. Distant off-tilemap positions MUST NOT overflow while being clipped.

### 9.2 Anchor movement and hysteresis

The first update selects each anchor using Euclidean floor division of its
camera center by tile size, then clamps the anchor to the tilemap/cache bounds.
Subsequent updates preserve the previous anchor until its hysteresis stopping
bands are exceeded. In particular, selecting an anchor afresh from the camera
every frame is not equivalent: the anchor may depend on camera history.

For tile size `t`, previous anchor `a` and wide camera center `c`, the equivalent
bounded transition for an axis is:

```text
B = max(hysteresis_safe, hysteresis_trigger, t / 2)
d = c - (a * t + t / 2)
if abs(d) <= B: retain a
otherwise: a += sign(d) * ceil((abs(d) - B) / t)
then clamp the anchor using wide tilemap/cache bounds
```

Runtime hysteresis thresholds are nonnegative. The half-tile floor prevents
mixed-size layers from stepping past the center and immediately stepping back.
Anchor advancement MUST perform bounded arithmetic per axis/layer, without
walking tiles in proportion to raw camera distance.

### 9.3 Partial refresh and jumps

For a layer cache of `w × h` tiles and anchor displacement `(dx, dy)`:

- Initialization, tilemap reset and existing invalidations retain their full
  materialization behavior.
- If `abs(dx) >= w` or `abs(dy) >= h`, the old and new windows have no overlap.
  Refresh the full region of that layer once.
- With overlap, refresh only the newly exposed rows, columns or corner strips.
  Corner strips MUST NOT materialize their intersection twice.
- Without displacement or invalidation, no refresh is required.

Move the logical ring window before applying its refresh requests. All indices
and regions MUST lie within the cache. Fast movement can expose multiple rows
or columns in one frame; a jump can require the full window. A one-row/column
limit MUST NOT leave newly exposed tiles stale.

For overlapping diagonal movement, the exposed area is
`abs(dx) * h + (w - abs(dx)) * abs(dy)`, at most `w * h`. Consequently a camera
update materializes at most the sum of the four layer-cache areas, and emits a
number of requests bounded by cache geometry. There are two master-axis and
eight layer-axis calculations. These limits are independent of raw camera
distance; they do not bound guest execution or asset loading costs.

---

## 10. Cache as Ring Buffer

The cache is circular:

- Does not physically move data
- Only moves logical indices

Access:
- `real_x = (cache_origin_x + logical_x) % cache_width`
- `real_y = (cache_origin_y + logical_y) % cache_height`

---

## 11. Canonical Game Projection

Game mode uses a typed Game 2D submission. `composer.*` owns high-level Game 2D
frame composition: tilemap binding, camera, sprites, HUD, and frame orchestration.
`gfx2d.*` owns Game 2D primitives only. Both domains are mutable while the
logical frame is being produced and are closed by `RenderManager` into a
`Game2DFramePacket`.

For each Game 2D packet:

1. For each Tile Layer, in order:
  - Rasterize visible tiles from the cache
  - Apply scroll, flip, and transparency
  - Write to the render surface's working buffer

2. Draw sprites:
  - With priority between layers
  - Drawing order defines depth

3. Draw HUD layer last

4. Draw buffered `gfx2d.*` primitives according to the Game 2D packet contract.

`composer.set_background(color)` selects a canonical RGBA8888 background for
the current frame, before tilemaps, sprites and HUD. It is reset by frame begin.
An omitted background retains the previous no-tilemap behavior; tilemap frames
default to black. An explicit `gfx2d.clear` remains a final overlay command.

`composer.emit_hud_glyph(bank, glyph, palette, x, y)` submits a native-size
GLYPH tile at screen-space Int32 coordinates. Submission order is drawing order;
only the screen clips it. The HUD has a separate budget of 512 glyphs and a
single resident glyph-bank slot per frame. Tile and palette must exist in that
bank. A bad argument, invalid bank/reference, changed bank identity, mixed bank
slot, or overflow rejects the whole HUD batch for that frame; subsequent calls
return the first error until the next frame begins. Status values are 0 success,
2 argument out of range, 3 invalid bank/reference or changed bank identity,
6 mixed slots, and 7 overflow. The first accepted glyph pins its bank version
for the entire batch and closed packet, independently of sprite resources.

Capacity measurement: `cargo run --release -p prometeu-host-headless --example
hud_capacity_measure` from `runtime`, Apple M2 Pro arm64, rustc 1.98.1, 100
warmups and 500 samples per case. At 512 fully visible glyphs, including host
emission, resource capture, raster and present, the 8×8 opaque case measured
p50/p95/p99/max 76.875/135.542/141.167/301.500 µs; 32×32 with alpha 128
measured 341.917/362.417/372.833/382.000 µs. This raster path copies nonzero
alpha palette colors; it does not measure source-over blending. The measurement
does not include VM calls, scene layout, tilemap, sprites or a physical display,
and does not qualify a handheld target. The limit is independent of sprites.

This section describes only the Game 2D packet rendering path. Shell/system UI
uses `gfxui.*` and `ShellUiFramePacket`; it is never part of Game HUD or
`composer.*`.

---

## 12. Drawing Order and Priority

- There is no Z-buffer
- There is no automatic sorting
- Whoever draws later is in front

Base order:

1. Tile Layer 0
2. Tile Layer 1
3. Tile Layer 2
4. Tile Layer 3
5. Sprites (by priority between layers)
6. HUD Layer
7. Buffered `gfx2d.*` Game primitives

Normative boundary:

- Items 1 through 6 belong to `composer.*` Game-frame composition.
- Item 7 belongs to `gfx2d.*`.
- `gfx2d.*` primitives MUST NOT be interpreted as tilemap, sprite, camera, HUD,
  or frame orchestration.
- Shell/system UI belongs to `gfxui.*` and `ShellUiFramePacket`, not Game HUD.

---

## 13. Transparency

Transparency is represented by the alpha channel of the resolved RGBA8888
color.

Palette indices are ordinary indices. The runtime MUST NOT reserve palette
index `0` as a special transparent index. A palette entry may still be authored
as transparent by setting its alpha channel to `0`, but that is ordinary palette
data rather than a special index rule.

Glyph pixels from sprites, HUD and tilemaps use straight-alpha source-over in
drawing order, including cached tiles. Alpha zero preserves the destination and
alpha 255 copies the source. For partial alpha, let `A = sa*255 + da*(255-sa)`;
each output color channel is rounded to nearest from
`(sc*sa*255 + dc*da*(255-sa)) / A`, and output alpha is rounded to nearest from
`A / 255`. For example white `(255,255,255,128)` over opaque blue is
`(128,128,255,255)`. Clear, explicit copy and primitive blend modes retain their
own semantics.


---

## 14. Color Math (Discrete Blending)

Inspired by the SNES.

Official modes:

- `BLEND_NONE`
- `BLEND_HALF`
- `BLEND_HALF_PLUS`
- `BLEND_HALF_MINUS`
- `BLEND_FULL`

Alpha is available through RGBA8888 colors. Discrete blend modes remain part of
the classic GFX contract, and later optimization work may specialize opaque,
masked, and alpha paths.

Everything is:

- integer
- cheap
- deterministic

---

## 15. Where Blend is Applied

- Blending occurs during drawing
- For canonical game composition, the result goes to the back buffer during composition
- For `gfx2d.*` and `gfxui.*` primitives, the result is applied when the render
  surface consumes the closed packet for the active app mode
- There is no automatic GPU-style post-processing pipeline

---

## 16. What the GFX DOES NOT support

By design:

- Shaders
- Modern GPU pipeline
- HDR
- Gamma correction
- RGB565 compatibility framebuffers
- fade fields, fade syscalls, or fade packet members
- multi-format backend selection
- render-thread ownership as part of this contract

---

## 17. Performance Rule

- Layers:
  - only update the border when crossing a tile
  - never redraw the entire world
- Rasterization:
  - always per frame, only the visible area
- Sprites:
  - always redrawn per frame

---

## 18. Transitions and Removed Fade Contract

The previous special fade model is not part of the canonical render contract.
Current render packets, syscalls, and ABI domains MUST NOT expose frame fade,
HUD fade, fade levels, fade colors, or equivalent inherited fade state.

Future visual transitions between Shell and Game belong to `RenderManager`.
They are not owned by `composer.*`, `gfx2d.*`, `gfxui.*`, `Game2DFramePacket`,
or `ShellUiFramePacket`.

Rules:

- render domain packets MUST NOT contain fade fields;
- public render syscalls MUST NOT expose fade controls;
- render implementations MUST NOT treat fade as an inherited post-processing
  habit;
- transition work requires an explicit `RenderManager` contract or a later
  decision.

---

## 19. Palette System

### 19.1. Overview

PROMETEU uses **exclusively** palette-indexed graphics.

There is no direct RGB-per-pixel mode.  
Every graphical pixel is an **index** pointing to a real color in a palette.

---

### 19.2. Pixel Format

V2 stores one `u8` palette index per pixel, with valid values `0..23`.
Legacy v1 stores `4bpp` values `0..15`. All indices, including zero, are
ordinary palette entries; transparency comes from the resolved alpha.
---

### 19.3. Palette Structure

A bank contains 1–64 palettes. V2 stores 24 RGBA8888 entries (96 bytes)
per palette; v1 stores 16 entries (64 bytes).

---

### 19.4. Palette Association

#### Fundamental Rule

- Each **tile** uses **a single palette**
- Each **sprite** uses **a single palette**
- The palette must be provided **explicitly** in every draw

There is no palette swap within the same tile or sprite.

---

### 19.5. Where the Palette is Defined

#### Tilemap

Each tilemap cell contains:

- `tile_id`
- `palette_id (u8)`
- `flip_x`
- `flip_y`

Runtime-facing validity rule:

- `palette_id` values are valid only when `palette_id < palette_count` for the
  resolved resident glyph bank

#### Sprite

Each sprite draw contains:

- `bank_id`
- `tile_id`
- `palette_id (u8)`
- `x`, `y`
- `flip_x`, `flip_y`
- `priority`

Runtime-facing validity rule:

- `palette_id` values are valid only when `palette_id < palette_count` for the
  referenced resident glyph bank

---

### 19.6. Color Resolution

The pipeline works like this:

1. Read the indexed pixel from the glyph
2. Validate and resolve:
  - real_color = palette[palette_id][index]
3. Apply:
  - flip
  - source-over using the resolved RGBA8888 color
  - writing to back buffer

In other words:
```
pixel_index = tile_pixel(x,y)
color = bank.palettes[palette_id][pixel_index]
destination = source_over(color, destination)
```

The `palette_id` lookup above is valid only after the runtime has established
that the referenced resident glyph bank contains that palette.

---

### 19.7. Organization of Tile Banks

Tile Banks are "strong assets":

- Tiles and palettes live together
- Export/import always carries:
  - tiles + palettes
- In `assets.pa` v1, the serialized payload is:
  - packed indexed pixels for the whole sheet
  - followed by the palette table for the same bank
- The hardware does not impose semantic organization:
  - grouping is the creator's decision
- Tooling and scripts can create conventions:
  - e.g.: palettes 0..15 = enemies
  - 16..31 = scenery
  - etc.

Runtime-facing v1 baseline:

- sheet pixels are authored and resolved as indexed values `0..15`
- serialized tile-bank payload uses packed `u4` pixel indices
- runtime may materialize the decoded bank as expanded `u8` pixel indices plus palette table

--- 

### 19.8. Metrics for Certification (CAP)

The system can measure:

- `palettes_loaded_total`
- `palettes_referenced_this_frame`
- `tiles_drawn_by_palette_id`
- `sprites_drawn_by_palette_id`

---

## 20. Syscall Return and Fault Policy

Graphics-related public ABI in v1 is split between:

- `composer.*` for Game 2D high-level frame composition;
- `gfx2d.*` for Game 2D primitives only;
- `gfxui.*` for Shell UI primitives only.

`composer.*` and `gfx2d.*` are available to `AppMode::Game`.
`gfxui.*` is available to `AppMode::Shell`. Renderers and capabilities may
differ by app mode.

Only operations with real operational rejection paths return explicit status values.

Fault boundary:

- `Trap`: structural ABI misuse (type/arity/capability/shape mismatch);
- `status`: operational failure;
- `Panic`: internal runtime invariant break only.

### 20.1 Return-shape matrix in v1

| Syscall                 | Return        | Policy basis                                        |
| ----------------------- | ------------- | --------------------------------------------------- |
| `gfx2d.clear`           | `void`        | no real operational failure path in v1              |
| `gfx2d.fill_rect`       | `void`        | no real operational failure path in v1              |
| `gfx2d.draw_line`       | `void`        | no real operational failure path in v1              |
| `gfx2d.draw_circle`     | `void`        | no real operational failure path in v1              |
| `gfx2d.draw_disc`       | `void`        | no real operational failure path in v1              |
| `gfx2d.draw_square`     | `void`        | no real operational failure path in v1              |
| `gfx2d.draw_text`       | `void`        | no real operational failure path in v1              |
| `gfxui.*` primitives    | `void`        | no real operational failure path in v1              |
| `composer.bind_tilemap_bank`   | `status:int`  | status-returning API, but missing tilemap glyph dependencies are fatal runtime errors |
| `composer.unbind_tilemap_bank` | `status:int`  | explicit orchestration-domain operational result    |
| `composer.set_camera`   | `void`        | no real operational failure path in v1              |
| `composer.emit_screen_sprite`  | `status:int`  | explicit orchestration-domain operational rejection |
| `composer.emit_hud_glyph` | `status:int` | transactional HUD glyph submission |
| `composer.set_background` | `void` | frame background in canonical RGBA8888 |

### 20.1.a Primitive domain semantics

The primitive domains have stable operational meaning:

- `gfx2d.*` is Game 2D primitive command buffering;
- `gfx2d.*` is screen-space and primitive-only relative to `composer.*`;
- `gfx2d.*` is outside tilemap, camera, sprites, HUD, and Game 2D frame orchestration;
- `gfxui.*` is Shell UI primitive command buffering;
- `gfxui.*` does not contain widget or layout policy.

Callers MUST NOT rely on stable immediate writes to the working back buffer as
the public contract for primitive drawing. Primitive calls mutate domain command
buffers that close into the active typed submission.

### 20.1.b Tilemap dependency fatal boundary

`composer.bind_tilemap_bank` remains a status-returning syscall in the public ABI, but tilemap glyph dependency absence is outside the accepted passive operational-error model.

Rules:

- the target tilemap slot may still be rejected through ordinary status-returning behavior when the tilemap itself is unavailable;
- missing glyph dependencies referenced by a resident tilemap are not a passive `status:int` case;
- if tilemap activation discovers that a layer dependency cannot be resolved to a committed glyph asset, the machine MUST fail fatally and emit a clear log;
- if tilemap composition later discovers that a layer dependency can no longer be resolved, the machine MUST fail fatally and emit a clear log;
- if tilemap activation or composition discovers that a tile references `palette_id >= palette_count` for its resolved glyph bank, the machine MUST fail fatally and emit a clear log;
- invalid tilemap palette references are tilemap dependency failures and MUST NOT be rendered through transparent, black, or default color substitution;
- runtime MUST NOT continue canonical tilemap composition after such a dependency failure.

### 20.2 Sprite emission

`composer.emit_world_sprite` and `composer.emit_screen_sprite` return `status:int`. World coordinates are translated using the final camera at frame close; screen coordinates are unchanged. The retired syscall 0x1104 requires recompilation; its replacement IDs are 0x1107 and 0x1108 respectively.

ABI:
1. `glyph_id: int` — glyph index within the bank
2. `palette_id: int` — palette index within the referenced bank; valid only when `palette_id < palette_count` for that resident glyph bank
3. `x: int` — x coordinate
4. `y: int` — y coordinate
5. `layer: int` — composition layer reference
6. `bank_id: int` — glyph bank index
7. `flip_x: bool` — horizontal flip
8. `flip_y: bool` — vertical flip
9. `priority: int` — within-layer ordering priority

Minimum status table:

- `0` = `OK`
- `1` = `TILEMAP_BANK_UNAVAILABLE`
- `2` = `INVALID_ARG_RANGE`
- `3` = `BANK_INVALID`
- `4` = `LAYER_INVALID`
- `8` = `CANDIDATE_OVERFLOW`

Operational notes:

- the canonical public sprite contract is frame-emission based;
- no caller-provided sprite index exists in the v1 canonical ABI;
- no `active` flag exists in the v1 canonical ABI;
- `palette_id >= palette_count` for the referenced glyph bank MUST return `BANK_INVALID`;
- invalid sprite palette references MUST NOT be rendered through transparent, black, or default color substitution;
- candidate overflow remains non-fatal; visible overflow is reported in closed-frame diagnostics.
- visibility uses half-open glyph bounds and the final camera. The first 512 visible candidates are admitted in submission order, then sorted by layer and priority for drawing.
- resource versions are captured once at frame close; invalid candidates are discarded independently.
- a successful emission reserves one logical candidate, not a physical slot; validation precedes the candidate capacity check.
- closed-frame counters obey `submitted = invalid + candidate_overflow + culled + visible`, `visible = admitted + visible_overflow`, and `admitted = min(visible, 512)`.
