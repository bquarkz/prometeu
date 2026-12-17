use serde_json::Value;
use std::{
    fs,
    io::{self, Read},
    path::Path,
};

fn invalid(message: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message.into())
}

pub fn publish(
    build: &Path,
    output: &Path,
    revision: u32,
    developer: Option<&str>,
    description: Option<&str>,
    cover_path: Option<&Path>,
) -> io::Result<()> {
    let build = build.canonicalize()?;
    protect_inputs(&build, output, cover_path)?;
    let _guard = prometeu_packer::acquire_output_guard(&build, &build)
        .map_err(|e| io::Error::other(e.message))?;
    protect_inputs(&build, output, cover_path)?;
    let manifest = fs::read(build.join("manifest.json"))?;
    check_generation(&build, &manifest)?;
    let cover = cover_path.map(fs::read).transpose()?;
    let collection = match (developer, description, &cover) {
        (Some(developer), Some(description), Some(cover)) => {
            Some(prometeu_hal::pgc_writer::Collection { developer, description, cover_rgb: cover })
        }
        (None, None, None) => None,
        _ => return Err(io::Error::other("incomplete collection metadata")),
    };
    prometeu_hal::pgc_writer::publish_with_manifest(&build, output, revision, collection, manifest)
}

fn protect_inputs(build: &Path, output: &Path, cover_path: Option<&Path>) -> io::Result<()> {
    for name in [
        "manifest.json",
        "program.pbx",
        "assets.pa",
        "asset_table.json",
        "preload.json",
        "asset_table_metadata.json",
    ]
    .into_iter()
    .chain(prometeu_packer::RESERVED_OUTPUT_NAMES.iter().copied())
    {
        prometeu_hal::pgc_writer::protect_input(output, &build.join(name))?;
    }
    if let Some(path) = cover_path {
        prometeu_hal::pgc_writer::protect_input(output, path)?;
    }
    Ok(())
}

