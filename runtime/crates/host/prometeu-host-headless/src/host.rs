use prometeu_hal::title_identity::AppId;
use std::fmt;
use std::sync::Arc;
use std::time::{Duration, Instant};

use prometeu_drivers::hardware::Hardware;
use prometeu_drivers::{ControlledWallClock, MemoryBanks};
use prometeu_firmware::firmware_state::{AppCrashesStep, ResetStep};
use prometeu_firmware::{BootTarget, Firmware, FirmwareState};
use prometeu_hal::{
    AssetBridge, AudioBridge, FrameId, Game2DFrameComposer, InputPlatform, InputSignals,
    OwnedRgba8888Frame, RenderBackend, RenderSubmission, RenderSubmissionSink, RenderSubmitError,
    RuntimePlatform, TelemetryPlatform, WallClock,
};
use prometeu_system::{CrashReport, LatestRenderFrameStore};
#[path = "memcard.rs"]
mod memcard;
pub use memcard::{
    MediaAccess, MediaAction, MemcardChoice, MemcardFailure, MemcardMount, MemcardState,
    PendingWrites, TeardownPolicy,
};

const BOOT_TICK_LIMIT: usize = 5000;
const HOST_FRAME_ADVANCE_TICK_LIMIT: usize = 100_000;
const BOOTSTRAP_IO_WAIT_QUANTUM: Duration = Duration::from_millis(5);
const BOOTSTRAP_IO_WAIT_LIMIT: Duration = Duration::from_secs(2);

/// One deadline for the entire advance, including repeated admission to the gate.
#[derive(Default)]
struct BootstrapIoWait {
    deadline: Option<Instant>,
}
impl BootstrapIoWait {
    fn next_wait(&mut self, now: Instant) -> Option<Duration> {
        let deadline = *self.deadline.get_or_insert(now + BOOTSTRAP_IO_WAIT_LIMIT);
        let remaining = deadline.saturating_duration_since(now);
        (!remaining.is_zero()).then_some(remaining.min(BOOTSTRAP_IO_WAIT_QUANTUM))
    }
}

/// One published logical frame plus the automation counter.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CapturedFrame {
    pub logical_frame_index: u64,
    pub frame: OwnedRgba8888Frame,
}

