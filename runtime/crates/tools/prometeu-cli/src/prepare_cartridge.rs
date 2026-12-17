//! Materialize the existing directory-cartridge manifest from project inputs.
use prometeu_hal::title_identity::{AppId, IdentityDigest};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{collections::HashSet, fs, io, path::Path};

fn read_array<T>(
    root: &Path,
    out: &Path,
    name: &str,
    parse: impl Fn(Value) -> Result<T, serde_json::Error>,
) -> io::Result<(Value, Vec<T>)> {
    let path = out.join(name);
    match fs::symlink_metadata(&path) {
        Ok(_) => {}
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok((json!([]), Vec::new())),
        Err(e) => return Err(io::Error::new(e.kind(), format!("{name}: {e}"))),
    }
    let resolved =
        path.canonicalize().map_err(|e| io::Error::new(e.kind(), format!("{name}: {e}")))?;
    if !resolved.starts_with(root) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            format!("{name}: artifact escapes project"),
        ));
    }
    let bytes = fs::read(resolved).map_err(|e| io::Error::new(e.kind(), format!("{name}: {e}")))?;
    let value: Value = serde_json::from_slice(&bytes)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, format!("{name}: {e}")))?;
    let entries = value.as_array().ok_or_else(|| {
        io::Error::new(io::ErrorKind::InvalidData, format!("{name}: expected an array"))
    })?;
    let mut typed = Vec::with_capacity(entries.len());
    for (index, entry) in entries.iter().enumerate() {
        if !entry.is_object() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("{name}[{index}]: expected an object"),
            ));
        }
        typed.push(parse(entry.clone()).map_err(|e| {
            io::Error::new(io::ErrorKind::InvalidData, format!("{name}[{index}]: {e}"))
        })?);
    }
    Ok((value, typed))
}

