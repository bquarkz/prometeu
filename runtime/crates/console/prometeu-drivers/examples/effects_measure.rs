//! Isolated candidate effect operations; these are not production renderer paths.
use std::hint::black_box;
use std::time::Instant;

const WIDTH: usize = 640;
const HEIGHT: usize = 360;
type Pixel = [u8; 4];

fn scale(a: u8, b: u8) -> u8 {
    ((u32::from(a) * u32::from(b) + 127) / 255) as u8
}
fn fill(dst: &mut [Pixel], value: Pixel) {
    dst.fill(value);
}
fn mask(dst: &mut [Pixel], coverage: &[u8], color: Pixel) {
    for (d, &a) in dst.iter_mut().zip(coverage) {
        for c in 0..3 {
            d[c] =
                ((u32::from(d[c]) * u32::from(255 - a) + u32::from(color[c]) * u32::from(a) + 127)
                    / 255) as u8;
        }
    }
}
fn add(dst: &mut [Pixel], emission: &[Pixel]) {
    for (d, e) in dst.iter_mut().zip(emission) {
        for c in 0..3 {
            d[c] = d[c].saturating_add(e[c]);
        }
    }
}
fn multiply(dst: &mut [Pixel], light: &[Pixel]) {
    for (d, l) in dst.iter_mut().zip(light) {
        for c in 0..3 {
            d[c] = scale(d[c], l[c]);
        }
    }
}
fn nearest(dst: &mut [Pixel], light: &[Pixel], width: usize, height: usize, block: usize) {
    assert_eq!(width % block, 0);
    assert_eq!(height % block, 0);
    assert_eq!(dst.len(), width * height);
    assert_eq!(light.len(), (width / block) * (height / block));
    for y in 0..height {
        for x in 0..width {
            dst[y * width + x] = light[(y / block) * (width / block) + x / block];
        }
    }
}
fn fused(dst: &mut [Pixel], light: &[Pixel], emission: &[Pixel]) {
    for ((d, l), e) in dst.iter_mut().zip(light).zip(emission) {
        for c in 0..3 {
            d[c] = scale(d[c], l[c]).saturating_add(e[c]);
        }
    }
}
fn input(n: usize, salt: usize) -> Vec<Pixel> {
    (0..n).map(|i| std::array::from_fn(|c| ((i * 37 + c * 71 + salt) % 256) as u8)).collect()
}
fn reference_pixel(color: Pixel, light: Pixel, emission: Pixel) -> Pixel {
    let mut result = color;
    for c in 0..3 {
        let product = (u64::from(color[c]) * u64::from(light[c]) + 127) / 255;
        result[c] = (product + u64::from(emission[c])).min(255) as u8;
    }
    result
}
fn verify() {
    // Exhaust all channel inputs to multiplication; sample additive saturation and alpha.
    for a in 0..=255u8 {
        for b in 0..=255u8 {
            let color = [a, b, 255 - a, b];
            let light = [b, a, b, a];
            let emission = [b, 255 - b, a, 255];
            let mut separate = [color];
            multiply(&mut separate, &[light]);
            add(&mut separate, &[emission]);
            let mut combined = [color];
            fused(&mut combined, &[light], &[emission]);
            assert_eq!(combined[0], reference_pixel(color, light, emission));
            assert_eq!(combined, separate);
            let mut masked = [color];
            mask(&mut masked, &[b], emission);
            for c in 0..3 {
                let expected = (u64::from(color[c]) * u64::from(255 - b)
                    + u64::from(emission[c]) * u64::from(b)
                    + 127)
                    / 255;
                assert_eq!(u64::from(masked[0][c]), expected);
            }
            assert_eq!(masked[0][3], color[3]);
        }
    }
    for block in [2, 4, 8] {
        let (w, h) = (24, 16);
        let src = input(w / block * (h / block), block);
        let mut out = vec![[0; 4]; w * h];
        nearest(&mut out, &src, w, h, block);
        // Independent source-block expansion, including the last row/column.
        for sy in 0..h / block {
            for sx in 0..w / block {
                for dy in 0..block {
                    for dx in 0..block {
                        assert_eq!(
                            out[(sy * block + dy) * w + sx * block + dx],
                            src[sy * (w / block) + sx]
                        );
                    }
                }
            }
        }
    }
    let mut row = [[1, 2, 3, 4]; 9];
    fill(&mut row[2..7], [5, 6, 7, 8]);
    assert_eq!(row[1], [1, 2, 3, 4]);
    assert_eq!(row[7], [1, 2, 3, 4]);
    assert!(row[2..7].iter().all(|p| *p == [5, 6, 7, 8]));
}