/// Debugger-shaped execution snapshot.
#[derive(Debug, Clone)]
pub struct HostState {
    pub pc: usize,
    pub stack_top: prometeu_hal::ValueSnapshot,
    pub frame_index: u64,
    pub tick_index: u64,
    pub app_id: AppId,
    pub status: HostExecutionStatus,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HostExecutionStatus {
    Running,
    Paused,
    Terminated,
    Faulted,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdvanceFrameOutcome {
    FrameCompleted { logical_frame_index: u64, frame_id: FrameId },
    Faulted(CrashReport),
    Terminated,
    ActionRequired,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdvanceFramesStop {
    Completed,
    Faulted(CrashReport),
    Terminated,
    ActionRequired,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdvanceFramesOutcome {
    pub requested: u64,
    pub completed: u64,
    pub stop: AdvanceFramesStop,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostError {
    Memcard(Box<MemcardFailure>),
    AlreadyBooted,
    BootFailed { reason: String, report: Option<Box<CrashReport>> },
    InvalidState { operation: &'static str, status: HostExecutionStatus },
    FrameAdvanceWatchdogExpired { host_tick_limit: usize },
    FrameNotPublished { previous: Option<FrameId> },
    NoFrameAvailable,
}

impl fmt::Display for HostError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Memcard(error) => write!(f, "{}: {}", error.operation, error.reason),
            Self::AlreadyBooted => write!(f, "boot requires reset before another attempt"),
            Self::BootFailed { reason, .. } => write!(f, "boot failed: {reason}"),
            Self::InvalidState { operation, status } => {
                write!(f, "{operation} is invalid while execution is {status:?}")
            }
            Self::FrameAdvanceWatchdogExpired { host_tick_limit } => {
                write!(
                    f,
                    "headless host frame-advance watchdog expired after {host_tick_limit} firmware ticks"
                )
            }
            Self::FrameNotPublished { .. } => {
                write!(f, "logical frame closed without its canonical published frame")
            }
            Self::NoFrameAvailable => write!(f, "no completed frame is available for capture"),
        }
    }
}

impl std::error::Error for HostError {}

/// In-process host. The desktop winit runner is a separate crate and is not linked here.
pub struct HeadlessHost {
    audio: Box<prometeu_drivers::engine::AudioMixer>,
    audio_packet: prometeu_drivers::engine::Packet,
    firmware: Firmware,
    platform: HeadlessPlatform,
    signals: InputSignals,
    boot_attempted: bool,
    last_completed_frame: Option<CompletedFrame>,
    controlled_wall_clock: Option<Arc<ControlledWallClock>>,
    media: memcard::MediaSelection,
}

#[derive(Debug, Clone, Copy)]
struct CompletedFrame {
    logical_frame_index: u64,
    frame_id: FrameId,
}

struct HeadlessPlatform {
    hardware: Hardware,
    store: LatestRenderFrameStore,
}

impl HeadlessHost {
    /// Install storage through the shared worker. Progress is driven by ordinary host ticks.
    pub fn install_memcard(
        &mut self,
        storage: Box<dyn prometeu_hal::memcard::MemcardStorage>,
    ) -> prometeu_system::memcard::image::Result<()> {
        self.firmware.os.memcard().mount_card(storage)
    }
    pub fn memcard_preparation(&mut self) -> prometeu_system::memcard::admission::PreparationState {
        self.firmware.os.memcard().admission.state
    }

    fn apply_audio_commands(&mut self) {
        let transport = self.platform.hardware.audio.transport();
        self.audio.retire_inactive(&mut self.audio_packet);
        if let Some(delivery) = transport.try_take() {
            self.audio.apply_delivery_into(delivery, &mut self.audio_packet);
        }
        self.audio_packet.recycle(&transport);
    }
    /// Render stereo 48 kHz independently of firmware/graphics progress.
    pub fn render_audio(&mut self, output: &mut [f32]) {
        self.apply_audio_commands();
        self.audio.mix(output);
        self.audio.retire_inactive(&mut self.audio_packet);
        self.audio_packet.recycle(&self.platform.hardware.audio.transport());
    }
    /// Counters for the most recently closed logical game frame.
    pub fn last_frame_cycles(&mut self) -> u64 {
        self.firmware.os.vm().telemetry_snapshot().cycles_used
    }

    /// Host-only telemetry snapshot from the most recently closed logical frame.
    pub fn last_frame_telemetry(&mut self) -> prometeu_hal::telemetry::TelemetryFrame {
        self.firmware.os.vm().telemetry_snapshot()
    }

    /// Inspect paused VM frames without advancing the game.
    pub fn active_inspection_frames(
        &mut self,
        start: usize,
        count: usize,
    ) -> Option<(usize, Vec<prometeu_vm::InspectionFrame>)> {
        self.firmware.os.vm().active_inspection_frames(start, count)
    }

    /// CAP violations in the most recently closed frame.
    pub fn last_frame_violations(&mut self) -> u32 {
        self.firmware.os.vm().telemetry_snapshot().violations
    }

    /// Scene-store counters from the most recently closed frame.
    pub fn last_scene_metrics(&mut self) -> (u32, u32, u32, usize) {
        let frame = self.firmware.os.vm().telemetry_snapshot();
        (
            frame.scene_structural_ops,
            frame.scene_query_visits,
            frame.scene_sprite_bank_changes,
            frame.scene_resident_capacity_bytes,
        )
    }

    /// Live native renderers at the most recently closed logical frame.
    pub fn last_scene_renderer_count(&mut self) -> u32 {
        self.firmware.os.vm().telemetry_snapshot().scene_live_renderers
    }

    /// Host-only resource diagnostic for a resident Game session.
    #[cfg(feature = "resource-diagnostics")]
    pub fn diagnostic_gc_collections(&mut self, app: AppId) -> Option<u64> {
        self.firmware
            .os
            .sessions()
            .resident_game_session_for_app(app)
            .map(|session| session.vm.resource_snapshot().gc.collections)
    }

    pub fn sprite_metrics(&self) -> prometeu_hal::render_submission::SpriteFrameMetrics {
        self.platform.hardware.sprite_metrics()
    }

    #[cfg(feature = "native-residency-observer")]
    pub fn diagnostic_sprite_commands(&self) -> Vec<prometeu_drivers::DiagnosticSpriteCommand> {
        self.platform.hardware.frame_composer.diagnostic_sprite_commands()
    }

    pub fn audio_diagnostics(&self) -> prometeu_drivers::engine::AudioDiagnostics {
        self.audio.diagnostics
    }

    pub fn new() -> Self {
        let clock = Arc::new(ControlledWallClock::default());
        Self::with_clock(clock.clone(), Some(clock), None)
    }

    /// Construct a headless host with an explicit optional certification profile.
    pub fn new_with_certification(config: prometeu_hal::telemetry::CertificationConfig) -> Self {
        let clock = Arc::new(ControlledWallClock::default());
        Self::with_clock(clock.clone(), Some(clock), Some(config))
    }

    /// Supply a host-owned civil clock. The caller retains control of this provider.
    pub fn new_with_wall_clock(clock: Arc<dyn WallClock>) -> Self {
        Self::with_clock(clock, None, None)
    }

    fn with_clock(
        clock: Arc<dyn WallClock>,
        controlled_wall_clock: Option<Arc<ControlledWallClock>>,
        cap_config: Option<prometeu_hal::telemetry::CertificationConfig>,
    ) -> Self {
        let memory_banks = Arc::new(MemoryBanks::new());
        let mut hardware = Hardware::new_with_memory_banks(Arc::clone(&memory_banks), clock);
        hardware.gfx.set_blend_row(prometeu_host_raster::blend_row);
        let store = LatestRenderFrameStore::default();
        Self {
            audio: Box::new(prometeu_drivers::engine::AudioMixer::new()),
            audio_packet: prometeu_drivers::engine::Packet::new(),
            firmware: Firmware::new(cap_config),
            platform: HeadlessPlatform { hardware, store },
            signals: InputSignals::default(),
            boot_attempted: false,
            last_completed_frame: None,
            controlled_wall_clock,
            media: Default::default(),
        }
    }

    /// Read the same clock supplied to the runtime platform.
    pub fn wall_clock(&self) -> &dyn WallClock {
        self.platform.wall_clock()
    }

    /// Native controls for the default clock; custom providers are controlled by their owner.
    pub fn controlled_wall_clock(&self) -> Option<&ControlledWallClock> {
        self.controlled_wall_clock.as_deref()
    }

    pub fn set_log_minimum_level(&mut self, level: prometeu_hal::log::LogLevel) {
        self.firmware.os.set_log_minimum_level(level);
    }

    /// Observe native log history without advancing, draining or changing lifecycle.
    pub fn log_snapshot(
        &self,
        after: Option<u64>,
        limit: usize,
    ) -> (Vec<prometeu_hal::log::LogEvent>, Option<u64>, Option<u64>) {
        self.firmware.os.log_snapshot(after, limit)
    }

    pub(crate) fn log_wire_page(
        &self,
        session: &str,
        after: Option<u64>,
        limit: usize,
        filter: Option<&prometeu_hal::log::LogFilter>,
    ) -> Option<serde_json::Value> {
        self.firmware.os.log_wire_page_filtered(session, after, limit, filter)
    }

    /// Load `path` and tick until the firmware is in `GameRunning`.
    ///
    /// The transition into `GameRunning` is the last tick. The first game
    /// logical frame stays available for [`Self::advance_frame`].
    pub fn boot(&mut self, path: impl Into<String>) -> Result<(), HostError> {
        self.boot_with_choice(path, None)
    }
    pub fn boot_with_memcard_choice(
        &mut self,
        path: impl Into<String>,
        choice: prometeu_system::memcard::admission::Choice,
    ) -> Result<(), HostError> {
        self.boot_with_choice(path, Some(choice))
    }
    fn boot_with_choice(
        &mut self,
        path: impl Into<String>,
        choice: Option<prometeu_system::memcard::admission::Choice>,
    ) -> Result<(), HostError> {
        if self.boot_attempted {
            return Err(HostError::AlreadyBooted);
        }
        self.boot_attempted = true;
        self.media.choice = choice;
        self.media.boot_phase = "loading";
        let path = path.into();
        self.firmware.boot_target = BootTarget::Cartridge { path, debug: false, debug_port: 7777 };

        let boot_deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        let mut choice_submitted = false;
        for _ in 0..BOOT_TICK_LIMIT {
            if matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
                self.media.boot_phase = "running";
                return Ok(());
            }
            if matches!(self.firmware.state, FirmwareState::AppCrashes(_)) {
                self.media.boot_phase = "failed";
                let report = self.get_fault();
                let reason = report
                    .as_ref()
                    .map(CrashReport::summary)
                    .unwrap_or_else(|| "cartridge crashed during boot".to_string());
                return Err(HostError::BootFailed { reason, report: report.map(Box::new) });
            }
            if matches!(self.firmware.state, FirmwareState::HubHome(_)) {
                self.media.boot_phase = "failed";
                return Err(HostError::BootFailed {
                    reason: "cartridge did not load".to_string(),
                    report: None,
                });
            }
            let progress = self.firmware.os.memcard().lane.progress_stamp();
            if let FirmwareState::LoadCartridge(step) = &self.firmware.state
                && step.cartridge.memcard_slots.is_none()
                && choice.is_some()
            {
                self.media.boot_phase = "failed";
                return Err(self.memcard_error("boot", "invalid_state"));
            }
            if choice_submitted
                && let prometeu_system::memcard::admission::PreparationState::Failed(error) =
                    self.firmware.os.memcard().admission.state
            {
                self.media.boot_phase = "failed";
                return Err(self.memcard_error("boot", memcard::error_name(error)));
            }
            let waiting = matches!(&self.firmware.state,FirmwareState::LoadCartridge(step) if step.needs_memcard_choice());
            if waiting {
                let Some(choice) = choice else {
                    self.media.boot_phase = "choice_required";
                    return Err(self.memcard_error("boot", "choice_required"));
                };
                if self.firmware.os.memcard().preparation_active() {
                    self.poll_memcard();
                    self.firmware
                        .os
                        .memcard()
                        .lane
                        .wait_for_progress(progress, std::time::Duration::from_millis(5));
                    continue;
                }
                let created_at = self.platform.wall_clock().utc_unix_seconds();
                let result = match &mut self.firmware.state {
                    FirmwareState::LoadCartridge(step) => {
                        step.choose_memcard(&mut self.firmware.os, choice, created_at)
                    }
                    _ => unreachable!(),
                };
                if let Err(error) = result {
                    self.media.boot_phase = "failed";
                    return Err(self.memcard_error("boot", memcard::error_name(error)));
                }
                choice_submitted = true;
                self.media.boot_phase = "preparing";
            }
            self.tick_once();
            self.signals = InputSignals::default();
            if matches!(self.firmware.state, FirmwareState::LoadCartridge(_)) {
                if std::time::Instant::now() >= boot_deadline {
                    break;
                }
                self.firmware
                    .os
                    .memcard()
                    .lane
                    .wait_for_progress(progress, std::time::Duration::from_millis(16));
            }
        }

        if matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
            Ok(())
        } else {
            self.media.boot_phase = "failed";
            Err(HostError::BootFailed {
                reason: "boot did not reach the game".to_string(),
                report: self.get_fault().map(Box::new),
            })
        }
    }

    pub fn reset(&mut self) -> Result<(), HostError> {
        self.reset_with_policy(TeardownPolicy::default()).map(|_| ())
    }
    fn reset_inner(&mut self) {
        self.signals = InputSignals::default();
        self.firmware.change_state(
            FirmwareState::Reset(ResetStep),
            &self.signals,
            &mut self.platform,
        );
        self.platform.store = LatestRenderFrameStore::default();
        self.boot_attempted = false;
        self.last_completed_frame = None;
    }

    pub fn pause(&mut self) -> Result<(), HostError> {
        self.require_active("pause")?;
        self.firmware.os.vm().set_paused(true);
        self.platform.hardware.audio.set_paused(true);
        Ok(())
    }

    pub fn resume(&mut self) -> Result<(), HostError> {
        self.require_active("resume")?;
        self.firmware.os.vm().set_paused(false);
        self.platform.hardware.audio.set_paused(false);
        Ok(())
    }

    /// Execute one VM instruction. This does not close a logical frame.
    pub fn step(&mut self) -> Result<Option<CrashReport>, HostError> {
        self.require_active("step")?;
        self.firmware.os.vm().set_paused(true);
        self.platform.hardware.audio.set_paused(true);
        let report = self.firmware.os.vm().debug_step_active_session(&mut self.platform);
        self.apply_audio_commands();
        Ok(report)
    }

    pub fn advance_frame(&mut self) -> Result<AdvanceFrameOutcome, HostError> {
        if let Some(report) = self.get_fault() {
            return Ok(AdvanceFrameOutcome::Faulted(report));
        }
        if !matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
            return Ok(if self.host_action_required() {
                AdvanceFrameOutcome::ActionRequired
            } else {
                AdvanceFrameOutcome::Terminated
            });
        }

        let start = self.firmware.os.vm().logical_frame_index();
        let previous_frame_id = self.platform.store.latest_frame().map(|frame| frame.frame_id);
        self.firmware.os.vm().set_paused(false);
        self.firmware.os.vm().request_debug_step();

        let mut io_wait = BootstrapIoWait::default();
        for _ in 0..HOST_FRAME_ADVANCE_TICK_LIMIT {
            // A controlled lifecycle slice can consume the runtime step marker
            // without closing a logical frame. This operation still owns the
            // request until its first frame or an explicit stop boundary.
            self.firmware.os.vm().set_paused(false);
            self.firmware.os.vm().request_debug_step();
            self.tick_once();
            if let Some(report) = self.get_fault() {
                self.finish_frame_advance();
                return Ok(AdvanceFrameOutcome::Faulted(report));
            }
            if !matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
                self.finish_frame_advance();
                return Ok(if self.host_action_required() {
                    AdvanceFrameOutcome::ActionRequired
                } else {
                    AdvanceFrameOutcome::Terminated
                });
            }

            let logical_frame_index = self.firmware.os.vm().logical_frame_index();
            if logical_frame_index > start {
                self.finish_frame_advance();
                let frame = self
                    .platform
                    .store
                    .latest_frame()
                    .ok_or(HostError::FrameNotPublished { previous: previous_frame_id })?;
                if Some(frame.frame_id) == previous_frame_id {
                    return Err(HostError::FrameNotPublished { previous: previous_frame_id });
                }
                self.last_completed_frame =
                    Some(CompletedFrame { logical_frame_index, frame_id: frame.frame_id });
                return Ok(AdvanceFrameOutcome::FrameCompleted {
                    logical_frame_index,
                    frame_id: frame.frame_id,
                });
            }

            loop {
                // Refresh before every observation/poll: another lane job may
                // have progressed without completing this publication.
                let progress = self.firmware.os.memcard().lane.progress_stamp();
                if !self.bootstrap_io_pending() {
                    break;
                }
                // Native polling and waiting do not execute machine ticks.
                self.poll_memcard();
                if self.host_action_required() {
                    self.finish_frame_advance();
                    return Ok(AdvanceFrameOutcome::ActionRequired);
                }
                if self.bootstrap_io_pending() {
                    self.wait_for_bootstrap_io(&mut io_wait, progress)?;
                }
            }
        }

