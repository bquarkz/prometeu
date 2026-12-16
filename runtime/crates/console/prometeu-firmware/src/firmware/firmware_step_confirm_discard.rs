use super::{
    firmware_state::{FirmwareState, HubHomeStep, LoadCartridgeStep},
    prometeu_context::PrometeuContext,
    resident_game_termination,
};
use prometeu_hal::{
    FrameId, GfxUiCommand, RenderSubmission, ShellUiFramePacket, cartridge::Cartridge, color::Color,
};

/// Player-owned exit decision. It never starts a save implicitly.
#[derive(Debug, Clone)]
pub struct ConfirmDiscardStep {
    next: Option<Cartridge>,
    released: bool,
}
impl ConfirmDiscardStep {
    pub fn new(next: Option<Cartridge>) -> Self {
        Self { next, released: false }
    }
    pub fn on_enter(&mut self, _ctx: &mut PrometeuContext) {}
    pub fn on_exit(&mut self, _ctx: &mut PrometeuContext) {}
    pub fn on_update(&mut self, ctx: &mut PrometeuContext) -> Option<FirmwareState> {
        let lines = [
            "Unsaved progress",
            "Leaving this game will discard RAM saves.",
            "A: Discard and leave",
            "B: Return to Home without leaving the game",
        ];
        let mut commands = vec![GfxUiCommand::Clear { color: Color::BLACK }];
        commands.extend(lines.into_iter().enumerate().map(|(i, text)| GfxUiCommand::DrawText {
            x: 8,
            y: 8 + i as i32 * 20,
            text: text.into(),
            color: Color::WHITE,
        }));
        let _ = ctx.platform.render_submission_sink().submit_render_submission(
            RenderSubmission::shell_ui(FrameId::ZERO, ShellUiFramePacket::new(commands)),
        );
        if !ctx.signals.a_signal && !ctx.signals.b_signal {
            self.released = true;
        }
        if self.released && ctx.signals.b_signal {
            return Some(FirmwareState::HubHome(HubHomeStep));
        }
        if self.released && ctx.signals.a_signal {
            if resident_game_termination::terminate_resident_game(ctx.os, ctx.platform, true)
                .is_err()
            {
                return None;
            }
            return Some(match self.next.take() {
                Some(card) => {
                    FirmwareState::LoadCartridge(LoadCartridgeStep::new_game_switch(card))
                }
                None => FirmwareState::HubHome(HubHomeStep),
            });
        }
        None
    }
}

#[derive(Debug, Clone, Default)]
pub struct MemoryCardRemovedStep {
    released: bool,
}
impl MemoryCardRemovedStep {
    pub fn on_enter(&mut self, _ctx: &mut PrometeuContext) {}
    pub fn on_exit(&mut self, _ctx: &mut PrometeuContext) {}
    pub fn on_update(&mut self, ctx: &mut PrometeuContext) -> Option<FirmwareState> {
        if !ctx.os.memcard().session.removal_pending() {
            return Some(FirmwareState::HubHome(HubHomeStep));
        }
        let lines = [
            "Memory card is unavailable.",
            "Progress remains in memory.",
            "Reinsert a card through the host, or choose:",
            "A: Continue without saving to disk",
            "B: Leave the game",
        ];
        let mut commands = vec![GfxUiCommand::Clear { color: Color::BLACK }];
        commands.extend(lines.into_iter().enumerate().map(|(i, text)| GfxUiCommand::DrawText {
            x: 8,
            y: 8 + i as i32 * 20,
            text: text.into(),
            color: Color::WHITE,
        }));
        let _ = ctx.platform.render_submission_sink().submit_render_submission(
            RenderSubmission::shell_ui(FrameId::ZERO, ShellUiFramePacket::new(commands)),
        );
        if !ctx.signals.a_signal && !ctx.signals.b_signal {
            self.released = true;
        }
        if self.released && ctx.signals.a_signal && ctx.os.detach_memcard().is_ok() {
            return Some(FirmwareState::ResumeResidentGame);
        }
        if self.released && ctx.signals.b_signal {
            return Some(FirmwareState::ConfirmDiscard(ConfirmDiscardStep::new(None)));
        }
        None
    }
}
