use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::ComposerReserveTilemap, "composer", "reserve_tilemap")
        .args(4)
        .rets(1)
        .caps(caps::COMPOSER)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::ComposerEnableTilemap, "composer", "enable_tilemap")
        .args(1)
        .rets(1)
        .caps(caps::COMPOSER)
        .cost(2),
    SyscallRegistryEntry::builder(Syscall::ComposerDisableTilemap, "composer", "disable_tilemap")
        .args(1)
        .rets(1)
        .caps(caps::COMPOSER)
        .cost(2),
    SyscallRegistryEntry::builder(Syscall::ComposerReleaseTilemap, "composer", "release_tilemap")
        .args(1)
        .rets(1)
        .caps(caps::COMPOSER)
        .cost(2),
    SyscallRegistryEntry::builder(Syscall::ComposerSetCamera, "composer", "set_camera")
        .args(2)
        .caps(caps::COMPOSER)
        .cost(2),
    SyscallRegistryEntry::builder(
        Syscall::ComposerEmitWorldSprite,
        "composer",
        "emit_world_sprite",
    )
    .args(9)
    .rets(1)
    .caps(caps::COMPOSER)
    .cost(5),
    SyscallRegistryEntry::builder(
        Syscall::ComposerEmitScreenSprite,
        "composer",
        "emit_screen_sprite",
    )
    .args(9)
    .rets(1)
    .caps(caps::COMPOSER)
    .cost(5),
    SyscallRegistryEntry::builder(Syscall::ComposerEmitHudGlyph, "composer", "emit_hud_glyph")
        .args(5)
        .rets(1)
        .caps(caps::COMPOSER)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::ComposerSetBackground, "composer", "set_background")
        .args(1)
        .caps(caps::COMPOSER)
        .cost(2),
];
