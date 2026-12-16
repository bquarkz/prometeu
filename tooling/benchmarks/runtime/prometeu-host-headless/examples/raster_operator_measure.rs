//! Isolated calls to production row operators; release measurements only.
use prometeu_hal::color::Color;
use std::hint::black_box;
use std::time::Instant;

const ROWS: usize = 64;
fn reference(dst: u32, src: u32) -> u32 {
    let d = dst.to_be_bytes();
    let s = src.to_be_bytes();
    let sa = u64::from(s[3]);
    if sa == 0 {
        return dst;
    }
    if sa == 255 {
        return src;
    }
    let da = u64::from(d[3]);
    let alpha = sa * 255 + da * (255 - sa);
    let mut out = [0; 4];
    for i in 0..3 {
        out[i] = ((u64::from(s[i]) * sa * 255 + u64::from(d[i]) * da * (255 - sa) + alpha / 2)
            / alpha) as u8;
    }
    out[3] = ((alpha + 127) / 255) as u8;
    u32::from_be_bytes(out)
}
fn inputs(len: usize, pattern: &str, opaque: bool) -> (Vec<u32>, Vec<u32>, Vec<u8>, [Color; 24]) {
    let palette = std::array::from_fn(|i| {
        Color::rgba(
            (i * 13) as u8,
            (i * 7) as u8,
            (i * 3) as u8,
            match pattern {
                "transparent" => 0,
                "opaque" => 255,
                _ => [0, 40, 128, 255][i % 4],
            },
        )
    });
    let indices: Vec<_> = (0..len * ROWS).map(|i| ((i * 7 + i / len) % 24) as u8).collect();
    let src = indices.iter().map(|&i| palette[i as usize].raw()).collect();
    let dst = (0..len * ROWS)
        .map(|i| {
            u32::from_be_bytes([
                (i * 3) as u8,
                (i * 11) as u8,
                (i * 19) as u8,
                if opaque { 255 } else { (i * 29) as u8 },
            ])
        })
        .collect();
    (dst, src, indices, palette)
}
fn run(
    op: &str,
    dst: &mut [u32],
    src: &[u32],
    indices: &[u8],
    palette: &[Color; 24],
    len: usize,
    reverse: bool,
) {
    for row in 0..ROWS {
        let range = row * len..(row + 1) * len;
        let d = &mut dst[range.clone()];
        match op {
            "indexed" => {
                prometeu_drivers::measure_indexed_row(d, &indices[range], palette, reverse)
            }
            "scalar" => prometeu_drivers::blend_cached_row_scalar(d, &src[range]),
            "host" => prometeu_host_raster::blend_row(d, &src[range]),
            "copy" => d.copy_from_slice(&src[range]),
            "fill" => d.fill(palette[1].raw()),
            _ => unreachable!(),
        }
    }
}
fn expected(
    op: &str,
    dst: &[u32],
    src: &[u32],
    indices: &[u8],
    palette: &[Color; 24],
    len: usize,
    reverse: bool,
) -> Vec<u32> {
    (0..dst.len())
        .map(|i| {
            let source = if op == "indexed" {
                let row = i / len;
                let x = i % len;
                let pos = row * len + if reverse { len - 1 - x } else { x };
                palette[indices[pos] as usize].raw()
            } else {
                src[i]
            };
            match op {
                "copy" => source,
                "fill" => palette[1].raw(),
                _ => reference(dst[i], source),
            }
        })
        .collect()
}
fn validate(op: &str, len: usize, pattern: &str, opaque: bool, reverse: bool) {
    let (dst, src, indices, palette) = inputs(len, pattern, opaque);
    let wanted = expected(op, &dst, &src, &indices, &palette, len, reverse);
    // Guard pixels verify row slices do not touch outside the requested span.
    let mut actual = vec![0x12345678; dst.len() + 2];
    actual[1..dst.len() + 1].copy_from_slice(&dst);
    run(op, &mut actual[1..dst.len() + 1], &src, &indices, &palette, len, reverse);
    assert_eq!(&actual[1..dst.len() + 1], wanted);
    assert_eq!((actual[0], actual[dst.len() + 1]), (0x12345678, 0x12345678));
}

