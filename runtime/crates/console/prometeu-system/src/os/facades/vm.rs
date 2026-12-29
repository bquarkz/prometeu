use crate::CrashReport;
use crate::os::{GameLifecycleEvent, SystemOS};
use crate::task::TaskId;
use crate::vm_session::{LifecycleTransition, VmSession};
use crate::{PlayStopState, RenderWorkerConfig, RenderWorkerController};
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::telemetry::{CertificationConfig, TelemetryFrame};
use prometeu_hal::title_identity::AppId;
use prometeu_hal::{
    FrameId, InputSignals, RenderOwnership, RenderWorkerBackend, RenderWorkerError,
    RenderWorkerFrameSink, RuntimePlatform,
};
use prometeu_vm::LogicalFrameEndingReason;
use std::sync::atomic::Ordering;

pub struct VmFacade<'a> {
    pub(in crate::os) os: &'a mut SystemOS,
}

impl<'a> VmFacade<'a> {
    pub fn tick_session(
        &mut self,
        task_id: TaskId,
        signals: &InputSignals,
        platform: &mut dyn RuntimePlatform,
    ) -> Option<CrashReport> {
        if self.os.lifecycle().task_state(task_id) != Some(crate::task::TaskState::Foreground) {
            return None;
        }
        if self.os.vm_sessions.for_task(task_id).is_some_and(|s| s.lifecycle_transition.is_some()) {
            return self.drive_lifecycle(task_id, platform, false).err();
        }
        self.deliver_pending_game_lifecycle_events_to_session(task_id);

        let Some(session) = self.os.vm_sessions.for_task_mut(task_id) else {
            return Some(CrashReport::VmPanic {
                message: format!("task {:?} has no VM session", task_id),
                pc: None,
            });
        };

        session.runtime.tick(
            &mut self.os.log_service,
            &mut self.os.fs,
            &mut session.fs_state,
            &mut self.os.memcard,
            &mut session.open_files,
            &mut session.next_handle,
            &mut session.vm,
            signals,
            platform,
        )
    }

    /// Firmware polls this before dispatching ordinary Game/Shell updates.
    pub fn poll_pending_lifecycle(
        &mut self,
        platform: &mut dyn RuntimePlatform,
    ) -> Option<(TaskId, Result<(), CrashReport>)> {
        let task_id = self.os.foreground_stack.resident_game_task()?;
        self.os.vm_sessions.for_task(task_id)?.lifecycle_transition?;
        Some((task_id, self.drive_lifecycle(task_id, platform, false)))
    }

