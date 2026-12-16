//! Deterministic PGC v1 publication from a validated cartridge build.
use crate::cartridge_loader::DirectoryCartridgeLoader;
use crate::pgc::crc32c_update;
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

static NEXT_TEMP: AtomicU64 = AtomicU64::new(0);
const COVER_BYTES: usize = 192 * 256 * 3;

pub struct Collection<'a> {
    pub developer: &'a str,
    pub description: &'a str,
    pub cover_rgb: &'a [u8],
}

#[derive(Serialize)]
struct Information<'a> {
    developer: &'a str,
    description: &'a str,
}

enum Source {
    File(PathBuf),
    Bytes(Vec<u8>),
}

impl Source {
    fn open(&self) -> io::Result<Box<dyn Read + '_>> {
        match self {
            Self::File(path) => Ok(Box::new(File::open(path)?)),
            Self::Bytes(bytes) => Ok(Box::new(bytes.as_slice())),
        }
    }
}

struct Descriptor {
    offset: u64,
    length: u64,
    hash: [u8; 32],
}

fn invalid(message: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message.into())
}

fn read_source(
    source: &Source,
    mut consume: impl FnMut(&[u8]) -> io::Result<()>,
) -> io::Result<(u64, [u8; 32])> {
    let mut reader = source.open()?;
    let mut hash = Sha256::new();
    let mut length = 0u64;
    let mut buffer = [0; 16384];
    loop {
        let count = reader.read(&mut buffer)?;
        if count == 0 {
            break;
        }
        length =
            length.checked_add(count as u64).ok_or_else(|| invalid("section length overflow"))?;
        hash.update(&buffer[..count]);
        consume(&buffer[..count])?;
    }
    if length == 0 {
        return Err(invalid("section must not be empty"));
    }
    Ok((length, hash.finalize().into()))
}

