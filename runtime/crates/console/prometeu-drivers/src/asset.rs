#![allow(clippy::collapsible_if)]
use crate::graphics_resources::{GraphicsInstall, GraphicsPublication};

mod decode;
mod resumable;
use crate::audio::bank_format::{DecodedAudioBank, decode_audio_bank};
use crate::memory_banks::{
    GlyphBankPoolInstaller, SoundBankPoolInstaller, TilemapBankPoolInstaller,
};
use prometeu_hal::AssetBridge;
use prometeu_hal::asset::{
    AssetBacklogInfo, AssetBacklogPosition, AssetCodec, AssetEntry, AssetId, AssetLeaseId,
    AssetLoadError, AssetOpStatus, AssetTargetStatus, BankTelemetry, BankType, HandleId,
    LoadStatus, PreloadEntry, SlotRef, SlotStats, TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1,
    TILEMAP_HEADER_BYTES_V1, TILEMAP_LAYER_COUNT_V1, TILEMAP_LAYER_HEADER_BYTES_V1,
    TILEMAP_PAYLOAD_MAGIC_V1, TILEMAP_PAYLOAD_VERSION_V1, TILEMAP_TILE_RECORD_BYTES_V1,
};
use prometeu_hal::cartridge::AssetsPayloadSource;
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::glyph_bank::{GlyphBank, TileSize};
use prometeu_hal::music_bank::MusicBank;
use prometeu_hal::sound_bank::SoundBank;
use prometeu_hal::tile::Tile;
use prometeu_hal::tilemap::TileMap;
use prometeu_hal::tilemap_bank::TilemapBank;
use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
use std::collections::{HashMap, VecDeque};
use std::io::Read;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, RwLock};
use std::thread;
use std::time::Instant;

type ResidentMap<T> = HashMap<AssetId, ResidentEntry<T>>;
type StagedValue<T> = (Arc<T>, usize);
type StagingMap<T> = HashMap<HandleId, StagedValue<T>>;

type AssetTable = HashMap<AssetId, AssetEntry>;
type HandleTable = HashMap<HandleId, LoadHandleInfo>;
type TargetHandleTable = HashMap<SlotRef, HandleId>;
type TargetGenerationTable = HashMap<SlotRef, u64>;

const ASSET_PROGRESS_IDLE: u16 = 0;
const ASSET_PROGRESS_LOADING: u16 = 1_000;
const ASSET_PROGRESS_DONE: u16 = 10_000;
const ASSET_TELEMETRY_SAMPLE_WINDOW: usize = 32;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct AssetLatencyPercentiles {
    pub p50_micros: u64,
    pub p95_micros: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct AssetPipelineTelemetry {
    pub submitted_requests: u64,
    pub started_jobs: u64,
    pub completed_jobs: u64,
    pub failed_jobs: u64,
    pub canceled_requests: u64,
    pub superseded_requests: u64,
    pub stale_results_discarded: u64,
    pub current_backlog_depth: usize,
    pub max_backlog_depth: usize,
    pub active_progress: u16,
    pub glyph_latency: AssetLatencyPercentiles,
    pub sound_latency: AssetLatencyPercentiles,
    pub music_latency: AssetLatencyPercentiles,
    pub tilemap_latency: AssetLatencyPercentiles,
    pub last_asset_id: Option<AssetId>,
    pub last_asset_latency: AssetLatencyPercentiles,
}

#[derive(Default)]
struct AssetPipelineTelemetryState {
    snapshot: AssetPipelineTelemetry,
    bank_samples: HashMap<BankType, VecDeque<u64>>,
    asset_samples: HashMap<AssetId, VecDeque<u64>>,
}

impl AssetPipelineTelemetryState {
    fn record_submitted(&mut self, backlog_depth: usize) {
        self.snapshot.submitted_requests += 1;
        self.snapshot.current_backlog_depth = backlog_depth;
        self.snapshot.max_backlog_depth = self.snapshot.max_backlog_depth.max(backlog_depth);
    }

    fn record_started(&mut self, backlog_depth: usize) {
        self.snapshot.started_jobs += 1;
        self.snapshot.current_backlog_depth = backlog_depth;
        self.snapshot.active_progress = ASSET_PROGRESS_LOADING;
    }

    fn record_completed(&mut self, asset_id: AssetId, bank_type: BankType, duration_micros: u64) {
        self.snapshot.completed_jobs += 1;
        self.snapshot.active_progress = ASSET_PROGRESS_IDLE;
        self.record_latency_sample(asset_id, bank_type, duration_micros);
    }

    fn record_failed(&mut self, asset_id: AssetId, bank_type: BankType, duration_micros: u64) {
        self.snapshot.failed_jobs += 1;
        self.snapshot.active_progress = ASSET_PROGRESS_IDLE;
        self.record_latency_sample(asset_id, bank_type, duration_micros);
    }

    fn record_canceled(&mut self) {
        self.snapshot.canceled_requests += 1;
    }

    fn record_superseded(&mut self, count: usize) {
        self.snapshot.superseded_requests += count as u64;
    }

    fn record_stale_discard(&mut self) {
        self.snapshot.stale_results_discarded += 1;
        self.snapshot.superseded_requests += 1;
        self.snapshot.active_progress = ASSET_PROGRESS_IDLE;
    }

    fn record_latency_sample(
        &mut self,
        asset_id: AssetId,
        bank_type: BankType,
        duration_micros: u64,
    ) {
        push_sample(
            self.bank_samples.entry(bank_type).or_default(),
            duration_micros,
            ASSET_TELEMETRY_SAMPLE_WINDOW,
        );
        push_sample(
            self.asset_samples.entry(asset_id).or_default(),
            duration_micros,
            ASSET_TELEMETRY_SAMPLE_WINDOW,
        );
        self.snapshot.glyph_latency = percentile_snapshot(self.bank_samples.get(&BankType::GLYPH));
        self.snapshot.sound_latency = percentile_snapshot(self.bank_samples.get(&BankType::SOUNDS));
        self.snapshot.music_latency = percentile_snapshot(self.bank_samples.get(&BankType::MUSIC));
        self.snapshot.tilemap_latency =
            percentile_snapshot(self.bank_samples.get(&BankType::TILEMAP));
        self.snapshot.last_asset_id = Some(asset_id);
        self.snapshot.last_asset_latency = percentile_snapshot(self.asset_samples.get(&asset_id));
    }
}

fn push_sample(samples: &mut VecDeque<u64>, value: u64, window: usize) {
    samples.push_back(value);
    while samples.len() > window {
        samples.pop_front();
    }
}

fn percentile_snapshot(samples: Option<&VecDeque<u64>>) -> AssetLatencyPercentiles {
    let Some(samples) = samples else {
        return AssetLatencyPercentiles::default();
    };
    if samples.is_empty() {
        return AssetLatencyPercentiles::default();
    }

    let mut sorted = samples.iter().copied().collect::<Vec<_>>();
    sorted.sort_unstable();
    AssetLatencyPercentiles {
        p50_micros: percentile_value(&sorted, 50),
        p95_micros: percentile_value(&sorted, 95),
    }
}

fn percentile_value(sorted: &[u64], percentile: usize) -> u64 {
    let index = ((sorted.len() - 1) * percentile).div_ceil(100);
    sorted[index]
}

#[derive(Clone, Default)]
pub struct GlyphAssetSlotIndex {
    publication: GraphicsPublication,
}
impl GlyphAssetSlotIndex {
    pub fn new() -> Self {
        Self::default()
    }
    pub fn glyph_slot_for_asset(&self, asset_id: AssetId) -> Option<usize> {
        self.publication.state().read().unwrap().assets.iter().rposition(|id| *id == Some(asset_id))
    }
    pub fn rebuild_from_slots(&self, slots: &[Option<AssetId>; 16]) {
        self.publication.state().write().unwrap().assets = *slots;
    }
    fn clear(&self) {
        self.publication.state().write().unwrap().assets.fill(None);
    }
}

const GLYPH_BANK_MAX_PALETTE_COUNT_V1: usize = 64;
const GLYPH_BANK_COLORS_PER_PALETTE: usize = 16;
const GLYPH_BANK_PALETTE_BYTES_PER_PALETTE: usize =
    GLYPH_BANK_COLORS_PER_PALETTE * size_of::<u32>();

/// Resident metadata for a decoded/materialized asset inside a BankPolicy.
#[derive(Debug)]
pub struct ResidentEntry<T> {
    /// The resident, materialized object.
    pub value: Arc<T>,

    /// Resident size in bytes (post-decode). Used for telemetry/budgets.
    pub bytes: usize,

    // /// Pin count (optional): if > 0, entry should not be evicted by policy.
    // pub pins: u32,
    /// Telemetry / profiling fields (optional but useful).
    pub loads: u64,
    pub last_used: Instant,
}

impl<T> ResidentEntry<T> {
    pub fn new(value: Arc<T>, bytes: usize) -> Self {
        Self {
            value,
            bytes,
            // pins: 0,
            loads: 1,
            last_used: Instant::now(),
        }
    }
}

/// Encapsulates the residency and staging policy for a specific type of asset.
/// This is internal to the AssetManager and not visible to peripherals.
pub struct BankPolicy<T> {
    /// Dedup table: asset_id -> resident entry (value + telemetry).
    pub resident: Arc<RwLock<ResidentMap<T>>>,

    /// Staging area: handle -> value ready to commit.
    pub staging: Arc<RwLock<StagingMap<T>>>,

    /// Total bytes currently in resident storage.
    pub used_bytes: Arc<AtomicUsize>,
    /// Bytes in staging awaiting commit.
    pub inflight_bytes: Arc<AtomicUsize>,
}

impl<T> Clone for BankPolicy<T> {
    fn clone(&self) -> Self {
        Self {
            resident: Arc::clone(&self.resident),
            staging: Arc::clone(&self.staging),
            used_bytes: Arc::clone(&self.used_bytes),
            inflight_bytes: Arc::clone(&self.inflight_bytes),
        }
    }
}

impl<T> BankPolicy<T> {
    pub fn new() -> Self {
        Self {
            resident: Arc::new(RwLock::new(HashMap::new())),
            staging: Arc::new(RwLock::new(HashMap::new())),
            used_bytes: Arc::new(AtomicUsize::new(0)),
            inflight_bytes: Arc::new(AtomicUsize::new(0)),
        }
    }

    /// Try get a resident value by asset_id (dedupe path).
    pub fn get_resident(&self, asset_id: AssetId) -> Option<Arc<T>> {
        let mut map = self.resident.write().unwrap();
        let entry = map.get_mut(&asset_id)?;
        entry.last_used = Instant::now();
        Some(Arc::clone(&entry.value))
    }

    /// Insert or reuse a resident entry. Returns the resident Arc<T>.
    pub fn put_resident(&self, asset_id: AssetId, value: Arc<T>, bytes: usize) -> Arc<T> {
        let mut map = self.resident.write().unwrap();
        match map.get_mut(&asset_id) {
            Some(existing) => {
                existing.last_used = Instant::now();
                existing.loads += 1;
                Arc::clone(&existing.value)
            }
            None => {
                let entry = ResidentEntry::new(Arc::clone(&value), bytes);
                map.insert(asset_id, entry);
                self.used_bytes.fetch_add(bytes, Ordering::Relaxed);
                value
            }
        }
    }

    /// Place a value into staging for a given handle.
    pub fn stage(&self, handle: HandleId, value: Arc<T>, bytes: usize) {
        self.staging.write().unwrap().insert(handle, (value, bytes));
        self.inflight_bytes.fetch_add(bytes, Ordering::Relaxed);
    }

    /// Take staged value (used by commit path).
    pub fn take_staging(&self, handle: HandleId) -> Option<StagedValue<T>> {
        let entry = self.staging.write().unwrap().remove(&handle);
        if let Some((_, bytes)) = entry.as_ref() {
            self.inflight_bytes.fetch_sub(*bytes, Ordering::Relaxed);
        }
        entry
    }

    pub fn clear(&self) {
        self.resident.write().unwrap().clear();
        self.staging.write().unwrap().clear();
        self.used_bytes.store(0, Ordering::Relaxed);
        self.inflight_bytes.store(0, Ordering::Relaxed);
    }
}

#[derive(Default)]
struct ManagedSlots {
    next_lease: AssetLeaseId,
    leases: HashMap<AssetLeaseId, SlotRef>,
    reservations: HashMap<SlotRef, Reservation>,
}

struct Reservation {
    asset_id: AssetId,
    handle: HandleId,
    users: usize,
    generation: u64,
}

pub struct AssetManager {
    managed: Mutex<ManagedSlots>,
    assets: Arc<RwLock<AssetTable>>,
    handles: Arc<RwLock<HandleTable>>,
    target_handles: Arc<RwLock<TargetHandleTable>>,
    target_generations: Arc<RwLock<TargetGenerationTable>>,
    next_handle_id: Mutex<HandleId>,
    assets_data: Arc<RwLock<AssetsPayloadSource>>,
    pipeline_telemetry: Arc<Mutex<AssetPipelineTelemetryState>>,

    /// Narrow hardware interfaces
    gfx_installer: Arc<dyn GlyphBankPoolInstaller>,
    sound_installer: Arc<dyn SoundBankPoolInstaller>,
    tilemap_installer: Arc<dyn TilemapBankPoolInstaller>,

    /// Track what is installed in each hardware slot (for stats/info).
    gfx_slots: Arc<RwLock<[Option<AssetId>; 16]>>,
    glyph_slot_index: GlyphAssetSlotIndex,
    graphics_publication: Option<GraphicsPublication>,
    sound_slots: Arc<RwLock<[Option<AssetId>; 16]>>,
    music_slots: Arc<RwLock<[Option<AssetId>; 16]>>,
    tilemap_slots: Arc<RwLock<[Option<AssetId>; 16]>>,

    /// Residency policy for GFX glyph banks.
    gfx_policy: BankPolicy<GlyphBank>,
    /// Residency policy for sound banks.
    sound_policy: BankPolicy<SoundBank>,
    music_policy: BankPolicy<MusicBank>,
    /// Residency policy for tilemap banks.
    tilemap_policy: BankPolicy<TilemapBank>,

    load_worker: AssetLoadWorker,

    // Commits that are ready to be applied at the next frame boundary.
    pending_commits: Mutex<Vec<(HandleId, u64)>>,
    preload_handles: Mutex<Vec<HandleId>>,
    preload_failed: std::sync::atomic::AtomicBool,
}

struct LoadHandleInfo {
    _asset_id: AssetId,
    slot: SlotRef,
    status: LoadStatus,
    request_generation: u64,
    progress: u16,
}

#[derive(Clone)]
struct AssetLoadJob {
    handle_id: HandleId,
    asset_id: AssetId,
    slot: SlotRef,
    request_generation: u64,
    entry: AssetEntry,
}

struct AssetLoadJobResources<'a> {
    handles: &'a Arc<RwLock<HandleTable>>,
    target_generations: &'a Arc<RwLock<TargetGenerationTable>>,
    assets_data: &'a Arc<RwLock<AssetsPayloadSource>>,
    pipeline_telemetry: &'a Arc<Mutex<AssetPipelineTelemetryState>>,
    gfx_policy: &'a BankPolicy<GlyphBank>,
    sound_policy: &'a BankPolicy<SoundBank>,
    music_policy: &'a BankPolicy<MusicBank>,
    tilemap_policy: &'a BankPolicy<TilemapBank>,
}