        self.finish_frame_advance();
        Err(HostError::FrameAdvanceWatchdogExpired {
            host_tick_limit: HOST_FRAME_ADVANCE_TICK_LIMIT,
        })
    }

    fn bootstrap_io_pending(&mut self) -> bool {
        let FirmwareState::GameRunning(step) = &self.firmware.state else { return false };
        let task = step.task_id;
        let hook_complete = self
            .firmware
            .os
            .sessions()
            .vm_session_for_task(task)
            .is_some_and(|session| session.vm.memcard_boot_result() == Some(0));
        let service = self.firmware.os.memcard();
        hook_complete && service.session.boot_pending() && service.session.io_active()
    }

    fn wait_for_bootstrap_io(
        &mut self,
        wait: &mut BootstrapIoWait,
        progress: u64,
    ) -> Result<(), HostError> {
        let Some(timeout) = wait.next_wait(Instant::now()) else {
            self.finish_frame_advance();
            return Err(self.memcard_error("advance", "restart_required"));
        };
        self.firmware.os.memcard().lane.wait_for_progress(progress, timeout);
        Ok(())
    }

    pub fn advance_frames(&mut self, count: u64) -> Result<AdvanceFramesOutcome, HostError> {
        let mut completed = 0;
        for _ in 0..count {
            match self.advance_frame()? {
                AdvanceFrameOutcome::FrameCompleted { .. } => completed += 1,
                AdvanceFrameOutcome::Faulted(report) => {
                    return Ok(AdvanceFramesOutcome {
                        requested: count,
                        completed,
                        stop: AdvanceFramesStop::Faulted(report),
                    });
                }
                AdvanceFrameOutcome::Terminated => {
                    return Ok(AdvanceFramesOutcome {
                        requested: count,
                        completed,
                        stop: AdvanceFramesStop::Terminated,
                    });
                }
                AdvanceFrameOutcome::ActionRequired => {
                    return Ok(AdvanceFramesOutcome {
                        requested: count,
                        completed,
                        stop: AdvanceFramesStop::ActionRequired,
                    });
                }
            }
        }
        Ok(AdvanceFramesOutcome { requested: count, completed, stop: AdvanceFramesStop::Completed })
    }

    pub fn set_input(&mut self, signals: InputSignals) {
        self.signals = signals;
    }

    pub fn clear_input(&mut self) {
        self.signals = InputSignals::default();
    }

    pub fn set_right(&mut self, down: bool) {
        self.signals.right_signal = down;
    }

    pub fn capture_frame(&self) -> Result<CapturedFrame, HostError> {
        let completed = self.last_completed_frame.ok_or(HostError::NoFrameAvailable)?;
        let frame = self.platform.store.latest_frame().ok_or(HostError::NoFrameAvailable)?;
        if frame.frame_id != completed.frame_id {
            return Err(HostError::FrameNotPublished { previous: Some(completed.frame_id) });
        }
        Ok(CapturedFrame { logical_frame_index: completed.logical_frame_index, frame })
    }

    pub fn get_state(&mut self) -> HostState {
        let status = self.execution_status();
        HostState {
            pc: self.firmware.os.vm().active_pc().unwrap_or(0),
            stack_top: self.firmware.os.vm().active_operand_stack_top(10),
            frame_index: self.firmware.os.vm().logical_frame_index(),
            tick_index: self.firmware.os.vm().tick_index(),
            app_id: self.firmware.os.vm().current_app_id(),
            status,
        }
    }

    pub fn get_fault(&mut self) -> Option<CrashReport> {
        if let Some(report) = self.firmware.os.vm().last_crash_report() {
            return Some(report.clone());
        }
        match &self.firmware.state {
            FirmwareState::AppCrashes(AppCrashesStep { report }) => Some(report.clone()),
            _ => None,
        }
    }

    fn tick_once(&mut self) {
        self.firmware.tick(&self.signals, &mut self.platform);
        self.apply_audio_commands();
    }

    fn execution_status(&mut self) -> HostExecutionStatus {
        if self.fault_is_visible() {
            HostExecutionStatus::Faulted
        } else if self.host_action_required() {
            HostExecutionStatus::Paused
        } else if !matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
            HostExecutionStatus::Terminated
        } else if self.firmware.os.vm().paused() {
            HostExecutionStatus::Paused
        } else {
            HostExecutionStatus::Running
        }
    }

    fn fault_is_visible(&mut self) -> bool {
        self.firmware.os.vm().last_crash_report().is_some()
            || matches!(self.firmware.state, FirmwareState::AppCrashes(_))
    }

    fn require_active(&mut self, operation: &'static str) -> Result<(), HostError> {
        let status = self.execution_status();
        if matches!(status, HostExecutionStatus::Running | HostExecutionStatus::Paused)
            && !self.host_action_required()
        {
            Ok(())
        } else {
            Err(HostError::InvalidState { operation, status })
        }
    }

    fn finish_frame_advance(&mut self) {
        self.firmware.os.vm().set_paused(true);
        self.firmware.os.vm().clear_debug_step_request();
    }
}

