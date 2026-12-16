use super::*;
use serde_json::{Value, json};

struct FileFixture(std::path::PathBuf);
impl FileFixture {
    fn new(name: &str, bytes: &[u8]) -> Self {
        let path = std::env::temp_dir()
            .join(format!("prometeu-conformance-{}-{name}", std::process::id()));
        std::fs::write(&path, bytes).unwrap();
        Self(path)
    }
    fn source(&self, declared_len: u64) -> Arc<RwLock<AssetsPayloadSource>> {
        Arc::new(RwLock::new(AssetsPayloadSource::from_file(self.0.clone(), 0, declared_len)))
    }
}
impl Drop for FileFixture {
    fn drop(&mut self) {
        std::fs::remove_file(&self.0).unwrap();
    }
}
fn pcm_entry(size: u64) -> AssetEntry {
    AssetEntry {
        asset_id: 1,
        asset_name: "pcm".into(),
        bank_type: BankType::SOUNDS,
        offset: 0,
        size,
        decoded_size: size,
        codec: AssetCodec::None,
        metadata: json!({"sample_rate": 44100, "channels": 1}),
    }
}

#[test]
fn pcm_chunk_edges_validate_all_declared_frames_and_reject_odd_tails() {
    for len in [0, 1, 2, 3, 4095, 4096, 4097, 8191, 8192, 8193] {
        let raw: Vec<u8> = (0..len).map(|i| if i % 2 == 0 { 0x34 } else { 0x12 }).collect();
        let bytes = crate::bank_format::test_pcm_bank(&raw, 44100);
        let expected = if len % 2 == 0 {
            Some(json!([[vec![0x1234_i16; len / 2], 44100, null, null]]))
        } else {
            None
        };
        check_case("pcm-chunk", &pcm_entry(bytes.len() as u64), bytes, expected);
    }
}
#[test]
fn physically_truncated_pcm_file_is_rejected_by_all_modes() {
    let bytes = crate::bank_format::test_pcm_bank(&[0x34, 0x12], 44100);
    let entry = pcm_entry(bytes.len() as u64);
    let fixture = FileFixture::new("truncated-pcm", &bytes[..bytes.len() - 1]);
    let source = fixture.source(bytes.len() as u64);
    assert!(AssetManager::perform_load_sound_bank(&entry, source.clone()).is_err());
    assert!(resumable::conformance_result(&entry, &source).is_err());
    std::fs::write(&fixture.0, &bytes).unwrap();
    let expected = json!([[[0x1234], 44100, null, null]]);
    assert_eq!(resumable::conformance_result(&entry, &source).unwrap(), expected);
    assert_eq!(
        sound_snapshot(&AssetManager::perform_load_sound_bank(&entry, source).unwrap()),
        expected
    );
}

#[test]
fn physically_short_tilemap_file_is_rejected_by_both_modes() {
    // Minimal tilemap: four empty layers, 12-byte header + 4 * 32-byte headers.
    let mut bytes = vec![0_u8; 140];
    bytes[..8].copy_from_slice(&[b'T', b'M', b'A', b'P', 1, 0, 4, 0]);
    for start in [12, 44, 76, 108] {
        bytes[start + 5] = 8;
    }
    let fixture = FileFixture::new("short-tilemap", &bytes);
    let mut entry = AssetEntry {
        asset_id: 2,
        asset_name: "tilemap".into(),
        bank_type: BankType::TILEMAP,
        offset: 0,
        size: 141,
        decoded_size: 64,
        codec: AssetCodec::None,
        metadata: json!({}),
    };
    let expected = json!(vec![json!([false, 0, 8, 0.0, 0.0, 0, 0, []]); 4]);
    let source = fixture.source(141);
    assert!(AssetManager::perform_load_tilemap_bank(&entry, source.clone()).is_err());
    assert!(resumable::conformance_result(&entry, &source).is_err());
    // Exact physical/declared size is accepted by both.
    entry.size = 140;
    assert_eq!(resumable::conformance_result(&entry, &source).unwrap(), expected);
    assert_eq!(
        tilemap_snapshot(&AssetManager::perform_load_tilemap_bank(&entry, source.clone()).unwrap()),
        expected
    );
    // An actual trailing byte is rejected by both.
    entry.size = 141;
    bytes.push(0);
    std::fs::write(&fixture.0, bytes).unwrap();
    assert!(AssetManager::perform_load_tilemap_bank(&entry, source.clone()).is_err());
    assert!(resumable::conformance_result(&entry, &source).is_err());
}

