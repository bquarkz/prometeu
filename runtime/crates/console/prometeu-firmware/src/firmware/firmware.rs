use crate::firmware::boot_target::BootTarget;
use crate::firmware::firmware_state::{
    FirmwareState, GameRunningStep, LoadCartridgeStep, ResetStep,
};
use crate::firmware::prometeu_context::PrometeuContext;
#[cfg(test)]
use prometeu_bytecode::registry::FunctionDecl;
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::cartridge::Cartridge;
use prometeu_hal::log::{LogBody, LogLevel, LogSource, LogValue};
use prometeu_hal::telemetry::CertificationConfig;
#[cfg(test)]
use prometeu_hal::title_identity::AppId;
use prometeu_hal::{InputSignals, RuntimePlatform};
use prometeu_system::{PrometeuHub, ResidentGameState, SystemOS};
#[cfg(test)]
use prometeu_test_support::program::{TestProgram, int64_signature};

/// PROMETEU Firmware.
///
/// The central orchestrator of the console. The firmware acts as the
/// "Control Unit", managing the high-level state machine of the system.
///
/// It is responsible for transitioning between different modes of operation,
/// such as showing the splash screen, running the Hub (launcher), or
/// executing a game/app.
///
/// ### Execution Loop:
/// The firmware is designed to be ticked once per frame (60Hz). During each
/// tick, it:
/// 1. Updates peripherals with the latest input signals.
/// 2. Delegates the logic update to the current active state.
/// 3. Handles state transitions (e.g., from Loading to Playing).
pub struct Firmware {
    /// The underlying OS services (Syscalls, Filesystem, Telemetry).
    pub os: SystemOS,
    /// The internal state of the system launcher (Hub).
    pub hub: PrometeuHub,
    /// The current operational state (e.g., Reset, SplashScreen, GameRunning).
    pub state: FirmwareState,
    /// The desired application to run after boot (Hub or specific Cartridge).
    pub boot_target: BootTarget,
    /// State-machine lifecycle tracker.
    state_initialized: bool,
    game_input_barrier_frames: u8,
}

impl Firmware {
    /// Initializes the firmware in the `Reset` state.
    pub fn new(cap_config: Option<CertificationConfig>) -> Self {
        Self {
            os: SystemOS::new(cap_config),
            hub: PrometeuHub::new(),
            state: FirmwareState::Reset(ResetStep),
            boot_target: BootTarget::Hub,
            state_initialized: false,
            game_input_barrier_frames: 0,
        }
    }

    /// The main entry point for the Host to advance the system logic.
    ///
    /// This method is called exactly once per Host frame (60Hz).
    /// It updates peripheral signals and delegates the logic to the current state.
    pub fn tick(&mut self, signals: &InputSignals, platform: &mut dyn RuntimePlatform) {
        self.sync_audio(platform);
        self.tick_inner(signals, platform);
        self.sync_audio(platform);
    }

    fn sync_audio(&mut self, platform: &mut dyn RuntimePlatform) {
        let task = self.os.lifecycle().resident_game_task().map(|task| task.0);
        let suspended = matches!(
            self.os.lifecycle().resident_game().map(|game| game.state),
            Some(ResidentGameState::PausedSuspended)
        );
        let paused = self.game_lifecycle_audio_paused() || self.os.vm().paused();
        platform.audio_mut().set_session(task);
        platform.audio_mut().set_paused(paused);
        // Without a pause hook the OS can suspend synchronously, bypassing the
        // callback runner. Complete the same audio boundary before resuming.
        // A real hook already published its prefix; repeating an empty flush is inert.
        if suspended && platform.audio().lifecycle_ready() {
            platform.audio_mut().begin_lifecycle();
            platform.audio_mut().finish_lifecycle(true);
        }
    }

    fn tick_inner(&mut self, signals: &InputSignals, platform: &mut dyn RuntimePlatform) {
        self.os.poll_background_io(platform);
        if self.os.memcard().host_faulted() {
            // Keep the resident VM, snapshots, and worker-owned buffers alive. A
            // stuck host operation cannot be repaired by launching another worker.
            self.state = FirmwareState::MemoryIoFault;
            self.state_initialized = true;
            self.on_update(signals, platform);
            return;
        }
        if self.os.memcard().session.removal_pending()
            && let Some(task) = self.os.lifecycle().resident_game_task()
        {
            if self.os.lifecycle().task_state(task)
                == Some(prometeu_system::task::TaskState::Suspended)
            {
                if !matches!(
                    self.state,
                    FirmwareState::MemoryCardRemoved(_) | FirmwareState::ConfirmDiscard(_)
                ) {
                    self.state = FirmwareState::MemoryCardRemoved(Default::default());
                    self.state_initialized = true;
                }
            } else {
                self.request_home_from_host();
            }
        }
        let barriered_signals = InputSignals::default();
        let effective_signals = if self.game_input_barrier_frames > 0 {
            self.game_input_barrier_frames -= 1;
            &barriered_signals
        } else {
            signals
        };

        // 0. Process asset commits at the beginning of the frame boundary.
        platform.assets_mut().apply_commits();

        // 1. Update the peripheral state using the latest signals from the Host.
        // This ensures input is consistent throughout the entire update.
        platform.input_mut().pad_mut().begin_frame(effective_signals);
        platform.input_mut().touch_mut().begin_frame(effective_signals);

        // 2. State machine lifecycle management.
        if !self.state_initialized {
            self.on_enter(effective_signals, platform);
            self.state_initialized = true;
        }

        // Hooks run after leaving gameplay and before completing OS suspension/resume.
        if let Some((task_id, result)) = self.os.vm().poll_pending_lifecycle(platform) {
            if let Err(report) = result {
                let _ = self.os.lifecycle().crash_task(task_id, Some(&report));
                self.change_state(
                    FirmwareState::AppCrashes(crate::firmware::firmware_state::AppCrashesStep {
                        report,
                    }),
                    effective_signals,
                    platform,
                );
            } else if matches!(self.state, FirmwareState::GameRunning(_))
                && matches!(
                    self.os.lifecycle().task_state(task_id),
                    Some(
                        prometeu_system::task::TaskState::Suspended
                            | prometeu_system::task::TaskState::Closed
                    )
                )
            {
                self.os.vm().transition_render_owner(
                    AppMode::Shell,
                    prometeu_hal::title_identity::AppId::SYSTEM,
                );
                let state = match self.os.lifecycle().foreground_owner() {
                    prometeu_system::ForegroundOwner::Shell(task_id) => {
                        FirmwareState::ShellRunning(
                            crate::firmware::firmware_state::ShellRunningStep::new(task_id),
                        )
                    }
                    _ => FirmwareState::HubHome(crate::firmware::firmware_state::HubHomeStep),
                };
                self.change_state(state, effective_signals, platform);
            }
            return;
        }

        // 3. Update the current state and check for transitions.
        if let Some(next_state) = self.on_update(effective_signals, platform) {
            self.change_state(next_state, effective_signals, platform);
        }
    }

    /// Transitions the system to a new state, handling lifecycle hooks.
    pub fn change_state(
        &mut self,
        new_state: FirmwareState,
        signals: &InputSignals,
        platform: &mut dyn RuntimePlatform,
    ) {
        let new_state = match new_state {
            FirmwareState::ResumeResidentGame => {
                let Some(resume_state) = self.resident_game_resume_state() else {
                    return;
                };
                resume_state
            }
            state => state,
        };
        let entering_game_from_home = matches!(self.state, FirmwareState::HubHome(_))
            && matches!(new_state, FirmwareState::GameRunning(_));
        self.on_exit(signals, platform);
        self.state = new_state;
        self.state_initialized = false;
        if entering_game_from_home {
            self.game_input_barrier_frames = self.game_input_barrier_frames.max(1);
        }

        // Enter the new state immediately to avoid "empty" frames during transitions.
        self.on_enter(signals, platform);
        self.state_initialized = true;
    }

    /// Dispatches the `on_enter` event to the current state implementation.
    fn on_enter(&mut self, signals: &InputSignals, platform: &mut dyn RuntimePlatform) {
        let mut req = PrometeuContext {
            os: &mut self.os,
            hub: &mut self.hub,
            boot_target: &self.boot_target,
            signals,
            platform,
        };
        match &mut self.state {
            FirmwareState::Reset(s) => s.on_enter(&mut req),
            FirmwareState::SplashScreen(s) => s.on_enter(&mut req),
            FirmwareState::LaunchHub(s) => s.on_enter(&mut req),
            FirmwareState::HubHome(s) => s.on_enter(&mut req),
            FirmwareState::ConfirmDiscard(s) => s.on_enter(&mut req),
            FirmwareState::MemoryCardRemoved(s) => s.on_enter(&mut req),
            FirmwareState::LoadCartridge(s) => s.on_enter(&mut req),
            FirmwareState::ResumeResidentGame | FirmwareState::MemoryIoFault => {}
            FirmwareState::GameRunning(s) => s.on_enter(&mut req),
            FirmwareState::ShellRunning(s) => s.on_enter(&mut req),
            FirmwareState::AppCrashes(s) => s.on_enter(&mut req),
        }
    }

