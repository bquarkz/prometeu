use prometeu_bytecode::{
    assembler::assemble,
    model::{Export, SyscallDecl},
    registry::Signature,
};
use prometeu_drivers::{
    ControlledWallClock, GlyphBankPoolAccess, TilemapBankPoolAccess, hardware::Hardware,
};
use prometeu_hal::{
    asset::*,
    cartridge::*,
    color::Color,
    glyph::Glyph,
    glyph_bank::{GlyphBank, TileSize},
    sprite::Sprite,
    tile::Tile,
    tilemap::TileMap,
    tilemap_bank::TilemapBank,
    tilemap_layer::{ParallaxFactor, TilemapLayer},
    tilemap_viewport_cache::{CachedTileEntry, TilemapViewportCache},
};
use prometeu_test_support::program::TestProgram;
use serde_json::json;
use std::{
    path::PathBuf,
    sync::Arc,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

pub const WIDTH: usize = 640;
pub const HEIGHT: usize = 360;

pub struct CameraFixture {
    pub tilemap: TilemapBank,
}

fn color(layer: usize, palette: u8, index: u8) -> Color {
    if index == 0 {
        return Color::TRANSPARENT;
    }
    Color::rgba(
        20 + layer as u8 * 40 + index * 3,
        25 + palette * 45 + index * 2,
        180 - index * 11,
        if index == 3 { 128 } else { 255 },
    )
}

fn pixel_index(layer: usize, glyph: u16, x: usize, y: usize) -> u8 {
    ((x + 3 * y + glyph as usize * 5 + layer) % 8) as u8
}

impl CameraFixture {
    pub fn new(profile: &str, width: usize, height: usize) -> Self {
        Self {
            tilemap: TilemapBank {
                layers: std::array::from_fn(|i| {
                    let (size, x, y) = match profile {
                        "size16" => (TileSize::Size16, 1.0, 1.0),
                        "size32" => (TileSize::Size32, 1.0, 1.0),
                        "mixed" => [
                            (TileSize::Size8, 1.0, 1.0),
                            (TileSize::Size16, 0.5, 0.75),
                            (TileSize::Size32, 0.25, 0.5),
                            (TileSize::Size16, -0.5, 2.0),
                        ][i],
                        "finite-extreme" => (TileSize::Size8, f32::MAX, -f32::MAX),
                        _ => (TileSize::Size8, 1.0, 1.0),
                    };
                    TilemapLayer {
                        active: true,
                        glyph_asset_id: 100 + i as i32,
                        tile_size: size,
                        parallax_factor: ParallaxFactor { x, y },
                        tilemap: TileMap {
                            width,
                            height,
                            tiles: (0..width * height)
                                .map(|n| Tile {
                                    active: !(n % width + n / width + i).is_multiple_of(5),
                                    glyph: Glyph {
                                        glyph_id: (n % 2) as u16,
                                        palette_id: ((n % width + 3 * (n / width)) % 4) as u8,
                                    },
                                    flip_x: n % 2 == 0,
                                    flip_y: n % 3 == 0,
                                })
                                .collect(),
                        },
                    }
                }),
            },
        }
    }

    pub fn glyph_bank(&self, layer: usize) -> GlyphBank {
        let size = self.tilemap.layers[layer].tile_size;
        let n = size as usize;
        let mut bank = GlyphBank::with_palette_count(size, 2 * n, n, 4);
        for y in 0..n {
            for x in 0..2 * n {
                bank.glyphs[x / n].pixels[y * n + x % n] =
                    pixel_index(layer, (x / n) as u16, x % n, y);
            }
        }
        for p in 0..4 {
            for k in 0..16 {
                bank.palette_mut(p).unwrap()[k] = color(layer, p, k as u8);
            }
        }
        bank
    }

    pub fn alternate_tilemap(&self) -> TilemapBank {
        let mut tilemap = self.tilemap.clone();
        for layer in &mut tilemap.layers {
            for tile in &mut layer.tilemap.tiles {
                tile.active = !tile.active;
                tile.glyph.palette_id = (tile.glyph.palette_id + 1) % 4;
            }
        }
        tilemap
    }

    fn assets(&self, second_tilemap: bool) -> (Vec<AssetEntry>, Vec<PreloadEntry>, Vec<u8>) {
        let mut entries = Vec::new();
        let mut preloads = Vec::new();
        let mut bytes = Vec::new();
        for i in 0..4 {
            let bank = self.glyph_bank(i);
            let n = bank.tile_size as usize;
            let sheet: Vec<u8> = (0..n)
                .flat_map(|y| (0..2 * n).map(move |x| (y, x)))
                .map(|(y, x)| bank.glyphs[x / n].pixels[y * n + x % n])
                .collect();
            let mut payload: Vec<u8> = sheet.chunks(2).map(|pair| pair[0] << 4 | pair[1]).collect();
            for p in 0..4 {
                for k in 0..16 {
                    payload.extend(color(i, p, k).raw().to_be_bytes());
                }
            }
            entries.push(asset(
                100 + i as i32,
                BankType::GLYPH,
                bytes.len(),
                &payload,
                sheet.len() + 4 * 16 * 4,
                json!({"tile_size": bank.tile_size as usize, "width": 2 * n, "height": n,
                    "palette_count": 4, "palette_authored": 4}),
            ));
            preloads.push(PreloadEntry { asset_id: 100 + i as i32, slot: i });
            bytes.extend(payload);
        }
        for slot in 0..if second_tilemap { 2 } else { 1 } {
            let tilemap = if slot == 0 { self.tilemap.clone() } else { self.alternate_tilemap() };
            let payload = tilemap_payload(&tilemap);
            let decoded = tilemap
                .layers
                .iter()
                .map(|l| {
                    TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1
                        + l.tilemap.tiles.len() * std::mem::size_of::<Tile>()
                })
                .sum();
            entries.push(asset(
                200 + slot as i32,
                BankType::TILEMAP,
                bytes.len(),
                &payload,
                decoded,
                json!({}),
            ));
            preloads.push(PreloadEntry { asset_id: 200 + slot as i32, slot });
            bytes.extend(payload);
        }
        (entries, preloads, bytes)
    }

    pub fn hardware(&self, second_tilemap: bool) -> Hardware {
        let (entries, _, bytes) = self.assets(second_tilemap);
        let hw = Hardware::new(Arc::new(ControlledWallClock::new(0)));
        hw.assets.initialize_for_cartridge(
            entries.clone(),
            vec![],
            AssetsPayloadSource::from_bytes(bytes),
        );
        for (i, entry) in entries.iter().enumerate() {
            let handle = hw.assets.load(entry.asset_id, if i < 4 { i } else { i - 4 }).unwrap();
            let deadline = Instant::now() + Duration::from_secs(5);
            while hw.assets.status(handle) != LoadStatus::READY {
                assert_ne!(hw.assets.status(handle), LoadStatus::ERROR);
                assert!(Instant::now() < deadline, "asset loading timed out");
                std::thread::sleep(Duration::from_millis(1));
            }
            assert_eq!(hw.assets.commit(handle), AssetOpStatus::Ok);
            hw.assets.apply_commits();
            assert_eq!(hw.assets.status(handle), LoadStatus::COMMITTED);
        }
        hw
    }

    pub fn cartridge(&self, cameras: &[(i32, i32)]) -> Cartridge {
        let directory = std::env::temp_dir().join(format!(
            "prometeu-camera-{}-{}",
            std::process::id(),
            SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()
        ));
        std::fs::create_dir_all(&directory).unwrap();
        std::fs::write(directory.join("program.pbx"), program(cameras)).unwrap();
        std::fs::write(directory.join("manifest.json"), r#"{"magic":"PMTU","cartridge_version": 2,"app_id": "00000000-0000-4000-8000-000000000014", "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000","title":"Camera regression","app_version":"1.0.0","app_mode":"Game","capabilities":["composer","gfx2d","asset"]}"#).unwrap();
        let (asset_table, preload, bytes) = self.assets(false);
        let header = serde_json::to_vec(&AssetsPackHeader { asset_table, preload }).unwrap();
        let prelude = AssetsPackPrelude {
            magic: ASSETS_PA_MAGIC,
            schema_version: ASSETS_PA_SCHEMA_VERSION,
            header_len: header.len() as u32,
            payload_offset: (ASSETS_PA_PRELUDE_SIZE + header.len()) as u64,
            flags: 0,
            reserved: 0,
            header_checksum: 0,
        };
        let mut pack = prelude.to_bytes().to_vec();
        pack.extend(header);
        pack.extend(bytes);
        std::fs::write(directory.join("assets.pa"), pack).unwrap();
        Cartridge(directory)
    }

    // Independent pixel oracle: consult canonical tiles and glyph coordinates,
    // never resolver anchors, copy offsets, cache materialization or ring indices.
    pub fn expected(
        &self,
        tilemap: Option<&TilemapBank>,
        x: i32,
        y: i32,
        overlay: bool,
    ) -> Vec<u32> {
        self.expected_over(tilemap, x, y, overlay, &vec![Color::BLACK.raw(); WIDTH * HEIGHT])
    }

    pub fn expected_over(
        &self,
        tilemap: Option<&TilemapBank>,
        x: i32,
        y: i32,
        overlay: bool,
        background: &[u32],
    ) -> Vec<u32> {
        let mut pixels = background.to_vec();
        for i in 0..4 {
            let sprite = sprites()[i];
            let size = self.tilemap.layers[i].tile_size as usize;
            for py in 0..size {
                for px in 0..size {
                    let sx = i64::from(sprite.x) + px as i64;
                    let sy = i64::from(sprite.y) + py as i64;
                    if sx < 0 || sy < 0 || sx >= WIDTH as i64 || sy >= HEIGHT as i64 {
                        continue;
                    }
                    let index = pixel_index(
                        i,
                        sprite.glyph.glyph_id,
                        if sprite.flip_x { size - 1 - px } else { px },
                        if sprite.flip_y { size - 1 - py } else { py },
                    );
                    let c = color(i, sprite.glyph.palette_id, index);
                    let pixel = &mut pixels[sy as usize * WIDTH + sx as usize];
                    *pixel = source_over_reference(*pixel, c.raw());
                }
            }
            let Some(tilemap) = tilemap else {
                continue;
            };
            let layer = &tilemap.layers[i];
            let tile_size = layer.tile_size as i64;
            let lx = i64::from(((x as f32) * layer.parallax_factor.x).floor() as i32);
            let ly = i64::from(((y as f32) * layer.parallax_factor.y).floor() as i32);
            for py in 0..HEIGHT {
                let wy = ly + py as i64;
                let ty = wy.div_euclid(tile_size);
                if ty < 0 || ty >= layer.tilemap.height as i64 {
                    continue;
                }
                for px in 0..WIDTH {
                    let wx = lx + px as i64;
                    let tx = wx.div_euclid(tile_size);
                    if tx < 0 || tx >= layer.tilemap.width as i64 {
                        continue;
                    }
                    let tile = layer.tilemap.tiles[ty as usize * layer.tilemap.width + tx as usize];
                    if !tile.active {
                        continue;
                    }
                    let (fx, fy) =
                        (wx.rem_euclid(tile_size) as usize, wy.rem_euclid(tile_size) as usize);
                    let size = tile_size as usize;
                    let index = pixel_index(
                        i,
                        tile.glyph.glyph_id,
                        if tile.flip_x { size - 1 - fx } else { fx },
                        if tile.flip_y { size - 1 - fy } else { fy },
                    );
                    let c = color(i, tile.glyph.palette_id, index);
                    let pixel = &mut pixels[py * WIDTH + px];
                    *pixel = source_over_reference(*pixel, c.raw());
                }
            }
        }
        if overlay {
            for py in 4..11 {
                for px in 3..16 {
                    pixels[py * WIDTH + px] = Color::CYAN.raw();
                }
            }
        }
        pixels
    }
}

fn asset(
    id: i32,
    kind: BankType,
    offset: usize,
    payload: &[u8],
    decoded: usize,
    metadata: serde_json::Value,
) -> AssetEntry {
    AssetEntry {
        asset_id: id,
        asset_name: format!("camera-{id}"),
        bank_type: kind,
        offset: offset as u64,
        size: payload.len() as u64,
        decoded_size: decoded as u64,
        codec: AssetCodec::None,
        metadata,
    }
}

pub fn tilemap_payload(tilemap: &TilemapBank) -> Vec<u8> {
    let mut bytes = TILEMAP_PAYLOAD_MAGIC_V1.to_vec();
    bytes.extend(TILEMAP_PAYLOAD_VERSION_V1.to_le_bytes());
    bytes.extend(4_u16.to_le_bytes());
    bytes.extend(0_u32.to_le_bytes());
    for layer in &tilemap.layers {
        bytes.push(u8::from(layer.active));
        bytes.extend(layer.glyph_asset_id.to_le_bytes());
        bytes.push(layer.tile_size as u8);
        bytes.extend(0_u16.to_le_bytes());
        bytes.extend(layer.parallax_factor.x.to_le_bytes());
        bytes.extend(layer.parallax_factor.y.to_le_bytes());
        bytes.extend((layer.tilemap.width as u32).to_le_bytes());
        bytes.extend((layer.tilemap.height as u32).to_le_bytes());
        bytes.extend((layer.tilemap.tiles.len() as u32).to_le_bytes());
        bytes.extend(0_u32.to_le_bytes());
        for tile in &layer.tilemap.tiles {
            bytes.push(
                u8::from(tile.active) | (u8::from(tile.flip_x) << 1) | (u8::from(tile.flip_y) << 2),
            );
            bytes.push(tile.glyph.palette_id);
            bytes.extend(tile.glyph.glyph_id.to_le_bytes());
        }
    }
    bytes
}

// Independent straight-alpha reference for camera pixel comparisons.
fn source_over_reference(dst: u32, src: u32) -> u32 {
    let source = src.to_be_bytes();
    let target = dst.to_be_bytes();
    let a = u64::from(source[3]);
    if a == 0 {
        return dst;
    }
    let b = u64::from(target[3]);
    let out_alpha = a * 255 + b * (255 - a);
    let mut result = [0; 4];
    for i in 0..3 {
        result[i] = ((u64::from(source[i]) * a * 255
            + u64::from(target[i]) * b * (255 - a)
            + out_alpha / 2)
            / out_alpha) as u8;
    }
    result[3] = ((out_alpha + 127) / 255) as u8;
    u32::from_be_bytes(result)
}

#[test]
fn camera_reference_composes_straight_alpha() {
    assert_eq!(source_over_reference(0x0000ffff, 0xffffff80), 0x8080ffff);
    assert_eq!(source_over_reference(0x0000ff80, 0xffffff80), 0xaaaaffc0);
    assert_eq!(source_over_reference(0x11223344, 0xffffff00), 0x11223344);
    assert_eq!(source_over_reference(0x11223344, 0xaabbccff), 0xaabbccff);
}

pub fn sprites() -> [Sprite; 4] {
    std::array::from_fn(|i| Sprite {
        glyph: Glyph { glyph_id: 1, palette_id: 3 },
        x: [11, 620, -5, 35][i],
        y: [17, 345, 20, -3][i],
        layer: i as u8,
        bank_id: i as u8,
        active: true,
        flip_x: i % 2 == 0,
        flip_y: i % 2 == 1,
        priority: 2,
    })
}

pub fn assert_pixels(actual: &[u32], expected: &[u32]) {
    assert_eq!(actual.len(), expected.len());
    assert_eq!(
        actual.iter().zip(expected).position(|(a, b)| a != b),
        None,
        "first mismatched pixel"
    );
}

pub fn assert_cache(cache: &TilemapViewportCache, tilemap: &TilemapBank) {
    for i in 0..4 {
        let (ox, oy) = cache.layers[i].logical_origin();
        let layer = &tilemap.layers[i];
        for y in 0..cache.height() {
            for x in 0..cache.width() {
                let (sx, sy) = (i64::from(ox) + x as i64, i64::from(oy) + y as i64);
                let expected = if sx < 0
                    || sy < 0
                    || sx >= layer.tilemap.width as i64
                    || sy >= layer.tilemap.height as i64
                {
                    CachedTileEntry::default()
                } else {
                    let tile = layer.tilemap.tiles[sy as usize * layer.tilemap.width + sx as usize];
                    CachedTileEntry {
                        active: tile.active,
                        glyph_id: tile.glyph.glyph_id,
                        palette_id: tile.glyph.palette_id,
                        glyph_asset_id: layer.glyph_asset_id,
                        flags: u8::from(tile.flip_x) | (u8::from(tile.flip_y) << 1),
                    }
                };
                assert_eq!(cache.layers[i].entry(x, y), expected, "layer={i} cell=({x},{y})");
            }
        }
    }
}

fn program(cameras: &[(i32, i32)]) -> Vec<u8> {
    let mut source = String::from("PUSH_I32 0\nHOSTCALL 0\nPOP_N 1\n");
    for &(x, y) in cameras {
        source += &format!("PUSH_I32 {x}\nPUSH_I32 {y}\nHOSTCALL 1\n");
        for sprite in sprites() {
            source += &format!(
                "PUSH_I32 1\nPUSH_I32 3\nPUSH_I32 {}\nPUSH_I32 {}\nPUSH_I32 {}\nPUSH_I32 {}\nPUSH_BOOL {}\nPUSH_BOOL {}\nPUSH_I32 2\nHOSTCALL 2\nPOP_N 1\n",
                sprite.x,
                sprite.y,
                sprite.layer,
                sprite.bank_id,
                u8::from(sprite.flip_x),
                u8::from(sprite.flip_y)
            );
        }
        source += &format!(
            "PUSH_I32 3\nPUSH_I32 4\nPUSH_I32 13\nPUSH_I32 7\nPUSH_I32 {}\nHOSTCALL 3\nFRAME_SYNC\n",
            Color::CYAN.raw()
        );
    }
    source += "RET";
    let mut program = TestProgram::single(assemble(&source).unwrap(), Signature::default(), 0, 32);
    program.exports = vec![Export { symbol: "main".into(), func_idx: 0 }];
    program.syscalls = [
        ("composer", "bind_tilemap_bank", 1, 1),
        ("composer", "set_camera", 2, 0),
        ("composer", "emit_screen_sprite", 9, 1),
        ("gfx2d", "fill_rect", 5, 0),
    ]
    .into_iter()
    .map(|(m, n, a, r)| SyscallDecl {
        module: m.into(),
        name: n.into(),
        version: 1,
        arg_slots: a,
        ret_slots: r,
    })
    .collect();
    program.serialize()
}

pub struct Cartridge(pub PathBuf);
impl Drop for Cartridge {
    fn drop(&mut self) {
        std::fs::remove_dir_all(&self.0).unwrap();
    }
}

pub fn assert_resident_identity(
    hw: &Hardware,
    tilemaps: &[Arc<TilemapBank>],
    glyphs: &[Arc<GlyphBank>],
) {
    for (slot, tilemap) in tilemaps.iter().enumerate() {
        assert!(Arc::ptr_eq(tilemap, &hw.memory_banks.tilemap_bank_slot(slot).unwrap()));
    }
    for (slot, glyph) in glyphs.iter().enumerate() {
        assert!(Arc::ptr_eq(glyph, &hw.memory_banks.glyph_bank_slot(slot).unwrap()));
    }
}
