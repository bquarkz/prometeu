//! Full-packet closure measurement and independent opaque resource oracle.
//! Run in release. --baseline records the original defect without accepting it.
#[allow(dead_code)]
#[path = "../../../../../runtime/crates/host/prometeu-host-headless/tests/support/camera.rs"]
mod camera;

use prometeu_drivers::{ControlledWallClock, LocalFramebufferRenderBackend, hardware::Hardware};
use prometeu_hal::{
    Game2DFrameComposer, Gfx2dCommand, RenderSubmission, RenderSubmissionPacket,
    RenderSubmissionSink,
    asset::*,
    cartridge::*,
    color::Color,
    glyph::Glyph,
    glyph_bank::TileSize,
    sprite::Sprite,
    tile::Tile,
    tilemap::TileMap,
    tilemap_bank::TilemapBank,
    tilemap_layer::{ParallaxFactor, TilemapLayer},
};
use prometeu_system::{RenderWorkerHandoff, VirtualMachineRuntime};
use serde_json::json;
use std::{
    hint::black_box,
    sync::Arc,
    time::{Duration, Instant},
};

const W: usize = 640;
const H: usize = 360;
const WARMUP: usize = 120;
const SAMPLES: usize = 600;

// Every map/glyph combination is visually distinguishable. No raster/cache
// implementation is used to calculate the expected image.
fn expected(map: bool, background: bool, character: bool) -> Vec<u32> {
    let mut pixels = vec![0; W * H];
    for y in 0..H {
        for x in 0..W {
            let glyph = ((x / 8 + y / 8) % 2) ^ usize::from(map);
            pixels[y * W + x] = background_color(background, glyph).raw();
        }
    }
    for y in 30..38 {
        for x in 30..38 {
            pixels[y * W + x] = character_color(character).raw();
        }
    }
    // Final overlay is part of the closed commands, not the bank image.
    pixels[0] = Color::WHITE.raw();
    pixels
}

fn background_color(night: bool, glyph: usize) -> Color {
    [
        [Color::rgba(220, 100, 30, 255), Color::rgba(180, 160, 50, 255)],
        [Color::rgba(20, 40, 100, 255), Color::rgba(40, 20, 80, 255)],
    ][usize::from(night)][glyph]
}

fn character_color(night: bool) -> Color {
    if night { Color::rgba(120, 40, 200, 255) } else { Color::rgba(40, 220, 80, 255) }
}

fn fixture() -> Hardware {
    let hw = Hardware::new(Arc::new(ControlledWallClock::new(0)));
    let mut entries = Vec::new();
    let mut bytes = Vec::new();
    let mut add = |id, kind, payload: Vec<u8>, decoded, metadata| {
        entries.push(AssetEntry {
            asset_id: id,
            asset_name: format!("closed-frame-{id}"),
            bank_type: kind,
            offset: bytes.len() as u64,
            size: payload.len() as u64,
            decoded_size: decoded as u64,
            codec: AssetCodec::None,
            metadata,
        });
        bytes.extend(payload);
    };
    for night in [false, true] {
        for character in [false, true] {
            // 16x8 atlas: two solid 8x8 glyphs with indices 1 and 2.
            let mut payload = Vec::new();
            for _y in 0..8 {
                payload.extend([0x11; 4]);
                payload.extend([0x22; 4]);
            }
            for i in 0..16 {
                let c = if character {
                    character_color(night)
                } else {
                    background_color(night, usize::from(i == 2))
                };
                payload.extend(c.raw().to_be_bytes());
            }
            add(
                100 + i32::from(night) * 10 + i32::from(character),
                BankType::GLYPH,
                payload,
                128 + 64,
                json!({"tile_size":8,"width":16,"height":8,"palette_count":1,"palette_authored":1}),
            );
        }
        let map = TilemapBank {
            layers: std::array::from_fn(|layer| TilemapLayer {
                active: layer == 0,
                glyph_asset_id: 100 + i32::from(night) * 10,
                tile_size: TileSize::Size8,
                parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
                tilemap: TileMap {
                    width: 80,
                    height: 45,
                    tiles: (0..80 * 45)
                        .map(|n| Tile {
                            active: layer == 0,
                            glyph: Glyph {
                                glyph_id: (((n % 80 + n / 80) % 2) ^ usize::from(night)) as u16,
                                palette_id: 0,
                            },
                            flip_x: false,
                            flip_y: false,
                        })
                        .collect(),
                },
            }),
        };
        let payload = camera::tilemap_payload(&map);
        add(
            200 + i32::from(night),
            BankType::TILEMAP,
            payload,
            4 * (TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1 + 80 * 45 * std::mem::size_of::<Tile>()),
            json!({}),
        );
    }
    hw.assets.initialize_for_cartridge(entries, vec![], AssetsPayloadSource::from_bytes(bytes));
    install(&hw, false);
    let day_background = ready(&hw, 100, 2);
    assert_eq!(hw.assets.commit(day_background), AssetOpStatus::Ok);
    hw.assets.apply_commits();
    hw
}

