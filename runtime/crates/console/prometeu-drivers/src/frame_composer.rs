use crate::asset::GlyphAssetSlotIndex;
use crate::memory_banks::TilemapBankPoolAccess;
#[cfg(test)]
use prometeu_hal::Game2DFrameComposer;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::sprite::{CoordinateSpace, Sprite};
use prometeu_hal::tilemap_bank::TilemapBank;
use prometeu_hal::tilemap_viewport_cache::TilemapViewportCache;
use prometeu_hal::tilemap_viewport_resolver::{
    CacheRefreshRequest, ResolverUpdate, TilemapViewportResolver,
};
use prometeu_hal::{
    BoundTilemapBankPacket, Camera2D, ComposerFramePacket, ComposerOpStatus, Game2DFramePacket,
    GameSpritePacket, GfxBridge, HudPacket,
};
use std::sync::Arc;

/// A submitted sprite and its coordinate space, captured before admission.
#[cfg(feature = "resident-command-observer")]
pub type DiagnosticSpriteCommand =
    (u16, u8, i32, i32, u8, u8, bool, bool, bool, u8, CoordinateSpace);

const EMPTY_SPRITE: Sprite = Sprite {
    glyph: Glyph { glyph_id: 0, palette_id: 0 },
    x: 0,
    y: 0,
    layer: 0,
    bank_id: 0,
    active: false,
    flip_x: false,
    flip_y: false,
    priority: 0,
};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum TilemapBankStatus {
    #[default]
    Unbound,
    Available {
        tilemap_bank_slot: usize,
    },
}

#[derive(Clone, Debug)]
pub struct SpriteController {
    sprites: [Sprite; 512],
    sprite_count: usize,
    frame_counter: u64,
    dropped_sprites: usize,
    layer_buckets: [Vec<usize>; 4],
}

impl Default for SpriteController {
    fn default() -> Self {
        Self::new()
    }
}

impl SpriteController {
    pub fn new() -> Self {
        Self {
            sprites: [EMPTY_SPRITE; 512],
            sprite_count: 0,
            frame_counter: 0,
            dropped_sprites: 0,
            layer_buckets: std::array::from_fn(|_| Vec::with_capacity(128)),
        }
    }

    pub fn sprites(&self) -> &[Sprite; 512] {
        &self.sprites
    }

    pub fn sprites_mut(&mut self) -> &mut [Sprite; 512] {
        &mut self.sprites
    }

    pub fn begin_frame(&mut self) {
        self.frame_counter = self.frame_counter.wrapping_add(1);
        self.sprite_count = 0;
        self.dropped_sprites = 0;
        for bucket in &mut self.layer_buckets {
            bucket.clear();
        }
    }

    pub fn emit_sprite(&mut self, mut sprite: Sprite) -> bool {
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| c.controller_requested += 1);
        let Some(bucket) = self.layer_buckets.get_mut(sprite.layer as usize) else {
            self.dropped_sprites += 1;
            return false;
        };
        if self.sprite_count >= self.sprites.len() {
            self.dropped_sprites += 1;
            return false;
        }

        sprite.active = true;
        let index = self.sprite_count;
        self.sprites[index] = sprite;
        self.sprite_count += 1;
        #[cfg(feature = "raster-diagnostics")]
        crate::raster_diagnostics::update(|c| c.controller_accepted += 1);
        bucket.push(index);
        true
    }

    pub fn sprite_count(&self) -> usize {
        self.sprite_count
    }

    pub fn frame_counter(&self) -> u64 {
        self.frame_counter
    }

    pub fn dropped_sprites(&self) -> usize {
        self.dropped_sprites
    }

    pub fn ordered_sprites(&self) -> Vec<Sprite> {
        self.collect_ordered(|sprite| *sprite)
    }

    fn collect_ordered<T>(&self, convert: impl Fn(&Sprite) -> T) -> Vec<T> {
        let mut ordered = Vec::with_capacity(self.sprite_count);
        let mut scratch = Vec::new();
        for bucket in &self.layer_buckets {
            let priority = |&index: &usize| self.sprites[index].priority;
            let indices = if bucket.windows(2).all(|pair| priority(&pair[0]) <= priority(&pair[1]))
            {
                bucket.as_slice()
            } else {
                scratch.clear();
                self.sort_bucket(bucket, &mut scratch);
                scratch.as_slice()
            };
            ordered.extend(indices.iter().map(|&index| convert(&self.sprites[index])));
        }
        ordered
    }

    fn sort_bucket(&self, bucket: &[usize], scratch: &mut Vec<usize>) {
        if bucket.len() < 64 {
            scratch.extend_from_slice(bucket);
            scratch.sort_by_key(|&index| self.sprites[index].priority);
            return;
        }

        // Prefix offsets place equal priorities in original submission order.
        // Counts and offsets fit in u16 because the controller holds at most 512 sprites.
        let mut offsets = [0u16; 256];
        for &index in bucket {
            offsets[self.sprites[index].priority as usize] += 1;
        }
        let mut end = 0;
        for offset in &mut offsets {
            let count = *offset;
            *offset = end;
            end += count;
        }
        scratch.resize(bucket.len(), 0);
        for &index in bucket {
            let offset = &mut offsets[self.sprites[index].priority as usize];
            scratch[*offset as usize] = index;
            *offset += 1;
        }
    }
}

// A bounded command list preserves submission order until the final camera and
// immutable resource versions are known. Capacity is independent of hardware.
pub const SPRITE_CANDIDATE_CAPACITY: usize = 1024;

#[derive(Clone, Copy)]
struct SpriteCommand {
    sprite: Sprite,
    space: CoordinateSpace,
}

pub struct FrameComposer {
    tilemap_bank_pool: Arc<dyn TilemapBankPoolAccess>,
    glyph_slot_index: GlyphAssetSlotIndex,
    viewport_width_px: usize,
    viewport_height_px: usize,
    active_tilemap_bank_slot: Option<usize>,
    active_tilemap_bank: Option<Arc<TilemapBank>>,
    tilemap_bank_status: TilemapBankStatus,
    camera_x_px: i32,
    camera_y_px: i32,
    cache: Option<TilemapViewportCache>,
    resolver: Option<TilemapViewportResolver>,
    closed_tilemap_identity: Option<u64>,
    #[cfg(test)]
    sprite_controller: SpriteController,
    sprite_commands: Vec<SpriteCommand>,
    sprite_metrics: prometeu_hal::render_submission::SpriteFrameMetrics,
    hud: HudPacket,
    hud_error: Option<ComposerOpStatus>,
    hud_bank: Option<Arc<prometeu_hal::glyph_bank::GlyphBank>>,
}

