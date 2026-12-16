//! Thread-local, diagnostic-only raster counts. Not enabled by raster-measure.
use std::cell::RefCell;

#[derive(Clone, Copy, Debug, Default)]
pub struct LayerCounts {
    pub candidate_pixels: u64,
    pub cache_examined: u64,
    pub cache_writes: u64,
    pub indexed_examined: u64,
    pub indexed_writes: u64,
    pub fill_examined: u64,
    pub fill_writes: u64,
    pub indexed_tiles: u64,
    pub fill_tiles: u64,
}
#[derive(Clone, Copy, Debug, Default)]
pub struct Counts {
    pub probes: u64,
    pub empty_misses: u64,
    pub collisions: u64,
    pub hits_prepared: u64,
    pub hits_unprepared: u64,
    pub preparation_failures: u64,
    pub prepared_bytes: u64,
    pub bypasses: u64,
    pub non_cache_tiles: u64,
    pub rows_empty: u64,
    pub rows_full: u64,
    pub rows_mixed: u64,
    pub layers: [LayerCounts; 4],
    pub controller_requested: u64,
    pub controller_accepted: u64,
    pub hardware_requested: u64,
    pub hardware_accepted: u64,
    pub hardware_bank_rejected: u64,
    pub packet_sprites: u64,
    pub loaded_sprites: u64,
    pub sprite_attempts: u64,
    pub sprite_missing_bank: u64,
    pub sprite_missing_glyph: u64,
    pub sprite_unknown_alpha: u64,
    pub sprite_visible: u64,
    pub sprite_candidates: u64,
    pub sprite_examined: u64,
    pub sprite_nontransparent: u64,
    pub sprite_writes: u64,
    pub sprite_unique_frame_pixels: u64,
}
thread_local! { static COUNTS: RefCell<Counts> = RefCell::new(Counts::default()); }
thread_local! { static LAYER: std::cell::Cell<usize> = const { std::cell::Cell::new(0) }; }
thread_local! { static SPRITE_PIXELS: RefCell<Vec<bool>> = const { RefCell::new(Vec::new()) }; }
pub(crate) fn update(f: impl FnOnce(&mut Counts)) {
    COUNTS.with(|c| f(&mut c.borrow_mut()));
}
pub(crate) fn set_layer(layer: usize) {
    LAYER.with(|l| l.set(layer));
}
pub(crate) fn layer(f: impl FnOnce(&mut LayerCounts)) {
    LAYER.with(|l| update(|c| f(&mut c.layers[l.get()])));
}
pub(crate) fn begin_sprite_frame(width: usize, height: usize) {
    SPRITE_PIXELS.with(|pixels| {
        let mut p = pixels.borrow_mut();
        p.clear();
        p.resize(width * height, false);
    });
}
pub(crate) fn sprite_write(index: usize) {
    SPRITE_PIXELS.with(|pixels| {
        let mut pixels = pixels.borrow_mut();
        if !pixels[index] {
            pixels[index] = true;
            update(|c| c.sprite_unique_frame_pixels += 1);
        }
    });
}
pub fn reset() {
    COUNTS.with(|c| *c.borrow_mut() = Counts::default());
    set_layer(0);
    SPRITE_PIXELS.with(|p| p.borrow_mut().clear());
}
pub fn snapshot() -> Counts {
    COUNTS.with(|c| *c.borrow())
}
