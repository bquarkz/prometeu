use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};
pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::MemBootstrap, "mem", "bootstrap")
        .args(0)
        .rets(1)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotCount, "mem", "slot_count")
        .args(1)
        .rets(2)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotStat, "mem", "slot_stat")
        .args(2)
        .rets(7)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotRead, "mem", "slot_read")
        .args(6)
        .rets(2)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotWrite, "mem", "slot_write")
        .args(6)
        .rets(2)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotCommit, "mem", "slot_commit")
        .args(2)
        .rets(2)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemSlotClear, "mem", "slot_clear")
        .args(2)
        .rets(1)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemQuery, "mem", "query")
        .args(2)
        .rets(3)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemRelease, "mem", "release")
        .args(2)
        .rets(1)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemInfo, "mem", "info")
        .args(1)
        .rets(6)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemMetadata, "mem", "metadata")
        .args(1)
        .rets(4)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemPresentation, "mem", "presentation")
        .args(8)
        .rets(1)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemDiagnostic, "mem", "diagnostic")
        .args(2)
        .rets(1)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::MemPublishPresentation, "mem", "publish_presentation")
        .args(1)
        .rets(2)
        .caps(caps::MEMCARD)
        .non_deterministic()
        .cost(20),
];