pub const HUD_GLYPH_CAPACITY: usize = 512;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ComposerBuffer {
    pub bound_tilemap_bank: Option<BoundTilemapBankPacket>,
    pub camera: Camera2D,
    pub sprites: Vec<GameSpritePacket>,
    pub hud: HudPacket,
}

impl ComposerBuffer {
    pub fn close(self) -> Game2DFramePacket {
        Game2DFramePacket::new(
            ComposerFramePacket {
                bound_tilemap_bank: self.bound_tilemap_bank,
                camera: self.camera,
                sprites: self.sprites,
                sprite_metrics: Default::default(),
                hud: self.hud,
            },
            Vec::new(),
        )
    }
}

impl FrameComposer {
    pub fn new(
        viewport_width_px: usize,
        viewport_height_px: usize,
        tilemap_bank_pool: Arc<dyn TilemapBankPoolAccess>,
        glyph_slot_index: GlyphAssetSlotIndex,
    ) -> Self {
        Self {
            tilemap_bank_pool,
            glyph_slot_index,
            viewport_width_px,
            viewport_height_px,
            active_tilemap_bank_slot: None,
            active_tilemap_bank: None,
            tilemap_bank_status: TilemapBankStatus::Unbound,
            camera_x_px: 0,
            camera_y_px: 0,
            cache: None,
            resolver: None,
            closed_tilemap_identity: None,
            #[cfg(test)]
            sprite_controller: SpriteController::new(),
            sprite_commands: Vec::with_capacity(SPRITE_CANDIDATE_CAPACITY),
            sprite_metrics: prometeu_hal::render_submission::SpriteFrameMetrics::default(),
            hud: HudPacket::default(),
            hud_error: None,
            hud_bank: None,
        }
    }

    pub fn viewport_size(&self) -> (usize, usize) {
        (self.viewport_width_px, self.viewport_height_px)
    }

    pub fn tilemap_bank_pool(&self) -> &Arc<dyn TilemapBankPoolAccess> {
        &self.tilemap_bank_pool
    }

    pub fn tilemap_bank_slot(&self, slot: usize) -> Option<Arc<TilemapBank>> {
        self.tilemap_bank_pool.tilemap_bank_slot(slot)
    }

    pub fn tilemap_bank_slot_count(&self) -> usize {
        self.tilemap_bank_pool.tilemap_bank_slot_count()
    }

    pub fn active_tilemap_bank_slot(&self) -> Option<usize> {
        self.active_tilemap_bank_slot
    }

    pub fn active_tilemap_bank(&self) -> Option<&Arc<TilemapBank>> {
        self.active_tilemap_bank.as_ref()
    }

    pub fn tilemap_bank_status(&self) -> TilemapBankStatus {
        self.tilemap_bank_status
    }

    pub fn camera(&self) -> (i32, i32) {
        (self.camera_x_px, self.camera_y_px)
    }

    pub(crate) fn bind_slot_for_packets(&mut self, slot: usize) -> bool {
        let Some(tilemap) = self.tilemap_bank_pool.tilemap_bank_slot(slot) else {
            self.unbind_tilemap_bank();
            return false;
        };
        let _ = self.resolve_glyph_slots(&tilemap, slot, "bind_tilemap_bank");
        self.unbind_tilemap_bank();
        self.active_tilemap_bank_slot = Some(slot);
        self.tilemap_bank_status = TilemapBankStatus::Available { tilemap_bank_slot: slot };
        true
    }

    pub fn bind_tilemap_bank(&mut self, tilemap_bank_slot: usize) -> bool {
        let Some(tilemap) = self.tilemap_bank_pool.tilemap_bank_slot(tilemap_bank_slot) else {
            self.unbind_tilemap_bank();
            return false;
        };

        let _ = self.resolve_glyph_slots(&tilemap, tilemap_bank_slot, "bind_tilemap_bank");

        let (cache, resolver) =
            Self::build_tilemap_runtime(self.viewport_width_px, self.viewport_height_px, &tilemap);
        self.active_tilemap_bank_slot = Some(tilemap_bank_slot);
        self.active_tilemap_bank = Some(tilemap);
        self.tilemap_bank_status = TilemapBankStatus::Available { tilemap_bank_slot };
        self.cache = Some(cache);
        self.resolver = Some(resolver);
        self.closed_tilemap_identity = None;
        true
    }

    pub fn unbind_tilemap_bank(&mut self) {
        self.active_tilemap_bank_slot = None;
        self.active_tilemap_bank = None;
        self.tilemap_bank_status = TilemapBankStatus::Unbound;
        self.cache = None;
        self.resolver = None;
        self.closed_tilemap_identity = None;
    }

    pub fn set_camera(&mut self, x: i32, y: i32) {
        self.camera_x_px = x;
        self.camera_y_px = y;
    }

    pub fn cache(&self) -> Option<&TilemapViewportCache> {
        self.cache.as_ref()
    }

    pub fn resolver(&self) -> Option<&TilemapViewportResolver> {
        self.resolver.as_ref()
    }

    #[cfg(test)]
    pub fn sprite_controller(&self) -> &SpriteController {
        &self.sprite_controller
    }

    #[cfg(test)]
    pub fn sprite_controller_mut(&mut self) -> &mut SpriteController {
        &mut self.sprite_controller
    }

    pub fn begin_frame(&mut self) {
        #[cfg(test)]
        self.sprite_controller.begin_frame();
        self.sprite_commands.clear();
        self.sprite_metrics = prometeu_hal::render_submission::SpriteFrameMetrics::default();
        self.hud.commands.clear();
        self.hud.background = None;
        self.hud_error = None;
        self.hud_bank = None;
    }

    pub fn reject_hud(&mut self, error: ComposerOpStatus) -> ComposerOpStatus {
        self.hud.commands.clear();
        self.hud_bank = None;
        *self.hud_error.get_or_insert(error)
    }