#[derive(Default)]
struct AssetLoadQueueState {
    pending: VecDeque<AssetLoadJob>,
    active: Option<AssetLoadJob>,
    shutdown: bool,
    scheduled: bool,
}

#[derive(Default)]
struct AssetLoadQueue {
    state: Mutex<AssetLoadQueueState>,
    ready: Condvar,
}

impl AssetLoadQueue {
    fn submit(&self, job: AssetLoadJob) -> usize {
        let mut state = self.state.lock().unwrap();
        if state.shutdown {
            return 0;
        }
        let before_len = state.pending.len();
        state.pending.retain(|pending| pending.slot != job.slot);
        let removed = before_len - state.pending.len();
        state.pending.push_back(job);
        self.ready.notify_one();
        removed
    }

    fn next_job(&self) -> Option<AssetLoadJob> {
        let mut state = self.state.lock().unwrap();
        loop {
            if let Some(job) = state.pending.pop_front() {
                state.active = Some(job.clone());
                return Some(job);
            }
            if state.shutdown {
                return None;
            }
            state = self.ready.wait(state).unwrap();
        }
    }

    fn clear_pending(&self) {
        self.state.lock().unwrap().pending.clear();
    }

    fn complete_active(&self, handle_id: HandleId, request_generation: u64) {
        let mut state = self.state.lock().unwrap();
        if state.active.as_ref().is_some_and(|job| {
            job.handle_id == handle_id && job.request_generation == request_generation
        }) {
            state.active = None;
        }
    }

    fn pending_count(&self) -> usize {
        self.state.lock().unwrap().pending.len()
    }

    fn active_job(&self) -> Option<AssetLoadJob> {
        self.state.lock().unwrap().active.clone()
    }

    fn pending_position(&self, handle_id: HandleId, generation: Option<u64>) -> Option<usize> {
        self.state
            .lock()
            .unwrap()
            .pending
            .iter()
            .position(|job| {
                job.handle_id == handle_id
                    && generation.is_none_or(|generation| job.request_generation == generation)
            })
            .map(|index| index + 1)
    }

    fn move_pending(&self, handle_id: HandleId, new_position: usize) -> bool {
        if new_position == 0 {
            return false;
        }

        let mut state = self.state.lock().unwrap();
        let Some(current_index) = state.pending.iter().position(|job| job.handle_id == handle_id)
        else {
            return false;
        };
        let Some(job) = state.pending.remove(current_index) else {
            return false;
        };
        let insert_index = new_position.saturating_sub(1).min(state.pending.len());
        state.pending.insert(insert_index, job);
        true
    }

    fn shutdown(&self) {
        let mut state = self.state.lock().unwrap();
        state.pending.clear();
        state.shutdown = true;
        self.ready.notify_all();
    }
}

struct AssetLoadWorker {
    queue: Arc<AssetLoadQueue>,
    join_handle: Option<thread::JoinHandle<()>>,
    shared: Option<(Arc<dyn prometeu_hal::background_work::BackgroundWork>, resumable::Resources)>,
}

impl AssetLoadWorker {
    #[allow(clippy::too_many_arguments)]
    fn new(
        handles: Arc<RwLock<HandleTable>>,
        target_generations: Arc<RwLock<TargetGenerationTable>>,
        assets_data: Arc<RwLock<AssetsPayloadSource>>,
        pipeline_telemetry: Arc<Mutex<AssetPipelineTelemetryState>>,
        gfx_policy: BankPolicy<GlyphBank>,
        sound_policy: BankPolicy<SoundBank>,
        music_policy: BankPolicy<MusicBank>,
        tilemap_policy: BankPolicy<TilemapBank>,
    ) -> Self {
        let queue = Arc::new(AssetLoadQueue::default());
        let worker_queue = Arc::clone(&queue);
        let join_handle = thread::spawn(move || {
            let resources = AssetLoadJobResources {
                handles: &handles,
                target_generations: &target_generations,
                assets_data: &assets_data,
                pipeline_telemetry: &pipeline_telemetry,
                gfx_policy: &gfx_policy,
                sound_policy: &sound_policy,
                music_policy: &music_policy,
                tilemap_policy: &tilemap_policy,
            };
            while let Some(job) = worker_queue.next_job() {
                AssetManager::process_load_job(job.clone(), &resources);
                worker_queue.complete_active(job.handle_id, job.request_generation);
            }
        });

        Self { queue, join_handle: Some(join_handle), shared: None }
    }

    fn submit_counting_superseded(&self, job: AssetLoadJob) -> usize {
        let removed = self.queue.submit(job);
        if let Some((lane, resources)) = &self.shared {
            resumable::schedule(self.queue.clone(), lane.clone(), resources.clone());
        }
        removed
    }

    fn clear_pending(&self) {
        self.queue.clear_pending();
    }

    fn pending_count(&self) -> usize {
        self.queue.pending_count()
    }

    fn active_job(&self) -> Option<AssetLoadJob> {
        self.queue.active_job()
    }

    fn pending_position(&self, handle_id: HandleId, generation: Option<u64>) -> Option<usize> {
        self.queue.pending_position(handle_id, generation)
    }

    fn move_pending(&self, handle_id: HandleId, new_position: usize) -> bool {
        self.queue.move_pending(handle_id, new_position)
    }
}

