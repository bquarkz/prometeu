use crate::asset::{AssetEntry, BankType};
use crate::cartridge::{
    ASSETS_PA_MAGIC, ASSETS_PA_PRELUDE_SIZE, ASSETS_PA_SCHEMA_VERSION, AssetsPackHeader,
    AssetsPackPrelude, AssetsPayloadSource, Capability, Cartridge, CartridgeDTO, CartridgeError,
    CartridgeManifest,
};
use crate::syscalls::{CapFlags, caps};
use prometeu_bytecode::load_limits::{
    LoadBudget, LoadFailure, LoadLimits, LoadReason, LoadResource,
};
use std::collections::HashSet;
use std::fs;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;

pub struct CartridgeLoader;

/// First cumulative machine revision implemented by this runtime.
pub const MACHINE_REVISION: u32 = 1;

impl CartridgeLoader {
    pub fn load(path: impl AsRef<Path>) -> Result<Cartridge, CartridgeError> {
        let path = path.as_ref();
        if !path.exists() {
            return Err(CartridgeError::NotFound);
        }

        if path.is_dir() {
            DirectoryCartridgeLoader::load(path)
        } else if path.extension().is_some_and(|ext| ext == "pgc") {
            PackedCartridgeLoader::load_pgc(path, MACHINE_REVISION, true)
        } else {
            Err(CartridgeError::InvalidFormat)
        }
    }
}

pub struct DirectoryCartridgeLoader;

impl DirectoryCartridgeLoader {
    pub fn load(path: &Path) -> Result<Cartridge, CartridgeError> {
        let manifest_path = path.join("manifest.json");
        if !manifest_path.exists() {
            return Err(CartridgeError::InvalidManifest);
        }

        let manifest_content =
            fs::read_to_string(manifest_path).map_err(|_| CartridgeError::IoError)?;
        let manifest = CartridgeManifest::parse(&manifest_content)?;

        let capabilities = normalize_capabilities(&manifest.capabilities)?;
        if ((capabilities & caps::MEMCARD) != 0) != manifest.memcard_slots.is_some()
            || manifest.memcard_slots.is_some_and(|n| !(1..=64).contains(&n))
        {
            return Err(CartridgeError::InvalidManifest);
        }

        let program_path = path.join("program.pbx");
        if !program_path.exists() {
            return Err(CartridgeError::MissingProgram);
        }

        let mut program_file = fs::File::open(program_path).map_err(|_| CartridgeError::IoError)?;
        let program_len = program_file.metadata().map_err(|_| CartridgeError::IoError)?.len();
        let program = read_program(&mut program_file, program_len, LoadLimits::default())?;

        let assets_pa_path = path.join("assets.pa");
        let (assets, asset_table, preload) = if assets_pa_path.exists() {
            let parsed = parse_assets_pack(&assets_pa_path)?;
            (
                AssetsPayloadSource::from_file(
                    assets_pa_path.clone(),
                    parsed.payload_offset,
                    parsed.payload_len,
                ),
                parsed.header.asset_table,
                parsed.header.preload,
            )
        } else {
            if capabilities & caps::ASSET != 0 {
                return Err(CartridgeError::MissingAssets);
            }

            (AssetsPayloadSource::empty(), Vec::new(), Vec::new())
        };

        let dto = CartridgeDTO {
            app_id: manifest.app_id,
            identity_sha256: manifest.identity_sha256,
            title: manifest.title,
            app_version: manifest.app_version,
            app_mode: manifest.app_mode,
            capabilities,
            memcard_slots: manifest.memcard_slots,
            program,
            assets,
            asset_table,
            preload,
        };

        Ok(Cartridge::from(dto))
    }
}

pub struct PackedCartridgeLoader;

