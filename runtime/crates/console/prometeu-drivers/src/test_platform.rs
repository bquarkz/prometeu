use crate::ControlledWallClock;
use crate::hardware::Hardware;
use crate::memory_banks::MemoryBanks;
use prometeu_hal::{
    AssetBridge, AudioBridge, Game2DFrameComposer, InputPlatform, RenderBackend,
    RenderSubmissionSink, RuntimePlatform, TelemetryPlatform, WallClock,
};
use std::sync::Arc;

pub struct TestPlatform {
    hardware: Hardware,
    controlled_wall_clock: Option<Arc<ControlledWallClock>>,
}

impl Default for TestPlatform {
    fn default() -> Self {
        Self::new()
    }
}

impl TestPlatform {
    pub fn new() -> Self {
        Self::new_with_memory_banks(Arc::new(MemoryBanks::new()))
    }

    pub fn new_with_memory_banks(memory_banks: Arc<MemoryBanks>) -> Self {
        let clock = Arc::new(ControlledWallClock::default());
        Self {
            hardware: Hardware::new_with_memory_banks(memory_banks, clock.clone()),
            controlled_wall_clock: Some(clock),
        }
    }

    pub fn new_with_wall_clock(clock: Arc<dyn WallClock>) -> Self {
        Self { hardware: Hardware::new(clock), controlled_wall_clock: None }
    }

    /// Native controls for the default clock. Injected providers are controlled by their owner.
    pub fn controlled_wall_clock(&self) -> Option<&ControlledWallClock> {
        self.controlled_wall_clock.as_deref()
    }

    pub fn local_hardware(&self) -> &Hardware {
        &self.hardware
    }

    pub fn local_hardware_mut(&mut self) -> &mut Hardware {
        &mut self.hardware
    }
}

impl RuntimePlatform for TestPlatform {
    fn wall_clock(&self) -> &dyn WallClock {
        self.hardware.wall_clock()
    }

    fn render_submission_sink(&mut self) -> &mut dyn RenderSubmissionSink {
        self.hardware.render_submission_sink()
    }

    fn render_backend(&mut self) -> &mut dyn RenderBackend {
        self.hardware.render_backend()
    }

    fn game2d_frame_composer(&mut self) -> &mut dyn Game2DFrameComposer {
        self.hardware.game2d_frame_composer()
    }

    fn audio(&self) -> &dyn AudioBridge {
        self.hardware.audio()
    }

    fn audio_mut(&mut self) -> &mut dyn AudioBridge {
        self.hardware.audio_mut()
    }

    fn input(&self) -> &dyn InputPlatform {
        self.hardware.input()
    }

    fn input_mut(&mut self) -> &mut dyn InputPlatform {
        self.hardware.input_mut()
    }

    fn assets(&self) -> &dyn AssetBridge {
        self.hardware.assets()
    }

    fn assets_mut(&mut self) -> &mut dyn AssetBridge {
        self.hardware.assets_mut()
    }

    fn telemetry(&self) -> &dyn TelemetryPlatform {
        self.hardware.telemetry()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::{FrameId, Game2DFramePacket, RenderSubmission};

    #[test]
    fn test_platform_initializes_required_facades() {
        let mut platform = TestPlatform::new();

        platform.game2d_frame_composer().begin_frame();
        platform
            .render_submission_sink()
            .submit_render_submission(RenderSubmission::game2d(
                FrameId::ZERO,
                Game2DFramePacket::default(),
            ))
            .expect("test platform render sink should accept local submission");
        assert!(platform.audio().ready());
        assert!(!platform.input().pad().any());
        assert!(platform.telemetry().telemetry_snapshot().is_none());
    }

    #[test]
    fn selected_clock_is_shared_with_hardware_and_can_be_injected() {
        let platform = TestPlatform::new();
        assert_eq!(platform.wall_clock().utc_unix_seconds(), 0);
        let clock = platform.controlled_wall_clock().expect("default controls");
        clock.set(42);
        assert_eq!(platform.local_hardware().wall_clock().utc_unix_seconds(), 42);
        clock.advance(3);
        assert_eq!(platform.wall_clock().utc_unix_seconds(), 45);

        let custom = Arc::new(ControlledWallClock::new(900));
        let platform = TestPlatform::new_with_wall_clock(custom.clone());
        assert!(platform.controlled_wall_clock().is_none());
        assert_eq!(platform.wall_clock().utc_unix_seconds(), 900);
        custom.set(7);
        assert_eq!(platform.local_hardware().wall_clock().utc_unix_seconds(), 7);
    }
}