impl Drop for AssetLoadWorker {
    fn drop(&mut self) {
        self.queue.shutdown();
        if let Some(join_handle) = self.join_handle.take() {
            let _ = join_handle.join();
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum AssetOpMode {
    DirectFromSlice,
    StageInMemory,
}

impl AssetBridge for AssetManager {
    fn unload_audio(&self, music: bool, slot: usize) -> AssetOpStatus {
        self.unload_audio(music, slot)
    }
    fn bind_background_work(
        &mut self,
        lane: Arc<dyn prometeu_hal::background_work::BackgroundWork>,
    ) -> bool {
        if self.load_worker.shared.as_ref().is_some_and(|(bound, _)| Arc::ptr_eq(bound, &lane)) {
            return true;
        }
        // Bind only before loading: replacing an active worker could block the main lane.
        if self.load_worker.pending_count() != 0 || self.load_worker.active_job().is_some() {
            return false;
        }
        let resources = resumable::Resources::new(self);
        self.load_worker = AssetLoadWorker {
            queue: Arc::new(AssetLoadQueue::default()),
            join_handle: None,
            shared: Some((lane, resources)),
        };
        true
    }
    fn initialize_for_cartridge(
        &self,
        assets: Vec<AssetEntry>,
        preload: Vec<PreloadEntry>,
        assets_data: AssetsPayloadSource,
    ) {
        self.initialize_for_cartridge(assets, preload, assets_data)
    }
    fn preloads_ready(&self) -> Result<bool, AssetLoadError> {
        if self.preload_failed.load(std::sync::atomic::Ordering::Acquire) {
            return Err(AssetLoadError::BackendError);
        }
        Ok(self.preload_handles.lock().unwrap().is_empty())
    }
    fn load(&self, asset_id: AssetId, slot_index: usize) -> Result<HandleId, AssetLoadError> {
        self.load(asset_id, slot_index)
    }
    fn acquire(&self, asset_id: AssetId, slot: usize) -> Result<AssetLeaseId, AssetLoadError> {
        self.acquire(asset_id, slot)
    }
    fn lease_status(&self, lease: AssetLeaseId) -> AssetBacklogPosition {
        self.lease_status(lease)
    }
    fn lease_commit(&self, lease: AssetLeaseId) -> AssetOpStatus {
        self.lease_commit(lease)
    }
    fn release_lease(&self, lease: AssetLeaseId) -> AssetOpStatus {
        self.release_lease(lease)
    }
    fn status(&self, handle: HandleId) -> LoadStatus {
        self.status(handle)
    }
    fn commit(&self, handle: HandleId) -> AssetOpStatus {
        self.commit(handle)
    }
    fn cancel(&self, handle: HandleId) -> AssetOpStatus {
        self.cancel(handle)
    }
    fn backlog_info(&self) -> AssetBacklogInfo {
        self.backlog_info()
    }
    fn backlog_position(&self, handle: HandleId) -> AssetBacklogPosition {
        self.backlog_position(handle)
    }
    fn backlog_move(&self, handle: HandleId, new_position: usize) -> AssetOpStatus {
        self.backlog_move(handle, new_position)
    }
    fn backlog_promote(&self, handle: HandleId) -> AssetOpStatus {
        self.backlog_promote(handle)
    }
    fn backlog_demote(&self, handle: HandleId) -> AssetOpStatus {
        self.backlog_demote(handle)
    }
    fn target_status(&self, bank_type: BankType, slot: usize) -> AssetTargetStatus {
        self.target_status(bank_type, slot)
    }
    fn apply_commits(&self) {
        self.apply_commits()
    }
    fn bank_telemetry(&self) -> Vec<BankTelemetry> {
        self.bank_telemetry()
    }
    fn slot_info(&self, slot: SlotRef) -> SlotStats {
        self.slot_info(slot)
    }
    fn shutdown(&self) {
        self.shutdown()
    }
}

impl AssetManager {
    fn decode_glyph_bank_layout(
        entry: &AssetEntry,
    ) -> Result<(TileSize, usize, usize, usize, usize, usize), String> {
        decode::glyph_layout(entry)
    }

    fn unpack_glyph_bank_pixels(packed_pixels: &[u8], logical_pixels: usize) -> Vec<u8> {
        let mut pixels = Vec::with_capacity(logical_pixels);
        decode::append_pixels(&mut pixels, packed_pixels, logical_pixels);
        pixels
    }

    fn op_mode_for(entry: &AssetEntry) -> Result<AssetOpMode, String> {
        match (entry.bank_type, entry.codec) {
            (BankType::GLYPH, AssetCodec::None) => Ok(AssetOpMode::StageInMemory),
            (BankType::SOUNDS, AssetCodec::None) | (BankType::MUSIC, AssetCodec::None) => {
                Ok(AssetOpMode::DirectFromSlice)
            }
            (BankType::TILEMAP, AssetCodec::None) => Ok(AssetOpMode::DirectFromSlice),
        }
    }

    pub fn new(
        assets: Vec<AssetEntry>,
        assets_data: AssetsPayloadSource,
        gfx_installer: Arc<dyn GlyphBankPoolInstaller>,
        sound_installer: Arc<dyn SoundBankPoolInstaller>,
        tilemap_installer: Arc<dyn TilemapBankPoolInstaller>,
    ) -> Self {
        let mut asset_map = HashMap::new();
        for entry in assets {
            asset_map.insert(entry.asset_id, entry);
        }

        let handles = Arc::new(RwLock::new(HashMap::new()));
        let target_generations = Arc::new(RwLock::new(HashMap::new()));
        let assets_data = Arc::new(RwLock::new(assets_data));
        let pipeline_telemetry = Arc::new(Mutex::new(AssetPipelineTelemetryState::default()));
        let gfx_policy = BankPolicy::new();
        let sound_policy = BankPolicy::new();
        let music_policy = BankPolicy::new();
        let tilemap_policy = BankPolicy::new();
        let load_worker = AssetLoadWorker::new(
            Arc::clone(&handles),
            Arc::clone(&target_generations),
            Arc::clone(&assets_data),
            Arc::clone(&pipeline_telemetry),
            gfx_policy.clone(),
            sound_policy.clone(),
            music_policy.clone(),
            tilemap_policy.clone(),
        );

        let graphics_publication = match (
            gfx_installer.graphics_publication(),
            tilemap_installer.graphics_publication(),
        ) {
            (Some(glyph), Some(tilemap)) if glyph.domain() == tilemap.domain() => Some(glyph),
            _ => None,
        };
        let glyph_slot_index =
            GlyphAssetSlotIndex { publication: graphics_publication.clone().unwrap_or_default() };
        Self {
            managed: Mutex::new(ManagedSlots::default()),
            assets: Arc::new(RwLock::new(asset_map)),
            gfx_installer,
            sound_installer,
            tilemap_installer,
            gfx_slots: Arc::new(RwLock::new(std::array::from_fn(|_| None))),
            glyph_slot_index,
            graphics_publication,
            sound_slots: Arc::new(RwLock::new(std::array::from_fn(|_| None))),
            music_slots: Arc::new(RwLock::new(std::array::from_fn(|_| None))),
            tilemap_slots: Arc::new(RwLock::new(std::array::from_fn(|_| None))),
            gfx_policy,
            sound_policy,
            music_policy,
            tilemap_policy,
            handles,
            target_handles: Arc::new(RwLock::new(HashMap::new())),
            target_generations,
            next_handle_id: Mutex::new(1),
            assets_data,
            pipeline_telemetry,
            load_worker,
            pending_commits: Mutex::new(Vec::new()),
            preload_handles: Mutex::new(Vec::new()),
            preload_failed: std::sync::atomic::AtomicBool::new(false),
        }
    }

    pub fn initialize_for_cartridge(
        &self,
        assets: Vec<AssetEntry>,
        preload: Vec<PreloadEntry>,
        assets_data: AssetsPayloadSource,
    ) {
        self.shutdown();
        {
            let mut asset_map = self.assets.write().unwrap();
            asset_map.clear();
            for entry in assets.iter() {
                asset_map.insert(entry.asset_id, entry.clone());
            }
        }
        *self.assets_data.write().unwrap() = assets_data;

        if self.load_worker.shared.is_some() {
            for item in preload {
                match self.load(item.asset_id, item.slot) {
                    Ok(handle) => self.preload_handles.lock().unwrap().push(handle),
                    Err(_) => self.preload_failed.store(true, std::sync::atomic::Ordering::SeqCst),
                }
            }
            return;
        }
        let mut graphic_updates = Vec::new();
        // Standalone bridges retain their synchronous preload compatibility path.
        for item in preload {
            let entry_opt = {
                let assets = self.assets.read().unwrap();
                assets.get(&item.asset_id).cloned()
            };

            if let Some(entry) = entry_opt {
                let slot_index = item.slot;
                match entry.bank_type {
                    BankType::GLYPH => {
                        if let Ok(bank) =
                            Self::perform_load_glyph_bank(&entry, self.assets_data.clone())
                        {
                            let bank_arc = Arc::new(bank);
                            self.gfx_policy.put_resident(
                                entry.asset_id,
                                Arc::clone(&bank_arc),
                                entry.decoded_size as usize,
                            );
                            graphic_updates.push(GraphicsInstall::Glyph {
                                slot: slot_index,
                                asset: entry.asset_id,
                                bank: bank_arc,
                            });
                            let mut slots = self.gfx_slots.write().unwrap();
                            if slot_index < slots.len() {
                                slots[slot_index] = Some(entry.asset_id);
                                if self.graphics_publication.is_none() {
                                    self.glyph_slot_index.rebuild_from_slots(&slots);
                                }
                            }
                        }
                    }
                    BankType::SOUNDS => {
                        if let Ok(bank) =
                            Self::perform_load_sound_bank(&entry, self.assets_data.clone())
                        {
                            let bank_arc = Arc::new(bank);
                            self.sound_policy.put_resident(
                                entry.asset_id,
                                Arc::clone(&bank_arc),
                                entry.decoded_size as usize,
                            );
                            self.sound_installer.install_sound_bank(slot_index, bank_arc);
                            let mut slots = self.sound_slots.write().unwrap();
                            if slot_index < slots.len() {
                                slots[slot_index] = Some(entry.asset_id);
                            }
                        }
                    }
                    BankType::MUSIC => {
                        if let Ok(bank) =
                            Self::perform_load_music_bank(&entry, self.assets_data.clone())
                        {
                            let bank_arc = Arc::new(bank);
                            self.music_policy.put_resident(
                                entry.asset_id,
                                Arc::clone(&bank_arc),
                                entry.decoded_size as usize,
                            );
                            self.sound_installer.install_music_bank(slot_index, bank_arc);
                            let mut slots = self.music_slots.write().unwrap();
                            if slot_index < slots.len() {
                                slots[slot_index] = Some(entry.asset_id);
                            }
                        }
                    }
                    BankType::TILEMAP => {
                        if let Ok(bank) =
                            Self::perform_load_tilemap_bank(&entry, self.assets_data.clone())
                        {
                            let bank_arc = Arc::new(bank);
                            self.tilemap_policy.put_resident(
                                entry.asset_id,
                                Arc::clone(&bank_arc),
                                entry.decoded_size as usize,
                            );
                            graphic_updates.push(GraphicsInstall::Tilemap {
                                slot: slot_index,
                                bank: bank_arc,
                            });
                            let mut slots = self.tilemap_slots.write().unwrap();
                            if slot_index < slots.len() {
                                slots[slot_index] = Some(entry.asset_id);
                            }
                        }
                    }
                }
            }
        }
        self.publish_graphics(graphic_updates);
    }

    fn handle_for_slot(&self, slot: SlotRef) -> HandleId {
        if let Some(handle_id) = self.target_handles.read().unwrap().get(&slot).copied() {
            return handle_id;
        }

        let mut target_handles = self.target_handles.write().unwrap();
        if let Some(handle_id) = target_handles.get(&slot).copied() {
            return handle_id;
        }

        let mut next_id = self.next_handle_id.lock().unwrap();
        let handle_id = *next_id;
        *next_id += 1;
        target_handles.insert(slot, handle_id);
        handle_id
    }

    fn bump_target_generation(&self, slot: SlotRef) -> u64 {
        let mut generations = self.target_generations.write().unwrap();
        let generation = generations.entry(slot).or_insert(0);
        *generation += 1;
        *generation
    }

    fn current_target_generation(
        target_generations: &Arc<RwLock<TargetGenerationTable>>,
        slot: SlotRef,
    ) -> u64 {
        target_generations.read().unwrap().get(&slot).copied().unwrap_or(0)
    }

    fn is_current_target_generation(
        target_generations: &Arc<RwLock<TargetGenerationTable>>,
        slot: SlotRef,
        request_generation: u64,
    ) -> bool {
        Self::current_target_generation(target_generations, slot) == request_generation
    }

    fn clear_staging_for_handle(&self, handle_id: HandleId) {
        self.gfx_policy.take_staging(handle_id);
        self.sound_policy.take_staging(handle_id);
        self.music_policy.take_staging(handle_id);
        self.tilemap_policy.take_staging(handle_id);
    }

    fn target_for_handle(&self, handle_id: HandleId) -> Option<SlotRef> {
        self.target_handles
            .read()
            .unwrap()
            .iter()
            .find_map(|(slot, target_handle)| (*target_handle == handle_id).then_some(*slot))
    }

    fn slot_asset_id(&self, slot: SlotRef) -> Option<AssetId> {
        match slot.asset_type {
            BankType::GLYPH => self.gfx_slots.read().unwrap().get(slot.index).and_then(|s| *s),
            BankType::SOUNDS => self.sound_slots.read().unwrap().get(slot.index).and_then(|s| *s),
            BankType::MUSIC => self.music_slots.read().unwrap().get(slot.index).and_then(|s| *s),
            BankType::TILEMAP => {
                self.tilemap_slots.read().unwrap().get(slot.index).and_then(|s| *s)
            }
        }
    }

    fn idle_target_state(&self, slot: SlotRef) -> LoadStatus {
        if self.slot_asset_id(slot).is_some() { LoadStatus::COMMITTED } else { LoadStatus::EMPTY }
    }

    pub fn load(&self, asset_id: AssetId, slot_index: usize) -> Result<HandleId, AssetLoadError> {
        let managed = self.managed.lock().unwrap();
        let (entry, slot) = self.load_target(asset_id, slot_index)?;
        if managed.reservations.contains_key(&slot) {
            return Err(AssetLoadError::SlotReserved);
        }
        self.load_target_request(entry, slot)
    }

    pub fn acquire(
        &self,
        asset_id: AssetId,
        slot_index: usize,
    ) -> Result<AssetLeaseId, AssetLoadError> {
        let mut managed = self.managed.lock().unwrap();
        let (entry, slot) = self.load_target(asset_id, slot_index)?;
        let lease = managed.next_lease.checked_add(1).ok_or(AssetLoadError::BackendError)?;
        if let Some(reservation) = managed.reservations.get_mut(&slot) {
            if reservation.asset_id != asset_id {
                return Err(AssetLoadError::SlotReserved);
            }
            reservation.users += 1;
        } else {
            let handle = self.load_target_request(entry, slot)?;
            let generation = self.handles.read().unwrap()[&handle].request_generation;
            managed
                .reservations
                .insert(slot, Reservation { asset_id, handle, users: 1, generation });
        }
        managed.next_lease = lease;
        managed.leases.insert(lease, slot);
        Ok(lease)
    }

    pub fn lease_status(&self, lease: AssetLeaseId) -> AssetBacklogPosition {
        let managed = self.managed.lock().unwrap();
        let Some(slot) = managed.leases.get(&lease) else {
            return AssetBacklogPosition::unknown_handle();
        };
        let request = &managed.reservations[slot];
        let (mut state, progress) = {
            let handles = self.handles.read().unwrap();
            let Some(handle) = handles
                .get(&request.handle)
                .filter(|handle| handle.request_generation == request.generation)
            else {
                return AssetBacklogPosition::unknown_handle();
            };
            (handle.status, handle.progress)
        };
        let mut position = 0;
        if matches!(state, LoadStatus::PENDING | LoadStatus::LOADING) {
            if let Some(queued) =
                self.load_worker.pending_position(request.handle, Some(request.generation))
            {
                state = LoadStatus::QUEUED;
                position = queued as u32;
            } else if self.load_worker.active_job().is_some_and(|job| {
                job.handle_id == request.handle && job.request_generation == request.generation
            }) {
                state = LoadStatus::ACTIVE;
            }
        }
        AssetBacklogPosition { status: AssetOpStatus::Ok, state, position, progress }
    }

    pub fn lease_commit(&self, lease: AssetLeaseId) -> AssetOpStatus {
        let managed = self.managed.lock().unwrap();
        let Some(slot) = managed.leases.get(&lease) else {
            return AssetOpStatus::UnknownHandle;
        };
        let handle = managed.reservations[slot].handle;
        if self.status(handle) == LoadStatus::COMMITTED {
            return AssetOpStatus::Ok;
        }
        self.commit_request(handle)
    }

    pub fn release_lease(&self, lease: AssetLeaseId) -> AssetOpStatus {
        let mut managed = self.managed.lock().unwrap();
        let Some(&slot) = managed.leases.get(&lease) else {
            return AssetOpStatus::Ok;
        };
        let reservation = managed.reservations.get_mut(&slot).unwrap();
        if reservation.users > 1 {
            reservation.users -= 1;
        } else {
            let handle = reservation.handle;
            let status = match self.status(handle) {
                LoadStatus::COMMITTED
                    if matches!(slot.asset_type, BankType::SOUNDS | BankType::MUSIC) =>
                {
                    self.unload_audio_target(slot)
                }
                LoadStatus::COMMITTED | LoadStatus::ERROR | LoadStatus::CANCELED => {
                    AssetOpStatus::Ok
                }
                _ => self.cancel_request(handle),
            };
            if status != AssetOpStatus::Ok && self.status(handle) != LoadStatus::ERROR {
                return status;
            }
            managed.reservations.remove(&slot);
        }
        managed.leases.remove(&lease);
        AssetOpStatus::Ok
    }

    fn load_target(
        &self,
        asset_id: AssetId,
        slot_index: usize,
    ) -> Result<(AssetEntry, SlotRef), AssetLoadError> {
        if slot_index >= 16 {
            return Err(AssetLoadError::SlotIndexInvalid);
        }
        let entry = {
            let assets = self.assets.read().unwrap();
            assets.get(&asset_id).ok_or(AssetLoadError::AssetNotFound)?.clone()
        };
        let slot = match entry.bank_type {
            BankType::GLYPH => SlotRef::gfx(slot_index),
            BankType::SOUNDS => SlotRef::audio(slot_index),
            BankType::MUSIC => SlotRef::music(slot_index),
            BankType::TILEMAP => SlotRef::tilemap(slot_index),
        };

        Ok((entry, slot))
    }

    fn load_target_request(
        &self,
        entry: AssetEntry,
        slot: SlotRef,
    ) -> Result<HandleId, AssetLoadError> {
        let asset_id = entry.asset_id;
        let handle_id = self.handle_for_slot(slot);
        let request_generation = self.bump_target_generation(slot);
        self.clear_staging_for_handle(handle_id);

        // Check if already resident (Dedup)
        let already_resident = match entry.bank_type {
            BankType::GLYPH => {
                if let Some(bank) = self.gfx_policy.get_resident(asset_id) {
                    self.gfx_policy.stage(handle_id, bank, entry.decoded_size as usize);
                    true
                } else {
                    false
                }
            }
            BankType::SOUNDS => {
                if let Some(bank) = self.sound_policy.get_resident(asset_id) {
                    self.sound_policy.stage(handle_id, bank, entry.decoded_size as usize);
                    true
                } else {
                    false
                }
            }
            BankType::MUSIC => {
                if let Some(bank) = self.music_policy.get_resident(asset_id) {
                    self.music_policy.stage(handle_id, bank, entry.decoded_size as usize);
                    true
                } else {
                    false
                }
            }
            BankType::TILEMAP => {
                if let Some(bank) = self.tilemap_policy.get_resident(asset_id) {
                    self.tilemap_policy.stage(handle_id, bank, entry.decoded_size as usize);
                    true
                } else {
                    false
                }
            }
        };

        if already_resident {
            self.handles.write().unwrap().insert(
                handle_id,
                LoadHandleInfo {
                    _asset_id: asset_id,
                    slot,
                    status: LoadStatus::READY,
                    request_generation,
                    progress: ASSET_PROGRESS_DONE,
                },
            );
            self.pipeline_telemetry.lock().unwrap().record_submitted(0);
            self.pipeline_telemetry.lock().unwrap().record_completed(asset_id, entry.bank_type, 0);
            return Ok(handle_id);
        }

        // Not resident, start loading
        self.handles.write().unwrap().insert(
            handle_id,
            LoadHandleInfo {
                _asset_id: asset_id,
                slot,
                status: LoadStatus::PENDING,
                request_generation,
                progress: ASSET_PROGRESS_IDLE,
            },
        );

        let superseded = self.load_worker.submit_counting_superseded(AssetLoadJob {
            handle_id,
            asset_id,
            slot,
            request_generation,
            entry,
        });
        let backlog_depth = self.load_worker.pending_count();
        let mut telemetry = self.pipeline_telemetry.lock().unwrap();
        telemetry.record_submitted(backlog_depth);
        telemetry.record_superseded(superseded);

        Ok(handle_id)
    }

    fn process_load_job(job: AssetLoadJob, resources: &AssetLoadJobResources<'_>) {
        if !Self::is_current_target_generation(
            resources.target_generations,
            job.slot,
            job.request_generation,
        ) {
            resources.pipeline_telemetry.lock().unwrap().record_stale_discard();
            return;
        }

        {
            let mut handles_map = resources.handles.write().unwrap();
            let Some(handle) = handles_map.get_mut(&job.handle_id) else {
                return;
            };
            if handle.request_generation != job.request_generation
                || handle.status != LoadStatus::PENDING
            {
                return;
            }
            handle.status = LoadStatus::LOADING;
            handle.progress = ASSET_PROGRESS_LOADING;
        }
        let started_at = Instant::now();
        resources.pipeline_telemetry.lock().unwrap().record_started(0);

        let source = Arc::clone(resources.assets_data);
        let status = match job.entry.bank_type {
            BankType::GLYPH => Self::publish_decoded_bank(
                &job,
                resources,
                resources.gfx_policy,
                Self::perform_load_glyph_bank(&job.entry, source),
            ),
            BankType::SOUNDS => Self::publish_decoded_bank(
                &job,
                resources,
                resources.sound_policy,
                Self::perform_load_sound_bank(&job.entry, source),
            ),
            BankType::MUSIC => Self::publish_decoded_bank(
                &job,
                resources,
                resources.music_policy,
                Self::perform_load_music_bank(&job.entry, source),
            ),
            BankType::TILEMAP => Self::publish_decoded_bank(
                &job,
                resources,
                resources.tilemap_policy,
                Self::perform_load_tilemap_bank(&job.entry, source),
            ),
        };
        if let Some(status) = status {
            Self::record_load_job_finished(resources.pipeline_telemetry, &job, started_at, status);
        } else {
            resources.pipeline_telemetry.lock().unwrap().record_stale_discard();
        }
    }

    fn publish_decoded_bank<T>(
        job: &AssetLoadJob,
        resources: &AssetLoadJobResources<'_>,
        policy: &BankPolicy<T>,
        decoded: Result<T, String>,
    ) -> Option<LoadStatus> {
        // Staging is keyed by a stable slot handle. Keep generation validation
        // and publication under the same guard so a canceled worker cannot
        // overwrite a successor's cached decode in staging.
        let generations = resources.target_generations.read().unwrap();
        if generations.get(&job.slot).copied() != Some(job.request_generation) {
            return None;
        }
        let status = match decoded {
            Ok(bank) => {
                let bytes = job.entry.decoded_size as usize;
                let resident = policy.put_resident(job.asset_id, Arc::new(bank), bytes);
                policy.stage(job.handle_id, resident, bytes);
                LoadStatus::READY
            }
            Err(_) => LoadStatus::ERROR,
        };
        Self::complete_load_job(resources.handles, job, status);
        Some(status)
    }

    fn record_load_job_finished(
        pipeline_telemetry: &Arc<Mutex<AssetPipelineTelemetryState>>,
        job: &AssetLoadJob,
        started_at: Instant,
        status: LoadStatus,
    ) {
        let duration_micros = started_at.elapsed().as_micros() as u64;
        let mut telemetry = pipeline_telemetry.lock().unwrap();
        match status {
            LoadStatus::READY => {
                telemetry.record_completed(job.asset_id, job.entry.bank_type, duration_micros)
            }
            LoadStatus::ERROR => {
                telemetry.record_failed(job.asset_id, job.entry.bank_type, duration_micros)
            }
            _ => {}
        }
    }

    fn complete_load_job(
        handles: &Arc<RwLock<HandleTable>>,
        job: &AssetLoadJob,
        status: LoadStatus,
    ) {
        let mut handles_map = handles.write().unwrap();
        if let Some(handle) = handles_map.get_mut(&job.handle_id) {
            if handle.request_generation == job.request_generation
                && handle.status == LoadStatus::LOADING
            {
                handle.status = status;
                handle.progress = ASSET_PROGRESS_DONE;
            }
        }
    }

    fn perform_load_glyph_bank(
        entry: &AssetEntry,
        assets_data: Arc<RwLock<AssetsPayloadSource>>,
    ) -> Result<GlyphBank, String> {
        let op_mode = Self::op_mode_for(entry)?;
        let slice = {
            let assets_data = assets_data.read().unwrap();
            assets_data
                .open_slice(entry.offset, entry.size)
                .map_err(|_| "Asset offset/size out of bounds".to_string())?
        };

        match op_mode {
            AssetOpMode::StageInMemory => {
                let buffer =
                    slice.read_all().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_glyph_bank_from_buffer(entry, &buffer)
            }
            AssetOpMode::DirectFromSlice => {
                let mut reader =
                    slice.open_reader().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_glyph_bank_from_reader(entry, &mut reader)
            }
        }
    }

    fn decode_glyph_bank_from_buffer(
        entry: &AssetEntry,
        buffer: &[u8],
    ) -> Result<GlyphBank, String> {
        if !decode::legacy_glyph(entry) {
            return decode::glyph_v1(entry, buffer);
        }
        let (tile_size, width, height, packed_pixel_bytes, palette_count, palette_bytes) =
            Self::decode_glyph_bank_layout(entry)?;
        if buffer.len() < packed_pixel_bytes + palette_bytes {
            return Err("Buffer too small for GLYPHBANK".to_string());
        }

        let logical_pixels = width * height;
        let packed_pixels = &buffer[0..packed_pixel_bytes];
        let pixel_indices = Self::unpack_glyph_bank_pixels(packed_pixels, logical_pixels);
        let palette_data = &buffer[packed_pixel_bytes..packed_pixel_bytes + palette_bytes];

        let mut palettes = vec![[Color::BLACK; 24]; palette_count];
        decode::write_palettes(&mut palettes, 0, palette_data);

        Ok(GlyphBank::from_legacy_sheet(tile_size, width, height, &pixel_indices, palettes))
    }

    fn decode_glyph_bank_from_reader(
        entry: &AssetEntry,
        reader: &mut impl Read,
    ) -> Result<GlyphBank, String> {
        if !decode::legacy_glyph(entry) {
            let size = decode::glyph_v1_size(entry)?;
            let mut buffer = vec![0; size];
            reader.read_exact(&mut buffer).map_err(|_| "Buffer too small for GLYPHBANK")?;
            return decode::glyph_v1(entry, &buffer);
        }
        let (tile_size, width, height, packed_pixel_bytes, palette_count, palette_bytes) =
            Self::decode_glyph_bank_layout(entry)?;
        let logical_pixels = width * height;
        let mut packed_pixels = vec![0_u8; packed_pixel_bytes];
        reader
            .read_exact(&mut packed_pixels)
            .map_err(|_| "Buffer too small for GLYPHBANK".to_string())?;

        let pixel_indices = Self::unpack_glyph_bank_pixels(&packed_pixels, logical_pixels);

        let mut palette_data = vec![0_u8; palette_bytes];
        reader
            .read_exact(&mut palette_data)
            .map_err(|_| "Buffer too small for GLYPHBANK".to_string())?;

        let mut palettes = vec![[Color::BLACK; 24]; palette_count];
        decode::write_palettes(&mut palettes, 0, &palette_data);

        Ok(GlyphBank::from_legacy_sheet(tile_size, width, height, &pixel_indices, palettes))
    }

    fn perform_load_sound_bank(
        entry: &AssetEntry,
        assets_data: Arc<RwLock<AssetsPayloadSource>>,
    ) -> Result<SoundBank, String> {
        let op_mode = Self::op_mode_for(entry)?;
        let slice = {
            let assets_data = assets_data.read().unwrap();
            assets_data
                .open_slice(entry.offset, entry.size)
                .map_err(|_| "Asset offset/size out of bounds".to_string())?
        };

        match op_mode {
            AssetOpMode::DirectFromSlice => {
                let mut reader =
                    slice.open_reader().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_sound_bank_from_reader(entry, &mut reader)
            }
            AssetOpMode::StageInMemory => {
                let buffer =
                    slice.read_all().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_sound_bank_from_buffer(entry, &buffer)
            }
        }
    }

    fn perform_load_music_bank(
        entry: &AssetEntry,
        assets_data: Arc<RwLock<AssetsPayloadSource>>,
    ) -> Result<MusicBank, String> {
        let op_mode = Self::op_mode_for(entry)?;
        let slice = {
            let assets_data = assets_data.read().unwrap();
            assets_data
                .open_slice(entry.offset, entry.size)
                .map_err(|_| "Asset offset/size out of bounds".to_string())?
        };

        match op_mode {
            AssetOpMode::DirectFromSlice => {
                let mut reader =
                    slice.open_reader().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_music_bank_from_reader(entry, &mut reader)
            }
            AssetOpMode::StageInMemory => {
                let buffer =
                    slice.read_all().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_music_bank_from_buffer(entry, &buffer)
            }
        }
    }

    fn perform_load_tilemap_bank(
        entry: &AssetEntry,
        assets_data: Arc<RwLock<AssetsPayloadSource>>,
    ) -> Result<TilemapBank, String> {
        decode::tilemap_metadata(entry)?;
        let op_mode = Self::op_mode_for(entry)?;
        let slice = {
            let assets_data = assets_data.read().unwrap();
            assets_data
                .open_slice(entry.offset, entry.size)
                .map_err(|_| "Asset offset/size out of bounds".to_string())?
        };

        match op_mode {
            AssetOpMode::DirectFromSlice => {
                let mut reader =
                    slice.open_reader().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_tilemap_bank_from_reader(entry, &mut reader)
            }
            AssetOpMode::StageInMemory => {
                let buffer =
                    slice.read_all().map_err(|_| "Asset payload read failed".to_string())?;
                Self::decode_tilemap_bank_from_buffer(entry, &buffer)
            }
        }
    }

    fn decode_tilemap_bank_from_buffer(
        entry: &AssetEntry,
        buffer: &[u8],
    ) -> Result<TilemapBank, String> {
        decode::tilemap_metadata(entry)?;
        decode::payload_size(entry, buffer.len())?;
        decode::tilemap_header(buffer)?;
        let mut offset = TILEMAP_HEADER_BYTES_V1;
        let mut decoded = 0;
        let mut layers = decode::empty_layers();
        for layer in &mut layers {
            let end = offset
                .checked_add(TILEMAP_LAYER_HEADER_BYTES_V1)
                .ok_or("TILEMAP header offset overflow")?;
            let header =
                buffer.get(offset..end).ok_or("Buffer too small for TILEMAP layer header")?;
            *layer = decode::tilemap_layer(header, end, entry.size, &mut decoded)?;
            let tile_bytes =
                layer.tilemap.width * layer.tilemap.height * TILEMAP_TILE_RECORD_BYTES_V1;
            offset = end + tile_bytes; // checked by tilemap_layer before allocation
            decode::append_tiles(&mut layer.tilemap.tiles, &buffer[end..offset]);
        }
        decode::tilemap_finish(entry, offset, decoded)?;
        Ok(TilemapBank { layers })
    }

    fn decode_tilemap_bank_from_reader(
        entry: &AssetEntry,
        reader: &mut impl Read,
    ) -> Result<TilemapBank, String> {
        let mut raw = Vec::new();
        reader.read_to_end(&mut raw).map_err(|_| "Asset payload read failed".to_string())?;
        Self::decode_tilemap_bank_from_buffer(entry, &raw)
    }

    fn decode_sound_bank_from_buffer(
        entry: &AssetEntry,
        buffer: &[u8],
    ) -> Result<SoundBank, String> {
        decode::payload_size(entry, buffer.len())?;
        let bank = decode_audio_bank(buffer, false)?;
        if bank.decoded_size() as u64 != entry.decoded_size {
            return Err("audio decoded_size mismatch".into());
        }
        if let DecodedAudioBank::Sound(bank) = bank {
            Ok(bank)
        } else {
            Err("audio bank type mismatch".into())
        }
    }

    fn decode_music_bank_from_buffer(
        entry: &AssetEntry,
        buffer: &[u8],
    ) -> Result<MusicBank, String> {
        decode::payload_size(entry, buffer.len())?;
        let bank = decode_audio_bank(buffer, true)?;
        if bank.decoded_size() as u64 != entry.decoded_size {
            return Err("audio decoded_size mismatch".into());
        }
        if let DecodedAudioBank::Music(bank) = bank {
            Ok(bank)
        } else {
            Err("audio bank type mismatch".into())
        }
    }

    fn decode_sound_bank_from_reader(
        entry: &AssetEntry,
        reader: &mut impl Read,
    ) -> Result<SoundBank, String> {
        let mut raw = Vec::new();
        reader.read_to_end(&mut raw).map_err(|_| "Asset payload read failed".to_string())?;
        Self::decode_sound_bank_from_buffer(entry, &raw)
    }

    fn decode_music_bank_from_reader(
        entry: &AssetEntry,
        reader: &mut impl Read,
    ) -> Result<MusicBank, String> {
        let mut raw = Vec::new();
        reader.read_to_end(&mut raw).map_err(|_| "Asset payload read failed".to_string())?;
        Self::decode_music_bank_from_buffer(entry, &raw)
    }

    pub fn status(&self, handle: HandleId) -> LoadStatus {
        if let Some(status) = self.handles.read().unwrap().get(&handle).map(|h| h.status) {
            return status;
        }

        self.target_for_handle(handle)
            .map(|slot| self.idle_target_state(slot))
            .unwrap_or(LoadStatus::UnknownHandle)
    }

    pub fn backlog_info(&self) -> AssetBacklogInfo {
        let active = self.load_worker.active_job();
        let active_progress = active
            .as_ref()
            .and_then(|job| self.handles.read().unwrap().get(&job.handle_id).map(|h| h.progress))
            .unwrap_or(ASSET_PROGRESS_IDLE);
        AssetBacklogInfo {
            status: AssetOpStatus::Ok,
            pending_count: self.load_worker.pending_count() as u32,
            active_handle: active.as_ref().map(|job| job.handle_id).unwrap_or(0),
            active_asset_id: active.as_ref().map(|job| job.asset_id),
            active_bank_type: active.as_ref().map(|job| job.slot.asset_type),
            active_slot: active.as_ref().map(|job| job.slot.index),
            active_progress,
        }
    }

    pub fn backlog_position(&self, handle: HandleId) -> AssetBacklogPosition {
        let Some(slot) = self.target_for_handle(handle) else {
            return AssetBacklogPosition {
                status: AssetOpStatus::UnknownHandle,
                state: LoadStatus::UnknownHandle,
                position: 0,
                progress: 0,
            };
        };

        if let Some(position) = self.load_worker.pending_position(handle, None) {
            return AssetBacklogPosition {
                status: AssetOpStatus::Ok,
                state: LoadStatus::QUEUED,
                position: position as u32,
                progress: self
                    .handles
                    .read()
                    .unwrap()
                    .get(&handle)
                    .map(|h| h.progress)
                    .unwrap_or(ASSET_PROGRESS_IDLE),
            };
        }

        if self.load_worker.active_job().as_ref().is_some_and(|job| job.handle_id == handle) {
            return AssetBacklogPosition {
                status: AssetOpStatus::Ok,
                state: LoadStatus::ACTIVE,
                position: 0,
                progress: self
                    .handles
                    .read()
                    .unwrap()
                    .get(&handle)
                    .map(|h| h.progress)
                    .unwrap_or(ASSET_PROGRESS_LOADING),
            };
        }

        AssetBacklogPosition {
            status: AssetOpStatus::Ok,
            state: self
                .handles
                .read()
                .unwrap()
                .get(&handle)
                .map(|h| h.status)
                .unwrap_or_else(|| self.idle_target_state(slot)),
            position: 0,
            progress: self
                .handles
                .read()
                .unwrap()
                .get(&handle)
                .map(|h| h.progress)
                .unwrap_or(ASSET_PROGRESS_IDLE),
        }
    }

    pub fn backlog_move(&self, handle: HandleId, new_position: usize) -> AssetOpStatus {
        let managed = self.managed.lock().unwrap();
        let Some(slot) = self.target_for_handle(handle) else {
            return AssetOpStatus::UnknownHandle;
        };
        if managed.reservations.contains_key(&slot) {
            return AssetOpStatus::SlotReserved;
        }
        if self.load_worker.move_pending(handle, new_position) {
            AssetOpStatus::Ok
        } else {
            AssetOpStatus::InvalidState
        }
    }

    pub fn backlog_promote(&self, handle: HandleId) -> AssetOpStatus {
        self.backlog_move(handle, 1)
    }

    pub fn backlog_demote(&self, handle: HandleId) -> AssetOpStatus {
        if self.target_for_handle(handle).is_none() {
            return AssetOpStatus::UnknownHandle;
        }
        let new_position = self.load_worker.pending_count();
        if new_position == 0 {
            return AssetOpStatus::InvalidState;
        }
        self.backlog_move(handle, new_position)
    }

    pub fn target_status(&self, bank_type: BankType, slot: usize) -> AssetTargetStatus {
        if slot >= 16 {
            return AssetTargetStatus {
                status: AssetOpStatus::InvalidState,
                asset_id: None,
                handle: 0,
                state: LoadStatus::INVALID,
                position: 0,
                progress: 0,
            };
        }

        let slot_ref = match bank_type {
            BankType::GLYPH => SlotRef::gfx(slot),
            BankType::SOUNDS => SlotRef::audio(slot),
            BankType::MUSIC => SlotRef::music(slot),
            BankType::TILEMAP => SlotRef::tilemap(slot),
        };
        let handle = self.handle_for_slot(slot_ref);
        let position = self.backlog_position(handle);
        let asset_id = self
            .handles
            .read()
            .unwrap()
            .get(&handle)
            .map(|h| h._asset_id)
            .or_else(|| self.slot_asset_id(slot_ref));

        AssetTargetStatus {
            status: AssetOpStatus::Ok,
            asset_id,
            handle,
            state: position.state,
            position: position.position,
            progress: position.progress,
        }
    }

    pub fn pipeline_telemetry(&self) -> AssetPipelineTelemetry {
        let mut snapshot = self.pipeline_telemetry.lock().unwrap().snapshot.clone();
        snapshot.current_backlog_depth = self.load_worker.pending_count();
        snapshot.active_progress = self.backlog_info().active_progress;
        snapshot
    }

    pub fn commit(&self, handle: HandleId) -> AssetOpStatus {
        let managed = self.managed.lock().unwrap();
        if self
            .target_for_handle(handle)
            .is_some_and(|slot| managed.reservations.contains_key(&slot))
        {
            return AssetOpStatus::SlotReserved;
        }
        self.commit_request(handle)
    }

    fn commit_request(&self, handle: HandleId) -> AssetOpStatus {
        let mut handles_map = self.handles.write().unwrap();
        let Some(h) = handles_map.get_mut(&handle) else {
            return AssetOpStatus::UnknownHandle;
        };
        if h.status == LoadStatus::READY {
            let commit = (handle, h.request_generation);
            let mut pending = self.pending_commits.lock().unwrap();
            if !pending.contains(&commit) {
                pending.push(commit);
            }
            AssetOpStatus::Ok
        } else {
            AssetOpStatus::InvalidState
        }
    }

    pub fn cancel(&self, handle: HandleId) -> AssetOpStatus {
        let managed = self.managed.lock().unwrap();
        if self
            .target_for_handle(handle)
            .is_some_and(|slot| managed.reservations.contains_key(&slot))
        {
            return AssetOpStatus::SlotReserved;
        }
        self.cancel_request(handle)
    }

    fn cancel_request(&self, handle: HandleId) -> AssetOpStatus {
        let mut final_status = AssetOpStatus::UnknownHandle;
        let mut canceled_slot = None;
        {
            let mut handles_map = self.handles.write().unwrap();
            if let Some(h) = handles_map.get_mut(&handle) {
                final_status = match h.status {
                    LoadStatus::PENDING | LoadStatus::LOADING | LoadStatus::READY => {
                        AssetOpStatus::Ok
                    }
                    LoadStatus::CANCELED => AssetOpStatus::Ok,
                    _ => AssetOpStatus::InvalidState,
                };
                match h.status {
                    LoadStatus::PENDING | LoadStatus::LOADING | LoadStatus::READY => {
                        h.status = LoadStatus::CANCELED;
                        h.progress = ASSET_PROGRESS_DONE;
                        canceled_slot = Some(h.slot);
                    }
                    _ => {}
                }
            }
        }
        if let Some(slot) = canceled_slot {
            self.bump_target_generation(slot);
            self.pipeline_telemetry.lock().unwrap().record_canceled();
        }
        self.clear_staging_for_handle(handle);
        final_status
    }

    pub fn apply_commits(&self) {
        let _managed = self.managed.lock().unwrap();
        self.preload_handles.lock().unwrap().retain(|&handle| match self.status(handle) {
            LoadStatus::READY => {
                self.commit_request(handle);
                false
            }
            LoadStatus::QUEUED | LoadStatus::LOADING | LoadStatus::PENDING | LoadStatus::ACTIVE => {
                true
            }
            _ => {
                self.preload_failed.store(true, std::sync::atomic::Ordering::SeqCst);
                false
            }
        });
        let mut graphic_updates = Vec::new();
        let mut pending = self.pending_commits.lock().unwrap();
        let mut handles = self.handles.write().unwrap();

        for (handle_id, request_generation) in pending.drain(..) {
            if let Some(h) = handles.get_mut(&handle_id) {
                if h.status == LoadStatus::READY && h.request_generation == request_generation {
                    match h.slot.asset_type {
                        BankType::GLYPH => {
                            if let Some((bank, _)) = self.gfx_policy.take_staging(handle_id) {
                                graphic_updates.push(GraphicsInstall::Glyph {
                                    slot: h.slot.index,
                                    asset: h._asset_id,
                                    bank,
                                });
                                let mut slots = self.gfx_slots.write().unwrap();
                                if h.slot.index < slots.len() {
                                    slots[h.slot.index] = Some(h._asset_id);
                                    if self.graphics_publication.is_none() {
                                        self.glyph_slot_index.rebuild_from_slots(&slots);
                                    }
                                }
                                h.status = LoadStatus::COMMITTED;
                            }
                        }
                        BankType::SOUNDS => {
                            if let Some((bank, _)) = self.sound_policy.take_staging(handle_id) {
                                self.sound_installer.install_sound_bank(h.slot.index, bank);
                                let mut slots = self.sound_slots.write().unwrap();
                                if h.slot.index < slots.len() {
                                    slots[h.slot.index] = Some(h._asset_id);
                                }
                                h.status = LoadStatus::COMMITTED;
                            }
                        }
                        BankType::MUSIC => {
                            if let Some((bank, _)) = self.music_policy.take_staging(handle_id) {
                                self.sound_installer.install_music_bank(h.slot.index, bank);
                                let mut slots = self.music_slots.write().unwrap();
                                if h.slot.index < slots.len() {
                                    slots[h.slot.index] = Some(h._asset_id);
                                }
                                h.status = LoadStatus::COMMITTED;
                            }
                        }
                        BankType::TILEMAP => {
                            if let Some((bank, _)) = self.tilemap_policy.take_staging(handle_id) {
                                graphic_updates
                                    .push(GraphicsInstall::Tilemap { slot: h.slot.index, bank });
                                let mut slots = self.tilemap_slots.write().unwrap();
                                if h.slot.index < slots.len() {
                                    slots[h.slot.index] = Some(h._asset_id);
                                }
                                h.status = LoadStatus::COMMITTED;
                            }
                        }
                    }
                }
            }
        }
        self.publish_graphics(graphic_updates);
        self.reap_audio_cache();
    }

    fn publish_graphics(&self, updates: Vec<GraphicsInstall>) {
        if let Some(publication) = &self.graphics_publication {
            publication.publish(updates);
        } else {
            for update in updates {
                match update {
                    GraphicsInstall::Glyph { slot, bank, .. } => {
                        self.gfx_installer.install_glyph_bank(slot, bank)
                    }
                    GraphicsInstall::Tilemap { slot, bank } => {
                        self.tilemap_installer.install_tilemap_bank(slot, bank)
                    }
                }
            }
        }
    }

    fn reap_audio_cache(&self) {
        fn reap<T>(policy: &BankPolicy<T>, slots: &[Option<AssetId>; 16]) {
            let mut resident = policy.resident.write().unwrap();
            resident.retain(|id, entry| {
                let keep = slots.contains(&Some(*id)) || Arc::strong_count(&entry.value) > 1;
                if !keep {
                    policy.used_bytes.fetch_sub(entry.bytes, Ordering::Relaxed);
                }
                keep
            });
        }
        reap(&self.sound_policy, &self.sound_slots.read().unwrap());
        reap(&self.music_policy, &self.music_slots.read().unwrap());
    }

    pub fn unload_audio(&self, music: bool, slot: usize) -> AssetOpStatus {
        if slot >= 16 {
            return AssetOpStatus::InvalidState;
        }
        let target = if music { SlotRef::music(slot) } else { SlotRef::audio(slot) };
        let managed = self.managed.lock().unwrap();
        if managed.reservations.contains_key(&target) {
            return AssetOpStatus::SlotReserved;
        }
        self.unload_audio_target(target)
    }

    fn unload_audio_target(&self, target: SlotRef) -> AssetOpStatus {
        let music = target.asset_type == BankType::MUSIC;
        let slot = target.index;
        self.bump_target_generation(target);
        if let Some(handle) = self.target_handles.read().unwrap().get(&target).copied() {
            self.clear_staging_for_handle(handle);
            if let Some(h) = self.handles.write().unwrap().get_mut(&handle) {
                h.status = LoadStatus::CANCELED;
            }
        }
        let slots = if music { &self.music_slots } else { &self.sound_slots };
        let mut ids = slots.write().unwrap();
        let previous = ids[slot].take();
        self.sound_installer.unload_audio_bank(music, slot);
        if let Some(id) = previous.filter(|id| !ids.contains(&Some(*id))) {
            if music {
                if let Some(old) = self.music_policy.resident.write().unwrap().remove(&id) {
                    self.music_policy.used_bytes.fetch_sub(old.bytes, Ordering::Relaxed);
                }
            } else if let Some(old) = self.sound_policy.resident.write().unwrap().remove(&id) {
                self.sound_policy.used_bytes.fetch_sub(old.bytes, Ordering::Relaxed);
            }
        }
        AssetOpStatus::Ok
    }

    pub fn bank_telemetry(&self) -> Vec<BankTelemetry> {
        vec![
            self.bank_telemetry_for(BankType::GLYPH),
            self.bank_telemetry_for(BankType::SOUNDS),
            self.bank_telemetry_for(BankType::MUSIC),
            self.bank_telemetry_for(BankType::TILEMAP),
        ]
    }

    fn bank_telemetry_for(&self, kind: BankType) -> BankTelemetry {
        let used_slots = match kind {
            BankType::GLYPH => {
                self.gfx_slots.read().unwrap().iter().filter(|slot| slot.is_some()).count()
            }
            BankType::SOUNDS => {
                self.sound_slots.read().unwrap().iter().filter(|slot| slot.is_some()).count()
            }
            BankType::MUSIC => {
                self.music_slots.read().unwrap().iter().filter(|slot| slot.is_some()).count()
            }
            BankType::TILEMAP => {
                self.tilemap_slots.read().unwrap().iter().filter(|slot| slot.is_some()).count()
            }
        };

        BankTelemetry { bank_type: kind, used_slots, total_slots: 16 }
    }

    pub fn slot_info(&self, slot: SlotRef) -> SlotStats {
        match slot.asset_type {
            BankType::GLYPH => {
                let slots = self.gfx_slots.read().unwrap();
                let asset_id = slots.get(slot.index).and_then(|s| *s);

                let (bytes, asset_name) = if let Some(id) = &asset_id {
                    let bytes = self
                        .gfx_policy
                        .resident
                        .read()
                        .unwrap()
                        .get(id)
                        .map(|entry| entry.bytes)
                        .unwrap_or(0);
                    let name = self.assets.read().unwrap().get(id).map(|e| e.asset_name.clone());
                    (bytes, name)
                } else {
                    (0, None)
                };

                SlotStats { asset_id, asset_name, generation: 0, resident_bytes: bytes }
            }
            BankType::SOUNDS => {
                let slots = self.sound_slots.read().unwrap();
                let asset_id = slots.get(slot.index).and_then(|s| *s);

                let (bytes, asset_name) = if let Some(id) = &asset_id {
                    let bytes = self
                        .sound_policy
                        .resident
                        .read()
                        .unwrap()
                        .get(id)
                        .map(|entry| entry.bytes)
                        .unwrap_or(0);
                    let name = self.assets.read().unwrap().get(id).map(|e| e.asset_name.clone());
                    (bytes, name)
                } else {
                    (0, None)
                };

                SlotStats { asset_id, asset_name, generation: 0, resident_bytes: bytes }
            }
            BankType::MUSIC => {
                let slots = self.music_slots.read().unwrap();
                let asset_id = slots.get(slot.index).and_then(|s| *s);

                let (bytes, asset_name) = if let Some(id) = &asset_id {
                    let bytes = self
                        .music_policy
                        .resident
                        .read()
                        .unwrap()
                        .get(id)
                        .map(|entry| entry.bytes)
                        .unwrap_or(0);
                    let name = self.assets.read().unwrap().get(id).map(|e| e.asset_name.clone());
                    (bytes, name)
                } else {
                    (0, None)
                };

                SlotStats { asset_id, asset_name, generation: 0, resident_bytes: bytes }
            }
            BankType::TILEMAP => {
                let slots = self.tilemap_slots.read().unwrap();
                let asset_id = slots.get(slot.index).and_then(|s| *s);

                let (bytes, asset_name) = if let Some(id) = &asset_id {
                    let bytes = self
                        .tilemap_policy
                        .resident
                        .read()
                        .unwrap()
                        .get(id)
                        .map(|entry| entry.bytes)
                        .unwrap_or(0);
                    let name = self.assets.read().unwrap().get(id).map(|e| e.asset_name.clone());
                    (bytes, name)
                } else {
                    (0, None)
                };

                SlotStats { asset_id, asset_name, generation: 0, resident_bytes: bytes }
            }
        }
    }

    pub fn shutdown(&self) {
        let mut managed = self.managed.lock().unwrap();
        managed.leases.clear();
        managed.reservations.clear();
        // Exclude worker publication while invalidating and clearing the cartridge.
        let mut generations = self.target_generations.write().unwrap();
        for generation in generations.values_mut() {
            *generation += 1;
        }
        self.gfx_policy.clear();
        self.sound_policy.clear();
        self.music_policy.clear();
        self.tilemap_policy.clear();
        self.handles.write().unwrap().clear();
        self.target_handles.write().unwrap().clear();
        self.load_worker.clear_pending();
        self.pending_commits.lock().unwrap().clear();
        self.preload_handles.lock().unwrap().clear();
        self.preload_failed.store(false, std::sync::atomic::Ordering::SeqCst);
        self.gfx_slots.write().unwrap().fill(None);
        if let Some(publication) = &self.graphics_publication {
            publication.clear();
        }
        self.glyph_slot_index.clear();
        self.sound_slots.write().unwrap().fill(None);
        self.music_slots.write().unwrap().fill(None);
        self.tilemap_slots.write().unwrap().fill(None);
        self.gfx_installer.clear_glyph_banks();
        self.sound_installer.clear_sound_banks();
        self.sound_installer.clear_music_banks();
        self.tilemap_installer.clear_tilemap_banks();
    }

    pub fn glyph_asset_slot_index(&self) -> GlyphAssetSlotIndex {
        self.glyph_slot_index.clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory_banks::{
        GlyphBankPoolAccess, MemoryBanks, SoundBankPoolAccess, TilemapBankPoolAccess,
    };
    use prometeu_hal::asset::{
        AssetCodec, TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1, TILEMAP_LAYER_COUNT_V1,
        TILEMAP_PAYLOAD_MAGIC_V1, TILEMAP_PAYLOAD_VERSION_V1,
    };
    use prometeu_hal::glyph::Glyph;
    use prometeu_hal::tile::Tile;
    use prometeu_hal::tilemap::TileMap;
    use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};

    fn expected_glyph_payload_size(width: usize, height: usize, palette_count: usize) -> usize {
        (width * height).div_ceil(2) + (palette_count * GLYPH_BANK_PALETTE_BYTES_PER_PALETTE)
    }

    fn expected_glyph_decoded_size(width: usize, height: usize, palette_count: usize) -> usize {
        width * height + (palette_count * GLYPH_BANK_PALETTE_BYTES_PER_PALETTE)
    }

    fn test_glyph_asset_data() -> Vec<u8> {
        test_glyph_asset_data_with_palette_count(GLYPH_BANK_MAX_PALETTE_COUNT_V1)
    }

    fn test_glyph_asset_data_with_palette_count(palette_count: usize) -> Vec<u8> {
        let mut data = vec![0x11u8; 128];
        data.extend_from_slice(&vec![0u8; palette_count * GLYPH_BANK_PALETTE_BYTES_PER_PALETTE]);
        data
    }

    fn test_glyph_asset_entry(asset_name: &str, width: usize, height: usize) -> AssetEntry {
        test_glyph_asset_entry_with_palette_count(
            asset_name,
            width,
            height,
            GLYPH_BANK_MAX_PALETTE_COUNT_V1,
        )
    }

    fn test_glyph_asset_entry_with_palette_count(
        asset_name: &str,
        width: usize,
        height: usize,
        palette_count: usize,
    ) -> AssetEntry {
        AssetEntry {
            asset_id: 0,
            asset_name: asset_name.to_string(),
            bank_type: BankType::GLYPH,
            offset: 0,
            size: expected_glyph_payload_size(width, height, palette_count) as u64,
            decoded_size: expected_glyph_decoded_size(width, height, palette_count) as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({
                "tile_size": 16,
                "width": width,
                "height": height,
                "palette_count": palette_count,
                "palette_authored": palette_count
            }),
        }
    }

    pub(super) fn test_tilemap() -> TilemapBank {
        let make_layer = |glyph_asset_id: AssetId,
                          active: bool,
                          parallax_x: f32,
                          parallax_y: f32,
                          tile_size: TileSize| TilemapLayer {
            active,
            glyph_asset_id,
            tile_size,
            parallax_factor: ParallaxFactor { x: parallax_x, y: parallax_y },
            tilemap: TileMap {
                width: 2,
                height: 2,
                tiles: vec![
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 10, palette_id: 1 },
                        flip_x: false,
                        flip_y: false,
                    },
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 20, palette_id: 2 },
                        flip_x: true,
                        flip_y: false,
                    },
                    Tile {
                        active: true,
                        glyph: Glyph { glyph_id: 30, palette_id: 3 },
                        flip_x: false,
                        flip_y: true,
                    },
                    Tile {
                        active,
                        glyph: Glyph { glyph_id: 40, palette_id: 4 },
                        flip_x: true,
                        flip_y: true,
                    },
                ],
            },
        };

