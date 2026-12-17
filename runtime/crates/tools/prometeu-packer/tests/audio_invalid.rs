//! Audio input validation through the native packer, with no frontend or Studio.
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
    fn new() -> Self {
        let root = std::env::temp_dir().join(format!(
            "prometeu-audio-invalid-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        let bank = root.join("assets/audio");
        fs::create_dir_all(root.join("assets/.prometeu")).unwrap();
        fs::create_dir_all(&bank).unwrap();
        let fixtures = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/audio");
        fs::copy(fixtures.join("mono.wav"), bank.join("mono.wav")).unwrap();
        fs::write(root.join("assets/.prometeu/index.json"), json!({"schema_version":1,"assets":[{"asset_id":3,"asset_uuid":"bank-uuid","root":"audio","included_in_build":true}]}).to_string()).unwrap();
        fs::write(bank.join("asset.json"), json!({"schema_version":1,"asset_uuid":"bank-uuid","name":"audio","type":"sound_bank","output":{"format":"SOUND/bank_v1","codec":"NONE"},"preload":{"enabled":true},"artifacts":[{"index":0,"file":"bank.json"}]}).to_string()).unwrap();
        let p = Self(root);
        p.composition(json!({"name":"audio","samples":[{"file":"mono.wav"}]}));
        p
    }
    fn options(&self) -> PackOptions {
        PackOptions {
            project: self.0.clone(),
            output: self.0.join("build"),
            capacity: None,
            sound_decoded_byte_limit: None,
        }
    }
    fn composition(&self, value: Value) {
        fs::write(self.0.join("assets/audio/bank.json"), value.to_string()).unwrap();
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn malformed_audio_compositions_and_missing_files_leave_existing_output_untouched() {
    let project = Project::new();
    let options = project.options();
    assert_eq!(pack(&options).unwrap(), 1);
    let output = options.output.join("assets.pa");
    let before = fs::read(&output).unwrap();
    let cases = [
        json!({"samples":[{"file":"missing.wav"}]}),
        json!({"samples":[{"file":"../mono.wav"}]}),
        json!({"samples":[{"file":"mono.wav","codec":"unknown"}]}),
        json!({"samples":[{"file":"mono.wav","loop_start":0,"loop_end":1001}]}),
        json!({"samples":[{"file":"mono.wav","loop_start":0}]}),
        json!({"samples":[{"file":"mono.wav","default_pitch":"bad"}]}),
        json!({"samples":[]}),
        json!({"samples":"not an array"}),
    ];
    for value in cases {
        project.composition(value.clone());
        let failure = pack(&options).unwrap_err();
        assert_eq!(failure.code, "PACK_INPUT", "{value}");
        assert_eq!(fs::read(&output).unwrap(), before, "{value}");
    }
    fs::write(project.0.join("assets/audio/bank.json"), b"{broken json").unwrap();
    assert!(pack(&options).is_err());
    project.composition(json!({"samples":[{"file":"mono.wav"}]}));
    fs::write(project.0.join("assets/audio/mono.wav"), b"not WAV").unwrap();
    assert!(pack(&options).is_err());
    assert_eq!(fs::read(output).unwrap(), before);
}

#[test]
fn duplicate_sound_identities_and_names_are_rejected_even_when_excluded() {
    let project = Project::new();
    let options = project.options();
    let cases = [
        json!({"samples":[{"file":"mono.wav","sample_id":"one"},{"file":"mono.wav","sample_id":"one"}]}),
        json!({"samples":[{"file":"mono.wav","sample_id":"one","public_name":"same"},{"file":"mono.wav","sample_id":"two","public_name":"same"}]}),
        json!({"samples":[{"file":"mono.wav","sample_id":"one"},{"file":"mono.wav","sample_id":"one","included":false}]}),
        json!({"samples":[{"file":"mono.wav","sample_id":"one","public_name":"bad name"}]}),
        json!({"samples":[{"file":"mono.wav","sample_id":"one","included":"false"}]}),
    ];
    for value in cases {
        project.composition(value.clone());
        assert_eq!(pack(&options).unwrap_err().code, "PACK_INPUT", "{value}");
        assert!(!options.output.join("assets.pa").exists());
    }
}

#[test]
fn source_id_resolves_project_library_and_rejects_bad_or_missing_references() {
    let project = Project::new();
    let options = project.options();
    let id = "11b581aa-329d-461b-b193-1883769afe6b";
    fs::create_dir_all(project.0.join("assets/.library/wav")).unwrap();
    fs::create_dir_all(project.0.join("sources")).unwrap();
    fs::copy(project.0.join("assets/audio/mono.wav"), project.0.join("sources/snare.wav")).unwrap();
    let catalog = project.0.join(format!("assets/.library/wav/{id}.json"));
    fs::write(&catalog, json!({"id":id,"path":"sources/snare.wav"}).to_string()).unwrap();
    project.composition(json!({"samples":[{"source_id":id}]}));
    assert_eq!(pack(&options).unwrap(), 1);
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    for invalid in [
        json!({"id":id,"path":"../escape.wav"}),
        json!({"id":"other","path":"sources/snare.wav"}),
        json!({"id":id,"path":"sources/missing.wav"}),
    ] {
        fs::write(&catalog, invalid.to_string()).unwrap();
        assert!(pack(&options).is_err());
        assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::symlink;
        fs::write(&catalog, json!({"id":id,"path":"sources/snare.wav"}).to_string()).unwrap();
        let internal_catalog = project.0.join("assets/catalog.json");
        fs::rename(&catalog, &internal_catalog).unwrap();
        symlink(&internal_catalog, &catalog).unwrap();
        assert_eq!(pack(&options).unwrap(), 1);
        fs::remove_file(&catalog).unwrap();
        let external_catalog = project.0.join("external-catalog.json");
        fs::copy(&internal_catalog, &external_catalog).unwrap();
        symlink(&external_catalog, &catalog).unwrap();
        assert!(pack(&options).is_err());
        fs::remove_file(&catalog).unwrap();
        symlink(&internal_catalog, &catalog).unwrap();
        let source = project.0.join("sources/snare.wav");
        let internal_source = project.0.join("sources/internal.wav");
        fs::rename(&source, &internal_source).unwrap();
        symlink(&internal_source, &source).unwrap();
        assert_eq!(pack(&options).unwrap(), 1);
        fs::remove_file(&source).unwrap();
        let outside = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/audio/mono.wav");
        symlink(outside, source).unwrap();
        assert!(pack(&options).is_err());
        assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);

        project.composition(json!({"samples":[{"file":"mono.wav"}]}));
        let payload = project.0.join("assets/audio/mono.wav");
        let internal = project.0.join("assets/audio/alternate.wav");
        fs::rename(&payload, &internal).unwrap();
        symlink(&internal, &payload).unwrap();
        assert_eq!(pack(&options).unwrap(), 1);
        fs::remove_file(&payload).unwrap();
        symlink(&internal_source, &payload).unwrap();
        assert!(pack(&options).is_err());
    }
}
