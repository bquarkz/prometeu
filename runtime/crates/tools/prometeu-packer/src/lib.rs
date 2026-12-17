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
// Canonicalization rejects symlink escapes, but does not prevent concurrent filesystem
// changes between this check and opening the file. Inputs must not be modified during packing.
fn inside(root: &Path, relative: &str) -> Result<PathBuf, PackFailure> {
    let root = root
        .canonicalize()
        .map_err(|e| PackFailure::new("PACK_INPUT", format!("{}: {e}", root.display())))?;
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
    let candidate = root.join(normalized).canonicalize().map_err(|e| {
        PackFailure::new("PACK_INPUT", format!("{}: {e}", root.join(path).display()))
    })?;
    if !candidate.starts_with(&root) {
        return Err(PackFailure::new(
            "PACK_INPUT",
            format!("Asset path escapes authorized root: {}", root.join(path).display()),
        ));
    }
    Ok(candidate)
}
fn optional_child(root: &Path, name: &str) -> Result<Option<PathBuf>, PackFailure> {
    let path = root.join(name);
    match fs::symlink_metadata(&path) {
        Ok(_) => inside(root, name).map(Some),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(PackFailure::new("PACK_INPUT", format!("{}: {e}", path.display()))),
    }
}
fn collect_assets(project: &Path) -> Result<Vec<Asset>, PackFailure> {
    let Some(root) = optional_child(project, "assets")? else {
        return Ok(Vec::new());
    };
    let Some(registry_dir) = optional_child(&root, ".prometeu")? else {
        return Ok(Vec::new());
    };
    let registry_path = registry_dir.join("index.json");
    match fs::symlink_metadata(&registry_path) {
        Ok(_) => {}
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(e) => {
            return Err(PackFailure::new(
                "PACK_INPUT",
                format!("{}: {e}", registry_path.display()),
            ));
        }
    }
    let registry = inside(&root, ".prometeu/index.json")?;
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
        let declaration = read_json(&inside(&asset_root, "asset.json")?)?;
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
    let _lock = acquire_output_guard(&project, &options.output)?;
    let output = prepare_output(&project, &options.output)?;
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
                    &inside(&asset.root, "scene-bank.pack-request.json")?,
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
                let a = audio::pack(&project, &asset.root, &manifest, music).map_err(|e| {
                    PackFailure::new("PACK_INPUT", format!("{}: {e}", manifest.display()))
                })?;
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
    publish(&output, &files)?;
    Ok(encoded.len())
}

const OUTPUT_NAMES: [&str; 4] =
    ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"];
const JOURNAL: &str = ".prometeu-packer-pending";
const FINISHED: &str = ".prometeu-packer-finished";
const PREPARING: &str = ".prometeu-packer-preparing";
const LOCK: &str = ".prometeu-packer-lock";

/// Names reserved for packer publication and recovery within an output directory.
pub const RESERVED_OUTPUT_NAMES: &[&str] = &[JOURNAL, FINISHED, PREPARING, LOCK];

fn output_error(e: impl std::fmt::Display) -> PackFailure {
    PackFailure::new("PACK_OUTPUT", e.to_string())
}

fn prepare_output(project: &Path, output: &Path) -> Result<std::path::PathBuf, PackFailure> {
    let output = if output.is_absolute() { output.to_path_buf() } else { project.join(output) };
    let mut existing = output.as_path();
    while !existing.exists() {
        existing = existing.parent().ok_or_else(|| output_error("Invalid output path"))?;
    }
    if !existing.canonicalize().map_err(output_error)?.starts_with(project) {
        return Err(output_error("Output escapes project"));
    }
    fs::create_dir_all(&output).map_err(output_error)?;
    let output = output.canonicalize().map_err(output_error)?;
    if !output.starts_with(project) {
        return Err(output_error("Output escapes project"));
    }
    Ok(output)
}

/// Serializes packer publication and cooperating readers for an output directory.
/// Recovery runs before the guard is returned. Keep it alive while reading artifacts.
pub struct OutputGuard(fs::File);

impl Drop for OutputGuard {
    fn drop(&mut self) {
        let _ = self.0.unlock();
    }
}

pub fn acquire_output_guard(project: &Path, output: &Path) -> Result<OutputGuard, PackFailure> {
    let project = project.canonicalize().map_err(output_error)?;
    let output = prepare_output(&project, output)?;
    let lock = lock_output(&output)?;
    recover(&output)?;
    Ok(OutputGuard(lock))
}

fn validate_transaction(dir: &Path) -> Result<(), PackFailure> {
    for entry in fs::read_dir(dir).map_err(output_error)? {
        let entry = entry.map_err(output_error)?;
        let name = entry.file_name();
        let name = name.to_str().ok_or_else(|| output_error("Invalid transaction entry"))?;
        let allowed = name == "owner"
            || name == "presence"
            || OUTPUT_NAMES.iter().any(|n| {
                name == *n || name == format!("previous-{n}") || name == format!("restore-{n}")
            });
        if !allowed || !entry.file_type().map_err(output_error)?.is_file() {
            return Err(output_error("Unexpected transaction entry"));
        }
    }
    Ok(())
}

