use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::GfxUiClear, "gfxui", "clear")
        .args(1)
        .caps(caps::GFXUI)
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::GfxUiFillRect, "gfxui", "fill_rect")
        .args(5)
        .caps(caps::GFXUI)
        .cost(20),
    SyscallRegistryEntry::builder(Syscall::GfxUiDrawLine, "gfxui", "draw_line")
        .args(5)
        .caps(caps::GFXUI)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::GfxUiDrawCircle, "gfxui", "draw_circle")
        .args(4)
        .caps(caps::GFXUI)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::GfxUiDrawDisc, "gfxui", "draw_disc")
        .args(5)
        .caps(caps::GFXUI)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::GfxUiDrawSquare, "gfxui", "draw_square")
        .args(6)
        .caps(caps::GFXUI)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::GfxUiDrawText, "gfxui", "draw_text")
        .args(4)
        .caps(caps::GFXUI)
        .cost(20),
];
