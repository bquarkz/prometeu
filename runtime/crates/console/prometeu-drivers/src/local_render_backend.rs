use crate::asset::GlyphAssetSlotIndex;
use crate::frame_composer::FrameComposer;
use crate::gfx::Gfx;
use crate::memory_banks::{GlyphBankPoolAccess, MemoryBanks, TilemapBankPoolAccess};
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::{
    OwnedRgba8888Frame, RenderSubmission, RenderSubmissionPacket, RenderWorkerBackend,
    RenderWorkerError,
};
use std::sync::{Arc, Mutex};

pub struct LocalFramebufferRenderBackend {
    graphics_domain: Option<u64>,
    gfx: Mutex<Gfx>,
    frame_composer: Mutex<FrameComposer>,
}

impl LocalFramebufferRenderBackend {
    pub fn new(width: usize, height: usize, glyph_banks: Arc<dyn GlyphBankPoolAccess>) -> Self {
        Self::new_with_parts(
            width,
            height,
            glyph_banks,
            Arc::new(MemoryBanks::new()),
            GlyphAssetSlotIndex::new(),
        )
    }

    pub fn new_with_memory_banks(
        width: usize,
        height: usize,
        memory_banks: Arc<MemoryBanks>,
        glyph_slot_index: GlyphAssetSlotIndex,
    ) -> Self {
        let memory_banks_domain = memory_banks.graphics.domain();
        let mut backend = Self::new_with_parts(
            width,
            height,
            Arc::clone(&memory_banks) as Arc<dyn GlyphBankPoolAccess>,
            memory_banks,
            glyph_slot_index,
        );
        backend.graphics_domain = Some(memory_banks_domain);
        backend
    }

    fn new_with_parts(
        width: usize,
        height: usize,
        glyph_banks: Arc<dyn GlyphBankPoolAccess>,
        tilemap_banks: Arc<dyn TilemapBankPoolAccess>,
        glyph_slot_index: GlyphAssetSlotIndex,
    ) -> Self {
        Self {
            graphics_domain: None,
            gfx: Mutex::new(Gfx::new(width, height, glyph_banks)),
            frame_composer: Mutex::new(FrameComposer::new(
                width,
                height,
                tilemap_banks,
                glyph_slot_index,
            )),
        }
    }

    /// Install the host row blender before rendering.
    pub fn set_blend_row(&self, blend: fn(&mut [u32], &[u32])) {
        self.gfx.lock().unwrap().set_blend_row(blend);
    }

    /// Select independent factors for a controlled replay before rendering.
    #[cfg(feature = "raster-measure")]
    pub fn set_tile_raster(&self, raster: crate::TileRaster) {
        self.gfx.lock().unwrap().set_tile_raster(raster);
    }

    pub fn render_submission(
        &self,
        submission: &RenderSubmission,
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        self.render_submission_inner(submission, |_| {}, |_| {})
    }

    /// Observe the composition boundary (true=start, false=framebuffer ready).
    /// Publication and owned-frame copying occur after the second callback.
    #[cfg(feature = "composition-observer")]
    pub fn render_submission_observed(
        &self,
        submission: &RenderSubmission,
        observe: impl FnMut(bool),
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        self.render_submission_inner(submission, observe, |_| {})
    }

    /// Observe the actual owned front-buffer allocation and copy, independently of composition.
    #[cfg(feature = "composition-observer")]
    pub fn render_submission_copy_observed(
        &self,
        submission: &RenderSubmission,
        observe_copy: impl FnMut(bool),
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        self.render_submission_inner(submission, |_| {}, observe_copy)
    }

    fn render_submission_inner(
        &self,
        submission: &RenderSubmission,
        mut observe: impl FnMut(bool),
        mut observe_copy: impl FnMut(bool),
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        observe(true);
        let mut gfx = self.gfx.lock().map_err(|_| RenderWorkerError::InternalFailure)?;
        match &submission.packet {
            RenderSubmissionPacket::Game2D(packet) if submission.app_mode == AppMode::Game => {
                if packet.resources.as_ref().is_some_and(|r| {
                    !r.is_valid_for(submission.ownership)
                        || self.graphics_domain.is_some_and(|domain| !r.belongs_to(domain))
                }) {
                    return Err(RenderWorkerError::RenderFailed);
                }
                gfx.with_frame_resources(packet.resources.as_ref(), |gfx| {
                    if packet.composer.bound_tilemap_bank.is_none() {
                        gfx.render_game2d_frame_packet(packet);
                    } else {
                        let mut frame_composer = self
                            .frame_composer
                            .lock()
                            .map_err(|_| RenderWorkerError::InternalFailure)?;
                        gfx.set_frame_background(packet.composer.hud.background);
                        frame_composer.render_game2d_frame_packet(packet, gfx);
                        gfx.apply_hud_commands(&packet.composer.hud);
                        gfx.apply_gfx2d_commands(&packet.gfx2d);
                    }
                    Ok::<(), RenderWorkerError>(())
                })?;
            }
            RenderSubmissionPacket::ShellUi(packet) if submission.app_mode == AppMode::Shell => {
                gfx.render_shell_ui_frame_packet(packet);
            }
            _ => return Err(RenderWorkerError::RenderFailed),
        }

        if let RenderSubmissionPacket::Game2D(packet) = &submission.packet
            && packet.resources.as_ref().is_some_and(|r| !r.is_valid_for(submission.ownership))
        {
            return Err(RenderWorkerError::RenderFailed);
        }
        observe(false);
        gfx.present();
        let (width, height) = gfx.size();
        observe_copy(true);
        let pixels = gfx.front_buffer().to_vec();
        observe_copy(false);
        let mut frame = OwnedRgba8888Frame::packed(
            submission.frame_id,
            submission.ownership,
            width,
            height,
            pixels,
        )
        .map_err(|_| RenderWorkerError::InternalFailure)?;
        if let RenderSubmissionPacket::Game2D(packet) = &submission.packet {
            frame.sprite_metrics = Some(packet.composer.sprite_metrics);
        }
        Ok(frame)
    }
}

