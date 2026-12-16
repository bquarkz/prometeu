use crate::asset::AssetManager;
use crate::audio::Audio;
use crate::frame_composer::FrameComposer;
use crate::gfx::Gfx;
use crate::memory_banks::{
    GlyphBankPoolAccess, GlyphBankPoolInstaller, MemoryBanks, SoundBankPoolAccess,
    SoundBankPoolInstaller, TilemapBankPoolAccess, TilemapBankPoolInstaller,
};
use crate::pad::Pad;
use crate::touch::Touch;
use prometeu_hal::cartridge::AssetsPayloadSource;
use prometeu_hal::sprite::Sprite;
use prometeu_hal::{
    AssetBridge, AudioBridge, InputPlatform, NoopTelemetryPlatform, PadBridge, RenderBackend,
    RuntimePlatform, TelemetryPlatform, TouchBridge, WallClock,
};
use prometeu_hal::{
    Game2DFrameComposer, Game2DFramePacket, RenderSubmission, RenderSubmissionPacket,
};
use prometeu_hal::{RenderSubmissionSink, RenderSubmitError};
use std::{sync::Arc, time::Instant};

#[derive(Clone, Copy, Debug)]
pub struct SyncFrameTimeline {
    pub ownership: prometeu_hal::RenderOwnership,
    pub frame_id: prometeu_hal::FrameId,
    pub logical_index: u64,
    pub begin: Instant,
    pub raster_begin: Instant,
    pub published: Instant,
}
#[derive(Default)]
struct TimelineProbe {
    armed: Option<(prometeu_hal::RenderOwnership, u64)>,
    begun: Option<(prometeu_hal::RenderOwnership, u64, Instant)>,
    latest: Option<SyncFrameTimeline>,
    superseded: u64,
    unmatched: u64,
}

/// Aggregate structure for all virtual hardware peripherals.
///
/// This struct represents the "Mainboard" of the PROMETEU console.
/// It acts as a container for all hardware subsystems. In the Prometeu
/// architecture, hardware is decoupled from the OS and VM, allowing
/// for easier testing and different host implementations (Desktop, Web, etc.).
///
/// ### Console Specifications:
/// - **Resolution**: 640x360 (16:9 Aspect Ratio).
/// - **Color Format**: RGBA8888.
/// - **Audio**: Stereo, Command-based mixing.
/// - **Input**: 12-button Digital Gamepad + Absolute Touch/Mouse.
pub struct Hardware {
    timeline_probe: Option<TimelineProbe>,
    sprite_metrics: std::sync::Mutex<prometeu_hal::render_submission::SpriteFrameMetrics>,
    wall_clock: Arc<dyn WallClock>,
    /// Shared physical memory bank ownership used by peripherals and worker backends.
    pub memory_banks: Arc<MemoryBanks>,
    /// The Graphics Processing Unit (GPU). Handles drawing primitives, sprites, and tilemaps.
    pub gfx: Gfx,
    /// Canonical frame orchestration owner for tilemap/camera/cache/resolver/sprites.
    pub frame_composer: FrameComposer,
    /// The Sound Processing Unit (SPU). Manages sample playback and volume control.
    pub audio: Audio,
    /// The standard digital gamepad. Provides state for D-Pad, face buttons, and triggers.
    pub pad: Pad,
    /// The absolute pointer input device (Mouse/Touchscreen).
    pub touch: Touch,
    /// The Asset Management system (DMA). Handles loading data into VRAM (GlyphBanks) and ARAM (SoundBanks).
    pub assets: AssetManager,
}

impl Hardware {
    /// Metrics from the most recently closed game frame.
    pub fn sprite_metrics(&self) -> prometeu_hal::render_submission::SpriteFrameMetrics {
        *self.sprite_metrics.lock().unwrap()
    }

    pub fn enable_sync_timeline(&mut self) {
        self.timeline_probe = Some(TimelineProbe::default());
    }
    pub fn arm_sync_timeline(
        &mut self,
        owner: Option<prometeu_hal::RenderOwnership>,
        logical_index: u64,
    ) {
        if let Some(probe) = &mut self.timeline_probe {
            let armed = owner
                .filter(|o| o.app_mode == prometeu_hal::app_mode::AppMode::Game)
                .map(|o| (o, logical_index));
            if probe.begun.is_some_and(|(o, i, _)| Some((o, i)) != armed) {
                probe.begun = None;
                probe.unmatched += 1;
            }
            probe.armed = armed;
        }
    }
    pub fn sync_timeline(&self) -> Option<SyncFrameTimeline> {
        let timeline = self.timeline_probe.as_ref()?.latest?;
        (self.gfx.publication_identity() == Some((timeline.ownership, timeline.frame_id)))
            .then_some(timeline)
    }
    pub fn acknowledge_sync_timeline(
        &mut self,
        owner: prometeu_hal::RenderOwnership,
        id: prometeu_hal::FrameId,
    ) {
        if let Some(probe) = &mut self.timeline_probe
            && probe.latest.is_some_and(|t| t.ownership == owner && t.frame_id == id)
        {
            probe.latest = None;
        }
    }
    pub fn sync_timeline_counts(&self) -> Option<(u64, u64)> {
        self.timeline_probe.as_ref().map(|p| (p.superseded, p.unmatched))
    }
    fn consume_render_submission(&mut self, submission: &RenderSubmission) {
        let beginning = self.timeline_probe.as_mut().and_then(|probe| {
            let start = probe.begun.take();
            match start {
                Some((owner, index, begin))
                    if owner == submission.ownership
                        && submission.is_coherent()
                        && submission.app_mode == owner.app_mode
                        && owner.app_mode == prometeu_hal::app_mode::AppMode::Game =>
                {
                    Some((index, begin, Instant::now()))
                }
                Some(_) => {
                    probe.unmatched += 1;
                    None
                }
                None => None,
            }
        });
        match &submission.packet {
            RenderSubmissionPacket::Game2D(packet) => {
                if packet.composer.bound_tilemap_bank.is_none() {
                    self.gfx.with_frame_resources(packet.resources.as_ref(), |gfx| {
                        gfx.render_game2d_frame_packet(packet)
                    });
                } else {
                    self.gfx.with_frame_resources(packet.resources.as_ref(), |gfx| {
                        gfx.set_frame_background(packet.composer.hud.background);
                        self.frame_composer.render_game2d_frame_packet(packet, gfx);
                        gfx.apply_hud_commands(&packet.composer.hud);
                        gfx.apply_gfx2d_commands(&packet.gfx2d);
                    });
                }
            }
            RenderSubmissionPacket::ShellUi(packet) => {
                self.gfx.render_shell_ui_frame_packet(packet);
            }
        }
        self.gfx.present_submission(submission);
        if let Some(probe) = &mut self.timeline_probe {
            if probe.latest.take().is_some() {
                probe.superseded += 1;
            }
            if let Some((logical_index, begin, raster_begin)) = beginning
                && self.gfx.publication_identity()
                    == Some((submission.ownership, submission.frame_id))
            {
                probe.latest = Some(SyncFrameTimeline {
                    ownership: submission.ownership,
                    frame_id: submission.frame_id,
                    logical_index,
                    begin,
                    raster_begin,
                    published: Instant::now(),
                });
            }
        }
    }
}

