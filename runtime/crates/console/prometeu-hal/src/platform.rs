use crate::asset_bridge::AssetBridge;
use crate::audio_bridge::AudioBridge;
use crate::composer_status::ComposerOpStatus;
use crate::pad_bridge::PadBridge;
use crate::render_submission::{Game2DFramePacket, RenderSubmission};
use crate::sprite::{CoordinateSpace, Sprite};
use crate::telemetry::TelemetryFrame;
use crate::touch_bridge::TouchBridge;
use crate::wall_clock::WallClock;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RenderSubmitError {
    BackendUnavailable,
    SubmissionRejected,
}

pub trait RenderSubmissionSink {
    fn submit_render_submission(
        &mut self,
        submission: RenderSubmission,
    ) -> Result<(), RenderSubmitError>;
}

pub trait RenderBackend {
    fn render_frame(&mut self);
}

pub trait Game2DFrameComposer {
    fn begin_frame(&mut self);
    /// Reserves an unoccupied layer for an installed tilemap, initially hidden.
    fn reserve_tilemap(
        &mut self,
        _layer: usize,
        _slot: usize,
        _x: i32,
        _y: i32,
    ) -> Result<u64, ComposerOpStatus> {
        Err(ComposerOpStatus::TilemapBankUnavailable)
    }
    fn set_tilemap_enabled(&mut self, _binding: u64, _enabled: bool) -> ComposerOpStatus {
        ComposerOpStatus::TilemapBindingInvalid
    }
    fn release_tilemap(&mut self, _binding: u64) -> ComposerOpStatus {
        ComposerOpStatus::TilemapBindingInvalid
    }
    fn clear_tilemap_bindings(&mut self) {}
    fn set_camera(&mut self, x: i32, y: i32) -> ComposerOpStatus;
    fn emit_sprite(&mut self, sprite: Sprite, space: CoordinateSpace) -> ComposerOpStatus;
    fn record_invalid_sprite(&mut self) {}
    /// Emits a screen-space HUD glyph; any error rejects the whole HUD batch.
    fn emit_hud_glyph(
        &mut self,
        bank: i64,
        glyph: i64,
        palette: i64,
        x: i64,
        y: i64,
    ) -> ComposerOpStatus;
    fn set_background(&mut self, color: crate::color::Color);
    fn close_game2d_packet(&self) -> Game2DFramePacket;
    fn close_game2d_packet_with_commands(
        &self,
        commands: Vec<crate::Gfx2dCommand>,
    ) -> Game2DFramePacket {
        let mut packet = self.close_game2d_packet();
        packet.gfx2d = commands;
        packet
    }
}

pub trait AudioPlatform: AudioBridge {}
impl<T: AudioBridge + ?Sized> AudioPlatform for T {}

pub trait InputPlatform {
    fn pad(&self) -> &dyn PadBridge;
    fn pad_mut(&mut self) -> &mut dyn PadBridge;
    fn touch(&self) -> &dyn TouchBridge;
    fn touch_mut(&mut self) -> &mut dyn TouchBridge;
}

pub trait AssetStoragePlatform: AssetBridge {}
impl<T: AssetBridge + ?Sized> AssetStoragePlatform for T {}

pub trait ClockPacingPlatform {}

pub trait TelemetryPlatform {
    fn telemetry_snapshot(&self) -> Option<TelemetryFrame> {
        None
    }
}

#[derive(Debug, Default)]
pub struct NoopTelemetryPlatform;

impl TelemetryPlatform for NoopTelemetryPlatform {}

pub trait RuntimePlatform {
    fn wall_clock(&self) -> &dyn WallClock;

    fn display_size(&self) -> (usize, usize) {
        (crate::graphics_contract::WIDTH, crate::graphics_contract::HEIGHT)
    }

    fn render_submission_sink(&mut self) -> &mut dyn RenderSubmissionSink;
    fn render_backend(&mut self) -> &mut dyn RenderBackend;
    fn game2d_frame_composer(&mut self) -> &mut dyn Game2DFrameComposer;
    fn audio(&self) -> &dyn AudioBridge;
    fn audio_mut(&mut self) -> &mut dyn AudioBridge;
    fn input(&self) -> &dyn InputPlatform;
    fn input_mut(&mut self) -> &mut dyn InputPlatform;
    fn assets(&self) -> &dyn AssetBridge;
    fn assets_mut(&mut self) -> &mut dyn AssetBridge;
    fn telemetry(&self) -> &dyn TelemetryPlatform;
}

pub trait TestPlatform: RuntimePlatform {}
impl<T: RuntimePlatform + ?Sized> TestPlatform for T {}

#[cfg(test)]
mod tests {
    use super::*;

    fn assert_render_sink_object(_: &mut dyn RenderSubmissionSink) {}
    fn assert_backend_object(_: &mut dyn RenderBackend) {}
    fn assert_composer_object(_: &mut dyn Game2DFrameComposer) {}

    struct CompileOnly;

    impl RenderSubmissionSink for CompileOnly {
        fn submit_render_submission(
            &mut self,
            _submission: RenderSubmission,
        ) -> Result<(), RenderSubmitError> {
            Ok(())
        }
    }

    impl RenderBackend for CompileOnly {
        fn render_frame(&mut self) {}
    }

    impl Game2DFrameComposer for CompileOnly {
        fn set_background(&mut self, _: crate::color::Color) {}
        fn emit_hud_glyph(&mut self, _: i64, _: i64, _: i64, _: i64, _: i64) -> ComposerOpStatus {
            ComposerOpStatus::BankInvalid
        }
        fn begin_frame(&mut self) {}

        fn set_camera(&mut self, _x: i32, _y: i32) -> ComposerOpStatus {
            ComposerOpStatus::Ok
        }

        fn emit_sprite(&mut self, _sprite: Sprite, _space: CoordinateSpace) -> ComposerOpStatus {
            ComposerOpStatus::Ok
        }

        fn close_game2d_packet(&self) -> Game2DFramePacket {
            Game2DFramePacket::default()
        }
    }

    #[test]
    fn core_platform_facades_are_object_safe() {
        let mut compile_only = CompileOnly;

        assert_render_sink_object(&mut compile_only);
        assert_backend_object(&mut compile_only);
        assert_composer_object(&mut compile_only);
    }

    #[test]
    fn render_submit_error_is_typed_and_debuggable() {
        assert_eq!(format!("{:?}", RenderSubmitError::BackendUnavailable), "BackendUnavailable");
    }
}