fn clean_transaction(dir: &Path) -> Result<(), PackFailure> {
    validate_transaction(dir)?;
    for entry in fs::read_dir(dir).map_err(output_error)? {
        let entry = entry.map_err(output_error)?;
        if entry.file_name() != "owner" {
            fs::remove_file(entry.path()).map_err(output_error)?;
        }
    }
    fs::remove_file(dir.join("owner")).map_err(output_error)?;
    fs::remove_dir(dir).map_err(output_error)
}

fn lock_output(output: &Path) -> Result<fs::File, PackFailure> {
    let path = output.join(LOCK);
    if let Ok(meta) = fs::symlink_metadata(&path)
        && !meta.is_file()
    {
        return Err(output_error("Invalid packer lock"));
    }
    let file = fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .open(path)
        .map_err(output_error)?;
    file.lock().map_err(output_error)?;
    Ok(file)
}

fn journal_exists(path: &Path) -> Result<bool, PackFailure> {
    match fs::symlink_metadata(path) {
        Ok(meta) if meta.is_dir() => Ok(true),
        Ok(_) => Err(output_error(format!("Invalid transaction: {}", path.display()))),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(output_error(e)),
    }
}

fn regular(path: &Path) -> Result<bool, PackFailure> {
    match fs::symlink_metadata(path) {
        Ok(meta) if meta.is_file() => Ok(true),
        Ok(_) => Err(output_error(format!("Not a regular file: {}", path.display()))),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(output_error(e)),
    }
}

// Empty preparing/finished directories are cleanup remnants. A preparing directory
// containing only a regular owner with a proper marker prefix is an interrupted
// initial write. Pending, partial finished, unexpected entries, and conflicting
// journals require manual investigation; they are left untouched.
fn recover(output: &Path) -> Result<(), PackFailure> {
    let pending = output.join(JOURNAL);
    let finished = output.join(FINISHED);
    let preparing = output.join(PREPARING);
    let p = journal_exists(&pending)?;
    let f = journal_exists(&finished)?;
    let b = journal_exists(&preparing)?;
    if usize::from(p) + usize::from(f) + usize::from(b) > 1 {
        return Err(output_error("Conflicting packer transactions"));
    }
    if b || f {
        let dir = if b { &preparing } else { &finished };
        // A crash can leave an empty directory, or interrupt the initial owner write.
        // Only accept a partial owner when it is the sole entry in preparing.
        let entries = fs::read_dir(dir)
            .map_err(output_error)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(output_error)?;
        if entries.is_empty() {
            fs::remove_dir(dir).map_err(output_error)?;
            return Ok(());
        }
        if b && entries.len() == 1
            && entries[0].file_name() == "owner"
            && entries[0].file_type().map_err(output_error)?.is_file()
        {
            let owner = fs::read(entries[0].path()).map_err(output_error)?;
            let marker = b"prometeu-packer-v1";
            if owner.len() < marker.len() && marker.starts_with(&owner) {
                fs::remove_file(entries[0].path()).map_err(output_error)?;
                fs::remove_dir(dir).map_err(output_error)?;
                return Ok(());
            }
        }
        if !regular(&dir.join("owner"))?
            || fs::read(dir.join("owner")).map_err(output_error)? != b"prometeu-packer-v1"
        {
            return Err(output_error("Unrecognized packer transaction"));
        }
        clean_transaction(dir)?;
    }
    if p {
        if !regular(&pending.join("owner"))?
            || fs::read(pending.join("owner")).map_err(output_error)? != b"prometeu-packer-v1"
        {
            return Err(output_error("Unrecognized packer transaction"));
        }
        validate_transaction(&pending)?;
        let record = pending.join("presence");
        if !regular(&record)? {
            return Err(output_error("Missing transaction record"));
        }
        let presence = fs::read(record).map_err(output_error)?;
        if presence.len() != OUTPUT_NAMES.len() || presence.iter().any(|b| *b != b'0' && *b != b'1')
        {
            return Err(output_error("Invalid transaction record"));
        }
        for (i, name) in OUTPUT_NAMES.iter().enumerate() {
            if presence[i] == b'1' && !regular(&pending.join(format!("previous-{name}")))? {
                return Err(output_error("Missing transaction backup"));
            }
            regular(&output.join(name))?;
        }
        for (i, name) in OUTPUT_NAMES.iter().enumerate() {
            let dest = output.join(name);
            if presence[i] == b'1' {
                let temp = pending.join(format!("restore-{name}"));
                if regular(&temp)? {
                    fs::remove_file(&temp).map_err(output_error)?;
                }
                fs::copy(pending.join(format!("previous-{name}")), &temp).map_err(output_error)?;
                fs::rename(temp, dest).map_err(output_error)?;
            } else if regular(&dest)? {
                fs::remove_file(dest).map_err(output_error)?;
            }
        }
        fs::rename(&pending, &finished).map_err(output_error)?;
        clean_transaction(&finished)?;
    }
    Ok(())
}

