//! Structural parsing and integrity checks for PGC v1 media.
use sha2::{Digest, Sha256};
use std::io::{self, Read, Seek, SeekFrom};

const PREFIX_SIZE: u64 = 512;
const FOOTER_SIZE: u64 = 36;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Section {
    pub offset: u64,
    pub length: u64,
    pub sha256: [u8; 32],
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Envelope {
    pub profile: u8,
    pub machine_revision: u32,
    pub sections: [Option<Section>; 5],
    pub size: u64,
}

#[derive(Debug)]
pub enum PgcError {
    Io(io::Error),
    Truncated,
    InvalidMagic,
    UnsupportedVersion(u16),
    InvalidStructure,
    Integrity { sha256: bool, crc32c: bool },
    SectionIntegrity(usize),
    MachineIncompatible { required: u32, available: u32 },
    MissingSection(usize),
    ForbiddenSection(usize),
    InvalidContent(usize),
}

fn read_exact(reader: &mut impl Read, bytes: &mut [u8]) -> Result<(), PgcError> {
    reader.read_exact(bytes).map_err(|error| {
        if error.kind() == io::ErrorKind::UnexpectedEof {
            PgcError::Truncated
        } else {
            PgcError::Io(error)
        }
    })
}

fn u64_at(bytes: &[u8]) -> u64 {
    u64::from_le_bytes(bytes.try_into().expect("fixed length"))
}

pub(crate) fn crc32c_update(mut crc: u32, bytes: &[u8]) -> u32 {
    for byte in bytes {
        crc ^= u32::from(*byte);
        for _ in 0..8 {
            crc = (crc >> 1) ^ (0x82f63b78 & (0u32.wrapping_sub(crc & 1)));
        }
    }
    crc
}

impl Envelope {
    pub fn read(reader: &mut (impl Read + Seek)) -> Result<Self, PgcError> {
        let size = reader.seek(SeekFrom::End(0)).map_err(PgcError::Io)?;
        reader.seek(SeekFrom::Start(0)).map_err(PgcError::Io)?;
        let mut identity = [0; 6];
        read_exact(reader, &mut identity)?;
        if &identity[..4] != b"PGC\0" {
            return Err(PgcError::InvalidMagic);
        }
        let version = u16::from_le_bytes([identity[4], identity[5]]);
        if version != 1 {
            return Err(PgcError::UnsupportedVersion(version));
        }
        if size < PREFIX_SIZE + FOOTER_SIZE {
            return Err(PgcError::Truncated);
        }
        let mut prefix = [0; PREFIX_SIZE as usize];
        prefix[..6].copy_from_slice(&identity);
        read_exact(reader, &mut prefix[6..])?;
        let profile = prefix[6];
        let machine_revision = u32::from_le_bytes(prefix[496..500].try_into().unwrap());
        if !(1..=2).contains(&profile)
            || prefix[7] != 0
            || u64_at(&prefix[8..16]) != size
            || prefix[256..496].iter().any(|byte| *byte != 0)
            || prefix[500..].iter().any(|byte| *byte != 0)
            || machine_revision == 0
        {
            return Err(PgcError::InvalidStructure);
        }
        let mut sections = [None; 5];
        let mut ranges = Vec::new();
        for (index, section) in sections.iter_mut().enumerate() {
            let start = 16 + index * 48;
            let descriptor = &prefix[start..start + 48];
            if descriptor.iter().all(|byte| *byte == 0) {
                continue;
            }
            let offset = u64_at(&descriptor[..8]);
            let length = u64_at(&descriptor[8..16]);
            let end = offset.checked_add(length).ok_or(PgcError::InvalidStructure)?;
            if length == 0 || offset < PREFIX_SIZE || end > size - FOOTER_SIZE {
                return Err(PgcError::InvalidStructure);
            }
            let sha256 = descriptor[16..48].try_into().unwrap();
            *section = Some(Section { offset, length, sha256 });
            ranges.push((offset, end));
        }
        ranges.sort_unstable();
        let mut cursor = PREFIX_SIZE;
        for (start, end) in ranges {
            if start != cursor {
                return Err(PgcError::InvalidStructure);
            }
            cursor = end;
        }
        if cursor != size - FOOTER_SIZE {
            return Err(PgcError::InvalidStructure);
        }
        Ok(Self { profile, machine_revision, sections, size })
    }

    /// Check both global digests in a single bounded pass.
    pub fn verify_integrity(&self, reader: &mut (impl Read + Seek)) -> Result<(), PgcError> {
        reader.seek(SeekFrom::Start(0)).map_err(PgcError::Io)?;
        let mut remaining = self.size - FOOTER_SIZE;
        let mut sha = Sha256::new();
        let mut crc = !0u32;
        let mut buffer = [0; 16384];
        while remaining != 0 {
            let count = remaining.min(buffer.len() as u64) as usize;
            read_exact(reader, &mut buffer[..count])?;
            sha.update(&buffer[..count]);
            crc = crc32c_update(crc, &buffer[..count]);
            remaining -= count as u64;
        }
        let mut footer = [0; FOOTER_SIZE as usize];
        read_exact(reader, &mut footer)?;
        let digest: [u8; 32] = sha.finalize().into();
        let sha_mismatch = digest != footer[..32];
        let crc_mismatch = !crc != u32::from_le_bytes(footer[32..].try_into().unwrap());
        if sha_mismatch || crc_mismatch {
            return Err(PgcError::Integrity { sha256: sha_mismatch, crc32c: crc_mismatch });
        }
        Ok(())
    }

    pub fn verify_section(
        &self,
        reader: &mut (impl Read + Seek),
        index: usize,
    ) -> Result<(), PgcError> {
        let section =
            self.sections.get(index).copied().flatten().ok_or(PgcError::InvalidStructure)?;
        reader.seek(SeekFrom::Start(section.offset)).map_err(PgcError::Io)?;
        let mut remaining = section.length;
        let mut sha = Sha256::new();
        let mut buffer = [0; 16384];
        while remaining != 0 {
            let count = remaining.min(buffer.len() as u64) as usize;
            read_exact(reader, &mut buffer[..count])?;
            sha.update(&buffer[..count]);
            remaining -= count as u64;
        }
        let digest: [u8; 32] = sha.finalize().into();
        if digest != section.sha256 {
            return Err(PgcError::SectionIntegrity(index));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    const PLAYER: &[u8] = include_bytes!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../../test-fixtures/pgc/structural-profile-1.pgc"
    ));
    const COLLECTION: &[u8] = include_bytes!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../../test-fixtures/pgc/structural-profile-2.pgc"
    ));

    #[test]
    fn independent_structural_vectors_verify_for_both_profiles() {
        assert_eq!(!crc32c_update(!0, b"123456789"), 0xe3069283);
        for (profile, bytes) in [(1, PLAYER), (2, COLLECTION)] {
            let mut reader = Cursor::new(bytes);
            let envelope = Envelope::read(&mut reader).unwrap();
            assert_eq!(envelope.profile, profile);
            envelope.verify_integrity(&mut reader).unwrap();
            for i in 0..5 {
                if envelope.sections[i].is_some() {
                    envelope.verify_section(&mut reader, i).unwrap();
                }
            }
        }
    }

    #[test]
    fn structure_and_global_integrity_fail_independently() {
        let mut bytes = COLLECTION.to_vec();
        bytes[256] = 1;
        assert!(matches!(
            Envelope::read(&mut Cursor::new(&bytes)),
            Err(PgcError::InvalidStructure)
        ));
        let mut bytes = COLLECTION.to_vec();
        let last = bytes.len() - 1;
        bytes[last] ^= 1;
        let mut reader = Cursor::new(bytes);
        let envelope = Envelope::read(&mut reader).unwrap();
        assert!(matches!(
            envelope.verify_integrity(&mut reader),
            Err(PgcError::Integrity { sha256: false, crc32c: true })
        ));
    }

    #[test]
    fn accepts_permuted_sections_and_rejects_overlaps_and_overflow() {
        let mut bytes = COLLECTION.to_vec();
        let first = bytes[16..64].to_vec();
        let second = bytes[64..112].to_vec();
        bytes[16..64].copy_from_slice(&second);
        bytes[64..112].copy_from_slice(&first);
        assert!(Envelope::read(&mut Cursor::new(&bytes)).is_ok());

        let mut overlap = COLLECTION.to_vec();
        overlap[64..72].copy_from_slice(&512u64.to_le_bytes());
        assert!(matches!(
            Envelope::read(&mut Cursor::new(overlap)),
            Err(PgcError::InvalidStructure)
        ));

        let mut overflow = COLLECTION.to_vec();
        overflow[16..24].copy_from_slice(&u64::MAX.to_le_bytes());
        assert!(matches!(
            Envelope::read(&mut Cursor::new(overflow)),
            Err(PgcError::InvalidStructure)
        ));
    }
}
