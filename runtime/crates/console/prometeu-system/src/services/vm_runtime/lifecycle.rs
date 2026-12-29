use super::*;
use crate::CrashReport;
use crate::fs::{FsBackend, FsState, VirtualFS};
use prometeu_hal::cartridge::Cartridge;
use prometeu_hal::log::{LogBody, LogLevel, LogSource, LogValue};
use prometeu_hal::{FrameId, RenderWorkerBackend, RenderWorkerError, RenderWorkerFrameSink};
use std::collections::HashMap;

impl VirtualMachineRuntime {
    pub fn new_with_log_counter(
        cap_config: Option<CertificationConfig>,
        logs_count: Arc<AtomicU32>,
    ) -> Self {
        let atomic_telemetry = Arc::new(AtomicTelemetry::new(logs_count));
        Self {
            scene_arena: scene_arena::SceneArenaStore::default(),
            camera_queue: camera_queue::CameraQueue::new(&Default::default()),
            play_stop: PlayStopState::default(),
            tick_index: 0,
            logical_frame_index: 0,
            logical_frame_active: false,
            logical_frame_remaining_cycles: 0,
            last_frame_cpu_time_us: 0,
            current_app_id: prometeu_hal::title_identity::AppId::SYSTEM,
            current_cartridge_title: String::new(),
            current_cartridge_app_version: String::new(),
            current_cartridge_app_mode: AppMode::Game,
            frame_scheduler: FrameScheduler::default(),
            render_capabilities: RenderRuntimeCapabilities::default(),
            render_manager: RenderManager::new(AppMode::Game),
            render_worker_handoff: Arc::new(RenderWorkerHandoff::default()),
            render_worker_ownership: RenderWorkerOwnership::default(),
            render_worker_controller: None,
            gfx2d_commands: Vec::new(),
            gfxui_commands: Vec::new(),
            logs_written_this_frame: HashMap::new(),
            game_lifecycle_events_delivered: Vec::new(),
            atomic_telemetry,
            last_crash_report: None,
            loaded_program_sha256: None,
            certifier: Certifier::new(cap_config.unwrap_or_default()),
            paused: false,
            debug_step_request: false,
            debug_instruction_request: false,
            debug_pause_reason: None,
            inspection_active: false,
            frame_start_heap_allocations: 0,
            frame_start_string_materializations: 0,
            needs_prepare_entry_call: false,
        }
    }

    pub fn emit_log(
        &self,
        log_service: &mut LogService,
        level: LogLevel,
        source: LogSource,
        body: Option<LogBody>,
    ) -> bool {
        log_service.emit(log_service.elapsed_ms(), self.logical_frame_index, level, source, body)
    }

    pub fn mount_fs(
        &mut self,
        log_service: &mut LogService,
        fs: &mut VirtualFS,
        fs_state: &mut FsState,
        backend: Box<dyn FsBackend>,
    ) {
        self.emit_log(
            log_service,
            LogLevel::Info,
            LogSource::Fs,
            LogBody::native("fs.mount.start", "fs", "Attempting to mount filesystem", [], 0),
        );
        match fs.mount(backend) {
            Ok(_) => {
                *fs_state = FsState::Mounted;
                self.emit_log(
                    log_service,
                    LogLevel::Info,
                    LogSource::Fs,
                    LogBody::native(
                        "fs.mount.success",
                        "fs",
                        "Filesystem mounted successfully",
                        [],
                        0,
                    ),
                );
            }
            Err(e) => {
                self.emit_log(
                    log_service,
                    LogLevel::Error,
                    LogSource::Fs,
                    LogBody::native(
                        "fs.mount.failed",
                        "fs",
                        "Failed to mount filesystem: {error}",
                        [("error", LogValue::String(format!("{e:?}")))],
                        0,
                    ),
                );
                *fs_state = FsState::Error(e);
            }
        }
    }

    pub fn unmount_fs(&mut self, fs: &mut VirtualFS, fs_state: &mut FsState) {
        fs.unmount();
        *fs_state = FsState::Unmounted;
    }

