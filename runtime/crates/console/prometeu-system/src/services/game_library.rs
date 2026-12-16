use prometeu_hal::WallClock;
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::cartridge::CartridgeManifest;
use prometeu_hal::title_identity::AppId;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct GameLibraryEntry {
    pub manifest: CartridgeManifest,
    pub title: String,
    pub app_id: AppId,
    pub identity_sha256: prometeu_hal::title_identity::IdentityDigest,
    pub app_version: String,
    pub path: PathBuf,
    /// UTC seconds sampled once for the discovery scan, from the selected host clock.
    pub discovered_at: u64,
}

impl GameLibraryEntry {
    fn new(path: PathBuf, manifest: CartridgeManifest, discovered_at: u64) -> Self {
        Self {
            title: manifest.title.clone(),
            app_id: manifest.app_id,
            identity_sha256: manifest.identity_sha256,
            app_version: manifest.app_version.clone(),
            manifest,
            path,
            discovered_at,
        }
    }

    pub fn switch_target(&self) -> GameSwitchTarget {
        GameSwitchTarget::from_entry(self)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GameSwitchTarget {
    pub path: PathBuf,
    pub app_id: AppId,
    pub identity_sha256: prometeu_hal::title_identity::IdentityDigest,
    pub title: String,
    pub app_version: String,
}

impl GameSwitchTarget {
    pub fn from_entry(entry: &GameLibraryEntry) -> Self {
        Self {
            path: entry.path.clone(),
            app_id: entry.app_id,
            identity_sha256: entry.identity_sha256,
            title: entry.title.clone(),
            app_version: entry.app_version.clone(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GameLibraryDiagnostic {
    pub path: PathBuf,
    pub reason: GameLibraryDiagnosticReason,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GameLibraryDiagnosticReason {
    RootNotDirectory,
    CandidateReadFailed,
    MissingManifest,
    InvalidManifest,
    UnsupportedVersion,
    MissingProgram,
    NonGameAppMode,
}

#[derive(Debug, Clone, Default)]
pub struct GameLibrary {
    entries: Vec<GameLibraryEntry>,
    diagnostics: Vec<GameLibraryDiagnostic>,
}

impl GameLibrary {
    pub fn empty() -> Self {
        Self::default()
    }

    pub fn entries(&self) -> &[GameLibraryEntry] {
        &self.entries
    }

    pub fn diagnostics(&self) -> &[GameLibraryDiagnostic] {
        &self.diagnostics
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }
}

pub fn discover_games_root(root: impl AsRef<Path>, wall_clock: &dyn WallClock) -> GameLibrary {
    let root = root.as_ref();
    let discovered_at = wall_clock.utc_unix_seconds();

    if !root.is_dir() {
        return GameLibrary {
            entries: Vec::new(),
            diagnostics: vec![GameLibraryDiagnostic {
                path: root.to_path_buf(),
                reason: GameLibraryDiagnosticReason::RootNotDirectory,
            }],
        };
    }

    let read_dir = match fs::read_dir(root) {
        Ok(read_dir) => read_dir,
        Err(_) => {
            return GameLibrary {
                entries: Vec::new(),
                diagnostics: vec![GameLibraryDiagnostic {
                    path: root.to_path_buf(),
                    reason: GameLibraryDiagnosticReason::CandidateReadFailed,
                }],
            };
        }
    };

    let mut entries = Vec::new();
    let mut diagnostics = Vec::new();

    for item in read_dir {
        let Ok(item) = item else {
            diagnostics.push(GameLibraryDiagnostic {
                path: root.to_path_buf(),
                reason: GameLibraryDiagnosticReason::CandidateReadFailed,
            });
            continue;
        };

        let path = item.path();
        if !path.is_dir() {
            continue;
        }

        match discover_candidate(&path, discovered_at) {
            Ok(entry) => entries.push(entry),
            Err(reason) => diagnostics.push(GameLibraryDiagnostic { path, reason }),
        }
    }

    entries.sort_by(|left, right| {
        left.title
            .cmp(&right.title)
            .then_with(|| left.app_id.cmp(&right.app_id))
            .then_with(|| left.path.cmp(&right.path))
    });

    GameLibrary { entries, diagnostics }
}

/// Discover distributable collection cartridges for the local console.
pub fn discover_distribution_root(
    root: impl AsRef<Path>,
    wall_clock: &dyn WallClock,
) -> GameLibrary {
    let root = root.as_ref();
    let discovered_at = wall_clock.utc_unix_seconds();
    let directory = match fs::read_dir(root) {
        Ok(directory) => directory,
        Err(_) => {
            return GameLibrary {
                entries: Vec::new(),
                diagnostics: vec![GameLibraryDiagnostic {
                    path: root.to_path_buf(),
                    reason: if root.is_dir() {
                        GameLibraryDiagnosticReason::CandidateReadFailed
                    } else {
                        GameLibraryDiagnosticReason::RootNotDirectory
                    },
                }],
            };
        }
    };
    let mut entries = Vec::new();
    let mut diagnostics = Vec::new();
    for item in directory {
        let item = match item {
            Ok(item) => item,
            Err(_) => {
                diagnostics.push(GameLibraryDiagnostic {
                    path: root.to_path_buf(),
                    reason: GameLibraryDiagnosticReason::CandidateReadFailed,
                });
                continue;
            }
        };
        let path = item.path();
        if !path.is_file() || path.extension().is_none_or(|ext| ext != "pgc") {
            continue;
        }
        let candidate = (|| {
            let (_, manifest, profile) =
                prometeu_hal::cartridge_loader::PackedCartridgeLoader::load_pgc_with_manifest(
                    &path,
                    prometeu_hal::cartridge_loader::MACHINE_REVISION,
                    true,
                )
                .map_err(|_| GameLibraryDiagnosticReason::InvalidManifest)?;
            if profile != 2 {
                return Err(GameLibraryDiagnosticReason::InvalidManifest);
            }
            if manifest.app_mode != AppMode::Game {
                return Err(GameLibraryDiagnosticReason::NonGameAppMode);
            }
            Ok(GameLibraryEntry::new(path.clone(), manifest, discovered_at))
        })();
        match candidate {
            Ok(entry) => entries.push(entry),
            Err(reason) => diagnostics.push(GameLibraryDiagnostic { path, reason }),
        }
    }
    entries.sort_by(|left, right| {
        left.title
            .cmp(&right.title)
            .then_with(|| left.app_id.cmp(&right.app_id))
            .then_with(|| left.path.cmp(&right.path))
    });
    GameLibrary { entries, diagnostics }
}

fn discover_candidate(
    path: &Path,
    discovered_at: u64,
) -> Result<GameLibraryEntry, GameLibraryDiagnosticReason> {
    let manifest_path = path.join("manifest.json");
    if !manifest_path.exists() {
        return Err(GameLibraryDiagnosticReason::MissingManifest);
    }

    let manifest_content = fs::read_to_string(manifest_path)
        .map_err(|_| GameLibraryDiagnosticReason::InvalidManifest)?;
    let manifest = CartridgeManifest::parse(&manifest_content).map_err(|error| match error {
        prometeu_hal::cartridge::CartridgeError::UnsupportedVersion => {
            GameLibraryDiagnosticReason::UnsupportedVersion
        }
        _ => GameLibraryDiagnosticReason::InvalidManifest,
    })?;
    if manifest.app_mode != AppMode::Game {
        return Err(GameLibraryDiagnosticReason::NonGameAppMode);
    }
    if !path.join("program.pbx").exists() {
        return Err(GameLibraryDiagnosticReason::MissingProgram);
    }

    Ok(GameLibraryEntry::new(path.to_path_buf(), manifest, discovered_at))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::cell::Cell;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct CountingClock {
        seconds: Cell<u64>,
        calls: Cell<usize>,
    }

    impl CountingClock {
        fn new(seconds: u64) -> Self {
            Self { seconds: Cell::new(seconds), calls: Cell::new(0) }
        }
    }

    impl WallClock for CountingClock {
        fn utc_unix_seconds(&self) -> u64 {
            self.calls.set(self.calls.get() + 1);
            self.seconds.get()
        }
    }

    static TEST_DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TestRoot {
        path: PathBuf,
    }

    impl TestRoot {
        fn new() -> Self {
            let unique = TEST_DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "prometeu-game-library-test-{}-{}",
                std::process::id(),
                unique
            ));
            fs::create_dir_all(&path).expect("test root should be created");
            Self { path }
        }

        fn add_candidate(&self, name: &str, manifest: serde_json::Value, with_program: bool) {
            let candidate = self.path.join(name);
            fs::create_dir_all(&candidate).expect("candidate should be created");
            fs::write(candidate.join("manifest.json"), manifest.to_string())
                .expect("manifest should be written");
            if with_program {
                fs::write(candidate.join("program.pbx"), [0_u8])
                    .expect("program should be written");
            }
        }
    }

    impl Drop for TestRoot {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn manifest(title: &str, app_id: AppId, app_mode: &str) -> serde_json::Value {
        json!({
            "magic": "PMTU",
            "cartridge_version": 2,
            "app_id": app_id, "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000",
            "title": title,
            "app_version": "1.0.0",
            "app_mode": app_mode
        })
    }

    #[test]
    fn discovery_returns_only_immediate_valid_game_directories() {
        let root = TestRoot::new();
        root.add_candidate(
            "zeta",
            manifest(
                "Zeta",
                "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            ),
            true,
        );
        root.add_candidate(
            "alpha",
            manifest(
                "Alpha",
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            ),
            true,
        );
        root.add_candidate(
            "shell",
            manifest(
                "Shell",
                "00000000-0000-4000-8000-000000000003"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Shell",
            ),
            true,
        );
        root.add_candidate(
            "missing-program",
            manifest(
                "Missing Program",
                "00000000-0000-4000-8000-000000000004"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            ),
            false,
        );
        fs::write(root.path.join("loose-file.txt"), "ignored").expect("file should be written");

        let nested_parent = root.path.join("nested-parent");
        fs::create_dir_all(nested_parent.join("nested-game")).expect("nested dir should exist");
        fs::write(
            nested_parent.join("nested-game").join("manifest.json"),
            manifest(
                "Nested",
                "00000000-0000-4000-8000-000000000005"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            )
            .to_string(),
        )
        .expect("nested manifest should be written");
        fs::write(nested_parent.join("nested-game").join("program.pbx"), [0_u8])
            .expect("nested program should be written");

        let library = discover_games_root(&root.path, &CountingClock::new(123));

        assert_eq!(library.entries().len(), 2);
        assert_eq!(library.entries()[0].title, "Alpha");
        assert_eq!(
            library.entries()[0].app_id,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(library.entries()[0].app_version, "1.0.0");
        assert_eq!(library.entries()[0].manifest.app_mode, AppMode::Game);
        assert!(library.entries()[0].path.ends_with("alpha"));
        assert_eq!(library.entries()[0].discovered_at, 123);
        assert_eq!(library.entries()[1].title, "Zeta");

        assert!(library.diagnostics().iter().any(|diagnostic| {
            diagnostic.path.ends_with("shell")
                && diagnostic.reason == GameLibraryDiagnosticReason::NonGameAppMode
        }));
        assert!(library.diagnostics().iter().any(|diagnostic| {
            diagnostic.path.ends_with("missing-program")
                && diagnostic.reason == GameLibraryDiagnosticReason::MissingProgram
        }));
        assert!(library.diagnostics().iter().any(|diagnostic| {
            diagnostic.path.ends_with("nested-parent")
                && diagnostic.reason == GameLibraryDiagnosticReason::MissingManifest
        }));
    }

    #[test]
    fn switch_target_preserves_resolved_identity() {
        let path = PathBuf::from("test-cartridges/stress-console");
        let entry = GameLibraryEntry::new(
            path.clone(),
            CartridgeManifest {
                identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
                    .parse()
                    .unwrap(),
                memcard_slots: None,
                magic: "PMTU".to_string(),
                cartridge_version: 1,
                app_id: "00000000-0000-4000-8000-00000000002a"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                title: "Stress".to_string(),
                app_version: "1.0.0".to_string(),
                app_mode: AppMode::Game,
                capabilities: vec![],
            },
            0,
        );

        let target = entry.switch_target();

        assert_eq!(target.path, path);
        assert_eq!(
            target.app_id,
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(target.title, "Stress");
        assert_eq!(target.app_version, "1.0.0");
    }

    #[test]
    fn missing_root_returns_diagnostic_and_no_entries() {
        let root = TestRoot::new();
        let missing = root.path.join("missing");

        let library = discover_games_root(&missing, &CountingClock::new(0));

        assert!(library.is_empty());
        assert_eq!(library.diagnostics().len(), 1);
        assert_eq!(library.diagnostics()[0].reason, GameLibraryDiagnosticReason::RootNotDirectory);
    }

    #[test]
    fn repository_test_cartridges_include_stress_and_dummy_boy() {
        let games_root =
            PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../..").join("test-cartridges");

        let library = discover_games_root(games_root, &CountingClock::new(0));
        let entries = library.entries();

        assert!(entries.iter().any(|entry| {
            entry.app_id
                == "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
                && entry.title == "Stress Console"
                && entry.path.ends_with("stress-console")
        }));
        assert!(entries.iter().any(|entry| {
            entry.app_id
                == "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
                && entry.title == "Dummy Boy"
                && entry.path.ends_with("dummy-boy")
        }));
    }

    #[test]
    fn distribution_library_discovers_only_packaged_test_games() {
        let root =
            PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../..").join("test-cartridges");
        let library = discover_distribution_root(root, &CountingClock::new(0));
        assert!(
            library
                .entries()
                .iter()
                .any(|entry| entry.title == "Dummy Boy" && entry.path.ends_with("dummy-boy.pgc"))
        );
        assert!(
            library.entries().iter().any(|entry| entry.title == "Stress Console"
                && entry.path.ends_with("stress-console.pgc"))
        );
        assert!(
            library
                .entries()
                .iter()
                .all(|entry| entry.path.extension().is_some_and(|ext| ext == "pgc"))
        );
    }

    #[test]
    fn discovery_samples_once_per_scan_and_preserves_adjustments_and_full_range() {
        let root = TestRoot::new();
        root.add_candidate(
            "zeta",
            manifest(
                "Zeta",
                "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            ),
            true,
        );
        root.add_candidate(
            "alpha",
            manifest(
                "Alpha",
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Game",
            ),
            true,
        );
        let clock = CountingClock::new(u64::MAX);
        let first = discover_games_root(&root.path, &clock);
        assert_eq!(clock.calls.get(), 1);
        assert_eq!(first.entries().len(), 2);
        assert!(first.entries().iter().all(|entry| entry.discovered_at == u64::MAX));

        clock.seconds.set(7);
        let second = discover_games_root(&root.path, &clock);
        assert_eq!(clock.calls.get(), 2);
        assert!(second.entries().iter().all(|entry| entry.discovered_at == 7));
        assert_eq!(
            second.entries()[0].app_id,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(
            second.entries()[1].app_id,
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert!(first.entries().iter().all(|entry| entry.discovered_at == u64::MAX));
    }
}
