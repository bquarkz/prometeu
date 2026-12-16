use crate::memory_banks::GlyphBankPoolAccess;
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::glyph_bank::GlyphBank;
use prometeu_hal::render_resources::GraphicsResourceHandle;
use prometeu_hal::sprite::Sprite;
use prometeu_hal::tilemap_viewport_cache::{CachedTileEntry, TilemapViewportCache};
use prometeu_hal::tilemap_viewport_resolver::{LayerCopyRequest, ResolverUpdate};
use prometeu_hal::{
    FrameId, Game2DFramePacket, Gfx2dCommand, GfxBridge, GfxUiCommand, RenderOwnership,
    RenderSubmission, ShellUiFramePacket,
};
use std::sync::Arc;

/// Blending modes inspired by classic 16-bit hardware.
/// Defines how source pixels are combined with existing pixels in the framebuffer.
///
/// ### Usage Example:
/// // Draw a semi-transparent blue rectangle
/// gfx.fill_rect_blend(10, 10, 50, 50, Color::BLUE, BlendMode::Half);
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum BlendMode {
    /// No blending: a source overwrites the destination.
    #[default]
    None,
    /// Average: `dst = (src + dst) / 2`. Creates a semi-transparent effect.
    Half,
    /// Additive: `dst = clamp(dst + (src / 2))`. Good for glows/light.
    HalfPlus,
    /// Subtractive: `dst = clamp(dst - (src / 2))`. Good for shadows.
    HalfMinus,
    /// Full Additive: `dst = clamp(dst + src)`. Saturated light effect.
    Full,
}

/// Independent raster factors for controlled compatibility and performance replays.
/// The normal path fills uniform opaque tiles; replay factors remain independently selectable.
#[derive(Clone, Copy, Debug)]
pub struct TileRaster {
    pub clip: bool,
    pub fill: bool,
    pub prepare: bool,
}

impl Default for TileRaster {
    fn default() -> Self {
        Self { clip: false, fill: true, prepare: true }
    }
}

struct TileRasterExecution {
    raster: TileRaster,
    blend_row: fn(&mut [u32], &[u32]),
}

/// PROMETEU Graphics Subsystem (GFX).
///
/// `Gfx` owns the framebuffer backend and the canonical game-frame raster path
/// consumed by `FrameComposer`. That canonical path covers tilemap composition,
/// sprite composition, and primitive packet consumption.
pub struct Gfx {
    frame_resources: Option<GraphicsResourceHandle>,
    frame_background: Option<Color>,
    tile_raster: TileRaster,
    blend_row: fn(&mut [u32], &[u32]),
    /// Width of the internal framebuffer in pixels.
    w: usize,
    /// Height of the internal framebuffer in pixels.
    h: usize,
    /// Front buffer: the "VRAM" currently being displayed by the Host window.
    front: Vec<u32>,
    /// Back buffer: the working buffer where canonical game frames are composed
    back: Vec<u32>,
    /// Complete local framebuffer publications, including native Hub/Shell output.
    publication_count: u64,
    capture_publication_identity: bool,
    publication_identity: Option<(RenderOwnership, FrameId)>,

    /// Shared access to graphical memory banks (tiles and palettes).
    pub glyph_banks: Arc<dyn GlyphBankPoolAccess>,
    /// Hardware sprite list (512 slots). Equivalent to OAM (Object Attribute Memory).
    pub sprites: [Sprite; 512],

    /// Internal sprite count for the current frame state.
    sprite_count: usize,
    /// Internal cache used to sort sprites by layer while keeping stable priority order.
    layer_buckets: [Vec<usize>; 4],
}

// const GLYPH_UNKNOWN: [u8; 5] = [0x7, 0x7, 0x7, 0x7, 0x7];

struct RenderTarget<'a> {
    back: &'a mut [u32],
    screen_w: usize,
    screen_h: usize,
}

#[derive(Clone, Copy)]
struct CachedTileDraw<'a> {
    x: i32,
    y: i32,
    entry: CachedTileEntry,
    bank: &'a GlyphBank,
    tile_size: prometeu_hal::glyph_bank::TileSize,
}

// One layer owns this scratch space while drawing from its captured bank.
#[derive(Default)]
struct TileRowCache {
    entries: Vec<TileRowEntry>,
    probes: u8,
    hits: u8,
}

struct TileRowEntry {
    key: Option<(u16, u8)>,
    colors: Vec<u32>,
    coverage: [RowCoverage; 128],
}

impl Default for TileRowEntry {
    fn default() -> Self {
        Self { key: None, colors: Vec::new(), coverage: [RowCoverage::Empty; 128] }
    }
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
enum RowCoverage {
    #[default]
    Empty,
    Full,
    Mixed,
}

impl TileRowCache {
    fn draw(
        &mut self,
        target: &mut RenderTarget<'_>,
        tile: CachedTileDraw<'_>,
        blend_row: fn(&mut [u32], &[u32]),
    ) -> bool {
        let size = tile.tile_size as usize;
        let bank = tile.bank;
        // Stop probing this layer when its first 64 lookups have little reuse.
        if self.probes == 64 && self.hits < 4 {
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| c.bypasses += 1);
            return false;
        }
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| c.probes += 1);
        self.probes = self.probes.saturating_add(1).min(64);
        let key = (tile.entry.glyph_id, tile.entry.palette_id);
        let id = usize::from(key.0);
        let palette_id = usize::from(key.1);
        const SLOTS: usize = 32;
        if self.entries.is_empty() {
            self.entries.resize_with(SLOTS, TileRowEntry::default);
        }
        let slot = (id * 17 + palette_id * 31) % SLOTS;
        let entry = &mut self.entries[slot];
        // A first visit uses the indexed raster. Decode only after a repeat.
        if entry.key != Some(key) {
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| {
                if entry.key.is_some() {
                    c.collisions += 1;
                } else {
                    c.empty_misses += 1;
                }
            });
            entry.key = Some(key);
            entry.colors.clear();
            return false;
        }
        self.hits = self.hits.saturating_add(1);
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| {
            if entry.colors.is_empty() {
                c.hits_unprepared += 1;
            } else {
                c.hits_prepared += 1;
            }
        });
        if entry.colors.is_empty() {
            let Some(glyph) = bank.glyphs.get(id) else {
                #[cfg(feature = "raster-diagnostics")]
                crate::raster_diagnostics::update(|c| c.preparation_failures += 1);
                return false;
            };
            if glyph.width as usize != size
                || glyph.height as usize != size
                || glyph.pixels.len() != size * size
            {
                #[cfg(feature = "raster-diagnostics")]
                crate::raster_diagnostics::update(|c| c.preparation_failures += 1);
                return false;
            }
            let Some(palette) = bank.palettes.get(palette_id) else {
                #[cfg(feature = "raster-diagnostics")]
                crate::raster_diagnostics::update(|c| c.preparation_failures += 1);
                return false;
            };
            entry.colors.resize(2 * size * size, 0);
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| c.prepared_bytes += (2 * size * size * 4) as u64);
            for y in 0..size {
                let row = &mut entry.colors[y * 2 * size..(y + 1) * 2 * size];
                let mut writes = 0;
                let mut opaque = 0;
                for (x, &index) in glyph.pixels[y * size..(y + 1) * size].iter().enumerate() {
                    let color = palette[usize::from(index)];
                    writes += usize::from(color.alpha() != 0);
                    opaque += usize::from(color.alpha() == 255);
                    row[x] = color.raw();
                    row[2 * size - 1 - x] = color.raw();
                }
                entry.coverage[y] = if writes == 0 {
                    RowCoverage::Empty
                } else if opaque == size {
                    RowCoverage::Full
                } else {
                    RowCoverage::Mixed
                };
            }
        }
        let x0 = (-i64::from(tile.x)).clamp(0, size as i64) as usize;
        let x1 = (target.screen_w as i64 - i64::from(tile.x)).clamp(0, size as i64) as usize;
        let y0 = (-i64::from(tile.y)).clamp(0, size as i64) as usize;
        let y1 = (target.screen_h as i64 - i64::from(tile.y)).clamp(0, size as i64) as usize;
        if x0 >= x1 {
            return true;
        }
        let x = (i64::from(tile.x) + x0 as i64) as usize;
        let side = usize::from(tile.entry.flip_x()) * size;
        for y in y0..y1 {
            let fy = if tile.entry.flip_y() { size - 1 - y } else { y };
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| match entry.coverage[fy] {
                RowCoverage::Empty => c.rows_empty += 1,
                RowCoverage::Full => c.rows_full += 1,
                RowCoverage::Mixed => c.rows_mixed += 1,
            });
            if entry.coverage[fy] == RowCoverage::Empty {
                continue;
            }
            let src = fy * 2 * size + side + x0;
            let dst = (i64::from(tile.y) + y as i64) as usize * target.screen_w + x;
            let source = &entry.colors[src..src + x1 - x0];
            let dest = &mut target.back[dst..dst + source.len()];
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::layer(|c| c.cache_writes += source.len() as u64);
            if entry.coverage[fy] == RowCoverage::Full {
                dest.copy_from_slice(source);
            } else {
                blend_row(dest, source);
            }
        }
        true
    }
}
pub const HW_FONT_WIDTH: usize = 7;
pub const HW_FONT_HEIGHT: usize = 6;
pub const HW_FONT_SPACING_X: usize = 1;
pub const HW_FONT_SPACING_Y: usize = 2;
pub const HW_FONT_ADVANCE_X: usize = HW_FONT_WIDTH + HW_FONT_SPACING_X; // 8
pub const HW_FONT_ADVANCE_Y: usize = HW_FONT_HEIGHT + HW_FONT_SPACING_Y; // 8

pub const GLYPH_UNKNOWN: [u8; HW_FONT_HEIGHT] = [
    0x7F, // #######
    0x41, // #.....#
    0x5D, // #.###.#
    0x55, // #.#.#.#
    0x41, // #.....#
    0x7F, // #######
];

pub const GLYPH_SPACE: [u8; HW_FONT_HEIGHT] = [
    0x00, // .......
    0x00, // .......
    0x00, // .......
    0x00, // .......
    0x00, // .......
    0x00, // .......
];