// Every mode sees the same declared slice, just as it does in production.
fn check_case(name: &str, entry: &AssetEntry, bytes: Vec<u8>, expected: Option<Value>) {
    let source = Arc::new(RwLock::new(AssetsPayloadSource::from_bytes(bytes)));
    for mode in 0..4 {
        let result = (|| -> Result<Value, String> {
            if mode == 3 {
                return resumable::conformance_result(entry, &source);
            }
            if mode == 2 {
                return match entry.bank_type {
                    BankType::GLYPH => AssetManager::perform_load_glyph_bank(entry, source.clone())
                        .map(|b| glyph_snapshot(&b)),
                    BankType::SOUNDS => {
                        AssetManager::perform_load_sound_bank(entry, source.clone())
                            .map(|b| sound_snapshot(&b))
                    }
                    BankType::MUSIC => AssetManager::perform_load_music_bank(entry, source.clone())
                        .map(|b| music_snapshot(&b)),
                    BankType::TILEMAP => {
                        AssetManager::perform_load_tilemap_bank(entry, source.clone())
                            .map(|b| tilemap_snapshot(&b))
                    }
                };
            }
            let slice = source
                .read()
                .unwrap()
                .open_slice(entry.offset, entry.size)
                .map_err(|e| e.to_string())?;
            let bytes = slice.read_all().map_err(|e| e.to_string())?;
            let mut reader = &bytes[..];
            match (entry.bank_type, mode) {
                (BankType::GLYPH, 0) => AssetManager::decode_glyph_bank_from_buffer(entry, &bytes)
                    .map(|b| glyph_snapshot(&b)),
                (BankType::GLYPH, _) => {
                    AssetManager::decode_glyph_bank_from_reader(entry, &mut reader)
                        .map(|b| glyph_snapshot(&b))
                }
                (BankType::SOUNDS, 0) => AssetManager::decode_sound_bank_from_buffer(entry, &bytes)
                    .map(|b| sound_snapshot(&b)),
                (BankType::SOUNDS, _) => {
                    AssetManager::decode_sound_bank_from_reader(entry, &mut reader)
                        .map(|b| sound_snapshot(&b))
                }
                (BankType::MUSIC, _) => AssetManager::decode_music_bank_from_buffer(entry, &bytes)
                    .map(|b| music_snapshot(&b)),
                (BankType::TILEMAP, 0) => {
                    AssetManager::decode_tilemap_bank_from_buffer(entry, &bytes)
                        .map(|b| tilemap_snapshot(&b))
                }
                (BankType::TILEMAP, _) => {
                    AssetManager::decode_tilemap_bank_from_reader(entry, &mut reader)
                        .map(|b| tilemap_snapshot(&b))
                }
            }
        })();
        assert_eq!(result.ok(), expected, "{name}, mode={mode}");
    }
}