    fn drive_lifecycle(
        &mut self,
        task_id: TaskId,
        platform: &mut dyn RuntimePlatform,
        single_step: bool,
    ) -> Result<(), CrashReport> {
        self.deliver_pending_game_lifecycle_events_to_session(task_id);
        let session = self.os.vm_sessions.for_task_mut(task_id).expect("pending lifecycle session");
        let transition = session.lifecycle_transition.expect("pending lifecycle transition");
        let role = transition.role();
        // A fatal hook remains failed even if a caller tries to tick the same session again.
        if let Some(report) = &session.runtime.last_crash_report {
            return Err(report.clone());
        }
        if !platform.audio().lifecycle_ready() {
            return Ok(());
        }
        let reason = if !session.lifecycle_started {
            session.lifecycle_started = true;
            match session.vm.begin_lifecycle(role) {
                Ok(true) => None,
                Ok(false) => {
                    // Optional hooks still form a successful lifecycle boundary.
                    platform.audio_mut().begin_lifecycle();
                    platform.audio_mut().finish_lifecycle(true);
                    Some(LogicalFrameEndingReason::LifecycleComplete)
                }
                Err(error) => Some(LogicalFrameEndingReason::Panic(format!("{error:?}"))),
            }
        } else {
            None
        };
        let reason = reason.unwrap_or_else(|| {
            session.runtime.tick_lifecycle(
                &mut self.os.log_service,
                &mut self.os.fs,
                &mut session.fs_state,
                &mut self.os.memcard,
                &mut session.open_files,
                &mut session.next_handle,
                &mut session.vm,
                platform,
                single_step,
            )
        });
        match reason {
            LogicalFrameEndingReason::BudgetExhausted | LogicalFrameEndingReason::Breakpoint => {
                Ok(())
            }
            LogicalFrameEndingReason::LifecycleComplete => {
                session.lifecycle_transition = None;
                session.lifecycle_started = false;
                match transition {
                    LifecycleTransition::PauseToHub => {
                        session.pause_hook_complete = true;
                        self.os.lifecycle().suspend_task(task_id).expect("validated suspension");
                    }
                    LifecycleTransition::PauseToShell(shell) => {
                        session.pause_hook_complete = true;
                        self.os
                            .lifecycle()
                            .set_shell_foreground_task(shell)
                            .expect("validated Shell transition");
                    }
                    LifecycleTransition::Resume => {
                        self.os
                            .foreground_stack
                            .complete_resume_game(task_id)
                            .expect("validated resume");
                    }
                }
                Ok(())
            }
            LogicalFrameEndingReason::Halted => {
                // HALT ends the session; it must never restore or resume gameplay.
                session.lifecycle_transition = None;
                self.os.lifecycle().close_task(task_id).expect("validated task");
                Ok(())
            }
            failure => {
                let report = match failure {
                    LogicalFrameEndingReason::Trap(mut trap) => {
                        trap.message = format!("{role:?}: {}", trap.message);
                        CrashReport::VmTrap { trap }
                    }
                    other => CrashReport::VmPanic {
                        message: format!("{role:?} lifecycle failed: {other:?}"),
                        pc: Some(session.vm.pc() as u32),
                    },
                };
                session.runtime.record_terminal_crash(&report);
                Err(report)
            }
        }
    }

    fn deliver_pending_game_lifecycle_events_to_session(&mut self, task_id: TaskId) {
        let Some(session) = self.os.vm_sessions.for_task(task_id) else {
            return;
        };

        if session.runtime.current_cartridge_app_mode != AppMode::Game {
            return;
        }

        let mut retained = Vec::new();
        let mut delivered = Vec::new();

        for event in self.os.game_lifecycle_events.drain(..) {
            if event.task_id == task_id {
                delivered.push(event);
            } else {
                retained.push(event);
            }
        }

        self.os.game_lifecycle_events = retained;
        if let Some(session) = self.os.vm_sessions.for_task_mut(task_id) {
            session.runtime.deliver_game_lifecycle_events(delivered);
        }
    }

    pub fn reset_global_runtime_state(&mut self) {
        self.os.clear_cartridge_service_state();
        self.os.vm_runtime.clear_cartridge_state();
    }

    pub fn debug_step_active_session(
        &mut self,
        platform: &mut dyn RuntimePlatform,
    ) -> Option<CrashReport> {
        let Some(task_id) = self.active_session_task_id() else {
            return Some(CrashReport::VmPanic {
                message: "debug step requested without an active VM session".to_string(),
                pc: None,
            });
        };
        if self.os.lifecycle().task_state(task_id) != Some(crate::task::TaskState::Foreground) {
            return None;
        }
        if self.os.vm_sessions.for_task(task_id).is_some_and(|s| s.lifecycle_transition.is_some()) {
            return self.drive_lifecycle(task_id, platform, true).err();
        }
        let Some(session) = self.os.vm_sessions.for_task_mut(task_id) else {
            return Some(CrashReport::VmPanic {
                message: format!("active debug task {:?} has no VM session", task_id),
                pc: None,
            });
        };

        session.runtime.debug_step_instruction(
            &mut self.os.log_service,
            &mut self.os.fs,
            &mut session.fs_state,
            &mut self.os.memcard,
            &mut session.open_files,
            &mut session.next_handle,
            &mut session.vm,
            platform,
        )
    }

