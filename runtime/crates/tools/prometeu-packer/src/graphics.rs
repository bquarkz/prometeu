//! Authoring glyph and scene projections into the existing runtime bank formats.
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::BufReader;
use std::path::Path;

use serde_json::{Value, json};
use sha2::{Digest, Sha256};

pub(crate) struct GlyphPacked {
    pub payload: Vec<u8>,
    pub runtime_metadata: Value,
    pub tooling_metadata: Value,
    glyphs: HashMap<u32, u16>,
    glyph_ids: HashMap<String, u16>,
    palettes: HashMap<u32, u8>,
    palette_ids: HashMap<String, u8>,
    specialization: String,
    tile_size: u32,
}

pub(crate) struct ScenePacked {
    pub payload: Vec<u8>,
    pub decoded_size: usize,
    pub runtime_metadata: Value,
}

#[derive(Debug)]
pub(crate) struct SceneFailure {
    pub code: &'static str,
    pub message: String,
    pub context: Value,
}
impl From<String> for SceneFailure {
    fn from(message: String) -> Self {
        Self { code: "PACK_INPUT", message, context: json!({}) }
    }
}
impl From<&str> for SceneFailure {
    fn from(message: &str) -> Self {
        message.to_owned().into()
    }
}
fn scene_failure(code: &'static str, message: impl Into<String>, context: Value) -> SceneFailure {
    SceneFailure { code, message: message.into(), context }
}
fn unavailable_slot(
    code: &'static str,
    kind: &str,
    field: &str,
    identity: Value,
    location: (u32, usize, usize, u32),
) -> SceneFailure {
    let (asset_id, layer, cell, width) = location;
    let mut context = json!({"assetId":asset_id,"layer":layer,"cell":cell});
    context[field] = identity.clone();
    let identity = identity.as_str().map(str::to_owned).unwrap_or_else(|| identity.to_string());
    scene_failure(
        code,
        format!(
            "Layer {layer}, cell ({},{}) uses unavailable {kind} {identity} in bank {asset_id}.",
            cell % width as usize,
            cell / width as usize
        ),
        context,
    )
}

