# Layered effects experiment

`effects_layers_measure` extends the standalone `effects_measure` candidate
kernels with separate opaque surfaces and an ordered 640×360 destination. It is
not a production rendering path or a source-over contract. From `runtime/`:

```sh
cargo test -p prometeu-drivers --example effects_layers_measure
cargo build --release -p prometeu-drivers --example effects_layers_measure
./target/release/examples/effects_layers_measure 100 > /tmp/effects-layers.json
```

Four deterministic RGBA surfaces are composited in array order, later surfaces
covering earlier ones. Their rectangles `(x, y, width, height)` are
`(0,0,480,270)`, `(160,45,400,250)`, `(80,180,480,180)`, and
`(320,120,320,240)`. They overlap partially and leave background visible. The
first 0, 1 or 4 surfaces receive independent light and emission and have their
own bounded, full-rectangle scratch. Scratch is cleared and color copied before
multiplication and saturating addition; the alpha stays 255. Unaffected surfaces
are still composed. Both separate and fused effects include the same destination
clear and full composition. The zero case is a complete no-effect scene, not an
empty render. All fixture data and scratch allocations are prepared before timing.

Every full frame is checked against an independent top-down reference that
selects the topmost rectangle for each pixel and calculates its expected color
using wide integer arithmetic. The test also compares separate and fused frames
byte for byte for each affected count. It covers overlap, background and edges;
it does not establish a general alpha or clipping contract.

Each JSON case reports per-surface areas, total affected pixels, scratch size,
full-resolution composition work, its unique union, overlap rewrites, and the
full destination clear. Logical byte counts model packed RGBA accesses: scratch
clear and color copy, then separate multiply/add or fused multiply/add, followed
by opaque composition and destination clear. All reads and writes count four
bytes per pixel even where only RGB is modified. They estimate operations, not
cache-line or bus traffic. The scratch figure excludes the pre-existing source
arrays and destination. Raw samples, percentiles and deadline counts include
clear, copy, effects and composition, but exclude allocation, setup, reference,
and checksum. The checksum is a liveness aid, not an oracle. Ten warmups are
included before recorded samples.

This intentionally limited experiment has no partial alpha, stride, clipping,
resource capture, synchronization, geometry, presentation or real game scene.
Sources are hot, and it does not prove that these operations should be adopted.
Treat 0/1/4 results as specific to these areas and overlap, not as the cost of
arbitrary Prometeu layers. Compare paired runs on a recorded host with no
concurrent workload; physical handheld qualification remains separate.
