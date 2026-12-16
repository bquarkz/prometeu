//! Real row-cache clipping, flip and working-set experiment.
use prometeu_drivers::row_probe::{Probe, bank};
use prometeu_hal::glyph_bank::TileSize;
use std::sync::Arc;
#[cfg(not(feature = "raster-diagnostics"))]
use std::{hint::black_box, time::Instant};

fn fixture(size: TileSize) -> Arc<prometeu_hal::glyph_bank::GlyphBank> {
    let mut b = bank(size, "mixed");
    let glyphs = &mut Arc::get_mut(&mut b).unwrap().glyphs;
    for (id, glyph) in glyphs.iter_mut().enumerate() {
        let n = size as usize;
        for (i, p) in glyph.pixels.iter_mut().enumerate() {
            *p = ((id + i % n + 2 * (i / n)) % 3) as u8;
        }
    }
    b
}
fn over(d: u32, s: u32) -> u32 {
    let d = d.to_be_bytes();
    let s = s.to_be_bytes();
    let sa = u64::from(s[3]);
    let da = u64::from(d[3]);
    if sa == 0 {
        return u32::from_be_bytes(d);
    }
    if sa == 255 {
        return u32::from_be_bytes(s);
    }
    let a = sa * 255 + da * (255 - sa);
    let mut o = [0; 4];
    for c in 0..3 {
        o[c] = ((u64::from(s[c]) * sa * 255 + u64::from(d[c]) * da * (255 - sa) + a / 2) / a) as u8;
    }
    o[3] = ((a + 127) / 255) as u8;
    u32::from_be_bytes(o)
}
fn verify(size: TileSize) {
    let b = fixture(size);
    let n = size as usize;
    let base = u32::from_be_bytes([12, 30, 50, 180]);
    let positions = [-(n as i32), 1 - (n as i32), -1, 0, 1, n as i32 - 1, n as i32];
    for &x in &positions {
        for &y in &positions {
            for fx in [false, true] {
                for fy in [false, true] {
                    let mut p = Probe::new(b.clone(), "custom");
                    assert!(!p.draw_at(7, n as i32, 0, false, false));
                    assert!(p.draw_at(7, n as i32, 0, false, false));
                    assert!(p.draw_at(7, x, y, fx, fy));
                    let mut expected = vec![base; n * n];
                    for sy in 0..n {
                        for sx in 0..n {
                            let dx = x + sx as i32;
                            let dy = y + sy as i32;
                            if dx >= 0 && dy >= 0 && dx < n as i32 && dy < n as i32 {
                                let xx = if fx { n - 1 - sx } else { sx };
                                let yy = if fy { n - 1 - sy } else { sy };
                                let index = b.glyphs[7].pixels[yy * n + xx] as usize;
                                expected[dy as usize * n + dx as usize] =
                                    over(base, b.palettes[0][index].raw());
                            }
                        }
                    }
                    assert_eq!(p.pixels(), expected, "size={n} x={x} y={y} fx={fx} fy={fy}");
                }
            }
        }
    }
}
fn main() {
    let mode = std::env::args().nth(1).unwrap_or_else(|| "measure".into());
    let count: usize = std::env::args().nth(2).map(|s| s.parse().unwrap()).unwrap_or(100);
    assert!(count > 0);
    #[cfg(feature = "raster-diagnostics")]
    assert_eq!(mode, "diagnostic");
    #[cfg(not(feature = "raster-diagnostics"))]
    assert_eq!(mode, "measure");
    let mut cases = Vec::new();
    for size in [TileSize::Size8, TileSize::Size16, TileSize::Size32] {
        verify(size);
        let b = fixture(size);
        let n = size as i32;
        for (label, x, y) in [
            ("inside", 0, 0),
            ("left", -n / 2, 0),
            ("right", n / 2, 0),
            ("top", 0, -n / 2),
            ("bottom", 0, n / 2),
            ("corner", -n / 2, -n / 2),
            ("outside", n, 0),
        ] {
            for fx in [false, true] {
                for fy in [false, true] {
                    #[cfg(feature = "raster-diagnostics")]
                    {
                        let mut p = Probe::new(b.clone(), "custom");
                        p.draw_at(7, n, 0, false, false);
                        p.draw_at(7, n, 0, false, false);
                        prometeu_drivers::raster_diagnostics::reset();
                        assert!(p.draw_at(7, x, y, fx, fy));
                        let c = prometeu_drivers::raster_diagnostics::snapshot();
                        cases.push(serde_json::json!({"kind":"clip_flip","size":n,"position":label,"flip_x":fx,"flip_y":fy,"hits":c.hits_prepared,"rows_empty":c.rows_empty,"rows_full":c.rows_full,"rows_mixed":c.rows_mixed,"assigned_pixels":c.layers[0].cache_writes}));
                    }
                    #[cfg(not(feature = "raster-diagnostics"))]
                    {
                        let mut ns = Vec::with_capacity(count);
                        let mut checksum = 0u64;
                        for i in 0..count + 10 {
                            let mut probes: Vec<_> = (0..32)
                                .map(|_| {
                                    let mut p = Probe::new(b.clone(), "custom");
                                    p.draw_at(7, n, 0, false, false);
                                    p.draw_at(7, n, 0, false, false);
                                    p
                                })
                                .collect();
                            let t = Instant::now();
                            for p in &mut probes {
                                checksum += u64::from(black_box(p).draw_at(7, x, y, fx, fy));
                            }
                            let elapsed = t.elapsed().as_nanos() as u64;
                            black_box(&probes);
                            if i >= 10 {
                                ns.push(elapsed);
                            }
                        }
                        let mean = ns.iter().sum::<u64>() as f64 / count as f64 / 32.0;
                        cases.push(serde_json::json!({"kind":"clip_flip","size":n,"position":label,"flip_x":fx,"flip_y":fy,"batch":32,"samples_ns":ns,"mean_ns_per_draw":mean,"checksum":checksum}));
                    }
                }
            }
        }
        for distinct in [4usize, 16, 32, 33, 64] {
            #[cfg(feature = "raster-diagnostics")]
            {
                let mut p = Probe::new(b.clone(), "custom");
                prometeu_drivers::raster_diagnostics::reset();
                for _ in 0..4 {
                    for id in 0..distinct {
                        p.draw_at(id as u16, n, 0, false, false);
                    }
                }
                let c = prometeu_drivers::raster_diagnostics::snapshot();
                let expected = match distinct {
                    4 => (4, 0, 4, 8, 0),
                    16 => (16, 0, 16, 32, 0),
                    32 => (32, 0, 32, 64, 0),
                    33 => (32, 7, 31, 62, 0),
                    64 => (32, 32, 0, 0, 192),
                    _ => unreachable!(),
                };
                assert_eq!(
                    (c.empty_misses, c.collisions, c.hits_unprepared, c.hits_prepared, c.bypasses),
                    expected
                );
                cases.push(serde_json::json!({"kind":"working_set","size":n,"keys":distinct,"passes":4,"probes":c.probes,"miss":c.empty_misses,"collisions":c.collisions,"hits_prepared":c.hits_prepared,"hits_unprepared":c.hits_unprepared,"bypasses":c.bypasses,"prepared_bytes":c.prepared_bytes}));
            }
            #[cfg(not(feature = "raster-diagnostics"))]
            {
                let mut ns = Vec::with_capacity(count);
                let mut checksum = 0u64;
                for i in 0..count + 10 {
                    let mut p = Probe::new(b.clone(), "custom");
                    let t = Instant::now();
                    for _ in 0..4 {
                        for id in 0..distinct {
                            checksum +=
                                u64::from(black_box(&mut p).draw_at(id as u16, n, 0, false, false));
                        }
                    }
                    let elapsed = t.elapsed().as_nanos() as u64;
                    black_box(p);
                    if i >= 10 {
                        ns.push(elapsed);
                    }
                }
                let mean = ns.iter().sum::<u64>() as f64 / count as f64;
                cases.push(serde_json::json!({"kind":"working_set","size":n,"keys":distinct,"passes":4,"samples_ns":ns,"mean_ns_per_sequence":mean,"checksum":checksum}));
            }
        }
    }
    println!(
        "{}",
        serde_json::json!({"mode":mode,"cases":cases,"limitations":"actual TileRowCache, scalar blender, tile only; spatial cases prewarm one glyph, working-set cases use four sequential passes and offscreen cache draws; misses/bypass do not run the external indexed fallback; no sprites or whole-frame timing; diagnostic and timing builds are separate"})
    );
}
#[cfg(test)]
mod tests {
    #[test]
    fn clipped_flips_match_independent_reference() {
        for s in [super::TileSize::Size8, super::TileSize::Size16, super::TileSize::Size32] {
            super::verify(s);
        }
    }
}