fn ready(hw: &Hardware, id: i32, slot: usize) -> HandleId {
    let handle = hw.assets.load(id, slot).unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    while hw.assets.status(handle) != LoadStatus::READY {
        assert_ne!(hw.assets.status(handle), LoadStatus::ERROR);
        assert!(Instant::now() < deadline);
        std::thread::yield_now();
    }
    handle
}

fn install(hw: &Hardware, night: bool) {
    let handles = [
        ready(hw, 100 + i32::from(night) * 10, 0),
        ready(hw, 101 + i32::from(night) * 10, 1),
        ready(hw, 200 + i32::from(night), 0),
    ];
    for h in handles {
        assert_eq!(hw.assets.commit(h), AssetOpStatus::Ok);
    }
    hw.assets.apply_commits();
    for h in handles {
        assert_eq!(hw.assets.status(h), LoadStatus::COMMITTED);
    }
}

fn commands(hw: &mut Hardware, count: usize) {
    hw.frame_composer.begin_frame();
    for _ in 0..count {
        assert!(hw.frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 30,
            y: 30,
            layer: 3,
            bank_id: 1,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        }));
    }
}

fn close(hw: &Hardware, runtime: &mut VirtualMachineRuntime) -> RenderSubmission {
    // Same sequence as the runtime: composer, buffered overlay, manager envelope.
    let commands = vec![Gfx2dCommand::FillRect {
        rect: prometeu_hal::primitives::Rect { x: 0, y: 0, w: 1, h: 1 },
        color: Color::WHITE,
    }];
    let packet = hw.close_game2d_packet_with_commands(commands);
    runtime.render_manager.close_frame_with_packet(RenderSubmissionPacket::Game2D(packet)).unwrap();
    runtime.render_manager.take_pending_for_worker().unwrap()
}

fn diff(a: &[u32], b: &[u32]) -> usize {
    assert_eq!(a.len(), W * H);
    assert_eq!(b.len(), W * H);
    a.iter().zip(b).filter(|(x, y)| x != y).count()
}

#[test]
fn independent_oracles_distinguish_all_resource_combinations() {
    let images: Vec<_> =
        (0..8).map(|bits| expected(bits & 1 != 0, bits & 2 != 0, bits & 4 != 0)).collect();
    for (i, a) in images.iter().enumerate() {
        assert_eq!(a[0], Color::WHITE.raw());
        for b in &images[i + 1..] {
            assert!(diff(a, b) >= 64, "a mixed resource set must be detectable");
        }
    }
}

