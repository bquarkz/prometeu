//! Audio packaging guarantees at the project-artifact boundary.
use prometeu_packer::{PackOptions, pack};
use serde_json::{Value, json};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

static NEXT: AtomicU64 = AtomicU64::new(0);
struct Project(PathBuf);
impl Project {
    fn new(family: &str, fixture: &str) -> Self {
        let root = std::env::temp_dir().join(format!(
            "prometeu-audio-pack-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        let bank = root.join("assets/audio");
        fs::create_dir_all(root.join("assets/.prometeu")).unwrap();
        fs::create_dir_all(&bank).unwrap();
        let fixtures = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/audio");
        for file in [format!("{fixture}.json"), "mono.wav".to_owned(), "stereo.wav".to_owned()] {
            fs::copy(fixtures.join(&file), bank.join(&file)).unwrap();
        }
        fs::write(root.join("assets/.prometeu/index.json"), json!({"schema_version":1,"assets":[{"asset_id":3,"asset_uuid":"bank-uuid","root":"audio","included_in_build":true}]}).to_string()).unwrap();
        let format = if family == "music_bank" { "MUSIC/bank_v1" } else { "SOUND/bank_v1" };
        fs::write(bank.join("asset.json"), json!({"schema_version":1,"asset_uuid":"bank-uuid","name":"audio","type":family,"output":{"format":format,"codec":"NONE"},"preload":{"enabled":true},"artifacts":[{"index":0,"file":format!("{fixture}.json")}]}).to_string()).unwrap();
        Self(root)
    }
    fn options(&self, limit: Option<u64>) -> PackOptions {
        PackOptions {
            project: self.0.clone(),
            output: self.0.join("build"),
            capacity: None,
            sound_decoded_byte_limit: limit,
        }
    }
    fn artifact(&self, name: &str) -> Value {
        serde_json::from_slice(&fs::read(self.0.join("build").join(name)).unwrap()).unwrap()
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn sound_decoded_limit_is_inclusive_and_reports_structured_facts() {
    let project = Project::new("sound_bank", "pcm-only");
    // 48-byte header + 8-byte name + 40-byte descriptor + 2,000 PCM bytes.
    let decoded = 2096;
    assert_eq!(pack(&project.options(Some(decoded))).unwrap(), 1);
    let before = fs::read(project.0.join("build/assets.pa")).unwrap();
    let error = pack(&project.options(Some(decoded - 1))).unwrap_err();
    assert_eq!(error.code, "SOUND_BANK_SIZE_EXCEEDED");
    assert_eq!(error.category, "STRUCTURAL");
    assert_eq!(
        error.context["assetRoot"],
        project.0.join("assets/audio").canonicalize().unwrap().to_str().unwrap()
    );
    assert_eq!(error.context["used"], decoded);
    assert_eq!(error.context["limit"], decoded - 1);
    assert_eq!(error.context["family"], "SOUND_BANK");
    assert_eq!(fs::read(project.0.join("build/assets.pa")).unwrap(), before);
}

#[test]
fn music_is_not_limited_by_sound_budget_and_metadata_matches_reference() {
    let project = Project::new("music_bank", "mixed-music");
    assert_eq!(pack(&project.options(Some(1))).unwrap(), 1);
    let table = project.artifact("asset_table.json");
    assert_eq!(table[0]["bank_type"], "MUSIC");
    assert_eq!(table[0]["decoded_size"], 6395);
    assert_eq!(table[0]["metadata"], json!({"version":1}));
    let metadata = project.artifact("asset_table_metadata.json");
    let tooling = &metadata[0]["metadata"];
    assert_eq!(tooling["version"], 1);
    assert_eq!(tooling["pcm_bytes"], 6000);
    assert_eq!(tooling["decoded_size"], 6395);
    let bytes = fs::metadata(
        Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/audio/mixed-music.mbnk"),
    )
    .unwrap()
    .len();
    assert_eq!(tooling["cartridge_bytes"], bytes);
    assert_eq!(tooling["compression_ratio"].as_f64().unwrap(), bytes as f64 / 6000.0);
}