impl Default for HeadlessHost {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(all(test, feature = "resource-diagnostics"))]
#[path = "resource_qualification_tests.rs"]
mod resource_qualification_tests;

impl RenderSubmissionSink for HeadlessPlatform {
    fn submit_render_submission(
        &mut self,
        submission: RenderSubmission,
    ) -> Result<(), RenderSubmitError> {
        let frame_id = submission.frame_id;
        let ownership = submission.ownership;
        self.hardware.submit_render_submission(submission)?;
        // Host dialogs use their own producer and may reuse FrameId::ZERO.
        // Capture/advance observe only canonical game publications.
        if ownership.app_mode != prometeu_hal::app_mode::AppMode::Game {
            return Ok(());
        }
        let (width, height) = self.hardware.gfx.size();
        let pixels = self.hardware.gfx.front_buffer().to_vec();
        let frame = OwnedRgba8888Frame::packed(frame_id, ownership, width, height, pixels)
            .map_err(|_| RenderSubmitError::SubmissionRejected)?;
        self.store.publish_frame(frame);
        Ok(())
    }
}

impl RuntimePlatform for HeadlessPlatform {
    fn wall_clock(&self) -> &dyn WallClock {
        self.hardware.wall_clock()
    }

    fn display_size(&self) -> (usize, usize) {
        (Hardware::W, Hardware::H)
    }