impl RenderSubmissionSink for Hardware {
    fn submit_render_submission(
        &mut self,
        submission: RenderSubmission,
    ) -> Result<(), RenderSubmitError> {
        if let RenderSubmissionPacket::Game2D(packet) = &submission.packet
            && packet.resources.as_ref().is_some_and(|r| {
                !r.is_valid_for(submission.ownership)
                    || !r.belongs_to(self.memory_banks.graphics.domain())
            })
        {
            if let Some(probe) = &mut self.timeline_probe
                && probe.begun.take().is_some()
            {
                probe.unmatched += 1;
            }
            return Err(RenderSubmitError::SubmissionRejected);
        }
        self.consume_render_submission(&submission);
        Ok(())
    }
}

impl RenderBackend for Hardware {
    fn render_frame(&mut self) {
        let packet = self.close_game2d_packet();
        self.gfx.with_frame_resources(packet.resources.as_ref(), |gfx| {
            gfx.set_frame_background(packet.composer.hud.background);
            self.frame_composer.render_game2d_frame_packet(&packet, gfx);
            gfx.apply_hud_commands(&packet.composer.hud);
            gfx.apply_gfx2d_commands(&packet.gfx2d);
        });
    }
}

impl Game2DFrameComposer for Hardware {
    fn set_background(&mut self, color: prometeu_hal::color::Color) {
        self.frame_composer.set_background(color);
    }
    fn begin_frame(&mut self) {
        if let Some(probe) = &mut self.timeline_probe
            && let Some((owner, index)) = probe.armed
        {
            if probe.begun.is_some() {
                probe.unmatched += 1;
            }
            probe.begun = Some((owner, index, Instant::now()));
        }
        self.frame_composer.begin_frame();
    }

    fn bind_tilemap_bank(&mut self, tilemap_bank_slot: usize) -> prometeu_hal::ComposerOpStatus {
        if self.frame_composer.bind_slot_for_packets(tilemap_bank_slot) {
            prometeu_hal::ComposerOpStatus::Ok
        } else {
            prometeu_hal::ComposerOpStatus::TilemapBankUnavailable
        }
    }

    fn unbind_tilemap_bank(&mut self) {
        self.frame_composer.unbind_tilemap_bank();
    }

    fn set_camera(&mut self, x: i32, y: i32) -> prometeu_hal::ComposerOpStatus {
        self.frame_composer.set_camera(x, y);
        prometeu_hal::ComposerOpStatus::Ok
    }