pub fn prepare(
    project: &Path,
    output: &Path,
    title: &str,
    version: &str,
    mode: &str,
    capabilities: &[String],
) -> io::Result<()> {
    let bad = |message: &str| io::Error::new(io::ErrorKind::InvalidInput, message.to_owned());
    let root = project.canonicalize()?;
    let out = if output.is_absolute() { output.to_path_buf() } else { root.join(output) };
    let mut existing = out.as_path();
    while !existing.exists() {
        existing = existing.parent().ok_or_else(|| bad("invalid output directory"))?;
    }
    if !existing.canonicalize()?.starts_with(&root) {
        return Err(bad("output escapes project"));
    }
    let project_file = root.join("prometeu.json");
    if !project_file.canonicalize()?.starts_with(&root) {
        return Err(bad("project manifest escapes project"));
    }
    let project: Value = serde_json::from_slice(&fs::read(project_file)?)?;
    if project["manifest_version"].as_i64() != Some(2) {
        return Err(bad("unsupported project manifest_version"));
    }
    let app_id = project["app_id"].as_str().ok_or_else(|| bad("missing app_id"))?;
    app_id.parse::<AppId>().map_err(bad)?;
    let identity =
        project["identity_sha256"].as_str().ok_or_else(|| bad("missing identity_sha256"))?;
    identity.parse::<IdentityDigest>().map_err(bad)?;
    let slots = match project.get("memcard_slots") {
        None => None,
        Some(v) => Some(
            v.as_u64()
                .filter(|x| (1..=64).contains(x))
                .ok_or_else(|| bad("memcard_slots must be an integer in 1..64"))?,
        ),
    };
    let title = title.trim_matches(|c: char| c <= '\u{20}');
    let version = version.trim_matches(|c: char| c <= '\u{20}');
    if title.is_empty() || version.is_empty() {
        return Err(bad("title and app version must not be blank"));
    }
    for capability in capabilities {
        serde_json::from_value::<prometeu_hal::cartridge::Capability>(json!(capability))
            .map_err(|_| bad("unsupported capability"))?;
    }
    if slots.is_some() != capabilities.iter().any(|c| c == "memcard" || c == "all") {
        return Err(bad("memcard_slots and compiled memcard capability must be declared together"));
    }
    if !["Game", "Shell"].contains(&mode) {
        return Err(bad("invalid app_mode"));
    }
    let mut seen = HashSet::new();
    let capabilities: Vec<_> = capabilities.iter().filter(|c| seen.insert(c.as_str())).collect();
    // Keep the publication lock until the manifest has been written so its inputs
    // all come from the same recovered generation.
    let _publication = prometeu_packer::acquire_output_guard(&root, &out)
        .map_err(|e| io::Error::other(e.message))?;
    let (assets, typed_assets) = read_array(
        &root,
        &out,
        "asset_table.json",
        serde_json::from_value::<prometeu_hal::asset::AssetEntry>,
    )?;
    let (preload, typed_preload) = read_array(
        &root,
        &out,
        "preload.json",
        serde_json::from_value::<prometeu_hal::asset::PreloadEntry>,
    )?;
    let mut claimed = HashSet::new();
    for (index, item) in typed_preload.iter().enumerate() {
        let asset =
            typed_assets.iter().find(|asset| asset.asset_id == item.asset_id).ok_or_else(|| {
                bad(&format!(
                    "preload.json[{index}]: asset {} not found in asset_table.json",
                    item.asset_id
                ))
            })?;
        if !claimed.insert((asset.bank_type, item.slot)) {
            return Err(bad(&format!(
                "preload.json[{index}]: slot {} already claimed for {:?}",
                item.slot, asset.bank_type
            )));
        }
    }
    let mut manifest = json!({"magic":"PMTU", "cartridge_version":2, "app_id":app_id, "identity_sha256":identity, "title":title, "app_version":version, "app_mode":mode, "capabilities":capabilities, "asset_table":assets, "preload":preload});
    let asset_path = out.join("assets.pa");
    match fs::symlink_metadata(&asset_path) {
        Ok(_) => {
            let resolved = asset_path
                .canonicalize()
                .map_err(|e| io::Error::new(e.kind(), format!("assets.pa: {e}")))?;
            if !resolved.starts_with(&root) {
                return Err(bad("assets.pa escapes project"));
            }
            let mut file = fs::File::open(resolved)?;
            let mut hash = Sha256::new();
            let mut buffer = [0; 16384];
            loop {
                let count = io::Read::read(&mut file, &mut buffer)?;
                if count == 0 {
                    break;
                }
                hash.update(&buffer[..count]);
            }
            manifest["assets_pa_sha256"] = json!(format!("{:x}", hash.finalize()));
        }
        Err(e) if e.kind() == io::ErrorKind::NotFound => {}
        Err(e) => return Err(e),
    }
    if let Some(slots) = slots {
        manifest["memcard_slots"] = json!(slots);
    }
    let bytes = serde_json::to_vec_pretty(&manifest)?;
    fs::create_dir_all(&out)?;
    if !out.canonicalize()?.starts_with(&root) {
        return Err(bad("output escapes project"));
    }
    let temp = out.join(format!(
        ".manifest-{}-{}.tmp",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let result = (|| {
        let mut f = fs::OpenOptions::new().write(true).create_new(true).open(&temp)?;
        use std::io::Write;
        f.write_all(&bytes)?;
        f.sync_all()?;
        fs::rename(&temp, out.join("manifest.json"))
    })();
    if result.is_err() {
        let _ = fs::remove_file(temp);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    static NEXT_ROOT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    fn root() -> std::path::PathBuf {
        let root = std::env::temp_dir().join(format!(
            "prometeu-manifest-{}-{}-{}",
            std::process::id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos(),
            NEXT_ROOT.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
        ));
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("prometeu.json"), json!({"manifest_version":2,"app_id":"00000000-0000-4000-8000-0000000003e9","identity_sha256":"0".repeat(64)}).to_string()).unwrap();
        root
    }
    #[test]
    fn manifest_preserves_order_identity_and_optional_arrays() {
        let root = root();
        let out = root.join("build");
        prepare(&root, &out, "Game", "1.0", "Game", &["gfx".into(), "asset".into(), "gfx".into()])
            .unwrap();
        let value: Value =
            serde_json::from_slice(&fs::read(out.join("manifest.json")).unwrap()).unwrap();
        assert_eq!(value["capabilities"], json!(["gfx", "asset"]));
        assert_eq!(value["asset_table"], json!([]));
        assert!(value.get("memcard_slots").is_none());
        let first = fs::read(out.join("manifest.json")).unwrap();
        prepare(&root, &out, "Game", "1.0", "Game", &["gfx".into(), "asset".into(), "gfx".into()])
            .unwrap();
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), first);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn invalid_identity_slots_or_json_do_not_corrupt_previous_manifest() {
        let root = root();
        let out = root.join("build");
        prepare(&root, &out, "Game", "1.0", "Game", &[]).unwrap();
        let before = fs::read(out.join("manifest.json")).unwrap();
        fs::write(out.join("preload.json"), "not json").unwrap();
        assert!(prepare(&root, &out, "Game", "1.0", "Game", &[]).is_err());
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), before);
        fs::remove_file(out.join("preload.json")).unwrap();
        assert!(prepare(&root, &out, "Game", "1.0", "Game", &["memcard".into()]).is_err());
        fs::write(root.join("prometeu.json"), "{}").unwrap();
        assert!(prepare(&root, &out, "Game", "1.0", "Game", &[]).is_err());
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn broken_asset_link_does_not_replace_manifest() {
        let root = root();
        let out = root.join("build");
        prepare(&root, &out, "Game", "1", "Game", &[]).unwrap();
        let before = fs::read(out.join("manifest.json")).unwrap();
        std::os::unix::fs::symlink("missing", out.join("assets.pa")).unwrap();
        assert!(prepare(&root, &out, "Game", "1", "Game", &[]).is_err());
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn manifest_recovers_incomplete_preparation() {
        for state in [".prometeu-packer-preparing", ".prometeu-packer-finished"] {
            let root = root();
            let out = root.join("build");
            let journal = out.join(state);
            fs::create_dir_all(&journal).unwrap();
            if state.ends_with("preparing") {
                fs::write(journal.join("owner"), b"prometeu").unwrap();
            }
            fs::write(out.join("asset_table.json"), br#"[{"asset_id":1,"asset_name":"old","bank_type":"GLYPH","offset":0,"size":1,"decoded_size":1,"codec":"NONE","metadata":{}}]"#).unwrap();
            prepare(&root, &out, "Game", "1.0", "Game", &[]).unwrap();
            let manifest: Value =
                serde_json::from_slice(&fs::read(out.join("manifest.json")).unwrap()).unwrap();
            assert_eq!(
                manifest["asset_table"],
                json!([{"asset_id":1,"asset_name":"old","bank_type":"GLYPH","offset":0,"size":1,"decoded_size":1,"codec":"NONE","metadata":{}}])
            );
            assert!(!journal.exists());
            fs::remove_dir_all(root).unwrap();
        }
    }

    #[test]
    fn manifest_uses_recovered_artifacts_after_interrupted_publication() {
        let root = root();
        let out = root.join("build");
        let journal = out.join(".prometeu-packer-pending");
        fs::create_dir_all(&journal).unwrap();
        fs::write(journal.join("owner"), b"prometeu-packer-v1").unwrap();
        fs::write(journal.join("presence"), b"0110").unwrap();
        fs::write(journal.join("previous-asset_table.json"), br#"[{"asset_id":1,"asset_name":"old","bank_type":"GLYPH","offset":0,"size":1,"decoded_size":1,"codec":"NONE","metadata":{}}]"#).unwrap();
        fs::write(journal.join("previous-preload.json"), br#"[{"asset_id":1,"slot":0}]"#).unwrap();
        fs::write(out.join("asset_table.json"), br#"["new"]"#).unwrap();
        fs::write(out.join("preload.json"), br#"["new-preload"]"#).unwrap();

        prepare(&root, &out, "Game", "1.0", "Game", &[]).unwrap();
        let manifest: Value =
            serde_json::from_slice(&fs::read(out.join("manifest.json")).unwrap()).unwrap();
        assert_eq!(
            manifest["asset_table"],
            json!([{"asset_id":1,"asset_name":"old","bank_type":"GLYPH","offset":0,"size":1,"decoded_size":1,"codec":"NONE","metadata":{}}])
        );
        assert_eq!(manifest["preload"], json!([{"asset_id":1,"slot":0}]));
        assert!(!journal.exists());
        fs::remove_dir_all(root).unwrap();
    }
}

#[cfg(test)]
mod integration_tests {
    use super::*;
    use prometeu_hal::{
        cartridge_loader::{DirectoryCartridgeLoader, PackedCartridgeLoader},
        pgc_writer,
    };
    use std::path::PathBuf;
    static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    fn root() -> PathBuf {
        let root = std::env::temp_dir().join(format!(
            "ship-contract-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
        ));
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("prometeu.json"), json!({"manifest_version":2,"app_id":"00000000-0000-4000-8000-000000000001","identity_sha256":"0".repeat(64)}).to_string()).unwrap();
        root
    }
    #[test]
    fn packaged_program_and_assets_match_directory_loader_and_are_deterministic() {
        let root = root();
        let out = root.join("build");
        fs::create_dir_all(&out).unwrap();
        let fixtures =
            Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../test-cartridges/stress-console");
        for f in ["program.pbx", "assets.pa"] {
            fs::copy(fixtures.join(f), out.join(f)).unwrap();
        }
        let capabilities = ["composer", "gfx2d", "log", "asset", "audio"]
            .into_iter()
            .map(str::to_owned)
            .collect::<Vec<_>>();
        prepare(&root, &out, "Stress Console", "0.1.0", "Game", &capabilities).unwrap();
        let direct = DirectoryCartridgeLoader::load(&out).unwrap();
        let pgc = root.join("game.pgc");
        pgc_writer::publish(&out, &pgc, 1, None).unwrap();
        assert!(PackedCartridgeLoader::load_pgc(&pgc, 0, true).is_err());
        let packed = PackedCartridgeLoader::load_pgc(&pgc, 1, true).unwrap();
        assert_eq!(packed.program, fs::read(out.join("program.pbx")).unwrap());
        assert_eq!(packed.program, direct.program);
        assert_eq!(packed.capabilities, direct.capabilities);
        assert_eq!(packed.asset_table.len(), direct.asset_table.len());
        assert_eq!(packed.preload.len(), direct.preload.len());
        let first = fs::read(&pgc).unwrap();
        pgc_writer::publish(&out, &pgc, 1, None).unwrap();
        assert_eq!(fs::read(&pgc).unwrap(), first);
        fs::remove_file(out.join("assets.pa")).unwrap();
        assert!(pgc_writer::publish(&out, &pgc, 1, None).is_err());
        assert_eq!(fs::read(&pgc).unwrap(), first);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn invalid_artifacts_never_publish() {
        for name in ["asset_table.json", "preload.json"] {
            let root = root();
            let out = root.join("build");
            fs::create_dir_all(&out).unwrap();
            // Historically non-array roots were silently changed to empty arrays;
            // rejecting them is an intentional correction to that policy.
            for invalid in [
                "{}",
                "\"text\"",
                "42",
                "true",
                "null",
                "[",
                "[{}]",
                "[[]]",
                "[1]",
                r#"[{"asset_id":"wrong","slot":0}]"#,
            ] {
                fs::write(out.join(name), invalid).unwrap();
                let error = prepare(&root, &out, "T", "1", "Game", &[]).unwrap_err();
                assert!(error.to_string().contains(name), "{name}: {invalid}: {error}");
                assert!(!out.join("manifest.json").exists());
            }
            #[cfg(unix)]
            {
                use std::os::unix::fs::symlink;
                fs::remove_file(out.join(name)).unwrap();
                symlink("missing.json", out.join(name)).unwrap();
                assert!(
                    prepare(&root, &out, "T", "1", "Game", &[])
                        .unwrap_err()
                        .to_string()
                        .contains(name)
                );
                assert!(!out.join("manifest.json").exists());
            }
            fs::remove_dir_all(root).unwrap();
        }
    }
    #[test]
    fn arrays_and_path_failures_preserve_previous_manifest() {
        let root = root();
        let out = root.join("build");
        fs::create_dir_all(&out).unwrap();
        fs::write(out.join("asset_table.json"), "[]").unwrap();
        fs::write(out.join("preload.json"), "[]").unwrap();
        prepare(&root, &out, "T", "1", "Game", &[]).unwrap();
        let bytes = fs::read(out.join("manifest.json")).unwrap();
        let v: Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(v["asset_table"], json!([]));
        assert!(prepare(&root, &root.join("../escape"), "T", "1", "Game", &[]).is_err());
        for invalid in ["{}", "null", "[{}]", "[[]]", "[1]"] {
            fs::write(out.join("asset_table.json"), invalid).unwrap();
            let error = prepare(&root, &out, "T", "1", "Game", &[]).unwrap_err();
            assert!(error.to_string().contains("asset_table.json"));
            assert_eq!(fs::read(out.join("manifest.json")).unwrap(), bytes);
        }
        fs::write(out.join("asset_table.json"), "[]").unwrap();
        fs::write(out.join("preload.json"), r#"[{"asset_id":3,"slot":0}]"#).unwrap();
        assert!(
            prepare(&root, &out, "T", "1", "Game", &[])
                .unwrap_err()
                .to_string()
                .contains("asset 3")
        );
        fs::write(out.join("preload.json"), "[").unwrap();
        assert!(prepare(&root, &out, "T", "1", "Game", &[]).is_err());
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), bytes);
        #[cfg(unix)]
        {
            use std::os::unix::fs::symlink;
            fs::remove_file(out.join("preload.json")).unwrap();
            symlink("/etc/hosts", out.join("preload.json")).unwrap();
            assert!(prepare(&root, &out, "T", "1", "Game", &[]).is_err());
            assert_eq!(fs::read(out.join("manifest.json")).unwrap(), bytes);
            fs::remove_file(out.join("preload.json")).unwrap();
            symlink("missing.json", out.join("preload.json")).unwrap();
            assert!(prepare(&root, &out, "T", "1", "Game", &[]).is_err());
            assert_eq!(fs::read(out.join("manifest.json")).unwrap(), bytes);
        }
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn java_reference_manifest_matches_semantically() {
        let root = root();
        let out = root.join("build");
        fs::create_dir_all(&out).unwrap();
        let expected: Value = serde_json::from_str(include_str!(
            "../tests/fixtures/shipper/java-reference-manifest.json"
        ))
        .unwrap();
        fs::write(root.join("prometeu.json"), json!({"manifest_version":2,"app_id":expected["app_id"],"identity_sha256":expected["identity_sha256"]}).to_string()).unwrap();
        fs::write(out.join("asset_table.json"), expected["asset_table"].to_string()).unwrap();
        fs::write(out.join("preload.json"), expected["preload"].to_string()).unwrap();
        prepare(
            &root,
            &out,
            "Oracle Game",
            "1.2.3",
            "Game",
            &["asset".into(), "scene".into(), "asset".into()],
        )
        .unwrap();
        let actual: Value =
            serde_json::from_slice(&fs::read(out.join("manifest.json")).unwrap()).unwrap();
        assert_eq!(actual, expected);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn preserves_extensions_and_rejects_duplicate_bank_slots() {
        let root = root();
        let out = root.join("build");
        fs::create_dir_all(&out).unwrap();
        let asset = json!({"asset_id": 7, "asset_name": "tiles", "bank_type": "GLYPH", "offset": 0, "size": 1, "decoded_size": 1, "codec": "NONE", "metadata": {"custom": true}, "extension": 42});
        fs::write(out.join("asset_table.json"), json!([asset]).to_string()).unwrap();
        fs::write(out.join("preload.json"), r#"[{"asset_id":7,"slot":0,"extra":true}]"#).unwrap();
        prepare(&root, &out, "T", "1", "Game", &[]).unwrap();
        let before = fs::read(out.join("manifest.json")).unwrap();
        let manifest: Value = serde_json::from_slice(&before).unwrap();
        assert_eq!(manifest["asset_table"][0]["extension"], 42);
        assert_eq!(manifest["preload"][0]["extra"], true);
        prepare(&root, &out, "T", "1", "Game", &[]).unwrap();
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), before);
        fs::write(out.join("preload.json"), r#"[{"asset_id":7,"slot":0},{"asset_id":7,"slot":0}]"#)
            .unwrap();
        assert!(
            prepare(&root, &out, "T", "1", "Game", &[])
                .unwrap_err()
                .to_string()
                .contains("already claimed")
        );
        assert_eq!(fs::read(out.join("manifest.json")).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn validates_capabilities_identity_and_all_memcard_semantics() {
        let root = root();
        let out = root.join("build");
        assert!(prepare(&root, &out, " ", "1", "Game", &[]).is_err());
        assert!(prepare(&root, &out, "T", " ", "Game", &[]).is_err());
        prepare(&root, &out, "  Title  ", " 1.0 ", "Game", &[]).unwrap();
        let value: Value =
            serde_json::from_slice(&fs::read(out.join("manifest.json")).unwrap()).unwrap();
        assert_eq!(value["title"], "Title");
        assert_eq!(value["app_version"], "1.0");
        assert!(prepare(&root, &out, "T", "1", "Game", &["invalid".into()]).is_err());
        assert!(prepare(&root, &out, "T", "1", "System", &[]).is_err());
        assert!(prepare(&root, &out, "T", "1", "Game", &["all".into()]).is_err());
        fs::write(root.join("prometeu.json"), json!({"manifest_version":2,"app_id":"00000000-0000-4000-8000-000000000001","identity_sha256":"0".repeat(64),"memcard_slots":1}).to_string()).unwrap();
        assert!(prepare(&root, &out, "T", "1", "Game", &["all".into()]).is_ok());
        fs::remove_dir_all(root).unwrap();
    }
}