    pub(crate) fn update_fs(
        &mut self,
        log_service: &mut LogService,
        fs: &mut VirtualFS,
        fs_state: &mut FsState,
    ) {
        if *fs_state == FsState::Mounted && !fs.is_healthy() {
            self.emit_log(
                log_service,
                LogLevel::Error,
                LogSource::Fs,
                LogBody::native(
                    "fs.unhealthy",
                    "fs",
                    "Filesystem became unhealthy, unmounting",
                    [],
                    0,
                ),
            );
            self.unmount_fs(fs, fs_state);
        }
    }

    pub fn request_play_stop(&mut self) -> PlayStopState {
        if self.play_stop == PlayStopState::Registered {
            self.play_stop = PlayStopState::Requested;
        }
        self.play_stop_state()
    }

    pub fn play_stop_state(&self) -> PlayStopState {
        // Keep driving the cleanup frame until guest entry returns. A syscall may
        // report completion before the current execution slice has ended.
        if self.logical_frame_active
            && matches!(self.play_stop, PlayStopState::Completed | PlayStopState::Failed)
        {
            return PlayStopState::Requested;
        }
        self.play_stop
    }

    pub(crate) fn clear_cartridge_state(&mut self) {
        self.scene_arena.clear();
        self.camera_queue = camera_queue::CameraQueue::new(&Default::default());
        self.play_stop = PlayStopState::default();
        self.logical_frame_index = 0;
        self.logical_frame_active = false;
        self.logical_frame_remaining_cycles = 0;
        self.last_frame_cpu_time_us = 0;
        self.atomic_telemetry.reset();

        self.current_app_id = prometeu_hal::title_identity::AppId::SYSTEM;
        self.current_cartridge_title.clear();
        self.current_cartridge_app_version.clear();
        self.current_cartridge_app_mode = AppMode::Game;
        self.frame_scheduler = FrameScheduler::default();
        self.render_capabilities = RenderRuntimeCapabilities::default();
        self.render_manager = RenderManager::new(AppMode::Game);
        let _ = self.stop_render_worker();
        self.render_worker_handoff = Arc::new(RenderWorkerHandoff::default());
        self.render_worker_ownership =
            RenderWorkerOwnership::new(self.render_manager.active_ownership());
        self.gfx2d_commands.clear();
        self.gfxui_commands.clear();
        self.logs_written_this_frame.clear();
        self.game_lifecycle_events_delivered.clear();

        self.last_crash_report = None;
        self.loaded_program_sha256 = None;

        self.paused = false;
        self.debug_step_request = false;
        self.inspection_active = false;
        self.frame_start_heap_allocations = 0;
        self.frame_start_string_materializations = 0;
        self.needs_prepare_entry_call = false;
    }

    pub fn reset(&mut self, vm: &mut VirtualMachine) {
        *vm = VirtualMachine::default();
        self.clear_cartridge_state();
        self.scene_arena.bind_budget(vm.session_resource_budget());
        self.camera_queue = camera_queue::CameraQueue::new(&vm.session_resource_budget());
    }

    pub fn set_render_runtime_capabilities(&mut self, capabilities: RenderRuntimeCapabilities) {
        self.render_capabilities = capabilities;
    }

    pub fn start_render_worker<B, S>(&mut self, config: RenderWorkerConfig, backend: B, sink: S)
    where
        B: RenderWorkerBackend,
        S: RenderWorkerFrameSink,
    {
        let _ = self.stop_render_worker();
        self.render_worker_handoff = Arc::new(RenderWorkerHandoff::default());
        self.render_worker_ownership.set(self.render_manager.active_ownership());
        self.render_worker_controller = Some(RenderWorkerController::start(
            config,
            Arc::clone(&self.render_worker_handoff),
            self.render_worker_ownership.clone(),
            backend,
            sink,
        ));
        self.render_capabilities.game_render_worker = true;
    }

    pub fn stop_render_worker(&mut self) -> Result<(), RenderWorkerError> {
        if let Some(mut controller) = self.render_worker_controller.take() {
            controller.stop()
        } else {
            Ok(())
        }
    }

    pub(crate) fn sync_render_worker_ownership(&self) {
        self.render_worker_ownership.set(self.render_manager.active_ownership());
    }

