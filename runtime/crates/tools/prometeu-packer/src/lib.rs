//! Publication of existing Prometeu asset declarations into runtime banks.
mod audio;
mod graphics;

// The same artifact-boundary tests also run in the workspace's unit coverage
// pass, which intentionally excludes integration-test binaries.
#[cfg(test)]
extern crate self as prometeu_packer;
#[cfg(test)]
#[path = "../tests/audio_invalid.rs"]
mod audio_invalid_qualification;
#[cfg(test)]
#[path = "../tests/audio_pack.rs"]
mod audio_pack_qualification;
#[cfg(test)]
#[path = "../tests/glyph_contract.rs"]
mod glyph_contract_qualification;
#[cfg(test)]
#[path = "../tests/pack.rs"]
mod pack_qualification;
#[cfg(test)]
#[path = "../tests/scene_contract.rs"]
mod scene_contract_qualification;

use prometeu_hal::cartridge::{
    ASSETS_PA_MAGIC, ASSETS_PA_PRELUDE_SIZE, ASSETS_PA_SCHEMA_VERSION, AssetsPackPrelude,
};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    fs,
    path::{Component, Path, PathBuf},
};

#[derive(Debug, Clone, Default)]
pub struct Capacity {
    pub profile_id: String,
    pub executable_sha256: String,
    pub limits: BTreeMap<String, u32>,
}
#[derive(Debug, Clone)]
pub struct PackOptions {
    pub project: PathBuf,
    pub output: PathBuf,
    pub capacity: Option<Capacity>,
    pub sound_decoded_byte_limit: Option<u64>,
}
#[derive(Debug)]
pub struct PackFailure {
    pub code: &'static str,
    pub category: &'static str,
    pub message: String,
    pub context: Value,
    pub evidence_path: Option<PathBuf>,
}
impl PackFailure {
    fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            category: "BUILD",
            message: message.into(),
            context: json!({}),
            evidence_path: None,
        }
    }
}
struct Asset {
    id: u32,
    uuid: String,
    root: PathBuf,
    declaration: Value,
}
struct Encoded {
    id: u32,
    name: String,
    bank_type: &'static str,
    payload: Vec<u8>,
    decoded_size: usize,
    runtime: Value,
    tooling: Value,
    preload: bool,
}
fn read_json(path: &Path) -> Result<Value, PackFailure> {
    let file = fs::File::open(path)
        .map_err(|e| PackFailure::new("PACK_INPUT", format!("{}: {e}", path.display())))?;
    serde_json::from_reader(file)
        .map_err(|e| PackFailure::new("PACK_INPUT", format!("{}: {e}", path.display())))
}
fn inside(root: &Path, relative: &str) -> Result<PathBuf, PackFailure> {
    let path = Path::new(relative);
    if path.as_os_str().is_empty() {
        return Err(PackFailure::new("PACK_INPUT", format!("Invalid asset path: {relative}")));
    }
    let mut normalized = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(part) => normalized.push(part),
            Component::CurDir => {}
            Component::ParentDir if normalized.pop() => {}
            _ => {
                return Err(PackFailure::new(
                    "PACK_INPUT",
                    format!("Invalid asset path: {relative}"),
                ));
            }
        }
    }
    let candidate = root
        .join(normalized)
        .canonicalize()
        .map_err(|e| PackFailure::new("PACK_INPUT", e.to_string()))?;
    if !candidate.starts_with(root) {
        return Err(PackFailure::new("PACK_INPUT", "Asset path escapes project"));
    }
    Ok(candidate)
}
fn collect_assets(project: &Path) -> Result<Vec<Asset>, PackFailure> {
    let assets_path = project.join("assets");
    if !assets_path.exists() {
        return Ok(Vec::new());
    }
    let root =
        assets_path.canonicalize().map_err(|e| PackFailure::new("PACK_INPUT", e.to_string()))?;
    if !root.starts_with(project) {
        return Err(PackFailure::new("PACK_INPUT", "Assets directory escapes project"));
    }
    let registry = root.join(".prometeu/index.json");
    if !registry.exists() {
        return Ok(Vec::new());
    }
    let index = read_json(&registry)?;
    if index["schema_version"].as_i64().unwrap_or(0) > 1 {
        return Err(PackFailure::new("PACK_INPUT", "Unsupported asset registry version"));
    }
    let empty_entries = Vec::new();
    let entries = match index.get("assets") {
        None | Some(Value::Null) => &empty_entries,
        Some(Value::Array(entries)) => entries,
        _ => return Err(PackFailure::new("PACK_INPUT", "Invalid asset registry entries")),
    };
    let mut ids = HashSet::new();
    let mut uuids = HashSet::new();
    let mut paths = HashSet::new();
    let mut result = Vec::new();
    for entry in entries {
        if entry.is_null() {
            continue;
        }
        let id = entry["asset_id"]
            .as_u64()
            .and_then(|n| u32::try_from(n).ok())
            .filter(|n| *n > 0 && *n <= i32::MAX as u32)
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Invalid asset ID"))?;
        let uuid = entry["asset_uuid"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing asset UUID"))?;
        let relative = entry["root"]
            .as_str()
            .filter(|s| !s.trim().is_empty())
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing asset root"))?
            .trim()
            .replace('\\', "/");
        if !ids.insert(id) || !uuids.insert(uuid.to_owned()) || !paths.insert(relative.clone()) {
            return Err(PackFailure::new("PACK_INPUT", "Duplicate asset identity"));
        }
        if entry.get("included_in_build").and_then(Value::as_bool) == Some(false) {
            continue;
        }
        let asset_root = inside(&root, &relative)?;
        let declaration = read_json(&asset_root.join("asset.json"))?;
        if declaration["asset_uuid"].as_str() != Some(uuid) {
            return Err(PackFailure::new("PACK_INPUT", format!("Asset UUID mismatch: {relative}")));
        }
        let version = declaration["schema_version"].as_u64();
        let family = declaration["type"].as_str();
        if !matches!(version, Some(1 | 2))
            || (version == Some(2) && family != Some("glyph_bank"))
            || (version == Some(1)
                && (declaration.get("glyph_slots").is_some()
                    || declaration.get("palette_slots").is_some()))
        {
            return Err(PackFailure::new(
                "PACK_INPUT",
                format!("Unsupported asset declaration version: {relative}"),
            ));
        }
        result.push(Asset { id, uuid: uuid.to_owned(), root: asset_root, declaration });
    }
    result.sort_by_key(|a| a.id);
    Ok(result)
}

/// Encode selected project assets; caller is responsible for serializing editorial writes.
pub fn pack(options: &PackOptions) -> Result<usize, PackFailure> {
    let project = options
        .project
        .canonicalize()
        .map_err(|e| PackFailure::new("PACK_INPUT", e.to_string()))?;
    let assets = collect_assets(&project)?;
    let mut banks = HashMap::new();
    let mut bank_ids = HashMap::new();
    for asset in &assets {
        if asset.declaration["type"].as_str() == Some("glyph_bank") {
            let packed = graphics::pack_glyph(&asset.root, &asset.declaration)
                .map_err(|e| PackFailure::new("PACK_INPUT", e))?;
            bank_ids.insert(asset.uuid.clone(), asset.id);
            banks.insert(asset.id, packed);
        }
    }
    let mut encoded = Vec::new();
    for asset in &assets {
        let d = &asset.declaration;
        let family = d["type"]
            .as_str()
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing asset type"))?;
        if family == "rom" {
            continue;
        }
        let name = d["name"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing asset name"))?
            .to_owned();
        let preload = d["preload"]["enabled"]
            .as_bool()
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing preload.enabled"))?;
        let output_format = d["output"]["format"].as_str().unwrap_or("");
        let codec = d["output"]["codec"]
            .as_str()
            .ok_or_else(|| PackFailure::new("PACK_INPUT", "Missing output codec"))?;
        if codec != "NONE" {
            return Err(PackFailure::new(
                "PACK_INPUT",
                format!("Unsupported output codec: {codec}"),
            ));
        }
        let (bank_type, payload, decoded_size, runtime, tooling) = match family {
            "glyph_bank" if output_format == "GLYPH/indexed_v1" => {
                let g = banks.get(&asset.id).expect("glyph bank was prepared");
                (
                    "GLYPH",
                    g.payload.clone(),
                    g.payload.len(),
                    g.runtime_metadata.clone(),
                    g.tooling_metadata.clone(),
                )
            }
            "scene_bank" if output_format == "SCENE/tilemap_v1" => {
                let s = graphics::pack_scene(
                    &asset.root.join("scene-bank.pack-request.json"),
                    &banks,
                    &bank_ids,
                )
                .map_err(|e| PackFailure {
                    code: e.code,
                    category: if e.code == "PACK_INPUT" { "BUILD" } else { "STRUCTURAL" },
                    message: e.message,
                    context: e.context,
                    evidence_path: Some(asset.root.join("scene-bank.pack-request.json")),
                })?;
                (
                    "TILEMAP",
                    s.payload,
                    s.decoded_size,
                    s.runtime_metadata.clone(),
                    s.runtime_metadata,
                )
            }
            "sound_bank" | "music_bank" => {
                let artifacts = match d["artifacts"].as_array() {
                    Some(v) if !v.is_empty() => v,
                    _ => continue,
                };
                if artifacts.len() != 1 {
                    return Err(PackFailure::new(
                        "PACK_INPUT",
                        "Audio bank requires exactly one composition",
                    ));
                }
                let relative = artifacts[0]["file"].as_str().ok_or_else(|| {
                    PackFailure::new("PACK_INPUT", "Missing audio composition path")
                })?;
                if !relative.ends_with(".json") {
                    return Err(PackFailure::new(
                        "PACK_INPUT",
                        "Audio composition must be a JSON file",
                    ));
                }
                let manifest = inside(&asset.root, relative)?;
                let music = family == "music_bank";
                if output_format != if music { "MUSIC/bank_v1" } else { "SOUND/bank_v1" } {
                    return Err(PackFailure::new(
                        "PACK_INPUT",
                        format!("Unsupported audio format: {output_format}"),
                    ));
                }
                let a = audio::pack(&project, &asset.root, &manifest, music)
                    .map_err(|e| PackFailure::new("PACK_INPUT", e))?;
                if !music
                    && options
                        .sound_decoded_byte_limit
                        .is_some_and(|limit| a.decoded_size as u64 > limit)
                {
                    let limit = options.sound_decoded_byte_limit.unwrap();
                    return Err(PackFailure {
                        code: "SOUND_BANK_SIZE_EXCEEDED",
                        category: "STRUCTURAL",
                        message: format!(
                            "{} uses {} decoded bytes (limit {limit}).",
                            asset.root.file_name().unwrap_or_default().to_string_lossy(),
                            a.decoded_size
                        ),
                        context: json!({"used":a.decoded_size,"limit":limit,"family":"SOUND_BANK","assetRoot":asset.root}),
                        evidence_path: Some(asset.root.join("asset.json")),
                    });
                }
                let runtime = json!({"version":1});
                let ratio = if a.pcm_bytes == 0 {
                    1.0
                } else {
                    a.payload.len() as f64 / a.pcm_bytes as f64
                };
                let tooling = json!({"version":1,"pcm_bytes":a.pcm_bytes,"cartridge_bytes":a.payload.len(),"decoded_size":a.decoded_size,"compression_ratio":ratio});
                (
                    if music { "MUSIC" } else { "SOUNDS" },
                    a.payload,
                    a.decoded_size,
                    runtime,
                    tooling,
                )
            }
            _ => {
                return Err(PackFailure::new(
                    "PACK_INPUT",
                    format!("Unsupported asset type or format: {family} {output_format}"),
                ));
            }
        };
        encoded.push(Encoded {
            id: asset.id,
            name,
            bank_type,
            payload,
            decoded_size,
            runtime,
            tooling,
            preload,
        });
    }
    let mut table = Vec::new();
    let mut preload = Vec::new();
    let mut metadata = Vec::new();
    let mut payload = Vec::new();
    let mut slots: BTreeMap<&str, u32> = BTreeMap::new();
    for item in &encoded {
        let offset = payload.len();
        payload.extend_from_slice(&item.payload);
        table.push(json!({"asset_id":item.id,"asset_name":item.name,"bank_type":item.bank_type,"offset":offset,"size":item.payload.len(),"decoded_size":item.decoded_size,"codec":"NONE","metadata":item.runtime}));
        if item.preload {
            let slot = slots.entry(item.bank_type).or_default();
            preload.push(json!({"asset_id":item.id,"slot":*slot}));
            *slot += 1;
        }
        metadata.push(json!({"asset_id":item.id,"metadata":item.tooling}));
    }
    for (kind, required) in &slots {
        if !matches!(*kind, "GLYPH" | "SOUNDS" | "MUSIC" | "TILEMAP") || *required > 16 {
            return Err(PackFailure {
                code: "PRELOAD_CAPACITY_EXCEEDED",
                category: "STRUCTURAL",
                message: format!("Preload requires {required} {kind} slots; runtime limit is 16"),
                context: json!({"bankType":kind,"required":required,"limit":16}),
                evidence_path: None,
            });
        }
    }
    if let Some(capacity) = &options.capacity {
        for (kind, required) in &slots {
            let limit = capacity.limits.get(*kind).copied();
            if limit.is_none_or(|n| *required > n) {
                let selected: Vec<_> =
                    encoded.iter().filter(|item| item.preload && item.bank_type == *kind).collect();
                let ids: Vec<_> = selected.iter().map(|item| item.id).collect();
                let paths: Vec<_> = ids
                    .iter()
                    .filter_map(|id| {
                        assets.iter().find(|asset| asset.id == *id).map(|asset| asset.root.clone())
                    })
                    .collect();
                let mut context = json!({"profileId":capacity.profile_id,"executableSha256":capacity.executable_sha256,"bankType":kind,"used":selected.len(),"required":required,"slots":(0..*required).collect::<Vec<_>>(),"assetIds":ids,"paths":paths});
                if let Some(value) = limit {
                    context["limit"] = json!(value);
                }
                return Err(PackFailure {
                    code: if limit.is_some() {
                        "PRELOAD_CAPACITY_EXCEEDED"
                    } else {
                        "PRELOAD_CAPACITY_UNKNOWN"
                    },
                    category: "STRUCTURAL",
                    message: match limit {
                        Some(value) => format!(
                            "Preload requires {required} {kind} slots; qualified limit is {value}"
                        ),
                        None => format!("No qualified capacity for preload bank type {kind}"),
                    },
                    context,
                    evidence_path: None,
                });
            }
        }
    }
    let header = serde_json::to_vec(&json!({"asset_table":table,"preload":preload}))
        .map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?;
    let header_len = u32::try_from(header.len())
        .map_err(|_| PackFailure::new("PACK_OUTPUT", "Asset header too large"))?;
    let prelude = AssetsPackPrelude {
        magic: ASSETS_PA_MAGIC,
        schema_version: ASSETS_PA_SCHEMA_VERSION,
        header_len,
        payload_offset: ASSETS_PA_PRELUDE_SIZE as u64 + u64::from(header_len),
        flags: 0,
        reserved: 0,
        header_checksum: 0,
    };
    let mut bytes = prelude.to_bytes().to_vec();
    bytes.extend_from_slice(&header);
    bytes.extend_from_slice(&payload);
    let pretty = |v: &Value| {
        serde_json::to_vec_pretty(v).map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))
    };
    let files = [
        ("assets.pa", bytes),
        ("asset_table.json", pretty(&json!(table))?),
        ("preload.json", pretty(&json!(preload))?),
        ("asset_table_metadata.json", pretty(&json!(metadata))?),
    ];
    publish(&project, &options.output, &files)?;
    Ok(encoded.len())
}

