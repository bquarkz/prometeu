use anyhow::Result;
use prometeu_hal::asset::{
    AssetCodec, AssetEntry, AssetId, BankType, PreloadEntry,
    TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1, TILEMAP_LAYER_COUNT_V1, TILEMAP_PAYLOAD_MAGIC_V1,
    TILEMAP_PAYLOAD_VERSION_V1,
};
use prometeu_hal::cartridge::{
    AssetsPackHeader, AssetsPackPrelude, ASSETS_PA_MAGIC, ASSETS_PA_PRELUDE_SIZE,
    ASSETS_PA_SCHEMA_VERSION,
};
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::glyph_bank::{
    TileSize, GLYPH_BANK_COLORS_PER_PALETTE_V1, GLYPH_BANK_MAX_PALETTE_COUNT_V1,
};
use prometeu_hal::tile::Tile;
use prometeu_hal::tilemap::TileMap;
use prometeu_hal::tilemap_bank::TilemapBank;
use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
use std::fs;
use std::mem::size_of;
use std::path::PathBuf;

mod music;

const STRESS_GLYPH_ASSET_ID: AssetId = 100;
const STRESS_TILEMAP_ASSET_ID: AssetId = 1;
const STRESS_TILEMAP_TILE_W: usize = 96;
const STRESS_TILEMAP_TILE_H: usize = 64;

mod demo;
pub use demo::{Preset, DEFAULT_SEED, PARTICLE_TRAVEL_SCALE};

pub const DEFAULT_PRESET: Preset = Preset::Heavy;

pub fn build_program() -> Vec<u8> {
    build_program_with(DEFAULT_PRESET, DEFAULT_SEED)
}

pub fn build_program_with(preset: Preset, seed: i64) -> Vec<u8> {
    demo::program(preset, seed)
}

pub fn manifest_json() -> Vec<u8> {
    b"{\n  \"magic\": \"PMTU\",\n  \"cartridge_version\": 2,\n  \"app_id\": \"00000000-0000-4000-8000-000000000001\", \"identity_sha256\": \"0000000000000000000000000000000000000000000000000000000000000000\",\n  \"title\": \"Stress Console\",\n  \"app_version\": \"0.1.0\",\n  \"app_mode\": \"Game\",\n  \"capabilities\": [\"composer\", \"gfx2d\", \"log\", \"asset\", \"audio\"]\n}\n".to_vec()
}

pub fn generate() -> Result<()> {
    generate_with(DEFAULT_PRESET, DEFAULT_SEED, None)
}

pub fn generate_with(preset: Preset, seed: i64, output: Option<PathBuf>) -> Result<()> {
    let mut out_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    out_dir.pop(); // pbxgen-stress
    out_dir.pop(); // tools
    out_dir.pop(); // crates
    out_dir.push("test-cartridges");
    out_dir.push("stress-console");
    let out_dir = output.unwrap_or(out_dir);
    fs::create_dir_all(&out_dir)?;
    fs::write(out_dir.join("program.pbx"), build_program_with(preset, seed))?;
    fs::write(out_dir.join("assets.pa"), build_assets_pack()?)?;
    fs::write(out_dir.join("manifest.json"), manifest_json())?;
    Ok(())
}

