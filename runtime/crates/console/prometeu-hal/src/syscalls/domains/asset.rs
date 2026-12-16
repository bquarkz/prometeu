use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::AssetLoad, "asset", "load")
        .args(2)
        .rets(2)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::AssetStatus, "asset", "status")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic(),
    SyscallRegistryEntry::builder(Syscall::AssetCommit, "asset", "commit")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::AssetCancel, "asset", "cancel")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::AssetBacklogInfo, "asset", "backlog_info")
        .args(0)
        .rets(7)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AssetBacklogPosition, "asset", "backlog_position")
        .args(1)
        .rets(4)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AssetBacklogMove, "asset", "backlog_move")
        .args(2)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(10),
    SyscallRegistryEntry::builder(Syscall::AssetBacklogPromote, "asset", "backlog_promote")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(10),
    SyscallRegistryEntry::builder(Syscall::AssetBacklogDemote, "asset", "backlog_demote")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(10),
    SyscallRegistryEntry::builder(Syscall::AssetTargetStatus, "asset", "target_status")
        .args(2)
        .rets(6)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AssetAcquire, "asset", "acquire")
        .args(2)
        .rets(2)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::AssetLeaseStatus, "asset", "lease_status")
        .args(1)
        .rets(4)
        .caps(caps::ASSET)
        .non_deterministic(),
    SyscallRegistryEntry::builder(Syscall::AssetLeaseCommit, "asset", "lease_commit")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::AssetRelease, "asset", "release")
        .args(1)
        .rets(1)
        .caps(caps::ASSET)
        .non_deterministic()
        .cost(20),
];