#[inline]
pub fn glyph_for_char(c: char) -> &'static [u8; HW_FONT_HEIGHT] {
    match c {
        '0' => &[0x3E, 0x41, 0x45, 0x49, 0x41, 0x3E],
        '1' => &[0x08, 0x18, 0x08, 0x08, 0x08, 0x1C],
        '2' => &[0x3E, 0x41, 0x01, 0x0E, 0x30, 0x7F],
        '3' => &[0x7E, 0x01, 0x1E, 0x01, 0x41, 0x3E],
        '4' => &[0x42, 0x42, 0x42, 0x7F, 0x02, 0x02],
        '5' => &[0x7F, 0x40, 0x7E, 0x01, 0x41, 0x3E],
        '6' => &[0x3E, 0x40, 0x7E, 0x41, 0x41, 0x3E],
        '7' => &[0x7F, 0x01, 0x02, 0x04, 0x08, 0x08],
        '8' => &[0x3E, 0x41, 0x3E, 0x41, 0x41, 0x3E],
        '9' => &[0x3E, 0x41, 0x41, 0x3F, 0x01, 0x3E],

        'a' => &[0x00, 0x3E, 0x01, 0x3F, 0x41, 0x3F],
        'b' => &[0x40, 0x40, 0x7E, 0x41, 0x41, 0x7E],
        'c' => &[0x00, 0x3E, 0x41, 0x40, 0x41, 0x3E],
        'd' => &[0x01, 0x01, 0x3F, 0x41, 0x41, 0x3F],
        'e' => &[0x00, 0x3E, 0x41, 0x7F, 0x40, 0x3E],
        'f' => &[0x0E, 0x10, 0x3E, 0x10, 0x10, 0x10],
        'g' => &[0x00, 0x3F, 0x41, 0x3F, 0x01, 0x3E],
        'h' => &[0x40, 0x40, 0x7E, 0x41, 0x41, 0x41],
        'i' => &[0x08, 0x00, 0x18, 0x08, 0x08, 0x1C],
        'j' => &[0x04, 0x00, 0x0C, 0x04, 0x44, 0x38],
        'k' => &[0x40, 0x42, 0x44, 0x78, 0x44, 0x42],
        'l' => &[0x18, 0x08, 0x08, 0x08, 0x08, 0x1C],
        'm' => &[0x00, 0x76, 0x49, 0x49, 0x49, 0x49],
        'n' => &[0x00, 0x7E, 0x41, 0x41, 0x41, 0x41],
        'o' => &[0x00, 0x3E, 0x41, 0x41, 0x41, 0x3E],
        'p' => &[0x00, 0x7E, 0x41, 0x7E, 0x40, 0x40],
        'q' => &[0x00, 0x3F, 0x41, 0x3F, 0x01, 0x01],
        'r' => &[0x00, 0x5E, 0x61, 0x40, 0x40, 0x40],
        's' => &[0x00, 0x3F, 0x40, 0x3E, 0x01, 0x7E],
        't' => &[0x10, 0x10, 0x7C, 0x10, 0x10, 0x0E],
        'u' => &[0x00, 0x41, 0x41, 0x41, 0x43, 0x3D],
        'v' => &[0x00, 0x41, 0x41, 0x22, 0x22, 0x1C],
        'w' => &[0x00, 0x41, 0x49, 0x49, 0x55, 0x22],
        'x' => &[0x00, 0x41, 0x22, 0x1C, 0x22, 0x41],
        'y' => &[0x00, 0x41, 0x41, 0x3F, 0x01, 0x3E],
        'z' => &[0x00, 0x7F, 0x02, 0x0C, 0x10, 0x7F],

        'A' => &[0x3E, 0x41, 0x41, 0x7F, 0x41, 0x41],
        'B' => &[0x7E, 0x41, 0x7E, 0x41, 0x41, 0x7E],
        'C' => &[0x3E, 0x41, 0x40, 0x40, 0x41, 0x3E],
        'D' => &[0x7E, 0x41, 0x41, 0x41, 0x41, 0x7E],
        'E' => &[0x7F, 0x40, 0x7C, 0x40, 0x40, 0x7F],
        'F' => &[0x7F, 0x40, 0x7C, 0x40, 0x40, 0x40],
        'G' => &[0x3E, 0x41, 0x40, 0x4F, 0x41, 0x3E],
        'H' => &[0x41, 0x41, 0x7F, 0x41, 0x41, 0x41],
        'I' => &[0x7F, 0x08, 0x08, 0x08, 0x08, 0x7F],
        'J' => &[0x01, 0x01, 0x01, 0x41, 0x41, 0x3E],
        'K' => &[0x41, 0x42, 0x7C, 0x42, 0x41, 0x41],
        'L' => &[0x40, 0x40, 0x40, 0x40, 0x40, 0x7F],
        'M' => &[0x41, 0x63, 0x55, 0x49, 0x41, 0x41],
        'N' => &[0x41, 0x61, 0x51, 0x49, 0x45, 0x43],
        'O' => &[0x3E, 0x41, 0x41, 0x41, 0x41, 0x3E],
        'P' => &[0x7E, 0x41, 0x41, 0x7E, 0x40, 0x40],
        'Q' => &[0x3E, 0x41, 0x41, 0x49, 0x45, 0x3F],
        'R' => &[0x7E, 0x41, 0x41, 0x7E, 0x42, 0x41],
        'S' => &[0x3F, 0x40, 0x3E, 0x01, 0x41, 0x3E],
        'T' => &[0x7F, 0x08, 0x08, 0x08, 0x08, 0x08],
        'U' => &[0x41, 0x41, 0x41, 0x41, 0x41, 0x3E],
        'V' => &[0x41, 0x41, 0x41, 0x22, 0x22, 0x1C],
        'W' => &[0x41, 0x41, 0x49, 0x55, 0x63, 0x41],
        'X' => &[0x41, 0x22, 0x1C, 0x1C, 0x22, 0x41],
        'Y' => &[0x41, 0x22, 0x1C, 0x08, 0x08, 0x08],
        'Z' => &[0x7F, 0x02, 0x04, 0x08, 0x10, 0x7F],

        ':' => &[0x00, 0x08, 0x08, 0x00, 0x08, 0x08],
        '.' => &[0x00, 0x00, 0x00, 0x00, 0x18, 0x18],
        ',' => &[0x00, 0x00, 0x00, 0x00, 0x18, 0x10],
        '!' => &[0x08, 0x08, 0x08, 0x08, 0x00, 0x08],
        '?' => &[0x3E, 0x41, 0x01, 0x0E, 0x00, 0x08],

        ' ' => &GLYPH_SPACE,

        '|' => &[0x08, 0x08, 0x08, 0x08, 0x08, 0x08],
        '/' => &[0x01, 0x02, 0x04, 0x08, 0x10, 0x40],
        '\\' => &[0x40, 0x10, 0x08, 0x04, 0x02, 0x01],
        '(' => &[0x04, 0x08, 0x10, 0x10, 0x08, 0x04],
        ')' => &[0x10, 0x08, 0x04, 0x04, 0x08, 0x10],
        '>' => &[0x20, 0x10, 0x08, 0x10, 0x20, 0x00],
        '<' => &[0x02, 0x04, 0x08, 0x04, 0x02, 0x00],
        '-' => &[0x00, 0x00, 0x7F, 0x00, 0x00, 0x00],
        '_' => &[0x00, 0x00, 0x00, 0x00, 0x00, 0x7F],
        '+' => &[0x00, 0x08, 0x08, 0x3E, 0x08, 0x08],
        '=' => &[0x00, 0x00, 0x3E, 0x00, 0x3E, 0x00],
        '*' => &[0x00, 0x22, 0x14, 0x7F, 0x14, 0x22],
        '#' => &[0x14, 0x14, 0x7F, 0x14, 0x7F, 0x14],
        '%' => &[0x61, 0x62, 0x04, 0x08, 0x13, 0x23],
        '@' => &[0x3E, 0x41, 0x5D, 0x55, 0x5E, 0x40],

        _ => &GLYPH_UNKNOWN,
    }
}

impl GfxBridge for Gfx {
    fn size(&self) -> (usize, usize) {
        self.size()
    }
    fn front_buffer(&self) -> &[u32] {
        self.front_buffer()
    }
    fn clear(&mut self, color: Color) {
        self.clear(color)
    }
    fn fill_rect_blend(
        &mut self,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        color: Color,
        mode: prometeu_hal::BlendMode,
    ) {
        let m = match mode {
            prometeu_hal::BlendMode::None => BlendMode::None,
            prometeu_hal::BlendMode::Half => BlendMode::Half,
            prometeu_hal::BlendMode::HalfPlus => BlendMode::HalfPlus,
            prometeu_hal::BlendMode::HalfMinus => BlendMode::HalfMinus,
            prometeu_hal::BlendMode::Full => BlendMode::Full,
        };
        self.fill_rect_blend(x, y, w, h, color, m)
    }
    fn fill_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color) {
        self.fill_rect(x, y, w, h, color)
    }
    fn draw_pixel(&mut self, x: i32, y: i32, color: Color) {
        self.draw_pixel(x, y, color)
    }
    fn draw_line(&mut self, x0: i32, y0: i32, x1: i32, y1: i32, color: Color) {
        self.draw_line(x0, y0, x1, y1, color)
    }
    fn draw_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color) {
        self.draw_circle(xc, yc, r, color)
    }
    fn draw_circle_points(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color) {
        self.draw_circle_points(xc, yc, x, y, color)
    }
    fn fill_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color) {
        self.fill_circle(xc, yc, r, color)
    }
    fn draw_circle_lines(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color) {
        self.draw_circle_lines(xc, yc, x, y, color)
    }
    fn draw_disc(&mut self, x: i32, y: i32, r: i32, border_color: Color, fill_color: Color) {
        self.draw_disc(x, y, r, border_color, fill_color)
    }
    fn draw_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color) {
        self.draw_rect(x, y, w, h, color)
    }
    fn draw_square(
        &mut self,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        border_color: Color,
        fill_color: Color,
    ) {
        self.draw_square(x, y, w, h, border_color, fill_color)
    }
    fn draw_horizontal_line(&mut self, x0: i32, x1: i32, y: i32, color: Color) {
        self.draw_horizontal_line(x0, x1, y, color)
    }
    fn draw_vertical_line(&mut self, x: i32, y0: i32, y1: i32, color: Color) {
        self.draw_vertical_line(x, y0, y1, color)
    }
    fn present(&mut self) {
        self.present()
    }
    fn render_without_tilemap_bank_frame(&mut self) {
        self.render_without_tilemap_bank_frame()
    }
    fn render_from_tilemap_cache(
        &mut self,
        cache: &TilemapViewportCache,
        update: &ResolverUpdate,
        resolved_glyph_slots: &[usize; 4],
    ) {
        self.render_from_tilemap_cache(cache, update, resolved_glyph_slots)
    }
    fn load_frame_sprites(&mut self, sprites: &[Sprite]) {
        self.load_frame_sprites(sprites)
    }
    fn draw_text(&mut self, x: i32, y: i32, text: &str, color: Color) {
        self.draw_text(x, y, text, color)
    }
    fn draw_char(&mut self, x: i32, y: i32, c: char, color: Color) {
        self.draw_char(x, y, c, color)
    }

    fn sprite(&self, index: usize) -> &Sprite {
        &self.sprites[index]
    }
    fn sprite_mut(&mut self, index: usize) -> &mut Sprite {
        self.sprite_count = self.sprite_count.max(index.saturating_add(1)).min(self.sprites.len());
        &mut self.sprites[index]
    }
}

impl Gfx {
    /// Initializes the graphics system with a specific resolution and shared memory banks.
    pub fn new(w: usize, h: usize, glyph_banks: Arc<dyn GlyphBankPoolAccess>) -> Self {
        const EMPTY_GLYPH: Glyph = Glyph { glyph_id: 0, palette_id: 0 };

        const EMPTY_SPRITE: Sprite = Sprite {
            glyph: EMPTY_GLYPH,
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 4,
        };

        let len = w * h;
        Self {
            w,
            h,
            front: vec![0; len],
            back: vec![0; len],
            publication_count: 0,
            capture_publication_identity: false,
            publication_identity: None,
            glyph_banks,
            frame_resources: None,
            frame_background: None,
            tile_raster: TileRaster::default(),
            blend_row: blend_cached_row_scalar,
            sprites: [EMPTY_SPRITE; 512],
            sprite_count: 0,
            layer_buckets: [
                Vec::with_capacity(128),
                Vec::with_capacity(128),
                Vec::with_capacity(128),
                Vec::with_capacity(128),
            ],
        }
    }

    /// Install a host-provided row blender before composing frames.
    pub fn set_blend_row(&mut self, blend: fn(&mut [u32], &[u32])) {
        self.blend_row = blend;
    }

    pub fn size(&self) -> (usize, usize) {
        (self.w, self.h)
    }

    /// The buffer that the host should display (RGBA8888 in RGBA raw order).
    pub fn front_buffer(&self) -> &[u32] {
        &self.front
    }

    pub fn clear(&mut self, color: Color) {
        self.back.fill(color.raw());
    }

    /// Rectangle with blend mode.
    pub fn fill_rect_blend(
        &mut self,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        color: Color,
        mode: BlendMode,
    ) {
        if color.alpha() == 0 {
            return;
        }

        let fw = self.w as i32;
        let fh = self.h as i32;

        let x0 = x.clamp(0, fw);
        let y0 = y.clamp(0, fh);
        let x1 = (x + w).clamp(0, fw);
        let y1 = (y + h).clamp(0, fh);

        let src = color.raw();

        for yy in y0..y1 {
            let row = (yy as usize) * self.w;
            for xx in x0..x1 {
                let idx = row + (xx as usize);
                let dst = self.back[idx];
                self.back[idx] = blend_rgba8888(dst, src, mode);
            }
        }
    }