pub fn build_assets_pack() -> Result<Vec<u8>> {
    let (glyph_entry, glyph_payload) = build_glyph_asset();
    let tilemap = build_tilemap_bank();
    let tilemap_payload = encode_tilemap_payload(&tilemap);
    let tilemap_entry = AssetEntry {
        asset_id: STRESS_TILEMAP_ASSET_ID,
        asset_name: "stress_tilemap".into(),
        bank_type: BankType::TILEMAP,
        offset: glyph_payload.len() as u64,
        size: tilemap_payload.len() as u64,
        decoded_size: expected_tilemap_decoded_size(&tilemap) as u64,
        codec: AssetCodec::None,
        metadata: serde_json::json!({}),
    };

    let (music_entry, music_payload) =
        music::asset((glyph_payload.len() + tilemap_payload.len()) as u64)?;
    let asset_table = vec![glyph_entry, tilemap_entry, music_entry];
    let preload = vec![
        PreloadEntry { asset_id: STRESS_GLYPH_ASSET_ID, slot: 0 },
        PreloadEntry { asset_id: STRESS_TILEMAP_ASSET_ID, slot: 0 },
        PreloadEntry { asset_id: music::ASSET_ID, slot: 0 },
    ];
    let payload_len = glyph_payload.len() + tilemap_payload.len() + music_payload.len();
    let header = serde_json::to_vec(&AssetsPackHeader { asset_table, preload })?;
    let payload_offset = (ASSETS_PA_PRELUDE_SIZE + header.len()) as u64;
    let prelude = AssetsPackPrelude {
        magic: ASSETS_PA_MAGIC,
        schema_version: ASSETS_PA_SCHEMA_VERSION,
        header_len: header.len() as u32,
        payload_offset,
        flags: 0,
        reserved: 0,
        header_checksum: 0,
    };

    let mut bytes = prelude.to_bytes().to_vec();
    bytes.extend_from_slice(&header);
    bytes.extend_from_slice(&glyph_payload);
    bytes.extend_from_slice(&tilemap_payload);
    bytes.extend_from_slice(music_payload);
    debug_assert_eq!(bytes.len(), payload_offset as usize + payload_len);
    Ok(bytes)
}

