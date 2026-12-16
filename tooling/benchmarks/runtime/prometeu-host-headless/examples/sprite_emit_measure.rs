//! Release benchmark of the public sprite command path, including resource capture at close.
use prometeu_drivers::{ControlledWallClock, GlyphBankPoolInstaller, hardware::Hardware};
use prometeu_hal::{
    ComposerOpStatus, Game2DFrameComposer,
    glyph::Glyph,
    glyph_bank::{GlyphBank, TileSize},
    sprite::{CoordinateSpace, Sprite},
};
use serde_json::json;
use std::{hint::black_box, sync::Arc, time::Instant};

fn run(count: usize, slots: usize, varied_palette: bool, replace: bool) {
    let mut hw = Hardware::new(Arc::new(ControlledWallClock::default()));
    let wide = Arc::new(GlyphBank::with_palette_count(TileSize::Size8, 8, 8, 8));
    let narrow = Arc::new(GlyphBank::new(TileSize::Size8, 8, 8));
    for slot in 0..slots {
        hw.memory_banks.install_glyph_bank(slot, wide.clone());
    }
    let sprites: Vec<_> = (0..count)
        .map(|i| Sprite {
            glyph: Glyph {
                glyph_id: 0,
                palette_id: if varied_palette { (i % 8) as u8 } else { 0 },
            },
            bank_id: (i % slots) as u8,
            x: i as i32,
            y: 0,
            layer: (i % 4) as u8,
            priority: 0,
            flip_x: false,
            flip_y: false,
            active: true,
        })
        .collect();
    let mut samples = Vec::new();
    for frame in 0..700 {
        if replace {
            hw.memory_banks.install_glyph_bank(0, wide.clone());
        }
        let start = Instant::now();
        hw.begin_frame();
        let mut accepted = 0;
        let (first, second) = sprites.split_at(count / 2);
        for &sprite in first {
            accepted += usize::from(
                hw.emit_sprite(sprite, CoordinateSpace::Screen) == ComposerOpStatus::Ok,
            );
        }
        if replace {
            hw.memory_banks.install_glyph_bank(0, narrow.clone());
        }
        for &sprite in second {
            accepted += usize::from(
                hw.emit_sprite(sprite, CoordinateSpace::Screen) == ComposerOpStatus::Ok,
            );
        }
        let emitted = Instant::now();
        let packet = black_box(hw.close_game2d_packet());
        let closed = Instant::now();
        let expected = first.len()
            + second
                .iter()
                .filter(|s| !replace || s.bank_id != 0 || s.glyph.palette_id == 0)
                .count();
        assert_eq!(accepted, expected);
        let closed_expected = sprites
            .iter()
            .filter(|s| !replace || s.bank_id != 0 || s.glyph.palette_id == 0)
            .count();
        assert_eq!(packet.composer.sprites.len(), closed_expected);
        if frame >= 100 {
            samples.push([
                (emitted - start).as_nanos(),
                (closed - emitted).as_nanos(),
                (closed - start).as_nanos(),
            ]);
        }
    }
    println!(
        "{}",
        json!({"sprites":count,"banks":slots,"varied_palettes":varied_palette,"replace_mid_frame":replace,"emit_close_total_ns":samples})
    );
}

fn main() {
    for count in [1, 32, 128, 512] {
        for (slots, varied, replace) in [
            (1, false, false),
            (1, true, false),
            (2, true, false),
            (8, true, false),
            (1, true, true),
        ] {
            run(count, slots, varied, replace);
        }
    }
}