    pub fn record_presented_render_worker_frame(
        &self,
        ownership: prometeu_hal::RenderOwnership,
        frame_id: FrameId,
    ) {
        if let Some(controller) = self.render_worker_controller.as_ref() {
            controller.record_presented_frame(ownership, frame_id);
        }
    }

    pub fn record_repeated_render_worker_frame(&self, frame_id: FrameId) {
        if let Some(controller) = self.render_worker_controller.as_ref() {
            controller.record_repeated_frame(frame_id);
        }
    }

    pub fn deliver_game_lifecycle_events<I>(&mut self, events: I)
    where
        I: IntoIterator<Item = GameLifecycleEvent>,
    {
        self.game_lifecycle_events_delivered.extend(events);
    }

    pub fn delivered_game_lifecycle_events(&self) -> &[GameLifecycleEvent] {
        &self.game_lifecycle_events_delivered
    }

    pub fn take_delivered_game_lifecycle_events(&mut self) -> Vec<GameLifecycleEvent> {
        std::mem::take(&mut self.game_lifecycle_events_delivered)
    }

    pub fn initialize_vm(
        &mut self,
        log_service: &mut LogService,
        vm: &mut VirtualMachine,
        cartridge: &Cartridge,
    ) -> Result<(), CrashReport> {
        self.clear_cartridge_state();
        vm.set_capabilities(cartridge.capabilities);
        use sha2::Digest;
        self.loaded_program_sha256 = Some(sha2::Sha256::digest(&cartridge.program).into());

        let initialized = vm.initialize(cartridge.program.clone());
        self.scene_arena.bind_budget(vm.session_resource_budget());
        self.camera_queue = camera_queue::CameraQueue::new(&vm.session_resource_budget());
        match initialized {
            Ok(_) => {
                if let Some(count) = cartridge.memcard_slots {
                    if !(1..=64).contains(&count)
                        || cartridge.capabilities & prometeu_hal::syscalls::caps::MEMCARD == 0
                    {
                        return Err(CrashReport::VmPanic {
                            message: "Invalid memcard capability/count".into(),
                            pc: None,
                        });
                    }
                    vm.require_memcard_boot().map_err(|error| CrashReport::VmInit { error })?;
                } else if cartridge.capabilities & prometeu_hal::syscalls::caps::MEMCARD != 0 {
                    return Err(CrashReport::VmPanic {
                        message: "Memcard capability requires a slot count".into(),
                        pc: None,
                    });
                }
                self.current_app_id = cartridge.app_id;
                self.current_cartridge_title = cartridge.title.clone();
                self.current_cartridge_app_version = cartridge.app_version.clone();
                self.current_cartridge_app_mode = cartridge.app_mode;
                self.render_manager.transition_render_owner(cartridge.app_mode, cartridge.app_id);
                Ok(())
            }
            Err(e) => {
                let report = CrashReport::VmInit { error: e };
                self.record_terminal_crash(&report);
                self.emit_log(
                    log_service,
                    LogLevel::Error,
                    LogSource::Vm,
                    report.log_body(
                        "vm.initialize.failed",
                        "vm",
                        "Failed to initialize VM: {summary}",
                    ),
                );
                Err(report)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::os::{GameLifecycleEvent, GameLifecycleEventKind};
    use crate::task::TaskId;

    #[test]
    fn vm_runtime_records_and_drains_delivered_game_lifecycle_events() {
        let mut runtime = VirtualMachineRuntime::new(None);
        let pause = GameLifecycleEvent { task_id: TaskId(7), kind: GameLifecycleEventKind::Pause };
        let resume = GameLifecycleEvent {
            task_id: TaskId(7),
            kind: GameLifecycleEventKind::ResumeForeground,
        };

        runtime.deliver_game_lifecycle_events([pause, resume]);

        assert_eq!(runtime.delivered_game_lifecycle_events(), &[pause, resume]);
        assert_eq!(runtime.take_delivered_game_lifecycle_events(), vec![pause, resume]);
        assert!(runtime.delivered_game_lifecycle_events().is_empty());
    }
}