    pub fn active_pc(&self) -> Option<usize> {
        self.active_session().map(|session| session.vm.pc())
    }

    pub fn active_operand_stack_top(&self, n: usize) -> prometeu_hal::ValueSnapshot {
        self.active_session().map(|session| session.vm.operand_stack_top(n)).unwrap_or_default()
    }

    /// Returns the active VM's call chain, if an active session exists.
    pub fn active_inspection_frames(
        &self,
        start: usize,
        count: usize,
    ) -> Option<(usize, Vec<prometeu_vm::InspectionFrame>)> {
        if !self.paused() {
            return None;
        }
        self.active_session()?.vm.inspection_frames(start, count)
    }

    /// Read source mappings for the currently loaded immutable program image.
    pub fn active_inspection_mappings(
        &self,
        start: usize,
        count: usize,
    ) -> Option<Vec<prometeu_vm::InspectionMapping>> {
        self.active_session()?.vm.inspection_mappings(start, count)
    }

    /// True only when the loaded image maps this PC to one unambiguous source span.
    pub fn active_inspection_has_mapped_pc(&self, pc: usize) -> bool {
        self.active_session().and_then(|session| session.vm.inspection_source_span(pc)).is_some()
    }

    /// Reads initialized globals without exposing mutable VM storage.
    pub fn active_inspection_globals(
        &self,
        start: usize,
        count: usize,
    ) -> Option<prometeu_vm::InspectionPage> {
        if !self.paused() {
            return None;
        }
        self.active_session()?.vm.inspection_globals(start, count)
    }

    /// Reads parameter and local slots for a frame, numbered current-to-caller.
    pub fn active_inspection_locals(
        &self,
        frame: usize,
        start: usize,
        count: usize,
    ) -> Option<prometeu_vm::InspectionPage> {
        if !self.paused() {
            return None;
        }
        self.active_session()?.vm.inspection_locals(frame, start, count)
    }

