//! Independent artifact-level equivalents of the historical Java glyph producer tests.
use prometeu_packer::{PackOptions, pack};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

static NEXT: AtomicU64 = AtomicU64::new(0);
const COLORS: [u32; 4] = [0x123456ff, 0xabcdef80, 0x34567800, 0x876543ff];
struct Project(PathBuf);
impl Project {
    fn glyph(size: u32, palettes: u32) -> Self {
        let root = std::env::temp_dir().join(format!(
            "prometeu-glyph-contract-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        let bank = root.join("assets/asset-7");
        fs::create_dir_all(&bank).unwrap();
        fs::create_dir_all(root.join("assets/.prometeu")).unwrap();
        let file = fs::File::create(bank.join("tile.png")).unwrap();
        let mut png = png::Encoder::new(file, size, size);
        png.set_color(png::ColorType::Rgba);
        png.set_depth(png::BitDepth::Eight);
        let mut writer = png.write_header().unwrap();
        let pixels: Vec<u8> =
            (0..size * size).flat_map(|i| COLORS[(i % size % 4) as usize].to_be_bytes()).collect();
        writer.write_image_data(&pixels).unwrap();
        drop(writer);
        let hash = format!("{:x}", Sha256::digest(fs::read(bank.join("tile.png")).unwrap()));
        let rows: Vec<Value> = (0..palettes)
            .map(|index| json!({"index":index,"palette":{"rgba8888": COLORS.map(|c| c as i32)}}))
            .collect();
        let declaration = json!({"schema_version":1,"asset_uuid":"contract-7","name":"asset_7","type":"glyph_bank","output":{"format":"GLYPH/indexed_v1","codec":"NONE","metadata":{"tile_size":format!("{size}x{size}"),"specialization":"tilemap"},"pipeline":{"palettes":rows}},"preload":{"enabled":true},"artifacts":[{"file":"tile.png","index":0,"artifact_id":"test-0","fingerprint":hash}]});
        fs::write(bank.join("asset.json"), declaration.to_string()).unwrap();
        let colors = COLORS
            .iter()
            .enumerate()
            .map(|(i, c)| (i.to_string(), json!(format!("#{c:08X}"))))
            .collect::<serde_json::Map<_, _>>();
        fs::write(bank.join("glyph-material.json"),json!({"schema_version":1,"palettes":[],"schemas":[{"schema_id":"base","status":"ok","version":1,"material_indices":colors,"artifact_bindings":[{"artifact_id":"test-0","fingerprint":hash}]}]}).to_string()).unwrap();
        fs::write(root.join("assets/.prometeu/index.json"), json!({"schema_version":1,"next_asset_id":8,"assets":[{"asset_id":7,"asset_uuid":"contract-7","root":"asset-7","included_in_build":true}]}).to_string()).unwrap();
        Self(root)
    }
    fn options(&self) -> PackOptions {
        PackOptions {
            project: self.0.clone(),
            output: self.0.join("build"),
            capacity: None,
            sound_decoded_byte_limit: None,
        }
    }
    fn path(&self, path: &str) -> PathBuf {
        self.0.join(path)
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
fn le32(b: &[u8]) -> u32 {
    u32::from_le_bytes(b.try_into().unwrap())
}
fn le64(b: &[u8]) -> u64 {
    u64::from_le_bytes(b.try_into().unwrap())
}
fn read_json(path: &Path) -> Value {
    serde_json::from_slice(&fs::read(path).unwrap()).unwrap()
}

#[test]
fn glyph_payload_directory_pixels_palettes_and_header_match_contract() {
    for (size, count) in [(8u32, 1u32), (16, 3), (32, 64)] {
        let project = Project::glyph(size, count);
        let options = project.options();
        assert_eq!(pack(&options).unwrap(), 1);
        let bytes = fs::read(options.output.join("assets.pa")).unwrap();
        assert_eq!(&bytes[..4], b"ASPA");
        assert_eq!(le32(&bytes[4..8]), 1);
        let header_len = le32(&bytes[8..12]) as usize;
        let payload_at = le64(&bytes[12..20]) as usize;
        assert_eq!(payload_at, 32 + header_len);
        assert_eq!(&bytes[20..32], &[0; 12]);
        let header: Value = serde_json::from_slice(&bytes[32..payload_at]).unwrap();
        assert_eq!(header["asset_table"], read_json(&options.output.join("asset_table.json")));
        assert_eq!(header["preload"], read_json(&options.output.join("preload.json")));
        assert_eq!(header["preload"], json!([{"asset_id":7,"slot":0}]));
        let e = &header["asset_table"][0];
        let expected_size = (12 + size * size + count * 96) as usize;
        assert_eq!(e["asset_id"], 7);
        assert_eq!(e["bank_type"], "GLYPH");
        assert_eq!(e["codec"], "NONE");
        assert_eq!(e["offset"], 0);
        assert_eq!(e["size"], expected_size);
        assert_eq!(e["decoded_size"], expected_size);
        assert_eq!(e["metadata"]["tile_size"], size);
        assert_eq!(e["metadata"]["version"], 1);
        assert_eq!(e["metadata"]["specialization"], "tilemap");
        assert_eq!(e["metadata"]["glyph_count"], 1);
        assert_eq!(e["metadata"]["pixel_count"], size * size);
        assert_eq!(e["metadata"]["palette_count"], count);
        let mut expected = vec![0u8; expected_size];
        expected[2] = size as u8;
        expected[4] = size as u8;
        for i in 0..size * size {
            expected[12 + i as usize] = (i % size % 4) as u8;
        }
        for p in 0..count as usize {
            for (i, c) in COLORS.iter().enumerate() {
                let at = 12 + (size * size) as usize + p * 96 + i * 4;
                expected[at..at + 4].copy_from_slice(&c.to_be_bytes());
            }
        }
        assert_eq!(&bytes[payload_at..], expected);
        assert_eq!(pack(&options).unwrap(), 1);
        assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), bytes);
    }
}

#[test]
fn invalid_palette_is_rejected_without_overwriting_previous_artifacts() {
    let project = Project::glyph(8, 1);
    let options = project.options();
    pack(&options).unwrap();
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    let manifest = project.path("assets/asset-7/asset.json");
    let mut doc = read_json(&manifest);
    doc["output"]["pipeline"]["palettes"][0]["index"] = json!(-1);
    fs::write(manifest, doc.to_string()).unwrap();
    assert!(pack(&options).is_err());
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
}
