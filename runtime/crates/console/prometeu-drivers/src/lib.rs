mod asset;
mod audio;
mod frame_composer;
mod gfx;
mod graphics_resources;
#[cfg(feature = "raster-diagnostics")]
pub mod raster_diagnostics;
pub use graphics_resources::{GraphicsInstall, GraphicsPublication};
pub mod hardware;
mod local_render_backend;
mod memory_banks;
#[cfg(test)]
mod native_graphics_tests;
mod pad;
mod test_platform;
mod touch;
mod wall_clock;

pub use crate::asset::AssetManager;
pub use crate::audio::bank_format;
pub use crate::audio::{
    Audio, AudioCommand, AudioDelivery, AudioTransport, Channel, MAX_CHANNELS,
    MAX_COMMANDS_PER_FRAME, OUTPUT_SAMPLE_RATE,
};
#[cfg(feature = "resident-command-observer")]
pub use crate::frame_composer::DiagnosticSpriteCommand;
pub use crate::frame_composer::{
    ComposerBuffer, FrameComposer, SpriteController, TilemapBankStatus,
};
#[cfg(feature = "raster-measure")]
pub use crate::gfx::TileRaster;
#[cfg(feature = "raster-measure")]
pub use crate::gfx::measure_indexed_row;
#[cfg(feature = "raster-measure")]
pub use crate::gfx::row_probe;
pub use crate::gfx::{Gfx, blend_cached_row_scalar};
pub use crate::local_render_backend::LocalFramebufferRenderBackend;
pub use crate::memory_banks::{
    GlyphBankPoolAccess, GlyphBankPoolInstaller, MemoryBanks, SoundBankPoolAccess,
    SoundBankPoolInstaller, TilemapBankPoolAccess, TilemapBankPoolInstaller,
};
pub use crate::pad::Pad;
pub use crate::test_platform::TestPlatform;
pub use crate::wall_clock::ControlledWallClock;

pub mod memcard;

pub use crate::audio::{SFX_CHANNELS, SFX_START, engine};