    fn render_submission_sink(&mut self) -> &mut dyn RenderSubmissionSink {
        self
    }

    fn render_backend(&mut self) -> &mut dyn RenderBackend {
        &mut self.hardware
    }

    fn game2d_frame_composer(&mut self) -> &mut dyn Game2DFrameComposer {
        &mut self.hardware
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
    #[test]
    #[ignore = "manual PBS cycle measurement; requires fixture paths"]
    fn wrk0032_pbs_cycles() {
        use prometeu_drivers::GlyphBankPoolInstaller;
        use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
        use std::sync::Arc;
        for path in std::env::var("WRK0032_CARTRIDGES").unwrap().split(':') {
            let mut host = super::HeadlessHost::new();
            host.boot(path).unwrap();
            host.platform
                .hardware
                .memory_banks
                .install_glyph_bank(0, Arc::new(GlyphBank::new(TileSize::Size8, 8, 8)));
            for _ in 0..3 {
                host.advance_frame().unwrap();
                println!(
                    "{path}: cycles={} metrics={:?}",
                    host.last_frame_cycles(),
                    host.sprite_metrics()
                );
            }
        }
    }

    use prometeu_bytecode::registry::FunctionDecl;
    use prometeu_test_support::program::{TestProgram, int64_signature};
    use std::fs;

    use prometeu_bytecode::assembler::assemble;
    use prometeu_bytecode::model::Export;

    use super::{AdvanceFrameOutcome, HeadlessHost};

    #[test]
    fn termination_during_frame_advance_clears_host_step_control() {
        let cartridge = non_closing_cartridge();
        let mut host = HeadlessHost::new();
        host.boot(cartridge.to_string_lossy()).expect("boot non-closing cartridge");
        host.firmware.request_home_from_host();

        assert_eq!(
            host.advance_frame().expect("lifecycle termination"),
            AdvanceFrameOutcome::Terminated
        );
        assert!(host.firmware.os.vm().paused());
        assert!(!host.firmware.os.vm().debug_step_requested());

        fs::remove_dir_all(cartridge).expect("remove test cartridge");
    }

    fn non_closing_cartridge() -> std::path::PathBuf {
        let directory = std::env::temp_dir().join(format!(
            "prometeu-headless-termination-cleanup-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .expect("system clock")
                .as_nanos()
        ));
        fs::create_dir_all(&directory).expect("create test cartridge");

        let code = assemble("JMP 0\n").expect("assemble non-closing program");
        let module = TestProgram {
            const_pool: vec![],
            functions: vec![FunctionDecl {
                lifecycle_role: Default::default(),
                code_offset: 0,
                code_len: code.len() as u32,
                local_slots: 0,
                max_stack_slots: 1,
                signature: int64_signature(0, 0),
                captures: vec![],
                name: None,
            }],
            code,
            debug_info: None,
            exports: vec![Export { symbol: "main".into(), func_idx: 0 }],
            syscalls: vec![],
        }
        .serialize();
        fs::write(directory.join("program.pbx"), module).expect("write test program");
        fs::write(
            directory.join("manifest.json"),
            "{\n  \"magic\": \"PMTU\",\n  \"cartridge_version\": 2,\n  \"app_id\": \"00000000-0000-4000-8000-00000000005b\", \"identity_sha256\": \"0000000000000000000000000000000000000000000000000000000000000000\",\n  \"title\": \"Termination Cleanup\",\n  \"app_version\": \"0.1.0\",\n  \"app_mode\": \"Game\",\n  \"capabilities\": []\n}\n",
        )
        .expect("write test manifest");

        directory
    }
}

#[cfg(test)]
mod log_workload_tests {
    use super::*;
    use prometeu_hal::log::{GUEST_PACKET_BYTES, LogLevel, LogSource, LogValue};
    use prometeu_test_support::log_workload::LogCartridge;