/// Admit the PBX input separately from parsing scratch. Metadata rejects an
/// oversized file before reservation; bounded reads also cover file growth.
fn read_program(
    reader: &mut impl Read,
    size_hint: u64,
    limits: LoadLimits,
) -> Result<Vec<u8>, CartridgeError> {
    let budget = LoadBudget::new(limits);
    let limit = budget.limit(LoadResource::PbxBytes);
    budget.check(LoadResource::PbxBytes, size_hint).map_err(CartridgeError::ProgramLoadFailed)?;
    let resource_error = |reason, requested| {
        let mut error = LoadFailure::resource(LoadResource::PbxBytes, requested, limit);
        error.reason = reason;
        CartridgeError::ProgramLoadFailed(error)
    };
    let mut out = Vec::<u8>::new();
    let initial =
        usize::try_from(size_hint).map_err(|_| resource_error(LoadReason::Overflow, size_hint))?;
    out.try_reserve_exact(initial)
        .map_err(|_| resource_error(LoadReason::Allocation, size_hint))?;
    budget
        .check(LoadResource::PbxBytes, out.capacity() as u64)
        .map_err(CartridgeError::ProgramLoadFailed)?;
    let mut chunk = [0u8; 8192];
    loop {
        // At the ceiling inspect one extra byte without growing the input.
        let remaining = limit - out.len() as u64;
        let read_len = remaining.min(chunk.len() as u64).max(1) as usize;
        let count = match reader.read(&mut chunk[..read_len]) {
            Ok(count) => count,
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => return Err(CartridgeError::IoError),
        };
        if count == 0 {
            return Ok(out);
        }
        let requested = (out.len() as u64)
            .checked_add(count as u64)
            .ok_or_else(|| resource_error(LoadReason::Overflow, u64::MAX))?;
        budget
            .check(LoadResource::PbxBytes, requested)
            .map_err(CartridgeError::ProgramLoadFailed)?;
        // Reserve exact growth rather than allowing Vec's geometric growth to
        // exceed admission. Existing spare capacity is reused without billing twice.
        out.try_reserve_exact(count)
            .map_err(|_| resource_error(LoadReason::Allocation, requested))?;
        budget
            .check(LoadResource::PbxBytes, out.capacity() as u64)
            .map_err(CartridgeError::ProgramLoadFailed)?;
        out.extend_from_slice(&chunk[..count]);
    }
}

impl PackedCartridgeLoader {
    pub fn load(_path: &Path) -> Result<Cartridge, CartridgeError> {
        Err(CartridgeError::InvalidFormat)
    }

    /// Load a PGC with the machine revision and integrity policy supplied by
    /// the host. The caller must pass the revision actually offered by its target.
    pub fn load_pgc(
        path: &Path,
        machine_revision: u32,
        check_global_integrity: bool,
    ) -> Result<Cartridge, CartridgeError> {
        Self::load_pgc_with_manifest(path, machine_revision, check_global_integrity)
            .map(|(cartridge, _, _)| cartridge)
    }

