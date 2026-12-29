use prometeu_hal::title_identity::AppId;
#[cfg(test)]
mod async_render_contract_tests;
mod camera_queue;
mod dispatch;
mod frame_scheduler;
mod lifecycle;
mod log_encode;
pub mod render_manager;
mod render_worker;
// Phase 1 is internal infrastructure; no guest or rendering path uses it yet.
pub mod render_worker_handoff;
#[cfg(test)]
pub(crate) mod render_worker_test_harness;
#[allow(dead_code)]
mod scene_arena;
#[cfg(test)]
mod tests;
mod tick;

use crate::CrashReport;
use crate::os::GameLifecycleEvent;
pub use camera_queue::CameraSnapshotEntry;
pub use frame_scheduler::FrameScheduler;
use prometeu_bytecode::string_materialization_count;
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::log::LogService;
use prometeu_hal::telemetry::{AtomicTelemetry, CertificationConfig, Certifier};
use prometeu_hal::{Gfx2dCommand, GfxUiCommand};
use prometeu_vm::VirtualMachine;
pub use render_manager::{RenderManager, RenderRuntimeCapabilities};
pub use render_worker::{
    LatestRenderFrameStore, RenderWorkerConfig, RenderWorkerController, RenderWorkerOwnership,
};
pub use render_worker_handoff::{RenderWorkerHandoff, RenderWorkerHandoffWait};
use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::AtomicU32;
use std::time::Instant;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PlayStopState {
    #[default]
    Unregistered,
    Registered,
    Requested,
    Completed,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DebugPauseReason {
    Breakpoint,
    FrameComplete,
    InstructionComplete,
}

pub struct VirtualMachineRuntime {
    scene_arena: scene_arena::SceneArenaStore,
    camera_queue: camera_queue::CameraQueue,
    pub(crate) play_stop: PlayStopState,
    pub tick_index: u64,
    pub logical_frame_index: u64,
    pub logical_frame_active: bool,
    pub logical_frame_remaining_cycles: u64,
    pub last_frame_cpu_time_us: u64,
    pub current_app_id: AppId,
    pub current_cartridge_title: String,
    pub current_cartridge_app_version: String,
    pub current_cartridge_app_mode: AppMode,
    pub frame_scheduler: FrameScheduler,
    pub render_capabilities: RenderRuntimeCapabilities,
    pub render_manager: RenderManager,
    pub render_worker_handoff: Arc<RenderWorkerHandoff>,
    pub render_worker_ownership: RenderWorkerOwnership,
    pub render_worker_controller: Option<RenderWorkerController>,
    pub gfx2d_commands: Vec<Gfx2dCommand>,
    pub gfxui_commands: Vec<GfxUiCommand>,
    pub logs_written_this_frame: HashMap<AppId, u32>,
    pub game_lifecycle_events_delivered: Vec<GameLifecycleEvent>,
    pub atomic_telemetry: Arc<AtomicTelemetry>,
    pub last_crash_report: Option<CrashReport>,
    /// Digest of the exact bounded PBX input supplied to initialization.
    pub loaded_program_sha256: Option<[u8; 32]>,
    pub certifier: Certifier,
    pub paused: bool,
    pub debug_step_request: bool,
    pub debug_instruction_request: bool,
    pub debug_pause_reason: Option<DebugPauseReason>,
    pub inspection_active: bool,
    pub(crate) frame_start_heap_allocations: u64,
    pub(crate) frame_start_string_materializations: u64,
    pub(crate) needs_prepare_entry_call: bool,
}

impl VirtualMachineRuntime {
    pub const CYCLES_PER_LOGICAL_FRAME: u64 = 1_500_000;
    pub const SLICE_PER_TICK: u64 = 250_000;
    pub const MAX_LOG_LEN: usize = 256;
    pub const MAX_LOGS_PER_FRAME: u32 = 10;

    pub fn camera_snapshot(&self) -> (u64, Vec<CameraSnapshotEntry>) {
        (self.camera_queue.revision(), self.camera_queue.snapshot())
    }

    pub fn camera_revision(&self) -> u64 {
        self.camera_queue.revision()
    }

    pub fn new(cap_config: Option<CertificationConfig>) -> Self {
        Self::new_with_log_counter(cap_config, Arc::new(AtomicU32::new(0)))
    }
}