#[test]
fn glyph_layout_palette_nibbles_and_chunk_boundaries() {
    for pixels in [0_usize, 1, 2, 8191, 8192, 8193, 16385] {
        for palettes in [1, 3, 64] {
            let mut bytes = vec![0x12; pixels.div_ceil(2)];
            bytes.extend(std::iter::repeat_n([0x12, 0x34, 0x56, 0x78], palettes * 16).flatten());
            let entry = AssetEntry {
                asset_id: 1,
                asset_name: "glyph".into(),
                bank_type: BankType::GLYPH,
                offset: 0,
                size: bytes.len() as u64,
                decoded_size: (pixels + palettes * 64) as u64,
                codec: AssetCodec::None,
                metadata: json!({"tile_size":16,"width":pixels,"height":1,"palette_count":palettes,"palette_authored":palettes}),
            };
            let expected = json!([16, Vec::<u8>::new(), vec![vec![0x12345678_u32; 16]; palettes]]);
            check_case("glyph-valid", &entry, bytes.clone(), Some(expected));
            for (key, value) in [
                ("tile_size", json!(7)),
                ("palette_count", json!(0)),
                ("palette_count", json!(65)),
                ("width", json!(-1)),
                ("height", json!("bad")),
            ] {
                let mut invalid = entry.clone();
                invalid.metadata[key] = value;
                check_case(key, &invalid, bytes.clone(), None);
            }
            let mut invalid = entry.clone();
            invalid.decoded_size += 1;
            check_case("glyph-decoded-size", &invalid, bytes.clone(), None);
            let mut invalid = entry.clone();
            invalid.size += 1;
            let mut extra = bytes.clone();
            extra.push(0);
            check_case("glyph-trailing", &invalid, extra, None);
            bytes.pop();
            check_case("glyph-truncated", &entry, bytes, None);
        }
    }
}

fn empty_tilemap() -> (AssetEntry, Vec<u8>, Value) {
    let mut bytes = vec![0_u8; 140];
    bytes[..8].copy_from_slice(&[b'T', b'M', b'A', b'P', 1, 0, 4, 0]);
    for start in [12, 44, 76, 108] {
        bytes[start + 5] = 8;
    }
    let entry = AssetEntry {
        asset_id: 2,
        asset_name: "tilemap".into(),
        bank_type: BankType::TILEMAP,
        offset: 0,
        size: 140,
        decoded_size: 64,
        codec: AssetCodec::None,
        metadata: json!({}),
    };
    (entry, bytes, json!(vec![json!([false, 0, 8, 0.0, 0.0, 0, 0, []]); 4]))
}

#[test]
fn tilemap_header_ranges_nonfinite_and_truncation_corpus() {
    let (entry, bytes, expected) = empty_tilemap();
    check_case("empty-tilemap", &entry, bytes.clone(), Some(expected));
    for end in 0..bytes.len() {
        let mut e = entry.clone();
        e.size = end as u64;
        check_case("tilemap-every-truncation", &e, bytes[..end].to_vec(), None);
    }
    for (offset, value) in [(0, 0xff), (4, 2), (6, 3), (17, 7), (36, 1)] {
        let mut invalid = bytes.clone();
        invalid[offset] = value;
        check_case("tilemap-invalid-header-field", &entry, invalid, None);
    }
    for offset in [20, 24] {
        for value in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            let mut invalid = bytes.clone();
            invalid[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
            check_case("tilemap-nonfinite", &entry, invalid, None);
        }
    }
    let mut invalid = bytes.clone();
    for offset in [28, 32, 36] {
        invalid[offset..offset + 4].copy_from_slice(&u32::MAX.to_le_bytes());
    }
    check_case("tilemap-dimensions-overflow-or-count-mismatch", &entry, invalid, None);
    let mut invalid = bytes.clone();
    for offset in [28, 32, 36] {
        invalid[offset..offset + 4].copy_from_slice(&1_u32.to_le_bytes());
    }
    // Four layer headers no longer fit after the declared tile consumes bytes.
    check_case("tilemap-tile-range", &entry, invalid, None);
    let mut sequence_metadata = entry.clone();
    sequence_metadata.metadata = json!([]);
    check_case(
        "tilemap-empty-sequence-metadata",
        &sequence_metadata,
        bytes.clone(),
        Some(empty_tilemap().2),
    );
    let mut e = entry.clone();
    e.decoded_size += 1;
    check_case("tilemap-decoded-size", &e, bytes.clone(), None);
    e = entry.clone();
    e.size += 1;
    let mut trailing = bytes.clone();
    trailing.push(0);
    check_case("tilemap-trailing", &e, trailing, None);
    for metadata in [json!(null), json!("bad")] {
        e = entry.clone();
        e.metadata = metadata;
        check_case("tilemap-metadata", &e, bytes.clone(), None);
    }
}