    pub fn load_pgc_with_manifest(
        path: &Path,
        machine_revision: u32,
        check_global_integrity: bool,
    ) -> Result<(Cartridge, CartridgeManifest, u8), CartridgeError> {
        use crate::pgc::{Envelope, PgcError};
        let mut file =
            fs::File::open(path).map_err(|error| CartridgeError::Pgc(PgcError::Io(error)))?;
        let envelope = Envelope::read(&mut file).map_err(CartridgeError::Pgc)?;
        if check_global_integrity {
            envelope.verify_integrity(&mut file).map_err(CartridgeError::Pgc)?;
        }
        if envelope.machine_revision > machine_revision {
            return Err(CartridgeError::Pgc(PgcError::MachineIncompatible {
                required: envelope.machine_revision,
                available: machine_revision,
            }));
        }
        let manifest_section =
            envelope.sections[0].ok_or(CartridgeError::Pgc(PgcError::MissingSection(0)))?;
        envelope.verify_section(&mut file, 0).map_err(CartridgeError::Pgc)?;
        file.seek(SeekFrom::Start(manifest_section.offset)).map_err(|_| CartridgeError::IoError)?;
        let mut manifest_bytes = Vec::new();
        let manifest_len = usize::try_from(manifest_section.length)
            .map_err(|_| CartridgeError::InvalidManifest)?;
        manifest_bytes
            .try_reserve_exact(manifest_len)
            .map_err(|_| CartridgeError::InvalidManifest)?;
        file.by_ref()
            .take(manifest_section.length)
            .read_to_end(&mut manifest_bytes)
            .map_err(|_| CartridgeError::IoError)?;
        let manifest_text =
            std::str::from_utf8(&manifest_bytes).map_err(|_| CartridgeError::InvalidManifest)?;
        let manifest = CartridgeManifest::parse(manifest_text)?;
        if manifest.app_mode != crate::app_mode::AppMode::Game {
            return Err(CartridgeError::Pgc(PgcError::InvalidContent(0)));
        }
        let capabilities = normalize_capabilities(&manifest.capabilities)?;
        if ((capabilities & caps::MEMCARD) != 0) != manifest.memcard_slots.is_some()
            || manifest.memcard_slots.is_some_and(|n| !(1..=64).contains(&n))
        {
            return Err(CartridgeError::InvalidManifest);
        }
        let program_section = envelope.sections[1].ok_or(CartridgeError::MissingProgram)?;
        envelope.verify_section(&mut file, 1).map_err(CartridgeError::Pgc)?;
        file.seek(SeekFrom::Start(program_section.offset)).map_err(|_| CartridgeError::IoError)?;
        let program = read_program(
            &mut file.by_ref().take(program_section.length),
            program_section.length,
            LoadLimits::default(),
        )?;
        let (assets, asset_table, preload) = match envelope.sections[2] {
            Some(section) => {
                envelope.verify_section(&mut file, 2).map_err(CartridgeError::Pgc)?;
                let parsed = parse_assets_section(&mut file, section.offset, section.length)?;
                (
                    AssetsPayloadSource::from_file(
                        path.to_path_buf(),
                        parsed.payload_offset,
                        parsed.payload_len,
                    ),
                    parsed.header.asset_table,
                    parsed.header.preload,
                )
            }
            None if capabilities & caps::ASSET != 0 => return Err(CartridgeError::MissingAssets),
            None => (AssetsPayloadSource::empty(), Vec::new(), Vec::new()),
        };
        for index in 3..5 {
            match (envelope.profile, envelope.sections[index]) {
                (1, Some(_)) => return Err(CartridgeError::Pgc(PgcError::ForbiddenSection(index))),
                (2, None) => return Err(CartridgeError::Pgc(PgcError::MissingSection(index))),
                (_, Some(section)) => {
                    envelope.verify_section(&mut file, index).map_err(CartridgeError::Pgc)?;
                    if index == 4 && section.length != 192 * 256 * 3 {
                        return Err(CartridgeError::Pgc(PgcError::InvalidContent(index)));
                    }
                    if index == 3 {
                        validate_pgc_information(&mut file, section)?;
                    }
                }
                _ => {}
            }
        }
        let cartridge = Cartridge::from(CartridgeDTO {
            app_id: manifest.app_id,
            identity_sha256: manifest.identity_sha256,
            title: manifest.title.clone(),
            app_version: manifest.app_version.clone(),
            app_mode: manifest.app_mode,
            capabilities,
            memcard_slots: manifest.memcard_slots,
            program,
            assets,
            asset_table,
            preload,
        });
        Ok((cartridge, manifest, envelope.profile))
    }
}

fn validate_pgc_information(
    file: &mut fs::File,
    section: crate::pgc::Section,
) -> Result<(), CartridgeError> {
    use crate::pgc::PgcError;
    #[derive(serde::Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Information {
        developer: String,
        description: String,
    }
    if !(33..=4128).contains(&section.length) {
        return Err(CartridgeError::Pgc(PgcError::InvalidContent(3)));
    }
    file.seek(SeekFrom::Start(section.offset + 32)).map_err(|_| CartridgeError::IoError)?;
    let information: Information = serde_json::from_reader(file.take(section.length - 32))
        .map_err(|_| CartridgeError::Pgc(PgcError::InvalidContent(3)))?;
    if information.developer.trim().is_empty() || information.description.trim().is_empty() {
        return Err(CartridgeError::Pgc(PgcError::InvalidContent(3)));
    }
    Ok(())
}

fn normalize_capabilities(capabilities: &[Capability]) -> Result<CapFlags, CartridgeError> {
    let mut seen = HashSet::new();
    let mut normalized = caps::NONE;

    for capability in capabilities {
        if !seen.insert(*capability) {
            return Err(CartridgeError::InvalidManifest);
        }

        normalized |= match capability {
            Capability::None => caps::NONE,
            Capability::System => caps::SYSTEM,
            Capability::Gfx => caps::GFX,
            Capability::Composer => caps::COMPOSER,
            Capability::Gfx2d => caps::GFX2D,
            Capability::Gfxui => caps::GFXUI,
            Capability::Audio => caps::AUDIO,
            Capability::Fs => caps::FS,
            Capability::Memcard => caps::MEMCARD,
            Capability::Log => caps::LOG,
            Capability::Asset => caps::ASSET,
            Capability::Bank => caps::BANK,
            Capability::Scene => caps::SCENE,
            Capability::All => caps::ALL,
        };
    }

    Ok(normalized)
}

