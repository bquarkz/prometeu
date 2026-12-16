pub use crate::firmware::firmware_step_confirm_discard::ConfirmDiscardStep;
pub use crate::firmware::firmware_step_crash_screen::AppCrashesStep;
pub use crate::firmware::firmware_step_game_running::GameRunningStep;
pub use crate::firmware::firmware_step_hub_home::HubHomeStep;
pub use crate::firmware::firmware_step_launch_hub::LaunchHubStep;
pub use crate::firmware::firmware_step_load_cartridge::LoadCartridgeStep;
pub use crate::firmware::firmware_step_reset::ResetStep;
pub use crate::firmware::firmware_step_shell_running::ShellRunningStep;
pub use crate::firmware::firmware_step_splash_screen::SplashScreenStep;

#[derive(Debug, Clone)]
pub enum FirmwareState {
    Reset(ResetStep),
    SplashScreen(SplashScreenStep),
    LaunchHub(LaunchHubStep),
    HubHome(HubHomeStep),
    ConfirmDiscard(ConfirmDiscardStep),
    LoadCartridge(LoadCartridgeStep),
    ResumeResidentGame,
    MemoryIoFault,
    MemoryCardRemoved(super::firmware_step_confirm_discard::MemoryCardRemovedStep),
    GameRunning(GameRunningStep),
    ShellRunning(ShellRunningStep),
    AppCrashes(AppCrashesStep),
}
