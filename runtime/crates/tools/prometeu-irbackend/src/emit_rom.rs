use std::collections::HashMap;

use prometeu_bytecode::{
    load_limits::LoadBudget,
    model::ConstantPoolEntry,
    registry_codec::{encode_envelope, PbxEnvelope, SectionData},
};

use crate::{fail, wire::irbackend::Backend, AdmissionError};

pub(crate) fn link_rom(
    source: &Backend,
    constants: &mut Vec<ConstantPoolEntry>,
) -> Result<Option<Vec<u8>>, AdmissionError> {
    if source.rom_assets.is_empty() {
        return Ok(None);
    }
    let invalid = |message| fail("rom", "backend.rom_assets", message);
    let mut indices = HashMap::new();
    for (index, entry) in constants.iter().enumerate() {
        if let ConstantPoolEntry::String(text) = entry {
            indices.entry(text.clone()).or_insert(index);
        }
    }
    let mut payloads = Vec::with_capacity(source.rom_assets.len());
    let mut previous = 0;
    let mut offset = 0u32;
    let count =
        u32::try_from(source.rom_assets.len()).map_err(|_| invalid("asset count overflow"))?;
    let mut out = Vec::new();
    out.extend_from_slice(&count.to_le_bytes());
    for asset in &source.rom_assets {
        let id = asset.id.ok_or_else(|| invalid("missing asset id"))?;
        if id <= previous {
            return Err(invalid("ROM assets must have unique ascending IDs"));
        }
        previous = id;
        let mut bytes = asset.payload.clone().ok_or_else(|| invalid("missing asset payload"))?;
        let size = u32::try_from(bytes.len()).map_err(|_| invalid("asset size overflow"))?;
        for relocation in &asset.relocations {
            let at =
                relocation.offset.ok_or_else(|| invalid("missing relocation offset"))? as usize;
            let end = at
                .checked_add(4)
                .filter(|&end| end <= bytes.len())
                .ok_or_else(|| invalid("invalid relocation offset"))?;
            let index = if let Some(&index) = indices.get(&relocation.text) {
                index
            } else {
                let index = constants.len();
                constants.push(ConstantPoolEntry::String(relocation.text.clone()));
                indices.insert(relocation.text.clone(), index);
                index
            };
            let index = u32::try_from(index).map_err(|_| invalid("constant index overflow"))?;
            bytes[at..end].copy_from_slice(&index.to_le_bytes());
        }
        out.extend_from_slice(&id.to_le_bytes());
        out.extend_from_slice(&offset.to_le_bytes());
        out.extend_from_slice(&size.to_le_bytes());
        offset = offset.checked_add(size).ok_or_else(|| invalid("ROM size overflow"))?;
        payloads.push(bytes);
    }
    for bytes in payloads {
        out.extend_from_slice(&bytes);
    }
    Ok(Some(out))
}

pub(crate) fn append(module: Vec<u8>, rom: Option<Vec<u8>>) -> Result<Vec<u8>, AdmissionError> {
    let Some(rom) = rom else { return Ok(module) };
    let error = |e: prometeu_bytecode::load_limits::LoadFailure| fail("rom", "pbx", e.to_string());
    let mut budget = LoadBudget::new(Default::default());
    let envelope = PbxEnvelope::parse(&module, &mut budget).map_err(error)?;
    let mut sections = Vec::new();
    for kind in 0..9 {
        if let Some(section) = envelope.section(kind) {
            sections.push(SectionData { kind, bytes: section.bytes });
        }
    }
    sections.push(SectionData { kind: 9, bytes: &rom });
    let mut budget = LoadBudget::new(Default::default());
    encode_envelope(&sections, &mut budget).map_err(error)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wire::irbackend::{Relocation, RomAsset};

    #[test]
    fn links_strings_in_asset_order_and_reuses_first_constant() {
        let mut source = Backend::new();
        let mut asset = RomAsset::new();
        asset.id = Some(7);
        asset.payload = Some(vec![0; 12]);
        for (offset, text) in [(0, "old"), (4, "new"), (8, "new")] {
            let mut relocation = Relocation::new();
            relocation.offset = Some(offset);
            relocation.text = text.into();
            asset.relocations.push(relocation);
        }
        source.rom_assets.push(asset);
        let mut constants =
            vec![ConstantPoolEntry::String("old".into()), ConstantPoolEntry::String("old".into())];
        let bytes = link_rom(&source, &mut constants).unwrap().unwrap();
        assert_eq!(constants.len(), 3);
        assert_eq!(
            bytes,
            [1u32, 7, 0, 12, 0, 2, 2].into_iter().flat_map(u32::to_le_bytes).collect::<Vec<_>>()
        );
    }

    #[test]
    fn rejects_out_of_order_assets() {
        let mut source = Backend::new();
        for id in [2, 1] {
            let mut asset = RomAsset::new();
            asset.id = Some(id);
            asset.payload = Some(vec![]);
            source.rom_assets.push(asset);
        }
        assert!(link_rom(&source, &mut vec![]).is_err());
    }
}
