use crate::glyph_bank::TileSize;
use crate::tilemap_bank::TilemapBank;
use crate::tilemap_viewport_cache::ViewportRegion;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct TileAnchor {
    pub x: i32,
    pub y: i32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CacheRefreshRequest {
    InvalidateLayer { layer_index: usize },
    RefreshLine { layer_index: usize, cache_y: usize },
    RefreshColumn { layer_index: usize, cache_x: usize },
    RefreshRegion { layer_index: usize, region: ViewportRegion },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LayerCopyRequest {
    pub layer_index: usize,
    pub tile_size: TileSize,
    pub viewport_width_px: i32,
    pub viewport_height_px: i32,
    pub source_offset_x_px: i64,
    pub source_offset_y_px: i64,
    pub cache_origin_tile_x: i32,
    pub cache_origin_tile_y: i32,
    pub camera_x_px: i32,
    pub camera_y_px: i32,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ResolverUpdate {
    pub master_anchor: TileAnchor,
    pub layer_anchors: [TileAnchor; 1],
    pub refresh_requests: Vec<CacheRefreshRequest>,
    pub copy_requests: [LayerCopyRequest; 1],
}

#[derive(Clone, Debug)]
pub struct TilemapViewportResolver {
    viewport_width_px: i32,
    viewport_height_px: i32,
    cache_width_tiles: usize,
    cache_height_tiles: usize,
    hysteresis_safe_px: i32,
    hysteresis_trigger_px: i32,
    initialized: bool,
    master_anchor: TileAnchor,
    layer_anchors: [TileAnchor; 1],
    #[cfg(test)]
    axis_evaluations: usize,
}

impl TilemapViewportResolver {
    pub fn new(
        viewport_width_px: i32,
        viewport_height_px: i32,
        cache_width_tiles: usize,
        cache_height_tiles: usize,
        hysteresis_safe_px: i32,
        hysteresis_trigger_px: i32,
    ) -> Self {
        Self {
            viewport_width_px,
            viewport_height_px,
            cache_width_tiles,
            cache_height_tiles,
            hysteresis_safe_px,
            hysteresis_trigger_px,
            initialized: false,
            master_anchor: TileAnchor::default(),
            layer_anchors: [TileAnchor::default(); 1],
            #[cfg(test)]
            axis_evaluations: 0,
        }
    }

    pub fn reset_tilemap(&mut self) -> Vec<CacheRefreshRequest> {
        self.initialized = false;
        vec![CacheRefreshRequest::InvalidateLayer { layer_index: 0 }]
    }

    pub fn update(
        &mut self,
        tilemap: &TilemapBank,
        camera_x_px: i32,
        camera_y_px: i32,
    ) -> ResolverUpdate {
        self.update_with_origin(tilemap, camera_x_px, camera_y_px, 0, 0)
    }

    pub fn update_with_origin(
        &mut self,
        tilemap: &TilemapBank,
        camera_x_px: i32,
        camera_y_px: i32,
        origin_x_px: i32,
        origin_y_px: i32,
    ) -> ResolverUpdate {
        let mut refresh_requests = Vec::new();
        #[cfg(test)]
        {
            self.axis_evaluations = 0;
        }
        let camera_center_x =
            i64::from(camera_x_px) - i64::from(origin_x_px) + i64::from(self.viewport_width_px / 2);
        let camera_center_y = i64::from(camera_y_px) - i64::from(origin_y_px)
            + i64::from(self.viewport_height_px / 2);

        let layer_inputs: [(i64, i64, i64, i64, i64); 1] = std::array::from_fn(|i| {
            let layer = &tilemap.layers[i];
            let tile_size_px = layer.tile_size as i64;
            let layer_camera_x_px =
                i64::from(((camera_x_px as f32) * layer.parallax_factor.x).floor() as i32)
                    - i64::from(origin_x_px);
            let layer_camera_y_px =
                i64::from(((camera_y_px as f32) * layer.parallax_factor.y).floor() as i32)
                    - i64::from(origin_y_px);
            let layer_center_x_px = layer_camera_x_px + i64::from(self.viewport_width_px / 2);
            let layer_center_y_px = layer_camera_y_px + i64::from(self.viewport_height_px / 2);
            (
                tile_size_px,
                layer_camera_x_px,
                layer_camera_y_px,
                layer_center_x_px,
                layer_center_y_px,
            )
        });

        if !self.initialized {
            self.master_anchor = self.initial_anchor(
                tilemap.layers[0].tilemap.width,
                tilemap.layers[0].tilemap.height,
                tilemap.layers[0].tile_size as i64,
                camera_center_x,
                camera_center_y,
            );

            for (layer_index, layer) in tilemap.layers.iter().enumerate() {
                let (_, _, _, layer_center_x_px, layer_center_y_px) = layer_inputs[layer_index];
                self.layer_anchors[layer_index] = self.initial_anchor(
                    layer.tilemap.width,
                    layer.tilemap.height,
                    layer.tile_size as i64,
                    layer_center_x_px,
                    layer_center_y_px,
                );
                refresh_requests.push(CacheRefreshRequest::RefreshRegion {
                    layer_index,
                    region: ViewportRegion::new(
                        0,
                        0,
                        self.cache_width_tiles,
                        self.cache_height_tiles,
                    ),
                });
            }

            self.initialized = true;
        } else {
            let layer0 = &tilemap.layers[0];
            self.master_anchor = self.advance_anchor(
                self.master_anchor,
                camera_center_x,
                camera_center_y,
                layer0.tile_size as i64,
                layer0.tilemap.width,
                layer0.tilemap.height,
            );

            for (layer_index, layer) in tilemap.layers.iter().enumerate() {
                let previous = self.layer_anchors[layer_index];
                let (tile_size_px, _, _, layer_center_x_px, layer_center_y_px) =
                    layer_inputs[layer_index];
                let next = self.advance_anchor(
                    previous,
                    layer_center_x_px,
                    layer_center_y_px,
                    tile_size_px,
                    layer.tilemap.width,
                    layer.tilemap.height,
                );
                self.layer_anchors[layer_index] = next;
                self.emit_refresh_requests(layer_index, previous, next, &mut refresh_requests);
            }
        }

        let copy_requests = std::array::from_fn(|layer_index| {
            let layer = &tilemap.layers[layer_index];
            let (tile_size_px, layer_camera_x_px, layer_camera_y_px, _, _) =
                layer_inputs[layer_index];
            let anchor = self.layer_anchors[layer_index];
            let cache_origin_tile_x = anchor.x - (self.cache_width_tiles as i32 / 2);
            let cache_origin_tile_y = anchor.y - (self.cache_height_tiles as i32 / 2);
            let cache_origin_x_px = i64::from(cache_origin_tile_x) * tile_size_px;
            let cache_origin_y_px = i64::from(cache_origin_tile_y) * tile_size_px;

            LayerCopyRequest {
                layer_index,
                tile_size: layer.tile_size,
                viewport_width_px: self.viewport_width_px,
                viewport_height_px: self.viewport_height_px,
                source_offset_x_px: layer_camera_x_px - cache_origin_x_px,
                source_offset_y_px: layer_camera_y_px - cache_origin_y_px,
                cache_origin_tile_x,
                cache_origin_tile_y,
                camera_x_px: layer_camera_x_px.clamp(i64::from(i32::MIN), i64::from(i32::MAX))
                    as i32,
                camera_y_px: layer_camera_y_px.clamp(i64::from(i32::MIN), i64::from(i32::MAX))
                    as i32,
            }
        });

        ResolverUpdate {
            master_anchor: self.master_anchor,
            layer_anchors: self.layer_anchors,
            refresh_requests,
            copy_requests,
        }
    }

    fn initial_anchor(
        &mut self,
        tilemap_width_tiles: usize,
        tilemap_height_tiles: usize,
        tile_size_px: i64,
        camera_center_x_px: i64,
        camera_center_y_px: i64,
    ) -> TileAnchor {
        #[cfg(test)]
        {
            self.axis_evaluations += 2;
        }
        TileAnchor {
            x: Self::clamp_axis(
                camera_center_x_px.div_euclid(tile_size_px),
                tilemap_width_tiles,
                self.cache_width_tiles,
            ),
            y: Self::clamp_axis(
                camera_center_y_px.div_euclid(tile_size_px),
                tilemap_height_tiles,
                self.cache_height_tiles,
            ),
        }
    }

    fn advance_anchor(
        &mut self,
        current: TileAnchor,
        camera_center_x_px: i64,
        camera_center_y_px: i64,
        tile_size_px: i64,
        tilemap_width_tiles: usize,
        tilemap_height_tiles: usize,
    ) -> TileAnchor {
        #[cfg(test)]
        {
            self.axis_evaluations += 2;
        }
        let next_x = self.advance_axis(current.x, camera_center_x_px, tile_size_px);
        let next_y = self.advance_axis(current.y, camera_center_y_px, tile_size_px);
        TileAnchor {
            x: Self::clamp_axis(next_x, tilemap_width_tiles, self.cache_width_tiles),
            y: Self::clamp_axis(next_y, tilemap_height_tiles, self.cache_height_tiles),
        }
    }

    fn advance_axis(&self, current: i32, camera_center_px: i64, tile_size_px: i64) -> i64 {
        // This is the first tile step whose drift is inside either stopping band.
        // The half-tile floor prevents a mixed-size layer from stepping back again.
        let bound = i64::from(self.hysteresis_safe_px.max(self.hysteresis_trigger_px))
            .max(tile_size_px / 2);
        let current = i64::from(current);
        let drift = camera_center_px - (current * tile_size_px + tile_size_px / 2);
        if drift > bound {
            current + (drift - bound + tile_size_px - 1) / tile_size_px
        } else if drift < -bound {
            current - (-drift - bound + tile_size_px - 1) / tile_size_px
        } else {
            current
        }
    }

    fn clamp_axis(proposed: i64, tilemap_tiles: usize, cache_tiles: usize) -> i32 {
        let min = (cache_tiles / 2) as i64;
        let max = tilemap_tiles.saturating_sub(cache_tiles) as i64 + min;
        // Int32 camera centers divided by tiles >= 8 and runtime-sized caches
        // yield Int32 anchors, even when a serialized tilemap dimension is u32::MAX.
        i32::try_from(proposed.clamp(min, max)).expect("viewport anchor must fit Int32")
    }

    fn emit_refresh_requests(
        &self,
        layer_index: usize,
        previous: TileAnchor,
        next: TileAnchor,
        requests: &mut Vec<CacheRefreshRequest>,
    ) {
        let delta_x = next.x - previous.x;
        let delta_y = next.y - previous.y;

        if delta_x.unsigned_abs() as usize >= self.cache_width_tiles
            || delta_y.unsigned_abs() as usize >= self.cache_height_tiles
        {
            requests.push(CacheRefreshRequest::RefreshRegion {
                layer_index,
                region: ViewportRegion::new(0, 0, self.cache_width_tiles, self.cache_height_tiles),
            });
            return;
        }

        if delta_x == 0 && delta_y == 0 {
            return;
        }

        if delta_x == 0 {
            self.emit_line_requests(layer_index, delta_y, requests);
            return;
        }

        if delta_y == 0 {
            self.emit_column_requests(layer_index, delta_x, requests);
            return;
        }

        self.emit_corner_region_requests(layer_index, delta_x, delta_y, requests);
    }

    fn emit_line_requests(
        &self,
        layer_index: usize,
        delta_y: i32,
        requests: &mut Vec<CacheRefreshRequest>,
    ) {
        let count = delta_y.unsigned_abs() as usize;
        if delta_y > 0 {
            for offset in 0..count {
                requests.push(CacheRefreshRequest::RefreshLine {
                    layer_index,
                    cache_y: self.cache_height_tiles - count + offset,
                });
            }
        } else {
            for cache_y in 0..count {
                requests.push(CacheRefreshRequest::RefreshLine { layer_index, cache_y });
            }
        }
    }

    fn emit_column_requests(
        &self,
        layer_index: usize,
        delta_x: i32,
        requests: &mut Vec<CacheRefreshRequest>,
    ) {
        let count = delta_x.unsigned_abs() as usize;
        if delta_x > 0 {
            for offset in 0..count {
                requests.push(CacheRefreshRequest::RefreshColumn {
                    layer_index,
                    cache_x: self.cache_width_tiles - count + offset,
                });
            }
        } else {
            for cache_x in 0..count {
                requests.push(CacheRefreshRequest::RefreshColumn { layer_index, cache_x });
            }
        }
    }

    fn emit_corner_region_requests(
        &self,
        layer_index: usize,
        delta_x: i32,
        delta_y: i32,
        requests: &mut Vec<CacheRefreshRequest>,
    ) {
        let width = delta_x.unsigned_abs() as usize;
        let height = delta_y.unsigned_abs() as usize;

        let primary_x = if delta_x > 0 { self.cache_width_tiles - width } else { 0 };
        requests.push(CacheRefreshRequest::RefreshRegion {
            layer_index,
            region: ViewportRegion::new(primary_x, 0, width, self.cache_height_tiles),
        });

        let secondary_y = if delta_y > 0 { self.cache_height_tiles - height } else { 0 };
        let secondary_x = if delta_x > 0 { 0 } else { width };
        let secondary_width = self.cache_width_tiles.saturating_sub(width);

        if secondary_width > 0 {
            requests.push(CacheRefreshRequest::RefreshRegion {
                layer_index,
                region: ViewportRegion::new(secondary_x, secondary_y, secondary_width, height),
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::asset::AssetId;
    use crate::glyph::Glyph;
    use crate::glyph_bank::TileSize;
    use crate::tile::Tile;
    use crate::tilemap::TileMap;
    use crate::tilemap_layer::{ParallaxFactor, TilemapLayer};

    fn make_layer(
        tile_size: TileSize,
        parallax_x: f32,
        parallax_y: f32,
        width: usize,
        height: usize,
    ) -> TilemapLayer {
        let mut tiles = Vec::new();
        for i in 0..(width * height) {
            tiles.push(Tile {
                active: true,
                glyph: Glyph { glyph_id: i as u16, palette_id: 0 },
                flip_x: false,
                flip_y: false,
            });
        }

        TilemapLayer {
            active: true,
            glyph_asset_id: 1 as AssetId,
            tile_size,
            parallax_factor: ParallaxFactor { x: parallax_x, y: parallax_y },
            tilemap: TileMap { width, height, tiles },
        }
    }

    fn make_tilemap() -> TilemapBank {
        TilemapBank { layers: [make_layer(TileSize::Size16, 1.0, 1.0, 64, 64)] }
    }

    #[test]
    fn first_update_initializes_master_and_layer_anchors() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let update = resolver.update(&tilemap, 0, 0);

        assert_eq!(update.master_anchor, TileAnchor { x: 22, y: 13 });
        assert_eq!(update.layer_anchors[0], TileAnchor { x: 22, y: 13 });
        assert_eq!(update.refresh_requests.len(), 1);
    }

    #[test]
    fn per_layer_copy_requests_follow_parallax_factor() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let update = resolver.update(&tilemap, 32, 48);

        assert_eq!(update.copy_requests[0].camera_x_px, 32);
        assert_eq!(update.copy_requests[0].camera_y_px, 48);
        let mut shifted = make_tilemap();
        shifted.layers[0].parallax_factor = ParallaxFactor { x: 0.5, y: 0.5 };
        let shifted = resolver.update(&shifted, 32, 48);
        assert_eq!(shifted.copy_requests[0].camera_x_px, 16);
        assert_eq!(shifted.copy_requests[0].camera_y_px, 24);
    }

    #[test]
    fn hysteresis_prevents_small_back_and_forth_refresh_churn() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let _ = resolver.update(&tilemap, 0, 0);
        let update = resolver.update(&tilemap, 8, 0);

        assert!(update.refresh_requests.is_empty());
        assert_eq!(update.master_anchor, TileAnchor { x: 22, y: 13 });
    }

    #[test]
    fn repeated_high_speed_movement_advances_in_tile_steps() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let _ = resolver.update(&tilemap, 0, 0);
        let update = resolver.update(&tilemap, 64, 0);

        assert!(update.master_anchor.x > 22);
        assert!(update.refresh_requests.iter().any(|request| matches!(
            request,
            CacheRefreshRequest::RefreshColumn { layer_index: 0, .. }
                | CacheRefreshRequest::RefreshRegion { layer_index: 0, .. }
        )));
    }

    #[test]
    fn anchors_clamp_near_tilemap_edges() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let update = resolver.update(&tilemap, 10_000, 10_000);

        assert_eq!(update.master_anchor, TileAnchor { x: 41, y: 50 });
        assert_eq!(update.layer_anchors[0], TileAnchor { x: 41, y: 50 });
    }

    #[test]
    fn corner_trigger_converts_to_non_overlapping_region_requests() {
        let tilemap = make_tilemap();
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let _ = resolver.update(&tilemap, 0, 0);
        let update = resolver.update(&tilemap, 64, 80);

        let regions: Vec<_> = update
            .refresh_requests
            .iter()
            .filter_map(|request| match request {
                CacheRefreshRequest::RefreshRegion { layer_index: 0, region } => Some(*region),
                _ => None,
            })
            .collect();

        assert_eq!(regions.len(), 2);
        assert_eq!(regions[0].x + regions[0].width, 45);
        assert_eq!(regions[0].height, 27);
        assert_eq!(regions[1].width, 44);
        assert_eq!(regions[1].height, 2);
    }

    #[test]
    fn reset_tilemap_requests_full_invalidation_for_all_layers() {
        let mut resolver = TilemapViewportResolver::new(
            crate::graphics_contract::WIDTH as i32,
            crate::graphics_contract::HEIGHT as i32,
            45,
            27,
            12,
            20,
        );

        let requests = resolver.reset_tilemap();

        assert_eq!(requests.len(), 1);
        assert!(
            requests
                .iter()
                .all(|request| matches!(request, CacheRefreshRequest::InvalidateLayer { .. }))
        );
    }

    fn uniform_tilemap(width: usize, height: usize) -> TilemapBank {
        TilemapBank {
            layers: std::array::from_fn(|_| make_layer(TileSize::Size8, 1.0, 1.0, width, height)),
        }
    }

    fn native_resolver() -> TilemapViewportResolver {
        TilemapViewportResolver::new(640, 360, 85, 49, 4, 12)
    }

    fn refresh_area(update: &ResolverUpdate, width: usize, height: usize) -> usize {
        update
            .refresh_requests
            .iter()
            .map(|request| match request {
                CacheRefreshRequest::RefreshLine { cache_y, .. } => {
                    assert!(*cache_y < height);
                    width
                }
                CacheRefreshRequest::RefreshColumn { cache_x, .. } => {
                    assert!(*cache_x < width);
                    height
                }
                CacheRefreshRequest::RefreshRegion { region, .. } => {
                    assert!(region.x + region.width <= width);
                    assert!(region.y + region.height <= height);
                    region.width * region.height
                }
                CacheRefreshRequest::InvalidateLayer { .. } => 0,
            })
            .sum()
    }

    #[test]
    fn arithmetic_advancement_matches_iterative_stopping_bands() {
        // Independent reference retains the old step-by-step stopping rules,
        // using small inputs where the original arithmetic is defined.
        for tile in [8_i64, 16, 32] {
            for (safe, trigger) in [(4, 12), (12, 20), (28, 36), (40, 4)] {
                let resolver = TilemapViewportResolver::new(640, 360, 85, 49, safe, trigger);
                for previous in -5..=5 {
                    for center in -128..=128 {
                        let mut expected = i64::from(previous);
                        loop {
                            let drift = center - (expected * tile + tile / 2);
                            if drift.abs() <= i64::from(safe) {
                                break;
                            }
                            let threshold = i64::from(trigger).max(tile / 2);
                            if drift > threshold {
                                expected += 1;
                            } else if drift < -threshold {
                                expected -= 1;
                            } else {
                                break;
                            }
                        }
                        assert_eq!(resolver.advance_axis(previous, center, tile), expected);
                    }
                }
            }
        }
    }

    #[test]
    fn hysteresis_retains_history_and_partial_columns_at_the_trigger() {
        let tilemap = uniform_tilemap(512, 256);
        let mut cold = native_resolver();
        assert_eq!(cold.update(&tilemap, 24, 0).master_anchor.x, 43);
        let mut warm = native_resolver();
        warm.update(&tilemap, 0, 0);
        let held = warm.update(&tilemap, 24, 0);
        assert_eq!(held.master_anchor.x, 42);
        assert!(held.refresh_requests.is_empty());
        assert!(warm.update(&tilemap, 32, 0).refresh_requests.is_empty());
        let right = warm.update(&tilemap, 33, 0);
        assert_eq!(
            right.refresh_requests,
            (0..1)
                .map(|layer_index| {
                    CacheRefreshRequest::RefreshColumn { layer_index, cache_x: 84 }
                })
                .collect::<Vec<_>>()
        );
        assert!(warm.update(&tilemap, 16, 0).refresh_requests.is_empty());
        let left = warm.update(&tilemap, 15, 0);
        assert_eq!(
            left.refresh_requests,
            (0..1)
                .map(|layer_index| {
                    CacheRefreshRequest::RefreshColumn { layer_index, cache_x: 0 }
                })
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn non_overlapping_jumps_materialize_one_cache_per_layer() {
        let tilemap = uniform_tilemap(512, 256);
        for target in [(1600, 0), (0, 1200), (1600, 1200)] {
            let mut resolver = native_resolver();
            resolver.update(&tilemap, 0, 0);
            for (x, y) in [target, (0, 0)] {
                let update = resolver.update(&tilemap, x, y);
                assert_eq!(
                    update.refresh_requests,
                    (0..1)
                        .map(|layer_index| {
                            CacheRefreshRequest::RefreshRegion {
                                layer_index,
                                region: ViewportRegion::new(0, 0, 85, 49),
                            }
                        })
                        .collect::<Vec<_>>()
                );
                assert_eq!(refresh_area(&update, 85, 49), 85 * 49);
            }
        }
    }

    #[test]
    fn axis_work_and_materialization_are_bounded_at_int32_extremes() {
        let mut tilemap = uniform_tilemap(512, 256);
        tilemap.layers[0].parallax_factor = ParallaxFactor { x: 0.5, y: 2.0 };
        let positions = [
            (0, 0),
            (1000, 0),
            (1_000_000, 0),
            (100_000_000, 0),
            (i32::MAX, i32::MIN),
            (i32::MIN, i32::MAX),
            (0, 0),
        ];
        for first in [(i32::MAX, i32::MIN), (i32::MIN, i32::MAX), (0, 0)] {
            let mut resolver = native_resolver();
            for (x, y) in std::iter::once(first).chain(positions) {
                let update = resolver.update(&tilemap, x, y);
                assert_eq!(resolver.axis_evaluations, 4);
                assert!(refresh_area(&update, 85, 49) <= 85 * 49);
                assert!(update.refresh_requests.len() <= 84);
                for copy in update.copy_requests {
                    assert!(copy.cache_origin_tile_x >= 0 && copy.cache_origin_tile_y >= 0);
                    assert_eq!(
                        copy.source_offset_x_px,
                        i64::from(copy.camera_x_px)
                            - i64::from(copy.cache_origin_tile_x) * copy.tile_size as i64
                    );
                }
            }
        }
    }

    #[test]
    fn empty_tilemap_dimensions_keep_wide_clamp_bounds() {
        for (width, height) in [(u32::MAX as usize, 0), (0, u32::MAX as usize), (0, 0)] {
            let tilemap = uniform_tilemap(width, height);
            let mut resolver = native_resolver();
            for (x, y) in [(0, 0), (i32::MAX, i32::MIN), (i32::MIN, i32::MAX), (0, 0)] {
                let update = resolver.update(&tilemap, x, y);
                assert!(refresh_area(&update, 85, 49) <= 85 * 49);
                if width == 0 {
                    assert_eq!(update.master_anchor.x, 42);
                }
                if height == 0 {
                    assert_eq!(update.master_anchor.y, 24);
                }
            }
        }
    }

    #[test]
    fn binding_origin_offsets_parallax_in_wide_coordinates() {
        let mut tilemap = uniform_tilemap(128, 128);
        tilemap.layers[0].parallax_factor = ParallaxFactor { x: 0.5, y: 2.5 };
        let mut resolver = native_resolver();
        let update = resolver.update_with_origin(&tilemap, -3, 5, 11, -7);
        let copy = update.copy_requests[0];
        let tile_size = copy.tile_size as i64;
        assert_eq!(copy.source_offset_x_px + i64::from(copy.cache_origin_tile_x) * tile_size, -13);
        assert_eq!(copy.source_offset_y_px + i64::from(copy.cache_origin_tile_y) * tile_size, 19);
        let update = resolver.update_with_origin(&tilemap, i32::MAX, i32::MIN, i32::MIN, i32::MAX);
        let copy = update.copy_requests[0];
        assert_eq!(
            copy.source_offset_x_px + i64::from(copy.cache_origin_tile_x) * tile_size,
            i64::from(((i32::MAX as f32) * 0.5).floor() as i32) - i64::from(i32::MIN)
        );
        assert_eq!(
            copy.source_offset_y_px + i64::from(copy.cache_origin_tile_y) * tile_size,
            i64::from(((i32::MIN as f32) * 2.5).floor() as i32) - i64::from(i32::MAX)
        );
    }

    #[test]
    fn parallax_keeps_existing_float_quantization_and_negative_floor() {
        let mut tilemap = uniform_tilemap(128, 128);
        tilemap.layers[0].parallax_factor = ParallaxFactor { x: 0.5, y: -0.5 };
        let mut resolver = native_resolver();
        let large = resolver.update(&tilemap, 16_777_217, 0);
        assert_eq!(large.copy_requests[0].camera_x_px, 8_388_608);
        let negative = resolver.update(&tilemap, -3, 3);
        assert_eq!(negative.copy_requests[0].camera_x_px, -2);
        assert_eq!(negative.copy_requests[0].camera_y_px, -2);
    }
}