fn main() {
    if std::env::args().any(|a| a == "--delayed") {
        delayed_close_measure();
        return;
    }
    if std::env::args().any(|a| a == "--retention") {
        retention_measure();
        return;
    }
    let baseline = std::env::args().any(|a| a == "--baseline");
    let mut hw = fixture();
    assert!(hw.frame_composer.bind_tilemap_bank(0));
    let mut manager = VirtualMachineRuntime::new(None);
    manager.render_manager.set_active_app_mode(prometeu_hal::app_mode::AppMode::Game);
    let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
        W,
        H,
        hw.memory_banks.clone(),
        hw.assets.glyph_asset_slot_index(),
    );
    let day = expected(false, false, false);
    let night = expected(true, true, true);
    assert_eq!(diff(&day, &night), W * H - 1);
    commands(&mut hw, 1);
    let initial = close(&hw, &mut manager);
    assert_eq!(diff(&backend.render_submission(&initial).unwrap().pixels, &day), 0);
    commands(&mut hw, 1);
    let delayed = close(&hw, &mut manager);
    install(&hw, true);
    let q = RenderWorkerHandoff::default();
    q.publish(delayed.clone());
    let delayed = q.take_latest().unwrap();
    for (label, frame) in [
        ("warm", backend.render_submission(&delayed).unwrap()),
        (
            "cold",
            LocalFramebufferRenderBackend::new_with_memory_banks(
                W,
                H,
                hw.memory_banks.clone(),
                hw.assets.glyph_asset_slot_index(),
            )
            .render_submission(&delayed)
            .unwrap(),
        ),
    ] {
        println!(
            "{}",
            json!({"kind":"pixels","consumer":label,"frame_id":delayed.frame_id.get(),
            "expected":"day","diff_day":diff(&frame.pixels,&day),"diff_night":diff(&frame.pixels,&night),
            "diff_old_map_new_glyphs":diff(&frame.pixels,&expected(false,true,true))})
        );
        if !baseline {
            assert_eq!(diff(&frame.pixels, &day), 0);
        }
    }
    hw.submit_render_submission(delayed.clone()).unwrap();
    println!(
        "{}",
        json!({"kind":"pixels","consumer":"synchronous","frame_id":delayed.frame_id.get(),
        "expected":"day","diff_day":diff(hw.gfx.front_buffer(),&day),"diff_night":diff(hw.gfx.front_buffer(),&night)})
    );
    if !baseline {
        assert_eq!(diff(hw.gfx.front_buffer(), &day), 0);
    }
    commands(&mut hw, 1);
    let after = close(&hw, &mut manager);
    let frame = backend.render_submission(&after).unwrap();
    println!(
        "{}",
        json!({"kind":"pixels","consumer":"warm","frame_id":after.frame_id.get(),
        "expected":"night","diff_day":diff(&frame.pixels,&day),"diff_night":diff(&frame.pixels,&night)})
    );
    if !baseline {
        assert_eq!(diff(&frame.pixels, &night), 0);
    }
    for count in [1, 512] {
        for switching in [false, true] {
            for i in 0..WARMUP + SAMPLES {
                if switching {
                    install(&hw, i % 2 == 0);
                }
                commands(&mut hw, count);
                let start = Instant::now();
                let submission = black_box(close(&hw, &mut manager));
                let ns = start.elapsed().as_nanos();
                println!(
                    "{}",
                    json!({"kind":"sample","sprites":count,"switching":switching,
                    "sample":i,"warmup":i<WARMUP,"close_ns":ns,"frame_id":submission.frame_id.get()})
                );
            }
        }
    }
}