    pub fn pin_hud_bank(&mut self, bank: Arc<prometeu_hal::glyph_bank::GlyphBank>) -> bool {
        if let Some(existing) = &self.hud_bank {
            return Arc::ptr_eq(existing, &bank);
        }
        self.hud_bank = Some(bank);
        true
    }

    pub fn hud_bank(&self) -> Option<Arc<prometeu_hal::glyph_bank::GlyphBank>> {
        if self.hud.commands.is_empty() { None } else { self.hud_bank.clone() }
    }

    pub fn set_background(&mut self, color: prometeu_hal::color::Color) {
        self.hud.background = Some(color);
    }

    pub fn emit_hud(
        &mut self,
        bank_id: u8,
        glyph_id: u16,
        palette_id: u8,
        x: i32,
        y: i32,
    ) -> ComposerOpStatus {
        if let Some(error) = self.hud_error {
            return error;
        }
        if self.hud.commands.len() >= HUD_GLYPH_CAPACITY {
            return self.reject_hud(ComposerOpStatus::HudOverflow);
        }
        if let Some(prometeu_hal::HudCommand::Glyph { bank_id: first, .. }) =
            self.hud.commands.first()
            && *first != bank_id
        {
            return self.reject_hud(ComposerOpStatus::HudBankMismatch);
        }
        self.hud.commands.push(prometeu_hal::HudCommand::Glyph {
            bank_id,
            glyph_id,
            palette_id,
            x,
            y,
        });
        ComposerOpStatus::Ok
    }

    pub fn emit_sprite(&mut self, sprite: Sprite) -> bool {
        self.emit_sprite_in_space(sprite, CoordinateSpace::Screen)
    }

    pub fn reject_sprite(&mut self) {
        self.sprite_metrics.submitted += 1;
        self.sprite_metrics.invalid += 1;
    }

    pub fn emit_sprite_in_space(&mut self, sprite: Sprite, space: CoordinateSpace) -> bool {
        self.sprite_metrics.submitted += 1;
        if self.sprite_commands.len() == SPRITE_CANDIDATE_CAPACITY {
            self.sprite_metrics.candidate_overflow += 1;
            return false;
        }
        self.sprite_commands.push(SpriteCommand { sprite, space });
        // Retained for the standalone FrameComposer bridge; Hardware closes via
        // resolve_sprites against the captured resources below.
        #[cfg(test)]
        self.sprite_controller.emit_sprite(sprite);
        true
    }

    pub fn candidate_slots(&self) -> [bool; 16] {
        let mut slots = [false; 16];
        for command in &self.sprite_commands {
            if let Some(slot) = slots.get_mut(command.sprite.bank_id as usize) {
                *slot = true;
            }
        }
        slots
    }

    /// Test-only capture of the submission sequence before camera/culling/admission.
    #[cfg(feature = "resident-command-observer")]
    pub fn diagnostic_sprite_commands(&self) -> Vec<DiagnosticSpriteCommand> {
        self.sprite_commands
            .iter()
            .map(|command| {
                let sprite = command.sprite;
                (
                    sprite.glyph.glyph_id,
                    sprite.glyph.palette_id,
                    sprite.x,
                    sprite.y,
                    sprite.layer,
                    sprite.bank_id,
                    sprite.active,
                    sprite.flip_x,
                    sprite.flip_y,
                    sprite.priority,
                    command.space,
                )
            })
            .collect()
    }

    pub fn resolve_sprites(&self, packet: &mut Game2DFramePacket) {
        let mut metrics = self.sprite_metrics;
        let mut controller = SpriteController::new();
        let resources = packet.resources.as_ref();
        for command in &self.sprite_commands {
            let sprite = command.sprite;
            let dimensions = resources.and_then(|r| {
                r.with_glyph(sprite.bank_id as usize, |bank| {
                    if bank.contains_palette(sprite.glyph.palette_id) {
                        bank.glyph_dimensions(sprite.glyph.glyph_id)
                    } else {
                        None
                    }
                })
                .flatten()
            });
            let Some((width, height)) = dimensions else {
                metrics.invalid += 1;
                continue;
            };
            let (x, y) = match command.space {
                CoordinateSpace::World => (
                    i64::from(sprite.x) - i64::from(self.camera_x_px),
                    i64::from(sprite.y) - i64::from(self.camera_y_px),
                ),
                CoordinateSpace::Screen => (i64::from(sprite.x), i64::from(sprite.y)),
            };
            let (width, height) = (width as i64, height as i64);
            if width == 0
                || height == 0
                || x >= self.viewport_width_px as i64
                || y >= self.viewport_height_px as i64
                || x + width <= 0
                || y + height <= 0
            {
                metrics.culled += 1;
                continue;
            }
            metrics.visible += 1;
            // A visible glyph intersects the viewport, so coordinates are
            // representable for the physical sprite's i32 fields.
            let (Ok(x), Ok(y)) = (i32::try_from(x), i32::try_from(y)) else {
                metrics.visible_overflow += 1;
                continue;
            };
            if controller.emit_sprite(Sprite { x, y, ..sprite }) {
                metrics.admitted += 1;
            } else {
                metrics.visible_overflow += 1;
            }
        }
        packet.composer.sprites = controller.collect_ordered(|sprite| GameSpritePacket {
            glyph_id: sprite.glyph.glyph_id as i32,
            palette_id: sprite.glyph.palette_id as i32,
            x: sprite.x,
            y: sprite.y,
            layer: sprite.layer as i32,
            bank_id: sprite.bank_id as i32,
            flip_x: sprite.flip_x,
            flip_y: sprite.flip_y,
            priority: sprite.priority as i32,
        });
        packet.composer.sprite_metrics = metrics;
    }

    #[cfg(test)]
    pub fn ordered_sprites(&self) -> Vec<Sprite> {
        self.sprite_controller.ordered_sprites()
    }

    pub fn composer_buffer_snapshot(&self) -> ComposerBuffer {
        ComposerBuffer {
            bound_tilemap_bank: self.active_tilemap_bank_slot.map(|tilemap_bank_slot| {
                BoundTilemapBankPacket { bank_id: tilemap_bank_slot as i32 }
            }),
            camera: Camera2D { x: self.camera_x_px, y: self.camera_y_px },
            #[cfg(test)]
            sprites: self.sprite_controller.collect_ordered(|sprite| GameSpritePacket {
                glyph_id: sprite.glyph.glyph_id as i32,
                palette_id: sprite.glyph.palette_id as i32,
                x: sprite.x,
                y: sprite.y,
                layer: sprite.layer as i32,
                bank_id: sprite.bank_id as i32,
                flip_x: sprite.flip_x,
                flip_y: sprite.flip_y,
                priority: sprite.priority as i32,
            }),
            #[cfg(not(test))]
            sprites: Vec::new(),
            hud: self.hud.clone(),
        }
    }

