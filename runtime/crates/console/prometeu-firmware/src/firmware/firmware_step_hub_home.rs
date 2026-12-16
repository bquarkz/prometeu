use crate::firmware::firmware_state::{
    AppCrashesStep, FirmwareState, LoadCartridgeStep, ShellRunningStep,
};
use crate::firmware::prometeu_context::PrometeuContext;
use crate::firmware::resident_game_termination;
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::cartridge_loader::CartridgeLoader;
use prometeu_hal::log::{LogBody, LogLevel, LogSource, LogValue};
use prometeu_hal::primitives::Rect;
use prometeu_system::SystemProfileAction;
use prometeu_system::windows::WindowOwner;

#[derive(Debug, Clone)]
pub struct HubHomeStep;

impl HubHomeStep {
    pub fn on_enter(&mut self, ctx: &mut PrometeuContext) {
        ctx.os.emit_log(
            LogLevel::Info,
            LogSource::Hub,
            LogBody::native("hub.home.enter", "hub", "Entering HubHome", [], 0),
        );
        ctx.os.windows().remove_all_windows();
        ctx.hub.init();
    }

    pub fn on_update(&mut self, ctx: &mut PrometeuContext) -> Option<FirmwareState> {
        let outcome = ctx.hub.update_shell_profile(ctx.os, ctx.platform);
        if let Some(report) = outcome.crash {
            return Some(FirmwareState::AppCrashes(AppCrashesStep { report }));
        }

        match outcome.action {
            Some(SystemProfileAction::LaunchNativeShell(app)) => {
                let task_id =
                    match ctx.os.sessions().try_create_native_shell_task(app.app_id(), app.title())
                    {
                        Ok(task_id) => task_id,
                        Err(error) => {
                            ctx.os.emit_log(
                                LogLevel::Warn,
                                LogSource::Hub,
                                LogBody::native(
                                    "hub.shell.launch_failed",
                                    "hub",
                                    "Failed to launch native shell {title}: {error}",
                                    [
                                        ("title", LogValue::String(app.title().into())),
                                        ("error", LogValue::String(format!("{error:?}"))),
                                    ],
                                    0,
                                ),
                            );
                            return None;
                        }
                    };
                let id = ctx.os.windows().add_window(
                    app.title().to_string(),
                    WindowOwner::Task(task_id),
                    Rect {
                        x: 40,
                        y: 20,
                        w: prometeu_hal::graphics_contract::WIDTH as i32 - 80,
                        h: prometeu_hal::graphics_contract::HEIGHT as i32 - 50,
                    },
                    app.color(),
                );
                ctx.os.windows().set_focus(id);
                return Some(FirmwareState::ShellRunning(ShellRunningStep::new(task_id)));
            }
            Some(SystemProfileAction::LaunchGame { target }) => {
                match CartridgeLoader::load(&target.path) {
                    Ok(cartridge) => {
                        if cartridge.app_id != target.app_id
                            || cartridge.identity_sha256 != target.identity_sha256
                            || cartridge.app_version != target.app_version
                        {
                            ctx.os.emit_log(
                                LogLevel::Warn,
                                LogSource::Hub,
                                LogBody::native(
                                    "hub.game.changed",
                                    "hub",
                                    "Game at {path} changed since discovery",
                                    [("path", LogValue::String(target.path.display().to_string()))],
                                    0,
                                ),
                            );
                            return None;
                        }
                        if ctx.os.lifecycle().resident_game_task().is_none()
                            && ctx.os.memcard().session.mode().is_some()
                        {
                            if ctx.os.memcard().session.unsaved() {
                                return Some(FirmwareState::ConfirmDiscard(
                                    super::firmware_state::ConfirmDiscardStep::new(Some(cartridge)),
                                ));
                            }
                            ctx.os.memcard().session.end_session();
                        }
                        if cartridge.app_mode == AppMode::Game
                            && let Some(resident_task_id) = ctx.os.lifecycle().resident_game_task()
                        {
                            let resident_app_id = ctx
                                .os
                                .sessions()
                                .vm_session_for_task(resident_task_id)
                                .map(|session| session.app_id)
                                .unwrap_or(prometeu_hal::title_identity::AppId::SYSTEM);

                            if resident_app_id == cartridge.app_id {
                                return Some(FirmwareState::ResumeResidentGame);
                            }

                            if ctx.os.memcard().session.unsaved() {
                                return Some(FirmwareState::ConfirmDiscard(
                                    super::firmware_state::ConfirmDiscardStep::new(Some(cartridge)),
                                ));
                            }
                            if let Err(error) = resident_game_termination::terminate_resident_game(
                                ctx.os,
                                ctx.platform,
                                false,
                            ) {
                                ctx.os.emit_log(LogLevel::Error, LogSource::Hub, LogBody::native("hub.game.terminate_failed", "hub", "Failed to terminate resident game app_id {targetAppId} before launching {title}: {error}", [("title", LogValue::String(cartridge.title.clone())), ("targetAppId", LogValue::String(resident_app_id.to_string())), ("error", LogValue::String(format!("{error:?}")))], 0));
                                return None;
                            }
                        }

                        return Some(FirmwareState::LoadCartridge(
                            LoadCartridgeStep::new_game_switch(cartridge),
                        ));
                    }
                    Err(error) => {
                        ctx.os.emit_log(
                            LogLevel::Error,
                            LogSource::Hub,
                            LogBody::native(
                                "hub.game.launch_failed",
                                "hub",
                                "Failed to launch Home game {path}: {error}",
                                [
                                    ("path", LogValue::String(target.path.display().to_string())),
                                    ("error", LogValue::String(format!("{error:?}"))),
                                ],
                                0,
                            ),
                        );
                    }
                }
            }
            Some(SystemProfileAction::KillResidentGame) => {
                if ctx.os.memcard().session.unsaved() {
                    return Some(FirmwareState::ConfirmDiscard(
                        super::firmware_state::ConfirmDiscardStep::new(None),
                    ));
                }

                if let Err(error) =
                    resident_game_termination::terminate_resident_game(ctx.os, ctx.platform, true)
                {
                    ctx.os.emit_log(
                        LogLevel::Error,
                        LogSource::Hub,
                        LogBody::native(
                            "hub.game.kill_failed",
                            "hub",
                            "Failed to kill resident game from Hub: {error}",
                            [("error", LogValue::String(format!("{error:?}")))],
                            0,
                        ),
                    );
                }
            }
            Some(SystemProfileAction::CloseShell) | None => {}
        }

        None
    }

    pub fn on_exit(&mut self, _ctx: &mut PrometeuContext) {}
}