fn integer(v: &Value, key: &str) -> Result<u32, String> {
    v.get(key)
        .and_then(Value::as_u64)
        .and_then(|n| u32::try_from(n).ok())
        .ok_or_else(|| format!("missing or invalid {key}"))
}
fn text<'a>(v: &'a Value, key: &str) -> Result<&'a str, String> {
    v.get(key)
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| format!("missing or invalid {key}"))
}
fn rows<'a>(v: &'a Value, key: &str) -> Result<&'a Vec<Value>, String> {
    v.get(key).and_then(Value::as_array).ok_or_else(|| format!("missing or invalid {key}"))
}
fn put16(out: &mut Vec<u8>, n: u16) {
    out.extend_from_slice(&n.to_le_bytes());
}
fn put32(out: &mut Vec<u8>, n: u32) {
    out.extend_from_slice(&n.to_le_bytes());
}
fn safe_path(root: &Path, path: &str) -> Result<std::path::PathBuf, String> {
    let root = root.canonicalize().map_err(|e| e.to_string())?;
    crate::inside(&root, path.trim()).map_err(|error| error.message)
}
fn png_rgba(path: &Path) -> Result<(u32, u32, Vec<u32>), String> {
    let file = File::open(path).map_err(|e| format!("{}: {e}", path.display()))?;
    let mut decoder = png::Decoder::new(BufReader::new(file));
    decoder.set_transformations(png::Transformations::EXPAND);
    let mut reader =
        decoder.read_info().map_err(|e| format!("invalid PNG {}: {e}", path.display()))?;
    let info = reader.info();
    // Java ImageIO's grayscale samples of eight bits or more use linear gray,
    // whereas its sub-byte gray images are exposed as indexed sRGB colors.
    let linear_gray = matches!(info.bit_depth, png::BitDepth::Eight | png::BitDepth::Sixteen);
    if info.width < 8
        || info.height < 8
        || info.width > 65535
        || info.height > 65535
        || info.width % 8 != 0
        || info.height % 8 != 0
        || u64::from(info.width) * u64::from(info.height) > 262144
    {
        return Err(format!("invalid glyph dimensions: {}", path.display()));
    }
    let mut buffer = vec![0; reader.output_buffer_size()];
    let frame = reader
        .next_frame(&mut buffer)
        .map_err(|e| format!("invalid PNG {}: {e}", path.display()))?;
    let bytes = &buffer[..frame.buffer_size()];
    let channels = match frame.color_type {
        png::ColorType::Rgba => 4,
        png::ColorType::Rgb => 3,
        png::ColorType::Grayscale => 1,
        png::ColorType::GrayscaleAlpha => 2,
        _ => return Err("unsupported PNG color format".into()),
    };
    let sample_bytes = match frame.bit_depth {
        png::BitDepth::Eight => 1,
        png::BitDepth::Sixteen => 2,
        _ => return Err("unsupported expanded PNG bit depth".into()),
    };
    let max = if sample_bytes == 1 { 255.0 } else { 65535.0 };
    let mut rgba = Vec::with_capacity((frame.width * frame.height) as usize);
    for pixel in bytes.chunks_exact(channels * sample_bytes) {
        let sample = |i: usize| -> u32 {
            if sample_bytes == 1 {
                u32::from(pixel[i])
            } else {
                u32::from(u16::from_be_bytes([pixel[i * 2], pixel[i * 2 + 1]]))
            }
        };
        let scale = |v: u32| -> u8 { ((v * 255 + (max as u32 / 2)) / max as u32) as u8 };
        let gray = |v: u32| -> u8 {
            if !linear_gray {
                return scale(v);
            }
            let x = f64::from(v) / max;
            let encoded =
                if x <= 0.0031308 { 12.92 * x } else { 1.055 * x.powf(1.0 / 2.4) - 0.055 };
            (encoded * 255.0 + 0.5) as u8
        };
        let values = match frame.color_type {
            png::ColorType::Rgba => {
                [scale(sample(0)), scale(sample(1)), scale(sample(2)), scale(sample(3))]
            }
            png::ColorType::Rgb => [scale(sample(0)), scale(sample(1)), scale(sample(2)), 255],
            png::ColorType::Grayscale => {
                let g = gray(sample(0));
                [g, g, g, 255]
            }
            png::ColorType::GrayscaleAlpha => {
                let g = gray(sample(0));
                [g, g, g, scale(sample(1))]
            }
            _ => unreachable!(),
        };
        rgba.push(u32::from_be_bytes(values));
    }
    if rgba.iter().copied().collect::<HashSet<_>>().len() > 24 {
        return Err(format!("glyph exceeds 24 colors: {}", path.display()));
    }
    Ok((frame.width, frame.height, rgba))
}
fn color(v: &Value) -> Result<u32, String> {
    let n = v.as_i64().ok_or("invalid RGBA color")?;
    if n < i64::from(i32::MIN) || n > i64::from(i32::MAX) {
        return Err("RGBA color out of range".into());
    }
    Ok(n as u32)
}
fn material_mappings(
    root: &Path,
    declaration: &Value,
) -> Result<HashMap<String, HashMap<u32, u8>>, String> {
    let path = root.join("glyph-material.json");
    if !path.exists() {
        return Err(format!(
            "{}: an included glyph bank needs at least one palette group",
            path.display()
        ));
    }
    let path = crate::inside(root, "glyph-material.json").map_err(|e| e.message)?;
    let doc: Value = serde_json::from_reader(File::open(&path).map_err(|e| e.to_string())?)
        .map_err(|e| format!("{}: {e}", path.display()))?;
    let mut result = HashMap::new();
    let schemas = rows(&doc, "schemas")?;
    if schemas.is_empty() {
        return Err("an included glyph bank needs at least one palette group".into());
    }
    let artifacts = rows(declaration, "artifacts")?;
    let mut schema_versions = HashMap::new();
    for schema in schemas {
        let schema_id = text(schema, "schema_id")?;
        let version = integer(schema, "version")?;
        if version == 0
            || schema_versions
                .insert(
                    schema_id.to_owned(),
                    (version, schema["material_indices"].as_object().map_or(0, |v| v.len())),
                )
                .is_some()
        {
            return Err("invalid or duplicate material schema".into());
        }
        if text(schema, "status")? != "ok" {
            return Err("glyph material schema is inconsistent".into());
        }
        let values = schema
            .get("material_indices")
            .and_then(Value::as_object)
            .ok_or("missing material_indices")?;
        if values.is_empty() || values.len() > 24 {
            return Err("invalid material indices".into());
        }
        let mut map = HashMap::new();
        for (index, value) in values {
            let index: u8 = index.parse().map_err(|_| "invalid material index")?;
            if usize::from(index) >= values.len() {
                return Err("material indices must be dense".into());
            }
            let raw = value
                .as_str()
                .ok_or("invalid material color")?
                .strip_prefix('#')
                .ok_or("invalid material color")?;
            let rgba = match raw.len() {
                6 => {
                    (u32::from_str_radix(raw, 16).map_err(|_| "invalid material color")? << 8) | 255
                }
                8 => u32::from_str_radix(raw, 16).map_err(|_| "invalid material color")?,
                _ => return Err("invalid material color".into()),
            };
            map.insert(rgba, index);
        }
        let bindings = rows(schema, "artifact_bindings")?;
        if bindings.is_empty() {
            return Err("material schema requires artifact bindings".into());
        }
        let mut bound = HashSet::new();
        for binding in bindings {
            let id = text(binding, "artifact_id")?.to_owned();
            if !bound.insert(id.clone()) {
                return Err("duplicate material binding".into());
            }
            let artifact = artifacts
                .iter()
                .find(|a| a.get("artifact_id").and_then(Value::as_str) == Some(id.as_str()))
                .ok_or_else(|| format!("material schema references unknown artifact: {id}"))?;
            let artifact_path = safe_path(root, text(artifact, "file")?)?;
            let data = std::fs::read(&artifact_path)
                .map_err(|e| format!("{}: {e}", artifact_path.display()))?;
            let fingerprint = format!("{:x}", Sha256::digest(&data));
            if text(binding, "fingerprint")? != fingerprint {
                return Err(format!("glyph material artifact drifted: {id}"));
            }
            if let Some(old) = result.insert(id, map.clone())
                && old != map
            {
                return Err("conflicting glyph material mappings".into());
            }
        }
    }
    let mut palette_ids = HashSet::new();
    for palette in rows(&doc, "palettes")? {
        let id = text(palette, "palette_id")?;
        if !palette_ids.insert(id) {
            return Err("duplicate material palette".into());
        }
        let (schema_version, color_count) = schema_versions
            .get(text(palette, "schema_id")?)
            .ok_or("material palette references unknown schema")?;
        if integer(palette, "version")? < *schema_version {
            return Err("stale material palette".into());
        }
        let colors = rows(palette, "colors")?;
        if colors.len() != *color_count {
            return Err("material palette color count mismatch".into());
        }
        for color in colors {
            let raw = color
                .as_str()
                .and_then(|s| s.strip_prefix('#'))
                .ok_or("invalid material palette color")?;
            if !matches!(raw.len(), 6 | 8) || u32::from_str_radix(raw, 16).is_err() {
                return Err("invalid material palette color".into());
            }
        }
    }
    Ok(result)
}