    fn emit_sprite(
        &mut self,
        sprite: Sprite,
        space: prometeu_hal::sprite::CoordinateSpace,
    ) -> prometeu_hal::ComposerOpStatus {
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| c.hardware_requested += 1);
        if sprite.layer >= 4 {
            self.frame_composer.reject_sprite();
            return prometeu_hal::ComposerOpStatus::LayerInvalid;
        }
        if !self
            .gfx
            .glyph_banks
            .glyph_palette_available(sprite.bank_id as usize, sprite.glyph.palette_id)
            || !self
                .memory_banks
                .glyph_bank_slot(sprite.bank_id as usize)
                .is_some_and(|bank| bank.glyph_dimensions(sprite.glyph.glyph_id).is_some())
        {
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| c.hardware_bank_rejected += 1);
            self.frame_composer.reject_sprite();
            return prometeu_hal::ComposerOpStatus::BankInvalid;
        }

        if self.frame_composer.emit_sprite_in_space(sprite, space) {
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| c.hardware_accepted += 1);
            prometeu_hal::ComposerOpStatus::Ok
        } else {
            prometeu_hal::ComposerOpStatus::CandidateOverflow
        }
    }

    fn record_invalid_sprite(&mut self) {
        self.frame_composer.reject_sprite();
    }

    fn emit_hud_glyph(
        &mut self,
        bank: i64,
        glyph: i64,
        palette: i64,
        x: i64,
        y: i64,
    ) -> prometeu_hal::ComposerOpStatus {
        use prometeu_hal::ComposerOpStatus;
        let (Ok(bank), Ok(glyph), Ok(palette), Ok(x), Ok(y)) = (
            u8::try_from(bank),
            u16::try_from(glyph),
            u8::try_from(palette),
            i32::try_from(x),
            i32::try_from(y),
        ) else {
            return self.frame_composer.reject_hud(ComposerOpStatus::ArgRangeInvalid);
        };
        let Some(resident) = self.memory_banks.glyph_bank_slot(bank as usize) else {
            return self.frame_composer.reject_hud(ComposerOpStatus::BankInvalid);
        };
        let valid = {
            let b = &resident;
            b.contains_palette(palette) && b.glyph_dimensions(glyph).is_some()
        };
        if !valid {
            return self.frame_composer.reject_hud(ComposerOpStatus::BankInvalid);
        }
        let status = self.frame_composer.emit_hud(bank, glyph, palette, x, y);
        if status != ComposerOpStatus::Ok {
            return status;
        }
        if !self.frame_composer.pin_hud_bank(resident) {
            return self.frame_composer.reject_hud(ComposerOpStatus::BankInvalid);
        }
        status
    }

    fn close_game2d_packet(&self) -> Game2DFramePacket {
        self.close_game2d_packet_with_commands(Vec::new())
    }
    fn close_game2d_packet_with_commands(
        &self,
        commands: Vec<prometeu_hal::Gfx2dCommand>,
    ) -> Game2DFramePacket {
        let mut packet = self.frame_composer.close_game2d_packet();
        packet.gfx2d = commands;
        self.memory_banks.graphics.capture_with_hud_and_slots(
            &mut packet,
            self.frame_composer.hud_bank(),
            self.frame_composer.candidate_slots(),
        );
        self.frame_composer.resolve_sprites(&mut packet);
        *self.sprite_metrics.lock().unwrap() = packet.composer.sprite_metrics;
        packet
    }
}

impl InputPlatform for Hardware {
    fn pad(&self) -> &dyn PadBridge {
        &self.pad
    }

    fn pad_mut(&mut self) -> &mut dyn PadBridge {
        &mut self.pad
    }

    fn touch(&self) -> &dyn TouchBridge {
        &self.touch
    }

    fn touch_mut(&mut self) -> &mut dyn TouchBridge {
        &mut self.touch
    }
}

static NOOP_TELEMETRY: NoopTelemetryPlatform = NoopTelemetryPlatform;

impl RuntimePlatform for Hardware {
    fn wall_clock(&self) -> &dyn WallClock {
        self.wall_clock.as_ref()
    }

    fn render_submission_sink(&mut self) -> &mut dyn RenderSubmissionSink {
        self
    }

    fn render_backend(&mut self) -> &mut dyn RenderBackend {
        self
    }

    fn game2d_frame_composer(&mut self) -> &mut dyn Game2DFrameComposer {
        self
    }

    fn audio(&self) -> &dyn AudioBridge {
        &self.audio
    }

    fn audio_mut(&mut self) -> &mut dyn AudioBridge {
        &mut self.audio
    }

    fn input(&self) -> &dyn InputPlatform {
        self
    }

    fn input_mut(&mut self) -> &mut dyn InputPlatform {
        self
    }

    fn assets(&self) -> &dyn AssetBridge {
        &self.assets
    }

    fn assets_mut(&mut self) -> &mut dyn AssetBridge {
        &mut self.assets
    }

    fn telemetry(&self) -> &dyn TelemetryPlatform {
        &NOOP_TELEMETRY
    }
}

impl Hardware {
    /// Internal hardware width in pixels.
    pub const W: usize = prometeu_hal::graphics_contract::WIDTH;
    /// Internal hardware height in pixels.
    pub const H: usize = prometeu_hal::graphics_contract::HEIGHT;

    /// Creates a fresh hardware instance with default settings.
    pub fn new(wall_clock: Arc<dyn WallClock>) -> Self {
        Self::new_with_memory_banks(Arc::new(MemoryBanks::new()), wall_clock)
    }