fn main() {
    let samples: usize =
        std::env::args().nth(1).map(|s| s.parse().expect("samples")).unwrap_or(100);
    assert!(samples > 0);
    verify();
    let n = WIDTH * HEIGHT;
    let initial = input(n, 19);
    let light = input(n, 113);
    let emission = input(n, 47);
    let coverage: Vec<u8> = (0..n).map(|i| ((i * 29) % 256) as u8).collect();
    let mut dest = initial.clone();
    let mut results = Vec::new();
    for op in [
        "fill",
        "mask_a8",
        "add_rgb",
        "multiply_rgb",
        "nearest_2",
        "nearest_4",
        "nearest_8",
        "clear_scratch",
        "separate",
        "fused",
    ] {
        for layers in [0usize, 1, 4] {
            let block = match op {
                "nearest_2" => 2,
                "nearest_4" => 4,
                "nearest_8" => 8,
                _ => 1,
            };
            let small = input((WIDTH / block) * (HEIGHT / block), 113);
            let mut times = Vec::with_capacity(samples);
            let mut checksum = 0u64;
            for iteration in 0..samples + 10 {
                dest.copy_from_slice(&initial);
                let started = Instant::now();
                for _ in 0..layers {
                    match op {
                        "fill" => fill(&mut dest, [40, 100, 210, 255]),
                        "mask_a8" => mask(&mut dest, &coverage, [220, 100, 40, 255]),
                        "add_rgb" => add(&mut dest, &emission),
                        "multiply_rgb" => multiply(&mut dest, &light),
                        "nearest_2" | "nearest_4" | "nearest_8" => {
                            nearest(&mut dest, &small, WIDTH, HEIGHT, block)
                        }
                        "clear_scratch" => fill(&mut dest, [0; 4]),
                        "separate" => {
                            multiply(&mut dest, &light);
                            add(&mut dest, &emission);
                        }
                        "fused" => fused(&mut dest, &light, &emission),
                        _ => unreachable!(),
                    }
                    black_box(&mut dest);
                }
                let ns = started.elapsed().as_nanos() as u64;
                checksum ^= u64::from(dest[(iteration * 173) % n][0]);
                if iteration >= 10 {
                    times.push(ns);
                }
            }
            let mut sorted = times.clone();
            sorted.sort_unstable();
            let percentile = |p: usize| sorted[(samples * p).div_ceil(100) - 1];
            let mean_ns = sorted.iter().sum::<u64>() as f64 / samples as f64;
            // Logical packed-array traffic, not a hardware cache/bus measurement.
            let (read_bytes, write_bytes, taps) = match op {
                "fill" | "clear_scratch" => (0, 4, 0),
                "mask_a8" => (5, 4, 1),
                "add_rgb" | "multiply_rgb" => (8, 4, 1),
                "nearest_2" | "nearest_4" | "nearest_8" => (4, 4, 1),
                "separate" => (16, 8, 2),
                "fused" => (12, 4, 2),
                _ => unreachable!(),
            };
            results.push(serde_json::json!({"operation":op,"affected_layers":layers,"width":WIDTH,"height":HEIGHT,
                "work_pixels_per_sample":n*layers,"unique_destination_pixels":if layers == 0 {0} else {n},
                "logical_read_bytes_per_sample":n*layers*read_bytes,"logical_write_bytes_per_sample":n*layers*write_bytes,
                "taps_per_work_pixel":taps,"mp_per_second":(n*layers) as f64*1000.0/mean_ns,
                "scratch_bytes":if op.starts_with("nearest_") {small.len()*4} else {0},
                "samples_ns":times,"mean_ns":mean_ns,
                "p50_ns":percentile(50),"p95_ns":percentile(95),"p99_ns":percentile(99),
                "max_ns":sorted[samples-1],"over_60hz_budget":sorted.iter().filter(|&&t| t > 1_000_000_000/60).count(),"checksum":checksum}));
        }
    }
    println!(
        "{}",
        serde_json::json!({"schema":1,"warmup_samples":10,"samples_per_case":samples,"validation":"independent scalar arithmetic and block expansion; separate equals fused for one pass", "cases":results,
        "limitations":"standalone candidate kernels, not production paths; full overlap and repeated passes, no clipping or real layer composition; alpha preserved for mask/add/multiply; source arrays hot; no GPU or physical display; reset and checksum excluded"})
    );
}

#[cfg(test)]
mod tests {
    #[test]
    fn candidate_kernels_match_reference() {
        super::verify();
    }
}