    /// Dispatches the `on_update` event to the current state implementation.
    /// Returns an optional `FirmwareState` if a transition is requested.
    fn on_update(
        &mut self,
        signals: &InputSignals,
        platform: &mut dyn RuntimePlatform,
    ) -> Option<FirmwareState> {
        let mut req = PrometeuContext {
            os: &mut self.os,
            hub: &mut self.hub,
            boot_target: &self.boot_target,
            signals,
            platform,
        };
        match &mut self.state {
            FirmwareState::Reset(s) => s.on_update(&mut req),
            FirmwareState::SplashScreen(s) => s.on_update(&mut req),
            FirmwareState::LaunchHub(s) => s.on_update(&mut req),
            FirmwareState::HubHome(s) => s.on_update(&mut req),
            FirmwareState::ConfirmDiscard(s) => s.on_update(&mut req),
            FirmwareState::MemoryCardRemoved(s) => s.on_update(&mut req),
            FirmwareState::LoadCartridge(s) => s.on_update(&mut req),
            FirmwareState::ResumeResidentGame => None,
            FirmwareState::MemoryIoFault => {
                use prometeu_hal::color::Color;
                use prometeu_hal::{FrameId, GfxUiCommand, RenderSubmission, ShellUiFramePacket};
                let lines = [
                    "Memory-card IO did not stop in time.",
                    "Save outcome may be unknown.",
                    "Restart the host before using storage again.",
                ];
                let mut commands = vec![GfxUiCommand::Clear { color: Color::BLACK }];
                commands.extend(lines.into_iter().enumerate().map(|(i, text)| {
                    GfxUiCommand::DrawText {
                        x: 8,
                        y: 8 + i as i32 * 20,
                        text: text.into(),
                        color: Color::WHITE,
                    }
                }));
                let _ = req.platform.render_submission_sink().submit_render_submission(
                    RenderSubmission::shell_ui(FrameId::ZERO, ShellUiFramePacket::new(commands)),
                );
                None
            }
            FirmwareState::GameRunning(s) => s.on_update(&mut req),
            FirmwareState::ShellRunning(s) => s.on_update(&mut req),
            FirmwareState::AppCrashes(s) => s.on_update(&mut req),
        }
    }

    /// Dispatches the `on_exit` event to the current state implementation.
    fn on_exit(&mut self, signals: &InputSignals, platform: &mut dyn RuntimePlatform) {
        let mut req = PrometeuContext {
            os: &mut self.os,
            hub: &mut self.hub,
            boot_target: &self.boot_target,
            signals,
            platform,
        };
        match &mut self.state {
            FirmwareState::Reset(s) => s.on_exit(&mut req),
            FirmwareState::SplashScreen(s) => s.on_exit(&mut req),
            FirmwareState::LaunchHub(s) => s.on_exit(&mut req),
            FirmwareState::HubHome(s) => s.on_exit(&mut req),
            FirmwareState::ConfirmDiscard(s) => s.on_exit(&mut req),
            FirmwareState::MemoryCardRemoved(s) => s.on_exit(&mut req),
            FirmwareState::LoadCartridge(s) => s.on_exit(&mut req),
            FirmwareState::ResumeResidentGame | FirmwareState::MemoryIoFault => {}
            FirmwareState::GameRunning(s) => s.on_exit(&mut req),
            FirmwareState::ShellRunning(s) => s.on_exit(&mut req),
            FirmwareState::AppCrashes(s) => s.on_exit(&mut req),
        }
    }

    pub fn load_cartridge(&mut self, cartridge: Cartridge) {
        self.state = FirmwareState::LoadCartridge(LoadCartridgeStep::new(cartridge));
        self.state_initialized = false;
    }

    pub fn request_home_from_host(&mut self) {
        self.os.emit_log(
            LogLevel::Info,
            LogSource::Pos,
            LogBody::native("pos.home.request", "pos", "Host requested Home/SystemOS", [], 0),
        );
        if let FirmwareState::GameRunning(step) = &self.state {
            if let Err(error) = self.os.lifecycle().request_home_from_game(step.task_id) {
                self.os.emit_log(
                    LogLevel::Warn,
                    LogSource::Pos,
                    LogBody::native(
                        "pos.home.pause_failed",
                        "pos",
                        "Home/SystemOS request could not pause Game: {error}",
                        [("error", LogValue::String(format!("{error:?}")))],
                        0,
                    ),
                );
            } else {
                self.game_input_barrier_frames = 1;
            }
        }
    }

    pub fn resume_resident_game_from_home(&mut self) -> bool {
        let Some(state) = self.resident_game_resume_state() else {
            return false;
        };

        self.state = state;
        self.state_initialized = false;
        true
    }

    fn resident_game_resume_state(&mut self) -> Option<FirmwareState> {
        let task_id = self.os.lifecycle().resident_game_task()?;

        if let Err(error) = self.os.lifecycle().resume_task(task_id) {
            self.os.emit_log(
                LogLevel::Warn,
                LogSource::Pos,
                LogBody::native(
                    "pos.game.resume_failed",
                    "pos",
                    "Resident Game resume failed: {error}",
                    [("error", LogValue::String(format!("{error:?}")))],
                    0,
                ),
            );
            return None;
        }

        let app_id = self
            .os
            .sessions()
            .vm_session_for_task(task_id)
            .map(|session| session.app_id)
            .unwrap_or_else(|| self.os.vm().current_app_id());
        self.os.vm().transition_render_owner(AppMode::Game, app_id);
        self.game_input_barrier_frames = self.game_input_barrier_frames.max(1);
        Some(FirmwareState::GameRunning(GameRunningStep::new(task_id)))
    }

