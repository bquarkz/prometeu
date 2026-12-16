use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::LogWrite, "log", "write")
        .args(2)
        .caps(caps::LOG)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::LogWriteTag, "log", "write_tag")
        .args(3)
        .caps(caps::LOG)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::LogEmit, "log", "emit")
        .args(2)
        .rets(1)
        .caps(caps::LOG)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::LogEnabled, "log", "enabled")
        .args(1)
        .rets(1)
        .caps(caps::LOG)
        .non_deterministic()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::LogEncodeField, "log", "encode_field")
        .args(3)
        .rets(1)
        .caps(caps::LOG)
        .may_allocate()
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::LogEncodeEvent, "log", "encode_event")
        .args(5)
        .rets(1)
        .caps(caps::LOG)
        .may_allocate()
        .cost(5),
];