pub(crate) fn pack_glyph(root: &Path, declaration: &Value) -> Result<GlyphPacked, String> {
    let output = &declaration["output"];
    let metadata = &output["metadata"];
    let specialization = text(metadata, "specialization")?.to_owned();
    let tile_size = match specialization.as_str() {
        "tilemap" => match text(metadata, "tile_size")? {
            "8x8" => 8,
            "16x16" => 16,
            "32x32" => 32,
            "64x64" => 64,
            "128x128" => 128,
            _ => return Err("unsupported tile size".into()),
        },
        "sprite" | "ui" => 0,
        _ => return Err("invalid glyph specialization".into()),
    };
    let mut artifacts: Vec<&Value> = rows(declaration, "artifacts")?.iter().collect();
    artifacts.sort_by_key(|a| a["index"].as_u64().unwrap_or(u64::MAX));
    let original_rows = rows(&output["pipeline"], "palettes")?;
    let mut palette_rows: Vec<Value> = original_rows.clone();
    palette_rows.sort_by_key(|a| a["index"].as_u64().unwrap_or(u64::MAX));
    if palette_rows.is_empty() || palette_rows.len() > 64 {
        return Err("glyph bank requires 1..64 palettes".into());
    }
    let first_colors = rows(&original_rows[0]["palette"], "rgba8888")?;
    if first_colors.is_empty() {
        return Err("empty glyph palette".into());
    }
    let mut fallback = HashMap::new();
    for (i, c) in first_colors.iter().enumerate() {
        fallback.insert(color(c)?, u8::try_from(i).map_err(|_| "too many colors")?);
    }
    let mappings = material_mappings(root, declaration)?;
    let mut glyphs = HashMap::new();
    let mut glyph_ids = HashMap::new();
    let mut directory = Vec::new();
    let mut pixels = Vec::new();
    for (dense, artifact) in artifacts.iter().enumerate() {
        let slot = integer(artifact, "index")?;
        let id = text(artifact, "artifact_id")?;
        let dense = u16::try_from(dense).map_err(|_| "too many glyphs")?;
        if glyphs.insert(slot, dense).is_some() || glyph_ids.insert(id.to_owned(), dense).is_some()
        {
            return Err("duplicate glyph identity".into());
        }
        let path = safe_path(root, text(artifact, "file")?)?;
        let (width, height, rgba) = png_rgba(&path)?;
        if tile_size != 0 && (width != tile_size || height != tile_size) {
            return Err(format!("glyph tile size mismatch: {}", path.display()));
        }
        if pixels.len().checked_add(rgba.len()).filter(|n| *n <= 262144).is_none() {
            return Err("glyph pixel budget exceeded".into());
        }
        put16(&mut directory, dense);
        put16(&mut directory, width as u16);
        put16(&mut directory, height as u16);
        put16(&mut directory, 0);
        put32(&mut directory, pixels.len() as u32);
        let mapping = mappings.get(id).unwrap_or(&fallback);
        for pixel in rgba {
            pixels.push(*mapping.get(&pixel).ok_or_else(|| {
                format!("glyph color absent from material schema: {}", path.display())
            })?);
        }
    }
    let pixel_count = pixels.len();
    directory.extend(pixels);
    let mut palettes = HashMap::new();
    let mut palette_ids = HashMap::new();
    for (dense, row) in palette_rows.iter_mut().enumerate() {
        let slot = integer(row, "index")?;
        let id = row.get("palette_id").and_then(Value::as_str);
        if palettes.insert(slot, dense as u8).is_some() {
            return Err("duplicate palette slot".into());
        }
        if let Some(id) = id
            && palette_ids.insert(id.to_owned(), dense as u8).is_some()
        {
            return Err("duplicate palette identity".into());
        }
        let colors = rows(&row["palette"], "rgba8888")?;
        for i in 0..24 {
            directory.extend_from_slice(
                &colors.get(i).map(color).transpose()?.unwrap_or(0).to_be_bytes(),
            );
        }
        row["index"] = json!(dense);
    }
    let runtime_metadata = json!({"version":1,"specialization":specialization,"tile_size":tile_size,"glyph_count":artifacts.len(),"pixel_count":pixel_count,"palette_count":palette_rows.len(),"palette_authored":palette_rows.len(),"codec":{}});
    let mut tooling_metadata = runtime_metadata.clone();
    let mut pipeline = output["pipeline"].clone();
    pipeline["palettes"] = json!(palette_rows);
    tooling_metadata["pipeline"] = pipeline;
    tooling_metadata["glyph_indices"] = json!(glyph_ids);
    Ok(GlyphPacked {
        payload: directory,
        runtime_metadata,
        tooling_metadata,
        glyphs,
        glyph_ids,
        palettes,
        palette_ids,
        specialization,
        tile_size,
    })
}

