//! Format authority shared by complete-buffer and bounded resumable decoding.
use super::*;

pub(super) fn legacy_glyph(entry: &AssetEntry) -> bool {
    entry.metadata.get("version").is_none()
        && entry.metadata.get("width").is_some()
        && entry.metadata.get("height").is_some()
}

pub(super) fn glyph_layout(
    entry: &AssetEntry,
) -> Result<(TileSize, usize, usize, usize, usize, usize), String> {
    let meta = entry.metadata_as_glyph_bank()?;
    if !legacy_glyph(entry) {
        return Err("Unsupported GLYPH version".into());
    }

    let tile_size = match meta.tile_size {
        8 => TileSize::Size8,
        16 => TileSize::Size16,
        32 => TileSize::Size32,
        _ => return Err(format!("Invalid tile_size: {}", meta.tile_size)),
    };

    let palette_count = meta.palette_count as usize;
    if !(1..=GLYPH_BANK_MAX_PALETTE_COUNT_V1).contains(&palette_count) {
        return Err(format!("Invalid palette_count: {}", meta.palette_count));
    }

    let width = meta.width as usize;
    let height = meta.height as usize;

    let logical_pixels = width.checked_mul(height).ok_or("GlyphBank dimensions overflow")?;
    let serialized_pixel_bytes = logical_pixels.div_ceil(2);
    let palette_bytes = palette_count
        .checked_mul(GLYPH_BANK_PALETTE_BYTES_PER_PALETTE)
        .ok_or("GlyphBank palette size overflow")?;
    let serialized_size = serialized_pixel_bytes
        .checked_add(palette_bytes)
        .ok_or("GlyphBank serialized size overflow")?;
    let decoded_size =
        logical_pixels.checked_add(palette_bytes).ok_or("GlyphBank decoded size overflow")?;

    if entry.size != serialized_size as u64 {
        return Err(format!(
            "Invalid GLYPHBANK serialized size: expected {}, got {}",
            serialized_size, entry.size
        ));
    }

    if entry.decoded_size != decoded_size as u64 {
        return Err(format!(
            "Invalid GLYPHBANK decoded_size: expected {}, got {}",
            decoded_size, entry.decoded_size
        ));
    }

    Ok((tile_size, width, height, serialized_pixel_bytes, palette_count, palette_bytes))
}

pub(super) fn append_pixels(pixels: &mut Vec<u8>, bytes: &[u8], logical: usize) {
    for &packed in bytes {
        if pixels.len() < logical {
            pixels.push(packed >> 4);
        }
        if pixels.len() < logical {
            pixels.push(packed & 15);
        }
    }
}
pub(super) fn write_palettes(palettes: &mut [[Color; 24]], position: usize, bytes: &[u8]) {
    for (i, rgba) in bytes.as_chunks::<4>().0.iter().enumerate() {
        let at = position / 4 + i;
        palettes[at / 16][at % 16] = Color::rgba(rgba[0], rgba[1], rgba[2], rgba[3]);
    }
}
pub(super) fn glyph_v1_size(entry: &AssetEntry) -> Result<usize, String> {
    let meta = entry.metadata_as_glyph_bank()?;
    if entry.metadata.get("version").is_none() || meta.version != 1 {
        return Err("Unsupported GLYPH version".into());
    }
    let valid_kind = match meta.specialization.as_str() {
        "sprite" | "ui" => meta.tile_size == 0,
        "tilemap" => matches!(meta.tile_size, 8 | 16 | 32 | 64 | 128),
        _ => false,
    };
    if !valid_kind
        || meta.glyph_count > 65536
        || meta.pixel_count > 262144
        || !(1..=64).contains(&meta.palette_count)
    {
        return Err("Invalid GLYPH v1 metadata".into());
    }
    let size = meta.glyph_count as usize * 12
        + meta.pixel_count as usize
        + meta.palette_count as usize * 96;
    if entry.size != size as u64 || entry.decoded_size != size as u64 {
        return Err("Invalid GLYPH v1 size".into());
    }
    Ok(size)
}