impl RenderWorkerBackend for LocalFramebufferRenderBackend {
    fn render(
        &self,
        submission: &RenderSubmission,
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        self.render_submission(submission)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory_banks::MemoryBanks;
    use prometeu_hal::app_mode::AppMode;
    use prometeu_hal::color::Color;
    use prometeu_hal::primitives::Rect;
    use prometeu_hal::{
        FrameId, Game2DFramePacket, Gfx2dCommand, GfxUiCommand, RenderOwnership, ShellUiFramePacket,
    };

    fn backend() -> LocalFramebufferRenderBackend {
        let banks = Arc::new(MemoryBanks::new());
        LocalFramebufferRenderBackend::new(4, 4, banks)
    }

    #[test]
    fn rendered_frame_retains_submission_sprite_metrics() {
        let backend = backend();
        let mut packet = Game2DFramePacket::default();
        packet.composer.sprite_metrics.submitted = 7;
        packet.composer.sprite_metrics.visible_overflow = 2;
        let submission = RenderSubmission::game2d(FrameId::new(4), packet);
        let frame = backend.render_submission(&submission).unwrap();
        assert_eq!(frame.sprite_metrics.unwrap().submitted, 7);
        assert_eq!(frame.sprite_metrics.unwrap().visible_overflow, 2);
    }

    #[cfg(feature = "composition-observer")]
    #[test]
    fn copy_observer_brackets_success_and_skips_failed_submission() {
        let backend = backend();
        let packet = Game2DFramePacket {
            gfx2d: vec![Gfx2dCommand::Clear { color: Color::BLUE }],
            ..Default::default()
        };
        let submission = RenderSubmission::game2d(FrameId::ZERO, packet);
        let mut events = Vec::new();
        let observed =
            backend.render_submission_copy_observed(&submission, |b| events.push(b)).unwrap();
        let reference = backend.render_submission(&submission).unwrap();
        assert_eq!(events, vec![true, false]);
        assert_eq!(observed.pixels, reference.pixels);
        let mut bad = submission;
        bad.app_mode = AppMode::Shell;
        events.clear();
        assert!(backend.render_submission_copy_observed(&bad, |b| events.push(b)).is_err());
        assert!(events.is_empty());
    }

    #[test]
    fn local_backend_renders_game2d_submission_to_owned_frame() {
        let backend = backend();
        let packet = Game2DFramePacket {
            gfx2d: vec![Gfx2dCommand::FillRect {
                rect: Rect { x: 1, y: 1, w: 2, h: 2 },
                color: Color::RED,
            }],
            ..Default::default()
        };
        let ownership = RenderOwnership::new(
            3,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let submission =
            RenderSubmission::game2d(FrameId::new(5), packet).with_ownership(ownership);

        let frame = backend.render(&submission).expect("game frame should render");

        assert_eq!(frame.frame_id, FrameId::new(5));
        assert_eq!(frame.ownership, ownership);
        assert_eq!(frame.width, 4);
        assert_eq!(frame.height, 4);
        assert_eq!(frame.pixels[1 + 4], Color::RED.raw());
        assert_eq!(frame.pixels[2 + 2 * 4], Color::RED.raw());
    }

    #[test]
    fn local_backend_renders_shell_ui_submission_to_owned_frame() {
        let backend = backend();
        let packet = ShellUiFramePacket::new(vec![GfxUiCommand::FillRect {
            rect: Rect { x: 0, y: 0, w: 1, h: 1 },
            color: Color::GREEN,
        }]);
        let ownership = RenderOwnership::new(
            4,
            AppMode::Shell,
            "00000000-0000-4000-8000-00000000000a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let submission =
            RenderSubmission::shell_ui(FrameId::new(6), packet).with_ownership(ownership);

        let frame = backend.render(&submission).expect("shell frame should render");

        assert_eq!(frame.frame_id, FrameId::new(6));
        assert_eq!(frame.ownership, ownership);
        assert_eq!(frame.pixels[0], Color::GREEN.raw());
    }
}