fn check_generation(build: &Path, manifest_bytes: &[u8]) -> io::Result<()> {
    let manifest: Value = serde_json::from_slice(manifest_bytes)?;
    let sidecars = ["asset_table.json", "preload.json", "asset_table_metadata.json"];
    let mut managed = false;
    let mut count = 0;
    for name in sidecars {
        match fs::symlink_metadata(build.join(name)) {
            Ok(_) => {
                managed = true;
                count += 1;
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(e),
        }
    }
    let fingerprint = manifest.get("assets_pa_sha256");
    if !managed && fingerprint.is_none() {
        return Ok(());
    }
    if !fingerprint.and_then(Value::as_str).is_some_and(|s| {
        s.len() == 64 && s.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    }) {
        return Err(invalid("missing or invalid assets_pa_sha256; prepare the cartridge again"));
    }
    if managed && count != sidecars.len() {
        return Err(invalid("incomplete asset sidecars; repack and prepare the cartridge again"));
    }
    let mut file = fs::File::open(build.join("assets.pa"))?;
    let mut prelude_bytes = [0; prometeu_hal::cartridge::ASSETS_PA_PRELUDE_SIZE];
    file.read_exact(&mut prelude_bytes)?;
    let prelude = prometeu_hal::cartridge::AssetsPackPrelude::from_bytes(&prelude_bytes)
        .ok_or_else(|| invalid("invalid assets.pa prelude"))?;
    if prelude.magic != prometeu_hal::cartridge::ASSETS_PA_MAGIC
        || prelude.schema_version != prometeu_hal::cartridge::ASSETS_PA_SCHEMA_VERSION
        || prelude.payload_offset != prelude_bytes.len() as u64 + u64::from(prelude.header_len)
        || prelude.payload_offset > file.metadata()?.len()
    {
        return Err(invalid("invalid assets.pa header"));
    }
    let mut header_bytes = Vec::new();
    file.take(u64::from(prelude.header_len)).read_to_end(&mut header_bytes)?;
    let header: Value = serde_json::from_slice(&header_bytes)?;
    for (name, field) in [("asset_table.json", "asset_table"), ("preload.json", "preload")] {
        let value = manifest.get(field).filter(|v| v.is_array());
        let sidecar = if managed {
            Some(serde_json::from_slice::<Value>(&fs::read(build.join(name))?)?)
        } else {
            None
        };
        if value.is_none()
            || header.get(field) != value
            || sidecar.as_ref().is_some_and(|s| Some(s) != value)
        {
            return Err(invalid(format!(
                "{name} does not match manifest.json and assets.pa; prepare the cartridge again"
            )));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use sha2::{Digest, Sha256};
    use std::sync::atomic::{AtomicU64, Ordering};
    static NEXT: AtomicU64 = AtomicU64::new(0);

    fn setup() -> std::path::PathBuf {
        let root = std::env::temp_dir().join(format!(
            "ship-protection-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&root).unwrap();
        let fixtures =
            Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../test-cartridges/stress-console");
        for name in ["assets.pa", "program.pbx"] {
            fs::copy(fixtures.join(name), root.join(name)).unwrap();
        }
        let bytes = fs::read(root.join("assets.pa")).unwrap();
        let length = u32::from_le_bytes(bytes[8..12].try_into().unwrap()) as usize;
        let header: Value = serde_json::from_slice(&bytes[32..32 + length]).unwrap();
        for (name, field) in [("asset_table.json", "asset_table"), ("preload.json", "preload")] {
            fs::write(root.join(name), header[field].to_string()).unwrap();
        }
        fs::write(root.join("asset_table_metadata.json"), "[]").unwrap();
        fs::write(root.join("manifest.json"), serde_json::json!({"magic":"PMTU", "cartridge_version":2, "app_id":"00000000-0000-4000-8000-000000000001", "identity_sha256":"0".repeat(64), "assets_pa_sha256":format!("{:x}", Sha256::digest(&bytes)), "title":"Test", "app_version":"1", "app_mode":"Game", "asset_table":header["asset_table"], "preload":header["preload"]}).to_string()).unwrap();
        root
    }

    #[test]
    fn managed_generation_and_protected_inputs() {
        let root = setup();
        let output = root.join("game.pgc");
        publish(&root, &output, 1, None, None, None).unwrap();
        let before = fs::read(&output).unwrap();
        publish(&root, &output, 1, None, None, None).unwrap();
        assert_eq!(fs::read(&output).unwrap(), before);
        for name in [
            "manifest.json",
            "program.pbx",
            "assets.pa",
            "asset_table.json",
            "preload.json",
            ".prometeu-packer-lock",
        ] {
            let path = root.join(name);
            let contents = fs::read(&path).unwrap();
            assert!(publish(&root, &path, 1, None, None, None).is_err());
            assert_eq!(fs::read(path).unwrap(), contents);
        }
        let cover = root.join("cover.rgb");
        let cover_bytes = vec![0u8; 192 * 256 * 3];
        fs::write(&cover, &cover_bytes).unwrap();
        assert!(publish(&root, &cover, 1, Some("dev"), Some("description"), Some(&cover)).is_err());
        assert_eq!(fs::read(&cover).unwrap(), cover_bytes);
        let manifest_path = root.join("manifest.json");
        let table_path = root.join("asset_table.json");
        let manifest_before = fs::read(&manifest_path).unwrap();
        let table_before = fs::read(&table_path).unwrap();
        let mut manifest: Value = serde_json::from_slice(&manifest_before).unwrap();
        let mut table: Value = serde_json::from_slice(&table_before).unwrap();
        table.as_array_mut().unwrap().push(serde_json::json!({"asset_id": 999}));
        manifest["asset_table"] = table.clone();
        fs::write(&manifest_path, manifest.to_string()).unwrap();
        fs::write(&table_path, table.to_string()).unwrap();
        assert!(
            publish(&root, &output, 1, None, None, None)
                .unwrap_err()
                .to_string()
                .contains("asset_table.json")
        );
        assert_eq!(fs::read(&output).unwrap(), before);
        fs::write(&manifest_path, manifest_before).unwrap();
        fs::write(&table_path, table_before).unwrap();
        fs::write(root.join("preload.json"), "[{}]").unwrap();
        assert!(publish(&root, &output, 1, None, None, None).is_err());
        assert_eq!(fs::read(&output).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn standalone_without_sidecars_is_supported() {
        let root = setup();
        fs::remove_file(root.join("preload.json")).unwrap();
        fs::remove_file(root.join("asset_table.json")).unwrap();
        fs::remove_file(root.join("asset_table_metadata.json")).unwrap();
        let path = root.join("manifest.json");
        let mut manifest: Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        manifest.as_object_mut().unwrap().remove("assets_pa_sha256");
        fs::write(path, manifest.to_string()).unwrap();
        publish(&root, &root.join("game.pgc"), 1, None, None, None).unwrap();
        publish(&root, &root.join("game.pgc"), 1, None, None, None).unwrap();
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn identity_detects_payload_changes_and_cannot_be_downgraded_by_partial_sidecars() {
        let root = setup();
        fs::write(root.join("prometeu.json"), serde_json::json!({"manifest_version":2,"app_id":"00000000-0000-4000-8000-000000000001","identity_sha256":"0".repeat(64)}).to_string()).unwrap();
        let output = root.join("game.pgc");
        publish(&root, &output, 1, None, None, None).unwrap();
        let before = fs::read(&output).unwrap();
        let manifest_path = root.join("manifest.json");
        let original_manifest = fs::read(&manifest_path).unwrap();
        for value in
            [serde_json::Value::Null, serde_json::json!("A".repeat(64)), serde_json::json!("bad")]
        {
            let mut manifest: Value = serde_json::from_slice(&original_manifest).unwrap();
            manifest["assets_pa_sha256"] = value;
            fs::write(&manifest_path, manifest.to_string()).unwrap();
            assert!(publish(&root, &output, 1, None, None, None).is_err());
            assert_eq!(fs::read(&output).unwrap(), before);
        }
        let mut manifest: Value = serde_json::from_slice(&original_manifest).unwrap();
        manifest.as_object_mut().unwrap().remove("assets_pa_sha256");
        fs::write(&manifest_path, manifest.to_string()).unwrap();
        assert!(publish(&root, &output, 1, None, None, None).is_err());
        fs::write(&manifest_path, &original_manifest).unwrap();
        let sidecar = root.join("preload.json");
        let contents = fs::read(&sidecar).unwrap();
        fs::remove_file(&sidecar).unwrap();
        assert!(publish(&root, &output, 1, None, None, None).is_err());
        fs::write(&sidecar, contents).unwrap();
        for name in ["asset_table.json", "preload.json", "asset_table_metadata.json"] {
            fs::remove_file(root.join(name)).unwrap();
        }
        publish(&root, &output, 1, None, None, None).unwrap();
        let manifest: Value = serde_json::from_slice(&original_manifest).unwrap();
        fs::write(root.join("asset_table.json"), manifest["asset_table"].to_string()).unwrap();
        fs::write(root.join("preload.json"), manifest["preload"].to_string()).unwrap();
        fs::write(root.join("asset_table_metadata.json"), "[]").unwrap();
        let asset_path = root.join("assets.pa");
        let mut asset = fs::read(&asset_path).unwrap();
        *asset.last_mut().unwrap() ^= 1;
        fs::write(&asset_path, asset).unwrap();
        assert!(
            publish(&root, &output, 1, None, None, None)
                .unwrap_err()
                .to_string()
                .contains("fingerprint mismatch")
        );
        assert_eq!(fs::read(&output).unwrap(), before);
        crate::prepare_cartridge::prepare(&root, &root, "T", "1", "Game", &[]).unwrap();
        publish(&root, &output, 1, None, None, None).unwrap();
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn ship_recovers_pending_publication_before_reading() {
        let root = setup();
        let journal = root.join(".prometeu-packer-pending");
        fs::create_dir(&journal).unwrap();
        fs::write(journal.join("owner"), b"prometeu-packer-v1").unwrap();
        fs::write(journal.join("presence"), b"1111").unwrap();
        for name in ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"] {
            fs::copy(root.join(name), journal.join(format!("previous-{name}"))).unwrap();
            fs::write(root.join(name), b"interrupted").unwrap();
        }
        publish(&root, &root.join("game.pgc"), 1, None, None, None).unwrap();
        assert!(!journal.exists());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn reserved_destination_rejection_precedes_recovery() {
        let root = setup();
        let pending = root.join(".prometeu-packer-preparing");
        fs::create_dir(&pending).unwrap();
        fs::write(pending.join("owner"), b"prometeu").unwrap();
        let before = fs::read(root.join("assets.pa")).unwrap();
        let error = publish(&root, &pending, 1, None, None, None).unwrap_err();
        assert!(error.to_string().contains("aliases input"));
        assert_eq!(fs::read(pending.join("owner")).unwrap(), b"prometeu");
        assert_eq!(fs::read(root.join("assets.pa")).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn ship_waits_for_packer_guard() {
        let root = setup();
        let guard = prometeu_packer::acquire_output_guard(&root, &root).unwrap();
        let (tx, rx) = std::sync::mpsc::channel();
        let other = root.clone();
        let worker = std::thread::spawn(move || {
            tx.send(publish(&other, &other.join("game.pgc"), 1, None, None, None)).unwrap();
        });
        assert!(rx.recv_timeout(std::time::Duration::from_millis(100)).is_err());
        drop(guard);
        rx.recv_timeout(std::time::Duration::from_secs(10)).unwrap().unwrap();
        worker.join().unwrap();
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn repack_requires_repreparing_manifest() {
        fn copy_tree(from: &Path, to: &Path) {
            fs::create_dir_all(to).unwrap();
            for entry in fs::read_dir(from).unwrap() {
                let entry = entry.unwrap();
                if entry.file_type().unwrap().is_dir() {
                    copy_tree(&entry.path(), &to.join(entry.file_name()));
                } else {
                    fs::copy(entry.path(), to.join(entry.file_name())).unwrap();
                }
            }
        }
        let root = std::env::temp_dir().join(format!(
            "ship-repack-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&root).unwrap();
        let assets = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../../studio/test-projects/beacon-workshop/assets");
        copy_tree(&assets, &root.join("assets"));
        fs::write(root.join("prometeu.json"), serde_json::json!({"manifest_version":2,"app_id":"00000000-0000-4000-8000-000000000001","identity_sha256":"0".repeat(64)}).to_string()).unwrap();
        let build = root.join("build");
        let options = prometeu_packer::PackOptions {
            project: root.clone(),
            output: build.clone(),
            capacity: None,
            sound_decoded_byte_limit: None,
        };
        assert_eq!(prometeu_packer::pack(&options).unwrap(), 3);
        let program = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-cartridges/stress-console/program.pbx");
        fs::copy(program, build.join("program.pbx")).unwrap();
        crate::prepare_cartridge::prepare(&root, &build, "T", "1", "Game", &[]).unwrap();
        let output = root.join("game.pgc");
        publish(&build, &output, 1, None, None, None).unwrap();
        let before = fs::read(&output).unwrap();
        let names = [
            "manifest.json",
            "program.pbx",
            "assets.pa",
            "asset_table.json",
            "preload.json",
            "asset_table_metadata.json",
        ];
        let inputs: Vec<_> = names.iter().map(|name| fs::read(build.join(name)).unwrap()).collect();
        for name in prometeu_packer::RESERVED_OUTPUT_NAMES {
            if *name == ".prometeu-packer-lock" {
                continue;
            }
            let reserved = build.join(name);
            assert!(!reserved.exists());
            let error = publish(&build, &reserved, 1, None, None, None).unwrap_err();
            assert!(error.to_string().contains("aliases input"));
            assert!(!reserved.exists());
            assert_eq!(fs::read(&output).unwrap(), before);
            for (file, bytes) in names.iter().zip(&inputs) {
                assert_eq!(&fs::read(build.join(file)).unwrap(), bytes);
            }
        }
        assert_eq!(prometeu_packer::pack(&options).unwrap(), 3);
        crate::prepare_cartridge::prepare(&root, &build, "T", "1", "Game", &[]).unwrap();
        publish(&build, &output, 1, None, None, None).unwrap();
        assert_eq!(fs::read(&output).unwrap(), before);
        fs::write(
            root.join("assets/.prometeu/index.json"),
            serde_json::json!({"schema_version":1,"assets":[]}).to_string(),
        )
        .unwrap();
        assert_eq!(prometeu_packer::pack(&options).unwrap(), 0);
        assert!(
            publish(&build, &output, 1, None, None, None)
                .unwrap_err()
                .to_string()
                .contains("asset_table.json")
        );
        assert_eq!(fs::read(&output).unwrap(), before);
        crate::prepare_cartridge::prepare(&root, &build, "T", "1", "Game", &[]).unwrap();
        publish(&build, &output, 1, None, None, None).unwrap();
        assert_ne!(fs::read(&output).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }
}