pub(super) fn glyph_v1(entry: &AssetEntry, bytes: &[u8]) -> Result<GlyphBank, String> {
    use prometeu_hal::glyph_bank::{GlyphPixels, GlyphSpecialization};
    let size = glyph_v1_size(entry)?;
    if bytes.len() != size {
        return Err("Invalid GLYPH v1 payload length".into());
    }
    let meta = entry.metadata_as_glyph_bank()?;
    let kind = match meta.specialization.as_str() {
        "sprite" => GlyphSpecialization::Sprite,
        "ui" => GlyphSpecialization::Ui,
        "tilemap" => GlyphSpecialization::Tilemap,
        _ => unreachable!(),
    };
    let tile_size = match meta.tile_size {
        16 => TileSize::Size16,
        32 => TileSize::Size32,
        64 => TileSize::Size64,
        128 => TileSize::Size128,
        _ => TileSize::Size8,
    };
    let mut records = Vec::with_capacity(meta.glyph_count as usize);
    let mut offset = 0usize;
    for (index, record) in
        bytes[..meta.glyph_count as usize * 12].as_chunks::<12>().0.iter().enumerate()
    {
        let id = u16::from_le_bytes([record[0], record[1]]);
        let width = u16::from_le_bytes([record[2], record[3]]);
        let height = u16::from_le_bytes([record[4], record[5]]);
        let reserved = u16::from_le_bytes([record[6], record[7]]);
        let declared = u32::from_le_bytes(record[8..12].try_into().unwrap());
        if reserved != 0
            || width == 0
            || height == 0
            || width % 8 != 0
            || height % 8 != 0
            || id as usize != index
            || declared as usize != offset
            || (kind == GlyphSpecialization::Tilemap
                && (width as u32 != meta.tile_size || height as u32 != meta.tile_size))
        {
            return Err("Invalid GLYPH v1 directory".into());
        }
        offset = offset.checked_add(width as usize * height as usize).ok_or("GLYPH v1 overflow")?;
        if offset > meta.pixel_count as usize {
            return Err("Invalid GLYPH v1 extent".into());
        }
        records.push((width, height, declared as usize));
    }
    if offset != meta.pixel_count as usize {
        return Err("Invalid GLYPH v1 pixel count".into());
    }
    let start = meta.glyph_count as usize * 12;
    let pixels = &bytes[start..start + offset];
    if pixels.iter().any(|&p| p >= 24) {
        return Err("Invalid GLYPH v1 palette index".into());
    }
    let mut palettes = vec![[Color::BLACK; 24]; meta.palette_count as usize];
    for (i, rgba) in bytes[start + offset..].as_chunks::<4>().0.iter().enumerate() {
        palettes[i / 24][i % 24] = Color::rgba(rgba[0], rgba[1], rgba[2], rgba[3]);
    }
    let glyphs = records
        .into_iter()
        .map(|(width, height, offset)| {
            let end = offset + width as usize * height as usize;
            GlyphPixels { width, height, pixels: pixels[offset..end].into() }
        })
        .collect();
    Ok(GlyphBank { tile_size, specialization: Some(kind), glyphs, palettes })
}