struct ParsedAssetsPack {
    header: AssetsPackHeader,
    payload_offset: u64,
    payload_len: u64,
}

fn parse_assets_pack(path: &Path) -> Result<ParsedAssetsPack, CartridgeError> {
    let mut file = fs::File::open(path).map_err(|_| CartridgeError::IoError)?;
    let file_len = file.metadata().map_err(|_| CartridgeError::IoError)?.len();
    parse_assets_section(&mut file, 0, file_len)
}

fn parse_assets_section(
    file: &mut fs::File,
    section_start: u64,
    section_len: u64,
) -> Result<ParsedAssetsPack, CartridgeError> {
    let section_end =
        section_start.checked_add(section_len).ok_or(CartridgeError::InvalidFormat)?;
    if section_end > file.metadata().map_err(|_| CartridgeError::IoError)?.len()
        || section_len < ASSETS_PA_PRELUDE_SIZE as u64
    {
        return Err(CartridgeError::InvalidFormat);
    }
    file.seek(SeekFrom::Start(section_start)).map_err(|_| CartridgeError::IoError)?;
    let mut prelude_bytes = [0_u8; ASSETS_PA_PRELUDE_SIZE];
    file.read_exact(&mut prelude_bytes).map_err(|_| CartridgeError::InvalidFormat)?;

    let prelude =
        AssetsPackPrelude::from_bytes(&prelude_bytes).ok_or(CartridgeError::InvalidFormat)?;

    if prelude.magic != ASSETS_PA_MAGIC || prelude.schema_version != ASSETS_PA_SCHEMA_VERSION {
        return Err(CartridgeError::InvalidFormat);
    }

    let header_start = ASSETS_PA_PRELUDE_SIZE;
    let header_len =
        usize::try_from(prelude.header_len).map_err(|_| CartridgeError::InvalidFormat)?;
    let header_end = header_start.checked_add(header_len).ok_or(CartridgeError::InvalidFormat)?;
    let payload_offset =
        usize::try_from(prelude.payload_offset).map_err(|_| CartridgeError::InvalidFormat)?;
    let file_len = usize::try_from(section_len).map_err(|_| CartridgeError::InvalidFormat)?;

    if payload_offset < header_start || header_end > file_len || payload_offset > file_len {
        return Err(CartridgeError::InvalidFormat);
    }
    if header_end != payload_offset {
        return Err(CartridgeError::InvalidFormat);
    }

    let absolute_header =
        section_start.checked_add(header_start as u64).ok_or(CartridgeError::InvalidFormat)?;
    file.seek(SeekFrom::Start(absolute_header)).map_err(|_| CartridgeError::IoError)?;
    let mut header_bytes = Vec::new();
    header_bytes.try_reserve_exact(header_len).map_err(|_| CartridgeError::InvalidFormat)?;
    header_bytes.resize(header_len, 0);
    file.read_exact(&mut header_bytes).map_err(|_| CartridgeError::InvalidFormat)?;
    let header: AssetsPackHeader =
        serde_json::from_slice(&header_bytes).map_err(|_| CartridgeError::InvalidFormat)?;
    validate_preload(&header.asset_table, &header.preload)?;
    let payload_len =
        u64::try_from(file_len - payload_offset).map_err(|_| CartridgeError::InvalidFormat)?;
    for entry in &header.asset_table {
        let end = entry.offset.checked_add(entry.size).ok_or(CartridgeError::InvalidFormat)?;
        if end > payload_len {
            return Err(CartridgeError::InvalidFormat);
        }
    }

    let payload_offset =
        section_start.checked_add(prelude.payload_offset).ok_or(CartridgeError::InvalidFormat)?;
    Ok(ParsedAssetsPack { header, payload_offset, payload_len })
}