    pub fn game_lifecycle_audio_paused(&mut self) -> bool {
        matches!(
            self.os.lifecycle().resident_game().map(|game| game.state),
            Some(
                ResidentGameState::PauseRequested { .. }
                    | ResidentGameState::PausedSuspended
                    | ResidentGameState::ResumeRequested,
            )
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::firmware::firmware_state::HubHomeStep;
    use crate::firmware::resident_game_termination::{self, ResidentGameTerminationOutcome};
    use prometeu_bytecode::assembler::assemble;
    use prometeu_bytecode::model::SyscallDecl;
    use prometeu_drivers::{GlyphBankPoolAccess, TestPlatform, TilemapBankPoolAccess};
    use prometeu_hal::RuntimePlatform;
    use prometeu_hal::app_mode::AppMode;
    use prometeu_hal::asset::{BankType, SlotRef};
    use prometeu_hal::cartridge::AssetsPayloadSource;
    use prometeu_hal::color::Color;
    use prometeu_hal::log::{LogLevel, LogSource};
    use prometeu_hal::primitives::Rect;
    use prometeu_hal::syscalls::{Syscall, caps};
    use prometeu_system::process::ProcessState;
    use prometeu_system::task::{TaskId, TaskState};
    use prometeu_system::windows::WindowOwner;
    use prometeu_system::{
        CrashReport, ForegroundOwner, GameLifecycleEventKind, HUB_SUSPENDED_GAME_KILL_CONTROL,
        ResidentGameState, discover_games_root,
    };
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TestGameRoot {
        path: PathBuf,
    }

    impl TestGameRoot {
        fn new() -> Self {
            let unique = TEST_DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "prometeu-firmware-game-root-test-{}-{}",
                std::process::id(),
                unique
            ));
            fs::create_dir_all(&path).expect("test game root should be created");
            Self { path }
        }

        fn add_game(&self, name: &str, with_program: bool) -> PathBuf {
            self.add_game_with_identity(
                name,
                "00000000-0000-4000-8000-00000000002a"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Stress",
                "1.0.0",
                with_program,
            )
        }

        fn add_game_with_identity(
            &self,
            name: &str,
            app_id: AppId,
            title: &str,
            app_version: &str,
            with_program: bool,
        ) -> PathBuf {
            let program = with_program.then(halting_program);
            self.add_game_with_program(name, app_id, title, app_version, program)
        }

        fn add_game_with_program(
            &self,
            name: &str,
            app_id: AppId,
            title: &str,
            app_version: &str,
            program: Option<Vec<u8>>,
        ) -> PathBuf {
            let cart = self.path.join(name);
            fs::create_dir_all(&cart).expect("test cartridge should be created");
            let manifest = format!(
                r#"{{
                    "magic": "PMTU",
                    "cartridge_version": 2,
                    "app_id": "{app_id}",
                    "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000",
                    "title": "{title}",
                    "app_version": "{app_version}",
                    "app_mode": "Game"
                }}"#
            );
            fs::write(cart.join("manifest.json"), manifest)
                .expect("test manifest should be written");
            if let Some(program) = program {
                fs::write(cart.join("program.pbx"), program)
                    .expect("test program should be written");
            }
            cart
        }
    }

    impl Drop for TestGameRoot {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn halting_program() -> Vec<u8> {
        let code = assemble("HALT").expect("assemble");
        TestProgram {
            const_pool: vec![],
            functions: vec![FunctionDecl {
                lifecycle_role: Default::default(),
                code_offset: 0,
                code_len: code.len() as u32,

                signature: int64_signature(0, 0),
                captures: vec![],
                name: None,
                local_slots: 0,
                max_stack_slots: 256,
            }],
            code,
            debug_info: None,
            exports: vec![],
            syscalls: vec![],
        }
        .serialize()
    }

    fn repository_test_cartridges_root() -> PathBuf {
        PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../..").join("test-cartridges")
    }

    fn invalid_game_cartridge() -> Cartridge {
        Cartridge {
            identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
                .parse()
                .unwrap(),
            memcard_slots: None,
            app_id: "00000000-0000-4000-8000-000000000007"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            title: "Broken Cart".into(),
            app_version: "1.0.0".into(),
            app_mode: AppMode::Game,
            capabilities: 0,
            program: vec![0, 0, 0, 0],
            assets: AssetsPayloadSource::empty(),
            asset_table: vec![],
            preload: vec![],
        }
    }

    fn trapping_game_cartridge() -> Cartridge {
        let code = assemble("PUSH_BOOL 1\nHOSTCALL 0\nHALT").expect("assemble");
        let program = TestProgram {
            const_pool: vec![],
            functions: vec![FunctionDecl {
                lifecycle_role: Default::default(),
                code_offset: 0,
                code_len: code.len() as u32,

                signature: int64_signature(0, 0),
                captures: vec![],
                name: None,
                local_slots: 0,
                max_stack_slots: 256,
            }],
            code,
            debug_info: None,
            exports: vec![],
            syscalls: vec![SyscallDecl {
                module: "gfx2d".into(),
                name: "clear".into(),
                version: 1,
                arg_slots: 1,
                ret_slots: 0,
            }],
        }
        .serialize();

        Cartridge {
            identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
                .parse()
                .unwrap(),
            memcard_slots: None,
            app_id: "00000000-0000-4000-8000-000000000008"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            title: "Trap Cart".into(),
            app_version: "1.0.0".into(),
            app_mode: AppMode::Game,
            capabilities: caps::GFX,
            program,
            assets: AssetsPayloadSource::empty(),
            asset_table: vec![],
            preload: vec![],
        }
    }

    fn valid_cartridge(app_mode: AppMode) -> Cartridge {
        valid_cartridge_with(
            app_mode,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Valid Cart",
        )
    }

    fn valid_cartridge_with(app_mode: AppMode, app_id: AppId, title: &str) -> Cartridge {
        Cartridge {
            identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
                .parse()
                .unwrap(),
            memcard_slots: None,
            app_id,
            title: title.into(),
            app_version: "1.0.0".into(),
            app_mode,
            capabilities: caps::NONE,
            program: halting_program(),
            assets: AssetsPayloadSource::empty(),
            asset_table: vec![],
            preload: vec![],
        }
    }

    fn vm_session_tick_index(firmware: &mut Firmware, task_id: TaskId) -> u64 {
        firmware
            .os
            .sessions()
            .vm_session_for_task(task_id)
            .expect("VM session should exist")
            .runtime
            .tick_index
    }

    fn load_shell_running_firmware() -> (Firmware, TestPlatform, InputSignals, TaskId) {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Shell));
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };

        (firmware, platform, signals, task_id)
    }

    fn hub_home_firmware() -> (Firmware, TestPlatform) {
        let mut firmware = Firmware::new(None);
        firmware.state = FirmwareState::HubHome(HubHomeStep);
        firmware.state_initialized = false;

        (firmware, TestPlatform::new())
    }

    fn focus_window(firmware: &mut Firmware, owner: WindowOwner) {
        let mut windows = firmware.os.windows();
        windows.remove_all_windows();
        let id = windows.add_window(
            "Test Window".to_string(),
            owner,
            Rect { x: 0, y: 0, w: 10, h: 10 },
            Color::WHITE,
        );
        windows.set_focus(id);
    }

    fn front_buffer_pixel(platform: &TestPlatform, x: i32, y: i32) -> u32 {
        const FRAMEBUFFER_WIDTH: usize = prometeu_hal::graphics_contract::WIDTH;
        let index = x as usize + y as usize * FRAMEBUFFER_WIDTH;
        platform.local_hardware().gfx.front_buffer()[index]
    }

    fn wait_for_cartridge_preload(firmware: &mut Firmware, platform: &mut TestPlatform) {
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(2);
        while matches!(firmware.state, FirmwareState::LoadCartridge(_)) {
            assert!(std::time::Instant::now() < deadline, "cartridge admission did not complete");
            firmware.tick(&InputSignals::default(), platform);
            std::thread::yield_now();
        }
    }

    #[test]
    fn load_cartridge_transitions_to_app_crashes_when_vm_init_fails() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(invalid_game_cartridge());
        firmware.tick(&signals, &mut platform);

        match &firmware.state {
            FirmwareState::AppCrashes(step) => match &step.report {
                CrashReport::VmInit { error } => {
                    assert!(matches!(error, prometeu_vm::VmInitError::RegistryLoadFailed(_)));
                }
                other => panic!("expected VmInit crash report, got {:?}", other),
            },
            other => panic!("expected AppCrashes state, got {:?}", other),
        }
    }

    #[test]
    fn game_running_transitions_to_app_crashes_when_runtime_surfaces_trap() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(trapping_game_cartridge());
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };

        firmware.tick(&signals, &mut platform);

        match &firmware.state {
            FirmwareState::AppCrashes(step) => match &step.report {
                CrashReport::VmTrap { trap } => {
                    assert!(trap.message.contains("Expected integer at index 0"));
                }
                other => panic!("expected VmTrap crash report, got {:?}", other),
            },
            other => panic!("expected AppCrashes state, got {:?}", other),
        }

        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Crashed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Crashed)
        );
    }

    #[test]
    fn reset_routes_hub_boot_target_to_splash_screen() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.boot_target = BootTarget::Hub;
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::SplashScreen(_)));
    }

    #[test]
    fn reset_routes_cartridge_boot_target_to_launch_hub() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.boot_target =
            BootTarget::Cartridge { path: "missing-cart".into(), debug: false, debug_port: 7777 };
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::LaunchHub(_)));
    }

    #[test]
    fn reset_clears_vm_sessions_and_runtime_identity() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        assert_eq!(firmware.os.sessions().vm_session_count(), 1);
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Valid Cart");

        firmware.change_state(FirmwareState::Reset(ResetStep), &signals, &mut platform);

        assert_eq!(firmware.os.sessions().vm_session_count(), 0);
        assert_eq!(firmware.os.vm().current_cartridge_title(), "");
        assert_eq!(firmware.os.lifecycle().resident_game(), None);
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Hub);
    }

    #[test]
    fn load_cartridge_routes_system_apps_to_system_running() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Shell));
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::ShellRunning(_)));
        assert!(firmware.os.windows().focused_window().is_some());
        assert_eq!(firmware.os.windows().window_count(), 1);
    }

    #[test]
    fn system_running_ticks_focused_system_app_through_hub_pipeline() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Shell));
        firmware.tick(&signals, &mut platform);
        let task_id = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };

        let tick_index_before_system_update = firmware.os.vm().tick_index();
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::ShellRunning(_)));
        assert!(firmware.os.windows().focused_window_belongs_to_task(task_id));
        assert_eq!(firmware.os.vm().tick_index(), tick_index_before_system_update + 1);
    }

    #[test]
    fn hub_home_does_not_launch_shell_before_home_input_is_armed() {
        let (mut firmware, mut platform) = hub_home_firmware();
        let signals = InputSignals { f_signal: true, x_pos: 112, y_pos: 172, ..Default::default() };

        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.windows().window_count(), 0);
    }

    #[test]
    fn hub_home_click_launches_shell_a_as_native_shell_task_window() {
        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 112, y_pos: 172, ..Default::default() };
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };

        assert!(firmware.os.windows().focused_window_belongs_to_task(task_id));
        assert_eq!(firmware.os.windows().window_count(), 1);
        assert_eq!(firmware.os.windows().windows()[0].title, "ShellA");
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Foreground));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Running)
        );
    }

    #[test]
    fn hub_home_click_launches_shell_b_as_native_shell_task_window() {
        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 256, y_pos: 172, ..Default::default() };
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };

        assert!(firmware.os.windows().focused_window_belongs_to_task(task_id));
        assert_eq!(firmware.os.windows().window_count(), 1);
        assert_eq!(firmware.os.windows().windows()[0].title, "ShellB");
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Foreground));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Running)
        );
    }

    #[test]
    fn hub_home_click_launches_game_library_entry_through_load_cartridge() {
        let root = TestGameRoot::new();
        root.add_game("stress", true);

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&signals, &mut platform);

        match &firmware.state {
            FirmwareState::LoadCartridge(step) => {
                assert_eq!(step.cartridge.title, "Stress");
                assert_eq!(
                    step.cartridge.app_id,
                    "00000000-0000-4000-8000-00000000002a"
                        .parse::<prometeu_hal::title_identity::AppId>()
                        .unwrap()
                );
            }
            other => panic!("expected LoadCartridge state, got {:?}", other),
        }
    }

    #[test]
    fn games_root_home_click_reaches_game_running() {
        let root = TestGameRoot::new();
        root.add_game("stress", true);

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&signals, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Stress");
        assert_eq!(firmware.os.windows().window_count(), 0);
    }

    #[test]
    fn hub_home_clicking_resident_game_resumes_same_task_without_reloading() {
        let root = TestGameRoot::new();
        root.add_game("stress", true);

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        firmware.tick(&InputSignals::default(), &mut platform);

        let launch_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&launch_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        let game_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));

        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&launch_click, &mut platform);

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, game_task),
            other => panic!("expected resident GameRunning state, got {:?}", other),
        }
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Game(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Foreground));
        assert_eq!(
            firmware.os.lifecycle().pending_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::ResumeForeground)
        );

        let held_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&held_click, &mut platform);

        assert!(!platform.input().pad().any());
        assert!(!platform.input().touch().f().down);
        assert!(firmware.os.lifecycle().pending_game_lifecycle_events().is_empty());
        assert_eq!(
            firmware.os.vm().delivered_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::ResumeForeground)
        );
    }

    #[test]
    fn hub_home_switches_same_suffix_titles_and_terminates_previous_session() {
        let root = TestGameRoot::new();
        root.add_game("stress", true);
        root.add_game_with_identity(
            "zzz-dummy",
            "12345678-1234-4234-8234-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Zzz Dummy",
            "1.0.0",
            true,
        );

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        let first_game_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected first GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(first_game_task));

        firmware.tick(&InputSignals::default(), &mut platform);
        let dummy_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&dummy_click, &mut platform);

        assert_eq!(firmware.os.lifecycle().task_state(first_game_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(first_game_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware
                .os
                .sessions()
                .vm_session_for_task(first_game_task)
                .map(|session| session.task_id),
            None
        );

        let second_game_task = firmware
            .os
            .lifecycle()
            .resident_game_task()
            .expect("replacement game should be resident");
        assert_ne!(second_game_task, first_game_task);
        assert_eq!(
            firmware
                .os
                .sessions()
                .vm_session_for_task(second_game_task)
                .map(|session| session.app_id),
            Some(
                "12345678-1234-4234-8234-00000000002a"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
            )
        );

        firmware.tick(&InputSignals::default(), &mut platform);

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, second_game_task),
            other => panic!("expected replacement GameRunning state, got {:?}", other),
        }
    }

    #[test]
    fn repository_stress_to_dummy_boy_switch_is_end_to_end() {
        let library = discover_games_root(
            repository_test_cartridges_root(),
            &prometeu_drivers::ControlledWallClock::default(),
        );
        assert!(library.entries().iter().any(|entry| {
            entry.app_id
                == "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
                && entry.title == "Stress Console"
        }));
        assert!(library.entries().iter().any(|entry| {
            entry.app_id
                == "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
                && entry.title == "Dummy Boy"
        }));

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(library);
        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        wait_for_cartridge_preload(&mut firmware, &mut platform);
        let stress_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected Stress GameRunning state, got {:?}", other),
        };
        assert_eq!(
            firmware.os.vm().current_app_id(),
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Stress Console");
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            Some(100)
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            Some(1)
        );
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::MUSIC, index: 0 }).asset_id,
            Some(201)
        );

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        let hub_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(hub_ownership.app_mode, AppMode::Shell);
        assert_eq!(hub_ownership.app_id, prometeu_hal::title_identity::AppId::SYSTEM);
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            Some(100)
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            Some(1)
        );
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::MUSIC, index: 0 }).asset_id,
            Some(201)
        );

        firmware.tick(&InputSignals::default(), &mut platform);
        let dummy_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&dummy_click, &mut platform);
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            None
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            None
        );
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::MUSIC, index: 0 }).asset_id,
            None
        );
        assert!(platform.local_hardware().memory_banks.glyph_bank_slot(0).is_none());
        assert!(platform.local_hardware().memory_banks.tilemap_bank_slot(0).is_none());

        assert_eq!(firmware.os.lifecycle().task_state(stress_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(stress_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(stress_task).map(|session| session.task_id),
            None
        );

        let dummy_task = firmware
            .os
            .lifecycle()
            .resident_game_task()
            .expect("Dummy Boy should be resident after switch load");
        assert_ne!(dummy_task, stress_task);
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(dummy_task).map(|session| {
                (session.app_id, session.title.clone(), session.app_version.clone())
            }),
            Some((
                "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Dummy Boy".to_string(),
                "0.1.0".to_string()
            ))
        );

        firmware.tick(&InputSignals::default(), &mut platform);
        wait_for_cartridge_preload(&mut firmware, &mut platform);

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, dummy_task),
            other => panic!("expected Dummy Boy GameRunning state, got {:?}", other),
        }
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Game(dummy_task));
        assert_eq!(
            firmware.os.vm().current_app_id(),
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Dummy Boy");

        firmware.tick(&InputSignals::default(), &mut platform);

        let dummy_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(dummy_ownership.app_mode, AppMode::Game);
        assert_eq!(
            dummy_ownership.app_id,
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );

        let front = platform.local_hardware().gfx.front_buffer();
        let center = prometeu_hal::graphics_contract::WIDTH / 2
            + (prometeu_hal::graphics_contract::HEIGHT / 2)
                * prometeu_hal::graphics_contract::WIDTH;
        assert_eq!(front[center], Color::GREEN.raw());

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        let hub_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(hub_ownership.app_mode, AppMode::Shell);
        assert_eq!(hub_ownership.app_id, prometeu_hal::title_identity::AppId::SYSTEM);

        firmware.tick(&InputSignals::default(), &mut platform);
        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);

        wait_for_cartridge_preload(&mut firmware, &mut platform);
        assert_eq!(firmware.os.lifecycle().task_state(dummy_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(dummy_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(dummy_task).map(|session| session.task_id),
            None
        );
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            Some(100)
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            Some(1)
        );
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::MUSIC, index: 0 }).asset_id,
            Some(201)
        );
        assert!(platform.local_hardware().memory_banks.glyph_bank_slot(0).is_some());
        assert!(platform.local_hardware().memory_banks.tilemap_bank_slot(0).is_some());

        let second_stress_task = firmware
            .os
            .lifecycle()
            .resident_game_task()
            .expect("Stress should be resident after switching back");
        assert_ne!(second_stress_task, stress_task);
        assert_ne!(second_stress_task, dummy_task);

        firmware.tick(&InputSignals::default(), &mut platform);

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, second_stress_task),
            other => panic!("expected second Stress GameRunning state, got {:?}", other),
        }
        assert_eq!(
            firmware.os.vm().current_app_id(),
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Stress Console");

        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(stress_ownership.app_mode, AppMode::Game);
        assert_eq!(
            stress_ownership.app_id,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
    }

    #[test]
    fn resident_game_termination_noops_when_no_game_is_resident() {
        let (mut firmware, mut platform) = hub_home_firmware();
        let ownership_before = firmware.os.vm().active_render_ownership();

        let outcome = resident_game_termination::terminate_resident_game(
            &mut firmware.os,
            &mut platform,
            true,
        )
        .expect("no resident game termination should not fail");

        assert_eq!(outcome, ResidentGameTerminationOutcome::NoResidentGame);
        assert_eq!(firmware.os.vm().active_render_ownership(), ownership_before);
        assert_eq!(firmware.os.lifecycle().resident_game_task(), None);
        assert!(
            !firmware
                .os
                .recent_logs(16)
                .iter()
                .any(|event| event.body.message().contains("Resident game killed from Hub"))
        );
    }

    #[test]
    fn resident_game_termination_closes_session_and_cleans_runtime_state() {
        let library = discover_games_root(
            repository_test_cartridges_root(),
            &prometeu_drivers::ControlledWallClock::default(),
        );
        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(library);
        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        wait_for_cartridge_preload(&mut firmware, &mut platform);
        let stress_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected Stress GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(stress_task));
        assert!(firmware.game_lifecycle_audio_paused());
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            Some(100)
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            Some(1)
        );
        assert!(platform.local_hardware().memory_banks.glyph_bank_slot(0).is_some());
        assert!(platform.local_hardware().memory_banks.tilemap_bank_slot(0).is_some());

        let outcome = resident_game_termination::terminate_resident_game(
            &mut firmware.os,
            &mut platform,
            true,
        )
        .expect("resident game termination should succeed");

        assert_eq!(
            outcome,
            ResidentGameTerminationOutcome::Terminated {
                task_id: stress_task,
                title: "Stress Console".to_string()
            }
        );
        assert_eq!(firmware.os.lifecycle().resident_game_task(), None);
        assert_eq!(firmware.os.lifecycle().task_state(stress_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(stress_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(stress_task).map(|session| session.task_id),
            None
        );
        assert!(!firmware.game_lifecycle_audio_paused());

        let ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(ownership.app_mode, AppMode::Shell);
        assert_eq!(ownership.app_id, prometeu_hal::title_identity::AppId::SYSTEM);
        assert_eq!(platform.local_hardware().frame_composer.active_tilemap_bank_slot(), None);
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            None
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            None
        );
        assert!(platform.local_hardware().memory_banks.glyph_bank_slot(0).is_none());
        assert!(platform.local_hardware().memory_banks.tilemap_bank_slot(0).is_none());

        assert!(
            firmware.os.recent_logs(32).iter().any(|event| {
                event.level == LogLevel::Info
                    && event.source == LogSource::Hub
                    && event.body.message() == "Resident game killed from Hub: Stress Console"
            }),
            "manual Hub kill should emit an INFO log"
        );
    }

    #[test]
    fn hub_kill_control_click_terminates_resident_game_and_stays_home() {
        let library = discover_games_root(
            repository_test_cartridges_root(),
            &prometeu_drivers::ControlledWallClock::default(),
        );
        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(library);
        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        wait_for_cartridge_preload(&mut firmware, &mut platform);
        let stress_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected Stress GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(stress_task));

        let kill_sample_x = HUB_SUSPENDED_GAME_KILL_CONTROL.x + 2;
        let kill_sample_y = HUB_SUSPENDED_GAME_KILL_CONTROL.y + 2;
        assert_eq!(
            front_buffer_pixel(&platform, kill_sample_x, kill_sample_y),
            Color::rgb(164, 32, 40).raw(),
            "Hub should render the suspended-game kill control before click"
        );

        let kill_click = InputSignals {
            f_signal: true,
            x_pos: HUB_SUSPENDED_GAME_KILL_CONTROL.x,
            y_pos: HUB_SUSPENDED_GAME_KILL_CONTROL.y,
            ..Default::default()
        };
        firmware.tick(&kill_click, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Hub);
        assert_eq!(firmware.os.lifecycle().resident_game_task(), None);
        assert_eq!(firmware.os.lifecycle().resident_game(), None);
        assert_eq!(firmware.os.lifecycle().task_state(stress_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(stress_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(stress_task).map(|session| session.task_id),
            None
        );
        assert!(!firmware.game_lifecycle_audio_paused());
        assert!(!firmware.resume_resident_game_from_home());

        let ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(ownership.app_mode, AppMode::Shell);
        assert_eq!(ownership.app_id, prometeu_hal::title_identity::AppId::SYSTEM);
        assert_eq!(platform.local_hardware().frame_composer.active_tilemap_bank_slot(), None);
        assert_eq!(
            platform.assets().slot_info(SlotRef { asset_type: BankType::GLYPH, index: 0 }).asset_id,
            None
        );
        assert_eq!(
            platform
                .assets()
                .slot_info(SlotRef { asset_type: BankType::TILEMAP, index: 0 })
                .asset_id,
            None
        );
        assert!(platform.local_hardware().memory_banks.glyph_bank_slot(0).is_none());
        assert!(platform.local_hardware().memory_banks.tilemap_bank_slot(0).is_none());
        assert!(
            firmware.os.recent_logs(32).iter().any(|event| {
                event.level == LogLevel::Info
                    && event.source == LogSource::Hub
                    && event.body.message() == "Resident game killed from Hub: Stress Console"
            }),
            "Hub kill control should use the canonical manual kill log"
        );

        firmware.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            front_buffer_pixel(&platform, kill_sample_x, kill_sample_y),
            Color::rgb(12, 14, 22).raw(),
            "Hub should stop rendering the kill control after the game is gone"
        );
    }

    #[test]
    fn failed_game_switch_returns_home_without_restoring_previous_game() {
        let root = TestGameRoot::new();
        root.add_game("stress", true);
        root.add_game_with_program(
            "zzz-broken",
            "00000000-0000-4000-8000-00000000002b"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Zzz Broken",
            "1.0.0",
            Some(vec![0, 0, 0, 0]),
        );

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        firmware.tick(&InputSignals::default(), &mut platform);

        let stress_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&stress_click, &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        let first_game_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected first GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        let broken_click =
            InputSignals { f_signal: true, x_pos: 72, y_pos: 118, ..Default::default() };
        firmware.tick(&broken_click, &mut platform);

        assert_eq!(firmware.os.lifecycle().task_state(first_game_task), Some(TaskState::Closed));
        assert_eq!(
            firmware
                .os
                .sessions()
                .vm_session_for_task(first_game_task)
                .map(|session| session.task_id),
            None
        );
        let partial_task = firmware
            .os
            .lifecycle()
            .resident_game_task()
            .expect("failed target should be resident until recovery tick");
        assert_ne!(partial_task, first_game_task);

        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), None);
        assert_eq!(firmware.os.lifecycle().task_state(first_game_task), Some(TaskState::Closed));
        assert_eq!(firmware.os.lifecycle().task_state(partial_task), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(partial_task),
            Ok(ProcessState::Stopped)
        );
        assert_eq!(
            firmware.os.sessions().vm_session_for_task(partial_task).map(|session| session.task_id),
            None
        );
        assert!(firmware.os.recent_logs(16).iter().any(|event| {
            event.body.message().contains(
                "Failed to switch to game Zzz Broken app_id 00000000-0000-4000-8000-00000000002b",
            )
        }));
    }

    #[test]
    fn invalid_games_root_candidate_is_omitted_from_home_launch_boundary() {
        let root = TestGameRoot::new();
        root.add_game("broken", false);

        let (mut firmware, mut platform) = hub_home_firmware();
        let library =
            discover_games_root(&root.path, &prometeu_drivers::ControlledWallClock::default());
        assert!(library.is_empty());
        assert!(!library.diagnostics().is_empty());
        firmware.hub.set_game_library(library);
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.vm().current_cartridge_title(), "");
    }

    #[test]
    fn direct_boot_target_still_reaches_game_running_without_games_root() {
        let root = TestGameRoot::new();
        let cart = root.add_game("stress", true);

        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        firmware.boot_target = BootTarget::Cartridge {
            path: cart.display().to_string(),
            debug: false,
            debug_port: 7777,
        };

        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);

        assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Stress");
    }

    #[test]
    fn hub_home_failed_game_launch_remains_home_and_logs_error() {
        let root = TestGameRoot::new();
        let cart = root.add_game("stress", true);

        let (mut firmware, mut platform) = hub_home_firmware();
        firmware.hub.set_game_library(discover_games_root(
            &root.path,
            &prometeu_drivers::ControlledWallClock::default(),
        ));
        fs::remove_file(cart.join("program.pbx")).expect("program should be removable");
        firmware.tick(&InputSignals::default(), &mut platform);

        let signals = InputSignals { f_signal: true, x_pos: 72, y_pos: 90, ..Default::default() };
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert!(
            firmware
                .os
                .recent_logs(16)
                .iter()
                .any(|entry| entry.body.message().contains("Failed to launch Home game"))
        );
    }

    #[test]
    fn shell_running_start_close_uses_lifecycle_and_returns_hub_home() {
        let (mut firmware, mut platform, _signals, task_id) = load_shell_running_firmware();
        let close_signals = InputSignals { start_signal: true, ..Default::default() };

        firmware.tick(&close_signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn shell_running_close_click_uses_lifecycle_and_returns_hub_home() {
        let (mut firmware, mut platform, _signals, task_id) = load_shell_running_firmware();
        let close_signals = InputSignals {
            f_signal: true,
            x_pos: prometeu_hal::graphics_contract::WIDTH as i32 - 60,
            y_pos: 24,
            ..Default::default()
        };

        firmware.tick(&close_signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn shell_running_closes_task_and_returns_hub_home_without_focused_window() {
        let (mut firmware, mut platform, signals, task_id) = load_shell_running_firmware();

        firmware.os.windows().remove_all_windows();
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn shell_running_closes_task_and_returns_hub_home_for_focused_hub_window() {
        let (mut firmware, mut platform, signals, task_id) = load_shell_running_firmware();

        focus_window(&mut firmware, WindowOwner::Hub);
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn shell_running_closes_task_and_returns_hub_home_for_focused_overlay_window() {
        let (mut firmware, mut platform, signals, task_id) = load_shell_running_firmware();

        focus_window(&mut firmware, WindowOwner::Overlay);
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn shell_running_closes_task_and_returns_hub_home_for_other_task_window() {
        let (mut firmware, mut platform, signals, task_id) = load_shell_running_firmware();

        focus_window(&mut firmware, WindowOwner::Task(TaskId(task_id.0 + 1)));
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Closed));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Stopped)
        );
    }

    #[test]
    fn load_cartridge_routes_game_apps_to_game_running() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
        assert_eq!(firmware.os.windows().window_count(), 0);
    }

    #[test]
    fn host_home_request_delivers_pause_tick_before_forced_suspension() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };
        let tick_index_before_home = firmware.os.vm().tick_index();
        let render_ownership_before_home = firmware.os.vm().active_render_ownership();
        assert_eq!(render_ownership_before_home.app_mode, AppMode::Game);
        assert_eq!(
            render_ownership_before_home.app_id,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );

        firmware.request_home_from_host();

        assert!(firmware.game_lifecycle_audio_paused());
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Game(task_id));
        assert_eq!(
            firmware.os.lifecycle().resident_game().map(|game| game.state),
            Some(ResidentGameState::PauseRequested { remaining_ticks: 1 })
        );
        assert_eq!(
            firmware.os.lifecycle().pending_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::Pause)
        );

        let held_signals =
            InputSignals { up_signal: true, f_signal: true, x_pos: 72, y_pos: 90, ..signals };
        firmware.tick(&held_signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Suspended));
        assert_eq!(
            firmware.os.lifecycle().process_state_for_task(task_id),
            Ok(ProcessState::Suspended)
        );
        assert_eq!(firmware.os.vm().tick_index(), tick_index_before_home + 1);
        assert!(!platform.input().pad().any());
        assert!(!platform.input().touch().f().down);

        let render_ownership_after_home = firmware.os.vm().active_render_ownership();
        assert_eq!(render_ownership_after_home.app_mode, AppMode::Shell);
        assert_eq!(render_ownership_after_home.app_id, prometeu_hal::title_identity::AppId::SYSTEM);
        assert!(firmware.os.lifecycle().pending_game_lifecycle_events().is_empty());
        assert_eq!(
            firmware.os.vm().delivered_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::Pause)
        );

        let tick_index_after_suspension = firmware.os.vm().tick_index();
        firmware.tick(&signals, &mut platform);
        assert_eq!(firmware.os.vm().tick_index(), tick_index_after_suspension);
    }

    #[test]
    fn resident_game_resume_restores_render_owner_after_resume_event_and_barriers_input() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        let task_id = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&signals, &mut platform);
        let hub_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(hub_ownership.app_mode, AppMode::Shell);
        assert_eq!(hub_ownership.app_id, prometeu_hal::title_identity::AppId::SYSTEM);

        assert!(firmware.resume_resident_game_from_home());
        assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
        assert!(!firmware.game_lifecycle_audio_paused());
        assert_eq!(
            firmware.os.lifecycle().pending_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::ResumeForeground)
        );

        let game_ownership = firmware.os.vm().active_render_ownership();
        assert_eq!(game_ownership.app_mode, AppMode::Game);
        assert_eq!(
            game_ownership.app_id,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );

        let held_signals =
            InputSignals { up_signal: true, f_signal: true, x_pos: 72, y_pos: 90, ..signals };
        firmware.tick(&held_signals, &mut platform);

        assert_eq!(firmware.os.lifecycle().task_state(task_id), Some(TaskState::Foreground));
        assert!(!platform.input().pad().any());
        assert!(!platform.input().touch().f().down);
        assert!(firmware.os.lifecycle().pending_game_lifecycle_events().is_empty());
        assert_eq!(
            firmware.os.vm().delivered_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::ResumeForeground)
        );
    }

    #[test]
    fn game_home_shell_hub_same_game_flow_is_end_to_end_deterministic() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        let game_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };

        firmware.request_home_from_host();
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Hub);
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));

        firmware.tick(&signals, &mut platform);
        let shell_a_click =
            InputSignals { f_signal: true, x_pos: 112, y_pos: 172, ..Default::default() };
        firmware.tick(&shell_a_click, &mut platform);

        let shell_task = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Shell(shell_task));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));

        let tick_index_before_native_shell_updates = firmware.os.vm().tick_index();
        for _ in 0..61 {
            firmware.tick(&signals, &mut platform);
        }

        assert!(matches!(firmware.state, FirmwareState::ShellRunning(_)));
        assert_eq!(firmware.os.vm().tick_index(), tick_index_before_native_shell_updates);
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));

        let close_shell = InputSignals { start_signal: true, ..Default::default() };
        firmware.tick(&close_shell, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Hub);
        assert_eq!(firmware.os.lifecycle().task_state(shell_task), Some(TaskState::Closed));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));

        assert!(firmware.resume_resident_game_from_home());

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, game_task),
            other => panic!("expected GameRunning state, got {:?}", other),
        }
        assert_eq!(firmware.os.lifecycle().foreground_owner(), ForegroundOwner::Game(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Foreground));
        assert_eq!(
            firmware.os.lifecycle().pending_game_lifecycle_events().last().map(|event| event.kind),
            Some(GameLifecycleEventKind::ResumeForeground)
        );
    }

    #[test]
    fn resident_game_and_vm_shell_sessions_tick_independently() {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge_with(
            AppMode::Game,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Resident Game",
        ));
        firmware.tick(&signals, &mut platform);

        let game_task = match &firmware.state {
            FirmwareState::GameRunning(step) => step.task_id,
            other => panic!("expected GameRunning state, got {:?}", other),
        };

        firmware.tick(&signals, &mut platform);
        let game_tick_before_home = vm_session_tick_index(&mut firmware, game_task);

        firmware.request_home_from_host();
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));
        let game_tick_after_suspend = vm_session_tick_index(&mut firmware, game_task);
        assert_eq!(game_tick_after_suspend, game_tick_before_home + 1);

        firmware.load_cartridge(valid_cartridge_with(
            AppMode::Shell,
            "00000000-0000-4000-8000-00000000004d"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "VM Shell",
        ));
        firmware.tick(&signals, &mut platform);

        let shell_task = match &firmware.state {
            FirmwareState::ShellRunning(step) => step.task_id,
            other => panic!("expected ShellRunning state, got {:?}", other),
        };

        assert_ne!(shell_task, game_task);
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));
        assert_eq!(firmware.os.lifecycle().task_state(game_task), Some(TaskState::Suspended));

        let shell_tick_before = vm_session_tick_index(&mut firmware, shell_task);
        for _ in 0..3 {
            firmware.tick(&signals, &mut platform);
        }

        assert_eq!(vm_session_tick_index(&mut firmware, game_task), game_tick_after_suspend);
        assert_eq!(vm_session_tick_index(&mut firmware, shell_task), shell_tick_before + 3);

        let close_shell = InputSignals { start_signal: true, ..Default::default() };
        firmware.tick(&close_shell, &mut platform);
        assert!(matches!(firmware.state, FirmwareState::HubHome(_)));
        assert_eq!(firmware.os.lifecycle().task_state(shell_task), Some(TaskState::Closed));
        assert_eq!(firmware.os.lifecycle().resident_game_task(), Some(game_task));

        assert!(firmware.resume_resident_game_from_home());
        firmware.tick(&signals, &mut platform);

        match &firmware.state {
            FirmwareState::GameRunning(step) => assert_eq!(step.task_id, game_task),
            other => panic!("expected GameRunning state, got {:?}", other),
        }
        assert!(vm_session_tick_index(&mut firmware, game_task) > game_tick_after_suspend);
    }

    #[test]
    fn direct_game_boot_does_not_depend_on_userland_run_cart_syscall() {
        assert!(Syscall::from_u32(0x0002).is_none());

        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();

        firmware.load_cartridge(valid_cartridge(AppMode::Game));
        firmware.tick(&signals, &mut platform);

        assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
        assert_eq!(firmware.os.vm().current_cartridge_title(), "Valid Cart");
    }
    fn lifecycle_cartridge(pause: &str, resume: &str) -> Cartridge {
        use prometeu_bytecode::registry::LifecycleRole;
        let mut program = TestProgram::single(
            assemble("FRAME_SYNC\nJMP 0").unwrap(),
            int64_signature(0, 0),
            0,
            8,
        );
        for (role, source) in
            [(LifecycleRole::BeforePause, pause), (LifecycleRole::BeforeResume, resume)]
        {
            if source.is_empty() {
                continue;
            }
            let code = assemble(source).unwrap();
            program.functions.push(FunctionDecl {
                lifecycle_role: role,
                code_offset: program.code.len() as u32,
                code_len: code.len() as u32,
                max_stack_slots: 8,
                ..Default::default()
            });
            program.code.extend(code);
        }
        let mut cartridge = valid_cartridge(AppMode::Game);
        cartridge.program = program.serialize();
        cartridge
    }

    fn load_lifecycle(pause: &str, resume: &str) -> (Firmware, TestPlatform, TaskId) {
        let mut firmware = Firmware::new(None);
        let mut platform = TestPlatform::new();
        firmware.load_cartridge(lifecycle_cartridge(pause, resume));
        firmware.tick(&InputSignals::default(), &mut platform);
        let task = firmware.os.lifecycle().resident_game_task().unwrap();
        (firmware, platform, task)
    }

    fn check_audio_lifecycle(partial: bool, hooks: bool) {
        use prometeu_bytecode::registry::LifecycleRole;
        use prometeu_drivers::AudioCommand;
        let mut program = TestProgram::single(
            assemble("PUSH_I32 0\nHOSTCALL 0\nPOP_N 1\nFRAME_SYNC\nJMP 0").unwrap(),
            int64_signature(0, 0),
            0,
            8,
        );
        program.syscalls.push(SyscallDecl {
            module: "audio".into(),
            name: "stop".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        });
        for (role, voice) in [(LifecycleRole::BeforePause, 1), (LifecycleRole::BeforeResume, 2)] {
            if !hooks {
                continue;
            }
            let code = assemble(&format!("PUSH_I32 {voice}\nHOSTCALL 0\nPOP_N 1\nRET")).unwrap();
            program.functions.push(FunctionDecl {
                lifecycle_role: role,
                code_offset: program.code.len() as u32,
                code_len: code.len() as u32,
                max_stack_slots: 8,
                ..Default::default()
            });
            program.code.extend(code);
        }
        let mut cartridge = valid_cartridge(AppMode::Game);
        cartridge.capabilities = caps::AUDIO;
        cartridge.program = program.serialize();
        let mut fw = Firmware::new(None);
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();
        fw.load_cartridge(cartridge);
        fw.tick(&signals, &mut platform);
        if partial {
            for _ in 0..2 {
                assert!(fw.os.vm().debug_step_active_session(&mut platform).is_none());
            }
        } else {
            fw.tick(&signals, &mut platform);
        }
        let task = fw.os.lifecycle().resident_game_task().unwrap();
        let transport = platform.local_hardware().audio.transport();
        assert_eq!(platform.audio().ready(), partial);
        fw.os.lifecycle().suspend_task(task).unwrap();
        fw.tick(&signals, &mut platform);
        let delivery = transport.try_take().unwrap();
        assert!(delivery.paused);
        if partial {
            assert!(delivery.frame.is_none());
        } else {
            assert!(matches!(delivery.frame.unwrap()[0], AudioCommand::Stop { voice_id: 0 }));
        }
        let lifecycle = delivery.lifecycle.unwrap_or_default();
        assert_eq!(lifecycle.len(), usize::from(partial) + usize::from(hooks));
        if partial {
            assert!(matches!(lifecycle[0], AudioCommand::Stop { voice_id: 0 }));
        }
        if hooks {
            assert!(matches!(lifecycle[usize::from(partial)], AudioCommand::Stop { voice_id: 1 }));
        }
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&signals, &mut platform);
        let delivery = transport.try_take().unwrap();
        assert!(!delivery.paused);
        if hooks {
            assert!(matches!(delivery.lifecycle.unwrap()[0], AudioCommand::Stop { voice_id: 2 }));
        } else {
            assert!(delivery.lifecycle.is_none());
            assert!(delivery.frame.is_none(), "hookless resume completed the prefix-free frame");
        }
        let epoch = delivery.epoch;
        fw.tick(&signals, &mut platform);
        if partial && hooks {
            assert!(
                platform.audio().ready(),
                "prefix must not be published again at frame completion"
            );
            fw.tick(&signals, &mut platform);
        }
        assert!(!platform.audio().ready());
        fw.change_state(FirmwareState::Reset(ResetStep), &signals, &mut platform);
        let delivery = transport.try_take().unwrap();
        assert!(delivery.epoch > epoch);
        assert!(delivery.frame.is_none() && delivery.lifecycle.is_none());
        assert!(platform.audio().ready());
    }

    #[test]
    fn audio_lifecycle_publishes_with_pending_frame_and_reset_invalidates_session() {
        check_audio_lifecycle(false, true);
    }

    #[test]
    fn audio_lifecycle_publishes_interrupted_frame_prefix_before_hook() {
        check_audio_lifecycle(true, true);
    }

    #[test]
    fn audio_lifecycle_flushes_prefix_when_optional_hooks_are_absent() {
        check_audio_lifecycle(true, false);
    }

    #[test]
    fn lifecycle_home_resume_callbacks_are_outside_frames_and_preserve_pc() {
        let (mut fw, mut platform, task) = load_lifecycle("RET", "RET");
        let signals = InputSignals::default();
        assert!(!fw.os.lifecycle().advance_game_pause_budget(task).unwrap());
        assert!(fw.os.vm().poll_pending_lifecycle(&mut platform).is_none());
        fw.request_home_from_host();
        fw.tick(&signals, &mut platform); // existing handoff tick
        let pc = fw.os.vm().active_pc();
        let ticks = vm_session_tick_index(&mut fw, task);
        let frames = fw.os.vm().completed_logical_frames();
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Foreground));
        fw.tick(&signals, &mut platform); // BeforePause only
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Suspended));
        assert_eq!(fw.os.vm().active_pc(), pc);
        assert_eq!(vm_session_tick_index(&mut fw, task), ticks);
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&signals, &mut platform); // BeforeResume only
        assert_eq!(fw.os.vm().active_pc(), pc);
        assert_eq!(vm_session_tick_index(&mut fw, task), ticks);
        assert_eq!(fw.os.vm().completed_logical_frames(), frames);
        assert_eq!(fw.os.lifecycle().resident_game().unwrap().state, ResidentGameState::Foreground);
        fw.tick(&signals, &mut platform);
        assert_eq!(vm_session_tick_index(&mut fw, task), ticks + 1);
    }

    #[test]
    fn lifecycle_direct_suspend_and_shell_handoff_wait_for_callback() {
        let (mut fw, mut platform, task) = load_lifecycle("RET", "RET");
        fw.os.lifecycle().suspend_task(task).unwrap();
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Foreground));
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Suspended));
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let shell = fw
            .os
            .sessions()
            .try_create_native_shell_task(
                "00000000-0000-4000-8000-000000000063"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
                "Tools",
            )
            .unwrap();
        assert_eq!(fw.os.lifecycle().foreground_owner(), ForegroundOwner::Game(task));
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(fw.os.lifecycle().foreground_owner(), ForegroundOwner::Shell(shell));
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Suspended));
    }

    #[test]
    fn lifecycle_debugger_retains_budget_and_steps_without_game_frames() {
        let (mut fw, mut platform, task) = load_lifecycle("PUSH_I32 7\nSET_GLOBAL 0\nRET", "RET");
        fw.os.lifecycle().suspend_task(task).unwrap();
        let offset = assemble("FRAME_SYNC\nJMP 0").unwrap().len();
        fw.os.vm().insert_active_breakpoint(offset);
        fw.tick(&InputSignals::default(), &mut platform);
        assert!(fw.os.vm().paused());
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Foreground));
        let remaining =
            fw.os.sessions().vm_session_for_task(task).unwrap().vm.lifecycle_remaining_cycles();
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.sessions().vm_session_for_task(task).unwrap().vm.lifecycle_remaining_cycles(),
            remaining
        );
        for _ in 0..3 {
            assert!(fw.os.vm().debug_step_active_session(&mut platform).is_none());
        }
        assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Suspended));
        assert_eq!(vm_session_tick_index(&mut fw, task), 0);
    }

    #[test]
    fn lifecycle_faults_exhaustion_and_halt_never_resume_gameplay() {
        for body in ["FRAME_SYNC\nRET", "JMP 0", "HALT"] {
            let (mut fw, mut platform, task) = load_lifecycle(body, "RET");
            fw.os.lifecycle().suspend_task(task).unwrap();
            for _ in 0..8 {
                fw.tick(&InputSignals::default(), &mut platform);
                if fw.os.lifecycle().task_state(task) != Some(TaskState::Foreground) {
                    break;
                }
            }
            if body == "HALT" {
                assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Closed));
                assert!(matches!(fw.state, FirmwareState::HubHome(_)));
            } else {
                assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Crashed));
                let FirmwareState::AppCrashes(step) = &fw.state else { panic!("expected crash") };
                assert!(step.report.to_string().contains("BeforePause"));
            }
            assert_eq!(vm_session_tick_index(&mut fw, task), 0);
        }
    }
    #[test]
    fn lifecycle_debugger_hostcalls_use_real_session_handles() {
        use prometeu_bytecode::registry::LifecycleRole;
        let main = assemble("FRAME_SYNC\nJMP 0").unwrap();
        let mut program = TestProgram::single(main, int64_signature(0, 0), 0, 8);
        let hook =
            assemble("PUSH_CONST 0\nHOSTCALL 0\nPOP_N 1\nPUSH_I32 42\nHOSTCALL 1\nRET").unwrap();
        program
            .const_pool
            .push(prometeu_bytecode::model::ConstantPoolEntry::String("/missing".into()));
        program.syscalls.push(SyscallDecl {
            module: "fs".into(),
            name: "open".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        });
        program.functions.push(FunctionDecl {
            lifecycle_role: LifecycleRole::BeforePause,
            code_offset: program.code.len() as u32,
            code_len: hook.len() as u32,
            max_stack_slots: 8,
            ..Default::default()
        });
        program.code.extend(hook);
        program.syscalls.push(SyscallDecl {
            module: "fs".into(),
            name: "close".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        });
        let mut cartridge = valid_cartridge(AppMode::Game);
        cartridge.capabilities = caps::FS;
        cartridge.program = program.serialize();
        let mut fw = Firmware::new(None);
        let mut platform = TestPlatform::new();
        fw.load_cartridge(cartridge);
        fw.tick(&InputSignals::default(), &mut platform);
        let task = fw.os.lifecycle().resident_game_task().unwrap();
        fw.os
            .sessions()
            .vm_session_for_task_mut(task)
            .unwrap()
            .open_files
            .insert(42, "/save".into());
        fw.os.lifecycle().suspend_task(task).unwrap();
        fw.os.vm().set_paused(true);
        assert_eq!(
            fw.os.sessions().vm_session_for_task(task).unwrap().fs_state,
            prometeu_system::fs::FsState::Unmounted
        );
        // fs.open returns an ordinary error value on this unmounted session.
        for _ in 0..6 {
            assert!(fw.os.vm().debug_step_active_session(&mut platform).is_none());
        }
        assert!(fw.os.sessions().vm_session_for_task(task).unwrap().open_files.is_empty());
        let pc = fw.os.vm().active_pc();
        assert!(fw.os.vm().debug_step_active_session(&mut platform).is_none());
        assert_eq!(fw.os.vm().active_pc(), pc);
        assert!(fw.os.vm().tick_session(task, &InputSignals::default(), &mut platform).is_none());
        assert_eq!(fw.os.vm().active_pc(), pc);
        fw.tick(&InputSignals::default(), &mut platform);
        assert!(matches!(fw.state, FirmwareState::HubHome(_)));
        assert_eq!(vm_session_tick_index(&mut fw, task), 0);
    }

    #[test]
    fn lifecycle_resume_failure_blocks_gameplay_and_conflicting_pause_request() {
        let (mut fw, mut platform, task) = load_lifecycle("RET", "FRAME_SYNC\nRET");
        fw.os.lifecycle().suspend_task(task).unwrap();
        fw.tick(&InputSignals::default(), &mut platform);
        assert!(fw.resume_resident_game_from_home());
        assert!(fw.os.lifecycle().request_home_from_game(task).is_err());
        assert!(fw.os.lifecycle().suspend_task(task).is_err());
        fw.tick(&InputSignals::default(), &mut platform);
        let FirmwareState::AppCrashes(step) = &fw.state else { panic!("expected failure") };
        assert!(step.report.to_string().contains("BeforeResume"));
        assert_eq!(vm_session_tick_index(&mut fw, task), 0);
    }
    #[test]
    fn lifecycle_roles_are_independently_optional() {
        for (pause, resume) in [("", "RET"), ("RET", "")] {
            let (mut fw, mut platform, task) = load_lifecycle(pause, resume);
            fw.request_home_from_host();
            for _ in 0..2 {
                fw.tick(&InputSignals::default(), &mut platform);
            }
            assert_eq!(fw.os.lifecycle().task_state(task), Some(TaskState::Suspended));
            assert!(fw.resume_resident_game_from_home());
            fw.tick(&InputSignals::default(), &mut platform);
            assert_eq!(
                fw.os.lifecycle().resident_game().unwrap().state,
                ResidentGameState::Foreground
            );
        }
    }
    #[test]
    fn memory_only_admission_runs_typed_guest_boot_and_warns_before_discard() {
        for debug in [false, true] {
            use prometeu_bytecode::{
                load_limits::LoadBudget,
                model::{ConstantPoolEntry, SyscallDecl},
                registry::{
                    LifecycleRole, NamedType, Registry, RegistryDeclarations, Signature, TypeDecl,
                    TypeId, TypeKind,
                },
                registry_codec::PbxModule,
            };
            let boot = assemble("HOSTCALL 0\nPOP_N 1\nFRAME_SYNC\nJMP 12").unwrap();
            let hook=assemble("PUSH_I64 560\nARRAY_NEW 9\nSET_GLOBAL 0\nGET_LOCAL 0\nPUSH_CONST 0\nPUSH_I32 1\nPUSH_I32 1\nPUSH_I32 1\nGET_GLOBAL 0\nPUSH_I32 0\nPUSH_I32 560\nHOSTCALL 1\nPOP_N 1\nGET_LOCAL 0\nPUSH_I32 0\nPUSH_I32 0\nGET_GLOBAL 0\nPUSH_I32 0\nPUSH_I32 560\nHOSTCALL 2\nPOP_N 2\nGET_LOCAL 0\nPUSH_I32 0\nHOSTCALL 3\nPOP_N 2\nPUSH_I32 0\nRET").unwrap();
            let mut code = boot.clone();
            code.extend(&hook);
            let mut types = prometeu_test_support::program::scalar_catalog();
            types.push(TypeDecl { name: None, kind: TypeKind::Array(TypeId(1)) });
            let registry = Registry::resolve(
                RegistryDeclarations {
                    types,
                    functions: vec![
                        FunctionDecl {
                            code_len: boot.len() as u32,
                            max_stack_slots: 16,
                            ..Default::default()
                        },
                        FunctionDecl {
                            lifecycle_role: LifecycleRole::MemcardBoot,
                            code_offset: boot.len() as u32,
                            code_len: hook.len() as u32,
                            max_stack_slots: 16,
                            signature: Signature {
                                parameters: vec![NamedType { type_id: TypeId(0), name: None }],
                                results: vec![TypeId(1)],
                            },
                            ..Default::default()
                        },
                    ],
                    implementations: vec![],
                },
                code.len(),
                &mut LoadBudget::new(Default::default()),
            )
            .unwrap();
            let syscalls = [
                ("bootstrap", 0, 1),
                ("presentation", 8, 1),
                ("slot_write", 6, 2),
                ("slot_commit", 2, 2),
            ]
            .map(|(name, arg_slots, ret_slots)| SyscallDecl {
                module: "mem".into(),
                name: name.into(),
                version: 1,
                arg_slots,
                ret_slots,
            });
            let constants = [ConstantPoolEntry::String("Guest save".into())];
            let program = PbxModule {
                registry: &registry,
                code: &code,
                constants: &constants,
                debug: None,
                exports: &[],
                syscalls: &syscalls,
            }
            .serialize(&mut LoadBudget::new(Default::default()))
            .unwrap();
            let mut cartridge = valid_cartridge(AppMode::Game);
            cartridge.program = program;
            cartridge.memcard_slots = Some(1);
            cartridge.capabilities = prometeu_hal::syscalls::caps::MEMCARD;
            let mut firmware = Firmware::new(None);
            let mut platform = TestPlatform::new();
            firmware.load_cartridge(cartridge);
            firmware.tick(&InputSignals::default(), &mut platform);
            assert!(matches!(firmware.state, FirmwareState::LoadCartridge(_)));
            firmware.tick(&InputSignals { x_signal: true, ..Default::default() }, &mut platform);
            wait_for_cartridge_preload(&mut firmware, &mut platform);
            if debug {
                firmware.os.vm().set_paused(true);
                for _ in 0..80 {
                    assert!(firmware.os.vm().debug_step_active_session(&mut platform).is_none());
                    if !firmware.os.memcard().session.is_boot_active() {
                        break;
                    }
                }
                assert!(!firmware.os.memcard().session.is_boot_active());
                firmware.os.vm().set_paused(false);
            }
            for _ in 0..4 {
                firmware.tick(&InputSignals::default(), &mut platform);
            }
            assert!(matches!(firmware.state, FirmwareState::GameRunning(_)));
            let session = &mut firmware.os.memcard().session;
            let context = session.context();
            assert_eq!(session.mode(), Some(prometeu_system::memcard::session::Mode::MemoryOnly));
            assert_eq!(session.presentation(context).unwrap().unwrap().title, "Guest save");
            assert_eq!(session.descriptor(context, 0).unwrap().1, 560);
            assert!(session.unsaved());
            firmware.request_home_from_host();
            firmware.tick(&InputSignals::default(), &mut platform);
            firmware.change_state(
                FirmwareState::ConfirmDiscard(
                    super::super::firmware_state::ConfirmDiscardStep::new(None),
                ),
                &InputSignals::default(),
                &mut platform,
            );
            firmware.tick(&InputSignals::default(), &mut platform);
            firmware.tick(&InputSignals { b_signal: true, ..Default::default() }, &mut platform);
            assert!(firmware.os.memcard().session.unsaved());
            firmware.change_state(
                FirmwareState::ConfirmDiscard(
                    super::super::firmware_state::ConfirmDiscardStep::new(None),
                ),
                &InputSignals::default(),
                &mut platform,
            );
            firmware.tick(&InputSignals::default(), &mut platform);
            firmware.tick(&InputSignals { a_signal: true, ..Default::default() }, &mut platform);
            assert_eq!(firmware.os.memcard().session.mode(), None);
        }
    }
}