    /// Convenience: normal rectangle (no blend).
    pub fn fill_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color) {
        self.fill_rect_blend(x, y, w, h, color, BlendMode::None);
    }

    /// Draws a single pixel.
    pub fn draw_pixel(&mut self, x: i32, y: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }
        if x >= 0 && x < self.w as i32 && y >= 0 && y < self.h as i32 {
            self.back[y as usize * self.w + x as usize] = color.raw();
        }
    }

    /// Draws a line between two points using Bresenham's algorithm.
    pub fn draw_line(&mut self, x0: i32, y0: i32, x1: i32, y1: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        let dx = (x1 - x0).abs();
        let sx = if x0 < x1 { 1 } else { -1 };
        let dy = -(y1 - y0).abs();
        let sy = if y0 < y1 { 1 } else { -1 };
        let mut err = dx + dy;

        let mut x = x0;
        let mut y = y0;

        loop {
            self.draw_pixel(x, y, color);
            if x == x1 && y == y1 {
                break;
            }
            let e2 = 2 * err;
            if e2 >= dy {
                err += dy;
                x += sx;
            }
            if e2 <= dx {
                err += dx;
                y += sy;
            }
        }
    }

    /// Draws a circle outline using Midpoint Circle Algorithm.
    pub fn draw_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        if r < 0 {
            return;
        }
        let mut x = 0;
        let mut y = r;
        let mut d = 3 - 2 * r;
        self.draw_circle_points(xc, yc, x, y, color);
        while y >= x {
            x += 1;
            if d > 0 {
                y -= 1;
                d = d + 4 * (x - y) + 10;
            } else {
                d = d + 4 * x + 6;
            }
            self.draw_circle_points(xc, yc, x, y, color);
        }
    }

    fn draw_circle_points(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color) {
        self.draw_pixel(xc + x, yc + y, color);
        self.draw_pixel(xc - x, yc + y, color);
        self.draw_pixel(xc + x, yc - y, color);
        self.draw_pixel(xc - x, yc - y, color);
        self.draw_pixel(xc + y, yc + x, color);
        self.draw_pixel(xc - y, yc + x, color);
        self.draw_pixel(xc + y, yc - x, color);
        self.draw_pixel(xc - y, yc - x, color);
    }

    /// Draws a filled circle.
    pub fn fill_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        if r < 0 {
            return;
        }
        let mut x = 0;
        let mut y = r;
        let mut d = 3 - 2 * r;
        self.draw_circle_lines(xc, yc, x, y, color);
        while y >= x {
            x += 1;
            if d > 0 {
                y -= 1;
                d = d + 4 * (x - y) + 10;
            } else {
                d = d + 4 * x + 6;
            }
            self.draw_circle_lines(xc, yc, x, y, color);
        }
    }

    fn draw_circle_lines(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color) {
        self.draw_horizontal_line(xc - x, xc + x, yc + y, color);
        self.draw_horizontal_line(xc - x, xc + x, yc - y, color);
        self.draw_horizontal_line(xc - y, xc + y, yc + x, color);
        self.draw_horizontal_line(xc - y, xc + y, yc - x, color);
    }

    /// Draws a disc (filled circle with border).
    pub fn draw_disc(&mut self, x: i32, y: i32, r: i32, border_color: Color, fill_color: Color) {
        self.fill_circle(x, y, r, fill_color);
        self.draw_circle(x, y, r, border_color);
    }

    /// Draws a rectangle outline.
    pub fn draw_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        if w <= 0 || h <= 0 {
            return;
        }
        self.draw_horizontal_line(x, x + w - 1, y, color);
        self.draw_horizontal_line(x, x + w - 1, y + h - 1, color);
        self.draw_vertical_line(x, y, y + h - 1, color);
        self.draw_vertical_line(x + w - 1, y, y + h - 1, color);
    }

    /// Draws a square (filled rectangle with border).
    pub fn draw_square(
        &mut self,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        border_color: Color,
        fill_color: Color,
    ) {
        self.fill_rect(x, y, w, h, fill_color);
        self.draw_rect(x, y, w, h, border_color);
    }

    fn draw_horizontal_line(&mut self, x0: i32, x1: i32, y: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        if y < 0 || y >= self.h as i32 {
            return;
        }
        let start = x0.max(0);
        let end = x1.min(self.w as i32 - 1);
        if start > end {
            return;
        }
        for x in start..=end {
            self.back[y as usize * self.w + x as usize] = color.raw();
        }
    }

    fn draw_vertical_line(&mut self, x: i32, y0: i32, y1: i32, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        if x < 0 || x >= self.w as i32 {
            return;
        }
        let start = y0.max(0);
        let end = y1.min(self.h as i32 - 1);
        if start > end {
            return;
        }
        for y in start..=end {
            self.back[y as usize * self.w + x as usize] = color.raw();
        }
    }

    /// Double buffer swap (O(1), no pixel copying).
    /// Typically called by the Host when it's time to display the finished frame.
    pub fn present(&mut self) {
        std::mem::swap(&mut self.front, &mut self.back);
        self.publication_count = self.publication_count.wrapping_add(1);
        self.publication_identity = None;
    }

    /// Opt in to identity metadata for subsequent Hardware submission swaps.
    pub fn set_publication_identity_capture(&mut self, enabled: bool) {
        self.capture_publication_identity = enabled;
        self.publication_identity = None;
    }

    pub fn publication_identity(&self) -> Option<(RenderOwnership, FrameId)> {
        self.publication_identity
    }

    pub(crate) fn present_submission(&mut self, submission: &RenderSubmission) {
        self.present();
        if self.capture_publication_identity
            && submission.is_coherent()
            && submission.ownership.app_mode == submission.app_mode
        {
            self.publication_identity = Some((submission.ownership, submission.frame_id));
        }
    }

    pub fn publication_count(&self) -> u64 {
        self.publication_count
    }

    pub fn load_frame_sprites(&mut self, sprites: &[Sprite]) {
        self.sprite_count = sprites.len().min(self.sprites.len());
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| {
            c.packet_sprites += sprites.len() as u64;
            c.loaded_sprites += self.sprite_count as u64;
        });
        for (index, sprite) in sprites.iter().copied().take(self.sprites.len()).enumerate() {
            self.sprites[index] = Sprite { active: true, ..sprite };
        }
        for sprite in self.sprites.iter_mut().skip(self.sprite_count) {
            sprite.active = false;
        }
    }

    /// The main rendering pipeline.
    ///
    /// This method composes the final frame by rasterizing layers and sprites in the
    /// correct priority order into the back buffer.
    /// Follows the hardware model where layers and sprites are composed every frame.
    pub fn render_without_tilemap_bank_frame(&mut self) {
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::begin_sprite_frame(self.w, self.h);
        if let Some(color) = self.frame_background {
            self.back.fill(color.raw());
        }
        self.populate_layer_buckets();
        for bucket in &self.layer_buckets {
            Self::draw_bucket_on_buffer(
                RenderTarget { back: &mut self.back, screen_w: self.w, screen_h: self.h },
                bucket,
                &self.sprites,
                &*self.glyph_banks,
                self.frame_resources.as_ref(),
                self.tile_raster.prepare,
            );
        }
    }

    /// Select independent raster factors for controlled replays.
    #[cfg(feature = "raster-measure")]
    pub fn set_tile_raster(&mut self, raster: TileRaster) {
        self.tile_raster = raster;
    }

    /// Composes the world from the viewport cache using resolver copy requests.
    ///
    /// This is the cache-backed world path accepted by DEC-0013. The canonical tilemap
    /// is not consulted here; the renderer only consumes prepared cache materialization
    /// plus sprite state.
    pub fn render_from_tilemap_cache(
        &mut self,
        cache: &TilemapViewportCache,
        update: &ResolverUpdate,
        resolved_glyph_slots: &[usize; 4],
    ) {
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::begin_sprite_frame(self.w, self.h);
        self.back.fill(self.frame_background.unwrap_or(Color::BLACK).raw());
        self.populate_layer_buckets();

        for (layer_index, glyph_slot) in
            resolved_glyph_slots.iter().enumerate().take(cache.layers.len())
        {
            Self::draw_bucket_on_buffer(
                RenderTarget { back: &mut self.back, screen_w: self.w, screen_h: self.h },
                &self.layer_buckets[layer_index],
                &self.sprites,
                &*self.glyph_banks,
                self.frame_resources.as_ref(),
                self.tile_raster.prepare,
            );
            Self::draw_cache_layer_to_buffer(
                RenderTarget { back: &mut self.back, screen_w: self.w, screen_h: self.h },
                cache,
                &update.copy_requests[layer_index],
                *glyph_slot,
                &*self.glyph_banks,
                self.frame_resources.as_ref(),
                TileRasterExecution { raster: self.tile_raster, blend_row: self.blend_row },
            );
        }
    }

    pub fn render_game2d_frame_packet(&mut self, packet: &Game2DFramePacket) {
        self.set_frame_background(packet.composer.hud.background);
        let sprites: Vec<Sprite> = packet
            .composer
            .sprites
            .iter()
            .map(|sprite| Sprite {
                glyph: Glyph {
                    glyph_id: sprite.glyph_id as u16,
                    palette_id: sprite.palette_id as u8,
                },
                x: sprite.x,
                y: sprite.y,
                layer: sprite.layer as u8,
                bank_id: sprite.bank_id as u8,
                active: true,
                flip_x: sprite.flip_x,
                flip_y: sprite.flip_y,
                priority: sprite.priority as u8,
            })
            .collect();
        self.load_frame_sprites(&sprites);
        self.render_without_tilemap_bank_frame();

        self.apply_hud_commands(&packet.composer.hud);
        self.apply_gfx2d_commands(&packet.gfx2d);
    }

    pub fn apply_hud_commands(&mut self, hud: &prometeu_hal::HudPacket) {
        for command in &hud.commands {
            if let prometeu_hal::HudCommand::Glyph { bank_id, glyph_id, palette_id, x, y } =
                *command
            {
                let sprite = Sprite {
                    glyph: Glyph { glyph_id, palette_id },
                    x,
                    y,
                    bank_id,
                    layer: 0,
                    active: true,
                    flip_x: false,
                    flip_y: false,
                    priority: 0,
                };
                let mut draw = |bank: &GlyphBank| {
                    Self::draw_sprite_pixel_by_pixel(
                        &mut self.back,
                        self.w,
                        self.h,
                        &sprite,
                        bank,
                        self.tile_raster.prepare,
                    );
                };
                if let Some(resources) = &self.frame_resources {
                    resources.with_hud_glyph(usize::from(bank_id), draw);
                } else if let Some(bank) = self.glyph_banks.glyph_bank_slot(usize::from(bank_id)) {
                    draw(&bank);
                }
            }
        }
    }

    pub fn set_frame_background(&mut self, background: Option<Color>) {
        self.frame_background = background;
    }

    pub fn render_shell_ui_frame_packet(&mut self, packet: &ShellUiFramePacket) {
        for command in &packet.commands {
            self.apply_gfxui_command(command);
        }
    }

    pub fn apply_gfx2d_commands(&mut self, commands: &[Gfx2dCommand]) {
        for command in commands {
            self.apply_gfx2d_command(command);
        }
    }

    fn apply_gfx2d_command(&mut self, command: &Gfx2dCommand) {
        match command {
            Gfx2dCommand::Clear { color } => self.clear(*color),
            Gfx2dCommand::FillRect { rect, color } => {
                self.fill_rect(rect.x, rect.y, rect.w, rect.h, *color);
            }
            Gfx2dCommand::DrawLine { x0, y0, x1, y1, color } => {
                self.draw_line(*x0, *y0, *x1, *y1, *color);
            }
            Gfx2dCommand::DrawCircle { x, y, radius, color } => {
                self.draw_circle(*x, *y, *radius, *color);
            }
            Gfx2dCommand::DrawDisc { x, y, radius, border_color, fill_color } => {
                self.draw_disc(*x, *y, *radius, *border_color, *fill_color);
            }
            Gfx2dCommand::DrawSquare { rect, border_color, fill_color } => {
                self.draw_square(rect.x, rect.y, rect.w, rect.h, *border_color, *fill_color);
            }
            Gfx2dCommand::DrawText { x, y, text, color } => {
                self.draw_text(*x, *y, text, *color);
            }
        }
    }

    fn apply_gfxui_command(&mut self, command: &GfxUiCommand) {
        match command {
            GfxUiCommand::Clear { color } => self.clear(*color),
            GfxUiCommand::FillRect { rect, color } => {
                self.fill_rect(rect.x, rect.y, rect.w, rect.h, *color);
            }
            GfxUiCommand::DrawLine { x0, y0, x1, y1, color } => {
                self.draw_line(*x0, *y0, *x1, *y1, *color);
            }
            GfxUiCommand::DrawCircle { x, y, radius, color } => {
                self.draw_circle(*x, *y, *radius, *color);
            }
            GfxUiCommand::DrawDisc { x, y, radius, border_color, fill_color } => {
                self.draw_disc(*x, *y, *radius, *border_color, *fill_color);
            }
            GfxUiCommand::DrawSquare { rect, border_color, fill_color } => {
                self.draw_square(rect.x, rect.y, rect.w, rect.h, *border_color, *fill_color);
            }
            GfxUiCommand::DrawText { x, y, text, color } => {
                self.draw_text(*x, *y, text, *color);
            }
        }
    }

    fn populate_layer_buckets(&mut self) {
        for bucket in self.layer_buckets.iter_mut() {
            bucket.clear();
        }

        for (idx, sprite) in self.sprites.iter().take(self.sprite_count).enumerate() {
            if sprite.active && (sprite.layer as usize) < self.layer_buckets.len() {
                self.layer_buckets[sprite.layer as usize].push(idx);
            }
        }

        for bucket in self.layer_buckets.iter_mut() {
            bucket.sort_by_key(|&idx| self.sprites[idx].priority);
        }
    }

    fn draw_cache_layer_to_buffer(
        mut target: RenderTarget<'_>,
        cache: &TilemapViewportCache,
        request: &LayerCopyRequest,
        glyph_slot: usize,
        glyph_banks: &dyn GlyphBankPoolAccess,
        resources: Option<&GraphicsResourceHandle>,
        execution: TileRasterExecution,
    ) {
        let TileRasterExecution { raster, blend_row } = execution;
        let screen_w = target.screen_w;
        let screen_h = target.screen_h;
        let layer_cache = &cache.layers[request.layer_index];
        if !layer_cache.valid {
            return;
        }
        #[cfg(feature = "raster-diagnostics")]
        {
            crate::raster_diagnostics::set_layer(request.layer_index);
            let size = request.tile_size as u64;
            crate::raster_diagnostics::layer(|c| {
                c.candidate_pixels +=
                    layer_cache.width() as u64 * layer_cache.height() as u64 * size * size;
            });
        }

        let drawn = Self::read_glyph(glyph_banks, resources, glyph_slot, |bank| {
            // Classify once per layer, using the captured bank and each effective palette.
            // No map/slot keyed retention can carry eligibility across a bank replacement.
            let size = request.tile_size as usize;
            if let Some(kind) = bank.specialization {
                assert!(
                    kind == prometeu_hal::glyph_bank::GlyphSpecialization::Tilemap
                        && bank.tile_size == request.tile_size,
                    "TILEMAP composition fatal: incompatible glyph bank"
                );
            }
            let glyphs = bank.glyphs.len();
            // Unknown / general / uniform opaque. Allocate a palette's table only if
            // this layer actually references it; classify a glyph only on first use.
            let mut uniform: Vec<Vec<Option<Option<u32>>>> =
                if raster.fill { vec![Vec::new(); bank.palettes.len()] } else { Vec::new() };
            let mut rows = TileRowCache::default();
            let tile_size_px = request.tile_size as i64;
            for cache_y in 0..layer_cache.height() {
                let screen_tile_y = cache_y as i64 * tile_size_px - request.source_offset_y_px;
                if screen_tile_y >= screen_h as i64 || screen_tile_y + tile_size_px <= 0 {
                    continue;
                }

                for cache_x in 0..layer_cache.width() {
                    let screen_tile_x = cache_x as i64 * tile_size_px - request.source_offset_x_px;
                    if screen_tile_x >= screen_w as i64 || screen_tile_x + tile_size_px <= 0 {
                        continue;
                    }

                    let entry = layer_cache.entry(cache_x, cache_y);
                    if !entry.active {
                        continue;
                    }

                    if bank.specialization.is_some()
                        && bank.glyph_dimensions(entry.glyph_id).is_none()
                    {
                        panic!("TILEMAP composition fatal: missing glyph {}", entry.glyph_id);
                    }
                    let color = uniform.get_mut(entry.palette_id as usize).and_then(|table| {
                        if table.is_empty() {
                            table.resize(glyphs, None);
                        }
                        let state = table.get_mut(entry.glyph_id as usize)?;
                        if let Some(result) = *state {
                            return result;
                        }
                        let palette = &bank.palettes[entry.palette_id as usize];
                        let first =
                            palette.get(bank.get_pixel_index(entry.glyph_id, 0, 0) as usize);
                        let result = first.filter(|first| first.alpha() == 255).and_then(|first| {
                            (0..size)
                                .all(|y| {
                                    (0..size).all(|x| {
                                        palette
                                                .get(bank.get_pixel_index(entry.glyph_id, x, y)
                                                    as usize)
                                                == Some(first)
                                    })
                                })
                                .then_some(first.raw())
                        });
                        *state = Some(result);
                        result
                    });
                    let tile = CachedTileDraw {
                        // Culling leaves -tile_size < local < screen extent;
                        // only these small local coordinates enter the pixel loop.
                        x: i32::try_from(screen_tile_x).expect("visible tile x must fit Int32"),
                        y: i32::try_from(screen_tile_y).expect("visible tile y must fit Int32"),
                        entry,
                        bank,
                        tile_size: request.tile_size,
                    };
                    let cached = color.is_none()
                        && raster.prepare
                        && !raster.clip
                        && rows.draw(&mut target, tile, blend_row);
                    #[cfg(feature = "raster-diagnostics")]
                    {
                        let side = size as i64;
                        let x0 = (-screen_tile_x).clamp(0, side);
                        let x1 = (screen_w as i64 - screen_tile_x).clamp(0, side);
                        let y0 = (-screen_tile_y).clamp(0, side);
                        let y1 = (screen_h as i64 - screen_tile_y).clamp(0, side);
                        let area = (x1 - x0) as u64 * (y1 - y0) as u64;
                        crate::raster_diagnostics::layer(|c| {
                            if cached {
                                c.cache_examined += area;
                            } else if color.is_some() {
                                c.fill_tiles += 1;
                                c.fill_examined += area;
                                c.fill_writes += area;
                            } else {
                                c.indexed_tiles += 1;
                                c.indexed_examined += area;
                            }
                        });
                    }
                    if cached {
                        continue;
                    }
                    #[cfg(feature = "raster-diagnostics")]
                    crate::raster_diagnostics::update(|c| c.non_cache_tiles += 1);
                    Self::draw_cached_tile_variant(&mut target, tile, raster, color);
                }
            }
        });
        if drawn.is_none() {
            panic!(
                "TILEMAP composition fatal: resolved glyph slot {} for layer {} is not resident",
                glyph_slot, request.layer_index
            );
        }
    }

    fn draw_cached_tile_variant(
        target: &mut RenderTarget<'_>,
        tile: CachedTileDraw<'_>,
        raster: TileRaster,
        fill: Option<u32>,
    ) {
        if !raster.clip && fill.is_none() {
            if raster.prepare {
                Self::draw_prepared_tile(target, tile);
            } else {
                Self::draw_cached_tile_pixels(target, tile);
            }
            return;
        }
        let size = tile.tile_size as usize;
        let x0 = (-i64::from(tile.x)).max(0).min(size as i64) as usize;
        let y0 = (-i64::from(tile.y)).max(0).min(size as i64) as usize;
        let x1 = (target.screen_w as i64 - i64::from(tile.x)).clamp(0, size as i64) as usize;
        let y1 = (target.screen_h as i64 - i64::from(tile.y)).clamp(0, size as i64) as usize;
        if x0 >= x1 || y0 >= y1 {
            return;
        }
        #[cfg(feature = "raster-diagnostics")]
        if fill.is_none() {
            crate::raster_diagnostics::layer(|c| {
                c.indexed_writes += ((x1 - x0) * (y1 - y0)) as u64
            });
        }
        for y in y0..y1 {
            let dst = (i64::from(tile.y) + y as i64) as usize * target.screen_w
                + (i64::from(tile.x) + x0 as i64) as usize;
            if let Some(color) = fill {
                target.back[dst..dst + x1 - x0].fill(color);
                continue;
            }
            let fy = if tile.entry.flip_y() { size - 1 - y } else { y };
            for x in x0..x1 {
                let fx = if tile.entry.flip_x() { size - 1 - x } else { x };
                let index = tile.bank.get_pixel_index(tile.entry.glyph_id, fx, fy);
                let color = tile.bank.resolve_color(tile.entry.palette_id,index).unwrap_or_else(||
                    panic!("TILEMAP composition fatal: palette_id {} is not resident for glyph asset {}", tile.entry.palette_id,tile.entry.glyph_asset_id));
                let pixel = &mut target.back[dst + x - x0];
                *pixel = source_over(*pixel, color.raw());
            }
        }
    }

    fn draw_prepared_tile(target: &mut RenderTarget<'_>, tile: CachedTileDraw<'_>) {
        let bank = tile.bank;
        let size = tile.tile_size as usize;
        let Some(glyph) = bank.glyphs.get(tile.entry.glyph_id as usize) else {
            Self::draw_cached_tile_pixels(target, tile);
            return;
        };
        if glyph.width as usize != size || glyph.height as usize != size {
            Self::draw_cached_tile_pixels(target, tile);
            return;
        }
        let palette = bank.palettes.get(usize::from(tile.entry.palette_id)).unwrap_or_else(|| {
            panic!(
                "TILEMAP composition fatal: palette_id {} is not resident for glyph asset {}",
                tile.entry.palette_id, tile.entry.glyph_asset_id
            )
        });
        let x0 = (-i64::from(tile.x)).clamp(0, size as i64) as usize;
        let x1 = (target.screen_w as i64 - i64::from(tile.x)).clamp(0, size as i64) as usize;
        let y0 = (-i64::from(tile.y)).clamp(0, size as i64) as usize;
        let y1 = (target.screen_h as i64 - i64::from(tile.y)).clamp(0, size as i64) as usize;
        if x0 >= x1 {
            return;
        }
        let start_x = (i64::from(tile.x) + x0 as i64) as usize;
        for y in y0..y1 {
            let fy = if tile.entry.flip_y() { size - 1 - y } else { y };
            let start = fy * size;
            let dst = (i64::from(tile.y) + y as i64) as usize * target.screen_w + start_x;
            let dest = &mut target.back[dst..dst + x1 - x0];
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::layer(|c| c.indexed_writes += dest.len() as u64);
            if tile.entry.flip_x() {
                let src = &glyph.pixels[start + size - x1..start + size - x0];
                Self::write_indexed_row(dest, src.iter().rev(), palette);
            } else {
                let src = &glyph.pixels[start + x0..start + x1];
                Self::write_indexed_row(dest, src.iter(), palette);
            }
        }
    }

    fn write_indexed_row<'a>(
        dest: &mut [u32],
        indices: impl Iterator<Item = &'a u8>,
        palette: &[Color; 24],
    ) {
        for (pixel, &index) in dest.iter_mut().zip(indices) {
            let color = palette[usize::from(index)];
            *pixel = source_over(*pixel, color.raw());
        }
    }

    fn draw_cached_tile_pixels(target: &mut RenderTarget<'_>, tile: CachedTileDraw<'_>) {
        let size = tile.tile_size as usize;

        for local_y in 0..size {
            let world_y = tile.y + local_y as i32;
            if world_y < 0 || world_y >= target.screen_h as i32 {
                continue;
            }

            for local_x in 0..size {
                let world_x = tile.x + local_x as i32;
                if world_x < 0 || world_x >= target.screen_w as i32 {
                    continue;
                }

                let fetch_x = if tile.entry.flip_x() { size - 1 - local_x } else { local_x };
                let fetch_y = if tile.entry.flip_y() { size - 1 - local_y } else { local_y };
                let px_index = tile.bank.get_pixel_index(tile.entry.glyph_id, fetch_x, fetch_y);
                let color = tile.bank.resolve_color(tile.entry.palette_id, px_index).unwrap_or_else(
                    || {
                        panic!(
                            "TILEMAP composition fatal: palette_id {} is not resident for glyph asset {}",
                            tile.entry.palette_id, tile.entry.glyph_asset_id
                        )
                    },
                );
                if color.alpha() == 0 {
                    continue;
                }

                #[cfg(feature = "raster-diagnostics")]
                crate::raster_diagnostics::layer(|c| c.indexed_writes += 1);
                let pixel = &mut target.back[world_y as usize * target.screen_w + world_x as usize];
                *pixel = source_over(*pixel, color.raw());
            }
        }
    }

    pub(crate) fn with_frame_resources<R>(
        &mut self,
        resources: Option<&GraphicsResourceHandle>,
        draw: impl FnOnce(&mut Self) -> R,
    ) -> R {
        let previous = std::mem::replace(&mut self.frame_resources, resources.cloned());
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| draw(self)));
        self.frame_resources = previous;
        match result {
            Ok(value) => value,
            Err(panic) => std::panic::resume_unwind(panic),
        }
    }

    fn read_glyph<R>(
        live: &dyn GlyphBankPoolAccess,
        resources: Option<&GraphicsResourceHandle>,
        slot: usize,
        read: impl FnOnce(&GlyphBank) -> R,
    ) -> Option<R> {
        if let Some(resources) = resources {
            resources.with_glyph(slot, read)
        } else {
            live.glyph_bank_slot(slot).as_deref().map(read)
        }
    }

    fn draw_bucket_on_buffer(
        target: RenderTarget<'_>,
        bucket: &[usize],
        sprites: &[Sprite],
        glyph_banks: &dyn GlyphBankPoolAccess,
        resources: Option<&GraphicsResourceHandle>,
        prepare: bool,
    ) {
        for &idx in bucket {
            let s = &sprites[idx];
            let bank_id = s.bank_id as usize;
            #[cfg(feature = "raster-diagnostics")]
            crate::raster_diagnostics::update(|c| c.sprite_attempts += 1);
            let result = Self::read_glyph(glyph_banks, resources, bank_id, |bank| {
                #[cfg(feature = "raster-diagnostics")]
                Self::observe_sprite(s, bank, target.screen_w, target.screen_h, prepare);
                Self::draw_sprite_pixel_by_pixel(
                    target.back,
                    target.screen_w,
                    target.screen_h,
                    s,
                    bank,
                    prepare,
                );
            });
            #[cfg(feature = "raster-diagnostics")]
            if result.is_none() {
                crate::raster_diagnostics::update(|c| c.sprite_missing_bank += 1);
            }
            #[cfg(not(feature = "raster-diagnostics"))]
            let _ = result;
        }
    }

    #[cfg(feature = "raster-diagnostics")]
    fn observe_sprite(
        sprite: &Sprite,
        bank: &GlyphBank,
        screen_w: usize,
        screen_h: usize,
        prepare: bool,
    ) {
        let Some((width, height)) = bank.glyph_dimensions(sprite.glyph.glyph_id) else {
            crate::raster_diagnostics::update(|c| c.sprite_missing_glyph += 1);
            return;
        };
        let left = sprite.x.max(0);
        let top = sprite.y.max(0);
        let right = sprite.x.saturating_add(width as i32).min(screen_w as i32);
        let bottom = sprite.y.saturating_add(height as i32).min(screen_h as i32);
        crate::raster_diagnostics::update(|c| c.sprite_candidates += (width * height) as u64);
        if left >= right || top >= bottom {
            return;
        }
        crate::raster_diagnostics::update(|c| {
            c.sprite_visible += 1;
            c.sprite_examined += ((right - left) as u64) * ((bottom - top) as u64);
        });
        for y in top..bottom {
            for x in left..right {
                let lx = (x - sprite.x) as usize;
                let ly = (y - sprite.y) as usize;
                let sx = if sprite.flip_x { width - 1 - lx } else { lx };
                let sy = if sprite.flip_y { height - 1 - ly } else { ly };
                let index = bank.get_pixel_index(sprite.glyph.glyph_id, sx, sy);
                let Some(color) = bank.resolve_color(sprite.glyph.palette_id, index) else {
                    crate::raster_diagnostics::update(|c| c.sprite_unknown_alpha += 1);
                    continue;
                };
                let nontransparent = color.alpha() != 0;
                let writes = prepare || nontransparent;
                crate::raster_diagnostics::update(|c| {
                    c.sprite_nontransparent += u64::from(nontransparent);
                    c.sprite_writes += u64::from(writes);
                });
                if writes {
                    crate::raster_diagnostics::sprite_write(y as usize * screen_w + x as usize);
                }
            }
        }
    }

    fn draw_sprite_pixel_by_pixel(
        back: &mut [u32],
        screen_w: usize,
        screen_h: usize,
        sprite: &Sprite,
        bank: &GlyphBank,
        prepare: bool,
    ) {
        let Some((width, height)) = bank.glyph_dimensions(sprite.glyph.glyph_id) else { return };
        let start_x = sprite.x.max(0);
        let start_y = sprite.y.max(0);
        let end_x = sprite.x.saturating_add(width as i32).min(screen_w as i32);
        let end_y = sprite.y.saturating_add(height as i32).min(screen_h as i32);
        if start_x >= end_x || start_y >= end_y {
            return;
        }

        if prepare {
            let glyph = &bank.glyphs[sprite.glyph.glyph_id as usize];
            let palette =
                bank.palettes.get(usize::from(sprite.glyph.palette_id)).unwrap_or_else(|| {
                    panic!(
                        "SPRITE composition fatal: palette_id {} is not resident for glyph bank {}",
                        sprite.glyph.palette_id, sprite.bank_id
                    )
                });
            let left = (start_x - sprite.x) as usize;
            let right = (end_x - sprite.x) as usize;
            for y in start_y..end_y {
                let local_y = (y - sprite.y) as usize;
                let source_y = if sprite.flip_y { height - 1 - local_y } else { local_y };
                let source = source_y * width;
                let dest = y as usize * screen_w + start_x as usize;
                let dest = &mut back[dest..dest + right - left];
                if sprite.flip_x {
                    let indices = &glyph.pixels[source + width - right..source + width - left];
                    Self::write_indexed_row(dest, indices.iter().rev(), palette);
                } else {
                    let indices = &glyph.pixels[source + left..source + right];
                    Self::write_indexed_row(dest, indices.iter(), palette);
                }
            }
            return;
        }
        // A tile extending outside its sheet uses the scalar reader's index-zero fallback.
        for world_y in start_y..end_y {
            for world_x in start_x..end_x {
                let local_x = (world_x - sprite.x) as usize;
                let local_y = (world_y - sprite.y) as usize;

                let fetch_x = if sprite.flip_x { width - 1 - local_x } else { local_x };
                let fetch_y = if sprite.flip_y { height - 1 - local_y } else { local_y };

                let px_index = bank.get_pixel_index(sprite.glyph.glyph_id, fetch_x, fetch_y);
                let color = bank.resolve_color(sprite.glyph.palette_id, px_index).unwrap_or_else(
                    || {
                        panic!(
                            "SPRITE composition fatal: palette_id {} is not resident for glyph bank {}",
                            sprite.glyph.palette_id, sprite.bank_id
                        )
                    },
                );
                if color.alpha() == 0 {
                    continue;
                }

                let pixel = &mut back[world_y as usize * screen_w + world_x as usize];
                *pixel = source_over(*pixel, color.raw());
            }
        }
    }

    pub fn draw_text(&mut self, x: i32, y: i32, text: &str, color: Color) {
        let mut cx = x;
        let mut cy = y;

        for c in text.chars() {
            match c {
                '\n' => {
                    cx = x;
                    cy += HW_FONT_ADVANCE_Y as i32;
                }
                '\r' => {}
                '\t' => {
                    cx += (HW_FONT_ADVANCE_X * 4) as i32;
                }
                _ => {
                    self.draw_char(cx, cy, c, color);
                    cx += HW_FONT_ADVANCE_X as i32;
                }
            }
        }
    }

    fn draw_char(&mut self, x: i32, y: i32, c: char, color: Color) {
        if color.alpha() == 0 {
            return;
        }

        let screen_w = self.w as i32;
        let screen_h = self.h as i32;

        let glyph_w = HW_FONT_WIDTH as i32;
        let glyph_h = HW_FONT_HEIGHT as i32;

        if x >= screen_w || y >= screen_h || x + glyph_w <= 0 || y + glyph_h <= 0 {
            return;
        }

        let glyph = glyph_for_char(c);
        let raw = color.raw();

        let row_start = (-y).clamp(0, glyph_h) as usize;
        let row_end = (screen_h - y).clamp(0, glyph_h) as usize;

        let col_start = (-x).clamp(0, glyph_w) as usize;
        let col_end = (screen_w - x).clamp(0, glyph_w) as usize;

        for (row_idx, _) in glyph.iter().enumerate().take(row_end).skip(row_start) {
            let row = glyph[row_idx];
            let py = (y + row_idx as i32) as usize;
            let base = py * self.w;

            for col_idx in col_start..col_end {
                let bit = HW_FONT_WIDTH - 1 - col_idx;

                if ((row >> bit) & 1) != 0 {
                    let px = (x + col_idx as i32) as usize;
                    self.back[base + px] = raw;
                }
            }
        }
    }
}