#[test]
fn tilemap_tile_chunk_edges_flags_and_reserved_bytes() {
    for count in [1_usize, 1023, 1024, 1025, 2049] {
        let (mut entry, mut bytes, mut expected) = empty_tilemap();
        bytes[12] = 0xff; // Only the active flag is meaningful.
        bytes[13..17].copy_from_slice(&(-7_i32).to_le_bytes());
        bytes[17] = 32;
        bytes[18..20].copy_from_slice(&[0xff; 2]); // Reserved fields are ignored.
        bytes[20..24].copy_from_slice(&(-0.5_f32).to_le_bytes());
        bytes[24..28].copy_from_slice(&2.0_f32.to_le_bytes());
        bytes[28..32].copy_from_slice(&(count as u32).to_le_bytes());
        bytes[32..36].copy_from_slice(&1_u32.to_le_bytes());
        bytes[36..40].copy_from_slice(&(count as u32).to_le_bytes());
        bytes.splice(44..44, std::iter::repeat_n([0xff, 255, 0x34, 0x12], count).flatten());
        entry.size = bytes.len() as u64;
        entry.decoded_size += (count * size_of::<Tile>()) as u64;
        expected[0] = json!([
            true,
            -7,
            32,
            -0.5,
            2.0,
            count,
            1,
            vec![(true, 0x1234, 255, true, true); count]
        ]);
        check_case("tilemap-chunks", &entry, bytes, Some(expected));
    }
}