fn publish(project: &Path, output: &Path, files: &[(&str, Vec<u8>)]) -> Result<(), PackFailure> {
    let output = if output.is_absolute() { output.to_path_buf() } else { project.join(output) };
    let mut existing = output.as_path();
    while !existing.exists() {
        existing = existing
            .parent()
            .ok_or_else(|| PackFailure::new("PACK_OUTPUT", "Invalid output path"))?;
    }
    if !existing
        .canonicalize()
        .map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?
        .starts_with(project)
    {
        return Err(PackFailure::new("PACK_OUTPUT", "Output escapes project"));
    }
    fs::create_dir_all(&output).map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?;
    if !output
        .canonicalize()
        .map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?
        .starts_with(project)
    {
        return Err(PackFailure::new("PACK_OUTPUT", "Output escapes project"));
    }
    let staging = output.join(format!(
        ".packer-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    fs::create_dir(&staging).map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?;
    let mut retain_staging = false;
    let result = (|| {
        for (name, bytes) in files {
            fs::write(staging.join(name), bytes)
                .map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?;
            let destination = output.join(name);
            match fs::symlink_metadata(&destination) {
                Ok(metadata) if metadata.is_file() => {
                    fs::copy(&destination, staging.join(format!("previous-{name}")))
                        .map_err(|e| PackFailure::new("PACK_OUTPUT", e.to_string()))?;
                }
                Ok(_) => {
                    return Err(PackFailure::new(
                        "PACK_OUTPUT",
                        format!("Output is not a regular file: {}", destination.display()),
                    ));
                }
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => return Err(PackFailure::new("PACK_OUTPUT", error.to_string())),
            }
        }
        let mut published = Vec::new();
        for (name, _) in files {
            let destination = output.join(name);
            let had_previous = staging.join(format!("previous-{name}")).exists();
            let operation = (|| {
                if had_previous {
                    fs::remove_file(&destination)?;
                }
                fs::rename(staging.join(name), &destination)
            })();
            if let Err(error) = operation {
                if had_previous && !destination.exists() {
                    published.push((*name, true));
                }
                let mut rollback_error = None;
                for (prior, had_previous) in published.into_iter().rev() {
                    let path = output.join(prior);
                    let restore = if had_previous {
                        if path.exists() {
                            let _ = fs::remove_file(&path);
                        }
                        fs::rename(staging.join(format!("previous-{prior}")), path)
                    } else {
                        fs::remove_file(path)
                    };
                    if let Err(failure) = restore {
                        rollback_error = Some(failure);
                    }
                }
                if let Some(failure) = rollback_error {
                    retain_staging = true;
                    return Err(PackFailure::new(
                        "PACK_OUTPUT",
                        format!(
                            "{error}; rollback failed: {failure}; previous artifacts retained in {}",
                            staging.display()
                        ),
                    ));
                }
                return Err(PackFailure::new("PACK_OUTPUT", error.to_string()));
            }
            published.push((*name, had_previous));
        }
        Ok(())
    })();
    if !retain_staging {
        let _ = fs::remove_dir_all(&staging);
    }
    result
}