fn publish(output: &Path, files: &[(&str, Vec<u8>)]) -> Result<(), PackFailure> {
    let preparing = output.join(PREPARING);
    let pending = output.join(JOURNAL);
    let finished = output.join(FINISHED);
    fs::create_dir(&preparing).map_err(output_error)?;
    if let Err(error) = fs::write(preparing.join("owner"), b"prometeu-packer-v1") {
        let _ = fs::remove_file(preparing.join("owner"));
        let _ = fs::remove_dir(&preparing);
        return Err(output_error(error));
    }
    let result = (|| {
        let mut presence = Vec::new();
        for (name, bytes) in files {
            fs::write(preparing.join(name), bytes).map_err(output_error)?;
            if regular(&output.join(name))? {
                fs::copy(output.join(name), preparing.join(format!("previous-{name}")))
                    .map_err(output_error)?;
                presence.push(b'1');
            } else {
                presence.push(b'0');
            }
        }
        fs::write(preparing.join("presence"), presence).map_err(output_error)?;
        fs::rename(&preparing, &pending).map_err(output_error)?;
        for (name, _) in files {
            fs::rename(pending.join(name), output.join(name)).map_err(output_error)?;
        }
        fs::rename(&pending, &finished).map_err(output_error)?;
        let _ = clean_transaction(&finished);
        Ok(())
    })();
    if let Err(error) = result {
        return match recover(output) {
            Ok(()) => Err(error),
            Err(recovery) => Err(output_error(format!(
                "{}; recovery failed: {}",
                error.message, recovery.message
            ))),
        };
    }
    Ok(())
}

#[cfg(test)]
mod publication_recovery_tests {
    use super::*;

