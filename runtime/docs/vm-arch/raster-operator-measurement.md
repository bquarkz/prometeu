# Real row operator measurements

From `runtime/`, build the measurement feature without the separately
instrumented `raster-diagnostics` feature:

```sh
cargo test -p prometeu-host-headless --features raster-measure --example raster_operator_measure
cargo build --release -p prometeu-host-headless --features raster-measure --example raster_operator_measure
./target/release/examples/raster_operator_measure 100 > /tmp/operators.json
```

This invokes the production indexed-row writer through a feature-gated wrapper,
the production scalar row blender and the host hook. Copy and fill use the same
slice operations as full-coverage cache rows; they are not full Gfx commands.
Each case verifies its output against independent wide-integer source-over or
copy/fill reference before timing; guard pixels detect writes outside the span.
The indexed writer tests horizontal reversal. The host hook's actual vector
execution must be established separately with `raster-diagnostics.md`; it is
not implied by the hook's name.

Cases contain 64 contiguous independent rows of lengths 1, 3, 4, 7, 8, 16, 31,
64, 127 and 640, covering short rows and vector tails. Source datasets contain
transparent, opaque or mixed alpha and destinations have opaque or varying alpha.
Ten warmups precede ordered raw nanosecond samples. The input reset, reference
check and checksum are outside the timed interval. Each sample includes the loop
over all 64 row calls; `work_pixels` is examined row length times row count,
not necessarily pixels whose value changed. MP/s uses this numerator and mean
batch time. Alpha distribution counts describe the source dataset; fill ignores
that dataset. The arrays are warm and no cache preparation or lookup, allocation,
tile clipping, vertical flip, sprite, layer ordering or presentation is measured.
Slice boundaries model a span but do not validate actual tile clipping. Do not
infer real-scene cost by adding percentiles or from this microbenchmark alone.

The controlled `graphics_measure` now records separate paired samples for
`present` (front/back swap) and `allocate_copy` (`front_buffer().to_vec()` of
921,600 bytes), as well as `publish_owned` including both and frame construction.
The nested clocks add measurement overhead; the intervals overlap, and
percentiles cannot be subtracted or summed to infer another distribution. `total`
also includes cache, raster and staging. Compare independently repeated matching
runs and keep the original baseline unmodified.
