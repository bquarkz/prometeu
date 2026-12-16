#[path = "support/camera.rs"]
mod camera;
use camera::*;
use prometeu_drivers::{GlyphBankPoolAccess, TilemapBankPoolAccess};
use prometeu_hal::{Game2DFrameComposer, Gfx2dCommand, color::Color, primitives::Rect};
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};

fn assert_guest_frames(fixture: &CameraFixture, positions: &[(i32, i32)]) {
    let cartridge = fixture.cartridge(positions);
    let mut host = HeadlessHost::new();
    host.boot(cartridge.0.to_string_lossy()).unwrap();
    for (index, &(x, y)) in positions.iter().enumerate() {
        let result = host.advance_frame().unwrap();
        assert!(
            matches!(result, AdvanceFrameOutcome::FrameCompleted { logical_frame_index, .. }
            if logical_frame_index == index as u64 + 1),
            "{result:?}, fault={:?}",
            host.get_fault()
        );
        let frame = host.capture_frame().unwrap();
        assert_pixels(&frame.frame.pixels, &fixture.expected(Some(&fixture.tilemap), x, y, true));
    }
    assert!(host.get_fault().is_none());
}

#[test]
fn guest_camera_follow_teleport_parallax_and_return_match_canonical_pixels() {
    for profile in ["size8", "size16", "size32", "mixed", "finite-extreme"] {
        let fixture = CameraFixture::new(profile, 512, 256);
        let positions: Vec<_> = (0..24)
            .map(|n| (n * 4 - 16, 40 + n % 4))
            .chain((0..12).rev().map(|n| (n * 8, 42)))
            .chain([
                (1600, 1200),
                (0, 0),
                (-100, -70),
                (150, 80),
                (i32::MAX, i32::MIN),
                (i32::MIN, i32::MAX),
                (0, 0),
            ])
            .collect();
        assert_guest_frames(&fixture, &positions);
    }
}

#[test]
fn guest_first_frame_handles_extreme_cameras_and_admitted_empty_tilemaps() {
    for profile in ["size8", "mixed"] {
        for first in [(i32::MIN, 0), (0, i32::MIN), (i32::MAX, i32::MAX)] {
            assert_guest_frames(&CameraFixture::new(profile, 128, 128), &[first, (0, 0)]);
        }
        for (width, height) in [(u32::MAX as usize, 0), (0, u32::MAX as usize), (0, 0)] {
            let fixture = CameraFixture::new(profile, width, height);
            assert_guest_frames(&fixture, &[(0, 0), (i32::MAX, i32::MIN), (0, 0)]);
        }
    }
}

#[test]
fn closed_camera_packet_ignores_live_changes_and_preserves_resident_resources() {
    for profile in ["size8", "mixed"] {
        let fixture = CameraFixture::new(profile, 512, 256);
        let mut hw = fixture.hardware(false);
        let tilemap = hw.memory_banks.tilemap_bank_slot(0).unwrap();
        let tilemap_bytes = tilemap_payload(&tilemap);
        let glyphs: Vec<_> = (0..4).map(|i| hw.memory_banks.glyph_bank_slot(i).unwrap()).collect();
        hw.frame_composer.bind_tilemap_bank(0);
        hw.frame_composer.set_camera(40, 20);
        for sprite in sprites() {
            assert!(hw.frame_composer.emit_sprite(sprite));
        }
        let packet = hw.close_game2d_packet();
        let saved = packet.clone();
        hw.frame_composer.set_camera(i32::MAX, i32::MIN);
        hw.frame_composer.begin_frame();
        hw.frame_composer.unbind_tilemap_bank();
        hw.frame_composer.render_game2d_frame_packet(&packet, &mut hw.gfx);
        hw.gfx.present();
        assert_eq!(packet, saved);
        assert_eq!(hw.frame_composer.camera(), (40, 20));
        assert_pixels(
            hw.gfx.front_buffer(),
            &fixture.expected(Some(&fixture.tilemap), 40, 20, false),
        );
        assert_cache(hw.frame_composer.cache().unwrap(), &fixture.tilemap);
        assert!(hw.frame_composer.active_tilemap_bank().is_none());
        assert_resident_identity(&hw, &[tilemap], &glyphs);
        assert_eq!(tilemap_bytes, tilemap_payload(&hw.memory_banks.tilemap_bank_slot(0).unwrap()));
        for (i, actual) in glyphs.iter().enumerate() {
            let expected = fixture.glyph_bank(i);
            assert_eq!(actual.glyphs, expected.glyphs);
            assert_eq!(actual.palettes, expected.palettes);
        }
    }
}

#[test]
fn camera_tilemap_transitions_preserve_ring_contents_resources_and_no_tilemap_buffers() {
    for profile in ["size8", "mixed"] {
        let fixture = CameraFixture::new(profile, 512, 256);
        let mut hw = fixture.hardware(true);
        let tilemaps: Vec<_> =
            (0..2).map(|i| hw.memory_banks.tilemap_bank_slot(i).unwrap()).collect();
        let glyphs: Vec<_> = (0..4).map(|i| hw.memory_banks.glyph_bank_slot(i).unwrap()).collect();
        let mut reference_front = vec![Color::BLACK.raw(); WIDTH * HEIGHT];
        let mut reference_back = reference_front.clone();
        for (slot, x, y) in [
            (Some(0), 0, 0),
            (Some(0), 1600, 1200),
            (None, 0, 0),
            (Some(1), 100, 40),
            (Some(0), 20, 10),
        ] {
            hw.frame_composer.begin_frame();
            if slot != hw.frame_composer.active_tilemap_bank_slot() {
                match slot {
                    Some(slot) => assert!(hw.frame_composer.bind_tilemap_bank(slot)),
                    None => hw.frame_composer.unbind_tilemap_bank(),
                }
            }
            hw.frame_composer.set_camera(x, y);
            for sprite in sprites() {
                assert!(hw.frame_composer.emit_sprite(sprite));
            }
            let packet = hw.close_game2d_packet();
            assert_eq!((packet.composer.camera.x, packet.composer.camera.y), (x, y));
            hw.frame_composer.render_game2d_frame_packet(&packet, &mut hw.gfx);
            hw.gfx.apply_gfx2d_commands(&[Gfx2dCommand::FillRect {
                rect: Rect { x: 3, y: 4, w: 13, h: 7 },
                color: Color::CYAN,
            }]);
            hw.gfx.present();
            let direct = fixture.expected(slot.map(|i| tilemaps[i].as_ref()), x, y, true);
            let expected = if slot.is_some() {
                direct
            } else {
                // Blend sprites over the preserved back buffer before the overlay.
                fixture.expected_over(None, x, y, true, &reference_back)
            };
            assert_pixels(hw.gfx.front_buffer(), &expected);
            reference_back = std::mem::replace(&mut reference_front, expected);
            assert_resident_identity(&hw, &tilemaps, &glyphs);
            if let Some(i) = slot {
                assert_cache(hw.frame_composer.cache().unwrap(), &tilemaps[i]);
            }
        }
    }
}