        TilemapBank {
            layers: [
                make_layer(100, true, 1.0, 1.0, TileSize::Size16),
                make_layer(101, true, 0.5, 0.75, TileSize::Size8),
                make_layer(102, true, 1.0, 0.5, TileSize::Size32),
                make_layer(103, false, 0.25, 0.25, TileSize::Size16),
            ],
        }
    }

    fn expected_tilemap_decoded_size(tilemap: &TilemapBank) -> usize {
        tilemap
            .layers
            .iter()
            .map(|layer| {
                TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1
                    + layer.tilemap.tiles.len() * size_of::<Tile>()
            })
            .sum()
    }

    pub(super) fn encode_tilemap_payload(tilemap: &TilemapBank) -> Vec<u8> {
        let mut data = Vec::new();
        data.extend_from_slice(&TILEMAP_PAYLOAD_MAGIC_V1);
        data.extend_from_slice(&TILEMAP_PAYLOAD_VERSION_V1.to_le_bytes());
        data.extend_from_slice(&(TILEMAP_LAYER_COUNT_V1 as u16).to_le_bytes());
        data.extend_from_slice(&0_u32.to_le_bytes());

        for layer in &tilemap.layers {
            let layer_flags = if layer.active { 0b0000_0001 } else { 0 };
            data.push(layer_flags);
            data.extend_from_slice(&layer.glyph_asset_id.to_le_bytes());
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

    pub(super) fn test_tilemap_asset_entry(
        asset_name: &str,
        data: &[u8],
        tilemap: &TilemapBank,
    ) -> AssetEntry {
        AssetEntry {
            asset_id: 2,
            asset_name: asset_name.to_string(),
            bank_type: BankType::TILEMAP,
            offset: 0,
            size: data.len() as u64,
            decoded_size: expected_tilemap_decoded_size(tilemap) as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({}),
        }
    }

    #[test]
    fn test_decode_glyph_bank_unpacks_packed_pixels_and_reads_palette_colors() {
        let entry = test_glyph_asset_entry_with_palette_count("glyphs", 16, 16, 1);
        let mut data = vec![0x10, 0x23];
        data.resize(128, 0);
        data.extend_from_slice(&[0u8; GLYPH_BANK_PALETTE_BYTES_PER_PALETTE]);
        data[128..132].copy_from_slice(&[0x12, 0x34, 0x56, 0x78]);

        let bank =
            AssetManager::decode_glyph_bank_from_buffer(&entry, &data).expect("glyph decode");

        assert_eq!(&bank.glyphs[0].pixels[..4], &[1, 0, 2, 3]);
        assert_eq!(bank.palette_count(), 1);
        assert_eq!(bank.palettes[0][0], Color::from_raw(0x12345678));
    }

    #[test]
    fn test_decode_glyph_bank_accepts_intermediate_palette_count() {
        let entry = test_glyph_asset_entry_with_palette_count("glyphs", 16, 16, 7);
        let data = test_glyph_asset_data_with_palette_count(7);

        let bank =
            AssetManager::decode_glyph_bank_from_buffer(&entry, &data).expect("glyph decode");

        assert_eq!(bank.palette_count(), 7);
    }

    #[test]
    fn test_decode_glyph_bank_accepts_max_palette_count() {
        let entry = test_glyph_asset_entry_with_palette_count(
            "glyphs",
            16,
            16,
            GLYPH_BANK_MAX_PALETTE_COUNT_V1,
        );
        let data = test_glyph_asset_data_with_palette_count(GLYPH_BANK_MAX_PALETTE_COUNT_V1);

        let bank =
            AssetManager::decode_glyph_bank_from_buffer(&entry, &data).expect("glyph decode");

        assert_eq!(bank.palette_count(), GLYPH_BANK_MAX_PALETTE_COUNT_V1);
    }

    #[test]
    fn test_decode_glyph_bank_reader_matches_buffer_for_variable_palette_count() {
        let entry = test_glyph_asset_entry_with_palette_count("glyphs", 16, 16, 3);
        let data = test_glyph_asset_data_with_palette_count(3);

        let from_buffer =
            AssetManager::decode_glyph_bank_from_buffer(&entry, &data).expect("buffer decode");
        let mut reader = std::io::Cursor::new(data);
        let from_reader = AssetManager::decode_glyph_bank_from_reader(&entry, &mut reader)
            .expect("reader decode");

        assert_eq!(from_buffer.palette_count(), from_reader.palette_count());
        assert_eq!(from_buffer.glyphs, from_reader.glyphs);
        assert_eq!(from_buffer.palettes, from_reader.palettes);
    }

    #[test]
    fn test_decode_glyph_bank_rejects_short_packed_buffer() {
        let entry = test_glyph_asset_entry("glyphs", 16, 16);
        let data =
            vec![0u8; expected_glyph_payload_size(16, 16, GLYPH_BANK_MAX_PALETTE_COUNT_V1) - 1];

        let err = match AssetManager::decode_glyph_bank_from_buffer(&entry, &data) {
            Ok(_) => panic!("glyph decode should reject short buffer"),
            Err(err) => err,
        };

        assert_eq!(err, "Buffer too small for GLYPHBANK");
    }

    #[test]
    fn test_decode_glyph_bank_rejects_palette_count_zero() {
        let mut entry = test_glyph_asset_entry("glyphs", 16, 16);
        entry.metadata["palette_count"] = serde_json::json!(0);

        let err =
            match AssetManager::decode_glyph_bank_from_buffer(&entry, &test_glyph_asset_data()) {
                Ok(_) => panic!("glyph decode should reject invalid palette_count"),
                Err(err) => err,
            };

        assert_eq!(err, "Invalid palette_count: 0");
    }

    #[test]
    fn test_decode_glyph_bank_rejects_palette_count_above_v1_max() {
        let mut entry = test_glyph_asset_entry("glyphs", 16, 16);
        entry.metadata["palette_count"] = serde_json::json!(65);

        let err =
            match AssetManager::decode_glyph_bank_from_buffer(&entry, &test_glyph_asset_data()) {
                Ok(_) => panic!("glyph decode should reject invalid palette_count"),
                Err(err) => err,
            };

        assert_eq!(err, "Invalid palette_count: 65");
    }

    #[test]
    fn test_decode_glyph_bank_rejects_mismatched_variable_decoded_size() {
        let mut entry = test_glyph_asset_entry_with_palette_count("glyphs", 16, 16, 3);
        entry.decoded_size += 1;

        let err = match AssetManager::decode_glyph_bank_from_buffer(
            &entry,
            &test_glyph_asset_data_with_palette_count(3),
        ) {
            Ok(_) => panic!("glyph decode should reject invalid decoded_size"),
            Err(err) => err,
        };

        assert_eq!(
            err,
            format!(
                "Invalid GLYPHBANK decoded_size: expected {}, got {}",
                expected_glyph_decoded_size(16, 16, 3),
                expected_glyph_decoded_size(16, 16, 3) + 1
            )
        );
    }

    #[test]
    fn test_decode_glyph_bank_rejects_mismatched_variable_serialized_size() {
        let mut entry = test_glyph_asset_entry_with_palette_count("glyphs", 16, 16, 3);
        entry.size += 1;

        let err = match AssetManager::decode_glyph_bank_from_buffer(
            &entry,
            &test_glyph_asset_data_with_palette_count(3),
        ) {
            Ok(_) => panic!("glyph decode should reject invalid serialized size"),
            Err(err) => err,
        };

        assert_eq!(
            err,
            format!(
                "Invalid GLYPHBANK serialized size: expected {}, got {}",
                expected_glyph_payload_size(16, 16, 3),
                expected_glyph_payload_size(16, 16, 3) + 1
            )
        );
    }

    #[test]
    fn test_op_mode_for_glyphs_none_stages_in_memory() {
        let entry = test_glyph_asset_entry("glyphs", 16, 16);

        assert_eq!(AssetManager::op_mode_for(&entry), Ok(AssetOpMode::StageInMemory));
    }

    #[test]
    fn test_op_mode_for_glyphs_none_uses_typed_codec() {
        let entry = test_glyph_asset_entry("glyphs", 16, 16);
        assert_eq!(AssetManager::op_mode_for(&entry), Ok(AssetOpMode::StageInMemory));
    }

    #[test]
    fn test_op_mode_for_sounds_none_reads_direct_from_slice() {
        let entry = AssetEntry {
            asset_id: 1,
            asset_name: "sound".to_string(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: 8,
            decoded_size: 8,
            codec: AssetCodec::None,
            metadata: serde_json::json!({
                "sample_rate": 44100,
                "channels": 1
            }),
        };

        assert_eq!(AssetManager::op_mode_for(&entry), Ok(AssetOpMode::DirectFromSlice));
    }

    #[test]
    fn test_op_mode_for_tilemap_none_reads_direct_from_slice() {
        let tilemap = test_tilemap();
        let data = encode_tilemap_payload(&tilemap);
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        assert_eq!(AssetManager::op_mode_for(&entry), Ok(AssetOpMode::DirectFromSlice));
    }

    #[test]
    fn test_decode_tilemap_bank_from_binary_payload() {
        let tilemap = test_tilemap();
        let data = encode_tilemap_payload(&tilemap);
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        let decoded =
            AssetManager::decode_tilemap_bank_from_buffer(&entry, &data).expect("tilemap");

        assert_eq!(decoded.layers[1].glyph_asset_id, 101);
        assert_eq!(decoded.layers[1].parallax_factor.x, 0.5);
        assert_eq!(decoded.layers[2].tile_size, TileSize::Size32);
        assert!(decoded.layers[0].tilemap.tiles[1].flip_x);
        assert!(decoded.layers[2].tilemap.tiles[2].flip_y);
        assert!(!decoded.layers[3].active);
    }

    #[test]
    fn test_decode_tilemap_bank_rejects_invalid_version() {
        let tilemap = test_tilemap();
        let mut data = encode_tilemap_payload(&tilemap);
        data[4..6].copy_from_slice(&2_u16.to_le_bytes());
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        let err = AssetManager::decode_tilemap_bank_from_buffer(&entry, &data).unwrap_err();

        assert_eq!(err, "Unsupported TILEMAP version: 2");
    }

    #[test]
    fn test_decode_tilemap_bank_rejects_invalid_tile_size() {
        let tilemap = test_tilemap();
        let mut data = encode_tilemap_payload(&tilemap);
        data[17] = 12;
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        let err = AssetManager::decode_tilemap_bank_from_buffer(&entry, &data).unwrap_err();

        assert_eq!(err, "Invalid TILEMAP tile size: 12");
    }

    #[test]
    fn test_decode_tilemap_bank_rejects_layer_count_mismatch() {
        let tilemap = test_tilemap();
        let mut data = encode_tilemap_payload(&tilemap);
        data[6..8].copy_from_slice(&3_u16.to_le_bytes());
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        let err = AssetManager::decode_tilemap_bank_from_buffer(&entry, &data).unwrap_err();

        assert_eq!(err, "Invalid TILEMAP layer count: 3");
    }

    #[test]
    fn test_decode_tilemap_bank_rejects_tile_count_mismatch() {
        let tilemap = test_tilemap();
        let mut data = encode_tilemap_payload(&tilemap);
        data[36..40].copy_from_slice(&5_u32.to_le_bytes());
        let entry = test_tilemap_asset_entry("tilemap", &data, &tilemap);

        let err = AssetManager::decode_tilemap_bank_from_buffer(&entry, &data).unwrap_err();

        assert_eq!(err, "Invalid TILEMAP tile count for layer: expected 4, got 5");
    }

    #[test]
    fn test_asset_loading_flow() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );
        let handle = am.load(0, 0).expect("Should start loading");

        let mut status = am.status(handle);
        let start = Instant::now();
        while status != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
            status = am.status(handle);
        }

        assert_eq!(status, LoadStatus::READY);

        {
            let staging = am.gfx_policy.staging.read().unwrap();
            assert!(staging.contains_key(&handle));
        }

        am.commit(handle);
        am.apply_commits();

        assert_eq!(am.status(handle), LoadStatus::COMMITTED);
        assert!(banks.glyph_bank_slot(0).is_some());
    }

    #[test]
    fn test_asset_dedup() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let handle1 = am.load(0, 0).unwrap();
        let start = Instant::now();
        while am.status(handle1) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        let handle2 = am.load(0, 1).unwrap();
        assert_eq!(am.status(handle2), LoadStatus::READY);

        let staging = am.gfx_policy.staging.read().unwrap();
        let bank1 = &staging.get(&handle1).unwrap().0;
        let bank2 = &staging.get(&handle2).unwrap().0;
        assert!(Arc::ptr_eq(bank1, bank2));
    }

    #[test]
    fn test_asset_load_uses_stable_handle_for_target_slot() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let first_handle = am.load(0, 0).unwrap();
        let second_handle = am.load(0, 0).unwrap();

        assert_eq!(first_handle, second_handle);

        let start = Instant::now();
        while am.status(second_handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }
        assert_eq!(am.status(second_handle), LoadStatus::READY);
    }

    #[test]
    fn test_asset_load_supersedes_previous_request_for_target_slot() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let first_payload = test_glyph_asset_data();
        let second_payload = test_glyph_asset_data();
        let second_offset = first_payload.len();
        let mut data = first_payload;
        data.extend_from_slice(&second_payload);

        let first_asset = test_glyph_asset_entry("first_glyphs", 16, 16);
        let mut second_asset = test_glyph_asset_entry("second_glyphs", 16, 16);
        second_asset.asset_id = 1;
        second_asset.offset = second_offset as u64;

        let am = AssetManager::new(
            vec![first_asset, second_asset],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let first_handle = am.load(0, 0).unwrap();
        let second_handle = am.load(1, 0).unwrap();

        assert_eq!(first_handle, second_handle);

        let start = Instant::now();
        while am.status(second_handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }
        assert_eq!(am.status(second_handle), LoadStatus::READY);

        assert_eq!(am.commit(second_handle), AssetOpStatus::Ok);
        am.apply_commits();

        let slot = am.slot_info(SlotRef::gfx(0));
        assert_eq!(slot.asset_id, Some(1));
    }

    #[test]
    fn background_publication_cannot_overwrite_a_resident_successor_in_any_bank_family() {
        for slot in [SlotRef::gfx(0), SlotRef::audio(0), SlotRef::music(0), SlotRef::tilemap(0)] {
            let banks = Arc::new(MemoryBanks::new());
            let manager = AssetManager::new(
                vec![],
                AssetsPayloadSource::empty(),
                banks.clone(),
                banks.clone(),
                banks,
            );
            let resources = AssetLoadJobResources {
                handles: &manager.handles,
                target_generations: &manager.target_generations,
                assets_data: &manager.assets_data,
                pipeline_telemetry: &manager.pipeline_telemetry,
                gfx_policy: &manager.gfx_policy,
                sound_policy: &manager.sound_policy,
                music_policy: &manager.music_policy,
                tilemap_policy: &manager.tilemap_policy,
            };
            let handle = manager.handle_for_slot(slot);
            let mut entry = test_glyph_asset_entry("old", 16, 16);
            entry.bank_type = slot.asset_type;
            entry.decoded_size = 1;
            let old = AssetLoadJob {
                handle_id: handle,
                asset_id: entry.asset_id,
                slot,
                request_generation: manager.bump_target_generation(slot),
                entry,
            };
            let policy = BankPolicy::<u8>::new();
            policy.put_resident(1, Arc::new(0xB), 1);

            thread::scope(|scope| {
                let staging = policy.staging.write().unwrap();
                let publish = scope.spawn(|| {
                    AssetManager::publish_decoded_bank(&old, &resources, &policy, Ok(0xA))
                });
                let deadline = Instant::now() + std::time::Duration::from_secs(2);
                // The worker has passed validation and is blocked on staging.
                while policy.get_resident(old.asset_id).is_none() {
                    if Instant::now() >= deadline {
                        drop(staging);
                        panic!("worker did not reach publication");
                    }
                    thread::yield_now();
                }
                let successor_blocked = manager.target_generations.try_write().is_err();
                drop(staging);
                assert!(successor_blocked, "publication released its generation guard");
                assert_eq!(publish.join().unwrap(), Some(LoadStatus::READY));
            });

            // Replacement invalidates the old generation, clears its staging
            // and then takes the resident fast path under the same slot handle.
            manager.bump_target_generation(slot);
            policy.take_staging(handle);
            policy.stage(handle, policy.get_resident(1).unwrap(), 1);
            assert_eq!(
                AssetManager::publish_decoded_bank(&old, &resources, &policy, Ok(0xA)),
                None
            );
            assert_eq!(*policy.take_staging(handle).unwrap().0, 0xB);
        }
    }

    #[test]
    fn test_asset_backlog_queue_reorders_pending_requests() {
        let queue = AssetLoadQueue::default();
        let entry = test_glyph_asset_entry("queued_glyphs", 16, 16);
        let job = |handle_id: HandleId, slot: usize| AssetLoadJob {
            handle_id,
            asset_id: handle_id as AssetId,
            slot: SlotRef::gfx(slot),
            request_generation: handle_id as u64,
            entry: entry.clone(),
        };

        queue.submit(job(1, 0));
        queue.submit(job(2, 1));
        queue.submit(job(3, 2));

        assert_eq!(queue.pending_position(3, None), Some(3));
        assert!(queue.move_pending(3, 1));
        assert_eq!(queue.pending_position(3, None), Some(1));
        assert_eq!(queue.pending_position(1, None), Some(2));
        assert!(queue.move_pending(3, queue.pending_count()));
        assert_eq!(queue.pending_position(3, None), Some(3));
    }

    #[test]
    fn test_asset_backlog_queue_keeps_only_latest_request_per_target() {
        let queue = AssetLoadQueue::default();
        let entry = test_glyph_asset_entry("queued_glyphs", 16, 16);
        let job = |handle_id: HandleId, request_generation: u64| AssetLoadJob {
            handle_id,
            asset_id: handle_id as AssetId,
            slot: SlotRef::gfx(0),
            request_generation,
            entry: entry.clone(),
        };

        assert_eq!(queue.submit(job(1, 1)), 0);
        assert_eq!(queue.submit(job(2, 2)), 1);

        assert_eq!(queue.pending_count(), 1);
        assert_eq!(queue.pending_position(1, None), None);
        assert_eq!(queue.pending_position(2, None), Some(1));
    }

    #[test]
    fn test_asset_target_status_exposes_empty_and_ready_slot_handle() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let empty = am.target_status(BankType::GLYPH, 0);
        assert_eq!(empty.status, AssetOpStatus::Ok);
        assert_eq!(empty.asset_id, None);
        assert_eq!(empty.state, LoadStatus::EMPTY);
        assert_ne!(empty.handle, 0);
        assert_eq!(am.status(empty.handle), LoadStatus::EMPTY);

        let handle = am.load(0, 0).unwrap();
        assert_eq!(handle, empty.handle);

        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        let ready = am.target_status(BankType::GLYPH, 0);
        assert_eq!(ready.status, AssetOpStatus::Ok);
        assert_eq!(ready.asset_id, Some(0));
        assert_eq!(ready.handle, handle);
        assert_eq!(ready.state, LoadStatus::READY);
    }

    #[test]
    fn test_asset_pipeline_progress_and_telemetry_snapshot_for_success() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let empty = am.target_status(BankType::GLYPH, 0);
        assert_eq!(empty.progress, ASSET_PROGRESS_IDLE);

        let handle = am.load(0, 0).unwrap();
        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        let position = am.backlog_position(handle);
        assert_eq!(position.state, LoadStatus::READY);
        assert_eq!(position.progress, ASSET_PROGRESS_DONE);

        let telemetry = am.pipeline_telemetry();
        assert_eq!(telemetry.submitted_requests, 1);
        assert_eq!(telemetry.started_jobs, 1);
        assert_eq!(telemetry.completed_jobs, 1);
        assert_eq!(telemetry.failed_jobs, 0);
        assert_eq!(telemetry.active_progress, ASSET_PROGRESS_IDLE);
        assert_eq!(telemetry.last_asset_id, Some(0));
    }

    #[test]
    fn test_asset_pipeline_progress_and_telemetry_snapshot_for_failure() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let asset_entry = test_glyph_asset_entry("broken_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(Vec::new()),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let handle = am.load(0, 0).unwrap();
        let start = Instant::now();
        while am.status(handle) != LoadStatus::ERROR && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        let position = am.backlog_position(handle);
        assert_eq!(position.state, LoadStatus::ERROR);
        assert_eq!(position.progress, ASSET_PROGRESS_DONE);

        let telemetry = am.pipeline_telemetry();
        assert_eq!(telemetry.submitted_requests, 1);
        assert_eq!(telemetry.started_jobs, 1);
        assert_eq!(telemetry.completed_jobs, 0);
        assert_eq!(telemetry.failed_jobs, 1);
        assert_eq!(telemetry.last_asset_id, Some(0));
    }

    #[test]
    fn test_asset_backlog_reorder_rejects_non_queued_request() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = test_glyph_asset_data();
        let asset_entry = test_glyph_asset_entry("test_glyphs", 16, 16);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let handle = am.load(0, 0).unwrap();
        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        assert_eq!(am.backlog_promote(handle), AssetOpStatus::InvalidState);
        assert_eq!(am.backlog_demote(handle), AssetOpStatus::InvalidState);
        assert_eq!(am.backlog_move(999, 1), AssetOpStatus::UnknownHandle);
    }

    #[test]
    fn test_sound_asset_loading() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        // 100 samples of 16-bit PCM (zeros)
        let data = crate::bank_format::test_pcm_bank(&[0u8; 200], 44100);

        let asset_entry = AssetEntry {
            asset_id: 1,
            asset_name: "test_sound".to_string(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: data.len() as u64,
            decoded_size: data.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({
                "sample_rate": 44100,
                "channels": 1
            }),
        };

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );
        let handle = am.load(1, 0).expect("Should start loading");

        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        assert_eq!(am.status(handle), LoadStatus::READY);

        am.commit(handle);
        am.apply_commits();

        assert_eq!(am.status(handle), LoadStatus::COMMITTED);
        assert!(banks.sound_bank_slot(0).is_some());
    }

    #[test]
    fn managed_audio_leases_share_work_and_protect_successive_slot_requests() {
        let banks = Arc::new(MemoryBanks::new());
        let data = crate::bank_format::test_pcm_bank(&[0u8; 200], 44100);
        let assets = [1, 2].map(|asset_id| AssetEntry {
            asset_id,
            asset_name: format!("sound-{asset_id}"),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: data.len() as u64,
            decoded_size: data.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({ "sample_rate": 44100, "channels": 1 }),
        });
        let manager = AssetManager::new(
            assets.to_vec(),
            AssetsPayloadSource::from_bytes(data),
            banks.clone(),
            banks.clone(),
            banks.clone(),
        );

        let legacy = manager.target_status(BankType::SOUNDS, 0).handle;
        let first = manager.acquire(1, 0).unwrap();
        let second = manager.acquire(1, 0).unwrap();
        assert_ne!(first, second);
        assert_eq!(manager.acquire(2, 0), Err(AssetLoadError::SlotReserved));
        assert_eq!(manager.load(2, 0), Err(AssetLoadError::SlotReserved));
        assert_eq!(manager.commit(legacy), AssetOpStatus::SlotReserved);
        assert_eq!(manager.cancel(legacy), AssetOpStatus::SlotReserved);
        assert_eq!(manager.unload_audio(false, 0), AssetOpStatus::SlotReserved);

        let deadline = Instant::now() + std::time::Duration::from_secs(2);
        while manager.lease_status(second).state != LoadStatus::READY {
            assert!(Instant::now() < deadline, "managed load never became ready");
            thread::sleep(std::time::Duration::from_millis(1));
        }
        assert_eq!(manager.lease_status(first).state, LoadStatus::READY);
        assert_eq!(manager.lease_commit(first), AssetOpStatus::Ok);
        assert_eq!(manager.lease_commit(second), AssetOpStatus::Ok);
        manager.apply_commits();
        assert_eq!(manager.lease_status(second).state, LoadStatus::COMMITTED);
        assert_eq!(manager.lease_commit(second), AssetOpStatus::Ok);
        assert_eq!(manager.release_lease(first), AssetOpStatus::Ok);
        assert_eq!(manager.release_lease(first), AssetOpStatus::Ok);
        assert!(banks.sound_bank_slot(0).is_some());
        assert_eq!(manager.release_lease(second), AssetOpStatus::Ok);
        assert!(banks.sound_bank_slot(0).is_none());

        let pending = manager.acquire(2, 0).unwrap();
        assert_eq!(manager.release_lease(pending), AssetOpStatus::Ok);
        let successor = manager.acquire(1, 0).unwrap();
        for old in [first, second, pending] {
            assert_ne!(old, successor);
            assert_eq!(manager.lease_status(old), AssetBacklogPosition::unknown_handle());
            assert_eq!(manager.lease_commit(old), AssetOpStatus::UnknownHandle);
            assert_eq!(manager.release_lease(old), AssetOpStatus::Ok);
        }
        assert_eq!(manager.lease_status(successor).status, AssetOpStatus::Ok);
        assert_eq!(manager.load(2, 0), Err(AssetLoadError::SlotReserved));
        manager.shutdown();
        assert_eq!(manager.lease_status(successor), AssetBacklogPosition::unknown_handle());
        let fresh = manager.acquire(1, 0).unwrap();
        assert_ne!(fresh, successor);
        assert_eq!(manager.release_lease(successor), AssetOpStatus::Ok);
        assert_eq!(manager.lease_status(fresh).status, AssetOpStatus::Ok);
    }

    #[test]
    fn test_preload_on_init() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let data = crate::bank_format::test_pcm_bank(&[0u8; 200], 44100);

        let asset_entry = AssetEntry {
            asset_id: 2,
            asset_name: "preload_sound".to_string(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: data.len() as u64,
            decoded_size: data.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({
                "sample_rate": 44100,
                "channels": 1
            }),
        };

        let preload = vec![PreloadEntry { asset_id: 2, slot: 5 }];

        let am = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        // Before init, slot 5 is empty
        assert!(banks.sound_bank_slot(5).is_none());

        am.initialize_for_cartridge(
            vec![asset_entry],
            preload,
            AssetsPayloadSource::from_bytes(data),
        );

        // After init, slot 5 should be occupied because of preload
        assert!(banks.sound_bank_slot(5).is_some());
        assert_eq!(am.slot_info(SlotRef::audio(5)).asset_id, Some(2));
    }

    #[test]
    fn test_tilemap_asset_loading() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let tilemap = test_tilemap();
        let data = encode_tilemap_payload(&tilemap);
        let asset_entry = test_tilemap_asset_entry("test_tilemap", &data, &tilemap);

        let am = AssetManager::new(
            vec![asset_entry],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );
        let handle = am.load(2, 0).expect("Should start loading tilemap");

        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        assert_eq!(am.status(handle), LoadStatus::READY);
        am.commit(handle);
        am.apply_commits();

        assert_eq!(am.status(handle), LoadStatus::COMMITTED);
        assert!(banks.tilemap_bank_slot(0).is_some());
    }

    #[test]
    fn independent_installers_publish_to_their_own_memory_banks() {
        let glyph_banks = Arc::new(MemoryBanks::new());
        let tilemap_banks = Arc::new(MemoryBanks::new());
        let tilemap = test_tilemap();
        let data = encode_tilemap_payload(&tilemap);
        let entry = test_tilemap_asset_entry("separate-tilemap", &data, &tilemap);
        let manager = AssetManager::new(
            vec![entry],
            AssetsPayloadSource::from_bytes(data),
            glyph_banks.clone(),
            glyph_banks.clone(),
            tilemap_banks.clone(),
        );
        let handle = manager.load(2, 0).unwrap();
        let deadline = Instant::now() + std::time::Duration::from_secs(5);
        while manager.status(handle) != LoadStatus::READY {
            assert_ne!(manager.status(handle), LoadStatus::ERROR);
            assert!(Instant::now() < deadline);
            thread::yield_now();
        }
        manager.commit(handle);
        manager.apply_commits();
        assert_eq!(manager.status(handle), LoadStatus::COMMITTED);
        assert!(tilemap_banks.tilemap_bank_slot(0).is_some());
        assert!(glyph_banks.tilemap_bank_slot(0).is_none());
    }

    #[test]
    fn test_tilemap_preload_on_init() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let tilemap = test_tilemap();
        let data = encode_tilemap_payload(&tilemap);
        let asset_entry = test_tilemap_asset_entry("preload_tilemap", &data, &tilemap);
        let preload = vec![PreloadEntry { asset_id: 2, slot: 4 }];

        let am = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        assert!(banks.tilemap_bank_slot(4).is_none());
        am.initialize_for_cartridge(
            vec![asset_entry],
            preload,
            AssetsPayloadSource::from_bytes(data),
        );

        assert!(banks.tilemap_bank_slot(4).is_some());
        assert_eq!(am.slot_info(SlotRef::tilemap(4)).asset_id, Some(2));
    }

    #[test]
    fn shutdown_clears_physical_memory_bank_slots() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let glyph_data = test_glyph_asset_data();
        let tilemap = test_tilemap();
        let tilemap_data = encode_tilemap_payload(&tilemap);
        let glyph_entry = test_glyph_asset_entry("preload_glyphs", 16, 16);
        let tilemap_entry = test_tilemap_asset_entry("preload_tilemap", &tilemap_data, &tilemap);

        let mut payload = Vec::new();
        payload.extend_from_slice(&glyph_data);
        payload.extend_from_slice(&tilemap_data);
        let mut shifted_tilemap_entry = tilemap_entry;
        shifted_tilemap_entry.offset = glyph_data.len() as u64;

        let am = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );
        am.initialize_for_cartridge(
            vec![glyph_entry, shifted_tilemap_entry],
            vec![PreloadEntry { asset_id: 0, slot: 0 }, PreloadEntry { asset_id: 2, slot: 0 }],
            AssetsPayloadSource::from_bytes(payload),
        );

        assert!(banks.glyph_bank_slot(0).is_some());
        assert!(banks.tilemap_bank_slot(0).is_some());
        assert_eq!(am.slot_info(SlotRef::gfx(0)).asset_id, Some(0));
        assert_eq!(am.slot_info(SlotRef::tilemap(0)).asset_id, Some(2));

        am.shutdown();

        assert!(banks.glyph_bank_slot(0).is_none());
        assert!(banks.tilemap_bank_slot(0).is_none());
        assert_eq!(am.slot_info(SlotRef::gfx(0)).asset_id, None);
        assert_eq!(am.slot_info(SlotRef::tilemap(0)).asset_id, None);
    }

    #[test]
    fn test_load_returns_asset_not_found() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;
        let am = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let result = am.load(999, 0);

        assert_eq!(result, Err(AssetLoadError::AssetNotFound));
    }

    #[test]
    fn test_load_returns_slot_index_invalid() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;
        let data = test_glyph_asset_data();
        let am = AssetManager::new(
            vec![test_glyph_asset_entry("test_glyphs", 16, 16)],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        let result = am.load(0, 16);

        assert_eq!(result, Err(AssetLoadError::SlotIndexInvalid));
    }

    #[test]
    fn test_status_returns_unknown_handle() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;
        let am = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        assert_eq!(am.status(999), LoadStatus::UnknownHandle);
    }

    #[test]
    fn test_commit_and_cancel_return_explicit_statuses() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;
        let data = test_glyph_asset_data();
        let am = AssetManager::new(
            vec![test_glyph_asset_entry("test_glyphs", 16, 16)],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        assert_eq!(am.commit(999), AssetOpStatus::UnknownHandle);
        assert_eq!(am.cancel(999), AssetOpStatus::UnknownHandle);

        let handle = am.load(0, 0).expect("load must allocate handle");
        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        assert_eq!(am.cancel(handle), AssetOpStatus::Ok);
        assert_eq!(am.status(handle), LoadStatus::CANCELED);
        assert_eq!(am.commit(handle), AssetOpStatus::InvalidState);
    }

    #[test]
    fn test_asset_telemetry_incremental() {
        let banks = Arc::new(MemoryBanks::new());
        let gfx_installer = Arc::clone(&banks) as Arc<dyn GlyphBankPoolInstaller>;
        let sound_installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        let tilemap_installer = Arc::clone(&banks) as Arc<dyn TilemapBankPoolInstaller>;

        let width = 16;
        let height = 16;
        let data = test_glyph_asset_data();

        let am = AssetManager::new(
            vec![test_glyph_asset_entry("test_glyphs", width, height)],
            AssetsPayloadSource::from_bytes(data),
            gfx_installer,
            sound_installer,
            tilemap_installer,
        );

        // Initially zero
        let info = am.bank_telemetry();
        assert_eq!(info[0].bank_type, BankType::GLYPH);
        assert_eq!(info[0].used_slots, 0);
        assert_eq!(info[0].total_slots, 16);

        // Loading
        let handle = am.load(0, 0).expect("load must allocate handle");

        // While LOADING or READY, it should be in inflight_bytes
        let start = Instant::now();
        while am.status(handle) != LoadStatus::READY && start.elapsed().as_secs() < 5 {
            thread::sleep(std::time::Duration::from_millis(10));
        }

        let info = am.bank_telemetry();
        assert_eq!(info[0].used_slots, 0);

        // Commit
        am.commit(handle);
        am.apply_commits();

        let info = am.bank_telemetry();
        assert_eq!(info[0].used_slots, 1);
        assert_eq!(info[1].bank_type, BankType::SOUNDS);
        assert_eq!(info[1].used_slots, 0);

        // Shutdown resets
        am.shutdown();
        let info = am.bank_telemetry();
        assert_eq!(info[0].used_slots, 0);
    }
}
