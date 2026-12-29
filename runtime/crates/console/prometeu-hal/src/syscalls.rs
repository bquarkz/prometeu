mod domains;
mod registry;
mod resolver;
#[cfg(test)]
mod tests;

pub mod caps;

pub use resolver::{
    DeclaredLoadError, LoadError, SyscallIdentity, SyscallResolved,
    resolve_declared_program_syscalls, resolve_program_syscalls, resolve_syscall,
};

/// Native metadata iteration for bounded image binding. This is not guest
/// reflection; callers account comparisons before examining catalogue entries.
pub fn catalogue() -> impl Iterator<Item = &'static SyscallRegistryEntry> {
    domains::all_entries()
}

/// Enumeration of all System Calls (Syscalls) available in the Prometeu environment.
///
/// Syscalls are the primary mechanism for a program running in the Virtual Machine
/// to interact with the outside world (Hardware, OS, Filesystem).
///
/// Each Syscall has a unique 32-bit ID. The IDs are grouped by category:
/// - **0x0xxx**: System & OS Control
/// - **0x1xxx**: Game 2D primitives (`gfx2d`) and Shell UI primitives (`gfxui`)
/// - **0x11xx**: Frame Composer orchestration
/// - **0x2xxx**: Reserved for legacy input syscalls (disabled for v1 VM-owned input)
/// - **0x3xxx**: Audio (PCM & Mixing)
/// - **0x4xxx**: Filesystem (Sandboxed I/O)
/// - **0x5xxx**: Logging & Debugging
/// - **0x6xxx**: Asset Loading & Memory Banks
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u32)]
pub enum Syscall {
    SceneOpen = 0x7001,
    SceneCreate = 0x7002,
    SceneSetPosition = 0x7003,
    SceneReadPosition = 0x7004,
    SceneSetSprite = 0x7005,
    SceneReadSprite = 0x7006,
    SceneClose = 0x7007,
    SceneQuerySprites = 0x7008,
    SceneCountSprites = 0x7009,
    SceneReleaseResult = 0x700A,
    SceneCreateRoot = 0x700B,
    SceneBeginManaged = 0x700C,
    ScenePublishManaged = 0x700D,
    SceneRendererCreate = 0x700E,
    SceneRendererRead = 0x700F,
    SceneRendererSetPivot = 0x7010,
    SceneRendererSetOffset = 0x7011,
    SceneRendererSetLayer = 0x7012,
    SceneRendererSetPriority = 0x7013,
    SceneRendererRelease = 0x7014,
    SceneRendererEmit = 0x7015,
    SceneTransformRead = 0x7017,
    SceneTransformWrite = 0x7018,
    // 0x7021 is reserved (retired scene paint block).
    SceneLoadingEpoch = 0x7022,
    SceneEntityRelease = 0x7023,
    ScenePaint = 0x7024,
    SceneEntityRetire = 0x7025,
    SceneRendererSetImage = 0x7026,
    SceneRendererSnapshot = 0x7027,
    SceneRendererActiveRead = 0x7028,
    SceneRendererActiveWrite = 0x7029,
    SceneEntitySetActive = 0x702A,
    SceneWorldPosition = 0x702B,
    SceneEntityActiveRequest = 0x702C,
    SceneEntityActivePublish = 0x702D,
    SceneEntityActiveAdmit = 0x702E,
    SceneEntityActiveLocalRead = 0x702F,
    SceneEntityActiveEffectiveRead = 0x7030,
    SceneEntityActiveRetiredRead = 0x7031,
    SceneEntityBelongs = 0x7032,
    CameraRegister = 0x7033,
    CameraUnregister = 0x7034,
    CameraSetPriority = 0x7035,
    CameraSelected = 0x7036,
    // 0x7f06 is reserved (retired entity sprite binding).
    // 0x0001 is permanently reserved (retired system.has_cart v1).
    SystemPlayRegister = 0x0010,
    SystemPlayStopRequested = 0x0011,
    SystemPlayReportStop = 0x0012,
    GfxClear = 0x1001,
    GfxFillRect = 0x1002,
    GfxDrawLine = 0x1003,
    GfxDrawCircle = 0x1004,
    GfxDrawDisc = 0x1005,
    GfxDrawSquare = 0x1006,
    GfxDrawText = 0x1008,
    GfxUiClear = 0x1201,
    GfxUiFillRect = 0x1202,
    GfxUiDrawLine = 0x1203,
    GfxUiDrawCircle = 0x1204,
    GfxUiDrawDisc = 0x1205,
    GfxUiDrawSquare = 0x1206,
    GfxUiDrawText = 0x1208,
    ComposerReserveTilemap = 0x1109,
    ComposerEnableTilemap = 0x110a,
    ComposerDisableTilemap = 0x110b,
    ComposerReleaseTilemap = 0x110c,
    ComposerSetCamera = 0x1103,
    ComposerEmitWorldSprite = 0x1107,
    ComposerEmitScreenSprite = 0x1108,
    ComposerEmitHudGlyph = 0x1105,
    ComposerSetBackground = 0x1106,
    AudioPlaySample = 0x3001,
    AudioPlay = 0x3002,
    AudioStop = 0x3003,
    AudioSetVolume = 0x3004,
    AudioSetPan = 0x3005,
    AudioSetPitch = 0x3006,
    MusicPlay = 0x3010,
    MusicStop = 0x3011,
    MusicPause = 0x3012,
    MusicResume = 0x3013,
    MusicSetVolume = 0x3014,
    MusicFadeTo = 0x3015,
    MusicCrossfade = 0x3016,
    AudioSetBusVolume = 0x3020,
    AudioSetEffect = 0x3021,
    AudioSetSend = 0x3022,
    AudioUnloadBank = 0x3023,
    AudioSetGroupVolume = 0x3024,