/// Canonical source-over blending for equally sized RGBA rows.
pub fn blend_cached_row_scalar(dst: &mut [u32], src: &[u32]) {
    assert_eq!(dst.len(), src.len());
    for (d, &s) in dst.iter_mut().zip(src) {
        *d = source_over(*d, s);
    }
}

/// Exercise the production indexed-row writer in an isolated measurement.
#[cfg(feature = "raster-measure")]
pub fn measure_indexed_row(dst: &mut [u32], indices: &[u8], palette: &[Color; 24], reverse: bool) {
    assert_eq!(dst.len(), indices.len());
    if reverse {
        Gfx::write_indexed_row(dst, indices.iter().rev(), palette);
    } else {
        Gfx::write_indexed_row(dst, indices.iter(), palette);
    }
}

/// Feature-gated fixture that exercises the real per-layer row cache.
#[cfg(feature = "raster-measure")]
pub mod row_probe {
    use super::*;
    use prometeu_hal::glyph_bank::TileSize;

    pub fn bank(size: TileSize, pattern: &str) -> Arc<GlyphBank> {
        let n = size as usize;
        let mut bank = GlyphBank::new(size, n * 64, n);
        bank.palettes[0][0] = Color::rgba(30, 60, 90, 0);
        bank.palettes[0][1] = Color::rgba(180, 90, 30, 255);
        bank.palettes[0][2] = Color::rgba(40, 100, 200, 128);
        for glyph in &mut bank.glyphs {
            for (i, pixel) in glyph.pixels.iter_mut().enumerate() {
                *pixel = match pattern {
                    "transparent" => 0,
                    "opaque" => 1,
                    "mixed" => (i % 3) as u8,
                    _ => panic!("pattern"),
                };
            }
        }
        Arc::new(bank)
    }
    pub struct Probe {
        bank: Arc<GlyphBank>,
        cache: TileRowCache,
        pixels: Vec<u32>,
        size: TileSize,
        scenario: String,
    }
    impl Probe {
        pub fn new(bank: Arc<GlyphBank>, scenario: &str) -> Self {
            let size = bank.tile_size;
            let mut probe = Self {
                bank,
                cache: TileRowCache::default(),
                pixels: vec![Color::rgba(12, 30, 50, 180).raw(); size as usize * size as usize],
                size,
                scenario: scenario.into(),
            };
            match scenario {
                "cold" | "custom" => {}
                "miss" => {
                    probe.draw_key(1, false);
                }
                "collision" | "prepare" => {
                    probe.draw_key(0, false);
                }
                "hit" | "visible" => {
                    probe.draw_key(0, false);
                    probe.draw_key(0, false);
                }
                "bypass" => {
                    for id in 0..64 {
                        probe.draw_key(id, false);
                    }
                }
                _ => panic!("scenario"),
            }
            probe
        }
        fn draw_key(&mut self, id: u16, visible: bool) -> bool {
            let n = self.size as usize;
            self.draw_at(id, if visible { 0 } else { n as i32 }, 0, false, false)
        }
        pub fn draw_at(&mut self, id: u16, x: i32, y: i32, flip_x: bool, flip_y: bool) -> bool {
            let n = self.size as usize;
            let entry = CachedTileEntry {
                active: true,
                glyph_id: id,
                palette_id: 0,
                flags: u8::from(flip_x) | (u8::from(flip_y) << 1),
                glyph_asset_id: 0,
            };
            let tile = CachedTileDraw { x, y, entry, bank: &self.bank, tile_size: self.size };
            let mut target = RenderTarget { back: &mut self.pixels, screen_w: n, screen_h: n };
            self.cache.draw(&mut target, tile, blend_cached_row_scalar)
        }
        pub fn draw(&mut self) -> bool {
            let (id, visible) = match self.scenario.as_str() {
                "miss" => (0, false),
                "collision" => (32, false),
                "visible" => (0, true),
                _ => (0, false),
            };
            self.draw_key(id, visible)
        }
        pub fn pixels(&self) -> &[u32] {
            &self.pixels
        }
    }
}