fn build_glyph_asset() -> (AssetEntry, Vec<u8>) {
    // Four 8x8 tiles in a row: soft particle, star, tunnel marker, opaque backdrop.
    let mut pixel_indices = vec![0_u8; 32 * 8];
    for y in 0..8_i32 {
        for x in 0..8_i32 {
            let dx = (x * 2 - 7).abs();
            let dy = (y * 2 - 7).abs();
            let radius = dx * dx + dy * dy;
            pixel_indices[y as usize * 32 + x as usize] = if radius <= 4 {
                3
            } else if radius <= 20 {
                2
            } else if radius <= 42 {
                1
            } else {
                0
            };
            pixel_indices[y as usize * 32 + 8 + x as usize] = if dx <= 1 && dy <= 1 {
                3
            } else if (dx <= 1 && dy <= 5) || (dy <= 1 && dx <= 5) {
                2
            } else {
                0
            };
            pixel_indices[y as usize * 32 + 16 + x as usize] = if dx + dy <= 4 {
                3
            } else if dx + dy <= 6 {
                2
            } else {
                0
            };
            pixel_indices[y as usize * 32 + 24 + x as usize] = 4;
        }
    }
    let mut payload = Vec::new();
    for id in 0..4_u16 {
        payload.extend(id.to_le_bytes());
        payload.extend(8_u16.to_le_bytes());
        payload.extend(8_u16.to_le_bytes());
        payload.extend(0_u16.to_le_bytes());
        payload.extend((u32::from(id) * 64).to_le_bytes());
    }
    for id in 0..4 {
        for y in 0..8 {
            payload.extend_from_slice(&pixel_indices[y * 32 + id * 8..y * 32 + (id + 1) * 8]);
        }
    }
    payload.extend_from_slice(&build_palette_bytes());

    let entry = AssetEntry {
        asset_id: STRESS_GLYPH_ASSET_ID,
        asset_name: "vortex_tiles".into(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: payload.len() as u64,
        decoded_size: payload.len() as u64,
        codec: AssetCodec::None,
        metadata: serde_json::json!({
            "version": 1,
            "specialization": "tilemap",
            "tile_size": 8,
            "glyph_count": 4,
            "pixel_count": 256,
            "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
            "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
        }),
    };

    (entry, payload)
}

fn build_palette_bytes() -> Vec<u8> {
    let mut bytes =
        Vec::with_capacity(GLYPH_BANK_MAX_PALETTE_COUNT_V1 * GLYPH_BANK_COLORS_PER_PALETTE_V1 * 4);
    for palette_id in 0..GLYPH_BANK_MAX_PALETTE_COUNT_V1 {
        for color_index in 0..GLYPH_BANK_COLORS_PER_PALETTE_V1 {
            let (r, g, b) = match palette_id {
                0..=7 => (
                    40 + palette_id as u8 * 8,
                    64 + palette_id as u8 * 10,
                    100 + palette_id as u8 * 12,
                ),
                8..=15 => {
                    let n = palette_id as u8 - 8;
                    (60 + n * 25, 230 - n * 18, 255 - n * 8)
                }
                _ => {
                    let n = (palette_id % 8) as u8;
                    (90 + n * 20, 100 + n * 8, 240 - n * 9)
                }
            };
            let color = match color_index {
                0 => Color::TRANSPARENT,
                1 => Color::rgba(r / 2, g / 2, b / 2, 48),
                2 => Color::rgba(r, g, b, 150),
                3 => Color::rgba(
                    r.saturating_add(60),
                    g.saturating_add(60),
                    b.saturating_add(60),
                    255,
                ),
                4 => Color::rgb(3, 7, 18),
                _ => Color::TRANSPARENT,
            };
            bytes.extend_from_slice(&color.raw().to_be_bytes());
        }
    }
    bytes
}

fn build_tilemap_bank() -> TilemapBank {
    let layers = std::array::from_fn(|layer_index| {
        let mut tiles = vec![
            Tile {
                active: false,
                glyph: Glyph { glyph_id: 0, palette_id: layer_index as u8 + 1 },
                flip_x: false,
                flip_y: false,
            };
            STRESS_TILEMAP_TILE_W * STRESS_TILEMAP_TILE_H
        ];

        for y in 0..STRESS_TILEMAP_TILE_H {
            for x in 0..STRESS_TILEMAP_TILE_W {
                // Static authored star field; particle randomness belongs to the guest RNG.
                let star = (x * 73 + y * 151 + x * y * 13 + layer_index * 31) % 173 == 0;
                if layer_index == 0 || star {
                    tiles[y * STRESS_TILEMAP_TILE_W + x] = Tile {
                        active: true,
                        glyph: Glyph {
                            glyph_id: if layer_index == 0 { 3 } else { 1 },
                            palette_id: layer_index as u8,
                        },
                        flip_x: (x + y) % 2 == 0,
                        flip_y: (x + y) % 3 == 0,
                    };
                }
            }
        }

        TilemapLayer {
            active: true,
            glyph_asset_id: STRESS_GLYPH_ASSET_ID,
            tile_size: TileSize::Size8,
            parallax_factor: match layer_index {
                0 => ParallaxFactor { x: 1.0, y: 1.0 },
                1 => ParallaxFactor { x: 0.75, y: 0.75 },
                2 => ParallaxFactor { x: 0.5, y: 0.5 },
                _ => ParallaxFactor { x: 0.25, y: 0.25 },
            },
            tilemap: TileMap { width: STRESS_TILEMAP_TILE_W, height: STRESS_TILEMAP_TILE_H, tiles },
        }
    });

    TilemapBank { layers }
}

fn expected_tilemap_decoded_size(tilemap: &TilemapBank) -> usize {
    tilemap
        .layers
        .iter()
        .take(TILEMAP_LAYER_COUNT_V1)
        .map(|layer| {
            TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1 + layer.tilemap.tiles.len() * size_of::<Tile>()
        })
        .sum()
}

fn encode_tilemap_payload(tilemap: &TilemapBank) -> Vec<u8> {
    let mut data = Vec::new();
    data.extend_from_slice(&TILEMAP_PAYLOAD_MAGIC_V1);
    data.extend_from_slice(&TILEMAP_PAYLOAD_VERSION_V1.to_le_bytes());
    data.extend_from_slice(&(TILEMAP_LAYER_COUNT_V1 as u16).to_le_bytes());
    data.extend_from_slice(&0_u32.to_le_bytes());

    for layer in tilemap.layers.iter().take(TILEMAP_LAYER_COUNT_V1) {
        let layer_flags = if layer.active { 0b0000_0001 } else { 0 };
        data.push(layer_flags);
        data.extend_from_slice(&(layer.glyph_asset_id as AssetId).to_le_bytes());
        data.push(layer.tile_size as u8);
        data.extend_from_slice(&0_u16.to_le_bytes());
        data.extend_from_slice(&layer.parallax_factor.x.to_le_bytes());
        data.extend_from_slice(&layer.parallax_factor.y.to_le_bytes());
        data.extend_from_slice(&(layer.tilemap.width as u32).to_le_bytes());
        data.extend_from_slice(&(layer.tilemap.height as u32).to_le_bytes());
        data.extend_from_slice(&(layer.tilemap.tiles.len() as u32).to_le_bytes());
        data.extend_from_slice(&0_u32.to_le_bytes());

        for tile in &layer.tilemap.tiles {
            let mut tile_flags = 0_u8;
            if tile.active {
                tile_flags |= 0b0000_0001;
            }
            if tile.flip_x {
                tile_flags |= 0b0000_0010;
            }
            if tile.flip_y {
                tile_flags |= 0b0000_0100;
            }
            data.push(tile_flags);
            data.push(tile.glyph.palette_id);
            data.extend_from_slice(&tile.glyph.glyph_id.to_le_bytes());
        }
    }

    data
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn assets_pack_contains_preloaded_glyph_tilemap_and_music_assets() {
        let bytes = build_assets_pack().expect("assets pack");
        let prelude =
            AssetsPackPrelude::from_bytes(&bytes[..ASSETS_PA_PRELUDE_SIZE]).expect("prelude");
        assert_eq!(prelude.magic, ASSETS_PA_MAGIC);
        assert_eq!(prelude.schema_version, ASSETS_PA_SCHEMA_VERSION);

        let header_start = ASSETS_PA_PRELUDE_SIZE;
        let header_end = header_start + prelude.header_len as usize;
        let header: AssetsPackHeader =
            serde_json::from_slice(&bytes[header_start..header_end]).expect("header");

        assert_eq!(header.asset_table.len(), 3);
        assert_eq!(header.preload.len(), 3);
        assert_eq!(header.asset_table[0].asset_id, STRESS_GLYPH_ASSET_ID);
        assert_eq!(header.asset_table[1].asset_id, STRESS_TILEMAP_ASSET_ID);
        assert_eq!(header.asset_table[2].asset_id, music::ASSET_ID);
        assert_eq!(header.asset_table[0].bank_type, BankType::GLYPH);
        assert_eq!(header.asset_table[0].metadata["version"], 1);
        assert_eq!(header.asset_table[1].bank_type, BankType::TILEMAP);
        assert_eq!(header.asset_table[2].bank_type, BankType::MUSIC);
        assert_eq!(header.preload[0].asset_id, STRESS_GLYPH_ASSET_ID);
        assert_eq!(header.preload[1].asset_id, STRESS_TILEMAP_ASSET_ID);
        assert_eq!(header.preload[2].asset_id, music::ASSET_ID);
        assert_eq!(header.preload[0].slot, 0);
        assert_eq!(header.preload[1].slot, 0);
        assert_eq!(header.preload[2].slot, 0);
        assert_eq!(header.asset_table[0].offset, 0);
        assert_eq!(header.asset_table[1].offset, header.asset_table[0].size);
        assert_eq!(
            header.asset_table[2].offset,
            header.asset_table[0].size + header.asset_table[1].size
        );
        assert_eq!(
            bytes.len(),
            prelude.payload_offset as usize
                + header.asset_table[0].size as usize
                + header.asset_table[1].size as usize
                + header.asset_table[2].size as usize
        );
    }
}
