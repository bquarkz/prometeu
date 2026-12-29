//! Installed graphics and their dependency index share one publication lock.
use prometeu_hal::render_resources::{ClosedGraphicsResources, GraphicsResourceHandle};
use prometeu_hal::{Game2DFramePacket, glyph_bank::GlyphBank, tilemap_bank::TilemapBank};
use std::sync::{
    Arc, RwLock,
    atomic::{AtomicU16, AtomicU64, Ordering},
};

static NEXT_ID: AtomicU64 = AtomicU64::new(1);
fn next_id() -> u64 {
    NEXT_ID.fetch_add(1, Ordering::Relaxed)
}

pub enum GraphicsInstall {
    Glyph { slot: usize, asset: i32, bank: Arc<GlyphBank> },
    Tilemap { slot: usize, bank: Arc<TilemapBank> },
}

pub struct GraphicsState {
    pub(crate) glyphs: [Option<Arc<GlyphBank>>; 16],
    pub(crate) maps: [Option<Arc<TilemapBank>>; 16],
    pub(crate) assets: [Option<i32>; 16],
    versions: [u64; 16],
    domain: u64,
    context: Arc<AtomicU64>,
}
impl Default for GraphicsState {
    fn default() -> Self {
        Self {
            glyphs: std::array::from_fn(|_| None),
            maps: std::array::from_fn(|_| None),
            assets: [None; 16],
            versions: [0; 16],
            domain: next_id(),
            context: Arc::new(AtomicU64::new(next_id())),
        }
    }
}
const UNKNOWN_PALETTE_COUNT: u16 = u16::MAX;

#[derive(Default)]
struct GraphicsStore {
    state: RwLock<GraphicsState>,
    // Zero is also the initial count for an empty slot.
    palette_counts: [AtomicU16; 16],
}

#[derive(Clone, Default)]
pub struct GraphicsPublication(Arc<GraphicsStore>);
impl GraphicsPublication {
    pub(crate) fn state(&self) -> &RwLock<GraphicsState> {
        &self.0.state
    }

    pub(crate) fn glyph_palette_available(&self, slot: usize, palette: u8) -> bool {
        let Some(cached) = self.0.palette_counts.get(slot) else { return false };
        let mut count = cached.load(Ordering::Acquire);
        if count == UNKNOWN_PALETTE_COUNT {
            let state = self.0.state.read().unwrap();
            // The palette ID is u8. Hold the guard through the store so a reader
            // of an old bank cannot repopulate the count after its replacement.
            count = state.glyphs[slot].as_ref().map_or(0, |b| b.palette_count().min(256) as u16);
            cached.store(count, Ordering::Release);
        }
        u16::from(palette) < count
    }

    fn set_glyph(&self, state: &mut GraphicsState, slot: usize, bank: Arc<GlyphBank>) {
        state.glyphs[slot] = Some(bank);
        self.0.palette_counts[slot].store(UNKNOWN_PALETTE_COUNT, Ordering::Release);
    }

    pub(crate) fn install_glyph(&self, slot: usize, bank: Arc<GlyphBank>) {
        if slot < 16 {
            self.set_glyph(&mut self.0.state.write().unwrap(), slot, bank);
        }
    }

    fn clear_glyphs_locked(&self, state: &mut GraphicsState) {
        state.glyphs.fill(None);
        state.assets.fill(None);
        // As in batch publication, new counts become visible only after the
        // write guard is released. Readers missing the cache take a read guard.
        for count in &self.0.palette_counts {
            count.store(UNKNOWN_PALETTE_COUNT, Ordering::Release);
        }
    }

    pub(crate) fn clear_glyphs(&self) {
        self.clear_glyphs_locked(&mut self.0.state.write().unwrap());
    }

    pub fn domain(&self) -> u64 {
        self.0.state.read().unwrap().domain
    }
    pub fn publish(&self, updates: Vec<GraphicsInstall>) {
        self.publish_observed(updates, |_| {});
    }
    fn publish_observed(&self, updates: Vec<GraphicsInstall>, mut after: impl FnMut(usize)) {
        let mut state = self.0.state.write().unwrap();
        for (index, update) in updates.into_iter().enumerate() {
            match update {
                GraphicsInstall::Glyph { slot, asset, bank } if slot < 16 => {
                    self.set_glyph(&mut state, slot, bank);
                    state.assets[slot] = Some(asset);
                }
                GraphicsInstall::Tilemap { slot, bank } if slot < 16 => {
                    if !state.maps[slot].as_ref().is_some_and(|old| Arc::ptr_eq(old, &bank)) {
                        state.versions[slot] = next_id();
                    }
                    state.maps[slot] = Some(bank);
                }
                _ => {}
            }
            after(index);
        }
    }
    pub fn clear(&self) {
        let mut state = self.0.state.write().unwrap();
        state.context.store(next_id(), Ordering::Release);
        self.clear_glyphs_locked(&mut state);
        state.maps.fill(None);
        state.versions.fill(0);
    }
    pub fn capture(&self, packet: &mut Game2DFramePacket) {
        self.capture_with_hud(packet, None);
    }
    pub fn capture_with_hud(
        &self,
        packet: &mut Game2DFramePacket,
        hud_bank: Option<Arc<GlyphBank>>,
    ) {
        self.capture_with_hud_and_slots(packet, hud_bank, [false; 16]);
    }