pub(crate) fn pack_scene(
    path: &Path,
    banks: &HashMap<u32, GlyphPacked>,
    bank_ids: &HashMap<String, u32>,
) -> Result<ScenePacked, SceneFailure> {
    let doc: Value =
        serde_json::from_reader(File::open(path).map_err(|e| format!("{}: {e}", path.display()))?)
            .map_err(|e| format!("{}: {e}", path.display()))?;
    if doc.get("format").and_then(Value::as_str).unwrap_or("SCENE/tilemap_v1") != "SCENE/tilemap_v1"
    {
        return Err("invalid scene format".into());
    }
    let version = integer(&doc, "version")?;
    if version == 0 || version > u16::MAX as u32 {
        return Err("invalid scene version".into());
    }
    let layers = rows(&doc, "layers")?;
    if layers.len() != 4 {
        return Err("scene requires four layers".into());
    }
    let active = |v: &Value| v.get("active").and_then(Value::as_bool).unwrap_or(false);
    let bank_id = |v: &Value, layer: usize| -> Result<u32, SceneFailure> {
        if let Some(uuid) = v.get("glyph_bank_uuid") {
            if v.get("glyph_asset_id").is_some() {
                return Err("ambiguous glyph bank identity".into());
            }
            let uuid = uuid.as_str().filter(|s| !s.is_empty()).ok_or("invalid glyph bank uuid")?;
            bank_ids.get(uuid).copied().ok_or_else(|| {
                scene_failure(
                    "SCENE_BANK_UNAVAILABLE",
                    format!("Layer {layer} requires unavailable glyph bank {uuid}."),
                    json!({"bankUuid":uuid,"layer":layer}),
                )
            })
        } else {
            Ok(v.get("glyph_asset_id")
                .and_then(Value::as_u64)
                .and_then(|n| u32::try_from(n).ok())
                .unwrap_or(0))
        }
    };
    let fallback_index = layers
        .iter()
        .position(&active)
        .or_else(|| {
            layers.iter().position(|l| {
                l.get("glyph_bank_uuid").is_some()
                    || l.get("glyph_asset_id").and_then(Value::as_u64).unwrap_or(0) != 0
            })
        })
        .ok_or("scene has no glyph bank")?;
    let fallback_id = bank_id(&layers[fallback_index], fallback_index + 1)?;
    let mut payload = b"TMAP".to_vec();
    put16(&mut payload, version as u16);
    put16(&mut payload, 4);
    put32(&mut payload, 0);
    let mut decoded_size = 0usize;
    for (layer_index, layer) in layers.iter().enumerate() {
        let layer_number = layer_index + 1;
        let is_active = active(layer);
        let id = if is_active { bank_id(layer, layer_number)? } else { fallback_id };
        let tile_size = integer(layer, "tile_size")?;
        if tile_size > u8::MAX as u32 {
            return Err("scene tile size out of range".into());
        }
        let width = integer(layer, "width")?;
        let height = integer(layer, "height")?;
        let count =
            width.checked_mul(height).filter(|n| *n > 0).ok_or("invalid scene dimensions")?;
        let tiles = rows(layer, "tiles")?;
        if tiles.len() != count as usize {
            return Err("scene tile count does not match dimensions".into());
        }
        let bank = banks.get(&id);
        if let Some(bank) = bank.filter(|_| is_active) {
            if bank.specialization != "tilemap" {
                return Err(scene_failure(
                    "SCENE_BANK_SPECIALIZATION",
                    "Scene layers require a tilemap glyph bank.",
                    json!({"assetId":id}),
                ));
            }
            if bank.tile_size != tile_size {
                return Err(scene_failure(
                    "SCENE_BANK_TILE_SIZE",
                    "Scene layer tile size must match its glyph bank.",
                    json!({"assetId":id}),
                ));
            }
        }
        payload.push(is_active as u8);
        put32(&mut payload, id);
        payload.push(tile_size as u8);
        put16(&mut payload, 0);
        for field in ["parallax_factor_x", "parallax_factor_y"] {
            let n = layer.get(field).and_then(Value::as_f64).unwrap_or(0.0) as f32;
            if !n.is_finite() || n < 0.0 {
                return Err("invalid scene parallax".into());
            }
            payload.extend_from_slice(&n.to_le_bytes());
        }
        put32(&mut payload, width);
        put32(&mut payload, height);
        put32(&mut payload, count);
        put32(&mut payload, 0);
        decoded_size = decoded_size
            .checked_add(16 + tiles.len().checked_mul(8).ok_or("scene size overflow")?)
            .ok_or("scene size overflow")?;
        for (cell, tile) in tiles.iter().enumerate() {
            let tile_active = active(tile);
            let glyph_ref = tile.get("artifact_id");
            let palette_ref = tile.get("palette_ref");
            if glyph_ref.is_some() && tile.get("glyph_id").is_some()
                || palette_ref.is_some() && tile.get("palette_id").is_some()
            {
                return Err("ambiguous scene tile identity".into());
            }
            let glyph = tile.get("glyph_id").and_then(Value::as_u64).unwrap_or(0);
            let palette = tile.get("palette_id").and_then(Value::as_u64).unwrap_or(0);
            if glyph > u16::MAX as u64 || palette > u8::MAX as u64 {
                return Err("scene tile identity out of range".into());
            }
            let (glyph, palette) = if is_active && tile_active && bank.is_none() {
                // Older requests can carry a numeric bank that is not in this pack set.
                // Its numeric slots are already runtime values; symbolic IDs cannot be resolved.
                if let Some(palette_identity) = palette_ref {
                    palette_identity
                        .as_str()
                        .filter(|s| !s.trim().is_empty())
                        .ok_or("invalid palette identity")?;
                    return Err(unavailable_slot(
                        "SCENE_PALETTE_UNAVAILABLE",
                        "palette",
                        "paletteRef",
                        palette_identity.clone(),
                        (id, layer_number, cell, width),
                    ));
                }
                if let Some(glyph_identity) = glyph_ref {
                    glyph_identity
                        .as_str()
                        .filter(|s| !s.trim().is_empty())
                        .ok_or("invalid glyph identity")?;
                    return Err(unavailable_slot(
                        "SCENE_GLYPH_UNAVAILABLE",
                        "glyph",
                        "artifactId",
                        glyph_identity.clone(),
                        (id, layer_number, cell, width),
                    ));
                }
                (glyph as u16, palette as u8)
            } else if let Some(bank) = bank.filter(|_| is_active && tile_active) {
                let g = if let Some(glyph_identity) = glyph_ref {
                    *bank
                        .glyph_ids
                        .get(
                            glyph_identity
                                .as_str()
                                .filter(|s| !s.is_empty())
                                .ok_or("invalid glyph identity")?,
                        )
                        .ok_or_else(|| {
                            unavailable_slot(
                                "SCENE_GLYPH_UNAVAILABLE",
                                "glyph",
                                "artifactId",
                                glyph_identity.clone(),
                                (id, layer_number, cell, width),
                            )
                        })?
                } else {
                    *bank.glyphs.get(&(glyph as u32)).ok_or_else(|| {
                        unavailable_slot(
                            "SCENE_GLYPH_UNAVAILABLE",
                            "glyph",
                            "glyphId",
                            json!(glyph),
                            (id, layer_number, cell, width),
                        )
                    })?
                };
                let p = if let Some(palette_identity) = palette_ref {
                    *bank
                        .palette_ids
                        .get(
                            palette_identity
                                .as_str()
                                .filter(|s| !s.is_empty())
                                .ok_or("invalid palette identity")?,
                        )
                        .ok_or_else(|| {
                            unavailable_slot(
                                "SCENE_PALETTE_UNAVAILABLE",
                                "palette",
                                "paletteRef",
                                palette_identity.clone(),
                                (id, layer_number, cell, width),
                            )
                        })?
                } else {
                    *bank.palettes.get(&(palette as u32)).ok_or_else(|| {
                        unavailable_slot(
                            "SCENE_PALETTE_UNAVAILABLE",
                            "palette",
                            "paletteId",
                            json!(palette),
                            (id, layer_number, cell, width),
                        )
                    })?
                };
                (g, p)
            } else {
                (glyph as u16, palette as u8)
            };
            let mut flags = tile_active as u8;
            if tile.get("flip_x").and_then(Value::as_bool).unwrap_or(false) {
                flags |= 2;
            }
            if tile.get("flip_y").and_then(Value::as_bool).unwrap_or(false) {
                flags |= 4;
            }
            payload.push(flags);
            payload.push(palette);
            put16(&mut payload, glyph);
        }
    }
    Ok(ScenePacked {
        payload,
        decoded_size,
        runtime_metadata: json!({"version":version,"layer_count":4,"codec":{}}),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    static NEXT: AtomicU64 = AtomicU64::new(0);
    struct Fixture(std::path::PathBuf);
    impl Fixture {
        fn new() -> Self {
            let path = std::env::temp_dir().join(format!(
                "prometeu-glyph-test-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            std::fs::create_dir(&path).unwrap();
            Self(path)
        }
        fn glyph(&self) -> (Value, GlyphPacked) {
            let path = self.0.join("tile.png");
            let file = File::create(&path).unwrap();
            let mut encoder = png::Encoder::new(file, 8, 8);
            encoder.set_color(png::ColorType::Rgba);
            encoder.set_depth(png::BitDepth::Eight);
            let mut writer = encoder.write_header().unwrap();
            let pixels = (0..64)
                .flat_map(|i| if i % 2 == 0 { [0, 0, 0, 0] } else { [255, 0, 0, 255] })
                .collect::<Vec<_>>();
            writer.write_image_data(&pixels).unwrap();
            drop(writer);
            let hash = format!("{:x}", Sha256::digest(std::fs::read(path).unwrap()));
            let material = json!({"schemas":[{"schema_id":"base","status":"ok","version":1,"material_indices":{"0":"#00000000","1":"#FF0000FF"},"artifact_bindings":[{"artifact_id":"tile","fingerprint":hash}]}],"palettes":[]});
            std::fs::write(self.0.join("glyph-material.json"), material.to_string()).unwrap();
            let declaration = json!({"output":{"metadata":{"specialization":"tilemap","tile_size":"8x8"},"pipeline":{"palettes":[{"index":9,"palette_id":"color","palette":{"rgba8888":[0,-16776961]}}]}},"artifacts":[{"index":7,"artifact_id":"tile","file":"tile.png"}]});
            let packed = pack_glyph(&self.0, &declaration).unwrap();
            (declaration, packed)
        }
    }
    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn glyph_and_scene_resolve_sparse_authored_ids() {
        let fixture = Fixture::new();
        let (_, glyph) = fixture.glyph();
        assert_eq!(&glyph.payload[..12], &[0, 0, 8, 0, 8, 0, 0, 0, 0, 0, 0, 0]);
        assert_eq!(&glyph.payload[12..16], &[0, 1, 0, 1]);
        assert_eq!(glyph.payload.len(), 12 + 64 + 96);
        assert_eq!(glyph.tooling_metadata["glyph_indices"]["tile"], 0);
        let tile = json!({"active":true,"glyph_id":7,"palette_id":9});
        let layer = json!({"active":true,"glyph_bank_uuid":"bank","tile_size":8,"parallax_factor_x":1,"parallax_factor_y":1,"width":1,"height":1,"tiles":[tile]});
        let disabled = json!({"active":false,"tile_size":8,"width":1,"height":1,"tiles":[{}]});
        let request = json!({"version":1,"layers":[layer,disabled,disabled,disabled]});
        let path = fixture.0.join("scene-bank.pack-request.json");
        std::fs::write(&path, request.to_string()).unwrap();
        let mut banks = HashMap::new();
        banks.insert(42, glyph);
        let mut ids = HashMap::new();
        ids.insert("bank".to_string(), 42);
        let scene = pack_scene(&path, &banks, &ids).unwrap();
        assert_eq!(&scene.payload[..12], b"TMAP\x01\x00\x04\x00\0\0\0\0");
        assert_eq!(&scene.payload[44..48], &[1, 0, 0, 0]);
        assert_eq!(scene.decoded_size, 96);
        let mut invalid = request;
        invalid["layers"][0]["tiles"][0]["glyph_id"] = json!(8);
        std::fs::write(&path, invalid.to_string()).unwrap();
        assert!(pack_scene(&path, &banks, &ids).err().unwrap().code == "SCENE_GLYPH_UNAVAILABLE");
    }

    #[test]
    fn glyph_rejects_drifted_material_binding() {
        let fixture = Fixture::new();
        let (declaration, _) = fixture.glyph();
        let path = fixture.0.join("glyph-material.json");
        let mut material: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
        material["schemas"][0]["artifact_bindings"][0]["fingerprint"] = json!("drifted");
        std::fs::write(path, material.to_string()).unwrap();
        assert!(pack_glyph(&fixture.0, &declaration).err().unwrap().contains("drifted"));
    }
    #[test]
    fn png_samples_match_imageio_reference_for_linear_gray_and_16_bit() {
        let fixture = Fixture::new();
        let levels8 = [0u16, 31, 63, 127, 191, 255];
        let levels16 = [0u16, 8191, 16383, 32767, 49151, 65535];
        let cases: &[(png::ColorType, png::BitDepth, &[u16], &[u32])] = &[
            (
                png::ColorType::Grayscale,
                png::BitDepth::Eight,
                &levels8,
                &[0x000000ff, 0x626262ff, 0x888888ff, 0xbbbbbbff, 0xe0e0e0ff, 0xffffffff],
            ),
            (
                png::ColorType::GrayscaleAlpha,
                png::BitDepth::Eight,
                &levels8,
                &[0x000000ff, 0x626262e0, 0x888888c0, 0xbbbbbb80, 0xe0e0e040, 0xffffff00],
            ),
            (
                png::ColorType::Grayscale,
                png::BitDepth::Sixteen,
                &levels16,
                &[0x000000ff, 0x636363ff, 0x898989ff, 0xbcbcbcff, 0xe1e1e1ff, 0xffffffff],
            ),
            (
                png::ColorType::GrayscaleAlpha,
                png::BitDepth::Sixteen,
                &levels16,
                &[0x000000ff, 0x636363df, 0x898989bf, 0xbcbcbc80, 0xe1e1e140, 0xffffff00],
            ),
            (
                png::ColorType::Rgb,
                png::BitDepth::Sixteen,
                &levels16,
                &[0x000000ff, 0x202020ff, 0x404040ff, 0x7f7f7fff, 0xbfbfbfff, 0xffffffff],
            ),
            (
                png::ColorType::Rgba,
                png::BitDepth::Sixteen,
                &levels16,
                &[0x000000ff, 0x202020df, 0x404040bf, 0x7f7f7f80, 0xbfbfbf40, 0xffffff00],
            ),
        ];
        for (number, (kind, depth, levels, expected)) in cases.iter().enumerate() {
            let path = fixture.0.join(format!("case-{number}.png"));
            let file = File::create(&path).unwrap();
            let mut encoder = png::Encoder::new(file, 8, 8);
            encoder.set_color(*kind);
            encoder.set_depth(*depth);
            let mut writer = encoder.write_header().unwrap();
            let max = if *depth == png::BitDepth::Eight { 255 } else { 65535 };
            let channels = match kind {
                png::ColorType::Grayscale => 1,
                png::ColorType::GrayscaleAlpha => 2,
                png::ColorType::Rgb => 3,
                png::ColorType::Rgba => 4,
                _ => unreachable!(),
            };
            let mut pixels = Vec::new();
            for i in 0..64 {
                let value = levels[i % levels.len()];
                for channel in 0..channels {
                    let sample =
                        if matches!(kind, png::ColorType::GrayscaleAlpha | png::ColorType::Rgba)
                            && channel == channels - 1
                        {
                            max - value
                        } else {
                            value
                        };
                    if *depth == png::BitDepth::Eight {
                        pixels.push(sample as u8);
                    } else {
                        pixels.extend_from_slice(&sample.to_be_bytes());
                    }
                }
            }
            writer.write_image_data(&pixels).unwrap();
            drop(writer);
            let (_, _, actual) = png_rgba(&path).unwrap();
            assert_eq!(&actual[..expected.len()], *expected, "case {number}");
        }
    }
}
