use crate::color::Color;
use serde::{Deserialize, Serialize};

pub const GLYPH_BANK_MAX_PALETTE_COUNT_V1: usize = 64;
pub const GLYPH_BANK_COLORS_PER_PALETTE: usize = 16;
pub const GLYPH_BANK_COLORS_PER_PALETTE_V1: usize = 24;

/// Standard sizes for square tiles.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, Serialize)]
pub enum TileSize {
    /// 8x8 pixels.
    Size8 = 8,
    /// 16x16 pixels.
    Size16 = 16,
    /// 32x32 pixels.
    Size32 = 32,
    Size64 = 64,
    Size128 = 128,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum GlyphSpecialization {
    Sprite,
    Ui,
    Tilemap,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GlyphPixels {
    pub width: u16,
    pub height: u16,
    pub pixels: Box<[u8]>,
}

/// A container for graphical assets.
///
/// A GlyphBank stores the decoded runtime representation of a glyph-bank asset.
///
/// V1 payloads contain one palette index per pixel in the range `0..24`.
/// Each resident glyph owns its row-major pixels; legacy packed sheet payloads
/// are expanded and split into glyphs during decoding.
pub struct GlyphBank {
    pub tile_size: TileSize,
    pub specialization: Option<GlyphSpecialization>,
    /// Dense runtime IDs index this array directly; each glyph owns its pixels.
    pub glyphs: Vec<GlyphPixels>,
    /// Runtime-facing v1 palette table.
    ///
    /// Palette identity is the direct index in this vector. A resident glyph
    /// bank carries exactly the palettes materialized from its payload.
    pub palettes: Vec<[Color; GLYPH_BANK_COLORS_PER_PALETTE_V1]>,
}

impl GlyphBank {
    /// Creates an empty glyph bank with one palette.
    pub fn new(tile_size: TileSize, width: usize, height: usize) -> Self {
        Self::with_palette_count(tile_size, width, height, 1)
    }

    /// Creates an empty glyph bank with the specified resident palette count.
    pub fn with_palette_count(
        tile_size: TileSize,
        width: usize,
        height: usize,
        palette_count: usize,
    ) -> Self {
        assert!(
            (1..=GLYPH_BANK_MAX_PALETTE_COUNT_V1).contains(&palette_count),
            "glyph bank palette_count must be in 1..={}",
            GLYPH_BANK_MAX_PALETTE_COUNT_V1
        );

        let size = tile_size as usize;
        let columns = width / size;
        let rows = height / size;
        let glyphs = (0..columns * rows)
            .map(|_| GlyphPixels {
                width: size as u16,
                height: size as u16,
                pixels: vec![0; size * size].into_boxed_slice(),
            })
            .collect();
        Self {
            tile_size,
            specialization: None,
            glyphs,
            palettes: vec![[Color::BLACK; GLYPH_BANK_COLORS_PER_PALETTE_V1]; palette_count],
        }
    }

    /// Converts the legacy serialized sheet into independent resident glyphs.
    pub fn from_legacy_sheet(
        tile_size: TileSize,
        width: usize,
        height: usize,
        pixels: &[u8],
        palettes: Vec<[Color; GLYPH_BANK_COLORS_PER_PALETTE_V1]>,
    ) -> Self {
        let mut bank = Self::with_palette_count(tile_size, width, height, palettes.len());
        let size = tile_size as usize;
        let columns = width / size;
        for (id, glyph) in bank.glyphs.iter_mut().enumerate() {
            let x = id % columns * size;
            let y = id / columns * size;
            for row in 0..size {
                glyph.pixels[row * size..(row + 1) * size]
                    .copy_from_slice(&pixels[(y + row) * width + x..(y + row) * width + x + size]);
            }
        }
        bank.palettes = palettes;
        bank
    }

    /// Returns the number of resident palettes.
    pub fn palette_count(&self) -> usize {
        self.palettes.len()
    }

    /// Returns true when the palette id is valid for this resident bank.
    pub fn contains_palette(&self, palette_id: u8) -> bool {
        (palette_id as usize) < self.palette_count()
    }

    /// Returns a mutable palette slot when the palette exists.
    pub fn palette_mut(
        &mut self,
        palette_id: u8,
    ) -> Option<&mut [Color; GLYPH_BANK_COLORS_PER_PALETTE_V1]> {
        self.palettes.get_mut(palette_id as usize)
    }

    /// Resolves a dense glyph ID and local coordinates to a palette index.
    /// Missing glyphs and coordinates outside the glyph return index zero.
    pub fn get_pixel_index(&self, tile_id: u16, local_x: usize, local_y: usize) -> u8 {
        self.glyphs
            .get(tile_id as usize)
            .and_then(|glyph| {
                if local_x >= glyph.width as usize || local_y >= glyph.height as usize {
                    return None;
                }
                glyph.pixels.get(local_y * glyph.width as usize + local_x).copied()
            })
            .unwrap_or(0)
    }

    pub fn glyph_dimensions(&self, id: u16) -> Option<(usize, usize)> {
        self.glyphs.get(id as usize).map(|g| (g.width as usize, g.height as usize))
    }

    /// Maps a palette index to an RGBA8888 color using the specified palette.
    pub fn resolve_color(&self, palette_id: u8, pixel_index: u8) -> Option<Color> {
        self.palettes
            .get(palette_id as usize)
            .and_then(|palette| palette.get(pixel_index as usize))
            .copied()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_glyph_bank_uses_single_resident_palette() {
        let bank = GlyphBank::new(TileSize::Size8, 8, 8);

        assert_eq!(bank.palette_count(), 1);
        assert!(bank.contains_palette(0));
        assert!(!bank.contains_palette(1));
    }

    #[test]
    fn glyph_bank_can_materialize_v1_max_palette_count() {
        let bank =
            GlyphBank::with_palette_count(TileSize::Size8, 8, 8, GLYPH_BANK_MAX_PALETTE_COUNT_V1);

        assert_eq!(bank.palette_count(), GLYPH_BANK_MAX_PALETTE_COUNT_V1);
        assert!(bank.contains_palette((GLYPH_BANK_MAX_PALETTE_COUNT_V1 - 1) as u8));
    }

    #[test]
    fn invalid_palette_lookup_is_distinct_from_transparent_color() {
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palette_mut(0).unwrap()[1] = Color::TRANSPARENT;

        assert_eq!(bank.resolve_color(0, 1), Some(Color::TRANSPARENT));
        assert_eq!(bank.resolve_color(1, 1), None);
    }

    #[test]
    #[should_panic(expected = "glyph bank palette_count must be in 1..=64")]
    fn glyph_bank_rejects_zero_resident_palettes() {
        let _ = GlyphBank::with_palette_count(TileSize::Size8, 8, 8, 0);
    }
}