#[cfg(test)]
mod closed_frame_tests {
    use super::*;
    use prometeu_drivers::GlyphBankPoolAccess;
    fn setup() -> (Hardware, VirtualMachineRuntime, LocalFramebufferRenderBackend) {
        let mut hw = fixture();
        assert!(hw.frame_composer.bind_tilemap_bank(0));
        let manager = VirtualMachineRuntime::new(None);
        let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
            W,
            H,
            hw.memory_banks.clone(),
            hw.assets.glyph_asset_slot_index(),
        );
        (hw, manager, backend)
    }
    #[test]
    fn ready_pending_and_applied_batches_have_the_expected_complete_images() {
        let (mut hw, mut manager, backend) = setup();
        commands(&mut hw, 1);
        let day = close(&hw, &mut manager);
        let handles = [ready(&hw, 110, 0), ready(&hw, 111, 1), ready(&hw, 201, 0)];
        commands(&mut hw, 1);
        let ready_frame = close(&hw, &mut manager);
        for h in handles {
            assert_eq!(hw.assets.commit(h), AssetOpStatus::Ok);
        }
        commands(&mut hw, 1);
        let pending = close(&hw, &mut manager);
        hw.assets.apply_commits();
        commands(&mut hw, 1);
        let night = close(&hw, &mut manager);
        for p in [day, ready_frame, pending, night.clone()] {
            let expected = if p.frame_id == night.frame_id {
                expected(true, true, true)
            } else {
                expected(false, false, false)
            };
            assert_eq!(diff(&backend.render_submission(&p).unwrap().pixels, &expected), 0);
            let cold = LocalFramebufferRenderBackend::new_with_memory_banks(
                W,
                H,
                hw.memory_banks.clone(),
                hw.assets.glyph_asset_slot_index(),
            );
            assert_eq!(diff(&cold.render_submission(&p).unwrap().pixels, &expected), 0);
            hw.submit_render_submission(p).unwrap();
            assert_eq!(diff(hw.gfx.front_buffer(), &expected), 0);
        }
    }
    #[test]
    fn latest_wins_releases_replaced_resources_and_output_does_not_keep_them() {
        let (mut hw, mut manager, backend) = setup();
        let bank = hw.memory_banks.glyph_bank_slot(1).unwrap();
        let normal = Arc::strong_count(&bank);
        commands(&mut hw, 1);
        let day = close(&hw, &mut manager);
        assert_eq!(Arc::strong_count(&bank), normal + 1);
        let q = RenderWorkerHandoff::default();
        q.publish(day);
        install(&hw, true);
        let after_install = Arc::strong_count(&bank);
        commands(&mut hw, 1);
        let night = close(&hw, &mut manager);
        q.publish(night);
        assert_eq!(Arc::strong_count(&bank), after_install - 1);
        let submission = q.take_latest().unwrap();
        let frame = backend.render_submission(&submission).unwrap();
        assert_eq!(diff(&frame.pixels, &expected(true, true, true)), 0);
        let new_bank = hw.memory_banks.glyph_bank_slot(1).unwrap();
        let retained = Arc::strong_count(&new_bank);
        drop(submission);
        assert_eq!(Arc::strong_count(&new_bank), retained - 1);
        black_box(frame);
    }
    #[test]
    fn sprites_without_map_keep_the_closed_bank() {
        let (mut hw, mut manager, backend) = setup();
        hw.frame_composer.unbind_tilemap_bank();
        commands(&mut hw, 1);
        let day = close(&hw, &mut manager);
        install(&hw, true);
        let mut expected = vec![0; W * H];
        expected[0] = Color::WHITE.raw();
        for y in 30..38 {
            for x in 30..38 {
                expected[y * W + x] = character_color(false).raw();
            }
        }
        assert_eq!(diff(&backend.render_submission(&day).unwrap().pixels, &expected), 0);
        hw.submit_render_submission(day).unwrap();
        assert_eq!(diff(hw.gfx.front_buffer(), &expected), 0);
    }
    #[test]
    fn stale_context_and_foreign_domain_reject_without_retargeting_resources() {
        let (mut hw, mut manager, backend) = setup();
        commands(&mut hw, 1);
        let old = close(&hw, &mut manager);
        let other = fixture();
        let foreign = LocalFramebufferRenderBackend::new_with_memory_banks(
            W,
            H,
            other.memory_banks.clone(),
            other.assets.glyph_asset_slot_index(),
        );
        assert!(foreign.render_submission(&old).is_err());
        hw.assets.shutdown();
        install(&hw, true);
        assert!(backend.render_submission(&old).is_err());
        assert!(hw.submit_render_submission(old).is_err());
    }
}

#[cfg(test)]
mod viewport_tests {
    use super::*;
    use prometeu_drivers::{GlyphBankPoolInstaller, TilemapBankPoolInstaller};
    #[test]
    fn closed_viewports_refresh_removed_cells_geometry_and_scroll() {
        let small = camera::CameraFixture::new("size8", 80, 45);
        let large = camera::CameraFixture::new("size16", 80, 45);
        let mut hw = small.hardware(false);
        assert!(hw.frame_composer.bind_tilemap_bank(0));
        let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
            W,
            H,
            hw.memory_banks.clone(),
            hw.assets.glyph_asset_slot_index(),
        );
        let mut frame = 10;
        for (fixture, changed, cx, cy) in [
            (&small, false, 0, 0),
            (&small, true, 0, 0),
            (&large, false, 0, 0),
            (&large, false, 64, 32),
            (&large, false, 64, 32),
            (&small, false, 0, 0),
        ] {
            let mut bindings = [None; 16];
            for i in 0..4 {
                hw.memory_banks.install_glyph_bank(i, Arc::new(fixture.glyph_bank(i)));
                bindings[i] = Some(100 + i as i32);
            }
            hw.assets.glyph_asset_slot_index().rebuild_from_slots(&bindings);
            let map = if changed { fixture.alternate_tilemap() } else { fixture.tilemap.clone() };
            hw.memory_banks.install_tilemap_bank(0, Arc::new(map.clone()));
            hw.frame_composer.begin_frame();
            hw.frame_composer.set_camera(cx, cy);
            for s in camera::sprites() {
                assert!(hw.frame_composer.emit_sprite(s));
            }
            let packet = hw.close_game2d_packet();
            let submission = RenderSubmission::game2d(prometeu_hal::FrameId::new(frame), packet);
            frame += 1;
            let expected = fixture.expected(Some(&map), cx, cy, false);
            assert_eq!(diff(&backend.render_submission(&submission).unwrap().pixels, &expected), 0);
            hw.submit_render_submission(submission.clone()).unwrap();
            assert_eq!(diff(hw.gfx.front_buffer(), &expected), 0);
            camera::assert_cache(hw.frame_composer.cache().unwrap(), &map);
            let mut probe = hw.frame_composer.resolver().unwrap().clone();
            assert!(
                probe.update(&map, cx, cy).refresh_requests.is_empty(),
                "stable viewport remains incremental"
            );
            // Same closed frame and cache can be replayed after removing live slots.
            hw.memory_banks.clear_glyph_banks();
            assert_eq!(diff(&backend.render_submission(&submission).unwrap().pixels, &expected), 0);
        }
    }
}

