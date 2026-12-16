//! Public native host controls; all image policy stays in the shared system service.
use super::{HeadlessHost, HostError};
use prometeu_drivers::memcard::FileMemcard;
use prometeu_firmware::FirmwareState;
use prometeu_hal::memcard::{MemcardIoError, MemcardStorage};
use prometeu_hal::title_identity::AppId;
use prometeu_system::memcard::{
    admission::{Choice, PreparationState},
    image::{Error, IMAGE_BYTES},
    session::{Mode, RequestReason, RequestState},
    transaction::Card,
};
use serde::{Deserialize, Serialize};
use std::{
    path::PathBuf,
    time::{Duration, Instant},
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaAction {
    Open,
    Create,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaAccess {
    ReadWrite,
    ReadOnly,
}
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MemcardMount {
    pub path: String,
    pub action: MediaAction,
    pub access: MediaAccess,
}
#[derive(Debug, Clone, Copy, Default, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum PendingWrites {
    #[default]
    Wait,
    Cancel,
}
#[derive(Debug, Clone, Copy, Default, Deserialize)]
#[serde(default, deny_unknown_fields, rename_all = "camelCase")]
pub struct TeardownPolicy {
    pub discard_unsaved: bool,
    pub pending_writes: PendingWrites,
}
#[derive(Debug, Clone, Copy, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MemcardChoice {
    Persistent,
    MemoryFresh,
    MemoryExisting,
}
impl From<MemcardChoice> for Choice {
    fn from(c: MemcardChoice) -> Self {
        match c {
            MemcardChoice::Persistent => Self::Persistent,
            MemcardChoice::MemoryFresh => Self::MemoryFresh,
            MemcardChoice::MemoryExisting => Self::MemoryExisting,
        }
    }
}
pub(super) fn choice_name(c: Choice) -> &'static str {
    match c {
        Choice::Persistent => "persistent",
        Choice::MemoryFresh => "memory_fresh",
        Choice::MemoryExisting => "memory_existing",
    }
}
pub(super) fn error_name(e: Error) -> &'static str {
    match e {
        Error::Io(e) => match e {
            MemcardIoError::Unavailable => "unavailable",
            MemcardIoError::ReadOnly => "read_only",
            MemcardIoError::InvalidRange => "invalid_range",
            MemcardIoError::NoSpace => "no_space",
            MemcardIoError::Unsupported => "unsupported",
            MemcardIoError::Busy => "busy",
            MemcardIoError::AccessDenied => "access_denied",
            MemcardIoError::AlreadyExists => "already_exists",
            MemcardIoError::Indeterminate => "indeterminate",
            MemcardIoError::IoError => "io_error",
        },
        Error::Corrupt => "corrupt",
        Error::Unsupported => "unsupported",
        Error::NoSpace => "no_space",
        Error::InvalidRange => "invalid_range",
        Error::CounterExhausted => "counter_exhausted",
        Error::ReadOnly => "read_only",
        Error::Indeterminate => "indeterminate",
        Error::Busy => "busy",
        Error::Canceled => "canceled",
        Error::OutOfMemory => "out_of_memory",
        Error::AccessDenied => "access_denied",
        Error::InvalidState => "invalid_state",
        Error::IdentityMismatch => "identity_mismatch",
        Error::TitleIdentityConflict => "title_identity_conflict",
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MemcardState {
    pub media: MediaState,
    pub session: SessionState,
    pub dirty: bool,
    pub dirty_slots: Vec<usize>,
    pub request: Option<RequestObservation>,
    pub io: IoState,
    pub recovery: RecoveryState,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaState {
    pub path: Option<PathBuf>,
    pub card_id: Option<String>,
    pub access: Option<MediaAccess>,
    pub mount_epoch: String,
    pub preparation: &'static str,
    pub error: Option<&'static str>,
    pub recovered: bool,
    pub degraded: bool,
    pub write_blocked: bool,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionState {
    pub app_id: Option<AppId>,
    pub choice: Option<&'static str>,
    pub mode: Option<&'static str>,
    pub boot_attempted: bool,
    pub boot_phase: &'static str,
    pub resident: bool,
    pub action_required: bool,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RequestObservation {
    pub id: String,
    pub state: &'static str,
    pub reason: &'static str,
    pub storage_error: Option<&'static str>,
    pub operation: &'static str,
    pub slot: Option<usize>,
    pub retained: bool,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct IoState {
    pub active: bool,
    pub deferred: bool,
    pub phase: &'static str,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RecoveryState {
    pub removal_pending: bool,
    pub reconciliation_required: bool,
    pub restart_required: bool,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MemcardFailure {
    pub operation: &'static str,
    pub reason: &'static str,
    pub state: MemcardState,
}
#[derive(Default)]
pub(super) struct MediaSelection {
    path: Option<PathBuf>,
    access: Option<MediaAccess>,
    card_id: Option<[u8; 16]>,
    error: Option<&'static str>,
    pub choice: Option<Choice>,
    pub boot_phase: &'static str,
    shutdown_failed: bool,
}

impl HeadlessHost {
    /// Poll only native work. This does not tick firmware or execute guest code.
    pub fn poll_memcard(&mut self) {
        self.firmware.os.poll_background_io(&mut self.platform);
    }
    pub(super) fn memcard_error(
        &mut self,
        operation: &'static str,
        reason: &'static str,
    ) -> HostError {
        HostError::Memcard(Box::new(MemcardFailure {
            operation,
            reason,
            state: self.get_memcard_state(),
        }))
    }
    pub fn get_memcard_state(&mut self) -> MemcardState {
        let resident = self.firmware.os.lifecycle().resident_game_task().is_some();
        let service = self.firmware.os.memcard();
        let d = service.session_diagnostics();
        let preparation = service.preparation_active();
        let host_faulted = service.host_faulted() || self.media.shutdown_failed;
        let (state, error) = match service.admission.state {
            PreparationState::Idle => ("idle", None),
            PreparationState::Pending => ("pending", None),
            PreparationState::Ready => ("ready", None),
            PreparationState::Failed(e) => ("failed", Some(error_name(e))),
        };
        let id = d.card_id.or(service.installed_card_id()).or(self.media.card_id);
        let health = if d.mode.is_some() {
            d.health
        } else {
            service.installed_health().unwrap_or((false, false, false))
        };
        let phase = if preparation {
            "preparing"
        } else if d.request.as_ref().is_some_and(|r| r.deferred) {
            "deferred"
        } else if d.io_active {
            if service.lane.telemetry().active_job_id == service.session.pending_job() {
                "running"
            } else {
                "queued"
            }
        } else if d.request.is_some() {
            "returned"
        } else {
            "idle"
        };
        MemcardState {
            media: MediaState {
                path: self.media.path.clone(),
                access: self.media.access,
                card_id: id.map(|id| id.iter().map(|v| format!("{v:02x}")).collect()),
                mount_epoch: d.epoch.to_string(),
                preparation: state,
                error: error.or(self.media.error),
                recovered: health.0,
                degraded: health.1,
                write_blocked: health.2,
            },
            session: SessionState {
                app_id: d.app_id,
                choice: self.media.choice.map(choice_name),
                mode: d.mode.map(|m| match m {
                    Mode::Persistent => "persistent",
                    Mode::MemoryOnly => "memory_only",
                }),
                boot_attempted: self.boot_attempted,
                boot_phase: if self.media.boot_phase.is_empty() {
                    "idle"
                } else {
                    self.media.boot_phase
                },
                resident,
                action_required: d.mode.is_some()
                    && resident
                    && (d.removal_pending
                        || host_faulted
                        || !matches!(self.firmware.state, FirmwareState::GameRunning(_))),
            },
            dirty: !d.dirty_slots.is_empty(),
            dirty_slots: d.dirty_slots,
            request: d.request.map(|r| RequestObservation {
                id: r.result.id.to_string(),
                state: match r.result.state {
                    RequestState::Pending => "pending",
                    RequestState::Success => "success",
                    RequestState::Failure => "failure",
                    RequestState::Indeterminate => "indeterminate",
                    RequestState::MemoryOnly => "memory_only",
                },
                reason: match r.result.reason {
                    RequestReason::None => "none",
                    RequestReason::Timeout => "timeout",
                    RequestReason::RestartRequired => "restart_required",
                    RequestReason::Storage(e) => error_name(e),
                },
                storage_error: r.storage_error.map(error_name),
                operation: r.operation,
                slot: r.slot,
                retained: r.retained,
            }),
            io: IoState {
                active: preparation || d.io_active,
                deferred: phase == "deferred",
                phase,
            },
            recovery: RecoveryState {
                removal_pending: d.removal_pending,
                reconciliation_required: d.reconciliation_required,
                restart_required: host_faulted,
            },
        }
    }
    pub fn mount_memcard(&mut self, options: MemcardMount) -> Result<MemcardState, HostError> {
        self.poll_memcard();
        if self.firmware.os.lifecycle().resident_game_task().is_some() {
            return Err(self.memcard_error("memcard_mount", "invalid_state"));
        }
        if options.path.trim().is_empty()
            || matches!(
                (options.action, options.access),
                (MediaAction::Create, MediaAccess::ReadOnly)
            )
        {
            return Err(self.memcard_error("memcard_mount", "invalid_state"));
        }
        let path = std::path::absolute(&options.path)
            .map_err(|_| self.memcard_error("memcard_mount", "unavailable"))?;
        // Do not change selection when admission is refused as busy.
        let open_path = path.clone();
        let result = self.firmware.os.memcard().mount_card_with(move || {
            let io = match options.action {
                MediaAction::Open => {
                    FileMemcard::open(&open_path, options.access == MediaAccess::ReadOnly)?
                }
                MediaAction::Create => FileMemcard::create(&open_path, IMAGE_BYTES, |io, id| {
                    Card::format(io, id).map_err(|_| MemcardIoError::IoError)
                })?,
            };
            Ok(Box::new(io) as Box<dyn MemcardStorage>)
        });
        result.map_err(|e| self.memcard_error("memcard_mount", error_name(e)))?;
        self.media.path = Some(path);
        self.media.access = Some(options.access);
        self.media.error = None;
        self.media.card_id = None;
        if let Err(error) = self.wait_preparation("memcard_mount") {
            if let HostError::Memcard(e) = &error {
                self.media.error = Some(e.reason);
            }
            return Err(error);
        }
        self.media.card_id = self.firmware.os.memcard().installed_card_id();
        Ok(self.get_memcard_state())
    }
    pub fn unmount_memcard(&mut self) -> Result<MemcardState, HostError> {
        self.poll_memcard();
        if self.firmware.os.lifecycle().resident_game_task().is_some() {
            return Err(self.memcard_error("memcard_unmount", "invalid_state"));
        }
        self.firmware
            .os
            .memcard()
            .uninstall_card()
            .map_err(|e| self.memcard_error("memcard_unmount", error_name(e)))?;
        self.media = MediaSelection { boot_phase: self.media.boot_phase, ..Default::default() };
        Ok(self.get_memcard_state())
    }
    fn wait_preparation(&mut self, operation: &'static str) -> Result<(), HostError> {
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            self.poll_memcard();
            match self.firmware.os.memcard().admission.state {
                PreparationState::Ready => return Ok(()),
                PreparationState::Failed(e) => {
                    let reason = if self.firmware.os.memcard().host_faulted() {
                        "restart_required"
                    } else {
                        error_name(e)
                    };
                    return Err(self.memcard_error(operation, reason));
                }
                _ => {}
            }
            if Instant::now() >= deadline {
                return Err(self.memcard_error(operation, "restart_required"));
            }
            let lane = self.firmware.os.memcard().lane.clone();
            lane.wait_for_progress(lane.progress_stamp(), Duration::from_millis(5));
        }
    }
    pub fn prepare_teardown(
        &mut self,
        policy: TeardownPolicy,
        operation: &'static str,
    ) -> Result<MemcardState, HostError> {
        self.poll_memcard();
        if matches!(policy.pending_writes, PendingWrites::Cancel) {
            self.firmware.os.memcard().cancel_pending();
        }
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            self.poll_memcard();
            let state = self.get_memcard_state();
            if !state.io.active && !state.io.deferred {
                break;
            }
            if state.recovery.restart_required || Instant::now() >= deadline {
                return Err(self.memcard_error(operation, "restart_required"));
            }
            let lane = self.firmware.os.memcard().lane.clone();
            lane.wait_for_progress(lane.progress_stamp(), Duration::from_millis(5));
        }
        if self.get_memcard_state().dirty && !policy.discard_unsaved {
            return Err(self.memcard_error(operation, "unsaved_changes"));
        }
        Ok(self.get_memcard_state())
    }
    pub fn reset_with_policy(&mut self, policy: TeardownPolicy) -> Result<MemcardState, HostError> {
        self.prepare_teardown(policy, "reset")?;
        self.reset_inner();
        self.media.choice = None;
        self.media.boot_phase = "idle";
        self.poll_memcard();
        Ok(self.get_memcard_state())
    }
    pub fn shutdown(&mut self, policy: TeardownPolicy) -> Result<MemcardState, HostError> {
        let state = self.prepare_teardown(policy, "shutdown")?;
        if self.firmware.os.stop_background_io().is_err() {
            self.media.shutdown_failed = true;
            return Err(self.memcard_error("shutdown", "restart_required"));
        }
        self.firmware.os.memcard().session.end_session();
        self.firmware.os.memcard().poll(Instant::now());
        self.firmware
            .os
            .memcard()
            .uninstall_card()
            .map_err(|e| self.memcard_error("shutdown", error_name(e)))?;
        Ok(state)
    }
    pub fn reconcile_memcard(&mut self) -> Result<MemcardState, HostError> {
        self.poll_memcard();
        if !self.suspended_for_memcard() {
            return Err(self.memcard_error("memcard_reconcile", "invalid_state"));
        }
        let path = self
            .media
            .path
            .clone()
            .ok_or_else(|| self.memcard_error("memcard_reconcile", "invalid_state"))?;
        let read_only = self.media.access == Some(MediaAccess::ReadOnly);
        self.firmware
            .os
            .memcard()
            .reconcile_card_with(move || {
                Ok(Box::new(FileMemcard::open(&path, read_only)?) as Box<dyn MemcardStorage>)
            })
            .map_err(|e| self.memcard_error("memcard_reconcile", error_name(e)))?;
        self.wait_preparation("memcard_reconcile")?;
        self.media.error = None;
        if !self.firmware.resume_resident_game_from_home() {
            return Err(self.memcard_error("memcard_reconcile", "invalid_state"));
        }
        Ok(self.get_memcard_state())
    }
    pub fn continue_memcard_in_memory(&mut self) -> Result<MemcardState, HostError> {
        self.poll_memcard();
        if !self.suspended_for_memcard() {
            return Err(self.memcard_error("memcard_continue_in_memory", "invalid_state"));
        }
        self.firmware
            .os
            .detach_memcard()
            .map_err(|e| self.memcard_error("memcard_continue_in_memory", error_name(e)))?;
        if !self.firmware.resume_resident_game_from_home() {
            return Err(self.memcard_error("memcard_continue_in_memory", "invalid_state"));
        }
        Ok(self.get_memcard_state())
    }
    fn suspended_for_memcard(&mut self) -> bool {
        let Some(task) = self.firmware.os.lifecycle().resident_game_task() else { return false };
        self.firmware.os.lifecycle().task_state(task)
            == Some(prometeu_system::task::TaskState::Suspended)
            && (self.firmware.os.memcard().session.removal_pending()
                || self.firmware.os.memcard().session.diagnostics().reconciliation_required
                || self.firmware.os.memcard().session.host_faulted())
    }
    pub(super) fn host_action_required(&mut self) -> bool {
        self.firmware.os.memcard().session.mode().is_some()
            && self.firmware.os.lifecycle().resident_game_task().is_some()
            && (self.firmware.os.memcard().session.removal_pending()
                || self.firmware.os.memcard().host_faulted()
                || !matches!(self.firmware.state, FirmwareState::GameRunning(_)))
    }
}

#[cfg(test)]
#[path = "memcard_tests.rs"]
mod tests;