    pub fn close_game2d_packet(&self) -> Game2DFramePacket {
        self.composer_buffer_snapshot().close()
    }

    // The production direct entry point is Hardware::render_frame, which closes
    // and captures a packet before rendering. Keep this old cache exercise only
    // in unit tests; it cannot safely close resources by itself.
    #[cfg(test)]
    fn render_frame(&mut self, gfx: &mut dyn GfxBridge) {
        let ordered_sprites = self.ordered_sprites();
        gfx.load_frame_sprites(&ordered_sprites);

        if let Some(tilemap) = self.active_tilemap_bank.as_deref() {
            let tilemap_bank_slot =
                self.active_tilemap_bank_slot.expect("active tilemap id must exist");
            let resolved_glyph_slots =
                self.resolve_glyph_slots(tilemap, tilemap_bank_slot, "render_frame");
            let (Some(cache), Some(resolver)) = (self.cache.as_mut(), self.resolver.as_mut())
            else {
                panic!("TILEMAP runtime invariant broken: active tilemap without cache/resolver");
            };
            let update = resolver.update(tilemap, self.camera_x_px, self.camera_y_px);
            Self::sync_cache_windows(cache, &update);
            Self::apply_refresh_requests(cache, tilemap, &update.refresh_requests);
            // `FrameComposer` owns only canonical game-frame composition.
            // Deferred `gfx.*` primitives are drained later by a separate
            // overlay/debug stage outside this service boundary.
            gfx.render_from_tilemap_cache(cache, &update, &resolved_glyph_slots);
            return;
        }

        // No-tilemap frames still stop at canonical game composition. Final
        // overlay/debug work remains outside `FrameComposer`.
        gfx.render_without_tilemap_bank_frame();
    }

    pub fn render_game2d_frame_packet(
        &mut self,
        packet: &Game2DFramePacket,
        gfx: &mut dyn GfxBridge,
    ) {
        let sprites: Vec<Sprite> =
            packet.composer.sprites.iter().map(Self::sprite_from_packet).collect();
        gfx.load_frame_sprites(&sprites);

        if let Some(resources) = &packet.resources {
            // Live binding ownership must not retain a bank after closed consumption.
            self.active_tilemap_bank = None;
            let identity = resources.tilemap_identity();
            let rendered = resources.with_tilemap(|tilemap| {
                if self.closed_tilemap_identity != identity || self.cache.is_none() {
                    let (cache, resolver) = Self::build_tilemap_runtime(
                        self.viewport_width_px,
                        self.viewport_height_px,
                        tilemap,
                    );
                    self.cache = Some(cache);
                    self.resolver = Some(resolver);
                    self.closed_tilemap_identity = identity;
                }
                self.camera_x_px = packet.composer.camera.x;
                self.camera_y_px = packet.composer.camera.y;
                let slots = resources
                    .layer_slots()
                    .map(|slot| slot.expect("TILEMAP dependency missing at frame closure"));
                let cache = self.cache.as_mut().unwrap();
                let update = self.resolver.as_mut().unwrap().update(
                    tilemap,
                    self.camera_x_px,
                    self.camera_y_px,
                );
                Self::sync_cache_windows(cache, &update);
                Self::apply_refresh_requests(cache, tilemap, &update.refresh_requests);
                gfx.render_from_tilemap_cache(cache, &update, &slots);
            });
            if rendered.is_none() {
                gfx.render_without_tilemap_bank_frame();
            }
            return;
        }

        let Some(bound_tilemap_bank) = packet.composer.bound_tilemap_bank else {
            gfx.render_without_tilemap_bank_frame();
            return;
        };

        let tilemap_bank_slot = bound_tilemap_bank.bank_id as usize;
        if (self.active_tilemap_bank_slot != Some(tilemap_bank_slot)
            || self.active_tilemap_bank.is_none())
            && !self.bind_tilemap_bank(tilemap_bank_slot)
        {
            gfx.render_without_tilemap_bank_frame();
            return;
        }

        self.camera_x_px = packet.composer.camera.x;
        self.camera_y_px = packet.composer.camera.y;

        let tilemap = self
            .active_tilemap_bank
            .as_deref()
            .expect("active tilemap should exist after packet bind");
        let resolved_glyph_slots =
            self.resolve_glyph_slots(tilemap, tilemap_bank_slot, "render_packet");
        let (Some(cache), Some(resolver)) = (self.cache.as_mut(), self.resolver.as_mut()) else {
            panic!("TILEMAP runtime invariant broken: packet tilemap without cache/resolver");
        };
        let update = resolver.update(tilemap, self.camera_x_px, self.camera_y_px);
        Self::sync_cache_windows(cache, &update);
        Self::apply_refresh_requests(cache, tilemap, &update.refresh_requests);
        gfx.render_from_tilemap_cache(cache, &update, &resolved_glyph_slots);
    }

    fn sprite_from_packet(sprite: &GameSpritePacket) -> Sprite {
        Sprite {
            glyph: Glyph { glyph_id: sprite.glyph_id as u16, palette_id: sprite.palette_id as u8 },
            x: sprite.x,
            y: sprite.y,
            layer: sprite.layer as u8,
            bank_id: sprite.bank_id as u8,
            active: true,
            flip_x: sprite.flip_x,
            flip_y: sprite.flip_y,
            priority: sprite.priority as u8,
        }
    }