// Straight RGBA source-over, retaining destination alpha for subsequent layers.
fn source_over(dst: u32, src: u32) -> u32 {
    let (sr, sg, sb, sa) = unpack_rgba8888(src);
    if sa == 0 {
        return dst;
    }
    if sa == 255 {
        return src;
    }
    let (dr, dg, db, da) = unpack_rgba8888(dst);
    let sa = u32::from(sa);
    let da = u32::from(da);
    let alpha = sa * 255 + da * (255 - sa);
    let channel = |s: u8, d: u8| {
        ((u32::from(s) * sa * 255 + u32::from(d) * da * (255 - sa) + alpha / 2) / alpha) as u8
    };
    pack_rgba8888(channel(sr, dr), channel(sg, dg), channel(sb, db), ((alpha + 127) / 255) as u8)
}

fn blend_rgba8888(dst: u32, src: u32, mode: BlendMode) -> u32 {
    match mode {
        BlendMode::None => src,

        BlendMode::Half => {
            let (dr, dg, db, da) = unpack_rgba8888(dst);
            let (sr, sg, sb, sa) = unpack_rgba8888(src);
            let r = ((dr as u16 + sr as u16) >> 1) as u8;
            let g = ((dg as u16 + sg as u16) >> 1) as u8;
            let b = ((db as u16 + sb as u16) >> 1) as u8;
            let a = ((da as u16 + sa as u16) >> 1) as u8;
            pack_rgba8888(r, g, b, a)
        }

        BlendMode::HalfPlus => {
            let (dr, dg, db, da) = unpack_rgba8888(dst);
            let (sr, sg, sb, sa) = unpack_rgba8888(src);

            let r = (dr as u16 + ((sr as u16) >> 1)).min(255) as u8;
            let g = (dg as u16 + ((sg as u16) >> 1)).min(255) as u8;
            let b = (db as u16 + ((sb as u16) >> 1)).min(255) as u8;
            let a = (da as u16 + ((sa as u16) >> 1)).min(255) as u8;

            pack_rgba8888(r, g, b, a)
        }

        BlendMode::HalfMinus => {
            let (dr, dg, db, da) = unpack_rgba8888(dst);
            let (sr, sg, sb, sa) = unpack_rgba8888(src);

            let r = (dr as i16 - ((sr as i16) >> 1)).max(0) as u8;
            let g = (dg as i16 - ((sg as i16) >> 1)).max(0) as u8;
            let b = (db as i16 - ((sb as i16) >> 1)).max(0) as u8;
            let a = (da as i16 - ((sa as i16) >> 1)).max(0) as u8;

            pack_rgba8888(r, g, b, a)
        }

        BlendMode::Full => {
            let (dr, dg, db, da) = unpack_rgba8888(dst);
            let (sr, sg, sb, sa) = unpack_rgba8888(src);

            let r = (dr as u16 + sr as u16).min(255) as u8;
            let g = (dg as u16 + sg as u16).min(255) as u8;
            let b = (db as u16 + sb as u16).min(255) as u8;
            let a = (da as u16 + sa as u16).min(255) as u8;

            pack_rgba8888(r, g, b, a)
        }
    }
}