#[cfg(test)]
mod concurrent_draw_tests {
    use super::*;
    use prometeu_drivers::GlyphBankPoolInstaller;
    use prometeu_hal::render_resources::{ClosedGraphicsResources, GraphicsResourceHandle};
    use std::sync::atomic::{AtomicBool, Ordering};
    struct InstallOnRead {
        captured: GraphicsResourceHandle,
        assets: Arc<prometeu_drivers::AssetManager>,
        handles: [HandleId; 3],
        once: AtomicBool,
        domain: u64,
    }
    impl ClosedGraphicsResources for InstallOnRead {
        fn is_valid(&self) -> bool {
            true
        }
        fn domain(&self) -> u64 {
            self.domain
        }
        fn with_glyph(
            &self,
            slot: usize,
            read: &mut dyn FnMut(&prometeu_hal::glyph_bank::GlyphBank),
        ) -> bool {
            if !self.once.swap(true, Ordering::SeqCst) {
                for h in self.handles {
                    assert_eq!(self.assets.commit(h), AssetOpStatus::Ok);
                }
                self.assets.apply_commits();
            }
            self.captured.with_glyph(slot, |bank| read(bank)).is_some()
        }
        fn with_tilemap(&self, read: &mut dyn FnMut(&TilemapBank)) -> bool {
            self.captured.with_tilemap(|bank| read(bank)).is_some()
        }
        fn layer_slots(&self) -> [Option<usize>; 4] {
            self.captured.layer_slots()
        }
        fn tilemap_identity(&self) -> Option<u64> {
            self.captured.tilemap_identity()
        }
    }
    #[test]
    fn full_frame_stays_diurnal_when_public_commit_runs_during_drawing() {
        let mut hw = fixture();
        assert!(hw.frame_composer.bind_tilemap_bank(0));
        commands(&mut hw, 1);
        let mut packet = hw.close_game2d_packet();
        packet.gfx2d = vec![Gfx2dCommand::FillRect {
            rect: prometeu_hal::primitives::Rect { x: 0, y: 0, w: 1, h: 1 },
            color: Color::WHITE,
        }];
        let domain = hw.memory_banks.graphics_publication().unwrap().domain();
        let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
            W,
            H,
            hw.memory_banks.clone(),
            hw.assets.glyph_asset_slot_index(),
        );
        let handles = [ready(&hw, 110, 0), ready(&hw, 111, 1), ready(&hw, 201, 0)];
        let assets = Arc::new(hw.assets);
        let captured = packet.resources.take().unwrap();
        packet.resources = Some(GraphicsResourceHandle::new(
            u64::MAX,
            InstallOnRead {
                captured,
                assets: assets.clone(),
                handles,
                once: AtomicBool::new(false),
                domain,
            },
        ));
        let submission = RenderSubmission::game2d(prometeu_hal::FrameId::new(10), packet);
        assert_eq!(
            diff(
                &backend.render_submission(&submission).unwrap().pixels,
                &expected(false, false, false)
            ),
            0
        );
        assert_eq!(
            diff(
                &backend.render_submission(&submission).unwrap().pixels,
                &expected(false, false, false)
            ),
            0
        );
        drop(submission);
        hw.assets = Arc::try_unwrap(assets).ok().unwrap();
        commands(&mut hw, 1);
        let mut manager = VirtualMachineRuntime::new(None);
        let night = close(&hw, &mut manager);
        assert_eq!(
            diff(&backend.render_submission(&night).unwrap().pixels, &expected(true, true, true)),
            0
        );
    }
}