pub(super) fn payload_size(entry: &AssetEntry, actual: usize) -> Result<(), String> {
    if actual as u64 != entry.size {
        return Err("Invalid asset payload size".into());
    }
    Ok(())
}
pub(super) fn tilemap_metadata(entry: &AssetEntry) -> Result<(), String> {
    entry.metadata_as_tilemap_bank().map(|_| ())
}
pub(super) fn empty_layers() -> [TilemapLayer; 1] {
    std::array::from_fn(|_| TilemapLayer {
        active: false,
        glyph_asset_id: 0,
        tile_size: TileSize::Size8,
        parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
        tilemap: TileMap { width: 0, height: 0, tiles: Vec::new() },
    })
}
pub(super) fn tilemap_header(bytes: &[u8]) -> Result<(), String> {
    if bytes.len() < TILEMAP_HEADER_BYTES_V1 {
        return Err("Buffer too small for TILEMAP".into());
    }
    if bytes[..4] != TILEMAP_PAYLOAD_MAGIC_V1 {
        return Err("Invalid TILEMAP magic".into());
    }
    let version = u16::from_le_bytes([bytes[4], bytes[5]]);
    if version != TILEMAP_PAYLOAD_VERSION_V1 {
        return Err(format!("Unsupported TILEMAP version: {version}"));
    }
    let count = u16::from_le_bytes([bytes[6], bytes[7]]) as usize;
    if count != TILEMAP_LAYER_COUNT_V1 {
        return Err(format!("Invalid TILEMAP layer count: {count}"));
    }
    if bytes[8..12].iter().any(|byte| *byte != 0) {
        return Err("Invalid TILEMAP header reserved bytes".into());
    }
    Ok(())
}
pub(super) fn tilemap_layer(
    bytes: &[u8],
    position: usize,
    payload_len: u64,
    decoded: &mut usize,
) -> Result<TilemapLayer, String> {
    if bytes.len() < TILEMAP_LAYER_HEADER_BYTES_V1 {
        return Err("Buffer too small for TILEMAP layer header".into());
    }
    if bytes[0] & !1 != 0 || bytes[6..8].iter().chain(bytes[28..32].iter()).any(|byte| *byte != 0) {
        return Err("Invalid TILEMAP layer flags or reserved bytes".into());
    }
    let u32at = |at| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
    let tile_size = match bytes[5] {
        8 => TileSize::Size8,
        16 => TileSize::Size16,
        32 => TileSize::Size32,
        64 => TileSize::Size64,
        128 => TileSize::Size128,
        other => return Err(format!("Invalid TILEMAP tile size: {other}")),
    };
    let x = f32::from_le_bytes(bytes[8..12].try_into().unwrap());
    let y = f32::from_le_bytes(bytes[12..16].try_into().unwrap());
    if !x.is_finite() || !y.is_finite() {
        return Err("Invalid TILEMAP parallax_factor".into());
    }
    let width = u32at(16) as usize;
    let height = u32at(20) as usize;
    let count = u32at(24) as usize;
    let expected = width.checked_mul(height).ok_or("TILEMAP tile count overflow")?;
    if count != expected {
        return Err(format!(
            "Invalid TILEMAP tile count for layer: expected {expected}, got {count}"
        ));
    }
    let end = count
        .checked_mul(TILEMAP_TILE_RECORD_BYTES_V1)
        .and_then(|n| position.checked_add(n))
        .ok_or("TILEMAP payload overflow")?;
    if end as u64 > payload_len {
        return Err("Buffer too small for TILEMAP tile data".into());
    }
    *decoded = decoded
        .checked_add(TILEMAP_DECODED_LAYER_OVERHEAD_BYTES_V1)
        .and_then(|n| count.checked_mul(size_of::<Tile>()).and_then(|b| n.checked_add(b)))
        .ok_or("TILEMAP decoded_size overflow")?;
    Ok(TilemapLayer {
        active: bytes[0] & 1 != 0,
        glyph_asset_id: i32::from_le_bytes(bytes[1..5].try_into().unwrap()),
        tile_size,
        parallax_factor: ParallaxFactor { x, y },
        tilemap: TileMap { width, height, tiles: Vec::with_capacity(count) },
    })
}
pub(super) fn append_tiles(tiles: &mut Vec<Tile>, bytes: &[u8]) -> Result<(), String> {
    if !bytes.len().is_multiple_of(TILEMAP_TILE_RECORD_BYTES_V1)
        || bytes.as_chunks::<TILEMAP_TILE_RECORD_BYTES_V1>().0.iter().any(|tile| tile[0] & !7 != 0)
    {
        return Err("Invalid TILEMAP tile flags or record length".into());
    }
    tiles.extend(bytes.as_chunks::<TILEMAP_TILE_RECORD_BYTES_V1>().0.iter().map(|b| Tile {
        active: b[0] & 1 != 0,
        glyph: Glyph { glyph_id: u16::from_le_bytes([b[2], b[3]]), palette_id: b[1] },
        flip_x: b[0] & 2 != 0,
        flip_y: b[0] & 4 != 0,
    }));
    Ok(())
}
pub(super) fn tilemap_finish(
    entry: &AssetEntry,
    position: usize,
    decoded: usize,
) -> Result<(), String> {
    payload_size(entry, position)?;
    if decoded as u64 != entry.decoded_size {
        return Err(format!(
            "Invalid TILEMAP decoded_size: expected {decoded}, got {}",
            entry.decoded_size
        ));
    }
    Ok(())
}

#[cfg(test)]
pub(super) mod tests;