    #[test]
    fn qualification_cartridge_checks_admission_before_emitting_ten_typed_events_per_frame() {
        let cartridge = LogCartridge::new(false);
        assert!(LogCartridge::packet_bytes() <= GUEST_PACKET_BYTES);
        let mut host = HeadlessHost::new();
        host.boot(cartridge.path().to_str().unwrap()).unwrap();

        // The same loaded fixture must run normally while the host rejects
        // info-level logging at its enabled guard.
        host.set_log_minimum_level(LogLevel::Warn);
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
        let (_, _, guard_cursor) = host.log_snapshot(None, 64);
        let before = host.log_wire_page("qualification", None, 64, None).unwrap();
        assert_eq!(before["health"]["filtered"], 0);
        assert!(!before["events"].as_array().unwrap().iter().any(|e| e["source"] == "app"));

        host.set_log_minimum_level(LogLevel::Trace);
        for _ in 0..2 {
            assert!(matches!(
                host.advance_frame().unwrap(),
                AdvanceFrameOutcome::FrameCompleted { .. }
            ));
        }
        let (events, _, _) = host.log_snapshot(guard_cursor, 64);
        let frames: Vec<_> =
            events.iter().filter(|event| matches!(event.source, LogSource::App { .. })).collect();
        assert_eq!(frames.len(), 20);
        for (index, event) in frames.iter().enumerate() {
            assert_eq!(event.frame, (index / 10 + 1) as u64);
            assert_eq!(
                event.source,
                LogSource::App {
                    app_id: "00000000-0000-4000-8000-000000000029"
                        .parse::<prometeu_hal::title_identity::AppId>()
                        .unwrap()
                }
            );
            assert_eq!(event.level, LogLevel::Info);
            assert_eq!(event.body.name(), "qualification.sample");
            assert_eq!(event.body.message(), "Log: Studio \"café\"\nlog delivery (42)");
            assert_eq!(event.body.property("index"), Some(&LogValue::Int32(42)));
        }
        let page = host.log_wire_page("qualification", guard_cursor, 64, None).unwrap();
        assert_eq!(page["health"]["quota"], 0);
        assert_eq!(page["health"]["rejectedPayload"], 0);
    }

