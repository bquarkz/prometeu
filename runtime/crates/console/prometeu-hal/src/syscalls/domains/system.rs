use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::SystemPlayRegister, "system", "play_register")
        .rets(1)
        .caps(caps::SYSTEM)
        .non_deterministic(),
    SyscallRegistryEntry::builder(
        Syscall::SystemPlayStopRequested,
        "system",
        "play_stop_requested",
    )
    .rets(1)
    .caps(caps::SYSTEM)
    .non_deterministic(),
    SyscallRegistryEntry::builder(Syscall::SystemPlayReportStop, "system", "play_report_stop")
        .args(1)
        .rets(1)
        .caps(caps::SYSTEM)
        .non_deterministic(),
];
