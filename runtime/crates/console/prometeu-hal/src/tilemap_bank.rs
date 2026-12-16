use crate::tilemap_layer::TilemapLayer;

#[derive(Clone, Debug)]
/// Canonical tilemap data for the four hardware backgrounds.
pub struct TilemapBank {
    pub layers: [TilemapLayer; 4],
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::asset::AssetId;
    use crate::glyph::Glyph;
    use crate::glyph_bank::TileSize;
    use crate::tile::Tile;
    use crate::tilemap::TileMap;
    use crate::tilemap_layer::ParallaxFactor;

    fn layer(
        glyph_asset_id: AssetId,
        parallax_x: f32,
        parallax_y: f32,
        glyph_id: u16,
    ) -> TilemapLayer {
        TilemapLayer {
            active: true,
            glyph_asset_id,
            tile_size: TileSize::Size16,
            parallax_factor: ParallaxFactor { x: parallax_x, y: parallax_y },
            tilemap: TileMap {
                width: 1,
                height: 1,
                tiles: vec![Tile {
                    active: true,
                    glyph: Glyph { glyph_id, palette_id: 1 },
                    flip_x: false,
                    flip_y: false,
                }],
            },
        }
    }

    #[test]
    fn tilemap_bank_owns_exactly_four_layers() {
        let tilemap = TilemapBank {
            layers: [
                layer(0, 1.0, 1.0, 10),
                layer(1, 0.5, 1.0, 11),
                layer(2, 1.0, 0.5, 12),
                layer(3, 0.25, 0.25, 13),
            ],
        };

        assert_eq!(tilemap.layers.len(), 4);
        assert_eq!(tilemap.layers[3].tilemap.tiles[0].glyph.glyph_id, 13);
    }
}
