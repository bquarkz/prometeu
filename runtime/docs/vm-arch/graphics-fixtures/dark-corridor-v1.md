# Dark Corridor fixture specification, version 1

[`dark-corridor-v1.json`](dark-corridor-v1.json) fixes the scene and replay inputs
for a future cartridge or harness. It is a specification only: the current
checkout does not thereby gain a Dark Corridor cartridge, lighting, shadows,
halos or filtered bloom. The approved Prompt 00 baseline must report which
scenarios can actually execute. Do not invent baseline timings or golden frames
for the future scene.

All coordinates are integer world pixels; rectangles are half-open. Draw floor
and solid tiles from the given 80×45 grid. Put the opaque moving box and player
in the world, then the specified foreground and finally the screen-space HUD.
The foreground is a visual occluder by layer order, not an additional shadow
caster; the solid tiles and moving box are candidate geometric occluders when a
later phase implements them. Effects are below the foreground and HUD unless a
future experiment explicitly defines otherwise. Tile solids are a set union;
the empty map is the complementary set within the world.

For keyframes `[frame, x, y]`, choose the containing consecutive pair and
calculate each coordinate independently as `a + floor((b-a)*(frame-fa)/(fb-fa))`
using mathematical floor, including for negative differences. The endpoints
are inclusive, and the next cycle starts at frame 0 after frame 599. Facing is
held from each schedule entry until the next. Flares are active for the specified
half-open frame ranges. Apply the camera rule after interpolating the player.
The replay is prescribed movement, not collision-aware gameplay; the return
leg crosses walls and is intentional. A later playable cartridge must not claim
that this path demonstrates collision handling. No clock, random seed, user
input or physics is used; frame index completely determines inputs.

The three lights overlap near (528, 352). Their RGB, radii, cone angle and
intensities are inputs, not a promise of a particular attenuation, falloff,
shadow softness, blending model or output pixel. Future phases must specify
those formulas and rounding before generating an independent expected image.
The box moves across the overlapping light region. Capture frames bracket flare
activation and deactivation, camera movement, overlap and the cycle boundary.
Additional edge tests must position an emitter just inside and outside the
actual finite support beyond each viewport edge, including corners; their exact
coordinates depend on the implemented support and cannot be fixed here.

Use the same timeline and sprites for the tilemap-on and tilemap-off controls;
tilemap-off removes both tile pixels and tile-derived blockers. A separate
no-effects control retains geometry, foreground and HUD and draws no light,
emission or scratch passes. Where an effect is implemented, compare lighting
only, lighting plus precalculated halo and filtered bloom if adopted. Rendering
HUD after the world and foreground after world effects is a required fixture
check; sample actual pixels and preserve full frames, not just checksums. A
future shadow fixture must independently exercise a box between light and target,
a tile blocker, an unblocked target, overlapping lights, an emitter outside the
viewport and a moving blocker. Explicitly identify whether emission is an
independent halo or is occluded; do not infer one from light occlusion.

## Comparison protocol for phases 01–05

Before each change, preserve both the Prompt 00 baseline and the immediately
preceding revision, source and binary fingerprints, complete oracle bytes and
hashes, fixture version, build flags, toolchain, hardware, thermal and power
state where observable, seed or deterministic timeline and exact commands.
Keep the original baseline immutable. Capture the old visual reference before
instrumentation or raster changes. For new effects, first specify an independent
reference including representation, alpha, color rounding, layer order, clipping,
support and expected pixels; preserve the disabled control. Never regenerate an
old oracle to make a regression pass.

Use matched frame sequences and independent release processes, with 120 warmup
and 600 measured frames per run, three runs per scenario as the starting budget;
alternate pair ordering and extend collection when variance prevents a useful
comparison. Keep diagnostic counters in separate runs. Preserve ordered raw
samples, run identifiers, failure and timeout counts. Report absolute and
relative changes against both baselines, per-run dispersion, mean, P50/P95/P99,
maximum and counts above 16.67 ms with denominators. A short run or headless
result is not physical handheld qualification. Keep desktop API submission,
first/repeated presentation and physical scanout distinct.

| Phase and Work | Paired controls and stage measurements |
|---|---|
| 01, WRK-0032: world coordinates and viewport culling | Identical objects and camera; candidate versus visible bounds, accepted and actually drawn sprites, overhangs and sources beyond the viewport. Compare full frames and CPU spent on culling versus raster work saved. |
| 02, WRK-0030: spatial queries | Same seeded or fixed objects and queries versus an exhaustive independent query; report result equivalence, examined candidates, returned objects, update cost, query time, memory and crossover by density. |
| 03, WRK-0031: blitter and layer composition | Compare same operations and scenes, exact RGBA including alpha, row preparation and cache, per-operator pixels examined/written including rework, bytes and allocation/copy costs; vary layer count and overlap. |
| 04A, WRK-0033: light and emission | Disabled versus enabled, exact independent reference when formulas exist; measure source preparation, mask raster, scratch clear, upsample and composition per layer, taps, touched and unique pixels, memory, full frame cost and overlap. |
| 04B, WRK-0034: hard shadows | Matched lights and blockers with unoccluded control; independently verify geometry and masks. Count obstacles/edges/queries and spans, and separate geometry, mask raster and combination; include moving box and off-screen sources. |
| 04C, WRK-0035: tilemap occlusion | Match geometry and frames with static cache enabled/disabled; measure construction, invalidation, rebuild, retained bytes, query candidates and frame cost; include tile edits and no-tilemap control. |
| 04D, if authorized: penumbra | Separately specify soft-shadow reference, support, taps and scratch. Compare against hard shadows and effects off; record rejection as well as adoption. |
| 05, WRK-0036: perceptual effects | Compare same camera/frame with lighting alone, halo and filtered bloom only if implemented. Measure support, overscan, clear, downsample/filter/upsample, per-layer composition, taps, memory and whole-scene cost. Preserve foreground/HUD and outside-support edge tests. |

For all phases, compare preparation, load, RAM, copies and synchronization as
well as the changed stage to expose shifted cost. Use byte comparisons for
unchanged legacy output and independent expected results for newly defined
effects. A 640×360 pass is 230,400 pixels or 13.824 MP/s at 60 Hz; multiple
layers and passes add work. Check estimates against measured end-to-end scenes,
including a real packaged Beacon workload and controlled dense scene. A future
implementation should add executable fixtures and record their hashes without
changing this specification silently; increment its version when inputs change.