fn retention_measure() {
    use prometeu_drivers::{GlyphBankPoolInstaller, GraphicsInstall};
    use prometeu_hal::{app_mode::AppMode, glyph_bank::GlyphBank};
    fn batch(
        hw: &Hardware,
        color: Color,
    ) -> (std::sync::Weak<GlyphBank>, std::sync::Weak<TilemapBank>, usize) {
        let mut glyph = GlyphBank::new(TileSize::Size8, 8, 8);
        glyph.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
        glyph.palette_mut(0).unwrap()[1] = color;
        let glyph = Arc::new(glyph);
        let map = Arc::new(TilemapBank {
            layers: std::array::from_fn(|i| TilemapLayer {
                active: i == 0,
                glyph_asset_id: 100,
                tile_size: TileSize::Size8,
                parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
                tilemap: TileMap {
                    width: 80,
                    height: 45,
                    tiles: vec![
                        Tile {
                            active: i == 0,
                            glyph: Glyph { glyph_id: 0, palette_id: 0 },
                            flip_x: false,
                            flip_y: false
                        };
                        80 * 45
                    ],
                },
            }),
        });
        let bytes = std::mem::size_of::<GlyphBank>()
            + glyph.glyphs.iter().map(|g| g.pixels.len()).sum::<usize>()
            + glyph.glyphs.capacity()
                * std::mem::size_of::<prometeu_hal::glyph_bank::GlyphPixels>()
            + glyph.palettes.capacity() * std::mem::size_of::<[Color; 16]>()
            + std::mem::size_of::<TilemapBank>()
            + map
                .layers
                .iter()
                .map(|l| l.tilemap.tiles.capacity() * std::mem::size_of::<Tile>())
                .sum::<usize>();
        let weak = (Arc::downgrade(&glyph), Arc::downgrade(&map), bytes);
        hw.memory_banks.graphics_publication().unwrap().publish(vec![
            GraphicsInstall::Glyph { slot: 0, asset: 100, bank: glyph.clone() },
            GraphicsInstall::Glyph { slot: 1, asset: 101, bank: glyph },
            GraphicsInstall::Tilemap { slot: 0, bank: map },
        ]);
        weak
    }
    let mut hw = Hardware::new(Arc::new(ControlledWallClock::new(0)));
    let day = batch(&hw, Color::RED);
    assert_eq!(hw.bind_tilemap_bank(0), prometeu_hal::ComposerOpStatus::Ok);
    let mut manager = VirtualMachineRuntime::new(None);
    let q = RenderWorkerHandoff::default();
    commands(&mut hw, 1);
    q.publish(close(&hw, &mut manager));
    let in_use = q.take_latest().unwrap();
    let night = batch(&hw, Color::GREEN);
    commands(&mut hw, 1);
    q.publish(close(&hw, &mut manager));
    let live = batch(&hw, Color::BLUE);
    assert!(day.0.upgrade().is_some() && day.1.upgrade().is_some());
    assert!(night.0.upgrade().is_some() && night.1.upgrade().is_some());
    println!(
        "{}",
        json!({"kind":"retention","scope":"direct installs without asset cache; one drawing, one pending, third version installed",
        "handle_bytes":std::mem::size_of::<prometeu_hal::render_resources::GraphicsResourceHandle>(),
        "packet_bytes":std::mem::size_of::<prometeu_hal::Game2DFramePacket>(),
        "unique_bank_bytes_per_version":day.2,"extra_old_bank_bytes_peak":day.2+night.2,
        "normal_live_bank_bytes":live.2,"ownership":format!("{:?}",prometeu_hal::RenderOwnership::new(0,AppMode::Game,prometeu_hal::title_identity::AppId::SYSTEM)),
        "excluded":"allocator and Arc headers; framebuffers, commands, snapshot metadata accounted separately"})
    );
    commands(&mut hw, 1);
    q.publish(close(&hw, &mut manager));
    assert!(night.0.upgrade().is_none() && night.1.upgrade().is_none());
    let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
        W,
        H,
        hw.memory_banks.clone(),
        hw.assets.glyph_asset_slot_index(),
    );
    let pixels = backend.render_submission(&in_use).unwrap();
    drop(in_use);
    assert!(day.0.upgrade().is_none() && day.1.upgrade().is_none());
    assert_eq!(pixels.pixels[1], Color::RED.raw());
    q.request_shutdown();
    println!(
        "{}",
        json!({"kind":"retention_release","pending_replacement":"old version freed","draw_end_with_frame_retained":"old version freed","shutdown_discards":q.telemetry().shutdown_discards})
    );
}

