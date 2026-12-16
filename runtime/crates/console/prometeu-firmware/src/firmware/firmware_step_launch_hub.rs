use crate::firmware::boot_target::BootTarget;
use crate::firmware::firmware_state::{FirmwareState, HubHomeStep, LoadCartridgeStep};
use crate::firmware::prometeu_context::PrometeuContext;
use prometeu_hal::cartridge_loader::CartridgeLoader;
use prometeu_hal::log::{LogBody, LogLevel, LogSource, LogValue};

#[derive(Debug, Clone)]
pub struct LaunchHubStep;

impl LaunchHubStep {
    pub fn on_enter(&mut self, ctx: &mut PrometeuContext) {
        ctx.os.emit_log(
            LogLevel::Info,
            LogSource::Pos,
            LogBody::native("pos.hub.launch", "pos", "Launching Hub", [], 0),
        );
        ctx.hub.init();
    }

    pub fn on_update(&mut self, ctx: &mut PrometeuContext) -> Option<FirmwareState> {
        if let BootTarget::Cartridge { path, .. } = ctx.boot_target {
            match CartridgeLoader::load(path) {
                Ok(cartridge) => {
                    // In the case of debug, we could pause here, but the requirement says
                    // for the Runtime to open the socket and wait.
                    return Some(FirmwareState::LoadCartridge(LoadCartridgeStep::new(cartridge)));
                }
                Err(e) => {
                    ctx.os.emit_log(
                        LogLevel::Error,
                        LogSource::Pos,
                        LogBody::native(
                            "pos.cartridge.autoload_failed",
                            "pos",
                            "Failed to auto-load cartridge: {error}",
                            [("error", LogValue::String(format!("{e:?}")))],
                            0,
                        ),
                    );
                }
            }
        }
        Some(FirmwareState::HubHome(HubHomeStep))
    }

    pub fn on_exit(&mut self, _ctx: &mut PrometeuContext) {}
}
