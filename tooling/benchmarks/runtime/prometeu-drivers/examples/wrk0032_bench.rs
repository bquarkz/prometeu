use prometeu_drivers::{
    ControlledWallClock, GlyphBankPoolInstaller, MemoryBanks, hardware::Hardware,
};
use prometeu_hal::{
    FrameId, Game2DFrameComposer, RenderSubmission, RenderSubmissionSink,
    glyph::Glyph,
    glyph_bank::{GlyphBank, TileSize},
    sprite::{CoordinateSpace, Sprite},
};
use std::{sync::Arc, time::Instant};
fn percentile(v: &mut [u128], p: usize) -> u128 {
    v.sort_unstable();
    v[(v.len() - 1) * p / 100]
}
fn main() {
    let dense = std::env::args().nth(1).as_deref() == Some("dense");
    let banks = Arc::new(MemoryBanks::new());
    let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
    bank.palettes[0][0] = prometeu_hal::color::Color::RED;
    banks.install_glyph_bank(0, Arc::new(bank));
    let mut h = Hardware::new_with_memory_banks(banks, Arc::new(ControlledWallClock::default()));
    let (mut emits, mut closes, mut rasters, mut totals) = (vec![], vec![], vec![], vec![]);
    let mut admitted = 0;
    let mut hash = 0u64;
    for frame in 0..720 {
        let t = Instant::now();
        h.begin_frame();
        let count: i32 = std::env::args().nth(2).and_then(|v| v.parse().ok()).unwrap_or(if dense {
            1024
        } else {
            512
        });
        for i in 0..count {
            let x = if dense && i < 512 { -1000 } else { (i % 80) * 8 };
            let s = Sprite {
                glyph: Glyph { glyph_id: 0, palette_id: 0 },
                x,
                y: ((i % 512) / 80) * 8,
                layer: 0,
                bank_id: 0,
                active: true,
                flip_x: false,
                flip_y: false,
                priority: 0,
            };
            h.emit_sprite(s, CoordinateSpace::Screen);
        }
        let e = Instant::now();
        let packet = h.close_game2d_packet();
        let c = Instant::now();
        admitted = packet.composer.sprites.len();
        h.submit_render_submission(RenderSubmission::game2d(FrameId::new(frame as u64), packet))
            .unwrap();
        let r = Instant::now();
        if frame >= 120 {
            emits.push((e - t).as_nanos());
            closes.push((c - e).as_nanos());
            rasters.push((r - c).as_nanos());
            totals.push((r - t).as_nanos());
        }
        hash =
            h.gfx.front_buffer().iter().fold(0xcbf29ce484222325u64, |h, p| {
                (h ^ u64::from(*p)).wrapping_mul(0x100000001b3)
            });
    }
    for (name, mut a) in
        [("emit", emits), ("close", closes), ("raster", rasters), ("total", totals)]
    {
        let misses = a.iter().filter(|&&n| n > 16_666_667).count();
        let p95 = percentile(&mut a, 95);
        let p99 = percentile(&mut a, 99);
        println!("{name} p95_ns={p95} p99_ns={p99} misses={misses}");
    }
    println!("admitted={admitted} hash={hash:016x}");
}