    /// Creates hardware with explicit shared bank ownership.
    pub fn new_with_memory_banks(
        memory_banks: Arc<MemoryBanks>,
        wall_clock: Arc<dyn WallClock>,
    ) -> Self {
        let assets = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            Arc::clone(&memory_banks) as Arc<dyn GlyphBankPoolInstaller>,
            Arc::clone(&memory_banks) as Arc<dyn SoundBankPoolInstaller>,
            Arc::clone(&memory_banks) as Arc<dyn TilemapBankPoolInstaller>,
        );
        let glyph_slot_index = assets.glyph_asset_slot_index();
        Self {
            timeline_probe: None,
            sprite_metrics: Default::default(),
            wall_clock,
            memory_banks: Arc::clone(&memory_banks),
            gfx: Gfx::new(
                Self::W,
                Self::H,
                Arc::clone(&memory_banks) as Arc<dyn GlyphBankPoolAccess>,
            ),
            frame_composer: FrameComposer::new(
                Self::W,
                Self::H,
                Arc::clone(&memory_banks) as Arc<dyn TilemapBankPoolAccess>,
                glyph_slot_index,
            ),
            audio: Audio::new(Arc::clone(&memory_banks) as Arc<dyn SoundBankPoolAccess>),
            pad: Pad::default(),
            touch: Touch::default(),
            assets,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory_banks::{
        GlyphBankPoolInstaller, TilemapBankPoolAccess, TilemapBankPoolInstaller,
    };
    use prometeu_hal::color::Color;
    use prometeu_hal::glyph::Glyph;
    use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
    use prometeu_hal::primitives::Rect;
    use prometeu_hal::tile::Tile;
    use prometeu_hal::tilemap::TileMap;
    use prometeu_hal::tilemap_bank::TilemapBank;
    use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
    use prometeu_hal::tilemap_viewport_cache::TilemapViewportCache;
    use prometeu_hal::tilemap_viewport_resolver::TilemapViewportResolver;
    use prometeu_hal::{
        BoundTilemapBankPacket, Camera2D, ComposerFramePacket, FrameId, GameSpritePacket,
        Gfx2dCommand, GfxUiCommand, ShellUiFramePacket,
    };

    #[test]
    fn sync_timeline_handles_multislice_supersession_and_transitions() {
        use prometeu_hal::{RenderOwnership, app_mode::AppMode};
        let mut hw = Hardware::new(Arc::new(crate::ControlledWallClock::default()));
        let app = "00000000-0000-4000-8000-000000000002".parse().unwrap();
        let owner = RenderOwnership::new(1, AppMode::Game, app);
        let next = RenderOwnership::new(2, AppMode::Game, app);
        hw.gfx.set_publication_identity_capture(true);
        hw.enable_sync_timeline();
        hw.arm_sync_timeline(Some(owner), 0);
        hw.begin_frame();
        // Arming the same logical frame in a later slice retains its original start.
        hw.arm_sync_timeline(Some(owner), 0);
        let packet = || Game2DFramePacket::default();
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::ZERO, packet()).with_ownership(owner),
        )
        .unwrap();
        let first = hw.sync_timeline().unwrap();
        assert_eq!(
            (first.ownership, first.frame_id, first.logical_index),
            (owner, FrameId::ZERO, 0)
        );
        assert!(first.begin <= first.raster_begin && first.raster_begin <= first.published);
        hw.arm_sync_timeline(Some(owner), 1);
        hw.begin_frame();
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::new(1), packet()).with_ownership(owner),
        )
        .unwrap();
        assert_eq!(hw.sync_timeline_counts(), Some((1, 0)));
        hw.acknowledge_sync_timeline(owner, FrameId::ZERO);
        assert!(hw.sync_timeline().is_some());
        hw.acknowledge_sync_timeline(owner, FrameId::new(1));
        assert!(hw.sync_timeline().is_none());
        hw.arm_sync_timeline(Some(owner), 2);
        hw.begin_frame();
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::ZERO, packet()).with_ownership(next),
        )
        .unwrap();
        assert!(hw.sync_timeline().is_none());
        assert_eq!(hw.sync_timeline_counts(), Some((1, 1)));
        hw.arm_sync_timeline(Some(next), 2);
        hw.begin_frame();
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::new(2), packet()).with_ownership(next),
        )
        .unwrap();
        hw.gfx.present();
        assert!(hw.sync_timeline().is_none());
        hw.arm_sync_timeline(Some(next), 4);
        hw.begin_frame();
        hw.arm_sync_timeline(Some(next), 5);
        assert_eq!(hw.sync_timeline_counts(), Some((1, 2)));
        hw.begin_frame();
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::new(6), packet()).with_ownership(next),
        )
        .unwrap();
        let offset = hw.sync_timeline().unwrap();
        assert_eq!((offset.logical_index, offset.frame_id), (5, FrameId::new(6)));
        assert_eq!(hw.sync_timeline_counts(), Some((2, 2)));
        // A submission without a new begin cannot reuse the consumed token.
        hw.submit_render_submission(
            RenderSubmission::game2d(FrameId::new(7), packet()).with_ownership(next),
        )
        .unwrap();
        assert!(hw.sync_timeline().is_none());
        assert_eq!(hw.sync_timeline_counts(), Some((3, 2)));
        hw.arm_sync_timeline(Some(next), 7);
        hw.begin_frame();
        let mut foreign = packet();
        crate::graphics_resources::GraphicsPublication::default().capture(&mut foreign);
        assert!(
            hw.submit_render_submission(
                RenderSubmission::game2d(FrameId::new(7), foreign).with_ownership(next)
            )
            .is_err()
        );
        assert_eq!(hw.sync_timeline_counts(), Some((3, 3)));
        hw.arm_sync_timeline(Some(next), 8);
        hw.begin_frame();
        hw.arm_sync_timeline(None, 8);
        assert_eq!(hw.sync_timeline_counts(), Some((3, 4)));
        hw.arm_sync_timeline(Some(next), 9);
        hw.begin_frame();
        hw.submit_render_submission(
            RenderSubmission::shell_ui(FrameId::new(12), ShellUiFramePacket::new(vec![]))
                .with_ownership(next),
        )
        .unwrap();
        assert!(hw.sync_timeline().is_none());
        assert_eq!(hw.sync_timeline_counts(), Some((3, 5)));
    }

    #[test]
    fn publication_identity_tracks_only_opted_in_submission_swaps() {
        use prometeu_hal::{RenderOwnership, app_mode::AppMode};
        let mut hw = Hardware::new(Arc::new(crate::ControlledWallClock::default()));
        let app = "00000000-0000-4000-8000-000000000002".parse().unwrap();
        let a = RenderOwnership::new(1, AppMode::Game, app);
        let b = RenderOwnership::new(2, AppMode::Game, app);
        let make = |owner, frame| {
            RenderSubmission::game2d(FrameId::new(frame), Game2DFramePacket::default())
                .with_ownership(owner)
        };
        hw.submit_render_submission(make(a, 0)).unwrap();
        assert_eq!(hw.gfx.publication_identity(), None);
        hw.gfx.set_publication_identity_capture(true);
        hw.submit_render_submission(make(a, 0)).unwrap();
        assert_eq!(hw.gfx.publication_identity(), Some((a, FrameId::ZERO)));
        hw.submit_render_submission(make(b, 0)).unwrap();
        assert_eq!(hw.gfx.publication_identity(), Some((b, FrameId::ZERO)));
        let mut foreign = Game2DFramePacket::default();
        crate::graphics_resources::GraphicsPublication::default().capture(&mut foreign);
        let rejected = RenderSubmission::game2d(FrameId::new(5), foreign).with_ownership(a);
        assert!(hw.submit_render_submission(rejected).is_err());
        assert_eq!(hw.gfx.publication_identity(), Some((b, FrameId::ZERO)));
        hw.gfx.present();
        assert_eq!(hw.gfx.publication_identity(), None);
        let shell = RenderOwnership::new(3, AppMode::Shell, app);
        hw.submit_render_submission(
            RenderSubmission::shell_ui(FrameId::ZERO, ShellUiFramePacket::new(vec![]))
                .with_ownership(shell),
        )
        .unwrap();
        assert_eq!(hw.gfx.publication_identity(), Some((shell, FrameId::ZERO)));
        hw.submit_render_submission(make(shell, 1)).unwrap();
        assert_eq!(hw.gfx.publication_identity(), None);
        hw.gfx.set_publication_identity_capture(false);
        hw.submit_render_submission(make(a, 2)).unwrap();
        assert_eq!(hw.gfx.publication_identity(), None);
    }

    fn make_glyph_bank() -> GlyphBank {
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palette_mut(0).unwrap()[1] = Color::RED;
        bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
        bank
    }

    #[test]
    fn hud_accepts_dense_v1_glyph_with_rectangular_dimensions() {
        use prometeu_hal::glyph_bank::{GlyphPixels, GlyphSpecialization};
        let banks = Arc::new(MemoryBanks::new());
        let mut bank = make_glyph_bank();
        bank.glyphs =
            vec![GlyphPixels { width: 16, height: 8, pixels: vec![23; 16 * 8].into_boxed_slice() }];
        bank.specialization = Some(GlyphSpecialization::Ui);
        bank.palettes[0][23] = Color::rgba(255, 255, 255, 128);
        banks.install_glyph_bank(1, Arc::new(bank));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        hw.begin_frame();
        hw.set_background(Color::BLUE);
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), prometeu_hal::ComposerOpStatus::Ok);
        let packet = hw.close_game2d_packet_with_commands(vec![]);
        hw.submit_render_submission(RenderSubmission::game2d(FrameId::ZERO, packet)).unwrap();
        assert_eq!(hw.gfx.front_buffer()[15], Color::rgba(128, 128, 255, 255).raw());
        hw.begin_frame();
        assert_eq!(hw.emit_hud_glyph(1, 701, 0, 0, 0), prometeu_hal::ComposerOpStatus::BankInvalid);
    }

    #[test]
    fn hud_snapshot_survives_rebinding_and_draws_before_gfx2d() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(1, Arc::new(make_glyph_bank()));
        let mut hw = Hardware::new_with_memory_banks(
            banks.clone(),
            Arc::new(crate::ControlledWallClock::default()),
        );
        hw.begin_frame();
        hw.set_background(Color::BLUE);
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, -2, -2), prometeu_hal::ComposerOpStatus::Ok);
        let mut replacement = make_glyph_bank();
        replacement.palette_mut(0).unwrap()[1] = Color::GREEN;
        banks.install_glyph_bank(1, Arc::new(replacement));
        let packet = hw.close_game2d_packet_with_commands(vec![Gfx2dCommand::FillRect {
            rect: Rect { x: 0, y: 0, w: 1, h: 1 },
            color: Color::WHITE,
        }]);
        let submission = RenderSubmission::game2d(FrameId::ZERO, packet);
        hw.submit_render_submission(submission.clone()).unwrap();
        assert_eq!(hw.gfx.front_buffer()[0], Color::WHITE.raw());
        assert_eq!(hw.gfx.front_buffer()[1], Color::RED.raw());
        assert_eq!(hw.gfx.front_buffer()[6], Color::BLUE.raw());
        let original = hw.gfx.front_buffer().to_vec();
        banks.install_glyph_bank(1, Arc::new(GlyphBank::new(TileSize::Size8, 8, 8)));
        hw.submit_render_submission(submission).unwrap();
        assert_eq!(hw.gfx.front_buffer(), original);
    }

    #[test]
    fn hud_errors_reject_the_entire_batch_until_the_next_frame() {
        use prometeu_hal::ComposerOpStatus::*;
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(1, Arc::new(make_glyph_bank()));
        banks.install_glyph_bank(2, Arc::new(make_glyph_bank()));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        hw.begin_frame();
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), Ok);
        assert_eq!(hw.emit_hud_glyph(2, 0, 0, 0, 0), HudBankMismatch);
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), HudBankMismatch);
        assert!(hw.close_game2d_packet().composer.hud.commands.is_empty());
        hw.begin_frame();
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), Ok);
        assert_eq!(hw.emit_hud_glyph(1, 1, 0, 0, 0), BankInvalid);
        assert!(hw.close_game2d_packet().composer.hud.commands.is_empty());
        hw.begin_frame();
        for _ in 0..crate::frame_composer::HUD_GLYPH_CAPACITY {
            assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), Ok);
        }
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), HudOverflow);
        assert!(hw.close_game2d_packet().composer.hud.commands.is_empty());
    }

    #[test]
    fn composer_background_is_frame_local() {
        let mut hw = Hardware::new(Arc::new(crate::ControlledWallClock::default()));
        hw.begin_frame();
        hw.set_background(Color::BLUE);
        assert_eq!(hw.close_game2d_packet().composer.hud.background, Some(Color::BLUE));
        hw.begin_frame();
        assert_eq!(hw.close_game2d_packet().composer.hud.background, None);
    }

    #[test]
    fn hud_overlays_tilemap_with_full_sprite_capacity_and_transparency() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hud = make_glyph_bank();
        hud.palette_mut(0).unwrap()[1] = Color::BLUE;
        hud.palette_mut(0).unwrap()[0] = Color::TRANSPARENT;
        hud.glyphs[0].pixels[1] = 0;
        banks.install_glyph_bank(1, Arc::new(hud));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_glyph_asset_id(0)));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let mut slots = [None; 16];
        slots[0] = Some(0);
        hw.assets.glyph_asset_slot_index().rebuild_from_slots(&slots);
        hw.begin_frame();
        assert_eq!(hw.bind_tilemap_bank(0), prometeu_hal::ComposerOpStatus::Ok);
        for _ in 0..512 {
            assert_eq!(
                hw.emit_sprite(
                    Sprite {
                        glyph: Glyph { glyph_id: 0, palette_id: 0 },
                        x: 0,
                        y: 0,
                        layer: 0,
                        bank_id: 0,
                        active: true,
                        flip_x: false,
                        flip_y: false,
                        priority: 0
                    },
                    prometeu_hal::sprite::CoordinateSpace::Screen
                ),
                prometeu_hal::ComposerOpStatus::Ok
            );
        }
        assert_eq!(hw.emit_hud_glyph(1, 0, 0, 0, 0), prometeu_hal::ComposerOpStatus::Ok);
        let packet = hw.close_game2d_packet();
        hw.submit_render_submission(RenderSubmission::game2d(FrameId::ZERO, packet)).unwrap();
        assert_eq!(hw.gfx.front_buffer()[0], Color::BLUE.raw());
        assert_eq!(hw.gfx.front_buffer()[1], Color::RED.raw());
    }

    fn make_tilemap() -> TilemapBank {
        make_tilemap_with_glyph_asset_id(1)
    }

    fn make_tilemap_with_glyph_asset_id(glyph_asset_id: i32) -> TilemapBank {
        let layer = TilemapLayer {
            active: true,
            glyph_asset_id,
            tile_size: TileSize::Size8,
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap {
                width: 4,
                height: 4,
                tiles: vec![
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 0, palette_id: 0 },
                        flip_x: false,
                        flip_y: false,
                    };
                    16
                ],
            },
        };

        TilemapBank { layers: std::array::from_fn(|_| layer.clone()) }
    }

    #[test]
    fn hardware_can_render_tilemap_from_shared_tilemap_bank_pipeline() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_glyph_asset_id(0)));

        let mut hardware = Hardware::new_with_memory_banks(
            Arc::clone(&banks),
            Arc::new(crate::ControlledWallClock::default()),
        );
        let tilemap = banks.tilemap_bank_slot(0).expect("tilemap bank slot 0 should be resident");
        let mut cache = TilemapViewportCache::new(&tilemap, 4, 4);
        cache.materialize_all_layers(&tilemap);

        let mut resolver = TilemapViewportResolver::new(16, 16, 4, 4, 12, 20);
        let update = resolver.update(&tilemap, 0, 0);

        hardware.gfx.render_from_tilemap_cache(&cache, &update, &[0, 0, 0, 0]);
        hardware.gfx.present();

        assert_eq!(hardware.gfx.front_buffer()[0], Color::RED.raw());
    }

    #[test]
    fn hardware_constructs_frame_composer_with_shared_tilemap_bank_access() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(2, Arc::new(make_tilemap()));

        let hardware =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let tilemap = hardware
            .frame_composer
            .tilemap_bank_slot(2)
            .expect("tilemap bank slot 2 should be resident");

        assert_eq!(hardware.frame_composer.viewport_size(), (Hardware::W, Hardware::H));
        assert_eq!(hardware.frame_composer.tilemap_bank_slot_count(), 16);
        assert_eq!(tilemap.layers[0].tile_size, TileSize::Size8);
    }

    #[test]
    fn publish_game2d_submission_applies_gfx2d_overlay_after_active_tilemap_bank() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_glyph_asset_id(0)));

        let mut hardware =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let mut glyph_slots = [None; 16];
        glyph_slots[0] = Some(0);
        hardware.assets.glyph_asset_slot_index().rebuild_from_slots(&glyph_slots);
        assert_eq!(
            Game2DFrameComposer::bind_tilemap_bank(&mut hardware, 0),
            prometeu_hal::ComposerOpStatus::Ok
        );

        let mut packet = Game2DFrameComposer::close_game2d_packet(&hardware);
        packet.gfx2d = vec![Gfx2dCommand::FillRect {
            rect: Rect { x: 0, y: 0, w: 1, h: 1 },
            color: Color::BLUE,
        }];

        RenderSubmissionSink::submit_render_submission(
            &mut hardware,
            RenderSubmission::game2d(FrameId::ZERO, packet),
        )
        .expect("local sink should publish Game2D packet");

        assert_eq!(hardware.gfx.front_buffer()[0], Color::BLUE.raw());
    }

    #[test]
    fn publish_game2d_submission_uses_packet_tilemap_and_sprites_not_live_frame_state() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_glyph_asset_id(0)));

        let mut hardware =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let mut glyph_slots = [None; 16];
        glyph_slots[0] = Some(0);
        hardware.assets.glyph_asset_slot_index().rebuild_from_slots(&glyph_slots);
        assert_eq!(
            Game2DFrameComposer::bind_tilemap_bank(&mut hardware, 0),
            prometeu_hal::ComposerOpStatus::Ok
        );

        let packet = Game2DFramePacket::new(
            ComposerFramePacket {
                sprite_metrics: Default::default(),
                bound_tilemap_bank: Some(BoundTilemapBankPacket { bank_id: 0 }),
                camera: Camera2D::default(),
                sprites: vec![GameSpritePacket {
                    glyph_id: 0,
                    palette_id: 0,
                    x: 0,
                    y: 0,
                    layer: 0,
                    bank_id: 0,
                    flip_x: false,
                    flip_y: false,
                    priority: 0,
                }],
                hud: Default::default(),
            },
            Vec::new(),
        );

        Game2DFrameComposer::begin_frame(&mut hardware);
        RenderSubmissionSink::submit_render_submission(
            &mut hardware,
            RenderSubmission::game2d(FrameId::ZERO, packet),
        )
        .expect("local sink should publish Game2D packet");

        assert_eq!(hardware.gfx.front_buffer()[0], Color::RED.raw());
    }

    #[test]
    fn render_submission_sink_accepts_owned_game2d_submission() {
        let mut hardware = Hardware::new(Arc::new(crate::ControlledWallClock::default()));
        let packet = Game2DFramePacket::new(
            ComposerFramePacket::default(),
            vec![Gfx2dCommand::Clear { color: Color::BLUE }],
        );
        let submission = RenderSubmission::game2d(FrameId::ZERO, packet);

        RenderSubmissionSink::submit_render_submission(&mut hardware, submission)
            .expect("local sink should accept owned Game2D submissions");

        assert_eq!(hardware.gfx.front_buffer()[0], Color::BLUE.raw());
    }

    #[test]
    fn render_submission_sink_accepts_owned_shell_ui_submission() {
        let mut hardware = Hardware::new(Arc::new(crate::ControlledWallClock::default()));
        let packet = ShellUiFramePacket::new(vec![GfxUiCommand::Clear { color: Color::RED }]);
        let submission = RenderSubmission::shell_ui(FrameId::ZERO, packet);

        RenderSubmissionSink::submit_render_submission(&mut hardware, submission)
            .expect("local sink should accept owned ShellUi submissions");

        assert_eq!(hardware.gfx.front_buffer()[0], Color::RED.raw());
    }

    #[test]
    fn sprite_validation_follows_replacement_and_clear_within_the_frame() {
        use crate::graphics_resources::GraphicsInstall;
        use prometeu_hal::ComposerOpStatus::{BankInvalid, Ok};
        let banks = Arc::new(MemoryBanks::new());
        let mut hw = Hardware::new_with_memory_banks(
            banks.clone(),
            Arc::new(crate::ControlledWallClock::default()),
        );
        let mut sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 63 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 1,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        let wide = Arc::new(GlyphBank::with_palette_count(TileSize::Size8, 8, 8, 64));
        let narrow = Arc::new(make_glyph_bank());

        hw.begin_frame();
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        banks.install_glyph_bank(1, wide.clone());
        assert_eq!(hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen), Ok);
        sprite.glyph.palette_id = 64;
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        sprite.glyph.palette_id = 63;
        banks.graphics.publish(vec![GraphicsInstall::Glyph { slot: 1, asset: 10, bank: narrow }]);
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        sprite.glyph.palette_id = 0;
        assert_eq!(hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen), Ok);
        banks.clear_glyph_banks();
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        banks.graphics.publish(vec![GraphicsInstall::Glyph { slot: 1, asset: 11, bank: wide }]);
        assert_eq!(hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen), Ok);
        banks.graphics.clear();
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        sprite.bank_id = 255;
        assert_eq!(
            hw.emit_sprite(sprite, prometeu_hal::sprite::CoordinateSpace::Screen),
            BankInvalid
        );
        assert_eq!(hw.close_game2d_packet().composer.sprites.len(), 0);
    }

    #[test]
    fn viewport_selection_uses_final_camera_and_preserves_fifo() {
        use prometeu_hal::ComposerOpStatus::{CandidateOverflow, Ok};
        use prometeu_hal::sprite::CoordinateSpace::{Screen, World};
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let mut sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: -1000,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        hw.begin_frame();
        for _ in 0..512 {
            assert_eq!(hw.emit_sprite(sprite, World), Ok);
        }
        sprite.x = 100;
        for _ in 0..512 {
            assert_eq!(hw.emit_sprite(sprite, World), Ok);
        }
        assert_eq!(hw.emit_sprite(sprite, Screen), CandidateOverflow);
        hw.set_camera(100, 0);
        let packet = hw.close_game2d_packet();
        assert_eq!(packet.composer.sprites.len(), 512);
        assert!(packet.composer.sprites.iter().all(|s| s.x == 0));
        let m = packet.composer.sprite_metrics;
        assert_eq!(
            (m.submitted, m.candidate_overflow, m.culled, m.visible, m.admitted),
            (1025, 1, 512, 512, 512)
        );
        hw.begin_frame();
        for i in 0..513 {
            sprite.x = i;
            assert_eq!(hw.emit_sprite(sprite, Screen), Ok);
        }
        let packet = hw.close_game2d_packet();
        assert_eq!(packet.composer.sprite_metrics.visible_overflow, 1);
        assert_eq!(packet.composer.sprites.last().unwrap().x, 511);
    }

    #[test]
    fn replacement_before_close_uses_new_glyph_bounds_and_pixels() {
        use prometeu_hal::sprite::CoordinateSpace::Screen;
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hw = Hardware::new_with_memory_banks(
            banks.clone(),
            Arc::new(crate::ControlledWallClock::default()),
        );
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: -9,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        hw.begin_frame();
        assert_eq!(hw.emit_sprite(sprite, Screen), prometeu_hal::ComposerOpStatus::Ok);
        let mut replacement = GlyphBank::new(TileSize::Size16, 16, 16);
        replacement.palette_mut(0).unwrap()[0] = Color::BLUE;
        banks.install_glyph_bank(0, Arc::new(replacement));
        let packet = hw.close_game2d_packet();
        assert_eq!(packet.composer.sprites.len(), 1);
        banks.clear_glyph_banks();
        let dimensions =
            packet.resources.as_ref().unwrap().with_glyph(0, |b| b.glyph_dimensions(0)).flatten();
        assert_eq!(dimensions, Some((16, 16)));
        hw.submit_render_submission(RenderSubmission::game2d(FrameId::ZERO, packet)).unwrap();
        assert_eq!(hw.gfx.front_buffer()[0], Color::BLUE.raw());
        let invalid = hw.close_game2d_packet();
        assert!(invalid.composer.sprites.is_empty());
        assert_eq!(invalid.composer.sprite_metrics.invalid, 1);
    }

    #[test]
    fn invalid_commands_and_frame_reset_are_counted_once() {
        use prometeu_hal::sprite::CoordinateSpace::Screen;
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let mut sprite = Sprite {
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
        hw.begin_frame();
        sprite.layer = 4;
        assert_eq!(hw.emit_sprite(sprite, Screen), prometeu_hal::ComposerOpStatus::LayerInvalid);
        sprite.layer = 0;
        sprite.glyph.glyph_id = u16::MAX;
        assert_eq!(hw.emit_sprite(sprite, Screen), prometeu_hal::ComposerOpStatus::BankInvalid);
        sprite.glyph.glyph_id = 0;
        hw.emit_sprite(sprite, Screen);
        let m = hw.close_game2d_packet().composer.sprite_metrics;
        assert_eq!((m.submitted, m.invalid, m.admitted), (3, 2, 1));
        hw.begin_frame();
        let m = hw.close_game2d_packet().composer.sprite_metrics;
        assert_eq!(m, Default::default());
    }

    #[test]
    fn final_camera_is_independent_of_submission_order_and_screen_stays_fixed() {
        use prometeu_hal::sprite::CoordinateSpace::{Screen, World};
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hw =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 10,
            y: 20,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        hw.begin_frame();
        hw.set_camera(-5, 6);
        hw.emit_sprite(sprite, World);
        hw.emit_sprite(sprite, Screen);
        let first = hw.close_game2d_packet();
        hw.begin_frame();
        hw.set_camera(0, 0);
        hw.emit_sprite(sprite, World);
        hw.emit_sprite(sprite, Screen);
        hw.set_camera(-5, 6);
        let second = hw.close_game2d_packet();
        assert_eq!(first.composer.sprites, second.composer.sprites);
        assert_eq!((second.composer.sprites[0].x, second.composer.sprites[0].y), (15, 14));
        assert_eq!((second.composer.sprites[1].x, second.composer.sprites[1].y), (10, 20));
    }

    #[test]
    fn viewport_edges_and_resource_versions_are_resolved_at_close() {
        use prometeu_hal::sprite::CoordinateSpace::World;
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hw = Hardware::new_with_memory_banks(
            banks.clone(),
            Arc::new(crate::ControlledWallClock::default()),
        );
        let mut sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: true,
            flip_y: true,
            priority: 0,
        };
        hw.begin_frame();
        for (x, y) in [
            (-8, 0),
            (-7, 0),
            (640, 0),
            (639, 0),
            (0, -8),
            (0, -7),
            (0, 360),
            (0, 359),
            (i32::MIN, i32::MAX),
            (-7, -7),
            (639, -7),
            (-7, 359),
            (639, 359),
            (-8, -8),
            (640, -8),
            (-8, 360),
            (640, 360),
        ] {
            sprite.x = x;
            sprite.y = y;
            hw.emit_sprite(sprite, World);
        }
        let packet = hw.close_game2d_packet();
        assert_eq!(packet.composer.sprites.len(), 8);
        assert_eq!(
            (packet.composer.sprite_metrics.culled, packet.composer.sprite_metrics.visible),
            (9, 8)
        );
        banks.clear_glyph_banks();
        assert!(
            packet
                .resources
                .as_ref()
                .unwrap()
                .with_glyph(0, |b| b.glyph_dimensions(0))
                .flatten()
                .is_some()
        );
        assert_eq!(hw.close_game2d_packet().composer.sprite_metrics.invalid, 17);
    }

    #[test]
    fn emit_sprite_rejects_palette_id_outside_loaded_glyph_bank() {
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::reset();
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank()));
        let mut hardware =
            Hardware::new_with_memory_banks(banks, Arc::new(crate::ControlledWallClock::default()));

        let status = Game2DFrameComposer::emit_sprite(
            &mut hardware,
            Sprite {
                glyph: Glyph { glyph_id: 0, palette_id: 1 },
                x: 0,
                y: 0,
                layer: 0,
                bank_id: 0,
                active: false,
                flip_x: false,
                flip_y: false,
                priority: 0,
            },
            prometeu_hal::sprite::CoordinateSpace::Screen,
        );

        assert_eq!(status, prometeu_hal::ComposerOpStatus::BankInvalid);
        #[cfg(feature = "raster-diagnostics")]
        {
            let c = crate::raster_diagnostics::snapshot();
            assert_eq!(
                (c.hardware_requested, c.hardware_accepted, c.hardware_bank_rejected),
                (1, 0, 1)
            );
        }
    }
}
