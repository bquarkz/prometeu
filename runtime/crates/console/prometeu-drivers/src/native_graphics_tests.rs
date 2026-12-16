use crate::{Gfx, GlyphBankPoolInstaller, MemoryBanks};
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
use prometeu_hal::graphics_contract::{FRAME_BYTES, HEIGHT, PIXELS, WIDTH};
use prometeu_hal::tile::Tile;
use prometeu_hal::tilemap::TileMap;
use prometeu_hal::tilemap_bank::TilemapBank;
use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
use prometeu_hal::tilemap_viewport_cache::TilemapViewportCache;
use prometeu_hal::tilemap_viewport_resolver::TilemapViewportResolver;
use std::sync::Arc;

#[test]
fn native_allocation_stride_corners_and_external_coordinates() {
    let mut gfx = Gfx::new(WIDTH, HEIGHT, Arc::new(MemoryBanks::new()));
    assert_eq!(gfx.publication_count(), 0);
    gfx.clear(Color::BLACK);
    for (x, y) in [(0, 0), (639, 0), (0, 359), (639, 359)] {
        gfx.draw_pixel(x, y, Color::RED);
    }
    for (x, y) in [(-1, 0), (640, 359), (639, 360), (0, -1)] {
        gfx.draw_pixel(x, y, Color::GREEN);
    }
    assert_eq!(gfx.publication_count(), 0, "drawing is not a complete publication");
    gfx.present();
    assert_eq!(gfx.publication_count(), 1);
    let front = gfx.front_buffer();
    assert_eq!(gfx.size(), (640, 360));
    assert_eq!(front.len(), PIXELS);
    assert_eq!(std::mem::size_of_val(front), FRAME_BYTES);
    for index in [0, 639, 359 * WIDTH, PIXELS - 1] {
        assert_eq!(front[index], Color::RED.raw());
    }
    assert_eq!(front.iter().filter(|&&p| p == Color::RED.raw()).count(), 4);
    gfx.present();
    assert_eq!(gfx.publication_count(), 2, "each complete swap is a publication");
}

#[test]
fn native_tile_edges_and_mixed_camera_layers_cover_every_corner() {
    for sizes in [
        [TileSize::Size8; 4],
        [TileSize::Size16; 4],
        [TileSize::Size32; 4],
        [TileSize::Size8, TileSize::Size16, TileSize::Size32, TileSize::Size8],
    ] {
        let banks = Arc::new(MemoryBanks::new());
        let colors = [Color::RED, Color::GREEN, Color::BLUE, Color::WHITE];
        for i in 0..4 {
            let n = sizes[i] as usize;
            let mut bank = GlyphBank::new(sizes[i], n, n);
            bank.palettes[0][1] = colors[i];
            bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
            banks.install_glyph_bank(i, Arc::new(bank));
        }
        let tilemap = TilemapBank {
            layers: std::array::from_fn(|i| TilemapLayer {
                active: true,
                glyph_asset_id: i as i32,
                tile_size: sizes[i],
                parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
                tilemap: TileMap {
                    width: 160,
                    height: 120,
                    tiles: vec![
                        Tile {
                            active: true,
                            glyph: Glyph { glyph_id: 0, palette_id: 0 },
                            flip_x: true,
                            flip_y: true,
                        };
                        160 * 120
                    ],
                },
            }),
        };
        let min = sizes.iter().map(|s| *s as usize).min().unwrap();
        let (cw, ch) = (WIDTH.div_ceil(min) + 5, HEIGHT.div_ceil(min) + 4);
        let mut cache = TilemapViewportCache::new(&tilemap, cw, ch);
        let mut resolver = TilemapViewportResolver::new(
            WIDTH as i32,
            HEIGHT as i32,
            cw,
            ch,
            min as i32 - 4,
            min as i32 + 4,
        );
        let mut gfx = Gfx::new(WIDTH, HEIGHT, banks);
        for (x, y) in [(0, 0), (1, 1), (7, 7), (15, 15), (31, 31), (400, 300), (2, 3)] {
            let update = resolver.update(&tilemap, x, y);
            for request in &update.copy_requests {
                cache.move_layer_window_to(
                    request.layer_index,
                    request.cache_origin_tile_x,
                    request.cache_origin_tile_y,
                );
            }
            cache.materialize_all_layers(&tilemap);
            gfx.render_from_tilemap_cache(&cache, &update, &[0, 1, 2, 3]);
            gfx.present();
            // Every pixel, including rows 352..359, must be supplied by the last layer.
            assert!(
                gfx.front_buffer().iter().all(|&p| p == Color::WHITE.raw()),
                "sizes={sizes:?}, camera=({x},{y})"
            );
        }
    }
}

#[test]
fn cache_tiles_are_clipped_in_wide_coordinates_before_local_pixel_drawing() {
    let banks = Arc::new(MemoryBanks::new());
    let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
    bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
    bank.palettes[0][1] = Color::WHITE;
    banks.install_glyph_bank(0, Arc::new(bank));
    let tilemap = TilemapBank {
        layers: std::array::from_fn(|_| TilemapLayer {
            active: true,
            glyph_asset_id: 0,
            tile_size: TileSize::Size8,
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap {
                width: 128,
                height: 128,
                tiles: vec![
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 0, palette_id: 0 },
                        flip_x: false,
                        flip_y: false,
                    };
                    128 * 128
                ],
            },
        }),
    };
    let mut resolver = TilemapViewportResolver::new(640, 360, 85, 49, 4, 12);
    let mut cache = TilemapViewportCache::new(&tilemap, 85, 49);
    cache.materialize_all_layers(&tilemap);
    let mut gfx = Gfx::new(WIDTH, HEIGHT, banks);
    let mut update = resolver.update(&tilemap, 0, 0);
    gfx.render_from_tilemap_cache(&cache, &update, &[0; 4]);
    gfx.present();
    assert!(gfx.front_buffer().iter().all(|&p| p == Color::WHITE.raw()));
    for offset in [i64::from(i32::MIN), i64::from(i32::MAX), -(1_i64 << 37), 1_i64 << 37] {
        for vertical in [false, true] {
            for copy in &mut update.copy_requests {
                copy.source_offset_x_px = if vertical { 0 } else { offset };
                copy.source_offset_y_px = if vertical { offset } else { 0 };
            }
            gfx.render_from_tilemap_cache(&cache, &update, &[0; 4]);
            gfx.present();
            assert!(
                gfx.front_buffer().iter().all(|&p| p == Color::BLACK.raw()),
                "off-tilemap offset={offset}, vertical={vertical}"
            );
        }
    }
}