fn unpack_rgba8888(px: u32) -> (u8, u8, u8, u8) {
    Color::unpack_to_native(px)
}

fn pack_rgba8888(r: u8, g: u8, b: u8, a: u8) -> u32 {
    Color::pack_from_native(r, g, b, a)
}

#[cfg(test)]
mod tests {
    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn indexed_scalar_diagnostics_exclude_transparent_assignments() {
        use super::*;
        use prometeu_hal::glyph_bank::TileSize;
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palettes[0][0] = Color::rgba(0, 0, 0, 0);
        bank.palettes[0][1] = Color::WHITE;
        for (i, p) in bank.glyphs[0].pixels.iter_mut().enumerate() {
            *p = (i % 2) as u8;
        }
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };
        let tile = CachedTileDraw { x: 0, y: 0, entry, bank: &bank, tile_size: TileSize::Size8 };
        let mut pixels = vec![Color::BLUE.raw(); 64];
        let mut target = RenderTarget { back: &mut pixels, screen_w: 8, screen_h: 8 };
        crate::raster_diagnostics::reset();
        Gfx::draw_cached_tile_pixels(&mut target, tile);
        assert_eq!(crate::raster_diagnostics::snapshot().layers[0].indexed_writes, 32);
        assert_eq!(target.back.iter().filter(|&&p| p == Color::WHITE.raw()).count(), 32);
    }
    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn sprite_diagnostics_distinguish_clipping_overlap_and_transparency() {
        use super::*;
        use crate::memory_banks::{GlyphBankPoolInstaller, MemoryBanks};
        use prometeu_hal::glyph_bank::TileSize;
        let banks = Arc::new(MemoryBanks::new());
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palettes[0][0] = Color::rgba(0, 0, 0, 0);
        bank.palettes[0][1] = Color::WHITE;
        for (i, p) in bank.glyphs[0].pixels.iter_mut().enumerate() {
            *p = (i % 2) as u8;
        }
        banks.install_glyph_bank(0, Arc::new(bank));
        let s = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        let sprites = [
            s,
            s,
            Sprite { x: -4, ..s },
            Sprite { x: 8, ..s },
            Sprite { bank_id: 1, ..s },
            Sprite { glyph: Glyph { glyph_id: 9, palette_id: 0 }, ..s },
        ];
        let mut gfx = Gfx::new(8, 8, banks);
        for prepare in [false, true] {
            crate::raster_diagnostics::reset();
            gfx.tile_raster.prepare = prepare;
            gfx.load_frame_sprites(&sprites);
            gfx.render_without_tilemap_bank_frame();
            let c = crate::raster_diagnostics::snapshot();
            assert_eq!((c.packet_sprites, c.loaded_sprites, c.sprite_attempts), (6, 6, 6));
            assert_eq!(
                (c.sprite_missing_bank, c.sprite_missing_glyph, c.sprite_visible),
                (1, 1, 3)
            );
            assert_eq!(
                (c.sprite_candidates, c.sprite_examined, c.sprite_nontransparent),
                (256, 160, 80)
            );
            assert_eq!(
                (c.sprite_writes, c.sprite_unique_frame_pixels),
                if prepare { (160, 64) } else { (80, 32) }
            );
        }
    }
    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn row_cache_diagnostics_count_real_decisions() {
        use super::*;
        use prometeu_hal::glyph_bank::TileSize;
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palettes[0][0] = Color::rgba(0, 0, 0, 0);
        bank.palettes[0][1] = Color::rgba(50, 90, 120, 255);
        bank.palettes[0][2] = Color::rgba(50, 90, 120, 100);
        for y in 0..8 {
            for x in 0..8 {
                bank.glyphs[0].pixels[y * 8 + x] = if y == 0 {
                    0
                } else if y == 1 {
                    1
                } else {
                    2
                };
            }
        }
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };
        let tile = CachedTileDraw { x: 0, y: 0, entry, bank: &bank, tile_size: TileSize::Size8 };
        let mut pixels = vec![Color::BLUE.raw(); 64];
        let mut target = RenderTarget { back: &mut pixels, screen_w: 8, screen_h: 8 };
        let mut cache = TileRowCache::default();
        crate::raster_diagnostics::reset();
        assert!(!cache.draw(&mut target, tile, blend_cached_row_scalar));
        assert!(cache.draw(&mut target, tile, blend_cached_row_scalar));
        assert!(cache.draw(&mut target, tile, blend_cached_row_scalar));
        let c = crate::raster_diagnostics::snapshot();
        assert_eq!((c.probes, c.empty_misses, c.hits_unprepared, c.hits_prepared), (3, 1, 1, 1));
        assert_eq!((c.rows_empty, c.rows_full, c.rows_mixed), (2, 2, 12));
        assert_eq!(c.prepared_bytes, 512);
        assert_eq!(c.layers[0].cache_writes, 112);
        let collision = CachedTileDraw { entry: CachedTileEntry { glyph_id: 32, ..entry }, ..tile };
        assert!(!cache.draw(&mut target, collision, blend_cached_row_scalar));
        assert_eq!(crate::raster_diagnostics::snapshot().collisions, 1);
    }
    use super::*;
    use crate::memory_banks::{GlyphBankPoolInstaller, MemoryBanks};
    use prometeu_hal::asset::AssetId;
    use prometeu_hal::glyph_bank::TileSize;
    use prometeu_hal::tile::Tile;
    use prometeu_hal::tilemap::TileMap;
    use prometeu_hal::tilemap_bank::TilemapBank;
    use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
    use prometeu_hal::tilemap_viewport_cache::TilemapViewportCache;
    use prometeu_hal::tilemap_viewport_resolver::TilemapViewportResolver;

    fn make_glyph_bank(tile_size: TileSize, palette_colors: &[(u8, u8, Color)]) -> GlyphBank {
        let size = tile_size as usize;
        let palette_count = palette_colors
            .iter()
            .map(|(palette_id, _, _)| *palette_id as usize + 1)
            .max()
            .unwrap_or(1);
        let mut bank = GlyphBank::with_palette_count(tile_size, size, size, palette_count);
        for (palette_id, color_index, color) in palette_colors {
            bank.palette_mut(*palette_id).unwrap()[*color_index as usize] = *color;
        }
        bank
    }

    fn make_filled_glyph_bank(
        tile_size: TileSize,
        pixel_index: u8,
        palette_colors: &[(u8, u8, Color)],
    ) -> GlyphBank {
        let mut bank = make_glyph_bank(tile_size, palette_colors);
        for index in 0..bank.glyphs[0].pixels.len() {
            bank.glyphs[0].pixels[index] = pixel_index;
        }
        bank
    }

    fn make_layer(
        glyph_asset_id: AssetId,
        glyph_id: u16,
        palette_id: u8,
        width: usize,
        height: usize,
    ) -> TilemapLayer {
        TilemapLayer {
            active: true,
            glyph_asset_id,
            tile_size: TileSize::Size8,
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap {
                width,
                height,
                tiles: vec![
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id, palette_id },
                        flip_x: false,
                        flip_y: false,
                    };
                    width * height
                ],
            },
        }
    }

    fn make_inactive_layer(glyph_asset_id: AssetId, width: usize, height: usize) -> TilemapLayer {
        TilemapLayer {
            active: false,
            glyph_asset_id,
            tile_size: TileSize::Size8,
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap { width, height, tiles: vec![Tile::default(); width * height] },
        }
    }

    fn make_tilemap(palette_ids: [u8; 4]) -> TilemapBank {
        TilemapBank {
            layers: [
                make_layer(0, 0, palette_ids[0], 8, 8),
                make_layer(0, 0, palette_ids[1], 8, 8),
                make_layer(0, 0, palette_ids[2], 8, 8),
                make_layer(0, 0, palette_ids[3], 8, 8),
            ],
        }
    }

    fn make_tilemap_with_inactive_top_layers() -> TilemapBank {
        TilemapBank {
            layers: [
                make_layer(0, 0, 0, 8, 8),
                make_layer(0, 0, 1, 8, 8),
                make_layer(0, 0, 2, 8, 8),
                make_inactive_layer(0, 8, 8),
            ],
        }
    }

    #[test]
    fn test_draw_pixel() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(10, 10, banks);
        gfx.draw_pixel(5, 5, Color::WHITE);
        assert_eq!(gfx.back[5 * 10 + 5], Color::WHITE.0);

        // Out of bounds should not panic
        gfx.draw_pixel(-1, -1, Color::WHITE);
        gfx.draw_pixel(10, 10, Color::WHITE);
    }

    #[test]
    fn test_draw_line() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(10, 10, banks);
        gfx.draw_line(0, 0, 9, 9, Color::WHITE);
        assert_eq!(gfx.back[0], Color::WHITE.0);
        assert_eq!(gfx.back[9 * 10 + 9], Color::WHITE.0);
    }

    #[test]
    fn v1_rectangular_sprite_and_large_cached_tile_render() {
        use prometeu_hal::glyph_bank::{GlyphPixels, GlyphSpecialization};
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.glyphs = vec![GlyphPixels {
            width: 16,
            height: 64,
            pixels: vec![0; 16 * 64].into_boxed_slice(),
        }];
        bank.specialization = Some(GlyphSpecialization::Sprite);
        bank.glyphs[0].pixels[63 * 16 + 15] = 23;
        bank.palettes[0][0] = Color::TRANSPARENT;
        bank.palettes[0][23] = Color::RED;
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            flip_x: true,
            flip_y: true,
            bank_id: 0,
            active: true,
            priority: 0,
        };
        for prepare in [false, true] {
            let mut pixels = vec![Color::BLUE.raw(); 8 * 8];
            Gfx::draw_sprite_pixel_by_pixel(&mut pixels, 8, 8, &sprite, &bank, prepare);
            assert_eq!(pixels[0], Color::RED.raw());
            assert_eq!(pixels[1], Color::BLUE.raw());
        }
        bank.tile_size = TileSize::Size128;
        bank.specialization = Some(GlyphSpecialization::Tilemap);
        bank.glyphs = vec![GlyphPixels {
            width: 128,
            height: 128,
            pixels: vec![23; 128 * 128].into_boxed_slice(),
        }];
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };
        let tile =
            CachedTileDraw { x: -120, y: -120, entry, bank: &bank, tile_size: TileSize::Size128 };
        let mut pixels = vec![Color::BLUE.raw(); 8 * 8];
        let mut target = RenderTarget { back: &mut pixels, screen_w: 8, screen_h: 8 };
        let mut cache = TileRowCache::default();
        assert!(!cache.draw(&mut target, tile, blend_cached_row_scalar));
        assert!(cache.draw(&mut target, tile, blend_cached_row_scalar));
        assert!(target.back.iter().all(|&pixel| pixel == Color::RED.raw()));
    }

    #[test]
    fn cached_row_composition_matches_scalar_for_varied_alpha_and_lengths() {
        let mut state = 0x9d7033acd9a53ab1u64;
        let mut random = || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            (state >> 16) as u32
        };
        for len in 0..=128 {
            for mode in 0..4 {
                for _ in 0..100 {
                    let src: Vec<_> = (0..len).map(|_| random()).collect();
                    let mut dst: Vec<_> = (0..len)
                        .map(|i| {
                            let pixel = random();
                            if mode == 0 || (mode == 1 && i % 4 != 0) { pixel | 255 } else { pixel }
                        })
                        .collect();
                    let expected: Vec<_> =
                        dst.iter().zip(&src).map(|(&d, &s)| source_over(d, s)).collect();
                    blend_cached_row_scalar(&mut dst, &src);
                    assert_eq!(dst, expected, "len={len} mode={mode}");
                }
            }
        }
    }

    #[test]
    fn cached_row_matches_indexed_tile_with_flips_and_clipping() {
        let mut bank = make_filled_glyph_bank(
            TileSize::Size8,
            0,
            &[
                (0, 0, Color::TRANSPARENT),
                (0, 1, Color::RED),
                (0, 2, Color::rgba(30, 200, 80, 127)),
            ],
        );
        for y in 0..8 {
            for x in 0..8 {
                bank.glyphs[0].pixels[y * 8 + x] = match (x + y * 3) % 4 {
                    0 => 0,
                    1 => 1,
                    _ => 2,
                };
            }
        }
        for flags in 0..4 {
            for x in [-9, -6, -2, 0, 3, 7, 9] {
                for y in [-7, -2, 0, 5, 8] {
                    for opaque in [false, true] {
                        let entry = CachedTileEntry {
                            active: true,
                            glyph_id: 0,
                            palette_id: 0,
                            flags,
                            glyph_asset_id: 0,
                        };
                        let tile =
                            CachedTileDraw { x, y, entry, bank: &bank, tile_size: TileSize::Size8 };
                        let initial: Vec<_> = (0..64)
                            .map(|i| {
                                Color::rgba(
                                    i * 3,
                                    i * 2,
                                    i,
                                    if opaque || i % 2 == 0 { 255 } else { 80 },
                                )
                                .raw()
                            })
                            .collect();
                        let mut expected = initial.clone();
                        let mut reference =
                            RenderTarget { back: &mut expected, screen_w: 8, screen_h: 8 };
                        Gfx::draw_cached_tile_variant(
                            &mut reference,
                            tile,
                            TileRaster { clip: false, fill: false, prepare: false },
                            None,
                        );
                        let mut actual = initial;
                        let mut target =
                            RenderTarget { back: &mut actual, screen_w: 8, screen_h: 8 };
                        let mut cache = TileRowCache::default();
                        assert!(!cache.draw(&mut target, tile, blend_cached_row_scalar));
                        assert!(cache.draw(&mut target, tile, blend_cached_row_scalar));
                        assert_eq!(actual, expected, "flags={flags} x={x} y={y} opaque={opaque}");
                    }
                }
            }
        }
    }

    #[test]
    fn glyph_source_over_matches_for_sprite_and_tile_paths() {
        let white = Color::rgba(255, 255, 255, 128);
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, white)]);
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: -1,
            y: -1,
            layer: 0,
            flip_x: true,
            flip_y: true,
            bank_id: 0,
            active: true,
            priority: 0,
        };
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };
        let tile = CachedTileDraw { x: -1, y: -1, entry, bank: &bank, tile_size: TileSize::Size8 };
        for (background, expected) in [
            (Color::BLUE, Color::rgba(128, 128, 255, 255)),
            (Color::rgba(0, 0, 255, 128), Color::rgba(170, 170, 255, 192)),
            (Color::rgba(10, 20, 30, 0), white),
        ] {
            for prepare in [false, true] {
                let mut back = vec![background.raw(); 64];
                Gfx::draw_sprite_pixel_by_pixel(&mut back, 8, 8, &sprite, &bank, prepare);
                assert_eq!(back[0], expected.raw());
            }
            for raster in [
                TileRaster { clip: false, fill: false, prepare: false },
                TileRaster { clip: true, fill: false, prepare: false },
                TileRaster { clip: false, fill: false, prepare: true },
            ] {
                let mut back = vec![background.raw(); 64];
                let mut target = RenderTarget { back: &mut back, screen_w: 8, screen_h: 8 };
                Gfx::draw_cached_tile_variant(&mut target, tile, raster, None);
                assert_eq!(target.back[0], expected.raw());
            }
            let mut back = vec![background.raw(); 64];
            let mut target = RenderTarget { back: &mut back, screen_w: 8, screen_h: 8 };
            let mut cache = TileRowCache::default();
            assert!(!cache.draw(&mut target, tile, blend_cached_row_scalar));
            assert!(cache.draw(&mut target, tile, blend_cached_row_scalar));
            assert_eq!(target.back[0], expected.raw());
        }
        assert_eq!(
            source_over(Color::BLUE.raw(), Color::rgba(7, 8, 9, 0).raw()),
            Color::BLUE.raw()
        );
        assert_eq!(source_over(Color::BLUE.raw(), Color::RED.raw()), Color::RED.raw());
    }

    #[test]
    fn test_sprite_draws_opaque_color_index_zero() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::GREEN)]);
        let mut back = vec![Color::BLACK.raw(); 8 * 8];
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            flip_x: false,
            flip_y: false,
            bank_id: 0,
            active: true,
            priority: 0,
        };

        Gfx::draw_sprite_pixel_by_pixel(&mut back, 8, 8, &sprite, &bank, true);

        assert_eq!(back[0], Color::GREEN.raw());
    }

    #[test]
    fn test_sprite_skips_alpha_zero_color_index_zero() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::TRANSPARENT)]);
        let mut back = vec![Color::RED.raw(); 8 * 8];
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            flip_x: false,
            flip_y: false,
            bank_id: 0,
            active: true,
            priority: 0,
        };

        Gfx::draw_sprite_pixel_by_pixel(&mut back, 8, 8, &sprite, &bank, true);

        assert_eq!(back[0], Color::RED.raw());
    }

    #[test]
    #[should_panic(expected = "SPRITE composition fatal: palette_id 1 is not resident")]
    fn sprite_draw_panics_for_invalid_palette_reference() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::GREEN)]);
        let mut back = vec![Color::BLACK.raw(); 8 * 8];
        let sprite = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 1 },
            x: 0,
            y: 0,
            layer: 0,
            flip_x: false,
            flip_y: false,
            bank_id: 0,
            active: true,
            priority: 0,
        };

        Gfx::draw_sprite_pixel_by_pixel(&mut back, 8, 8, &sprite, &bank, true);
    }

    #[test]
    fn test_cached_tile_draws_opaque_color_index_zero() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::GREEN)]);
        let mut back = vec![Color::BLACK.raw(); 8 * 8];
        let mut target = RenderTarget { back: &mut back, screen_w: 8, screen_h: 8 };
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };

        Gfx::draw_cached_tile_pixels(
            &mut target,
            CachedTileDraw { x: 0, y: 0, entry, bank: &bank, tile_size: TileSize::Size8 },
        );

        assert_eq!(target.back[0], Color::GREEN.raw());
    }

    #[test]
    fn test_cached_tile_skips_alpha_zero_color_index_zero() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::TRANSPARENT)]);
        let mut back = vec![Color::RED.raw(); 8 * 8];
        let mut target = RenderTarget { back: &mut back, screen_w: 8, screen_h: 8 };
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 0,
            flags: 0,
            glyph_asset_id: 0,
        };

        Gfx::draw_cached_tile_pixels(
            &mut target,
            CachedTileDraw { x: 0, y: 0, entry, bank: &bank, tile_size: TileSize::Size8 },
        );

        assert_eq!(target.back[0], Color::RED.raw());
    }

    #[test]
    #[should_panic(expected = "TILEMAP composition fatal: palette_id 1 is not resident")]
    fn cached_tile_draw_panics_for_invalid_palette_reference() {
        let bank = make_filled_glyph_bank(TileSize::Size8, 0, &[(0, 0, Color::GREEN)]);
        let mut back = vec![Color::BLACK.raw(); 8 * 8];
        let mut target = RenderTarget { back: &mut back, screen_w: 8, screen_h: 8 };
        let entry = CachedTileEntry {
            active: true,
            glyph_id: 0,
            palette_id: 1,
            flags: 0,
            glyph_asset_id: 0,
        };

        Gfx::draw_cached_tile_pixels(
            &mut target,
            CachedTileDraw { x: 0, y: 0, entry, bank: &bank, tile_size: TileSize::Size8 },
        );
    }

    #[test]
    fn test_draw_rect() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(10, 10, banks);
        gfx.draw_rect(0, 0, 10, 10, Color::WHITE);
        assert_eq!(gfx.back[0], Color::WHITE.0);
        assert_eq!(gfx.back[9], Color::WHITE.0);
        assert_eq!(gfx.back[90], Color::WHITE.0);
        assert_eq!(gfx.back[99], Color::WHITE.0);
    }

    #[test]
    fn test_fill_circle() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(10, 10, banks);
        gfx.fill_circle(5, 5, 2, Color::WHITE);
        assert_eq!(gfx.back[5 * 10 + 5], Color::WHITE.0);
    }

    #[test]
    fn test_draw_square() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(10, 10, banks);
        gfx.draw_square(2, 2, 6, 6, Color::WHITE, Color::BLACK);
        assert_eq!(gfx.back[2 * 10 + 2], Color::WHITE.0);
        assert_eq!(gfx.back[3 * 10 + 3], Color::BLACK.0);
    }

    #[test]
    fn render_from_tilemap_cache_uses_materialized_cache_not_canonical_tilemap() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(
            0,
            Arc::new(make_filled_glyph_bank(
                TileSize::Size8,
                1,
                &[(0, 1, Color::RED), (1, 1, Color::GREEN)],
            )),
        );

        let mut tilemap = make_tilemap([0, 0, 0, 0]);
        let mut cache = TilemapViewportCache::new(&tilemap, 4, 4);
        cache.materialize_all_layers(&tilemap);

        tilemap.layers[0].tilemap.tiles[0].glyph.palette_id = 1;

        let mut resolver = TilemapViewportResolver::new(16, 16, 4, 4, 12, 20);
        let update = resolver.update(&tilemap, 0, 0);

        let mut gfx = Gfx::new(16, 16, banks);
        gfx.render_from_tilemap_cache(&cache, &update, &[0, 0, 0, 0]);

        assert_eq!(gfx.back[0], Color::RED.raw());
    }

    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn layer_diagnostics_count_uniform_and_indexed_paths() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(
            0,
            Arc::new(make_filled_glyph_bank(TileSize::Size8, 1, &[(0, 1, Color::RED)])),
        );
        let tilemap = make_tilemap([0; 4]);
        let mut cache = TilemapViewportCache::new(&tilemap, 4, 4);
        cache.materialize_all_layers(&tilemap);
        let mut resolver = TilemapViewportResolver::new(16, 16, 4, 4, 12, 20);
        let update = resolver.update(&tilemap, 0, 0);
        let mut gfx = Gfx::new(16, 16, banks);
        for fill in [true, false] {
            gfx.tile_raster = TileRaster { clip: false, fill, prepare: false };
            crate::raster_diagnostics::reset();
            gfx.render_from_tilemap_cache(&cache, &update, &[0; 4]);
            for l in crate::raster_diagnostics::snapshot().layers {
                assert_eq!(l.candidate_pixels, 1024);
                if fill {
                    assert_eq!((l.fill_examined, l.fill_writes, l.indexed_tiles), (256, 256, 0));
                } else {
                    assert_eq!((l.indexed_examined, l.indexed_writes, l.fill_tiles), (256, 256, 0));
                }
            }
        }
    }

    #[test]
    fn render_from_tilemap_cache_preserves_layer_and_sprite_order() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(
            0,
            Arc::new(make_filled_glyph_bank(
                TileSize::Size8,
                1,
                &[
                    (0, 1, Color::RED),
                    (1, 1, Color::GREEN),
                    (2, 1, Color::BLUE),
                    (4, 1, Color::WHITE),
                ],
            )),
        );

        let tilemap = make_tilemap_with_inactive_top_layers();
        let mut cache = TilemapViewportCache::new(&tilemap, 4, 4);
        cache.materialize_all_layers(&tilemap);

        let mut resolver = TilemapViewportResolver::new(16, 16, 4, 4, 12, 20);
        let update = resolver.update(&tilemap, 0, 0);

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);

        gfx.sprites[0] = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 4 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        gfx.sprites[1] = Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 4 },
            x: 0,
            y: 0,
            layer: 2,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 2,
        };
        gfx.sprite_count = 2;

        gfx.render_from_tilemap_cache(&cache, &update, &[0, 0, 0, 0]);

        assert_eq!(gfx.back[0], Color::BLUE.raw());
    }

    #[test]
    fn load_frame_sprites_replaces_slot_first_submission_for_render_state() {
        let banks = Arc::new(MemoryBanks::new());
        let mut gfx = Gfx::new(16, 16, banks as Arc<dyn GlyphBankPoolAccess>);

        gfx.load_frame_sprites(&[
            Sprite {
                glyph: Glyph { glyph_id: 1, palette_id: 2 },
                x: 2,
                y: 3,
                layer: 1,
                bank_id: 4,
                active: false,
                flip_x: true,
                flip_y: false,
                priority: 7,
            },
            Sprite {
                glyph: Glyph { glyph_id: 5, palette_id: 6 },
                x: 7,
                y: 8,
                layer: 3,
                bank_id: 9,
                active: false,
                flip_x: false,
                flip_y: true,
                priority: 1,
            },
        ]);

        assert_eq!(gfx.sprite_count, 2);
        assert!(gfx.sprites[0].active);
        assert!(gfx.sprites[1].active);
        assert!(!gfx.sprites[2].active);
        assert_eq!(gfx.sprites[0].layer, 1);
        assert_eq!(gfx.sprites[1].glyph.glyph_id, 5);
    }

    #[test]
    fn render_game2d_frame_packet_applies_primitive_commands() {
        let mut gfx = Gfx::new(8, 8, Arc::new(MemoryBanks::default()));
        let packet = Game2DFramePacket::new(
            Default::default(),
            vec![Gfx2dCommand::FillRect {
                rect: prometeu_hal::primitives::Rect { x: 1, y: 1, w: 2, h: 2 },
                color: Color::RED,
            }],
        );

        gfx.render_game2d_frame_packet(&packet);
        gfx.present();

        assert_eq!(gfx.front_buffer()[1 + 8], Color::RED.raw());
        assert_eq!(gfx.front_buffer()[2 + 2 * 8], Color::RED.raw());
    }
    #[test]
    fn cached_rows_match_scalar_after_collisions_flips_and_clipping() {
        let size = TileSize::Size8;
        let mut bank = GlyphBank::with_palette_count(size, 33 * 8, 8, 2);
        for (i, color) in bank.palettes.iter_mut().flatten().enumerate() {
            *color = Color::rgba(i as u8 * 5, 6, 9, [0, 1, 127, 255][i % 4]);
        }
        for y in 0..8 {
            for x in 0..33 * 8 {
                bank.glyphs[x / 8].pixels[y * 8 + x % 8] = match y % 3 {
                    0 => 0,
                    1 => 3,
                    _ => ((x + x / 8 + y) % 16) as u8,
                };
            }
        }
        let mut rows = TileRowCache::default();
        for glyph_id in [0, 32, 0] {
            for palette_id in [0, 1] {
                for flags in 0..4 {
                    for (x, y) in [(-3, -2), (3, 5)] {
                        let entry = CachedTileEntry {
                            active: true,
                            glyph_id,
                            palette_id,
                            flags,
                            glyph_asset_id: 0,
                        };
                        let tile = CachedTileDraw { x, y, entry, bank: &bank, tile_size: size };
                        let mut actual = [Color::BLUE.raw(); 100];
                        let mut expected = actual;
                        let mut target =
                            RenderTarget { back: &mut actual, screen_w: 10, screen_h: 10 };
                        if !rows.draw(&mut target, tile, blend_cached_row_scalar) {
                            assert!(rows.draw(&mut target, tile, blend_cached_row_scalar));
                        }
                        Gfx::draw_cached_tile_pixels(
                            &mut RenderTarget { back: &mut expected, screen_w: 10, screen_h: 10 },
                            tile,
                        );
                        assert_eq!(actual, expected);
                    }
                }
            }
        }
    }

    #[test]
    fn v1_large_tilemap_scroll_flips_and_specialization() {
        use prometeu_hal::glyph_bank::GlyphSpecialization;
        for size in [TileSize::Size64, TileSize::Size128] {
            let side = size as usize;
            let mut bank = GlyphBank::new(size, side, side);
            bank.specialization = Some(GlyphSpecialization::Tilemap);
            bank.palettes[0][0] = Color::TRANSPARENT;
            bank.palettes[0][1] = Color::rgba(220, 40, 10, 128);
            for y in 0..side {
                for x in 0..side {
                    bank.glyphs[0].pixels[y * side + x] = ((x * 3 + y * 5) % 7 == 0) as u8;
                }
            }
            let banks = Arc::new(MemoryBanks::new());
            banks.install_glyph_bank(0, Arc::new(bank));
            let map = TilemapBank {
                layers: std::array::from_fn(|layer| {
                    let mut l = make_layer(7, 0, 0, 4, 4);
                    l.tile_size = size;
                    l.active = layer == 0;
                    for (i, tile) in l.tilemap.tiles.iter_mut().enumerate() {
                        tile.flip_x = i % 2 == 0;
                        tile.flip_y = i % 3 == 0;
                    }
                    l
                }),
            };
            let mut cache = TilemapViewportCache::new(&map, 6, 6);
            cache.materialize_all_layers(&map);
            for (x, y) in [(0, 0), (3, 5), (31, 47)] {
                let mut resolver = TilemapViewportResolver::new(73, 71, 6, 6, 4, 12);
                let update = resolver.update(&map, x, y);
                let mut control = Gfx::new(73, 71, banks.clone());
                control.tile_raster = TileRaster { clip: false, fill: false, prepare: false };
                control.render_from_tilemap_cache(&cache, &update, &[0; 4]);
                for raster in [
                    TileRaster { clip: true, fill: true, prepare: false },
                    TileRaster { clip: false, fill: true, prepare: true },
                ] {
                    let mut actual = Gfx::new(73, 71, banks.clone());
                    actual.tile_raster = raster;
                    actual.render_from_tilemap_cache(&cache, &update, &[0; 4]);
                    assert_eq!(actual.back, control.back, "size={side} camera=({x},{y})");
                }
            }
            let mut wrong = GlyphBank::new(size, side, side);
            wrong.specialization = Some(GlyphSpecialization::Sprite);
            banks.install_glyph_bank(0, Arc::new(wrong));
            let mut resolver = TilemapViewportResolver::new(73, 71, 6, 6, 4, 12);
            let update = resolver.update(&map, 0, 0);
            let mut gfx = Gfx::new(73, 71, banks);
            assert!(
                std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                    || gfx.render_from_tilemap_cache(&cache, &update, &[0; 4])
                ))
                .is_err()
            );
        }
    }

    #[test]
    fn tile_factors_preserve_captured_banks_palettes_alpha_flips_and_edges() {
        use crate::{GraphicsInstall, GraphicsPublication};
        use prometeu_hal::{BoundTilemapBankPacket, ComposerFramePacket};
        let publication = GraphicsPublication::default();
        let map = Arc::new(TilemapBank {
            layers: std::array::from_fn(|layer| {
                let mut l = make_layer(7, 0, (layer % 2) as u8, 4, 4);
                for (i, t) in l.tilemap.tiles.iter_mut().enumerate() {
                    t.flip_x = i % 2 == 0;
                    t.flip_y = i % 3 == 0;
                }
                l
            }),
        });
        publication.publish(vec![GraphicsInstall::Tilemap { slot: 0, bank: map.clone() }]);
        let mut frames = vec![];
        for pattern in [false, true] {
            let mut bank = GlyphBank::with_palette_count(TileSize::Size8, 8, 8, 2);
            bank.palettes[0][1] = Color::RED;
            bank.palettes[0][5] = Color::RED; // Uniform RGBA need not mean uniform index.
            bank.palettes[1][1] = Color::TRANSPARENT;
            bank.palettes[1][5] = Color::rgba(30, 40, 50, 127);
            for (i, p) in bank.glyphs[0].pixels.iter_mut().enumerate() {
                *p = if (i + i / 8) % 3 == 0 { 5 } else { 1 };
            }
            if pattern {
                bank.palettes[0][5] = Color::BLUE;
                bank.palettes[1][1] = Color::rgba(80, 90, 100, 254);
            }
            publication.publish(vec![GraphicsInstall::Glyph {
                slot: 0,
                asset: 7,
                bank: Arc::new(bank),
            }]);
            let mut packet = Game2DFramePacket::new(
                ComposerFramePacket {
                    bound_tilemap_bank: Some(BoundTilemapBankPacket { bank_id: 0 }),
                    ..Default::default()
                },
                vec![],
            );
            publication.capture(&mut packet);
            frames.push(packet);
        }
        // Both captured frames are consumed after replacement, then A again.
        let mut cache = TilemapViewportCache::new(&map, 6, 6);
        cache.materialize_all_layers(&map);
        let mut resolver = TilemapViewportResolver::new(13, 11, 6, 6, 4, 12);
        let update = resolver.update(&map, 3, 5);
        let render = |gfx: &mut Gfx, p: &Game2DFramePacket| {
            gfx.with_frame_resources(p.resources.as_ref(), |g| {
                g.render_from_tilemap_cache(&cache, &update, &[0; 4])
            });
            gfx.back.clone()
        };
        let mut control = Gfx::new(13, 11, Arc::new(MemoryBanks::new()));
        control.tile_raster = TileRaster { clip: false, fill: false, prepare: false };
        let expected: Vec<_> = frames.iter().map(|p| render(&mut control, p)).collect();
        assert_ne!(expected[0], expected[1]);
        for (clip, prepare) in [(false, false), (true, false), (false, true)] {
            for fill in [false, true] {
                let mut gfx = Gfx::new(13, 11, Arc::new(MemoryBanks::new()));
                gfx.tile_raster = TileRaster { clip, fill, prepare };
                for index in [0, 1, 0] {
                    assert_eq!(
                        render(&mut gfx, &frames[index]),
                        expected[index],
                        "clip={clip} fill={fill} frame={index}"
                    );
                }
            }
        }
    }
}
