//! Standalone layered counterpart to effects_measure; not a production renderer.
use std::hint::black_box;
use std::time::Instant;

const WIDTH: usize = 640;
const HEIGHT: usize = 360;
const BACKGROUND: [u8; 4] = [9, 17, 25, 255];
type Pixel = [u8; 4];

#[derive(Clone, Copy)]
struct Rect {
    x: usize,
    y: usize,
    w: usize,
    h: usize,
}
const RECTS: [Rect; 4] = [
    Rect { x: 0, y: 0, w: 480, h: 270 },
    Rect { x: 160, y: 45, w: 400, h: 250 },
    Rect { x: 80, y: 180, w: 480, h: 180 },
    Rect { x: 320, y: 120, w: 320, h: 240 },
];
struct Layer {
    rect: Rect,
    color: Vec<Pixel>,
    light: Vec<Pixel>,
    emission: Vec<Pixel>,
}
fn sample(i: usize, layer: usize, salt: usize) -> Pixel {
    [
        (i * 13 + layer * 31 + salt) as u8,
        (i * 7 + layer * 53 + salt) as u8,
        (i * 3 + layer * 17 + salt) as u8,
        255,
    ]
}
fn layers() -> Vec<Layer> {
    RECTS
        .iter()
        .enumerate()
        .map(|(index, &rect)| {
            let n = rect.w * rect.h;
            Layer {
                rect,
                color: (0..n).map(|i| sample(i, index, 11)).collect(),
                light: (0..n).map(|i| sample(i, index, 71)).collect(),
                emission: (0..n).map(|i| sample(i, index, 29)).collect(),
            }
        })
        .collect()
}
fn scale(a: u8, b: u8) -> u8 {
    ((u32::from(a) * u32::from(b) + 127) / 255) as u8
}