#[test]
fn pcm_descriptor_and_source_range_corpus() {
    let bytes = crate::bank_format::test_pcm_bank(&[0x34, 0x12], 44100);
    let entry = pcm_entry(bytes.len() as u64);
    // Audio metadata lives in the versioned payload, so it can vary per sample.
    for (offset, value) in
        [(48, 99u32), (49, 0), (52, 0), (56, 2), (60, 1), (68, 0), (72, 3), (84, 0)]
    {
        let mut invalid = bytes.clone();
        if offset == 48 || offset == 49 {
            invalid[offset] = value as u8;
        } else {
            invalid[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
        }
        check_case("descriptor", &entry, invalid, None);
    }
    for offset in [1, u64::MAX] {
        let mut invalid = entry.clone();
        invalid.offset = offset;
        check_case("source-range", &invalid, bytes.clone(), None);
    }
    let mut invalid = entry;
    invalid.decoded_size += 1;
    check_case("decoded-size", &invalid, bytes, None);
}

pub(in crate::asset) fn glyph_snapshot(bank: &GlyphBank) -> Value {
    json!([
        bank.tile_size as u8,
        bank.glyphs.iter().map(|g| (g.width, g.height, g.pixels.to_vec())).collect::<Vec<_>>(),
        bank.palettes
            .iter()
            .map(|p| p
                .iter()
                .take(if bank.specialization.is_some() { 24 } else { 16 })
                .map(|c| c.raw())
                .collect::<Vec<_>>())
            .collect::<Vec<_>>()
    ])
}
pub(in crate::asset) fn sound_snapshot(bank: &SoundBank) -> Value {
    json!(
        bank.samples
            .iter()
            .map(|s| (&s.data, s.sample_rate, s.loop_start, s.loop_end))
            .collect::<Vec<_>>()
    )
}
pub(in crate::asset) fn tilemap_snapshot(bank: &TilemapBank) -> Value {
    json!(
        bank.layers
            .iter()
            .map(|l| json!([
                l.active,
                l.glyph_asset_id,
                l.tile_size as u8,
                l.parallax_factor.x,
                l.parallax_factor.y,
                l.tilemap.width,
                l.tilemap.height,
                l.tilemap
                    .tiles
                    .iter()
                    .map(|t| (t.active, t.glyph.glyph_id, t.glyph.palette_id, t.flip_x, t.flip_y))
                    .collect::<Vec<_>>()
            ]))
            .collect::<Vec<_>>()
    )
}

#[test]
fn glyph_v1_validates_all_decode_paths() {
    let mut bytes = vec![];
    for (id, w, h, offset) in [(0_u16, 8_u16, 8_u16, 0_u32), (1, 16, 8, 64)] {
        bytes.extend(id.to_le_bytes());
        bytes.extend(w.to_le_bytes());
        bytes.extend(h.to_le_bytes());
        bytes.extend(0_u16.to_le_bytes());
        bytes.extend(offset.to_le_bytes());
    }
    bytes.extend(vec![23; 192]);
    bytes.extend(vec![255; 96]);
    let entry = AssetEntry {
        asset_id: 1,
        asset_name: "v1".into(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: bytes.len() as u64,
        decoded_size: bytes.len() as u64,
        codec: AssetCodec::None,
        metadata: json!({"version":1,"specialization":"sprite","tile_size":0,"glyph_count":2,"pixel_count":192,"palette_count":1,"palette_authored":1}),
    };
    let decoded = glyph_v1(&entry, &bytes).unwrap();
    assert_eq!(decoded.glyph_dimensions(1), Some((16, 8)));
    assert_eq!(decoded.glyph_dimensions(3), None);
    assert_eq!(decoded.get_pixel_index(1, 15, 7), 23);
    let expected = glyph_snapshot(&decoded);
    check_case("v1-valid", &entry, bytes.clone(), Some(expected));
    for (index, value) in [(6, 1), (20, 1), (24, 24)] {
        let mut bad = bytes.clone();
        bad[index] = value;
        check_case("v1-invalid", &entry, bad, None);
    }
    let mut duplicate = bytes.clone();
    duplicate[12] = 0;
    duplicate[13] = 0;
    check_case("v1-duplicate", &entry, duplicate, None);
    for (record, id) in [(0, 1_u16), (1, 2), (1, 65535)] {
        let mut bad = bytes.clone();
        bad[record * 12..record * 12 + 2].copy_from_slice(&id.to_le_bytes());
        check_case("v1-nondense-id", &entry, bad, None);
    }
    let mut bad = entry.clone();
    bad.metadata["version"] = json!(2);
    bad.metadata["width"] = json!(8);
    bad.metadata["height"] = json!(8);
    check_case("unsupported-version", &bad, bytes.clone(), None);
    let mut bad = entry.clone();
    bad.metadata.as_object_mut().unwrap().remove("version");
    check_case("unversioned-directory", &bad, bytes.clone(), None);
    let mut bad = entry.clone();
    bad.metadata["pixel_count"] = json!(262145);
    check_case("v1-budget", &bad, bytes.clone(), None);
    let mut bad = entry.clone();
    bad.decoded_size += 1;
    check_case("v1-decoded-size", &bad, bytes.clone(), None);
    check_case("v1-truncated", &entry, bytes[..bytes.len() - 1].to_vec(), None);
}

#[test]
fn glyph_v1_accepts_exact_pixel_budget_and_rejects_an_extra_glyph() {
    let mut bytes = vec![];
    bytes.extend(0_u16.to_le_bytes());
    bytes.extend(8_u16.to_le_bytes());
    bytes.extend(32768_u16.to_le_bytes());
    bytes.extend(0_u16.to_le_bytes());
    bytes.extend(0_u32.to_le_bytes());
    bytes.extend(vec![23; 262144]);
    bytes.extend(vec![255; 96]);
    let mut entry = AssetEntry {
        asset_id: 1,
        asset_name: "limit".into(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: bytes.len() as u64,
        decoded_size: bytes.len() as u64,
        codec: AssetCodec::None,
        metadata: json!({"version":1,"specialization":"sprite","tile_size":0,"glyph_count":1,"pixel_count":262144,"palette_count":1,"palette_authored":1}),
    };
    let bank = glyph_v1(&entry, &bytes).unwrap();
    assert_eq!(bank.glyphs[0].pixels.len(), 262144);
    let source = Arc::new(RwLock::new(AssetsPayloadSource::from_bytes(bytes.clone())));
    assert_eq!(resumable::conformance_result(&entry, &source).unwrap(), glyph_snapshot(&bank));
    let mut record = vec![];
    record.extend(1_u16.to_le_bytes());
    record.extend(8_u16.to_le_bytes());
    record.extend(8_u16.to_le_bytes());
    record.extend(0_u16.to_le_bytes());
    record.extend(262144_u32.to_le_bytes());
    bytes.splice(12..12, record);
    bytes.splice(12 + 12 + 262144..12 + 12 + 262144, vec![23; 64]);
    entry.size = bytes.len() as u64;
    entry.decoded_size = entry.size;
    entry.metadata["glyph_count"] = json!(2);
    entry.metadata["pixel_count"] = json!(262208);
    check_case("v1-over-budget", &entry, bytes, None);
}

#[test]
fn shared_tilemap_arithmetic_rejects_overflow_before_allocating() {
    let (_, bytes, _) = empty_tilemap();
    let mut header = bytes[12..44].to_vec();
    header[16..20].copy_from_slice(&1_u32.to_le_bytes());
    header[20..24].copy_from_slice(&1_u32.to_le_bytes());
    header[24..28].copy_from_slice(&1_u32.to_le_bytes());
    assert!(tilemap_layer(&header, usize::MAX, u64::MAX, &mut 0).is_err());
    let mut decoded = usize::MAX;
    assert!(tilemap_layer(&header, 44, 48, &mut decoded).is_err());
    assert!(tilemap_layer(&header, 44, 47, &mut 0).is_err());
    assert!(tilemap_layer(&header[..31], 44, 48, &mut 0).is_err());
}

#[test]
fn physically_truncated_glyph_palette_is_rejected_by_both_modes() {
    let fixture = FileFixture::new("truncated-glyph", &[0; 63]);
    let entry = AssetEntry {
        asset_id: 3,
        asset_name: "empty-glyph".into(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: 64,
        decoded_size: 64,
        codec: AssetCodec::None,
        metadata: json!({"tile_size":8,"width":0,"height":0,"palette_count":1,"palette_authored":1}),
    };
    let source = fixture.source(64);
    assert!(AssetManager::perform_load_glyph_bank(&entry, source.clone()).is_err());
    assert!(resumable::conformance_result(&entry, &source).is_err());
    std::fs::write(&fixture.0, [0; 64]).unwrap();
    let expected = json!([8, [], vec![vec![0; 16]]]);
    assert_eq!(
        glyph_snapshot(&AssetManager::perform_load_glyph_bank(&entry, source.clone()).unwrap()),
        expected
    );
    assert_eq!(resumable::conformance_result(&entry, &source).unwrap(), expected);
}

pub(in crate::asset) fn music_snapshot(bank: &prometeu_hal::music_bank::MusicBank) -> Value {
    json!({"name": bank.name, "events": bank.events.len(), "pcm": bank.metrics.pcm_bytes})
}

#[test]
fn mixed_audio_fixtures_conform_across_all_asset_decode_modes() {
    for (music, bytes) in [
        (
            false,
            &include_bytes!(concat!(
                env!("CARGO_MANIFEST_DIR"),
                "/../../../test-fixtures/audio/mixed-sound.sbnk"
            ))[..],
        ),
        (
            true,
            &include_bytes!(concat!(
                env!("CARGO_MANIFEST_DIR"),
                "/../../../test-fixtures/audio/mixed-music.mbnk"
            ))[..],
        ),
    ] {
        let decoded = crate::bank_format::decode_audio_bank(bytes, music).unwrap();
        let size = decoded.decoded_size();
        let expected = match decoded {
            DecodedAudioBank::Sound(b) => sound_snapshot(&b),
            DecodedAudioBank::Music(b) => music_snapshot(&b),
        };
        let entry = AssetEntry {
            asset_id: 7,
            asset_name: "mixed".into(),
            bank_type: if music { BankType::MUSIC } else { BankType::SOUNDS },
            offset: 0,
            size: bytes.len() as u64,
            decoded_size: size as u64,
            codec: AssetCodec::None,
            metadata: json!({"version":1}),
        };
        check_case("mixed-audio", &entry, bytes.to_vec(), Some(expected));
        let mut invalid = bytes.to_vec();
        invalid[0] = 0;
        check_case("mixed-bad-magic", &entry, invalid, None);
    }
}