    fn build_tilemap_runtime(
        viewport_width_px: usize,
        viewport_height_px: usize,
        tilemap: &TilemapBank,
    ) -> (TilemapViewportCache, TilemapViewportResolver) {
        let min_tile_px =
            tilemap.layers.iter().map(|layer| layer.tile_size as usize).min().unwrap_or(8);
        let cache_width_tiles = viewport_width_px.div_ceil(min_tile_px) + 5;
        let cache_height_tiles = viewport_height_px.div_ceil(min_tile_px) + 4;
        let hysteresis_safe_px = min_tile_px.saturating_sub(4) as i32;
        let hysteresis_trigger_px = (min_tile_px + 4) as i32;

        (
            TilemapViewportCache::new(tilemap, cache_width_tiles, cache_height_tiles),
            TilemapViewportResolver::new(
                viewport_width_px as i32,
                viewport_height_px as i32,
                cache_width_tiles,
                cache_height_tiles,
                hysteresis_safe_px,
                hysteresis_trigger_px,
            ),
        )
    }

    fn resolve_glyph_slots(
        &self,
        tilemap: &TilemapBank,
        tilemap_bank_slot: usize,
        phase: &str,
    ) -> [usize; 4] {
        std::array::from_fn(|layer_index| {
            let layer = &tilemap.layers[layer_index];
            self.glyph_slot_index.glyph_slot_for_asset(layer.glyph_asset_id).unwrap_or_else(|| {
                panic!(
                    "TILEMAP dependency fatal during {}: tilemap_bank_slot={}, layer={}, glyph_asset_id={}",
                    phase, tilemap_bank_slot, layer_index, layer.glyph_asset_id
                )
            })
        })
    }

    fn apply_refresh_requests(
        cache: &mut TilemapViewportCache,
        tilemap: &TilemapBank,
        refresh_requests: &[CacheRefreshRequest],
    ) {
        for request in refresh_requests {
            match *request {
                CacheRefreshRequest::InvalidateLayer { layer_index } => {
                    cache.layers[layer_index].invalidate_all();
                }
                CacheRefreshRequest::RefreshLine { layer_index, cache_y } => {
                    cache.refresh_layer_line(tilemap, layer_index, cache_y);
                }
                CacheRefreshRequest::RefreshColumn { layer_index, cache_x } => {
                    cache.refresh_layer_column(tilemap, layer_index, cache_x);
                }
                CacheRefreshRequest::RefreshRegion { layer_index, region } => {
                    cache.refresh_layer_region(tilemap, layer_index, region);
                }
            }
        }
    }

    fn sync_cache_windows(cache: &mut TilemapViewportCache, update: &ResolverUpdate) {
        for request in &update.copy_requests {
            cache.move_layer_window_to(
                request.layer_index,
                request.cache_origin_tile_x,
                request.cache_origin_tile_y,
            );
        }
    }
}

#[cfg(test)]
impl Game2DFrameComposer for FrameComposer {
    fn set_background(&mut self, color: prometeu_hal::color::Color) {
        FrameComposer::set_background(self, color);
    }
    fn begin_frame(&mut self) {
        FrameComposer::begin_frame(self);
    }

    fn bind_tilemap_bank(&mut self, tilemap_bank_slot: usize) -> ComposerOpStatus {
        if FrameComposer::bind_tilemap_bank(self, tilemap_bank_slot) {
            ComposerOpStatus::Ok
        } else {
            ComposerOpStatus::TilemapBankUnavailable
        }
    }

    fn unbind_tilemap_bank(&mut self) {
        FrameComposer::unbind_tilemap_bank(self);
    }

    fn set_camera(&mut self, x: i32, y: i32) -> ComposerOpStatus {
        FrameComposer::set_camera(self, x, y);
        ComposerOpStatus::Ok
    }

    fn emit_sprite(&mut self, sprite: Sprite, space: CoordinateSpace) -> ComposerOpStatus {
        if FrameComposer::emit_sprite_in_space(self, sprite, space) {
            ComposerOpStatus::Ok
        } else {
            ComposerOpStatus::CandidateOverflow
        }
    }

    fn record_invalid_sprite(&mut self) {
        self.reject_sprite();
    }

    fn emit_hud_glyph(&mut self, _: i64, _: i64, _: i64, _: i64, _: i64) -> ComposerOpStatus {
        self.reject_hud(ComposerOpStatus::BankInvalid)
    }

    fn close_game2d_packet(&self) -> Game2DFramePacket {
        FrameComposer::close_game2d_packet(self)
    }
}

#[cfg(test)]
mod tests {
    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn sprite_controller_counts_requests_and_capacity_rejections() {
        use super::*;
        let mut controller = SpriteController::new();
        let s = Sprite {
            glyph: prometeu_hal::glyph::Glyph { glyph_id: 0, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: true,
            flip_x: false,
            flip_y: false,
            priority: 0,
        };
        crate::raster_diagnostics::reset();
        for _ in 0..512 {
            assert!(controller.emit_sprite(s));
        }
        assert!(!controller.emit_sprite(s));
        assert!(!controller.emit_sprite(Sprite { layer: 4, ..s }));
        let c = crate::raster_diagnostics::snapshot();
        assert_eq!((c.controller_requested, c.controller_accepted), (514, 512));
    }
    use super::*;
    use crate::gfx::Gfx;
    use crate::hardware::Hardware;
    use crate::memory_banks::{
        GlyphBankPoolAccess, GlyphBankPoolInstaller, MemoryBanks, TilemapBankPoolInstaller,
    };
    use prometeu_hal::asset::AssetId;
    use prometeu_hal::color::Color;
    use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
    use prometeu_hal::tile::Tile;
    use prometeu_hal::tilemap::TileMap;
    use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
    use std::panic::{AssertUnwindSafe, catch_unwind};

    fn make_tilemap() -> TilemapBank {
        make_tilemap_with_palette(1, 1, TileSize::Size8)
    }

    fn make_tilemap_with_palette(
        glyph_asset_id: AssetId,
        palette_id: u8,
        tile_size: TileSize,
    ) -> TilemapBank {
        make_tilemap_grid(glyph_asset_id, palette_id, tile_size, 2, 2)
    }

    fn make_tilemap_grid(
        glyph_asset_id: AssetId,
        palette_id: u8,
        tile_size: TileSize,
        width: usize,
        height: usize,
    ) -> TilemapBank {
        let layer = TilemapLayer {
            active: true,
            glyph_asset_id,
            tile_size,
            parallax_factor: ParallaxFactor { x: 1.0, y: 0.5 },
            tilemap: TileMap {
                width,
                height,
                tiles: vec![
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 0, palette_id },
                        flip_x: false,
                        flip_y: false,
                    };
                    width * height
                ],
            },
        };

