use crate::render_submission::RenderOwnership;
use std::sync::Arc;

/// Implementation-side provider for a closed, read-only graphics handle.
/// Implementations retain immutable versions; callbacks never expose ownership.
pub trait ClosedGraphicsResources: Send + Sync {
    fn is_valid(&self) -> bool;
    fn domain(&self) -> u64;
    fn with_glyph(&self, slot: usize, read: &mut dyn FnMut(&GlyphBank)) -> bool;
    fn with_hud_glyph(&self, slot: usize, read: &mut dyn FnMut(&GlyphBank)) -> bool {
        self.with_glyph(slot, read)
    }
    fn with_tilemap_layer(&self, _layer: usize, _read: &mut dyn FnMut(&TilemapBank)) -> bool {
        false
    }
    fn tilemap_layer_glyph_slot(&self, _layer: usize) -> Option<usize> {
        None
    }
    fn tilemap_layer_identity(&self, _layer: usize) -> Option<u64> {
        None
    }
}

/// Small owned handle. Cloning retains the same versions; dropping the final
/// handle releases them. No bank payload or viewport is stored in the packet.
#[derive(Clone)]
pub struct GraphicsResourceHandle {
    id: u64,
    owner: Option<RenderOwnership>,
    provider: Arc<dyn ClosedGraphicsResources>,
}
impl GraphicsResourceHandle {
    pub fn new(id: u64, provider: impl ClosedGraphicsResources + 'static) -> Self {
        Self { id, owner: None, provider: Arc::new(provider) }
    }
    pub fn id(&self) -> u64 {
        self.id
    }
    pub fn belongs_to(&self, domain: u64) -> bool {
        self.provider.domain() == domain
    }
    pub(crate) const fn seal(&mut self, owner: RenderOwnership) {
        if self.owner.is_none() {
            self.owner = Some(owner);
        }
    }
    pub fn is_valid_for(&self, owner: RenderOwnership) -> bool {
        self.provider.is_valid()
            && self.owner.unwrap_or(RenderOwnership::new(
                0,
                crate::app_mode::AppMode::Game,
                crate::title_identity::AppId::SYSTEM,
            )) == owner
    }
    pub fn with_glyph<R>(&self, slot: usize, read: impl FnOnce(&GlyphBank) -> R) -> Option<R> {
        if !self.provider.is_valid() {
            return None;
        }
        let mut read = Some(read);
        let mut result = None;
        self.provider.with_glyph(slot, &mut |bank| {
            result = Some(read.take().expect("one resource callback")(bank))
        });
        result
    }
    pub fn with_hud_glyph<R>(&self, slot: usize, read: impl FnOnce(&GlyphBank) -> R) -> Option<R> {
        if !self.provider.is_valid() {
            return None;
        }
        let mut read = Some(read);
        let mut result = None;
        self.provider.with_hud_glyph(slot, &mut |bank| {
            result = Some(read.take().expect("one resource callback")(bank));
        });
        result
    }
    pub fn with_tilemap_layer<R>(
        &self,
        layer: usize,
        read: impl FnOnce(&TilemapBank) -> R,
    ) -> Option<R> {
        if !self.provider.is_valid() {
            return None;
        }
        let mut read = Some(read);
        let mut result = None;
        self.provider.with_tilemap_layer(layer, &mut |bank| {
            result = Some(read.take().expect("one resource callback")(bank));
        });
        result
    }
    pub fn tilemap_layer_glyph_slot(&self, layer: usize) -> Option<usize> {
        self.provider.tilemap_layer_glyph_slot(layer)
    }
    pub fn tilemap_layer_identity(&self, layer: usize) -> Option<u64> {
        self.provider.tilemap_layer_identity(layer)
    }
}
impl std::fmt::Debug for GraphicsResourceHandle {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("GraphicsResourceHandle")
            .field("id", &self.id)
            .field("owner", &self.owner)
            .finish()
    }
}
impl PartialEq for GraphicsResourceHandle {
    fn eq(&self, other: &Self) -> bool {
        self.id == other.id && self.owner == other.owner
    }
}
impl Eq for GraphicsResourceHandle {}

