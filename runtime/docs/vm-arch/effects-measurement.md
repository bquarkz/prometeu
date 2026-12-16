# Candidate effects microbenchmarks

`effects_measure` is a standalone experiment, not a renderer or a proposed
pixel contract. From `runtime/`:

```sh
cargo test -p prometeu-drivers --example effects_measure
cargo build --release -p prometeu-drivers --example effects_measure
./target/release/examples/effects_measure 100 > /tmp/effects-measure.json
```

The executable checks its results before measurement. RGB multiplication uses
`(color * light + 127) / 255`; emission adds with saturation. Both preserve
color alpha. A8 coverage interpolates RGB between destination and a constant
color with the same rounding and preserves alpha. These definitions are
experimental and do not claim production source-over semantics. The independent
wide-integer reference checks all 65,536 pairs of byte values, including alpha
preservation and saturation; fused and separate multiply/add are equal for each
case. Nearest is checked by expanding source blocks independently for factors
2, 4 and 8. Fill checks the boundaries of a subspan.

Each case reports ten warmups and ordered raw nanosecond samples, mean,
nearest-rank P50/P95/P99, maximum, and count above 1/60 second. Resetting the
input and consuming a sampled checksum are outside the timed interval. The
checksum is a liveness aid, not a visual oracle. The source and destination
arrays are hot; the benchmark does not include allocation, scratch setup,
resource capture, geometry, clipping, strides, synchronization or presentation.
`nearest` copies low-resolution RGBA to a full-resolution destination; it does
not include light multiplication. Scratch bytes report the small nearest source,
not the entire live working set. Clear writes a full-resolution RGBA array.

The 0/1/4 setting repeats a pass over the same full-screen destination. Thus
four represents complete overlap and cumulative work, not four independently
composed layers or an implementation of effects on Prometeu layers. Reported
work pixels count rewrites, while unique destination pixels count the union.
Estimated logical bytes assume four bytes per RGBA read/write, one per A8
coverage read, and one destination read per pass. These are operation-model
estimates, not measured cache or memory-bus traffic. Taps count auxiliary
coverage/light/emission samples per work pixel, including two for separate or
fused light plus emission. MP/s uses work pixels and mean time, and includes
loop/timing overhead, especially for the zero-pass control.

The experiment does not cover cropped or partially overlapping layers, full
scene integration, effects on arbitrary layer order, alternative alpha models,
allocation/RSS, ARM handheld sustained operation, or an aesthetic comparison.
It provides no evidence that these candidate kernels should be adopted. Run
independent repetitions under a recorded host, release toolchain and environment;
compare paired operations on the same host without concurrent workloads.
