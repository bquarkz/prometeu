//! Batched probes of the actual tile row cache; setup and validation are untimed.
use prometeu_drivers::row_probe::{Probe, bank};
use prometeu_hal::glyph_bank::TileSize;
#[cfg(not(feature = "raster-diagnostics"))]
use std::{hint::black_box, time::Instant};
#[cfg(not(feature = "raster-diagnostics"))]
const BATCH: usize = 32;
fn reference(dst: u32, src: u32) -> u32 {
    let d = dst.to_be_bytes();
    let s = src.to_be_bytes();
    let sa = u64::from(s[3]);
    let da = u64::from(d[3]);
    if sa == 0 {
        return dst;
    }
    if sa == 255 {
        return src;
    }
    let a = sa * 255 + da * (255 - sa);
    let mut out = [0; 4];
    for i in 0..3 {
        out[i] =
            ((u64::from(s[i]) * sa * 255 + u64::from(d[i]) * da * (255 - sa) + a / 2) / a) as u8;
    }
    out[3] = ((a + 127) / 255) as u8;
    u32::from_be_bytes(out)
}
fn verify(size: TileSize, pattern: &str) {
    let b = bank(size, pattern);
    let mut p = Probe::new(b.clone(), "visible");
    assert!(p.draw());
    let base = u32::from_be_bytes([12, 30, 50, 180]);
    let want: Vec<_> = b.glyphs[0]
        .pixels
        .iter()
        .map(|&i| reference(base, b.palettes[0][i as usize].raw()))
        .collect();
    assert_eq!(p.pixels(), want);
    for scenario in ["cold", "miss", "collision", "prepare", "hit", "bypass"] {
        let mut p = Probe::new(b.clone(), scenario);
        assert_eq!(p.draw(), ["prepare", "hit"].contains(&scenario));
        assert!(p.pixels().iter().all(|&x| x == base));
    }
}
fn main() {
    let mode = std::env::args().nth(1).unwrap_or_else(|| "measure".into());
    let count: usize = std::env::args().nth(2).map(|s| s.parse().expect("samples")).unwrap_or(100);
    assert!(count > 0);
    #[cfg(feature = "raster-diagnostics")]
    assert_eq!(mode, "diagnostic", "instrumented builds cannot time");
    #[cfg(not(feature = "raster-diagnostics"))]
    assert_eq!(mode, "measure", "build with raster-diagnostics for diagnostic mode");
    let mut cases = Vec::new();
    for size in [TileSize::Size8, TileSize::Size16, TileSize::Size32] {
        for pattern in ["transparent", "opaque", "mixed"] {
            verify(size, pattern);
            let b = bank(size, pattern);
            for scenario in ["cold", "miss", "collision", "prepare", "hit", "visible", "bypass"] {
                #[cfg(feature = "raster-diagnostics")]
                {
                    let mut probe = Probe::new(b.clone(), scenario);
                    prometeu_drivers::raster_diagnostics::reset();
                    let result = probe.draw();
                    let c = prometeu_drivers::raster_diagnostics::snapshot();
                    match scenario {
                        "cold" | "miss" => assert_eq!((c.probes, c.empty_misses), (1, 1)),
                        "collision" => assert_eq!((c.probes, c.collisions), (1, 1)),
                        "prepare" => assert_eq!(
                            (c.probes, c.hits_unprepared, c.prepared_bytes),
                            (1, 1, (size as u64) * (size as u64) * 8)
                        ),
                        "hit" | "visible" => assert_eq!((c.probes, c.hits_prepared), (1, 1)),
                        "bypass" => assert_eq!((c.probes, c.bypasses), (0, 1)),
                        _ => unreachable!(),
                    }
                    cases.push(serde_json::json!({"size":size as usize,"pattern":pattern,"scenario":scenario,"result":result,"probes":c.probes,"miss":c.empty_misses,"collisions":c.collisions,"hits_unprepared":c.hits_unprepared,"hits_prepared":c.hits_prepared,"prepared_bytes":c.prepared_bytes,"bypasses":c.bypasses,"rows_empty":c.rows_empty,"rows_full":c.rows_full,"rows_mixed":c.rows_mixed}));
                }
                #[cfg(not(feature = "raster-diagnostics"))]
                {
                    let mut ns = Vec::with_capacity(count);
                    let mut checksum = 0u64;
                    for iteration in 0..count + 10 {
                        let mut probes: Vec<_> =
                            (0..BATCH).map(|_| Probe::new(b.clone(), scenario)).collect();
                        let start = Instant::now();
                        for p in &mut probes {
                            checksum += u64::from(black_box(p).draw());
                        }
                        let elapsed = start.elapsed().as_nanos() as u64;
                        black_box(&probes);
                        if iteration >= 10 {
                            ns.push(elapsed);
                        }
                    }
                    let mut sorted = ns.clone();
                    sorted.sort_unstable();
                    cases.push(serde_json::json!({"size":size as usize,"pattern":pattern,"scenario":scenario,"samples_ns_per_batch":ns,"batch":BATCH,"mean_ns_per_probe":sorted.iter().sum::<u64>() as f64 / count as f64 / BATCH as f64,"p50_ns_per_batch":sorted[(count*50).div_ceil(100)-1],"p95_ns_per_batch":sorted[(count*95).div_ceil(100)-1],"p99_ns_per_batch":sorted[(count*99).div_ceil(100)-1],"max_ns_per_batch":sorted[count-1],"checksum":checksum}));
                }
            }
        }
    }
    println!(
        "{}",
        serde_json::json!({"schema":1,"mode":mode,"cases":cases,"limitations":"real cache draw with scalar blender; offscreen cases still perform clipping on successful hits; cold includes slot initialization; visible includes clipping and raster; setup and validation excluded; prepare includes allocation and classification; no uniform-fill classifier, production layer loop, sprites or synchronization; no timing from diagnostic build"})
    );
}
#[cfg(test)]
mod tests {
    #[test]
    fn visible_and_state_paths() {
        for s in [super::TileSize::Size8, super::TileSize::Size16, super::TileSize::Size32] {
            for p in ["transparent", "opaque", "mixed"] {
                super::verify(s, p);
            }
        }
    }
}