use crate::glyph_bank::GlyphBank;
use crate::tilemap_bank::TilemapBank;

/// Read-only render resource lookup used by render backends.
///
/// Resource ids are stable bank slots carried by render submissions. The
/// callback shape keeps bank ownership inside the provider while exposing only
/// borrowed read access to the caller.
pub trait RenderResourceAccess {
    /// Reads a resident glyph bank by id.
    fn with_glyph_bank<R>(&self, bank_id: usize, read: impl FnOnce(&GlyphBank) -> R) -> Option<R>;

    /// Returns the number of glyph bank ids accepted by this provider.
    fn glyph_bank_count(&self) -> usize;

    /// Reads a resident tilemap bank by id.
    fn with_tilemap_bank<R>(
        &self,
        bank_id: usize,
        read: impl FnOnce(&TilemapBank) -> R,
    ) -> Option<R>;

    /// Returns the number of tilemap bank ids accepted by this provider.
    fn tilemap_bank_count(&self) -> usize;
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::glyph::Glyph;
    use crate::glyph_bank::TileSize;
    use crate::tile::Tile;
    use crate::tilemap::TileMap;
    use crate::tilemap_layer::{ParallaxFactor, TilemapLayer};

    struct TestRenderResources {
        glyph_banks: Vec<Option<GlyphBank>>,
        tilemap_banks: Vec<Option<TilemapBank>>,
    }

    impl RenderResourceAccess for TestRenderResources {
        fn with_glyph_bank<R>(
            &self,
            bank_id: usize,
            read: impl FnOnce(&GlyphBank) -> R,
        ) -> Option<R> {
            self.glyph_banks.get(bank_id)?.as_ref().map(read)
        }

        fn glyph_bank_count(&self) -> usize {
            self.glyph_banks.len()
        }

        fn with_tilemap_bank<R>(
            &self,
            bank_id: usize,
            read: impl FnOnce(&TilemapBank) -> R,
        ) -> Option<R> {
            self.tilemap_banks.get(bank_id)?.as_ref().map(read)
        }

        fn tilemap_bank_count(&self) -> usize {
            self.tilemap_banks.len()
        }
    }

    fn tilemap_bank(tile_size: TileSize) -> TilemapBank {
        let layer = TilemapLayer {
            active: true,
            glyph_asset_id: 7,
            tile_size,
            parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
            tilemap: TileMap {
                width: 1,
                height: 1,
                tiles: vec![Tile {
                    active: true,
                    glyph: Glyph { glyph_id: 3, palette_id: 0 },
                    flip_x: false,
                    flip_y: false,
                }],
            },
        };

        TilemapBank { layers: std::array::from_fn(|_| layer.clone()) }
    }

    #[test]
    fn reads_resident_resources_by_id() {
        let resources = TestRenderResources {
            glyph_banks: vec![None, Some(GlyphBank::new(TileSize::Size16, 16, 16)), None],
            tilemap_banks: vec![Some(tilemap_bank(TileSize::Size8)), None],
        };

        assert_eq!(resources.glyph_bank_count(), 3);
        assert_eq!(resources.tilemap_bank_count(), 2);
        assert_eq!(resources.with_glyph_bank(1, |bank| bank.tile_size), Some(TileSize::Size16));
        assert_eq!(
            resources.with_tilemap_bank(0, |bank| bank.layers[0].tile_size),
            Some(TileSize::Size8)
        );
    }

    #[test]
    fn missing_resources_return_none() {
        let resources = TestRenderResources { glyph_banks: vec![None], tilemap_banks: vec![None] };

        assert_eq!(resources.with_glyph_bank(0, |bank| bank.glyphs.len()), None);
        assert_eq!(resources.with_glyph_bank(9, |bank| bank.glyphs.len()), None);
        assert_eq!(resources.with_tilemap_bank(0, |bank| bank.layers[0].active), None);
        assert_eq!(resources.with_tilemap_bank(9, |bank| bank.layers[0].active), None);
    }
}
