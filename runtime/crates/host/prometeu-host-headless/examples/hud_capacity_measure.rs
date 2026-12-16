use prometeu_drivers::{
    ControlledWallClock, GlyphBankPoolInstaller, MemoryBanks, hardware::Hardware,
};
use prometeu_hal::color::Color;
use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
use prometeu_hal::{
    ComposerOpStatus, FrameId, Game2DFrameComposer, RenderSubmission, RenderSubmissionSink,
};
use std::sync::Arc;
use std::time::Instant;

fn main() {
    measure(TileSize::Size8, Color::WHITE);
    measure(TileSize::Size32, Color::rgba(255, 255, 255, 128));
}

fn measure(tile_size: TileSize, color: Color) {
    let banks = Arc::new(MemoryBanks::new());
    let size = tile_size as usize;
    let mut bank = GlyphBank::new(tile_size, size, size);
    bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
    bank.palette_mut(0).unwrap()[1] = color;
    banks.install_glyph_bank(0, Arc::new(bank));
    let mut hw = Hardware::new_with_memory_banks(banks, Arc::new(ControlledWallClock::default()));
    let mut times = Vec::new();
    for frame in 0..600 {
        let start = Instant::now();
        hw.begin_frame();
        hw.set_background(Color::BLACK);
        for i in 0..512 {
            let columns = 640 / size as i64;
            let rows = 352 / size as i64;
            assert_eq!(
                hw.emit_hud_glyph(
                    0,
                    0,
                    0,
                    (i % columns) * size as i64,
                    ((i / columns) % rows) * size as i64
                ),
                ComposerOpStatus::Ok
            );
        }
        let packet = hw.close_game2d_packet();
        hw.submit_render_submission(RenderSubmission::game2d(FrameId::new(frame), packet)).unwrap();
        if frame >= 100 {
            times.push(start.elapsed().as_nanos());
        }
    }
    times.sort_unstable();
    println!(
        "512 {size}x{size} glyphs alpha={}, 100 warmups, 500 samples; emit+capture+render+present ns: p50={} p95={} p99={} max={}",
        color.alpha(),
        times[250],
        times[475],
        times[495],
        times[499]
    );
}