    pub fn active_inspection_write(
        &mut self,
        frame: Option<usize>,
        slot: usize,
        value: prometeu_vm::InspectionWrite,
    ) -> Result<(), &'static str> {
        if !self.paused() {
            return Err("not_paused");
        }
        let vm = &mut self.active_session_mut().ok_or("domain_unavailable")?.vm;
        match frame {
            Some(frame) => vm.inspection_write_local(frame, slot, value),
            None => vm.inspection_write_global(slot, value),
        }
    }

    pub fn insert_active_breakpoint(&mut self, pc: usize) -> bool {
        if let Some(session) = self.active_session_mut() {
            session.vm.insert_breakpoint(pc);
            return true;
        }

        false
    }

    pub fn remove_active_breakpoint(&mut self, pc: usize) -> bool {
        if let Some(session) = self.active_session_mut() {
            session.vm.remove_breakpoint(pc);
            return true;
        }

        false
    }

    pub fn active_breakpoints_list(&self) -> Vec<usize> {
        self.active_session().map(|session| session.vm.breakpoints_list()).unwrap_or_default()
    }

    pub fn request_play_stop(&mut self) -> PlayStopState {
        self.active_session_mut()
            .map_or(PlayStopState::Unregistered, |session| session.runtime.request_play_stop())
    }

    pub fn play_stop_state(&self) -> PlayStopState {
        self.active_session()
            .map_or(PlayStopState::Unregistered, |session| session.runtime.play_stop_state())
    }

    pub fn paused(&self) -> bool {
        self.active_session()
            .map(|session| session.runtime.paused)
            .unwrap_or(self.os.vm_runtime.paused)
    }

    pub fn set_paused(&mut self, paused: bool) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.paused = paused;
            session.runtime.debug_pause_reason = None;
            return;
        }

        self.os.vm_runtime.paused = paused;
        self.os.vm_runtime.debug_pause_reason = None;
    }

    pub fn debug_pause_reason(&self) -> Option<crate::DebugPauseReason> {
        self.active_session()?.runtime.debug_pause_reason
    }

    pub fn request_debug_instruction(&mut self) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.debug_instruction_request = true;
        }
    }

    pub fn clear_debug_instruction(&mut self) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.debug_instruction_request = false;
        }
    }

    pub fn set_inspection_active(&mut self, active: bool) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.inspection_active = active;
            return;
        }

        self.os.vm_runtime.inspection_active = active;
    }

    pub fn request_debug_step(&mut self) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.debug_step_request = true;
            return;
        }

        self.os.vm_runtime.debug_step_request = true;
    }

    pub fn clear_debug_step_request(&mut self) {
        if let Some(session) = self.active_session_mut() {
            session.runtime.debug_step_request = false;
            return;
        }

        self.os.vm_runtime.debug_step_request = false;
    }

    pub fn debug_step_requested(&self) -> bool {
        self.active_session()
            .map(|session| session.runtime.debug_step_request)
            .unwrap_or(self.os.vm_runtime.debug_step_request)
    }

    pub fn logical_frame_active(&self) -> bool {
        self.active_session()
            .map(|session| session.runtime.logical_frame_active)
            .unwrap_or(self.os.vm_runtime.logical_frame_active)
    }

    pub fn delivered_game_lifecycle_events(&self) -> &[GameLifecycleEvent] {
        self.active_session()
            .map(|session| session.runtime.delivered_game_lifecycle_events())
            .unwrap_or_else(|| self.os.vm_runtime.delivered_game_lifecycle_events())
    }

    pub fn take_delivered_game_lifecycle_events(&mut self) -> Vec<GameLifecycleEvent> {
        if let Some(session) = self.active_session_mut() {
            return session.runtime.take_delivered_game_lifecycle_events();
        }

        self.os.vm_runtime.take_delivered_game_lifecycle_events()
    }

    pub fn tick_index(&self) -> u64 {
        self.active_session()
            .map(|session| session.runtime.tick_index)
            .unwrap_or(self.os.vm_runtime.tick_index)
    }

    pub fn logical_frame_index(&self) -> u64 {
        self.active_session()
            .map(|session| session.runtime.logical_frame_index)
            .unwrap_or(self.os.vm_runtime.logical_frame_index)
    }

    pub fn last_frame_cpu_time_us(&self) -> u64 {
        self.active_session()
            .map(|session| session.runtime.last_frame_cpu_time_us)
            .unwrap_or(self.os.vm_runtime.last_frame_cpu_time_us)
    }

    pub fn completed_logical_frames(&self) -> u64 {
        self.active_session()
            .map(|session| {
                session
                    .runtime
                    .atomic_telemetry
                    .completed_logical_frames
                    .load(Ordering::Relaxed)
                    .into()
            })
            .unwrap_or_else(|| {
                self.os
                    .vm_runtime
                    .atomic_telemetry
                    .completed_logical_frames
                    .load(Ordering::Relaxed)
                    .into()
            })
    }

    pub fn telemetry_snapshot(&self) -> TelemetryFrame {
        self.active_session()
            .map(|session| session.runtime.atomic_telemetry.snapshot())
            .unwrap_or_else(|| self.os.vm_runtime.atomic_telemetry.snapshot())
    }

    pub fn camera_snapshot(&self) -> (u64, Vec<crate::CameraSnapshotEntry>) {
        self.active_session()
            .map(|session| session.runtime.camera_snapshot())
            .unwrap_or_else(|| self.os.vm_runtime.camera_snapshot())
    }

    pub fn camera_revision(&self) -> u64 {
        self.active_session()
            .map(|session| session.runtime.camera_revision())
            .unwrap_or_else(|| self.os.vm_runtime.camera_revision())
    }

    pub fn start_render_worker<B, S>(&mut self, config: RenderWorkerConfig, backend: B, sink: S)
    where
        B: RenderWorkerBackend,
        S: RenderWorkerFrameSink,
    {
        self.os.vm_runtime.start_render_worker(config, backend, sink);
    }

    pub fn stop_render_worker(&mut self) -> Result<(), RenderWorkerError> {
        self.os.vm_runtime.stop_render_worker()
    }

    pub fn render_worker_controller(&self) -> Option<&RenderWorkerController> {
        self.os.vm_runtime.render_worker_controller.as_ref()
    }

    pub fn record_repeated_render_worker_frame(&self, frame_id: FrameId) {
        self.os.vm_runtime.record_repeated_render_worker_frame(frame_id);
    }

    pub fn record_presented_render_worker_frame(
        &self,
        ownership: RenderOwnership,
        frame_id: FrameId,
    ) {
        self.os.vm_runtime.record_presented_render_worker_frame(ownership, frame_id);
    }

    pub fn active_render_ownership(&self) -> RenderOwnership {
        if let Some(task_id) = self.foreground_session_task_id()
            && let Some(session) = self.os.vm_sessions.for_task(task_id)
        {
            return session.runtime.render_manager.active_ownership();
        }

        self.os.vm_runtime.render_manager.active_ownership()
    }

    pub fn transition_render_owner(&mut self, app_mode: AppMode, app_id: AppId) {
        self.os.vm_runtime.render_manager.transition_render_owner(app_mode, app_id);
        self.os.vm_runtime.sync_render_worker_ownership();
        self.os.vm_runtime.render_manager.sync_telemetry(&self.os.vm_runtime.atomic_telemetry);
    }

    pub fn cert_config(&self) -> &CertificationConfig {
        &self.os.vm_runtime.certifier.config
    }

    pub fn last_crash_report(&self) -> Option<&CrashReport> {
        self.active_session()
            .and_then(|session| session.runtime.last_crash_report.as_ref())
            .or(self.os.vm_runtime.last_crash_report.as_ref())
    }

    pub fn current_app_id(&self) -> AppId {
        self.active_session()
            .map(|session| session.runtime.current_app_id)
            .unwrap_or(self.os.vm_runtime.current_app_id)
    }

    pub fn loaded_program_sha256(&self) -> Option<[u8; 32]> {
        self.active_session()
            .and_then(|session| session.runtime.loaded_program_sha256)
            .or(self.os.vm_runtime.loaded_program_sha256)
    }

    pub fn current_cartridge_title(&self) -> String {
        self.active_session()
            .map(|session| session.runtime.current_cartridge_title.clone())
            .unwrap_or_else(|| self.os.vm_runtime.current_cartridge_title.clone())
    }

    pub fn current_cartridge_app_version(&self) -> String {
        self.active_session()
            .map(|session| session.runtime.current_cartridge_app_version.clone())
            .unwrap_or_else(|| self.os.vm_runtime.current_cartridge_app_version.clone())
    }

    pub fn current_cartridge_app_mode(&self) -> AppMode {
        self.active_session()
            .map(|session| session.runtime.current_cartridge_app_mode)
            .unwrap_or(self.os.vm_runtime.current_cartridge_app_mode)
    }

    fn active_session(&self) -> Option<&VmSession> {
        self.os
            .task_manager
            .foreground_task()
            .and_then(|task_id| self.os.vm_sessions.for_task(task_id))
            .or_else(|| {
                self.os
                    .foreground_stack
                    .resident_game_task()
                    .and_then(|task_id| self.os.vm_sessions.for_task(task_id))
            })
    }

    fn active_session_mut(&mut self) -> Option<&mut VmSession> {
        let task_id = self.active_session_task_id()?;
        self.os.vm_sessions.for_task_mut(task_id)
    }

    fn active_session_task_id(&self) -> Option<TaskId> {
        self.os
            .task_manager
            .foreground_task()
            .or_else(|| self.os.foreground_stack.resident_game_task())
    }

    fn foreground_session_task_id(&self) -> Option<TaskId> {
        self.os.task_manager.foreground_task()
    }
}