    fn root() -> std::path::PathBuf {
        static NEXT: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let path = std::env::temp_dir().join(format!(
            "prometeu-recovery-{}-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir(&path).unwrap();
        path
    }

    #[test]
    fn recovers_empty_and_partial_preparation_without_touching_outputs() {
        let marker = b"prometeu-packer-v1";
        for state in [PREPARING, FINISHED] {
            let root = root();
            fs::write(root.join("assets.pa"), b"old").unwrap();
            fs::create_dir(root.join(state)).unwrap();
            drop(acquire_output_guard(&root, &root).unwrap());
            assert!(!root.join(state).exists());
            assert_eq!(fs::read(root.join("assets.pa")).unwrap(), b"old");
            fs::remove_dir_all(root).unwrap();
        }
        for length in 0..marker.len() {
            let root = root();
            let journal = root.join(PREPARING);
            fs::create_dir(&journal).unwrap();
            fs::write(journal.join("owner"), &marker[..length]).unwrap();
            fs::write(root.join("assets.pa"), b"old").unwrap();
            drop(acquire_output_guard(&root, &root).unwrap());
            assert!(!journal.exists());
            assert_eq!(fs::read(root.join("assets.pa")).unwrap(), b"old");
            publish(&root, &[("assets.pa", b"new".to_vec())]).unwrap();
            assert_eq!(fs::read(root.join("assets.pa")).unwrap(), b"new");
            fs::remove_dir_all(root).unwrap();
        }
    }

    #[test]
    fn preserves_unrecognized_partial_journals() {
        for (state, owner, extra) in [
            (PREPARING, &b"wrong"[..], false),
            (PREPARING, &b"prometeu-packer-v1-extra"[..], false),
            (PREPARING, &b"prom"[..], true),
            (FINISHED, &b"prom"[..], false),
            (JOURNAL, &b"prom"[..], false),
        ] {
            let root = root();
            let journal = root.join(state);
            fs::create_dir(&journal).unwrap();
            fs::write(journal.join("owner"), owner).unwrap();
            if extra {
                fs::write(journal.join("presence"), b"unknown").unwrap();
            }
            assert!(acquire_output_guard(&root, &root).is_err());
            assert_eq!(fs::read(journal.join("owner")).unwrap(), owner);
            if extra {
                assert_eq!(fs::read(journal.join("presence")).unwrap(), b"unknown");
            }
            fs::remove_dir_all(root).unwrap();
        }
        let root = root();
        fs::create_dir(root.join(PREPARING)).unwrap();
        fs::create_dir(root.join(FINISHED)).unwrap();
        assert!(acquire_output_guard(&root, &root).is_err());
        assert!(root.join(PREPARING).is_dir() && root.join(FINISHED).is_dir());
        fs::remove_dir(root.join(PREPARING)).unwrap();
        fs::remove_dir(root.join(FINISHED)).unwrap();
        fs::create_dir(root.join(JOURNAL)).unwrap();
        assert!(acquire_output_guard(&root, &root).is_err());
        assert!(root.join(JOURNAL).is_dir());
        fs::remove_dir_all(root).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn preserves_nonregular_partial_owner() {
        use std::os::unix::fs::symlink;
        let root = root();
        let journal = root.join(PREPARING);
        fs::create_dir(&journal).unwrap();
        fs::write(root.join("target"), b"prom").unwrap();
        symlink(root.join("target"), journal.join("owner")).unwrap();
        assert!(acquire_output_guard(&root, &root).is_err());
        assert!(fs::symlink_metadata(journal.join("owner")).unwrap().file_type().is_symlink());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn restores_each_interrupted_publication_and_retries_partial_recovery() {
        for prior in [false, true] {
            for count in 0..=4 {
                let root = root();
                let pending = root.join(JOURNAL);
                fs::create_dir(&pending).unwrap();
                fs::write(pending.join("owner"), b"prometeu-packer-v1").unwrap();
                fs::write(pending.join("presence"), if prior { b"1111" } else { b"0000" }).unwrap();
                for (i, name) in OUTPUT_NAMES.iter().enumerate() {
                    if prior {
                        fs::write(pending.join(format!("previous-{name}")), b"old").unwrap();
                    }
                    if i < count {
                        fs::write(root.join(name), b"new").unwrap();
                    } else if prior {
                        fs::write(root.join(name), b"old").unwrap();
                    }
                }
                // A leftover restore file models interruption while restoring a backup.
                if prior {
                    fs::write(pending.join("restore-assets.pa"), b"partial").unwrap();
                }
                recover(&root).unwrap();
                for name in OUTPUT_NAMES {
                    if prior {
                        assert_eq!(fs::read(root.join(name)).unwrap(), b"old");
                    } else {
                        assert!(!root.join(name).exists());
                    }
                }
                assert!(!pending.exists());
                fs::remove_dir_all(root).unwrap();
            }
        }
    }

    #[test]
    fn output_guard_serializes_competing_callers() {
        let root = root();
        let guard = acquire_output_guard(&root, &root).unwrap();
        let (ready_tx, ready_rx) = std::sync::mpsc::channel();
        let (acquired_tx, acquired_rx) = std::sync::mpsc::channel();
        let other = root.clone();
        let worker = std::thread::spawn(move || {
            ready_tx.send(()).unwrap();
            let _guard = acquire_output_guard(&other, &other).unwrap();
            acquired_tx.send(()).unwrap();
        });
        ready_rx.recv().unwrap();
        assert!(acquired_rx.recv_timeout(std::time::Duration::from_millis(100)).is_err());
        drop(guard);
        acquired_rx.recv_timeout(std::time::Duration::from_secs(5)).unwrap();
        worker.join().unwrap();
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn subprocess_lock_release_after_termination() {
        const ENV: &str = "PROMETEU_TEST_LOCK_CHILD";
        if let Some(path) = std::env::var_os(ENV) {
            let path = std::path::PathBuf::from(path);
            let _guard = acquire_output_guard(&path, &path).unwrap();
            fs::write(path.join("ready"), b"ready").unwrap();
            loop {
                std::thread::park();
            }
        }
        let root = root();
        let mut child = std::process::Command::new(std::env::current_exe().unwrap())
            .args([
                "--exact",
                "publication_recovery_tests::subprocess_lock_release_after_termination",
            ])
            .env(ENV, &root)
            .stdout(std::process::Stdio::null())
            .spawn()
            .unwrap();
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(10);
        while !root.join("ready").exists() {
            assert!(std::time::Instant::now() < deadline, "child did not acquire lock");
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        let other = root.clone();
        let (tx, rx) = std::sync::mpsc::channel();
        let worker = std::thread::spawn(move || {
            let _guard = acquire_output_guard(&other, &other).unwrap();
            tx.send(()).unwrap();
        });
        assert!(rx.recv_timeout(std::time::Duration::from_millis(100)).is_err());
        child.kill().unwrap();
        child.wait().unwrap();
        rx.recv_timeout(std::time::Duration::from_secs(5)).unwrap();
        worker.join().unwrap();
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn refuses_unknown_transaction_without_deleting_it() {
        let root = root();
        let pending = root.join(JOURNAL);
        fs::create_dir(&pending).unwrap();
        fs::write(pending.join("unknown"), b"keep").unwrap();
        assert!(recover(&root).is_err());
        assert_eq!(fs::read(pending.join("unknown")).unwrap(), b"keep");
        fs::remove_dir_all(root).unwrap();
    }
}
