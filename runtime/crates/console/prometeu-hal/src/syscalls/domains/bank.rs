use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] =
    &[SyscallRegistryEntry::builder(Syscall::BankInfo, "bank", "info")
        .args(1)
        .rets(2)
        .caps(caps::BANK)];
