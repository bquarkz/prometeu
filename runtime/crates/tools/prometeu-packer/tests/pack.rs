use prometeu_packer::{Capacity, PackOptions, acquire_output_guard, pack};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeMap,
    fs,
    path::{Path, PathBuf},
};

struct Project(PathBuf);
impl Project {
    fn new() -> Self {
        static NEXT: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let path = std::env::temp_dir().join(format!(
            "prometeu-pack-test-{}-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir(&path).unwrap();
        Self(path)
    }
    fn options(&self) -> PackOptions {
        PackOptions {
            project: self.0.clone(),
            output: self.0.join("build"),
            capacity: None,
            sound_decoded_byte_limit: None,
        }
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
fn copy_tree(from: &Path, to: &Path) {
    fs::create_dir_all(to).unwrap();
    for item in fs::read_dir(from).unwrap() {
        let item = item.unwrap();
        if item.file_type().unwrap().is_dir() {
            copy_tree(&item.path(), &to.join(item.file_name()));
        } else {
            fs::copy(item.path(), to.join(item.file_name())).unwrap();
        }
    }
}
fn beacon() -> Project {
    let project = Project::new();
    let source = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../../../studio/test-projects/beacon-workshop/assets");
    copy_tree(&source, &project.0.join("assets"));
    project
}
#[test]
fn pack_recovers_incomplete_publication() {
    let project = beacon();
    let options = project.options();
    pack(&options).unwrap();
    let names = ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"];
    let before: Vec<_> =
        names.iter().map(|name| fs::read(options.output.join(name)).unwrap()).collect();
    for (state, owner) in [
        (".prometeu-packer-preparing", None),
        (".prometeu-packer-preparing", Some(&b"prometeu"[..])),
        (".prometeu-packer-finished", None),
    ] {
        let journal = options.output.join(state);
        fs::create_dir(&journal).unwrap();
        if let Some(owner) = owner {
            fs::write(journal.join("owner"), owner).unwrap();
        }
        drop(acquire_output_guard(&project.0, &options.output).unwrap());
        assert!(!journal.exists());
        for (name, bytes) in names.iter().zip(&before) {
            assert_eq!(&fs::read(options.output.join(name)).unwrap(), bytes);
        }
        assert_eq!(pack(&options).unwrap(), 3);
        for (name, bytes) in names.iter().zip(&before) {
            assert_eq!(&fs::read(options.output.join(name)).unwrap(), bytes);
        }
    }
}
#[test]
fn real_assets_match_the_java_reference_and_are_deterministic() {
    let project = beacon();
    let options = project.options();
    assert_eq!(pack(&options).unwrap(), 3);
    let bytes = fs::read(options.output.join("assets.pa")).unwrap();
    assert_eq!(
        format!("{:x}", Sha256::digest(&bytes)),
        "5879d4511e5280f0daf3d6442be260306b8cfd14b92d5a39a08edbfd3210a6ff"
    );
    let table: Value =
        serde_json::from_slice(&fs::read(options.output.join("asset_table.json")).unwrap())
            .unwrap();
    assert_eq!(table.as_array().unwrap().len(), 3);
    assert_eq!(pack(&options).unwrap(), 3);
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), bytes);
}
#[test]
fn duplicate_registry_identifiers_and_missing_references_fail_before_publication() {
    let project = beacon();
    let options = project.options();
    pack(&options).unwrap();
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    let index = project.0.join("assets/.prometeu/index.json");
    let mut registry: Value = serde_json::from_slice(&fs::read(&index).unwrap()).unwrap();
    registry["assets"][1]["asset_id"] = registry["assets"][0]["asset_id"].clone();
    fs::write(&index, serde_json::to_vec(&registry).unwrap()).unwrap();
    assert_eq!(pack(&options).unwrap_err().code, "PACK_INPUT");
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
    registry["assets"][1]["asset_id"] = json!(2);
    registry["assets"][1]["root"] = json!("missing");
    fs::write(index, serde_json::to_vec(&registry).unwrap()).unwrap();
    assert_eq!(pack(&options).unwrap_err().code, "PACK_INPUT");
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
}
#[test]
fn capacity_rejection_exposes_identity_and_references() {
    let project = beacon();
    let mut options = project.options();
    let index = project.0.join("assets/workshop/asset.json");
    let mut asset: Value = serde_json::from_slice(&fs::read(&index).unwrap()).unwrap();
    asset["preload"]["enabled"] = json!(true);
    fs::write(index, serde_json::to_vec(&asset).unwrap()).unwrap();
    options.capacity = Some(Capacity {
        profile_id: "test".into(),
        executable_sha256: "a".repeat(64),
        limits: BTreeMap::new(),
    });
    let failure = pack(&options).unwrap_err();
    assert_eq!(failure.code, "PRELOAD_CAPACITY_UNKNOWN");
    assert_eq!(failure.context["profileId"], "test");
    assert_eq!(failure.context["assetIds"], json!([1, 4]));
    assert_eq!(failure.context["slots"], json!([0, 1]));
    assert!(!options.output.join("assets.pa").exists());
}

#[test]
fn malformed_output_destination_does_not_replace_previous_pack() {
    let project = beacon();
    let options = project.options();
    pack(&options).unwrap();
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    let metadata = options.output.join("asset_table_metadata.json");
    fs::remove_file(&metadata).unwrap();
    fs::create_dir(&metadata).unwrap();
    assert_eq!(pack(&options).unwrap_err().code, "PACK_OUTPUT");
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
}

#[test]
fn registry_paths_normalize_within_assets_but_cannot_escape() {
    let project = beacon();
    let options = project.options();
    let index = project.0.join("assets/.prometeu/index.json");
    let mut registry: Value = serde_json::from_slice(&fs::read(&index).unwrap()).unwrap();
    registry["assets"][0]["root"] = json!(" other/../workshop ");
    fs::write(&index, serde_json::to_vec(&registry).unwrap()).unwrap();
    assert_eq!(pack(&options).unwrap(), 3);
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    registry["assets"][0]["root"] = json!("../outside");
    fs::write(index, serde_json::to_vec(&registry).unwrap()).unwrap();
    assert_eq!(pack(&options).unwrap_err().code, "PACK_INPUT");
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
}

#[cfg(unix)]
#[test]
fn metadata_symlinks_cannot_escape_and_preserve_published_output() {
    use std::os::unix::fs::symlink;
    for relative in [
        ".prometeu/index.json",
        "workshop/asset.json",
        "workshop/glyph-material.json",
        "room/scene-bank.pack-request.json",
    ] {
        let project = beacon();
        let options = project.options();
        pack(&options).unwrap();
        let names = ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"];
        let before: Vec<_> =
            names.iter().map(|n| fs::read(options.output.join(n)).unwrap()).collect();
        let path = project.0.join("assets").join(relative);
        let external = project.0.join("external.json");
        fs::copy(&path, &external).unwrap();
        fs::remove_file(&path).unwrap();
        symlink(&external, &path).unwrap();
        assert!(pack(&options).is_err(), "accepted {relative}");
        for (name, bytes) in names.iter().zip(before) {
            assert_eq!(fs::read(options.output.join(name)).unwrap(), bytes);
        }
    }
}

#[cfg(unix)]
#[test]
fn dangling_optional_paths_fail_and_internal_metadata_links_work() {
    use std::os::unix::fs::symlink;
    for relative in ["assets", "assets/.prometeu", "assets/.prometeu/index.json"] {
        let project = beacon();
        let options = project.options();
        pack(&options).unwrap();
        let names = ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"];
        let before: Vec<_> =
            names.iter().map(|n| fs::read(options.output.join(n)).unwrap()).collect();
        let path = project.0.join(relative);
        let moved = project.0.join("moved");
        fs::rename(&path, &moved).unwrap();
        symlink(project.0.join("missing"), &path).unwrap();
        assert!(pack(&options).is_err(), "accepted dangling {relative}");
        for (name, bytes) in names.iter().zip(before) {
            assert_eq!(fs::read(options.output.join(name)).unwrap(), bytes);
        }
    }
    let project = beacon();
    let registry = project.0.join("assets/.prometeu/index.json");
    fs::rename(&registry, project.0.join("assets/index-copy.json")).unwrap();
    symlink("../index-copy.json", &registry).unwrap();
    assert_eq!(pack(&project.options()).unwrap(), 3);

    let project = beacon();
    let options = project.options();
    pack(&options).unwrap();
    let before = fs::read(options.output.join("assets.pa")).unwrap();
    let directory = project.0.join("assets/.prometeu");
    fs::rename(&directory, project.0.join("external-registry")).unwrap();
    symlink(project.0.join("external-registry"), &directory).unwrap();
    assert!(pack(&options).is_err());
    assert_eq!(fs::read(options.output.join("assets.pa")).unwrap(), before);
}
