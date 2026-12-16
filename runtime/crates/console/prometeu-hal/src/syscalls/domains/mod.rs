mod asset;
mod audio;
mod bank;
mod composer;
mod fs;
mod gfx;
mod gfxui;
mod log;
mod scene;
mod system;

use super::SyscallRegistryEntry;

pub(crate) fn all_entries() -> impl Iterator<Item = &'static SyscallRegistryEntry> {
    system::ENTRIES
        .iter()
        .chain(scene::ENTRIES.iter())
        .chain(gfx::ENTRIES.iter())
        .chain(gfxui::ENTRIES.iter())
        .chain(composer::ENTRIES.iter())
        .chain(audio::ENTRIES.iter())
        .chain(fs::ENTRIES.iter())
        .chain(memcard::ENTRIES.iter())
        .chain(log::ENTRIES.iter())
        .chain(asset::ENTRIES.iter())
        .chain(bank::ENTRIES.iter())
}

mod memcard;
