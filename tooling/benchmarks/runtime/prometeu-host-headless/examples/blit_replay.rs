//! Deterministic compatibility replay; capture the oracle before changing the raster.
use prometeu_drivers::{
    GraphicsInstall, GraphicsPublication, LocalFramebufferRenderBackend, MemoryBanks,
};
use prometeu_hal::{
    BoundTilemapBankPacket, Camera2D, ComposerFramePacket, FrameId, Game2DFramePacket,
    GameSpritePacket, RenderSubmission,
};
use prometeu_hal::{
    color::Color,
    glyph::Glyph,
    glyph_bank::{GlyphBank, TileSize},
    tile::Tile,
    tilemap::TileMap,
    tilemap_bank::TilemapBank,
    tilemap_layer::{ParallaxFactor, TilemapLayer},
};
use std::{path::Path, sync::Arc};
fn bank(size: TileSize, kind: usize) -> Arc<GlyphBank> {
    let n = size as usize;
    let tiles = match kind {
        7 | 9 | 10 | 11 => 256,
        8 => 64,
        _ => 4,
    };
    let columns = tiles.min(16);
    let mut b = GlyphBank::with_palette_count(size, n * columns, n * (tiles / columns), 2);
    for (p, palette) in b.palettes.iter_mut().enumerate() {
        for (i, c) in palette.iter_mut().enumerate() {
            *c = Color::rgba(
                (i * 13 + p * 31) as u8,
                (i * 7 + p * 43) as u8,
                (i * 17 + p * 11) as u8,
                match i {
                    0 => 0,
                    2 => 1,
                    3 => 127,
                    4 => 254,
                    _ => 255,
                },
            );
        }
    }
    for y in 0..n * (tiles / columns) {
        for x in 0..n * columns {
            b.glyphs[(y / n) * columns + x / n].pixels[(y % n) * n + x % n] = match kind {
                0 => 1,
                1 => (5 + (x + y * 3) % 11) as u8,
                2 => ((x * 7 + y * 3) % 16) as u8,
                4 => {
                    if y % 4 == 0 {
                        0
                    } else {
                        (5 + (x + y) % 11) as u8
                    }
                }
                5 => {
                    if (x + 3 * y) % 8 == 0 {
                        5
                    } else {
                        0
                    }
                }
                6 => 0,
                7..=11 => {
                    let id = (y / n) * columns + x / n;
                    ((id * 17 + x * 7 + y * 11 + (x ^ y)) % 16) as u8
                }
                _ => match x / n {
                    0 => 1,
                    1 => 5 + ((x + y) % 11) as u8,
                    _ => ((x + y * 3) % 5) as u8,
                },
            };
        }
    }
    if std::env::var_os("BLIT_UNUSED_CAPACITY").is_some() {
        b.glyphs.resize_with(256, || prometeu_hal::glyph_bank::GlyphPixels {
            width: n as u16,
            height: n as u16,
            pixels: vec![1; n * n].into_boxed_slice(),
        });
        b.palettes.resize(64, b.palettes[0]);
    }
    Arc::new(b)
}
fn map(sizes: [TileSize; 4], kind: usize) -> Arc<TilemapBank> {
    Arc::new(TilemapBank {
        layers: std::array::from_fn(|layer| TilemapLayer {
            active: true,
            glyph_asset_id: layer as i32,
            tile_size: sizes[layer],
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap {
                width: 96,
                height: 64,
                tiles: (0..96 * 64)
                    .map(|i| Tile {
                        active: if kind == 11 {
                            i % 17 == 0
                        } else if kind == 9 {
                            i % 5 == 0
                        } else {
                            i % 19 != 0
                        },
                        glyph: Glyph {
                            glyph_id: (match kind {
                                7 | 9 | 11 => (i * 37 + i / 19) % 256,
                                10 => [5, 28, 131, 244][i % 4],
                                8 => (i * 29) % 64,
                                _ => i % 4,
                            }) as u16,
                            palette_id: ((i / 4) % 2) as u8,
                        },
                        flip_x: i % 2 == 0,
                        flip_y: i % 3 == 0,
                    })
                    .collect(),
            },
        }),
    })
}
fn packet(camera: (i32, i32), kind: usize) -> Game2DFramePacket {
    Game2DFramePacket::new(
        ComposerFramePacket {
            bound_tilemap_bank: Some(BoundTilemapBankPacket { bank_id: 0 }),
            camera: Camera2D { x: camera.0, y: camera.1 },
            sprites: (0..if kind == 11 { 256 } else { 32 })
                .map(|i| GameSpritePacket {
                    glyph_id: i % 4,
                    palette_id: i % 2,
                    x: (i * 37) % 660 - 10,
                    y: (i * 53) % 380 - 10,
                    layer: i % 4,
                    bank_id: i % 4,
                    flip_x: i % 2 == 0,
                    flip_y: i % 3 == 0,
                    priority: i % 4,
                })
                .collect(),
            ..Default::default()
        },
        vec![],
    )
}
// Sum pixel writes eligible for uniform fill before occlusion by later layers/sprites.
// This diagnostic runs outside composition timing.
fn uniform_area(packet: &Game2DFramePacket) -> usize {
    let resources = packet.resources.as_ref().unwrap();
    let slots = resources.layer_slots();
    resources
        .with_tilemap(|map| {
            map.layers
                .iter()
                .enumerate()
                .map(|(layer, l)| {
                    let size = l.tile_size as usize;
                    resources
                        .with_glyph(slots[layer].unwrap(), |b| {
                            l.tilemap
                                .tiles
                                .iter()
                                .enumerate()
                                .map(|(i, t)| {
                                    if !t.active {
                                        return 0;
                                    }
                                    let x = (i % l.tilemap.width) as i32 * size as i32
                                        - packet.composer.camera.x;
                                    let y = (i / l.tilemap.width) as i32 * size as i32
                                        - packet.composer.camera.y;
                                    let w = (x + size as i32).min(640) - x.max(0);
                                    let h = (y + size as i32).min(360) - y.max(0);
                                    if w <= 0 || h <= 0 {
                                        return 0;
                                    }
                                    let first = b.resolve_color(
                                        t.glyph.palette_id,
                                        b.get_pixel_index(t.glyph.glyph_id, 0, 0),
                                    );
                                    if first.is_none_or(|c| c.alpha() != 255) {
                                        return 0;
                                    }
                                    if (0..size).all(|y| {
                                        (0..size).all(|x| {
                                            b.resolve_color(
                                                t.glyph.palette_id,
                                                b.get_pixel_index(t.glyph.glyph_id, x, y),
                                            ) == first
                                        })
                                    }) {
                                        w as usize * h as usize
                                    } else {
                                        0
                                    }
                                })
                                .sum::<usize>()
                        })
                        .unwrap()
                })
                .sum()
        })
        .unwrap()
}
fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert!(
        args.len() == 3 && ["record", "check", "measure", "copy"].contains(&args[1].as_str()),
        "usage: blit_replay record|check|measure|copy DIRECTORY"
    );
    #[cfg(feature = "raster-diagnostics")]
    assert_eq!(args[1], "check", "diagnostic builds may only check the existing oracle");
    let dir = Path::new(&args[2]);
    std::fs::create_dir_all(dir).unwrap();
    let variant = std::env::var("BLIT_VARIANT").unwrap_or_else(|_| "control".into());
    let raster = match variant.as_str() {
        "normal" => None,
        "control" => {
            Some(prometeu_drivers::TileRaster { clip: false, fill: false, prepare: false })
        }
        "clip" => Some(prometeu_drivers::TileRaster { clip: true, fill: false, prepare: false }),
        "fill" => Some(prometeu_drivers::TileRaster { clip: false, fill: true, prepare: false }),
        "both" => Some(prometeu_drivers::TileRaster { clip: true, fill: true, prepare: false }),
        _ => panic!("unknown variant"),
    };
    assert!(args[1] != "record" || variant == "control");
    let mut manifest = vec![];
    let mut measurements = vec![];
    #[cfg(feature = "raster-diagnostics")]
    let mut diagnostics = vec![];
    for (scene, sizes, kind) in [
        ("uniform8", [TileSize::Size8; 4], 0),
        ("uniform16", [TileSize::Size16; 4], 0),
        ("uniform32", [TileSize::Size32; 4], 0),
        ("pattern", [TileSize::Size16; 4], 1),
        ("alpha", [TileSize::Size8; 4], 2),
        ("mixed", [TileSize::Size8, TileSize::Size16, TileSize::Size32, TileSize::Size8], 3),
        ("stripes", [TileSize::Size16; 4], 4),
        ("sparse_alpha", [TileSize::Size8; 4], 5),
        ("transparent", [TileSize::Size16; 4], 6),
        ("atlas256", [TileSize::Size16; 4], 7),
        ("atlas64", [TileSize::Size8; 4], 8),
        ("sparse_map", [TileSize::Size32; 4], 9),
        ("hot_atlas", [TileSize::Size16; 4], 10),
        ("sprites256", [TileSize::Size16; 4], 11),
    ] {
        if kind >= 4
            && ["BLIT_SET", "BLIT_SCENE", "BLIT_EXTENDED"]
                .iter()
                .all(|key| std::env::var_os(key).is_none())
        {
            continue;
        }
        if std::env::var("BLIT_SET").is_ok_and(|set| !set.split(',').any(|name| name == scene)) {
            continue;
        }
        if std::env::var("BLIT_SCENE").is_ok_and(|wanted| wanted != scene) {
            continue;
        }
        #[cfg(feature = "raster-diagnostics")]
        {
            prometeu_drivers::raster_diagnostics::reset();
            prometeu_host_raster::diagnostics::reset();
        }
        let publication = GraphicsPublication::default();
        publication.publish(vec![GraphicsInstall::Tilemap { slot: 0, bank: map(sizes, kind) }]);
        for (slot, size) in sizes.into_iter().enumerate() {
            publication.publish(vec![GraphicsInstall::Glyph {
                slot,
                asset: slot as i32,
                bank: bank(size, kind),
            }]);
        }
        let backend = LocalFramebufferRenderBackend::new(640, 360, Arc::new(MemoryBanks::new()));
        if std::env::var_os("BLIT_SCALAR").is_none() {
            backend.set_blend_row(prometeu_host_raster::blend_row);
        }
        if let Some(raster) = raster {
            backend.set_tile_raster(raster);
        }
        let mut packets = vec![];
        for camera in [(0, 0), (1, 3), (7, 7), (15, 17), (31, 33), (200, 100)] {
            let mut p = packet(camera, kind);
            publication.capture(&mut p);
            packets.push(p);
        }
        // Fixed map, same slot. Consume A and B only after installing B.
        publication.publish(vec![GraphicsInstall::Glyph {
            slot: 3,
            asset: 3,
            bank: bank(sizes[3], if kind >= 7 { kind } else { 0 }),
        }]);
        let mut a = packet((3, 5), kind);
        publication.capture(&mut a);
        publication.publish(vec![GraphicsInstall::Glyph {
            slot: 3,
            asset: 3,
            bank: bank(sizes[3], if kind >= 7 { kind } else { 2 }),
        }]);
        let mut b = packet((3, 5), kind);
        publication.capture(&mut b);
        packets.extend([a, b]);
        for (frame, p) in packets.iter().enumerate() {
            let area = uniform_area(p);
            let rendered = backend
                .render_submission(&RenderSubmission::game2d(FrameId::new(frame as u64), p.clone()))
                .unwrap();
            let bytes: Vec<u8> = rendered.pixels.iter().flat_map(|p| p.to_be_bytes()).collect();
            let file = format!("{scene}-{frame}.rgba");
            if args[1] == "record" {
                use std::io::Write;
                std::fs::OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(dir.join(&file))
                    .unwrap()
                    .write_all(&bytes)
                    .unwrap();
            } else {
                let expected = std::fs::read(dir.join(&file)).unwrap();
                assert_eq!(expected.len(), bytes.len(), "{file}: size");
                assert_eq!(
                    expected
                        .as_chunks::<4>()
                        .0
                        .iter()
                        .zip(bytes.as_chunks::<4>().0.iter())
                        .filter(|(a, b)| a != b)
                        .count(),
                    0,
                    "{file}: divergent pixels"
                );
            }
            manifest.push(serde_json::json!({"file":file,"pixels":640*360,"bytes":bytes.len(),"uniform_visible_pixel_writes":area}));
        }
        #[cfg(feature = "raster-diagnostics")]
        {
            let c = prometeu_drivers::raster_diagnostics::snapshot();
            let h = prometeu_host_raster::diagnostics::snapshot();
            let layers: Vec<_> = c
                .layers
                .iter()
                .enumerate()
                .map(|(index, l)| {
                    serde_json::json!({
                            "layer":index,"candidate_pixels":l.candidate_pixels,
                            "cache_examined":l.cache_examined,"cache_writes":l.cache_writes,
                            "indexed_examined":l.indexed_examined,"indexed_writes":l.indexed_writes,
                            "fill_examined":l.fill_examined,"fill_writes":l.fill_writes,
                    "indexed_tiles":l.indexed_tiles,"fill_tiles":l.fill_tiles,
                    "nominal_indexed_read_bytes_upper":l.indexed_examined*9,
                    "nominal_indexed_write_bytes":l.indexed_writes*4,
                    "nominal_cache_read_bytes_upper":l.cache_writes*8,
                    "nominal_cache_write_bytes":l.cache_writes*4,
                    "nominal_fill_write_bytes":l.fill_writes*4
                        })
                })
                .collect();
            diagnostics.push(serde_json::json!({"scene":scene,"frames":packets.len(),
                "probes":c.probes,"empty_misses":c.empty_misses,"collisions":c.collisions,
                "hits_prepared":c.hits_prepared,"hits_unprepared":c.hits_unprepared,
                "preparation_failures":c.preparation_failures,"prepared_bytes":c.prepared_bytes,
                "bypasses":c.bypasses,"non_cache_tiles":c.non_cache_tiles,
                "rows_empty":c.rows_empty,"rows_full":c.rows_full,"rows_mixed":c.rows_mixed,
                "neon_groups":h.neon_groups,"alpha_fallback_groups":h.alpha_fallback_groups,
                "tail_pixels":h.tail_pixels,"host_scalar_backend_pixels":h.scalar_backend_pixels,"layers":layers}));
            let last = diagnostics.last_mut().unwrap().as_object_mut().unwrap();
            last.insert("sprites".into(), serde_json::json!({"hardware_requested":c.hardware_requested,"hardware_accepted":c.hardware_accepted,"hardware_bank_rejected":c.hardware_bank_rejected,"controller_requested":c.controller_requested,"controller_accepted":c.controller_accepted,
                "packet_sprites":c.packet_sprites,"loaded_sprites":c.loaded_sprites,"attempts":c.sprite_attempts,
                "missing_bank":c.sprite_missing_bank,"missing_glyph":c.sprite_missing_glyph,"visible_processed":c.sprite_visible,
                "candidate_pixels":c.sprite_candidates,"examined_pixels":c.sprite_examined,
                "nontransparent_pixels":c.sprite_nontransparent,"unknown_alpha_pixels":c.sprite_unknown_alpha,
                "logical_assignments":c.sprite_writes,"sum_unique_pixels_per_frame":c.sprite_unique_frame_pixels,
                "nominal_read_bytes_upper":c.sprite_examined*9,"nominal_write_bytes":c.sprite_writes*4}));
        }
        if args[1] == "measure" || args[1] == "copy" {
            // Correctness and all file I/O above are outside the timed interval.
            let submissions: Vec<_> = packets
                .into_iter()
                .enumerate()
                .map(|(i, p)| RenderSubmission::game2d(FrameId::new(i as u64), p))
                .collect();
            let count =
                std::env::var("BLIT_SAMPLES").map(|v| v.parse::<usize>().unwrap()).unwrap_or(240);
            eprintln!("measure-ready {scene} {}", std::process::id());
            let mut ns = Vec::with_capacity(count);
            for i in 0..count + 120 {
                let mut start = std::time::Instant::now();
                let mut elapsed = 0;
                let mut observer = |begin| {
                    if begin {
                        start = std::time::Instant::now();
                    } else {
                        elapsed = start.elapsed().as_nanos() as u64;
                    }
                };
                let frame = if args[1] == "copy" {
                    backend.render_submission_copy_observed(
                        &submissions[i % submissions.len()],
                        &mut observer,
                    )
                } else {
                    backend.render_submission_observed(
                        &submissions[i % submissions.len()],
                        &mut observer,
                    )
                }
                .unwrap();
                std::hint::black_box(frame);
                if i >= 120 {
                    ns.push(elapsed);
                }
            }
            measurements
                .push(serde_json::json!({"scene":scene,"variant":variant,"warmup":120,"ns":ns}));
        }
    }
    #[cfg(not(feature = "raster-diagnostics"))]
    let diagnostics: Option<Vec<serde_json::Value>> = None;
    #[cfg(feature = "raster-diagnostics")]
    let diagnostics = Some(diagnostics);
    println!(
        "{}",
        serde_json::json!({"schema":1,"row_blender":if std::env::var_os("BLIT_SCALAR").is_some() { "scalar" } else { "host" },"measurements":measurements,"unused_bank_capacity":std::env::var_os("BLIT_UNUSED_CAPACITY").is_some(),"variant":variant,"mode":args[1],"frames":manifest,"width":640,"height":360,
        "oracle":"fbda72f87966a8322cc63adef80e4c67cbc23c6b","divergent_pixels":0,"diagnostics":diagnostics})
    );
}