    FsOpen = 0x4001,
    FsRead = 0x4002,
    FsWrite = 0x4003,
    FsClose = 0x4004,
    FsListDir = 0x4005,
    FsExists = 0x4006,
    FsDelete = 0x4007,
    MemBootstrap = 0x4200,
    MemSlotCount = 0x4201,
    MemSlotStat = 0x4202,
    MemSlotRead = 0x4203,
    MemSlotWrite = 0x4204,
    MemSlotCommit = 0x4205,
    MemSlotClear = 0x4206,
    MemQuery = 0x4207,
    MemRelease = 0x4208,
    MemInfo = 0x4209,
    MemMetadata = 0x420A,
    MemPresentation = 0x420B,
    MemDiagnostic = 0x420C,
    MemPublishPresentation = 0x420D,
    LogWrite = 0x5001,
    LogWriteTag = 0x5002,
    LogEmit = 0x5003,
    LogEnabled = 0x5004,
    LogEncodeField = 0x5005,
    LogEncodeEvent = 0x5006,
    AssetLoad = 0x6001,
    AssetStatus = 0x6002,
    AssetCommit = 0x6003,
    AssetCancel = 0x6004,
    AssetBacklogInfo = 0x6005,
    AssetBacklogPosition = 0x6006,
    AssetBacklogMove = 0x6007,
    AssetBacklogPromote = 0x6008,
    AssetBacklogDemote = 0x6009,
    AssetTargetStatus = 0x600A,
    AssetAcquire = 0x600B,
    AssetLeaseStatus = 0x600C,
    AssetLeaseCommit = 0x600D,
    AssetRelease = 0x600E,
    BankInfo = 0x6101,
}

/// Canonical metadata describing a syscall using the unified slot-based ABI.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SyscallMeta {
    pub id: u32,
    pub module: &'static str,
    pub name: &'static str,
    pub version: u16,
    pub arg_slots: u8,
    pub ret_slots: u16,
    pub caps: CapFlags,
    pub determinism: Determinism,
    pub may_allocate: bool,
    pub cost_hint: u32,
}

/// Bitflags representing capabilities required to invoke a syscall.
pub type CapFlags = u64;

/// Determinism flags for a syscall.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Determinism {
    Unknown,
    Deterministic,
    NonDeterministic,
}

/// Pairing of a strongly-typed syscall and its metadata.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SyscallRegistryEntry {
    pub syscall: Syscall,
    pub meta: SyscallMeta,
}

impl SyscallRegistryEntry {
    /// Starts the builder with mandatory fields and sensible default values.
    pub const fn builder(syscall: Syscall, module: &'static str, name: &'static str) -> Self {
        Self {
            syscall,
            meta: SyscallMeta {
                id: syscall as u32,
                module,
                name,
                version: 1, // Default for new syscalls
                arg_slots: 0,
                ret_slots: 0,
                caps: 0,
                determinism: Determinism::Deterministic,
                may_allocate: false,
                cost_hint: 1,
            },
        }
    }

    pub const fn version(mut self, n: u16) -> Self {
        self.meta.version = n;
        self
    }

    pub const fn args(mut self, n: u8) -> Self {
        self.meta.arg_slots = n;
        self
    }

    pub const fn rets(mut self, n: u16) -> Self {
        self.meta.ret_slots = n;
        self
    }

    pub const fn caps(mut self, caps: CapFlags) -> Self {
        self.meta.caps = caps;
        self
    }

    pub const fn non_deterministic(mut self) -> Self {
        self.meta.determinism = Determinism::NonDeterministic;
        self
    }

    pub const fn may_allocate(mut self) -> Self {
        self.meta.may_allocate = true;
        self
    }

    pub const fn cost(mut self, cost: u32) -> Self {
        self.meta.cost_hint = cost;
        self
    }
}

pub fn meta_for(syscall: Syscall) -> &'static SyscallMeta {
    registry::meta_for(syscall)
}
