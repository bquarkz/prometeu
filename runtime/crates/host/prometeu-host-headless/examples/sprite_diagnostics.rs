//! Untimed hardware sprite acceptance diagnostic.
use prometeu_drivers::{ControlledWallClock, GlyphBankPoolInstaller, hardware::Hardware};
use prometeu_hal::{
    ComposerOpStatus, Game2DFrameComposer,
    glyph::Glyph,
    glyph_bank::{GlyphBank, TileSize},
    sprite::{CoordinateSpace, Sprite},
};
use std::sync::Arc;
fn main() {
    let mut hw = Hardware::new(Arc::new(ControlledWallClock::default()));
    hw.memory_banks.install_glyph_bank(0, Arc::new(GlyphBank::new(TileSize::Size8, 8, 8)));
    let sprite = Sprite {
        glyph: Glyph { glyph_id: 0, palette_id: 0 },
        x: 0,
        y: 0,
        layer: 0,
        bank_id: 0,
        active: true,
        flip_x: false,
        flip_y: false,
        priority: 0,
    };
    prometeu_drivers::raster_diagnostics::reset();
    hw.begin_frame();
    assert_eq!(
        hw.emit_sprite(Sprite { bank_id: 1, ..sprite }, CoordinateSpace::Screen),
        ComposerOpStatus::BankInvalid
    );
    for _ in 0..1024 {
        assert_eq!(hw.emit_sprite(sprite, CoordinateSpace::Screen), ComposerOpStatus::Ok);
    }
    assert_eq!(
        hw.emit_sprite(sprite, CoordinateSpace::Screen),
        ComposerOpStatus::CandidateOverflow
    );
    let packet = hw.close_game2d_packet();
    let c = prometeu_drivers::raster_diagnostics::snapshot();
    assert_eq!(
        (c.hardware_requested, c.hardware_accepted, c.hardware_bank_rejected),
        (1026, 1024, 1)
    );
    assert_eq!(
        (c.controller_requested, c.controller_accepted, packet.composer.sprites.len()),
        (1024, 512, 512)
    );
    println!(
        "{}",
        serde_json::json!({"scenario":"one invalid bank, 1024 candidates, one overflow","hardware_requested":c.hardware_requested,
        "hardware_accepted":c.hardware_accepted,"hardware_bank_rejected":c.hardware_bank_rejected,
        "controller_requested":c.controller_requested,"controller_accepted":c.controller_accepted,
        "packet_sprites":packet.composer.sprites.len(),"limitation":"diagnostic hardware path only; not a replay or VM syscall total"})
    );
}
