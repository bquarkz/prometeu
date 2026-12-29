//! Bounded decoding steps retain progress while the shared lane services saves.
use super::*;
use prometeu_hal::background_work::{BackgroundWork, WorkStep};
use prometeu_hal::cartridge::AssetsPayloadReader;

#[derive(Clone)]
pub(super) struct Resources {
    handles: Arc<RwLock<HandleTable>>,
    generations: Arc<RwLock<TargetGenerationTable>>,
    source: Arc<RwLock<AssetsPayloadSource>>,
    telemetry: Arc<Mutex<AssetPipelineTelemetryState>>,
    gfx: BankPolicy<GlyphBank>,
    sound: BankPolicy<SoundBank>,
    music: BankPolicy<MusicBank>,
    tilemap: BankPolicy<TilemapBank>,
}
impl Resources {
    pub(super) fn new(m: &AssetManager) -> Self {
        Self {
            handles: m.handles.clone(),
            generations: m.target_generations.clone(),
            source: m.assets_data.clone(),
            telemetry: m.pipeline_telemetry.clone(),
            gfx: m.gfx_policy.clone(),
            sound: m.sound_policy.clone(),
            music: m.music_policy.clone(),
            tilemap: m.tilemap_policy.clone(),
        }
    }
    fn current(&self, job: &AssetLoadJob) -> bool {
        AssetManager::is_current_target_generation(
            &self.generations,
            job.slot,
            job.request_generation,
        )
    }
}
pub(super) fn schedule(
    queue: Arc<AssetLoadQueue>,
    lane: Arc<dyn BackgroundWork>,
    resources: Resources,
) {
    {
        let mut state = queue.state.lock().unwrap();
        if state.scheduled || state.shutdown {
            return;
        }
        state.scheduled = true;
    }
    let owner = queue.clone();
    let failure_queue = queue.clone();
    let failures = resources.clone();
    let mut active: Option<(AssetLoadJob, Decoder, Instant)> = None;
    if lane
        .submit_asset(Box::new(move |canceled| {
            if canceled || owner.state.lock().unwrap().shutdown {
                let mut state = owner.state.lock().unwrap();
                state.scheduled = false;
                state.active = None;
                return WorkStep::Failed;
            }
            if active.is_none() {
                let job = {
                    let mut state = owner.state.lock().unwrap();
                    match state.pending.pop_front() {
                        Some(job) => {
                            state.active = Some(job.clone());
                            job
                        }
                        None => {
                            state.scheduled = false;
                            return WorkStep::Complete;
                        }
                    }
                };
                if !resources.current(&job) {
                    resources.telemetry.lock().unwrap().record_stale_discard();
                    owner.complete_active(job.handle_id, job.request_generation);
                    return WorkStep::Yield;
                }
                if let Some(handle) = resources.handles.write().unwrap().get_mut(&job.handle_id) {
                    handle.status = LoadStatus::LOADING;
                    handle.progress = ASSET_PROGRESS_LOADING;
                }
                let start = Instant::now();
                resources.telemetry.lock().unwrap().record_started(0);
                match Decoder::new(&job.entry, &resources.source) {
                    Ok(decoder) => active = Some((job, decoder, start)),
                    Err(_) => {
                        AssetManager::complete_load_job(
                            &resources.handles,
                            &job,
                            LoadStatus::ERROR,
                        );
                        AssetManager::record_load_job_finished(
                            &resources.telemetry,
                            &job,
                            start,
                            LoadStatus::ERROR,
                        );
                        owner.complete_active(job.handle_id, job.request_generation);
                        return WorkStep::Yield;
                    }
                }
                return WorkStep::Yield;
            }
            let (job, decoder, start) = active.as_mut().unwrap();
            if !resources.current(job) {
                resources.telemetry.lock().unwrap().record_stale_discard();
                owner.complete_active(job.handle_id, job.request_generation);
                active = None;
                return WorkStep::Yield;
            }
            match decoder.step() {
                Ok(None) => WorkStep::Yield,
                outcome => {
                    let generations = resources.generations.read().unwrap();
                    let status = if let Ok(Some(bank)) = outcome {
                        if generations.get(&job.slot).copied().unwrap_or(0)
                            == job.request_generation
                        {
                            match bank {
                                Decoded::Glyph(bank) => {
                                    let resident = resources.gfx.put_resident(
                                        job.asset_id,
                                        Arc::new(bank),
                                        job.entry.decoded_size as usize,
                                    );
                                    resources.gfx.stage(
                                        job.handle_id,
                                        resident,
                                        job.entry.decoded_size as usize,
                                    );
                                }
                                Decoded::Sound(bank) => {
                                    let resident = resources.sound.put_resident(
                                        job.asset_id,
                                        Arc::new(bank),
                                        job.entry.decoded_size as usize,
                                    );
                                    resources.sound.stage(
                                        job.handle_id,
                                        resident,
                                        job.entry.decoded_size as usize,
                                    );
                                }
                                Decoded::Music(bank) => {
                                    let resident = resources.music.put_resident(
                                        job.asset_id,
                                        Arc::new(bank),
                                        job.entry.decoded_size as usize,
                                    );
                                    resources.music.stage(
                                        job.handle_id,
                                        resident,
                                        job.entry.decoded_size as usize,
                                    );
                                }
                                Decoded::TilemapBank(bank) => {
                                    let resident = resources.tilemap.put_resident(
                                        job.asset_id,
                                        Arc::new(bank),
                                        job.entry.decoded_size as usize,
                                    );
                                    resources.tilemap.stage(
                                        job.handle_id,
                                        resident,
                                        job.entry.decoded_size as usize,
                                    );
                                }
                            }
                            LoadStatus::READY
                        } else {
                            LoadStatus::ERROR
                        }
                    } else {
                        LoadStatus::ERROR
                    };
                    drop(generations);
                    AssetManager::complete_load_job(&resources.handles, job, status);
                    AssetManager::record_load_job_finished(
                        &resources.telemetry,
                        job,
                        *start,
                        status,
                    );
                    owner.complete_active(job.handle_id, job.request_generation);
                    active = None;
                    WorkStep::Yield
                }
            }
        }))
        .is_err()
    {
        let mut state = failure_queue.state.lock().unwrap();
        state.scheduled = false;
        for job in state.pending.drain(..) {
            AssetManager::complete_load_job(&failures.handles, &job, LoadStatus::ERROR);
        }
    }
}
enum Decoded {
    Glyph(GlyphBank),
    Sound(SoundBank),
    Music(MusicBank),
    TilemapBank(TilemapBank),
}
enum State {
    GlyphV1 {
        raw: Vec<u8>,
        size: usize,
    },
    GlyphLegacy {
        raw: Vec<u8>,
        size: usize,
    },
    Sound {
        raw: Vec<u8>,
        remaining: usize,
        music: bool,
    },
    Audio(Box<crate::bank_format::AudioBankMaterializer<'static>>),
    TilemapBank {
        layers: Box<[TilemapLayer; 1]>,
        layer: usize,
        tiles_left: usize,
        header: bool,
        decoded: usize,
    },
    Done,
}
struct Decoder {
    reader: AssetsPayloadReader,
    entry: AssetEntry,
    state: State,
    position: usize,
}
impl Decoder {
    fn new(entry: &AssetEntry, source: &Arc<RwLock<AssetsPayloadSource>>) -> Result<Self, String> {
        let reader = source
            .read()
            .unwrap()
            .open_slice(entry.offset, entry.size)
            .map_err(|e| e.to_string())?
            .open_reader()
            .map_err(|e| e.to_string())?;
        let state = match entry.bank_type {
            BankType::GLYPH => {
                if !decode::legacy_glyph(entry) {
                    let size = decode::glyph_v1_size(entry)?;
                    State::GlyphV1 { raw: Vec::with_capacity(size), size }
                } else {
                    AssetManager::decode_glyph_bank_layout(entry)?;
                    let size = usize::try_from(entry.size).map_err(|_| "glyph size overflow")?;
                    State::GlyphLegacy { raw: Vec::with_capacity(size), size }
                }
            }
            BankType::SOUNDS | BankType::MUSIC => {
                let mut raw = Vec::new();
                raw.try_reserve_exact(
                    usize::try_from(entry.size).map_err(|_| "audio size overflow")?,
                )
                .map_err(|_| "audio allocation failed")?;
                State::Sound {
                    raw,
                    remaining: entry.size as usize,
                    music: entry.bank_type == BankType::MUSIC,
                }
            }
            BankType::TILEMAP => {
                decode::tilemap_metadata(entry)?;
                State::TilemapBank {
                    layers: Box::new(decode::empty_layers()),
                    layer: 0,
                    tiles_left: 0,
                    header: false,
                    decoded: 0,
                }
            }
        };
        Ok(Self { reader, entry: entry.clone(), state, position: 0 })
    }
    fn step(&mut self) -> Result<Option<Decoded>, String> {
        let mut bytes = [0; 4096];
        match &mut self.state {
            State::GlyphV1 { raw, size } => {
                if raw.len() < *size {
                    let n = (*size - raw.len()).min(bytes.len());
                    self.reader.read_exact(&mut bytes[..n]).map_err(|e| e.to_string())?;
                    raw.extend_from_slice(&bytes[..n]);
                    return Ok(None);
                }
                let bank = decode::glyph_v1(&self.entry, raw)?;
                self.state = State::Done;
                Ok(Some(Decoded::Glyph(bank)))
            }
            State::GlyphLegacy { raw, size } => {
                if raw.len() < *size {
                    let n = (*size - raw.len()).min(bytes.len());
                    self.reader.read_exact(&mut bytes[..n]).map_err(|e| e.to_string())?;
                    raw.extend_from_slice(&bytes[..n]);
                    return Ok(None);
                }
                let bank = AssetManager::decode_glyph_bank_from_buffer(&self.entry, raw)?;
                self.state = State::Done;
                Ok(Some(Decoded::Glyph(bank)))
            }
            State::Sound { raw, remaining, music } => {
                if *remaining > 0 {
                    let n = (*remaining).min(4096);
                    let mut buffer = [0; 4096];
                    self.reader.read_exact(&mut buffer[..n]).map_err(|e| e.to_string())?;
                    raw.extend_from_slice(&buffer[..n]);
                    *remaining -= n;
                    return Ok(None);
                }
                let decoder = crate::bank_format::AudioBankMaterializer::new(
                    std::borrow::Cow::Owned(std::mem::take(raw)),
                    *music,
                )?;
                self.state = State::Audio(Box::new(decoder));
                Ok(None)
            }
            State::Audio(decoder) => {
                let Some(bank) = decoder.step()? else {
                    return Ok(None);
                };
                if bank.decoded_size() as u64 != self.entry.decoded_size {
                    return Err("audio decoded_size mismatch".into());
                }
                self.state = State::Done;
                Ok(Some(match bank {
                    DecodedAudioBank::Sound(b) => Decoded::Sound(b),
                    DecodedAudioBank::Music(b) => Decoded::Music(b),
                }))
            }
            State::TilemapBank { layers, layer, tiles_left, header, decoded } => {
                if !*header {
                    self.reader
                        .read_exact(&mut bytes[..TILEMAP_HEADER_BYTES_V1])
                        .map_err(|e| e.to_string())?;
                    decode::tilemap_header(&bytes[..TILEMAP_HEADER_BYTES_V1])?;
                    self.position += TILEMAP_HEADER_BYTES_V1;
                    *header = true;
                    return Ok(None);
                }
                if *tiles_left > 0 {
                    let n = (*tiles_left).min(bytes.len() / TILEMAP_TILE_RECORD_BYTES_V1);
                    let count = n * TILEMAP_TILE_RECORD_BYTES_V1;
                    self.reader.read_exact(&mut bytes[..count]).map_err(|e| e.to_string())?;
                    decode::append_tiles(&mut layers[*layer - 1].tilemap.tiles, &bytes[..count])?;
                    *tiles_left -= n;
                    self.position += count;
                    return Ok(None);
                }
                if *layer < TILEMAP_LAYER_COUNT_V1 {
                    self.reader
                        .read_exact(&mut bytes[..TILEMAP_LAYER_HEADER_BYTES_V1])
                        .map_err(|e| e.to_string())?;
                    self.position += TILEMAP_LAYER_HEADER_BYTES_V1;
                    layers[*layer] = decode::tilemap_layer(
                        &bytes[..TILEMAP_LAYER_HEADER_BYTES_V1],
                        self.position,
                        self.entry.size,
                        decoded,
                    )?;
                    let count = layers[*layer].tilemap.width * layers[*layer].tilemap.height;
                    *layer += 1;
                    *tiles_left = count;
                    return Ok(None);
                }
                decode::tilemap_finish(&self.entry, self.position, *decoded)?;
                let State::TilemapBank { layers, .. } =
                    std::mem::replace(&mut self.state, State::Done)
                else {
                    unreachable!()
                };
                Ok(Some(Decoded::TilemapBank(TilemapBank { layers: *layers })))
            }
            State::Done => Err("Decoder already complete".into()),
        }
    }
}

// Test-only access to the production state machine; no alternate decode rules.
#[cfg(test)]
pub(super) fn conformance_result(
    entry: &AssetEntry,
    source: &Arc<RwLock<AssetsPayloadSource>>,
) -> Result<serde_json::Value, String> {
    use std::io::Seek;
    let mut decoder = Decoder::new(entry, source)?;
    for _ in 0..100 {
        let before = decoder.reader.stream_position().unwrap();
        let result = decoder.step();
        let after = decoder.reader.stream_position().unwrap();
        assert!(after >= before && after - before <= 4096, "unbounded or rewound decode step");
        if let Some(bank) = result? {
            return Ok(match bank {
                Decoded::Glyph(bank) => super::decode::tests::glyph_snapshot(&bank),
                Decoded::Sound(bank) => super::decode::tests::sound_snapshot(&bank),
                Decoded::TilemapBank(bank) => super::decode::tests::tilemap_snapshot(&bank),
                Decoded::Music(bank) => super::decode::tests::music_snapshot(&bank),
            });
        }
    }
    panic!("conformance fixture exceeded its step budget")
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::background_work::{AssetWork, WorkUnavailable};
    #[derive(Default)]
    struct ManualLane(Mutex<VecDeque<AssetWork>>);
    impl BackgroundWork for ManualLane {
        fn submit_asset(&self, work: AssetWork) -> Result<(), WorkUnavailable> {
            self.0.lock().unwrap().push_back(work);
            Ok(())
        }
    }
    impl ManualLane {
        fn step(&self) -> bool {
            let Some(mut work) = self.0.lock().unwrap().pop_front() else { return false };
            if work(false) == WorkStep::Yield {
                self.0.lock().unwrap().push_back(work);
            }
            true
        }
    }
    #[test]
    fn shared_decoder_yields_and_matches_existing_glyph_format() {
        let mut data = vec![0x12; 32];
        data.extend([255; 64]);
        let entry = AssetEntry {
            asset_id: 7,
            asset_name: "glyph".into(),
            bank_type: BankType::GLYPH,
            codec: AssetCodec::None,
            offset: 0,
            size: data.len() as u64,
            decoded_size: 128,
            metadata: serde_json::json!({"tile_size":8,"width":8,"height":8,"palette_count":1,"palette_authored":1}),
        };
        let expected = AssetManager::decode_glyph_bank_from_buffer(&entry, &data).unwrap();
        let banks = Arc::new(crate::memory_banks::MemoryBanks::new());
        let mut manager = AssetManager::new(
            vec![entry],
            AssetsPayloadSource::from_bytes(data),
            banks.clone(),
            banks.clone(),
            banks,
        );
        let lane = Arc::new(ManualLane::default());
        assert!(manager.bind_background_work(lane.clone()));
        let handle = manager.load(7, 0).unwrap();
        let mut steps = 0;
        while lane.step() {
            steps += 1;
            assert!(steps < 20);
        }
        assert!(steps >= 4);
        assert_eq!(manager.status(handle), LoadStatus::READY);
        let staging = manager.gfx_policy.staging.read().unwrap();
        let (actual, _) = staging.get(&handle).unwrap();
        assert_eq!(actual.glyphs, expected.glyphs);
        assert_eq!(actual.palettes, expected.palettes);
    }
    fn decode_in_steps(entry: &AssetEntry, bytes: Vec<u8>) -> Decoded {
        let source = Arc::new(RwLock::new(AssetsPayloadSource::from_bytes(bytes)));
        let mut decoder = Decoder::new(entry, &source).unwrap();
        for _ in 0..100 {
            if let Some(result) = decoder.step().unwrap() {
                return result;
            }
        }
        panic!("decoder did not finish")
    }
    #[test]
    fn resumable_audio_bank_and_tilemap_use_canonical_formats() {
        let pcm: Vec<i16> = (0..5000).map(|n| n as i16 - 2500).collect();
        let bytes = crate::bank_format::test_pcm_bank(
            &pcm.iter().flat_map(|n| n.to_le_bytes()).collect::<Vec<_>>(),
            44100,
        );
        let entry = AssetEntry {
            asset_id: 1,
            asset_name: "pcm".into(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: bytes.len() as u64,
            decoded_size: bytes.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({"sample_rate":44100,"channels":1}),
        };
        let Decoded::Sound(bank) = decode_in_steps(&entry, bytes) else { panic!() };
        assert_eq!(bank.samples[0].data, pcm);
        let tilemap = crate::asset::tests::test_tilemap();
        let bytes = crate::asset::tests::encode_tilemap_payload(&tilemap);
        let entry = crate::asset::tests::test_tilemap_asset_entry("tilemap", &bytes, &tilemap);
        let Decoded::TilemapBank(actual) = decode_in_steps(&entry, bytes) else { panic!() };
        for (a, b) in actual.layers.iter().zip(tilemap.layers.iter()).take(TILEMAP_LAYER_COUNT_V1) {
            assert_eq!(a.active, b.active);
            assert_eq!(a.glyph_asset_id, b.glyph_asset_id);
            assert_eq!(a.tile_size, b.tile_size);
            assert_eq!(a.parallax_factor.x, b.parallax_factor.x);
            assert_eq!(a.tilemap.width, b.tilemap.width);
            assert_eq!(a.tilemap.height, b.tilemap.height);
            assert_eq!(a.tilemap.tiles.len(), b.tilemap.tiles.len());
            for (x, y) in a.tilemap.tiles.iter().zip(&b.tilemap.tiles) {
                assert_eq!(
                    (x.active, x.glyph.glyph_id, x.glyph.palette_id, x.flip_x, x.flip_y),
                    (y.active, y.glyph.glyph_id, y.glyph.palette_id, y.flip_x, y.flip_y)
                );
            }
        }
    }
    #[test]
    fn shared_preload_waits_for_worker_and_frame_publication() {
        let bytes = crate::bank_format::test_pcm_bank(&[0; 8192], 44100);
        let entry = AssetEntry {
            asset_id: 1,
            asset_name: "pcm".into(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: bytes.len() as u64,
            decoded_size: bytes.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({"sample_rate":44100,"channels":1}),
        };
        let banks = Arc::new(crate::memory_banks::MemoryBanks::new());
        let mut manager = AssetManager::new(
            vec![],
            AssetsPayloadSource::empty(),
            banks.clone(),
            banks.clone(),
            banks,
        );
        let lane = Arc::new(ManualLane::default());
        assert!(manager.bind_background_work(lane.clone()));
        manager.initialize_for_cartridge(
            vec![entry],
            vec![PreloadEntry { asset_id: 1, slot: 0 }],
            AssetsPayloadSource::from_bytes(bytes),
        );
        assert_eq!(manager.preloads_ready(), Ok(false));
        while lane.step() {}
        assert_eq!(manager.preloads_ready(), Ok(false));
        manager.apply_commits();
        assert_eq!(manager.preloads_ready(), Ok(true));
        assert_eq!(manager.slot_info(SlotRef::audio(0)).asset_id, Some(1));
    }
    #[test]
    fn invalid_v1_does_not_replace_resident_glyph_bank() {
        use crate::memory_banks::GlyphBankPoolAccess;
        let mut valid = vec![];
        valid.extend(0_u16.to_le_bytes());
        valid.extend(8_u16.to_le_bytes());
        valid.extend(8_u16.to_le_bytes());
        valid.extend(0_u16.to_le_bytes());
        valid.extend(0_u32.to_le_bytes());
        valid.extend([0; 64]);
        valid.extend([255; 96]);
        let entry = AssetEntry {
            asset_id: 1,
            asset_name: "valid".into(),
            bank_type: BankType::GLYPH,
            offset: 0,
            size: valid.len() as u64,
            decoded_size: valid.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({"version":1,"specialization":"sprite","tile_size":0,"glyph_count":1,"pixel_count":64,"palette_count":1,"palette_authored":1}),
        };
        let mut invalid = valid.clone();
        invalid[12] = 24;
        let mut replacement = entry.clone();
        replacement.asset_id = 2;
        replacement.offset = valid.len() as u64;
        valid.extend(invalid);
        let banks = Arc::new(crate::memory_banks::MemoryBanks::new());
        let mut manager = AssetManager::new(
            vec![entry, replacement],
            AssetsPayloadSource::from_bytes(valid),
            banks.clone(),
            banks.clone(),
            banks.clone(),
        );
        let lane = Arc::new(ManualLane::default());
        assert!(manager.bind_background_work(lane.clone()));
        let first = manager.load(1, 0).unwrap();
        while lane.step() {}
        assert_eq!(manager.status(first), LoadStatus::READY);
        assert_eq!(manager.commit(first), AssetOpStatus::Ok);
        manager.apply_commits();
        let previous = banks.glyph_bank_slot(0).unwrap();
        let second = manager.load(2, 0).unwrap();
        while lane.step() {}
        assert_ne!(manager.status(second), LoadStatus::READY);
        manager.apply_commits();
        assert!(Arc::ptr_eq(&previous, &banks.glyph_bank_slot(0).unwrap()));
    }

    #[test]
    fn canceled_and_superseded_partial_decoders_never_publish() {
        use crate::memory_banks::SoundBankPoolAccess;
        let bytes = crate::bank_format::test_pcm_bank(&[0x12; 16384], 44100);
        let entry = AssetEntry {
            asset_id: 1,
            asset_name: "pcm".into(),
            bank_type: BankType::SOUNDS,
            offset: 0,
            size: bytes.len() as u64,
            decoded_size: bytes.len() as u64,
            codec: AssetCodec::None,
            metadata: serde_json::json!({"sample_rate":44100,"channels":1}),
        };
        let mut newer = entry.clone();
        newer.asset_id = 2;
        let banks = Arc::new(crate::memory_banks::MemoryBanks::new());
        let mut manager = AssetManager::new(
            vec![entry, newer],
            AssetsPayloadSource::from_bytes(bytes),
            banks.clone(),
            banks.clone(),
            banks.clone(),
        );
        let lane = Arc::new(ManualLane::default());
        assert!(manager.bind_background_work(lane.clone()));
        let handle = manager.load(1, 0).unwrap();
        assert!(lane.step());
        assert!(lane.step());
        assert_eq!(manager.status(handle), LoadStatus::LOADING);
        assert_eq!(manager.cancel(handle), AssetOpStatus::Ok);
        while lane.step() {}
        assert_eq!(manager.status(handle), LoadStatus::CANCELED);
        assert!(manager.sound_policy.staging.read().unwrap().is_empty());
        manager.apply_commits();
        assert!(banks.sound_bank_slot(0).is_none());
        let old = manager.load(1, 0).unwrap();
        assert!(lane.step());
        assert!(lane.step());
        let new = manager.load(2, 0).unwrap();
        assert_eq!(old, new); // Stable slot handle, different request generation.
        assert!(lane.step()); // Discard the in-flight old decoder.
        assert!(manager.sound_policy.staging.read().unwrap().is_empty());
        while lane.step() {}
        assert_eq!(manager.status(new), LoadStatus::READY);
        assert!(banks.sound_bank_slot(0).is_none());
        assert_eq!(manager.commit(new), AssetOpStatus::Ok);
        manager.apply_commits();
        assert_eq!(manager.slot_info(SlotRef::audio(0)).asset_id, Some(2));
        assert_eq!(banks.sound_bank_slot(0).unwrap().samples[0].data, vec![0x1212; 8192]);
    }
}