    #[test]
    fn fault_qualification_cartridge_admits_ten_events_before_the_trap() {
        let cartridge = LogCartridge::new(true);
        let mut host = HeadlessHost::new();
        host.boot(cartridge.path().to_str().unwrap()).unwrap();
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::Faulted(CrashReport::VmTrap { .. })
        ));
        let (events, _, _) = host.log_snapshot(None, 64);
        let guest_events: Vec<_> = events
            .iter()
            .filter(|event| {
                event.source
                    == (LogSource::App {
                        app_id: "00000000-0000-4000-8000-000000000029"
                            .parse::<prometeu_hal::title_identity::AppId>()
                            .unwrap(),
                    })
            })
            .collect();
        assert_eq!(guest_events.len(), 10);
        let crash = events.iter().find(|event| event.body.name() == "vm.fault").unwrap();
        assert!(guest_events.iter().all(|event| event.seq < crash.seq));
    }
}

#[cfg(test)]
mod offline_audio_tests {
    use super::*;
    use prometeu_drivers::{
        SoundBankPoolInstaller,
        bank_format::{DecodedAudioBank, decode_audio_bank},
    };
    #[test]
    fn cartridge_preloads_both_bank_types_and_guest_music_sfx_reach_shared_renderer() {
        use prometeu_bytecode::{assembler::assemble, model::SyscallDecl};
        use prometeu_hal::cartridge::{
            ASSETS_PA_MAGIC, ASSETS_PA_SCHEMA_VERSION, AssetsPackPrelude,
        };
        use prometeu_test_support::program::{TestProgram, int64_signature};
        let unique =
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
        let root = std::env::temp_dir()
            .join(format!("prometeu-audio-cartridge-{}-{unique}", std::process::id()));
        std::fs::create_dir_all(&root).unwrap();
        let code=assemble("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 1\nHOSTCALL 0\nPOP_N 1\nPUSH_I32 1\nPUSH_I32 0\nPUSH_I32 1\nHOSTCALL 0\nPOP_N 1\nPUSH_I32 0\nPUSH_I32 1\nPUSH_I32 0\nPUSH_I32 128\nPUSH_I32 128\nPUSH_I32 1\nPUSH_I32 1\nHOSTCALL 1\nPOP_N 1\nFRAME_SYNC\nRET").unwrap();
        let mut program = TestProgram::single(code, int64_signature(0, 0), 0, 7);
        program.syscalls = vec![
            SyscallDecl {
                module: "music".into(),
                name: "play".into(),
                version: 1,
                arg_slots: 3,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "audio".into(),
                name: "play".into(),
                version: 1,
                arg_slots: 7,
                ret_slots: 1,
            },
        ];
        std::fs::write(root.join("program.pbx"), program.serialize()).unwrap();
        std::fs::write(root.join("manifest.json"),r#"{"magic":"PMTU","cartridge_version": 2,"app_id": "00000000-0000-4000-8000-000000000057", "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000","title":"Audio pipeline","app_version":"1.0","app_mode":"Game","capabilities":["audio"]}"#).unwrap();
        let sound = include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../../test-fixtures/audio/mixed-sound.sbnk"
        ));
        let music = include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../../test-fixtures/audio/mixed-music.mbnk"
        ));
        let header=serde_json::to_vec(&serde_json::json!({"asset_table":[{"asset_id":1,"asset_name":"sfx","bank_type":"SOUNDS","offset":0,"size":sound.len(),"decoded_size":6139,"codec":"NONE","metadata":{"version":1}},{"asset_id":2,"asset_name":"music","bank_type":"MUSIC","offset":sound.len(),"size":music.len(),"decoded_size":6395,"codec":"NONE","metadata":{"version":1}}],"preload":[{"asset_id":1,"slot":0},{"asset_id":2,"slot":0}]})).unwrap();
        let mut pack = AssetsPackPrelude {
            magic: ASSETS_PA_MAGIC,
            schema_version: ASSETS_PA_SCHEMA_VERSION,
            header_len: header.len() as u32,
            payload_offset: (32 + header.len()) as u64,
            flags: 0,
            reserved: 0,
            header_checksum: 0,
        }
        .to_bytes()
        .to_vec();
        pack.extend(header);
        pack.extend(sound);
        pack.extend(music);
        std::fs::write(root.join("assets.pa"), pack).unwrap();
        let mut host = HeadlessHost::new();
        host.boot(root.to_string_lossy()).unwrap();
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
        host.resume().unwrap();
        let before = host.firmware.os.vm().logical_frame_index();
        let mut output = vec![0.0; 9600];
        host.render_audio(&mut output);
        assert!(output.iter().any(|v| *v != 0.0));
        assert_eq!(host.audio_diagnostics().maximum_voices, 5);
        assert_eq!(host.firmware.os.vm().logical_frame_index(), before);
        let audio_before = host.audio_diagnostics().frames;
        host.pause().unwrap();
        let mut paused = [1.0; 200];
        host.render_audio(&mut paused);
        assert_eq!(paused, [0.0; 200]);
        assert_eq!(host.audio_diagnostics().frames, audio_before);
        host.resume().unwrap();
        host.render_audio(&mut paused);
        assert_eq!(host.audio_diagnostics().frames, audio_before + 100);
        drop(host);
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn explicit_audio_render_advances_shared_sequence_without_any_game_frame() {
        let mut host = HeadlessHost::new();
        let bytes = include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../../test-fixtures/audio/mixed-music.mbnk"
        ));
        let DecodedAudioBank::Music(bank) = decode_audio_bank(bytes, true).unwrap() else {
            panic!()
        };
        host.platform.hardware.memory_banks.install_music_bank(0, Arc::new(bank));
        host.platform.hardware.audio.music_play(0, 0, true);
        host.platform.hardware.audio.finish_frame();
        let before = host.firmware.os.vm().logical_frame_index();
        let mut pcm = vec![0.0; 4800];
        host.render_audio(&mut pcm);
        assert_eq!(host.audio_diagnostics().frames, 2400);
        assert!(pcm.iter().any(|v| *v != 0.0));
        assert_eq!(host.firmware.os.vm().logical_frame_index(), before);
    }
}
