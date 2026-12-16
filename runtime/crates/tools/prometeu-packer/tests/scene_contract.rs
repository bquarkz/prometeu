//! Local scene-packaging contracts, independent of PBS and Studio.
use prometeu_packer::{PackOptions, pack};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    fs,
    path::PathBuf,
    sync::atomic::{AtomicU64, Ordering},
};

static NEXT: AtomicU64 = AtomicU64::new(0);
struct Project(PathBuf);
impl Project {
    fn new() -> Self {
        let root = std::env::temp_dir().join(format!(
            "prometeu-scene-contract-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        let glyph = root.join("assets/glyph");
        let scene = root.join("assets/scene");
        fs::create_dir_all(&glyph).unwrap();
        fs::create_dir_all(&scene).unwrap();
        fs::create_dir_all(root.join("assets/.prometeu")).unwrap();
        let mut artifacts = Vec::new();
        let mut bindings = Vec::new();
        for (index, id) in [(12, "right"), (7, "left")] {
            let file = format!("{id}.png");
            let mut png = png::Encoder::new(fs::File::create(glyph.join(&file)).unwrap(), 8, 8);
            png.set_color(png::ColorType::Rgba);
            png.set_depth(png::BitDepth::Eight);
            let mut writer = png.write_header().unwrap();
            writer.write_image_data(&[255; 8 * 8 * 4]).unwrap();
            drop(writer);
            let hash = format!("{:x}", Sha256::digest(fs::read(glyph.join(&file)).unwrap()));
            artifacts.push(json!({"index":index,"artifact_id":id,"file":file,"fingerprint":hash}));
            bindings.push(json!({"artifact_id":id,"fingerprint":hash}));
        }
        let declaration = json!({"schema_version":1,"asset_uuid":"bank-uuid","name":"bank","type":"glyph_bank","preload":{"enabled":true},"output":{"format":"GLYPH/indexed_v1","codec":"NONE","metadata":{"specialization":"tilemap","tile_size":"8x8"},"pipeline":{"palettes":[{"index":9,"palette_id":"night","palette":{"rgba8888":[-1]}},{"index":3,"palette_id":"day","palette":{"rgba8888":[-1]}}]}},"artifacts":artifacts});
        fs::write(glyph.join("asset.json"), declaration.to_string()).unwrap();
        fs::write(glyph.join("glyph-material.json"), json!({"schemas":[{"schema_id":"base","status":"ok","version":1,"material_indices":{"0":"#FFFFFFFF"},"artifact_bindings":bindings}],"palettes":[]}).to_string()).unwrap();
        fs::write(scene.join("asset.json"), json!({"schema_version":1,"asset_uuid":"scene-uuid","name":"scene","type":"scene_bank","preload":{"enabled":false},"output":{"format":"SCENE/tilemap_v1","codec":"NONE"}}).to_string()).unwrap();
        fs::write(root.join("assets/.prometeu/index.json"), json!({"schema_version":1,"assets":[{"asset_id":3,"asset_uuid":"scene-uuid","root":"scene","included_in_build":true},{"asset_id":7,"asset_uuid":"bank-uuid","root":"glyph","included_in_build":true}]}).to_string()).unwrap();
        // Editorial source is deliberately not parseable; the accepted request is authoritative.
        fs::write(scene.join("scene-bank.studio.json"), "not JSON").unwrap();
        let project = Self(root);
        project.write_request(&Self::request());
        project
    }
    fn request() -> Value {
        let active = json!({"active":true,"glyph_bank_uuid":"bank-uuid","tile_size":8,"parallax_factor_x":0.5,"parallax_factor_y":1.25,"width":2,"height":1,"tiles":[{"active":true,"artifact_id":"left","palette_ref":"night","flip_x":true,"flip_y":true},{"active":true,"glyph_id":12,"palette_id":3}]});
        let inactive = json!({"active":false,"glyph_asset_id":0,"tile_size":8,"parallax_factor_x":1,"parallax_factor_y":1,"width":1,"height":1,"tiles":[{"active":true,"glyph_id":99,"palette_id":63}]});
        json!({"format":"SCENE/tilemap_v1","version":1,"layers":[active,inactive,inactive,inactive]})
    }
    fn write_request(&self, value: &Value) {
        fs::write(self.0.join("assets/scene/scene-bank.pack-request.json"), value.to_string())
            .unwrap();
    }
    fn options(&self) -> PackOptions {
        PackOptions {
            project: self.0.clone(),
            output: self.0.join("build"),
            capacity: None,
            sound_decoded_byte_limit: None,
        }
    }
    fn read_output(&self, name: &str) -> Vec<u8> {
        fs::read(self.0.join("build").join(name)).unwrap()
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
fn u16le(x: &[u8]) -> u16 {
    u16::from_le_bytes(x.try_into().unwrap())
}
fn u32le(x: &[u8]) -> u32 {
    u32::from_le_bytes(x.try_into().unwrap())
}

#[test]
fn scene_emits_tmap_and_resolves_scoped_identities_and_inactive_layers() {
    let project = Project::new();
    let options = project.options();
    assert_eq!(pack(&options).unwrap(), 2);
    let bytes = project.read_output("assets.pa");
    let data_offset = u64::from_le_bytes(bytes[12..20].try_into().unwrap()) as usize;
    let table: Value = serde_json::from_slice(&project.read_output("asset_table.json")).unwrap();
    let entry = table.as_array().unwrap().iter().find(|e| e["asset_id"] == 3).unwrap();
    assert_eq!(entry["bank_type"], "TILEMAP");
    assert_eq!(entry["codec"], "NONE");
    assert_eq!(entry["decoded_size"], 4 * 16 + 5 * 8);
    let start = data_offset + entry["offset"].as_u64().unwrap() as usize;
    let end = start + entry["size"].as_u64().unwrap() as usize;
    let data = &bytes[start..end];
    assert_eq!(&data[0..4], b"TMAP");
    assert_eq!(u16le(&data[4..6]), 1);
    assert_eq!(u16le(&data[6..8]), 4);
    assert_eq!(u32le(&data[8..12]), 0);
    assert_eq!(data[12], 1);
    assert_eq!(u32le(&data[13..17]), 7);
    assert_eq!(data[17], 8);
    assert_eq!(f32::from_le_bytes(data[20..24].try_into().unwrap()), 0.5);
    assert_eq!(f32::from_le_bytes(data[24..28].try_into().unwrap()), 1.25);
    assert_eq!(u32le(&data[28..32]), 2);
    assert_eq!(u32le(&data[32..36]), 1);
    assert_eq!(u32le(&data[36..40]), 2);
    // Sorting the authored slots 7/12 and 3/9 yields dense slots 0/1.
    assert_eq!(&data[44..52], &[7, 1, 0, 0, 1, 0, 1, 0]);
    // Runtime resolves even disabled layer headers against the active bank;
    // inactive cells retain their raw, otherwise-unpublished slot values.
    assert_eq!(data[52], 0);
    assert_eq!(u32le(&data[53..57]), 7);
    assert_eq!(&data[84..88], &[1, 63, 99, 0]);
    assert_eq!(pack(&options).unwrap(), 2);
    assert_eq!(project.read_output("assets.pa"), bytes);
}

#[test]
fn unpublished_scene_references_fail_and_preserve_previously_published_outputs() {
    let project = Project::new();
    let options = project.options();
    pack(&options).unwrap();
    let names = ["assets.pa", "asset_table.json", "asset_table_metadata.json", "preload.json"];
    let before: Vec<_> = names.iter().map(|n| project.read_output(n)).collect();
    for (field, value, code, fact) in [
        ("artifact_id", json!("removed"), "SCENE_GLYPH_UNAVAILABLE", "artifactId"),
        ("palette_ref", json!("suspended"), "SCENE_PALETTE_UNAVAILABLE", "paletteRef"),
    ] {
        let mut request = Project::request();
        request["layers"][0]["tiles"][0][field] = value.clone();
        project.write_request(&request);
        let error = pack(&options).unwrap_err();
        assert_eq!(error.code, code);
        assert_eq!(error.category, "STRUCTURAL");
        let mut expected = json!({"assetId":7,"layer":1,"cell":0});
        expected[fact] = value;
        assert_eq!(error.context, expected);
        assert!(error.message.contains("cell (0,0)"));
        assert_eq!(
            error.evidence_path.as_deref(),
            Some(
                project
                    .0
                    .join("assets/scene/scene-bank.pack-request.json")
                    .canonicalize()
                    .unwrap()
                    .as_path()
            )
        );
        for (name, original) in names.iter().zip(&before) {
            assert_eq!(&project.read_output(name), original);
        }
    }
    for (field, value, code, fact) in [
        ("glyph_id", json!(99), "SCENE_GLYPH_UNAVAILABLE", "glyphId"),
        ("palette_id", json!(63), "SCENE_PALETTE_UNAVAILABLE", "paletteId"),
    ] {
        let mut request = Project::request();
        request["layers"][0]["tiles"][1][field] = value.clone();
        project.write_request(&request);
        let error = pack(&options).unwrap_err();
        assert_eq!(error.code, code);
        let mut expected = json!({"assetId":7,"layer":1,"cell":1});
        expected[fact] = value;
        assert_eq!(error.context, expected);
        assert!(error.message.contains("cell (1,0)"));
        for (name, original) in names.iter().zip(&before) {
            assert_eq!(&project.read_output(name), original);
        }
    }
    let mut request = Project::request();
    request["layers"][0]["glyph_bank_uuid"] = json!("unpublished");
    project.write_request(&request);
    let error = pack(&options).unwrap_err();
    assert_eq!(error.code, "SCENE_BANK_UNAVAILABLE");
    assert_eq!(error.context, json!({"bankUuid":"unpublished","layer":1}));
    for (name, original) in names.iter().zip(&before) {
        assert_eq!(&project.read_output(name), original);
    }
    project.write_request(&Project::request());
    pack(&options).unwrap();
    for (name, original) in names.iter().zip(&before) {
        assert_eq!(&project.read_output(name), original);
    }
}

#[test]
fn scene_rejects_malformed_requests_and_only_resolves_active_cells() {
    let project = Project::new();
    let options = project.options();
    let mut malformed = Vec::new();
    let mut doc = Project::request();
    doc["layers"].as_array_mut().unwrap().pop();
    malformed.push(doc);
    let mut doc = Project::request();
    doc["layers"][0]["width"] = json!(3);
    malformed.push(doc);
    let mut doc = Project::request();
    doc["layers"][0]["tile_size"] = json!(16);
    project.write_request(&doc);
    let error = pack(&options).unwrap_err();
    assert_eq!(error.code, "SCENE_BANK_TILE_SIZE");
    assert_eq!(error.context, json!({"assetId":7}));
    let mut doc = Project::request();
    doc["format"] = json!("OTHER");
    malformed.push(doc);
    let mut doc = Project::request();
    doc["layers"][0]["tiles"][0]["glyph_id"] = json!(7);
    malformed.push(doc);
    let mut doc = Project::request();
    doc["layers"][0]["tiles"][0]["palette_id"] = json!(3);
    malformed.push(doc);
    for request in malformed {
        project.write_request(&request);
        assert_eq!(pack(&options).unwrap_err().code, "PACK_INPUT");
        assert!(!options.output.join("assets.pa").exists());
    }
    let mut request = Project::request();
    request["layers"][0]["tiles"][1] = json!({"active":false,"glyph_id":99,"palette_id":63});
    project.write_request(&request);
    assert!(pack(&options).is_ok());
    request["layers"][0]["tiles"][1]["active"] = json!(true);
    project.write_request(&request);
    assert!(pack(&options).is_err());
    fs::remove_file(project.0.join("assets/scene/scene-bank.pack-request.json")).unwrap();
    assert!(pack(&options).is_err());
}

#[test]
fn legacy_numeric_external_bank_preserves_slots_and_rejects_symbolic_cells() {
    let project = Project::new();
    let options = project.options();
    let mut request = Project::request();
    request["layers"][0].as_object_mut().unwrap().remove("glyph_bank_uuid");
    request["layers"][0]["glyph_asset_id"] = json!(999);
    request["layers"][0]["tiles"][0] =
        json!({"active":true,"glyph_id":11,"palette_id":2,"flip_x":true,"flip_y":false});
    request["layers"][0]["tiles"][1] = json!({"active":false,"glyph_id":3,"palette_id":4});
    project.write_request(&request);
    pack(&options).unwrap();
    let bytes = project.read_output("assets.pa");
    let data_offset = u64::from_le_bytes(bytes[12..20].try_into().unwrap()) as usize;
    let table: Value = serde_json::from_slice(&project.read_output("asset_table.json")).unwrap();
    let entry = table.as_array().unwrap().iter().find(|e| e["asset_id"] == 3).unwrap();
    let start = data_offset + entry["offset"].as_u64().unwrap() as usize;
    let data = &bytes[start..];
    assert_eq!(&data[0..4], b"TMAP");
    assert_eq!(u32le(&data[13..17]), 999);
    assert_eq!(&data[44..48], &[3, 2, 11, 0]);
    assert_eq!(u32le(&data[53..57]), 999);
    let original = project.read_output("assets.pa");
    for (field, code, fact) in [
        ("artifact_id", "SCENE_GLYPH_UNAVAILABLE", "artifactId"),
        ("palette_ref", "SCENE_PALETTE_UNAVAILABLE", "paletteRef"),
    ] {
        let mut bad = request.clone();
        let tile = bad["layers"][0]["tiles"][0].as_object_mut().unwrap();
        tile.remove(if field == "artifact_id" { "glyph_id" } else { "palette_id" });
        tile.insert(field.to_owned(), json!("missing"));
        project.write_request(&bad);
        let error = pack(&options).unwrap_err();
        assert_eq!(error.code, code);
        let mut expected = json!({"assetId":999,"layer":1,"cell":0});
        expected[fact] = json!("missing");
        assert_eq!(error.context, expected);
        assert_eq!(project.read_output("assets.pa"), original);
    }
}