        TilemapBank { layers: std::array::from_fn(|_| layer.clone()) }
    }

    fn make_glyph_slot_index(bindings: &[(AssetId, usize)]) -> GlyphAssetSlotIndex {
        let index = GlyphAssetSlotIndex::new();
        let mut slots = [None; 16];
        for (asset_id, slot) in bindings {
            slots[*slot] = Some(*asset_id);
        }
        index.rebuild_from_slots(&slots);
        index
    }

    fn make_glyph_bank(tile_size: TileSize, palette_id: u8, color: Color) -> GlyphBank {
        let size = tile_size as usize;
        let mut bank =
            GlyphBank::with_palette_count(tile_size, size, size, palette_id as usize + 1);
        bank.palette_mut(palette_id).unwrap()[1] = color;
        bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
        bank
    }

    #[test]
    fn frame_composer_starts_unbound_with_empty_owned_state() {
        let frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::new()),
            make_glyph_slot_index(&[]),
        );

        assert_eq!(frame_composer.viewport_size(), (Hardware::W, Hardware::H));
        assert_eq!(frame_composer.active_tilemap_bank_slot(), None);
        assert!(frame_composer.active_tilemap_bank().is_none());
        assert_eq!(frame_composer.tilemap_bank_status(), TilemapBankStatus::Unbound);
        assert_eq!(frame_composer.camera(), (0, 0));
        assert!(frame_composer.cache().is_none());
        assert!(frame_composer.resolver().is_none());
        assert_eq!(frame_composer.sprite_controller().sprites().len(), 512);
        assert_eq!(frame_composer.sprite_controller().sprite_count(), 0);
        assert_eq!(frame_composer.sprite_controller().dropped_sprites(), 0);
    }

    #[test]
    fn frame_composer_exposes_shared_tilemap_bank_access() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(3, Arc::new(make_tilemap()));

        let frame_composer =
            FrameComposer::new(Hardware::W, Hardware::H, banks, make_glyph_slot_index(&[(1, 0)]));
        let tilemap =
            frame_composer.tilemap_bank_slot(3).expect("tilemap bank slot 3 should be resident");

        assert_eq!(frame_composer.tilemap_bank_slot_count(), 16);
        assert_eq!(tilemap.layers[0].tile_size, TileSize::Size8);
        assert_eq!(tilemap.layers[0].parallax_factor.y, 0.5);
    }

    #[test]
    fn bind_tilemap_bank_stores_tilemap_identity_and_shared_reference() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(3, Arc::new(make_tilemap()));

        let expected_tilemap =
            banks.tilemap_bank_slot(3).expect("tilemap bank slot 3 should be resident");
        let mut frame_composer =
            FrameComposer::new(Hardware::W, Hardware::H, banks, make_glyph_slot_index(&[(1, 0)]));

        assert!(frame_composer.bind_tilemap_bank(3));

        assert_eq!(frame_composer.active_tilemap_bank_slot(), Some(3));
        assert!(Arc::ptr_eq(
            frame_composer.active_tilemap_bank().expect("active tilemap should exist"),
            &expected_tilemap,
        ));
        assert_eq!(
            frame_composer.tilemap_bank_status(),
            TilemapBankStatus::Available { tilemap_bank_slot: 3 }
        );
        assert!(frame_composer.cache().is_some());
        assert!(frame_composer.resolver().is_some());
    }

    #[test]
    fn unbind_tilemap_bank_clears_tilemap_and_cache_state() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(1, Arc::new(make_tilemap()));

        let mut frame_composer =
            FrameComposer::new(Hardware::W, Hardware::H, banks, make_glyph_slot_index(&[(1, 0)]));
        assert!(frame_composer.bind_tilemap_bank(1));

        frame_composer.unbind_tilemap_bank();

        assert_eq!(frame_composer.active_tilemap_bank_slot(), None);
        assert!(frame_composer.active_tilemap_bank().is_none());
        assert_eq!(frame_composer.tilemap_bank_status(), TilemapBankStatus::Unbound);
        assert!(frame_composer.cache().is_none());
        assert!(frame_composer.resolver().is_none());
    }

    #[test]
    fn set_camera_stores_top_left_pixel_coordinates() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::new()),
            make_glyph_slot_index(&[]),
        );

        frame_composer.set_camera(-12, 48);

        assert_eq!(frame_composer.camera(), (-12, 48));
    }

    #[test]
    fn bind_tilemap_bank_derives_cache_and_resolver_from_eight_pixel_layers() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(0, Arc::new(make_tilemap()));

        let mut frame_composer =
            FrameComposer::new(Hardware::W, Hardware::H, banks, make_glyph_slot_index(&[(1, 0)]));
        assert!(frame_composer.bind_tilemap_bank(0));

        let cache = frame_composer.cache().expect("cache should exist for bound tilemap");
        assert_eq!((cache.width(), cache.height()), (85, 49));
    }

    #[test]
    fn missing_tilemap_binding_falls_back_to_no_tilemap_state() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::new()),
            make_glyph_slot_index(&[]),
        );

        assert!(!frame_composer.bind_tilemap_bank(7));

        assert_eq!(frame_composer.tilemap_bank_status(), TilemapBankStatus::Unbound);
        assert!(frame_composer.cache().is_none());
        assert!(frame_composer.resolver().is_none());
    }

    #[test]
    fn bind_tilemap_bank_panics_when_tilemap_dependency_is_not_resident() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_tilemap_bank(0, Arc::new(make_tilemap()));

        let mut frame_composer =
            FrameComposer::new(Hardware::W, Hardware::H, banks, make_glyph_slot_index(&[]));

        let panic = catch_unwind(AssertUnwindSafe(|| frame_composer.bind_tilemap_bank(0)))
            .expect_err("bind_tilemap_bank should panic when dependency is missing");
        let message = if let Some(message) = panic.downcast_ref::<String>() {
            message.clone()
        } else if let Some(message) = panic.downcast_ref::<&str>() {
            (*message).to_string()
        } else {
            String::new()
        };

        assert!(message.contains("TILEMAP dependency fatal during bind_tilemap_bank"));
        assert!(message.contains("glyph_asset_id=1"));
    }

    #[test]
    fn sprite_controller_begin_frame_resets_sprite_count_and_buckets() {
        let mut controller = SpriteController::new();
        let emitted = controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 1, palette_id: 2 },
            x: 4,
            y: 5,
            layer: 2,
            bank_id: 3,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 1,
        });
        assert!(emitted);

        controller.begin_frame();

        assert_eq!(controller.frame_counter(), 1);
        assert_eq!(controller.sprite_count(), 0);
        assert_eq!(controller.dropped_sprites(), 0);
        assert!(controller.ordered_sprites().is_empty());
    }

    #[test]
    fn sprite_controller_orders_by_layer_then_priority_then_fifo() {
        let mut controller = SpriteController::new();
        controller.begin_frame();

        assert!(controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 10, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 1,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 2,
        }));
        assert!(controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 11, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 3,
        }));
        assert!(controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 12, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 1,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 1,
        }));
        assert!(controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 13, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 1,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 2,
        }));

        let ordered = controller.ordered_sprites();
        let ordered_ids: Vec<u16> = ordered.iter().map(|sprite| sprite.glyph.glyph_id).collect();

        assert_eq!(ordered_ids, vec![11, 12, 10, 13]);
        assert!(ordered.iter().all(|sprite| sprite.active));
    }

    #[test]
    fn large_and_small_buckets_match_stable_reference_after_priority_edits() {
        for count in [0, 1, 63, 64, 65, 256, 512] {
            let mut controller = SpriteController::new();
            for i in 0..count {
                let mut sprite = EMPTY_SPRITE;
                sprite.x = i as i32;
                sprite.layer = if i < 256 { 0 } else { (i % 4) as u8 };
                sprite.priority = 255;
                assert!(controller.emit_sprite(sprite));
            }
            for (i, sprite) in controller.sprites_mut()[..count].iter_mut().enumerate() {
                sprite.priority = [255, 0, 33, 33, 0, 255, 128][i % 7];
            }
            let mut expected = controller.sprites()[..count].to_vec();
            expected.sort_by_key(|s| (s.layer, s.priority));
            assert_eq!(
                controller.collect_ordered(|s| s.x),
                expected.iter().map(|s| s.x).collect::<Vec<_>>()
            );
        }
    }

    #[test]
    fn sprite_controller_drops_overflow_without_panicking() {
        let mut controller = SpriteController::new();
        controller.begin_frame();

        for glyph_id in 0..512 {
            assert!(controller.emit_sprite(Sprite {
                glyph: Glyph { glyph_id, palette_id: 0 },
                x: 0,
                y: 0,
                layer: 0,
                bank_id: 0,
                active: false,
                flip_x: false,
                flip_y: false,
                priority: 0,
            }));
        }

        let overflowed = controller.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 999, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 0,
        });

        assert!(!overflowed);
        assert_eq!(controller.sprite_count(), 512);
        assert_eq!(controller.dropped_sprites(), 1);
    }

    #[test]
    fn frame_composer_emits_ordered_sprites_for_rendering() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::new()),
            make_glyph_slot_index(&[]),
        );
        frame_composer.begin_frame();

        assert!(frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 21, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 2,
            bank_id: 1,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 1,
        }));
        assert!(frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 20, palette_id: 0 },
            x: 0,
            y: 0,
            layer: 1,
            bank_id: 1,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 0,
        }));

        let ordered = frame_composer.ordered_sprites();

        assert_eq!(ordered.len(), 2);
        assert_eq!(ordered[0].glyph.glyph_id, 20);
        assert_eq!(ordered[1].glyph.glyph_id, 21);
    }

    #[test]
    fn render_frame_without_tilemap_uses_sprite_only_path() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(1, Arc::new(make_glyph_bank(TileSize::Size8, 3, Color::WHITE)));

        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            make_glyph_slot_index(&[]),
        );
        frame_composer.begin_frame();
        assert!(frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 3 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 1,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 0,
        }));

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);

        frame_composer.render_frame(&mut gfx);
        gfx.present();

        assert_eq!(gfx.front_buffer()[0], Color::WHITE.raw());
    }

    #[test]
    fn composer_buffer_snapshot_closes_into_game2d_packet_without_fade_state() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::default()),
            make_glyph_slot_index(&[]),
        );

        frame_composer.set_camera(10, 20);
        frame_composer.begin_frame();
        assert!(frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 7, palette_id: 3 },
            x: 4,
            y: 5,
            layer: 2,
            bank_id: 1,
            active: false,
            flip_x: true,
            flip_y: false,
            priority: 9,
        }));

        let packet = frame_composer.close_game2d_packet();

        assert_eq!(packet.composer.bound_tilemap_bank, None);
        assert_eq!(packet.composer.camera, Camera2D { x: 10, y: 20 });
        assert_eq!(packet.composer.sprites.len(), 1);
        assert_eq!(packet.composer.sprites[0].glyph_id, 7);
        assert_eq!(packet.composer.sprites[0].palette_id, 3);
        assert_eq!(packet.composer.sprites[0].layer, 2);
        assert!(packet.composer.sprites[0].flip_x);
        assert!(packet.composer.hud.commands.is_empty());
        assert!(packet.gfx2d.is_empty());
    }

    #[test]
    fn game2d_frame_composer_facade_closes_equivalent_packet() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::default()),
            make_glyph_slot_index(&[]),
        );

        let composer: &mut dyn Game2DFrameComposer = &mut frame_composer;
        assert_eq!(composer.set_camera(10, 20), ComposerOpStatus::Ok);
        composer.begin_frame();
        assert_eq!(
            composer.emit_sprite(
                Sprite {
                    glyph: Glyph { glyph_id: 7, palette_id: 3 },
                    x: 4,
                    y: 5,
                    layer: 2,
                    bank_id: 1,
                    active: false,
                    flip_x: true,
                    flip_y: false,
                    priority: 9,
                },
                CoordinateSpace::Screen
            ),
            ComposerOpStatus::Ok
        );

        let packet = composer.close_game2d_packet();

        assert_eq!(packet.composer.bound_tilemap_bank, None);
        assert_eq!(packet.composer.camera, Camera2D { x: 10, y: 20 });
        assert_eq!(packet.composer.sprites.len(), 1);
        assert_eq!(packet.composer.sprites[0].glyph_id, 7);
        assert_eq!(packet.composer.sprites[0].palette_id, 3);
        assert_eq!(packet.composer.sprites[0].layer, 2);
        assert!(packet.composer.sprites[0].flip_x);
        assert!(packet.gfx2d.is_empty());
    }

    #[test]
    fn composer_buffer_preserves_integer_layer_ordering() {
        let mut frame_composer = FrameComposer::new(
            Hardware::W,
            Hardware::H,
            Arc::new(MemoryBanks::default()),
            make_glyph_slot_index(&[]),
        );
        frame_composer.begin_frame();

        for (glyph_id, layer, priority) in [(1, 3, 1), (2, 1, 2), (3, 1, 1), (4, 0, 9)] {
            assert!(frame_composer.emit_sprite(Sprite {
                glyph: Glyph { glyph_id, palette_id: 0 },
                x: 0,
                y: 0,
                layer,
                bank_id: 0,
                active: false,
                flip_x: false,
                flip_y: false,
                priority,
            }));
        }

        let packet = frame_composer.close_game2d_packet();
        let glyph_order: Vec<i32> =
            packet.composer.sprites.iter().map(|sprite| sprite.glyph_id).collect();

        assert_eq!(glyph_order, vec![4, 3, 2, 1]);
    }

    #[test]
    fn render_frame_with_tilemap_applies_refreshes_before_composition() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_palette(0, 2, TileSize::Size8)));

        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            make_glyph_slot_index(&[(0, 0)]),
        );
        assert!(frame_composer.bind_tilemap_bank(0));

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);

        frame_composer.render_frame(&mut gfx);
        gfx.present();

        assert!(
            frame_composer
                .cache()
                .expect("cache should exist")
                .layers
                .iter()
                .all(|layer| layer.valid)
        );
        assert_eq!(gfx.front_buffer()[0], Color::BLUE.raw());
    }

    #[test]
    fn render_frame_realigns_cache_window_before_refresh_when_camera_moves() {
        let banks = Arc::new(MemoryBanks::new());
        let tilemap = Arc::new(make_tilemap_grid(0, 2, TileSize::Size8, 16, 16));
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
        banks.install_tilemap_bank(0, Arc::clone(&tilemap));

        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            make_glyph_slot_index(&[(0, 0)]),
        );
        assert!(frame_composer.bind_tilemap_bank(0));

        let mut expected_resolver = FrameComposer::build_tilemap_runtime(16, 16, &tilemap).1;
        expected_resolver.update(&tilemap, 0, 0);
        let expected_update = expected_resolver.update(&tilemap, 40, 0);

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);

        frame_composer.render_frame(&mut gfx);
        frame_composer.set_camera(40, 0);
        frame_composer.render_frame(&mut gfx);

        let cache = frame_composer.cache().expect("cache should exist");
        assert_eq!(
            cache.layers[0].logical_origin(),
            (
                expected_update.copy_requests[0].cache_origin_tile_x,
                expected_update.copy_requests[0].cache_origin_tile_y,
            )
        );
    }

    #[test]
    fn render_frame_survives_tilemap_transition_through_unbind_and_rebind() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank(TileSize::Size8, 1, Color::RED)));
        banks.install_glyph_bank(1, Arc::new(make_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
        banks.install_glyph_bank(2, Arc::new(make_glyph_bank(TileSize::Size8, 3, Color::WHITE)));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_palette(0, 1, TileSize::Size8)));
        banks.install_tilemap_bank(1, Arc::new(make_tilemap_with_palette(1, 2, TileSize::Size8)));

        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            make_glyph_slot_index(&[(0, 0), (1, 1)]),
        );
        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);

        assert!(frame_composer.bind_tilemap_bank(0));
        frame_composer.render_frame(&mut gfx);
        gfx.present();
        assert_eq!(gfx.front_buffer()[0], Color::RED.raw());

        frame_composer.unbind_tilemap_bank();
        frame_composer.begin_frame();
        assert!(frame_composer.emit_sprite(Sprite {
            glyph: Glyph { glyph_id: 0, palette_id: 3 },
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 2,
            active: false,
            flip_x: false,
            flip_y: false,
            priority: 0,
        }));
        frame_composer.render_frame(&mut gfx);
        gfx.present();
        assert_eq!(gfx.front_buffer()[0], Color::WHITE.raw());

        frame_composer.begin_frame();
        assert!(frame_composer.bind_tilemap_bank(1));
        frame_composer.render_frame(&mut gfx);
        gfx.present();
        assert_eq!(gfx.front_buffer()[0], Color::BLUE.raw());
    }

    #[test]
    fn render_frame_panics_when_dependency_disappears_after_bind() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(0, Arc::new(make_glyph_bank(TileSize::Size8, 1, Color::RED)));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_palette(1, 1, TileSize::Size8)));

        let glyph_slot_index = make_glyph_slot_index(&[(1, 0)]);
        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            glyph_slot_index.clone(),
        );
        assert!(frame_composer.bind_tilemap_bank(0));

        glyph_slot_index.rebuild_from_slots(&[None; 16]);

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);
        let panic = catch_unwind(AssertUnwindSafe(|| frame_composer.render_frame(&mut gfx)))
            .expect_err("render_frame should panic when dependency disappears");
        let message = if let Some(message) = panic.downcast_ref::<String>() {
            message.clone()
        } else if let Some(message) = panic.downcast_ref::<&str>() {
            (*message).to_string()
        } else {
            String::new()
        };

        assert!(message.contains("TILEMAP dependency fatal during render_frame"));
        assert!(message.contains("glyph_asset_id=1"));
    }

    #[test]
    fn render_frame_resolves_glyph_dependency_by_asset_id_not_by_slot_number() {
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(7, Arc::new(make_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
        banks.install_tilemap_bank(0, Arc::new(make_tilemap_with_palette(42, 2, TileSize::Size8)));

        let mut frame_composer = FrameComposer::new(
            16,
            16,
            Arc::clone(&banks) as Arc<dyn TilemapBankPoolAccess>,
            make_glyph_slot_index(&[(42, 7)]),
        );
        assert!(frame_composer.bind_tilemap_bank(0));

        let mut gfx = Gfx::new(16, 16, Arc::clone(&banks) as Arc<dyn GlyphBankPoolAccess>);
        frame_composer.render_frame(&mut gfx);
        gfx.present();

        assert_eq!(gfx.front_buffer()[0], Color::BLUE.raw());
    }
}