// Derived from the input arrays and the selected implementation, outside timing.
// These are logical operations, not observations of physical memory traffic.
fn accounting(
    op: &str,
    dst: &[u32],
    src: &[u32],
    indices: &[u8],
    palette: &[Color; 24],
    len: usize,
    reverse: bool,
) -> serde_json::Value {
    let n = dst.len();
    let transparent = src.iter().filter(|&&pixel| pixel & 255 == 0).count();
    let opaque = src.iter().filter(|&&pixel| pixel & 255 == 255).count();
    let partial = n - transparent - opaque;
    let result = expected(op, dst, src, indices, palette, len, reverse);
    let changed = dst.iter().zip(&result).filter(|(a, b)| a != b).count();
    let blend = ["indexed", "scalar", "host"].contains(&op);
    let mut scalar_transparent = 0usize;
    let mut vector_groups = 0usize;
    let mut fallback_groups = 0usize;
    let mut tail_pixels = 0usize;
    if op == "indexed" || op == "scalar" {
        scalar_transparent = transparent;
    } else if op == "host" {
        if cfg!(all(target_arch = "aarch64", target_feature = "neon")) {
            for row in 0..ROWS {
                let offset = row * len;
                let groups = len / 4;
                for group in 0..groups {
                    let start = offset + group * 4;
                    if dst[start..start + 4].iter().all(|p| p & 255 == 255) {
                        vector_groups += 1;
                    } else {
                        fallback_groups += 1;
                        scalar_transparent +=
                            src[start..start + 4].iter().filter(|p| *p & 255 == 0).count();
                    }
                }
                let start = offset + groups * 4;
                tail_pixels += len - groups * 4;
                scalar_transparent +=
                    src[start..offset + len].iter().filter(|p| *p & 255 == 0).count();
            }
        } else {
            scalar_transparent = transparent;
        }
    }
    let (read_per_pixel, taps) = match op {
        "indexed" => (9, 1),
        "scalar" | "host" => (8, 1),
        "copy" => (4, 1),
        "fill" => (0, 0),
        _ => unreachable!(),
    };
    serde_json::json!({"candidate_pixels":n,"examined_pixels":n,"logical_assignments":n,
        "changed_pixels":changed,"source_transparent_pixels":if op == "fill" {None} else {Some(transparent)},
        "source_opaque_pixels":if op == "fill" {None} else {Some(opaque)},
        "source_partial_pixels":if op == "fill" {None} else {Some(partial)},
        "transparent_blend_noops":if blend {Some(transparent)} else {None},
        "predicted_scalar_alpha_zero_early_returns":if blend {Some(scalar_transparent)} else {None},
        "predicted_host_vector_groups":if op == "host" {Some(vector_groups)} else {None},
        "predicted_host_alpha_fallback_groups":if op == "host" {Some(fallback_groups)} else {None},
        "predicted_host_tail_pixels":if op == "host" {Some(tail_pixels)} else {None},
        "nominal_read_bytes_upper":n*read_per_pixel,"nominal_write_bytes":n*4,
        "taps_per_pixel":taps,"taps_total":n*taps})
}
fn budget_misses(samples: &[u64]) -> usize {
    samples.iter().filter(|&&t| t > 1_000_000_000 / 60).count()
}
fn main() {
    let count: usize = std::env::args().nth(1).map(|v| v.parse().expect("samples")).unwrap_or(100);
    assert!(count > 0);
    let mut results = Vec::new();
    for op in ["indexed", "scalar", "host", "copy", "fill"] {
        for len in [1, 3, 4, 7, 8, 16, 31, 64, 127, 640] {
            for pattern in ["transparent", "opaque", "mixed"] {
                for opaque in [false, true] {
                    for reverse in [false, true] {
                        if reverse && op != "indexed" {
                            continue;
                        }
                        validate(op, len, pattern, opaque, reverse);
                        let (initial, src, indices, palette) = inputs(len, pattern, opaque);
                        let work = accounting(op, &initial, &src, &indices, &palette, len, reverse);
                        let transparent = src.iter().filter(|&&p| p & 255 == 0).count();
                        let opaque_source = src.iter().filter(|&&p| p & 255 == 255).count();
                        let mut dst = initial.clone();
                        let mut ns = Vec::with_capacity(count);
                        let mut checksum = 0u32;
                        for i in 0..count + 10 {
                            dst.copy_from_slice(&initial);
                            let t = Instant::now();
                            run(
                                op,
                                black_box(&mut dst),
                                black_box(&src),
                                black_box(&indices),
                                &palette,
                                len,
                                reverse,
                            );
                            let elapsed = t.elapsed().as_nanos() as u64;
                            checksum ^= dst[(i * 173) % dst.len()];
                            if i >= 10 {
                                ns.push(elapsed);
                            }
                        }
                        let mut sorted = ns.clone();
                        sorted.sort_unstable();
                        let mean = sorted.iter().sum::<u64>() as f64 / count as f64;
                        results.push(serde_json::json!({"op":op,"length":len,"rows":ROWS,"pattern":pattern,"opaque_destination":opaque,"reverse":reverse,"samples_ns":ns,"sample_count":count,"mean_ns":mean,"p50_ns":sorted[(count*50).div_ceil(100)-1],"p95_ns":sorted[(count*95).div_ceil(100)-1],"p99_ns":sorted[(count*99).div_ceil(100)-1],"max_ns":sorted[count-1],"over_60hz_budget":budget_misses(&sorted),"work_pixels":len*ROWS,"source_transparent_pixels":transparent,"source_opaque_pixels":opaque_source,"source_partial_pixels":len*ROWS-transparent-opaque_source,"work":work,"mp_per_second":(len*ROWS) as f64*1000.0/mean,"checksum":checksum}));
                    }
                }
            }
        }
    }
    println!(
        "{}",
        serde_json::json!({"schema":2,"warmup":10,"samples":count,"cases":results,"accounting":"Derived outside timing: candidates and examined are supplied slice lengths; assignments include alpha-zero no-op assignments, changed_pixels compares reference output, and predicted host branches assume the compiled target. One tap is one source pixel or indexed palette lookup; fill has none. Nominal reads count source/index/palette/destination logical bytes, writes count four bytes per assignment; exclude metadata and cache behavior. 60Hz threshold applies to the whole 64-row timed batch, not a frame.","limitations":"64 isolated contiguous rows; reset and checksums outside timing; no cache preparation, tile clipping, vertical flip, sprite, layer ordering or presentation; timing includes row call loop; copy/fill are the same slice operations used by full-coverage rows, not full Gfx commands; host branch counts are predicted rather than separately instrumented; results not physical qualification"})
    );
}
#[cfg(test)]
mod tests {
    #[test]
    fn accounting_distinguishes_alpha_noops_from_assignments_and_fill() {
        let len = 5;
        let (dst, src, indices, palette) = super::inputs(len, "transparent", true);
        let scalar = super::accounting("scalar", &dst, &src, &indices, &palette, len, false);
        assert_eq!(scalar["candidate_pixels"], 320);
        assert_eq!(scalar["examined_pixels"], 320);
        assert_eq!(scalar["logical_assignments"], 320);
        assert_eq!(scalar["transparent_blend_noops"], 320);
        assert_eq!(scalar["predicted_scalar_alpha_zero_early_returns"], 320);
        assert_eq!(scalar["changed_pixels"], 0);
        assert_eq!(scalar["nominal_read_bytes_upper"], 2560);
        assert_eq!(scalar["nominal_write_bytes"], 1280);
        let host = super::accounting("host", &dst, &src, &indices, &palette, len, false);
        let expected =
            if cfg!(all(target_arch = "aarch64", target_feature = "neon")) { 64 } else { 320 };
        assert_eq!(host["predicted_scalar_alpha_zero_early_returns"], expected);
        let fill = super::accounting("fill", &dst, &src, &indices, &palette, len, false);
        assert!(fill["transparent_blend_noops"].is_null());
        assert!(fill["source_transparent_pixels"].is_null());
        assert_eq!(fill["nominal_read_bytes_upper"], 0);
        assert_eq!(fill["taps_total"], 0);
        let (dst, src, indices, palette) = super::inputs(len, "mixed", false);
        let indexed = super::accounting("indexed", &dst, &src, &indices, &palette, len, true);
        assert!(indexed["source_transparent_pixels"].as_u64().unwrap() > 0);
        assert!(indexed["source_partial_pixels"].as_u64().unwrap() > 0);
        assert_eq!(indexed["nominal_read_bytes_upper"], 2880);
        assert_eq!(indexed["taps_total"], 320);
        assert_eq!(super::budget_misses(&[16_666_666, 16_666_667]), 1);
    }
    #[test]
    fn real_operators_match_independent_reference() {
        for op in ["indexed", "scalar", "host", "copy", "fill"] {
            for len in [1, 3, 4, 7, 8, 31, 127] {
                for pattern in ["transparent", "opaque", "mixed"] {
                    for opaque in [false, true] {
                        super::validate(op, len, pattern, opaque, false);
                        if op == "indexed" {
                            super::validate(op, len, pattern, opaque, true);
                        }
                    }
                }
            }
        }
    }
}