fn validate_preload(
    asset_table: &[AssetEntry],
    preload: &[crate::asset::PreloadEntry],
) -> Result<(), CartridgeError> {
    let mut claimed_slots = HashSet::<(BankType, usize)>::new();

    for item in preload {
        let entry = asset_table
            .iter()
            .find(|entry| entry.asset_id == item.asset_id)
            .ok_or(CartridgeError::InvalidFormat)?;

        if !claimed_slots.insert((entry.bank_type, item.slot)) {
            return Err(CartridgeError::InvalidFormat);
        }
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::asset::{AssetCodec, AssetEntry, BankType, PreloadEntry};
    use crate::cartridge::{ASSETS_PA_MAGIC, ASSETS_PA_SCHEMA_VERSION, AssetsPackPrelude};
    use crate::glyph_bank::GLYPH_BANK_MAX_PALETTE_COUNT_V1;
    use prometeu_bytecode::load_limits::LoadCode;
    use serde_json::json;
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::time::{SystemTime, UNIX_EPOCH};

    static TEST_DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TestCartridgeDir {
        path: PathBuf,
    }

    impl TestCartridgeDir {
        fn new(manifest: serde_json::Value) -> Self {
            let unique = TEST_DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
            let timestamp = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .expect("system time must be after unix epoch")
                .as_nanos();
            let path = std::env::temp_dir()
                .join(format!("prometeu-hal-cartridge-loader-{}-{}", timestamp, unique));

            fs::create_dir_all(&path).expect("must create temporary cartridge directory");
            fs::write(
                path.join("manifest.json"),
                serde_json::to_vec_pretty(&manifest).expect("manifest must serialize"),
            )
            .expect("must write manifest.json");
            fs::write(path.join("program.pbx"), [0x01_u8, 0x02, 0x03]).expect("must write program");

            Self { path }
        }

        fn path(&self) -> &Path {
            &self.path
        }

        fn write_assets_pa(
            &self,
            asset_table: Vec<AssetEntry>,
            preload: Vec<PreloadEntry>,
            payload: &[u8],
        ) {
            let header = serde_json::to_vec(&AssetsPackHeader { asset_table, preload })
                .expect("assets header must serialize");
            let payload_offset = (ASSETS_PA_PRELUDE_SIZE + header.len()) as u64;
            let prelude = AssetsPackPrelude {
                magic: ASSETS_PA_MAGIC,
                schema_version: ASSETS_PA_SCHEMA_VERSION,
                header_len: header.len() as u32,
                payload_offset,
                flags: 0,
                reserved: 0,
                header_checksum: 0,
            };

            let mut bytes = prelude.to_bytes().to_vec();
            bytes.extend_from_slice(&header);
            bytes.extend_from_slice(payload);
            fs::write(self.path.join("assets.pa"), bytes).expect("must write assets.pa");
        }
    }

    impl Drop for TestCartridgeDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn manifest_with_capabilities(capabilities: Option<Vec<&str>>) -> serde_json::Value {
        let mut manifest = json!({
            "magic": "PMTU",
            "cartridge_version": 2,
            "app_id": "00000000-0000-4000-8000-0000000003e9", "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000",
            "title": "Example",
            "app_version": "1.0.0",
            "app_mode": "Game"
        });

        if let Some(capabilities) = capabilities {
            manifest["capabilities"] = json!(capabilities);
        }

        manifest
    }

    #[test]
    fn documented_minimal_manifest_loads() {
        let chapter = include_str!("../../../../../docs/specs/cartridge/13-cartridge.md");
        let example = chapter
            .split_once("```json\n")
            .expect("manifest example opens")
            .1
            .split_once("\n```")
            .expect("manifest example closes")
            .0;
        let dir = TestCartridgeDir::new(manifest_with_capabilities(None));
        fs::write(dir.path().join("manifest.json"), example.as_bytes()).unwrap();

        let cartridge = CartridgeLoader::load(dir.path()).expect("documented manifest must load");
        assert_eq!(cartridge.title, "My Game");
        assert_eq!(cartridge.capabilities, caps::NONE);
    }

    #[test]
    fn assets_section_is_relative_to_its_container_and_cannot_use_following_bytes() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(None));
        dir.write_assets_pa(Vec::new(), Vec::new(), &[1, 2, 3]);
        let original = fs::read(dir.path().join("assets.pa")).unwrap();
        let mut container = vec![0x55; 17];
        container.extend_from_slice(&original);
        container.extend_from_slice(&[0x77; 32]);
        let path = dir.path().join("container");
        fs::write(&path, container).unwrap();
        let mut file = fs::File::open(path).unwrap();
        let parsed = parse_assets_section(&mut file, 17, original.len() as u64).unwrap();
        assert_eq!(parsed.payload_len, 3);
        assert_eq!(parsed.payload_offset, 17 + original.len() as u64 - 3);
        assert!(parse_assets_section(&mut file, 17, ASSETS_PA_PRELUDE_SIZE as u64).is_err());
        assert!(parse_assets_section(&mut file, u64::MAX, 2).is_err());
    }

    #[test]
    fn pgc_player_loads_manifest_and_program_and_checks_machine_revision() {
        let fixture = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-fixtures/pgc/loader-player.pgc");
        let cartridge = PackedCartridgeLoader::load_pgc(&fixture, 1, true).unwrap();
        assert_eq!(cartridge.title, "Vector");
        assert_eq!(cartridge.program, [1, 2, 3]);
        let collection = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-fixtures/pgc/loader-collection.pgc");
        let cartridge = PackedCartridgeLoader::load_pgc(&collection, 1, true).unwrap();
        assert_eq!(cartridge.title, "Vector");
        assert_eq!(cartridge.program, [1, 2, 3]);
        assert_eq!(CartridgeLoader::load(&collection).unwrap().title, "Vector");
        assert!(matches!(
            PackedCartridgeLoader::load_pgc(&fixture, 0, true),
            Err(CartridgeError::Pgc(crate::pgc::PgcError::MachineIncompatible {
                required: 1,
                available: 0
            }))
        ));
    }

    #[test]
    fn legacy_manifest_is_refused_before_identity_decode_without_writes() {
        let manifest = json!({"magic":"PMTU", "cartridge_version":1, "app_id":42});
        let dir = TestCartridgeDir::new(manifest);
        let before = fs::read(dir.path().join("manifest.json")).unwrap();
        let program = fs::read(dir.path().join("program.pbx")).unwrap();
        assert!(matches!(
            CartridgeLoader::load(dir.path()),
            Err(CartridgeError::UnsupportedVersion)
        ));
        assert_eq!(fs::read(dir.path().join("manifest.json")).unwrap(), before);
        assert_eq!(fs::read(dir.path().join("program.pbx")).unwrap(), program);
    }

    #[test]
    fn program_admission_accepts_exact_limit_and_rejects_growth_after_metadata() {
        let limits = LoadLimits { pbx_bytes: 3, ..Default::default() };
        for hint in [0, 1, 3] {
            assert_eq!(read_program(&mut &b"abc"[..], hint, limits).unwrap(), b"abc");
            let error = read_program(&mut &b"abcd"[..], hint, limits).unwrap_err();
            let CartridgeError::ProgramLoadFailed(error) = error else {
                panic!("typed PBX admission failure expected")
            };
            assert_eq!((error.code, error.reason), (LoadCode::ResourceLimit, LoadReason::Limit));
            assert_eq!(
                (error.resource, error.requested, error.limit),
                (Some(LoadResource::PbxBytes), Some(4), Some(3))
            );
        }
    }

    #[test]
    fn program_admission_rejects_oversized_metadata_before_reading() {
        struct MustNotRead;
        impl Read for MustNotRead {
            fn read(&mut self, _: &mut [u8]) -> std::io::Result<usize> {
                panic!("must reject before reading")
            }
        }
        let limits = LoadLimits { pbx_bytes: 3, ..Default::default() };
        assert!(matches!(
            read_program(&mut MustNotRead, 4, limits),
            Err(CartridgeError::ProgramLoadFailed(_))
        ));
    }

    #[test]
    fn program_admission_handles_empty_short_and_interrupted_reads() {
        assert!(read_program(&mut &[][..], 0, LoadLimits::default()).unwrap().is_empty());
        struct ShortReads {
            interrupted: bool,
            remaining: &'static [u8],
        }
        impl Read for ShortReads {
            fn read(&mut self, bytes: &mut [u8]) -> std::io::Result<usize> {
                if !self.interrupted {
                    self.interrupted = true;
                    return Err(std::io::ErrorKind::Interrupted.into());
                }
                if self.remaining.is_empty() {
                    return Ok(0);
                }
                bytes[0] = self.remaining[0];
                self.remaining = &self.remaining[1..];
                Ok(1)
            }
        }
        let mut reader = ShortReads { interrupted: false, remaining: b"abc" };
        assert_eq!(read_program(&mut reader, 2, LoadLimits::default()).unwrap(), b"abc");
    }

    #[test]
    fn directory_loader_rejects_oversized_pbx_with_default_limit() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(None));
        let file = fs::OpenOptions::new().write(true).open(dir.path().join("program.pbx")).unwrap();
        let limit = LoadLimits::default().pbx_bytes;
        file.set_len(limit + 1).unwrap(); // Sparse file; no giant content allocation.
        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();
        let CartridgeError::ProgramLoadFailed(error) = error else {
            panic!("typed PBX admission failure expected")
        };
        assert_eq!((error.requested, error.limit), (Some(limit + 1), Some(64 * 1_048_576)));
    }

    #[test]
    fn load_without_capabilities_defaults_to_none() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(None));

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert_eq!(cartridge.capabilities, caps::NONE);
    }

    #[test]
    fn load_with_single_capability_normalizes_to_flag() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["gfx"])));

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert_eq!(cartridge.capabilities, caps::GFX);
    }

    #[test]
    fn load_with_multiple_capabilities_combines_flags() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["gfx", "audio"])));

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert_eq!(cartridge.capabilities, caps::GFX | caps::AUDIO);
    }

    #[test]
    fn load_with_all_capability_normalizes_to_all_flags() {
        let mut manifest = manifest_with_capabilities(Some(vec!["all"]));
        manifest["memcard_slots"] = serde_json::json!(1);
        let dir = TestCartridgeDir::new(manifest);
        dir.write_assets_pa(vec![], vec![], &[]);

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert_eq!(cartridge.capabilities, caps::ALL);
    }

    #[test]
    fn load_with_none_capability_keeps_zero_flags() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["none"])));

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert_eq!(cartridge.capabilities, caps::NONE);
    }

    #[test]
    fn load_with_duplicate_capabilities_fails() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["gfx", "gfx"])));

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidManifest));
    }

    #[test]
    fn load_with_unknown_capability_fails() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["network"])));

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidManifest));
    }

    #[test]
    fn load_with_legacy_input_capability_fails() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["input"])));

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidManifest));
    }

    fn test_asset_entry(offset: u64, size: u64) -> AssetEntry {
        AssetEntry {
            asset_id: 7,
            asset_name: "tiles".to_string(),
            bank_type: BankType::GLYPH,
            offset,
            size,
            decoded_size: 16 * 16 + (GLYPH_BANK_MAX_PALETTE_COUNT_V1 as u64 * 16 * 4),
            codec: AssetCodec::None,
            metadata: json!({
                "tile_size": 16,
                "width": 16,
                "height": 16,
                "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
                "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
            }),
        }
    }

    #[test]
    fn load_with_asset_capability_requires_assets_pa() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::MissingAssets));
    }

    #[test]
    fn load_without_asset_capability_accepts_missing_assets_pa() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["gfx"])));

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        assert!(cartridge.assets.is_empty());
        assert!(cartridge.asset_table.is_empty());
        assert!(cartridge.preload.is_empty());
    }

    #[test]
    fn load_reads_asset_table_and_preload_from_assets_pa_header() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        let payload = vec![1_u8, 2, 3, 4];
        dir.write_assets_pa(
            vec![test_asset_entry(0, payload.len() as u64)],
            vec![PreloadEntry { asset_id: 7, slot: 2 }],
            &payload,
        );

        let cartridge = DirectoryCartridgeLoader::load(dir.path()).expect("cartridge must load");

        let slice = cartridge
            .assets
            .open_slice(0, payload.len() as u64)
            .expect("payload slice must open")
            .read_all()
            .expect("payload slice must read");
        assert_eq!(slice, payload);
        assert_eq!(cartridge.asset_table.len(), 1);
        assert_eq!(cartridge.asset_table[0].asset_name, "tiles");
        assert_eq!(cartridge.preload.len(), 1);
        assert_eq!(cartridge.preload[0].asset_id, 7);
        assert_eq!(cartridge.preload[0].slot, 2);
    }

    #[test]
    fn load_rejects_preload_with_missing_asset_id() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        dir.write_assets_pa(
            vec![test_asset_entry(0, 4)],
            vec![PreloadEntry { asset_id: 999, slot: 2 }],
            &[1_u8, 2, 3, 4],
        );

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }

    #[test]
    fn load_rejects_asset_ranges_beyond_payload_or_overflowing() {
        for (offset, size) in [(3, 2), (u64::MAX, 2)] {
            let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
            dir.write_assets_pa(vec![test_asset_entry(offset, size)], Vec::new(), &[1, 2, 3, 4]);
            assert!(matches!(
                DirectoryCartridgeLoader::load(dir.path()),
                Err(CartridgeError::InvalidFormat)
            ));
        }
    }

    #[test]
    fn load_rejects_preload_slot_clash_per_bank_type() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        let asset_table = vec![
            test_asset_entry(0, 4),
            AssetEntry {
                asset_id: 8,
                asset_name: "other_tiles".to_string(),
                bank_type: BankType::GLYPH,
                offset: 4,
                size: 4,
                decoded_size: 16 * 16 + (GLYPH_BANK_MAX_PALETTE_COUNT_V1 as u64 * 16 * 4),
                codec: AssetCodec::None,
                metadata: json!({
                    "tile_size": 16,
                    "width": 16,
                    "height": 16,
                    "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
                    "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
                }),
            },
        ];
        let preload =
            vec![PreloadEntry { asset_id: 7, slot: 2 }, PreloadEntry { asset_id: 8, slot: 2 }];
        dir.write_assets_pa(asset_table, preload, &[1_u8, 2, 3, 4, 5, 6, 7, 8]);

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }

    #[test]
    fn load_rejects_invalid_assets_pa_prelude() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        fs::write(dir.path().join("assets.pa"), b"not-a-valid-pack").expect("must write assets.pa");

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }

    #[test]
    fn load_rejects_invalid_assets_pa_header_json() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        let prelude = AssetsPackPrelude {
            magic: ASSETS_PA_MAGIC,
            schema_version: ASSETS_PA_SCHEMA_VERSION,
            header_len: 4,
            payload_offset: (ASSETS_PA_PRELUDE_SIZE + 4) as u64,
            flags: 0,
            reserved: 0,
            header_checksum: 0,
        };
        let mut bytes = prelude.to_bytes().to_vec();
        bytes.extend_from_slice(b"{no}");
        fs::write(dir.path().join("assets.pa"), bytes).expect("must write assets.pa");

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }

    #[test]
    fn load_rejects_unknown_codec_string_in_assets_pa_header() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        let header = serde_json::json!({
            "asset_table": [{
                "asset_id": 7,
                "asset_name": "tiles",
                "bank_type": "GLYPH",
                "offset": 0,
                "size": 4,
                "decoded_size": 768,
                "codec": "LZ4",
                "metadata": {
                    "tile_size": 16,
                    "width": 16,
                    "height": 16,
                    "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
                    "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
                }
            }],
            "preload": []
        });
        let header_bytes = serde_json::to_vec(&header).expect("header must serialize");
        let prelude = AssetsPackPrelude {
            magic: ASSETS_PA_MAGIC,
            schema_version: ASSETS_PA_SCHEMA_VERSION,
            header_len: header_bytes.len() as u32,
            payload_offset: (ASSETS_PA_PRELUDE_SIZE + header_bytes.len()) as u64,
            flags: 0,
            reserved: 0,
            header_checksum: 0,
        };
        let mut bytes = prelude.to_bytes().to_vec();
        bytes.extend_from_slice(&header_bytes);
        bytes.extend_from_slice(&[1_u8, 2, 3, 4]);
        fs::write(dir.path().join("assets.pa"), bytes).expect("must write assets.pa");

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }

    #[test]
    fn load_rejects_legacy_raw_codec_string_in_assets_pa_header() {
        let dir = TestCartridgeDir::new(manifest_with_capabilities(Some(vec!["asset"])));
        let header = serde_json::json!({
            "asset_table": [{
                "asset_id": 7,
                "asset_name": "tiles",
                "bank_type": "GLYPH",
                "offset": 0,
                "size": 4,
                "decoded_size": 768,
                "codec": "RAW",
                "metadata": {
                    "tile_size": 16,
                    "width": 16,
                    "height": 16,
                    "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
                    "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
                }
            }],
            "preload": []
        });
        let header_bytes = serde_json::to_vec(&header).expect("header must serialize");
        let prelude = AssetsPackPrelude {
            magic: ASSETS_PA_MAGIC,
            schema_version: ASSETS_PA_SCHEMA_VERSION,
            header_len: header_bytes.len() as u32,
            payload_offset: (ASSETS_PA_PRELUDE_SIZE + header_bytes.len()) as u64,
            flags: 0,
            reserved: 0,
            header_checksum: 0,
        };
        let mut bytes = prelude.to_bytes().to_vec();
        bytes.extend_from_slice(&header_bytes);
        bytes.extend_from_slice(&[1_u8, 2, 3, 4]);
        fs::write(dir.path().join("assets.pa"), bytes).expect("must write assets.pa");

        let error = DirectoryCartridgeLoader::load(dir.path()).unwrap_err();

        assert!(matches!(error, CartridgeError::InvalidFormat));
    }
}
