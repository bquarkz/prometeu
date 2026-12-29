mod crash_report;
mod os;
mod programs;
mod services;

pub use crash_report::CrashReport;
pub use os::{
    DEFAULT_GAME_PAUSE_BUDGET_TICKS, GameLifecycleEvent, GameLifecycleEventKind, LifecycleError,
    LifecycleOperation, SessionError, SystemOS,
};
pub use programs::{
    HUB_SUSPENDED_GAME_KILL_CONTROL, NativeShellApp, PrometeuHub, SystemProfileAction,
    SystemProfileUpdate,
};
pub use prometeu_hal::{RenderWorkerBackend, RenderWorkerFrameSink};
pub use prometeu_vm::{InspectionPage, InspectionWrite};
pub use services::async_work::{
    AsyncWorkActiveJob, AsyncWorkCancelToken, AsyncWorkJobContext, AsyncWorkJobId,
    AsyncWorkJobKind, AsyncWorkJobOutcome, AsyncWorkLane, AsyncWorkLaneConfig,
    AsyncWorkLaneController, AsyncWorkLaneError, AsyncWorkLaneTelemetry, AsyncWorkPriority,
    AsyncWorkStep,
};
pub use services::foreground::{
    ForegroundOwner, ForegroundStack, ForegroundStackError, ResidentGame, ResidentGameState,
};
pub use services::fs;
pub use services::game_library::{
    GameLibrary, GameLibraryDiagnostic, GameLibraryEntry, GameSwitchTarget,
    discover_distribution_root, discover_games_root,
};
pub use services::memcard;
pub use services::process;
pub use services::task;
pub use services::vm_runtime::DebugPauseReason;
pub use services::vm_runtime::{
    CameraSnapshotEntry, LatestRenderFrameStore, PlayStopState, RenderWorkerConfig,
    RenderWorkerController, RenderWorkerHandoff, RenderWorkerHandoffWait, RenderWorkerOwnership,
    VirtualMachineRuntime,
};
pub use services::vm_session;
pub use services::windows;