// Affected layers own separate bounded scratch arrays; all source layers are opaque.
fn render(
    layers: &[Layer],
    affected: usize,
    fused: bool,
    scratch: &mut [Vec<Pixel>],
    dest: &mut [Pixel],
) {
    assert!([0, 1, 4].contains(&affected));
    assert_eq!(scratch.len(), affected);
    dest.fill(BACKGROUND);
    for (index, layer) in layers.iter().enumerate() {
        let source = if index < affected {
            let buf = &mut scratch[index];
            buf.fill([0; 4]);
            buf.copy_from_slice(&layer.color);
            if fused {
                for ((d, l), e) in buf.iter_mut().zip(&layer.light).zip(&layer.emission) {
                    for c in 0..3 {
                        d[c] = scale(d[c], l[c]).saturating_add(e[c]);
                    }
                }
            } else {
                for (d, l) in buf.iter_mut().zip(&layer.light) {
                    for c in 0..3 {
                        d[c] = scale(d[c], l[c]);
                    }
                }
                for (d, e) in buf.iter_mut().zip(&layer.emission) {
                    for c in 0..3 {
                        d[c] = d[c].saturating_add(e[c]);
                    }
                }
            }
            &buf[..]
        } else {
            &layer.color[..]
        };
        for y in 0..layer.rect.h {
            let start = (layer.rect.y + y) * WIDTH + layer.rect.x;
            dest[start..start + layer.rect.w]
                .copy_from_slice(&source[y * layer.rect.w..(y + 1) * layer.rect.w]);
        }
    }
}
// Evaluate the final pixel top-down, independent of scratch, passes and raster loops.
fn reference(x: usize, y: usize, affected: usize) -> Pixel {
    for index in (0..RECTS.len()).rev() {
        let r = RECTS[index];
        if x >= r.x && x < r.x + r.w && y >= r.y && y < r.y + r.h {
            let i = (y - r.y) * r.w + x - r.x;
            let mut color = sample(i, index, 11);
            if index < affected {
                let light = sample(i, index, 71);
                let emission = sample(i, index, 29);
                for c in 0..3 {
                    color[c] = (((u64::from(color[c]) * u64::from(light[c]) + 127) / 255)
                        + u64::from(emission[c]))
                    .min(255) as u8;
                }
            }
            return color;
        }
    }
    BACKGROUND
}
fn scratch(layers: &[Layer], affected: usize) -> Vec<Vec<Pixel>> {
    layers[..affected].iter().map(|l| vec![[0; 4]; l.color.len()]).collect()
}
fn validate(layers: &[Layer]) {
    for affected in [0, 1, 4] {
        let mut separate = vec![[0; 4]; WIDTH * HEIGHT];
        let mut combined = separate.clone();
        render(layers, affected, false, &mut scratch(layers, affected), &mut separate);
        render(layers, affected, true, &mut scratch(layers, affected), &mut combined);
        assert_eq!(separate, combined, "separate/fused with {affected} affected layers");
        for y in 0..HEIGHT {
            for x in 0..WIDTH {
                assert_eq!(
                    separate[y * WIDTH + x],
                    reference(x, y, affected),
                    "({x},{y}), {affected} layers"
                );
            }
        }
    }
}
fn main() {
    let samples: usize =
        std::env::args().nth(1).map(|s| s.parse().expect("samples")).unwrap_or(100);
    assert!(samples > 0);
    let layers = layers();
    validate(&layers);
    let mut cases = Vec::new();
    for affected in [0, 1, 4] {
        for fused in [false, true] {
            let mut buffers = scratch(&layers, affected);
            let mut dest = vec![[0; 4]; WIDTH * HEIGHT];
            let effect_pixels: usize = layers[..affected].iter().map(|l| l.color.len()).sum();
            let composite_pixels: usize = layers.iter().map(|l| l.color.len()).sum();
            let union = (0..HEIGHT)
                .flat_map(|y| (0..WIDTH).map(move |x| (x, y)))
                .filter(|&(x, y)| {
                    RECTS.iter().any(|r| x >= r.x && x < r.x + r.w && y >= r.y && y < r.y + r.h)
                })
                .count();
            let mut times = Vec::with_capacity(samples);
            let mut checksum = 0u64;
            for i in 0..samples + 10 {
                let start = Instant::now();
                render(&layers, affected, fused, &mut buffers, &mut dest);
                black_box(&dest);
                let elapsed = start.elapsed().as_nanos() as u64;
                checksum = checksum.wrapping_add(u64::from(dest[(i * 173) % dest.len()][0]));
                if i >= 10 {
                    times.push(elapsed);
                }
            }
            let mut sorted = times.clone();
            sorted.sort_unstable();
            let percentile = |p: usize| sorted[(samples * p).div_ceil(100) - 1];
            // Packed RGBA operation model: clear + copy + effect + opaque composition.
            let reads = effect_pixels * (4 + if fused { 12 } else { 16 }) + composite_pixels * 4;
            let writes = WIDTH * HEIGHT * 4
                + effect_pixels * (4 + 4 + if fused { 4 } else { 8 })
                + composite_pixels * 4;
            cases.push(serde_json::json!({"affected_layers":affected,"variant":if fused {"fused"} else {"separate"},
                "surface_area_pixels":layers.iter().map(|l| l.color.len()).collect::<Vec<_>>(),
                "effect_work_pixels":effect_pixels,"scratch_bytes":effect_pixels*4,
                "composite_work_pixels":composite_pixels,"composite_unique_pixels":union,
                "composite_overlap_rewrites":composite_pixels-union,"destination_clear_pixels":WIDTH*HEIGHT,
                "logical_read_bytes":reads,"logical_write_bytes":writes,
                "samples_ns":times,"mean_ns":sorted.iter().sum::<u64>() as f64/samples as f64,
                "p50_ns":percentile(50),"p95_ns":percentile(95),"p99_ns":percentile(99),
                "max_ns":sorted[samples-1],"over_60hz_budget":sorted.iter().filter(|&&t| t > 1_000_000_000/60).count(),"checksum":checksum}));
        }
    }
    println!(
        "{}",
        serde_json::json!({"schema":1,"width":WIDTH,"height":HEIGHT,"warmup_samples":10,
        "samples_per_case":samples,"validation":"full-frame independent top-down reference and exact separate/fused comparison for 0/1/4",
        "limitations":"standalone opaque rectangular surfaces, overwrite composition, no clipping or production source-over; no geometry, allocation, presentation or hardware traffic; all fixture arrays hot", "cases":cases})
    );
}
#[cfg(test)]
mod tests {
    #[test]
    fn full_frame_matches_independent_reference() {
        super::validate(&super::layers());
    }
}