#[cfg(test)]
mod slot_visibility_tests {
    use super::*;
    #[test]
    fn unrelated_map_slot_and_glyph_only_commits_preserve_binding_and_order() {
        let mut hw = fixture();
        assert_eq!(hw.bind_tilemap_bank(0), prometeu_hal::ComposerOpStatus::Ok);
        let mut manager = VirtualMachineRuntime::new(None);
        let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
            W,
            H,
            hw.memory_banks.clone(),
            hw.assets.glyph_asset_slot_index(),
        );
        let other = ready(&hw, 201, 3);
        assert_eq!(hw.assets.commit(other), AssetOpStatus::Ok);
        hw.assets.apply_commits();
        commands(&mut hw, 1);
        let day = close(&hw, &mut manager);
        assert_eq!(
            diff(&backend.render_submission(&day).unwrap().pixels, &expected(false, false, false)),
            0
        );
        let glyph = ready(&hw, 111, 1);
        assert_eq!(hw.assets.commit(glyph), AssetOpStatus::Ok);
        hw.assets.apply_commits();
        commands(&mut hw, 1);
        let changed = close(&hw, &mut manager);
        assert_eq!(
            diff(
                &backend.render_submission(&changed).unwrap().pixels,
                &expected(false, false, true)
            ),
            0
        );
        assert_eq!(
            diff(&backend.render_submission(&day).unwrap().pixels, &expected(false, false, false)),
            0
        );
        hw.submit_render_submission(changed).unwrap();
        assert_eq!(diff(hw.gfx.front_buffer(), &expected(false, false, true)), 0);
    }
}

fn delayed_close_measure() {
    let mut hw = fixture();
    assert_eq!(hw.bind_tilemap_bank(0), prometeu_hal::ComposerOpStatus::Ok);
    let mut manager = VirtualMachineRuntime::new(None);
    let q = RenderWorkerHandoff::default();
    commands(&mut hw, 512);
    q.publish(close(&hw, &mut manager));
    let in_use = q.take_latest().unwrap();
    for i in 0..WARMUP + SAMPLES {
        install(&hw, i % 2 == 0);
        commands(&mut hw, 512);
        let start = Instant::now();
        let submission = black_box(close(&hw, &mut manager));
        let closed = Instant::now();
        q.publish(submission);
        let end = Instant::now();
        println!(
            "{}",
            json!({"kind":"delayed_sample","sample":i,"warmup":i<WARMUP,"sprites":512,"switching":true,
            "close_ns":closed.duration_since(start).as_nanos(),"publish_ns":end.duration_since(closed).as_nanos(),
            "producer_ns":end.duration_since(start).as_nanos()})
        );
    }
    assert_eq!(q.telemetry().replaced_before_consume, (WARMUP + SAMPLES - 1) as u64);
    let backend = LocalFramebufferRenderBackend::new_with_memory_banks(
        W,
        H,
        hw.memory_banks.clone(),
        hw.assets.glyph_asset_slot_index(),
    );
    assert_eq!(
        diff(&backend.render_submission(&in_use).unwrap().pixels, &expected(false, false, false)),
        0
    );
    let latest = q.take_latest().unwrap();
    assert_eq!(
        diff(&backend.render_submission(&latest).unwrap().pixels, &expected(false, false, false)),
        0
    );
    println!(
        "{}",
        json!({"kind":"delayed_control","in_use":"old day image exact","pending_latest":"last committed day image exact",
        "replaced":q.telemetry().replaced_before_consume,"limitations":"consumer deterministically paused; no concurrent host contention or display scheduling measured"})
    );
}