    pub fn capture_with_hud_and_slots(
        &self,
        packet: &mut Game2DFramePacket,
        hud_bank: Option<Arc<GlyphBank>>,
        candidate_slots: [bool; 16],
    ) {
        let state = self.0.state.read().unwrap();
        let maps: [Option<Arc<TilemapBank>>; 8] = std::array::from_fn(|layer| {
            packet.composer.tilemap_layers[layer]
                .and_then(|binding| usize::try_from(binding.bank_id).ok())
                .and_then(|slot| state.maps.get(slot))
                .and_then(Clone::clone)
        });
        let map_versions: [Option<u64>; 8] = std::array::from_fn(|layer| {
            packet.composer.tilemap_layers[layer]
                .and_then(|binding| usize::try_from(binding.bank_id).ok())
                .and_then(|slot| state.versions.get(slot))
                .copied()
                .filter(|version| *version != 0)
        });
        let map_glyph_slots: [Option<usize>; 8] = std::array::from_fn(|layer| {
            maps[layer].as_ref().and_then(|map| {
                state.assets.iter().rposition(|id| *id == Some(map.layers[0].glyph_asset_id))
            })
        });
        let mut requested = candidate_slots;
        for slot in map_glyph_slots.into_iter().flatten() {
            requested[slot] = true;
        }
        for sprite in &packet.composer.sprites {
            if let Some(used) =
                usize::try_from(sprite.bank_id).ok().and_then(|slot| requested.get_mut(slot))
            {
                *used = true;
            }
        }
        for command in packet.composer.hud.commands.iter().filter(|_| hud_bank.is_none()) {
            if let prometeu_hal::HudCommand::Glyph { bank_id, .. } = command
                && let Some(used) = requested.get_mut(usize::from(*bank_id))
            {
                *used = true;
            }
        }
        let mut glyphs: Vec<Arc<GlyphBank>> = Vec::new();
        let mut indices = [None; 16];
        for (slot, used) in requested.into_iter().enumerate() {
            if used && let Some(bank) = &state.glyphs[slot] {
                let index = glyphs.iter().position(|b| Arc::ptr_eq(b, bank)).unwrap_or_else(|| {
                    glyphs.push(bank.clone());
                    glyphs.len() - 1
                });
                indices[slot] = Some(index);
            }
        }
        let snapshot = CapturedGraphics {
            hud_bank,
            glyphs,
            indices,
            maps,
            map_versions,
            map_glyph_slots,
            domain: state.domain,
            context: state.context.clone(),
            generation: state.context.load(Ordering::Acquire),
        };
        packet.resources = Some(GraphicsResourceHandle::new(next_id(), snapshot));
    }
}
struct CapturedGraphics {
    hud_bank: Option<Arc<GlyphBank>>,
    glyphs: Vec<Arc<GlyphBank>>,
    indices: [Option<usize>; 16],
    maps: [Option<Arc<TilemapBank>>; 8],
    map_versions: [Option<u64>; 8],
    map_glyph_slots: [Option<usize>; 8],
    context: Arc<AtomicU64>,
    generation: u64,
    domain: u64,
}
impl ClosedGraphicsResources for CapturedGraphics {
    fn with_tilemap_layer(&self, layer: usize, read: &mut dyn FnMut(&TilemapBank)) -> bool {
        if let Some(map) = self.maps.get(layer).and_then(Option::as_ref) {
            read(map);
            true
        } else {
            false
        }
    }
    fn tilemap_layer_glyph_slot(&self, layer: usize) -> Option<usize> {
        self.map_glyph_slots.get(layer).copied().flatten()
    }
    fn tilemap_layer_identity(&self, layer: usize) -> Option<u64> {
        self.map_versions.get(layer).copied().flatten()
    }
    fn with_hud_glyph(&self, slot: usize, read: &mut dyn FnMut(&GlyphBank)) -> bool {
        if let Some(bank) = &self.hud_bank {
            read(bank);
            true
        } else {
            self.with_glyph(slot, read)
        }
    }
    fn domain(&self) -> u64 {
        self.domain
    }
    fn is_valid(&self) -> bool {
        self.context.load(Ordering::Acquire) == self.generation
    }
    fn with_glyph(&self, slot: usize, read: &mut dyn FnMut(&GlyphBank)) -> bool {
        if let Some(bank) = self.indices.get(slot).and_then(|i| *i).and_then(|i| self.glyphs.get(i))
        {
            read(bank);
            true
        } else {
            false
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::{
        ComposerFramePacket, FrameId, GameSpritePacket, RenderOwnership, RenderSubmission,
        app_mode::AppMode, color::Color, glyph_bank::TileSize,
    };
    use std::sync::{Barrier, mpsc};
    fn glyph(color: Color) -> Arc<GlyphBank> {
        let mut bank = GlyphBank::new(TileSize::Size8, 8, 8);
        bank.palette_mut(0).unwrap()[1] = color;
        bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
        Arc::new(bank)
    }
    fn map() -> Arc<TilemapBank> {
        use prometeu_hal::{
            tilemap::TileMap,
            tilemap_layer::{ParallaxFactor, TilemapLayer},
        };
        Arc::new(TilemapBank {
            layers: std::array::from_fn(|_| TilemapLayer {
                active: true,
                glyph_asset_id: 100,
                tile_size: TileSize::Size8,
                parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
                tilemap: TileMap { width: 0, height: 0, tiles: vec![] },
            }),
        })
    }
    fn packet() -> Game2DFramePacket {
        Game2DFramePacket::new(
            ComposerFramePacket {
                tilemap_layers: Box::new([
                    Some(prometeu_hal::render_submission::TilemapLayerPacket {
                        binding_id: 1,
                        bank_id: 0,
                        origin_x: 0,
                        origin_y: 0,
                    }),
                    None,
                    None,
                    None,
                    None,
                    None,
                    None,
                    None,
                ]),
                sprites: vec![GameSpritePacket {
                    glyph_id: 0,
                    palette_id: 0,
                    x: 0,
                    y: 0,
                    layer: 0,
                    bank_id: 1,
                    flip_x: false,
                    flip_y: false,
                    priority: 0,
                }],
                ..Default::default()
            },
            vec![],
        )
    }
    fn updates(color: Color) -> Vec<GraphicsInstall> {
        vec![
            GraphicsInstall::Glyph { slot: 0, asset: 100, bank: glyph(color) },
            GraphicsInstall::Glyph { slot: 1, asset: 101, bank: glyph(color) },
            GraphicsInstall::Tilemap { slot: 0, bank: map() },
        ]
    }
    fn colors(handle: &GraphicsResourceHandle) -> [Option<Color>; 2] {
        [0, 1].map(|slot| handle.with_glyph(slot, |b| b.resolve_color(0, 1).unwrap()))
    }
    #[test]
    fn batch_capture_cannot_observe_a_partial_installation() {
        let state = GraphicsPublication::default();
        state.publish(updates(Color::RED));
        let mut old = packet();
        state.capture(&mut old);
        let entered = Arc::new(Barrier::new(2));
        let resume = entered.clone();
        let done = Arc::new(Barrier::new(2));
        let complete_batch = done.clone();
        let writer = state.clone();
        let thread = std::thread::spawn(move || {
            writer.publish_observed(updates(Color::BLUE), |i| {
                if i == 0 {
                    resume.wait();
                    complete_batch.wait();
                }
            })
        });
        entered.wait();
        let capture = state.clone();
        let (tx, rx) = mpsc::channel();
        let reader = std::thread::spawn(move || {
            let mut p = packet();
            capture.capture(&mut p);
            tx.send(p).unwrap();
        });
        assert!(rx.try_recv().is_err()); // publication holds the common lock
        done.wait();
        thread.join().unwrap();
        reader.join().unwrap();
        let new = rx.recv().unwrap();
        assert_eq!(colors(old.resources.as_ref().unwrap()), [Some(Color::RED); 2]);
        assert_eq!(colors(new.resources.as_ref().unwrap()), [Some(Color::BLUE); 2]);
        assert_eq!(new.resources.as_ref().unwrap().tilemap_layer_glyph_slot(0), Some(0));
    }
    #[test]
    fn validation_cannot_observe_a_partially_published_palette_change() {
        let publication = GraphicsPublication::default();
        publication.publish(updates(Color::RED));
        assert!(publication.glyph_palette_available(0, 0));
        assert!(!publication.glyph_palette_available(1, 1));
        let wide = Arc::new(GlyphBank::with_palette_count(TileSize::Size8, 8, 8, 2));
        let batch = (0..2)
            .map(|slot| GraphicsInstall::Glyph {
                slot,
                asset: 100 + slot as i32,
                bank: wide.clone(),
            })
            .collect();

        let (entered_tx, entered) = mpsc::channel();
        let (resume, resume_rx) = mpsc::channel();
        std::thread::scope(|scope| {
            let state = publication.clone();
            scope.spawn(move || {
                state.publish_observed(batch, |i| {
                    if i == 0 {
                        entered_tx.send(()).unwrap();
                        resume_rx.recv().unwrap();
                    }
                })
            });
            entered.recv().unwrap();
            let state = publication.clone();
            let (started_tx, started) = mpsc::channel();
            let (read_tx, read) = mpsc::channel();
            scope.spawn(move || {
                started_tx.send(()).unwrap();
                read_tx
                    .send([
                        state.glyph_palette_available(0, 1),
                        state.glyph_palette_available(1, 1),
                    ])
                    .unwrap();
            });
            started.recv().unwrap();
            // The touched slot may block until commit. If the read completes
            // during the pause it must still see both old counts.
            let early = read.recv_timeout(std::time::Duration::from_millis(20));
            resume.send(()).unwrap();
            match early {
                Ok(pair) => assert_eq!(pair, [false, false]),
                Err(mpsc::RecvTimeoutError::Timeout) => {
                    let pair = read.recv().unwrap();
                    assert_ne!(pair, [true, false]); // new slot 0 followed by old slot 1
                }
                Err(error) => panic!("palette reader disconnected: {error}"),
            }
        });
    }

    #[test]
    fn capture_preserves_absence_and_deduplicates_repeated_bank_allocations() {
        let state = GraphicsPublication::default();
        let bank = glyph(Color::RED);
        state.publish(vec![
            GraphicsInstall::Glyph { slot: 0, asset: 100, bank: bank.clone() },
            GraphicsInstall::Glyph { slot: 1, asset: 101, bank: bank.clone() },
            GraphicsInstall::Tilemap { slot: 0, bank: map() },
        ]);
        let normal = Arc::strong_count(&bank);
        let mut p = packet();
        state.capture(&mut p);
        assert_eq!(Arc::strong_count(&bank), normal + 1); // layers/sprite/slot aliases share one retained allocation
        let copy = p.clone();
        drop(p);
        assert_eq!(Arc::strong_count(&bank), normal + 1);
        drop(copy);
        assert_eq!(Arc::strong_count(&bank), normal);
        let mut missing = packet();
        missing.composer.sprites[0].bank_id = 2;
        state.capture(&mut missing);
        state.publish(vec![GraphicsInstall::Glyph { slot: 2, asset: 102, bank }]);
        assert_eq!(missing.resources.unwrap().with_glyph(2, |_| ()), None);
        assert!(
            std::mem::size_of::<GraphicsResourceHandle>()
                <= 24 + std::mem::size_of::<Option<RenderOwnership>>()
        );
        println!(
            "snapshot_metadata_struct_bytes={} handle_bytes={} unique_bank_vector_capacity_bytes_min={} allocator_and_arc_headers=excluded",
            std::mem::size_of::<CapturedGraphics>(),
            std::mem::size_of::<GraphicsResourceHandle>(),
            4 * std::mem::size_of::<Arc<GlyphBank>>()
        );
    }
    #[test]
    fn installs_do_not_block_on_drawing_and_closed_reads_stay_on_the_old_set() {
        let state = GraphicsPublication::default();
        state.publish(updates(Color::RED));
        let mut p = packet();
        state.capture(&mut p);
        let handle = p.resources.unwrap();
        handle
            .with_glyph(0, |bank| {
                let writer = state.clone();
                std::thread::spawn(move || writer.publish(updates(Color::BLUE))).join().unwrap();
                assert_eq!(bank.resolve_color(0, 1).unwrap(), Color::RED);
                assert_eq!(
                    handle.with_glyph(1, |b| b.resolve_color(0, 1).unwrap()),
                    Some(Color::RED)
                );
            })
            .unwrap();
    }
    #[test]
    fn shutdown_and_ownership_changes_cannot_retarget_a_closed_handle() {
        let state = GraphicsPublication::default();
        state.publish(updates(Color::RED));
        let mut p = packet();
        state.capture(&mut p);
        let owner = RenderOwnership::new(
            10,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000007"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let submission = RenderSubmission::game2d(FrameId::new(10), p).with_ownership(owner);
        let prometeu_hal::RenderSubmissionPacket::Game2D(p) = &submission.packet else {
            unreachable!()
        };
        let handle = p.resources.as_ref().unwrap();
        assert!(handle.is_valid_for(owner));
        assert!(
            !handle.is_valid_for(RenderOwnership::new(
                11,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000007"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
            ))
        );
        state.clear();
        state.publish(updates(Color::BLUE));
        assert!(!handle.is_valid_for(owner));
        assert_eq!(handle.with_glyph(0, |_| ()), None);
    }
}