/// Publish atomically beside the destination, preserving an existing output on failure.
pub fn publish(
    build: &Path,
    destination: &Path,
    machine_revision: u32,
    collection: Option<Collection<'_>>,
) -> io::Result<()> {
    if machine_revision == 0 {
        return Err(invalid("machine revision must be positive"));
    }
    let cartridge = DirectoryCartridgeLoader::load(build)
        .map_err(|error| invalid(format!("invalid build: {error:?}")))?;
    if cartridge.app_mode != crate::app_mode::AppMode::Game {
        return Err(invalid("PGC requires a Game build"));
    }
    let information = if let Some(details) = &collection {
        if details.developer.trim().is_empty() || details.description.trim().is_empty() {
            return Err(invalid("developer and description are required"));
        }
        if details.cover_rgb.len() != COVER_BYTES {
            return Err(invalid("cover must contain 192 × 256 RGB8 pixels"));
        }
        let json = serde_json::to_vec(&Information {
            developer: details.developer,
            description: details.description,
        })
        .map_err(io::Error::other)?;
        if json.len() > 4096 {
            return Err(invalid("collection information exceeds 4096 bytes"));
        }
        let mut bytes = vec![0; 32];
        bytes.extend(json);
        Some(bytes)
    } else {
        None
    };
    let asset = build.join("assets.pa");
    let sources = [
        Some(Source::File(build.join("manifest.json"))),
        Some(Source::File(build.join("program.pbx"))),
        asset.is_file().then_some(Source::File(asset)),
        information.map(Source::Bytes),
        collection.as_ref().map(|details| Source::Bytes(details.cover_rgb.to_vec())),
    ];
    let mut offset = 512u64;
    let mut descriptors = Vec::new();
    for source in &sources {
        if let Some(source) = source {
            let (length, hash) = read_source(source, |_| Ok(()))?;
            descriptors.push(Some(Descriptor { offset, length, hash }));
            offset = offset.checked_add(length).ok_or_else(|| invalid("PGC length overflow"))?;
        } else {
            descriptors.push(None);
        }
    }
    let size = offset.checked_add(36).ok_or_else(|| invalid("PGC length overflow"))?;
    let mut prefix = [0u8; 512];
    prefix[..4].copy_from_slice(b"PGC\0");
    prefix[4..6].copy_from_slice(&1u16.to_le_bytes());
    prefix[6] = if collection.is_some() { 2 } else { 1 };
    prefix[8..16].copy_from_slice(&size.to_le_bytes());
    prefix[496..500].copy_from_slice(&machine_revision.to_le_bytes());
    for (index, descriptor) in descriptors.iter().enumerate() {
        if let Some(descriptor) = descriptor {
            let at = 16 + 48 * index;
            prefix[at..at + 8].copy_from_slice(&descriptor.offset.to_le_bytes());
            prefix[at + 8..at + 16].copy_from_slice(&descriptor.length.to_le_bytes());
            prefix[at + 16..at + 48].copy_from_slice(&descriptor.hash);
        }
    }
    let parent =
        destination.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let filename =
        format!(".pgc-{}-{}.tmp", std::process::id(), NEXT_TEMP.fetch_add(1, Ordering::Relaxed));
    let temp = parent.join(filename);
    let mut file = OpenOptions::new().write(true).create_new(true).open(&temp)?;
    let result = (|| {
        let mut hash = Sha256::new();
        let mut crc = !0u32;
        {
            let mut write = |bytes: &[u8]| -> io::Result<()> {
                file.write_all(bytes)?;
                hash.update(bytes);
                crc = crc32c_update(crc, bytes);
                Ok(())
            };
            write(&prefix)?;
            for (source, descriptor) in sources.iter().zip(&descriptors) {
                if let (Some(source), Some(descriptor)) = (source, descriptor) {
                    let (length, digest) = read_source(source, &mut write)?;
                    if length != descriptor.length || digest != descriptor.hash {
                        return Err(invalid("build changed during publication"));
                    }
                }
            }
        }
        file.write_all(&hash.finalize())?;
        file.write_all(&(!crc).to_le_bytes())?;
        file.sync_all()?;
        drop(file);
        crate::cartridge_loader::PackedCartridgeLoader::load_pgc(&temp, machine_revision, true)
            .map_err(|error| {
                invalid(format!("generated cartridge failed validation: {error:?}"))
            })?;
        fs::rename(&temp, destination)
    })();
    if result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scene_capability_survives_pgc_publishing_and_loading() {
        let root = std::env::temp_dir().join(format!(
            "pgc-scene-{}-{}",
            std::process::id(),
            NEXT_TEMP.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&root).unwrap();
        let manifest = format!(
            "{{\"magic\":\"PMTU\",\"cartridge_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000000003e9\",\"identity_sha256\":\"{}\",\"title\":\"Scene\",\"app_version\":\"1.0.0\",\"app_mode\":\"Game\",\"capabilities\":[\"scene\"]}}",
            "0".repeat(64)
        );
        fs::write(root.join("manifest.json"), manifest).unwrap();
        fs::write(root.join("program.pbx"), [1, 2, 3]).unwrap();
        let path = root.join("output.pgc");
        publish(&root, &path, 1, None).unwrap();
        let cart =
            crate::cartridge_loader::PackedCartridgeLoader::load_pgc(&path, 1, true).unwrap();
        assert_eq!(cart.capabilities, crate::syscalls::caps::SCENE);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn publishes_both_profiles_matching_independent_vectors() {
        let root = std::env::temp_dir().join(format!(
            "pgc-writer-{}-{}",
            std::process::id(),
            NEXT_TEMP.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&root).unwrap();
        let manifest = format!(
            "{{\"magic\":\"PMTU\",\"cartridge_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000000003e9\",\"identity_sha256\":\"{}\",\"title\":\"Vector\",\"app_version\":\"1.0.0\",\"app_mode\":\"Game\"}}",
            "0".repeat(64)
        );
        fs::write(root.join("manifest.json"), manifest).unwrap();
        fs::write(root.join("program.pbx"), [1, 2, 3]).unwrap();
        let path = root.join("output.pgc");
        publish(&root, &path, 1, None).unwrap();
        assert_eq!(
            fs::read(&path).unwrap(),
            include_bytes!(concat!(
                env!("CARGO_MANIFEST_DIR"),
                "/../../../test-fixtures/pgc/loader-player.pgc"
            ))
        );
        let cover = vec![0; COVER_BYTES];
        publish(
            &root,
            &path,
            1,
            Some(Collection {
                developer: "Developer",
                description: "Description",
                cover_rgb: &cover,
            }),
        )
        .unwrap();
        assert_eq!(
            fs::read(&path).unwrap(),
            include_bytes!(concat!(
                env!("CARGO_MANIFEST_DIR"),
                "/../../../test-fixtures/pgc/loader-collection.pgc"
            ))
        );
        let before = fs::read(&path).unwrap();
        assert!(
            publish(
                &root,
                &path,
                1,
                Some(Collection { developer: "", description: "Description", cover_rgb: &cover })
            )
            .is_err()
        );
        assert_eq!(fs::read(&path).unwrap(), before);
        fs::remove_dir_all(root).unwrap();
    }
}
