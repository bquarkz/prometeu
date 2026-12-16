use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::FsOpen, "fs", "open")
        .args(1)
        .rets(1)
        .caps(caps::FS)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::FsRead, "fs", "read")
        .args(1)
        .rets(1)
        .caps(caps::FS)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::FsWrite, "fs", "write")
        .args(2)
        .rets(1)
        .caps(caps::FS)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::FsClose, "fs", "close").args(1).caps(caps::FS).cost(5),
    SyscallRegistryEntry::builder(Syscall::FsListDir, "fs", "list_dir")
        .args(1)
        .rets(1)
        .caps(caps::FS)
        .non_deterministic()
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::FsExists, "fs", "exists").args(1).rets(1).caps(caps::FS),
    SyscallRegistryEntry::builder(Syscall::FsDelete, "fs", "delete")
        .args(1)
        .caps(caps::FS)
        .non_deterministic()
        .cost(20),
];
