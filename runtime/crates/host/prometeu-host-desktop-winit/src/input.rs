use prometeu_hal::InputSignals;
use winit::event::{ElementState, MouseButton, WindowEvent};
use winit::keyboard::{KeyCode, PhysicalKey};
use winit::window::Window;

pub struct HostInputHandler {
    pub signals: InputSignals,
    system_controls: HostSystemControls,
    display_size: (usize, usize),
    cursor: Option<(f64, f64)>,
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct HostSystemControls {
    home_requested: bool,
}

impl HostSystemControls {
    pub fn request_home(&mut self) {
        self.home_requested = true;
    }

    pub fn take_home_requested(&mut self) -> bool {
        let requested = self.home_requested;
        self.home_requested = false;
        requested
    }
}

impl Default for HostInputHandler {
    fn default() -> Self {
        Self::new((prometeu_hal::graphics_contract::WIDTH, prometeu_hal::graphics_contract::HEIGHT))
    }
}

impl HostInputHandler {
    pub fn new(display_size: (usize, usize)) -> Self {
        Self {
            signals: InputSignals::default(),
            system_controls: HostSystemControls::default(),
            display_size,
            cursor: None,
        }
    }

    pub fn take_home_requested(&mut self) -> bool {
        self.system_controls.take_home_requested()
    }

    pub fn clear_guest_signals(&mut self) {
        self.signals = InputSignals::default();
    }

    pub fn handle_key_code(&mut self, code: KeyCode, state: ElementState) {
        let is_down = state == ElementState::Pressed;

        match code {
            KeyCode::Escape | KeyCode::Home if is_down => self.system_controls.request_home(),

            KeyCode::ArrowUp => self.signals.up_signal = is_down,
            KeyCode::ArrowDown => self.signals.down_signal = is_down,
            KeyCode::ArrowLeft => self.signals.left_signal = is_down,
            KeyCode::ArrowRight => self.signals.right_signal = is_down,

            KeyCode::KeyA => self.signals.a_signal = is_down,
            KeyCode::KeyD => self.signals.b_signal = is_down,
            KeyCode::KeyW => self.signals.x_signal = is_down,
            KeyCode::KeyS => self.signals.y_signal = is_down,
            KeyCode::KeyQ => self.signals.l_signal = is_down,
            KeyCode::KeyE => self.signals.r_signal = is_down,

            KeyCode::KeyZ => self.signals.start_signal = is_down,
            KeyCode::ShiftLeft | KeyCode::ShiftRight => self.signals.select_signal = is_down,

            _ => {}
        }
    }

    pub fn handle_event(&mut self, event: &WindowEvent, window: &Window) {
        match event {
            WindowEvent::KeyboardInput { event, .. } => {
                if let PhysicalKey::Code(code) = event.physical_key {
                    self.handle_key_code(code, event.state);
                }
            }

            WindowEvent::CursorMoved { position, .. } => {
                self.cursor = Some((position.x, position.y));
                let size = window.inner_size();
                self.update_pointer((size.width, size.height));
            }
            WindowEvent::CursorLeft { .. } | WindowEvent::Focused(false) => {
                self.signals.f_signal = false;
                self.cursor = None;
            }
            WindowEvent::Resized(size) => self.update_pointer((size.width, size.height)),
            WindowEvent::MouseInput { state, button, .. } if *button == MouseButton::Left => {
                let size = window.inner_size();
                let inside = self.pointer_position((size.width, size.height)).is_some();
                self.signals.f_signal = *state == ElementState::Pressed && inside;
            }

            _ => {}
        }
    }
    fn pointer_position(&self, surface: (u32, u32)) -> Option<(i32, i32)> {
        let (x, y) = self.cursor?;
        crate::viewport::Viewport::new(surface, self.display_size)?.inverse(x, y)
    }
    fn update_pointer(&mut self, surface: (u32, u32)) {
        if let Some((x, y)) = self.pointer_position(surface) {
            self.signals.x_pos = x;
            self.signals.y_pos = y;
        } else {
            self.signals.f_signal = false;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn drag_cancels_outside_and_cannot_recapture_on_reentry() {
        let mut input = HostInputHandler {
            cursor: Some((200.0, 200.0)),
            signals: InputSignals { f_signal: true, ..Default::default() },
            ..Default::default()
        };
        input.update_pointer((1000, 700));
        assert_eq!((input.signals.x_pos, input.signals.y_pos), (20, 30));
        input.cursor = Some((10.0, 200.0)); // left letterbox
        input.update_pointer((1000, 700));
        assert!(!input.signals.f_signal);
        input.cursor = Some((200.0, 200.0));
        input.update_pointer((1000, 700));
        assert!(!input.signals.f_signal);
    }

    fn assert_no_pad_signal(signals: InputSignals) {
        assert!(!signals.up_signal);
        assert!(!signals.down_signal);
        assert!(!signals.left_signal);
        assert!(!signals.right_signal);
        assert!(!signals.a_signal);
        assert!(!signals.b_signal);
        assert!(!signals.x_signal);
        assert!(!signals.y_signal);
        assert!(!signals.l_signal);
        assert!(!signals.r_signal);
        assert!(!signals.start_signal);
        assert!(!signals.select_signal);
        assert!(!signals.f_signal);
    }

    #[test]
    fn escape_requests_home_without_mutating_guest_pad() {
        let mut input = HostInputHandler::default();

        input.handle_key_code(KeyCode::Escape, ElementState::Pressed);

        assert!(input.take_home_requested());
        assert!(!input.take_home_requested());
        assert_no_pad_signal(input.signals);
    }

    #[test]
    fn physical_home_requests_home_without_mutating_guest_pad() {
        let mut input = HostInputHandler::default();

        input.handle_key_code(KeyCode::Home, ElementState::Pressed);

        assert!(input.take_home_requested());
        assert_no_pad_signal(input.signals);
    }

    #[test]
    fn home_release_does_not_emit_a_new_home_request() {
        let mut input = HostInputHandler::default();

        input.handle_key_code(KeyCode::Home, ElementState::Released);

        assert!(!input.take_home_requested());
        assert_no_pad_signal(input.signals);
    }

    #[test]
    fn existing_keyboard_pad_mapping_is_preserved() {
        let mut input = HostInputHandler::default();

        input.handle_key_code(KeyCode::KeyZ, ElementState::Pressed);
        input.handle_key_code(KeyCode::ShiftLeft, ElementState::Pressed);
        input.handle_key_code(KeyCode::ArrowUp, ElementState::Pressed);

        assert!(input.signals.start_signal);
        assert!(input.signals.select_signal);
        assert!(input.signals.up_signal);
        assert!(!input.take_home_requested());
    }

    #[test]
    fn clearing_guest_signals_preserves_system_home_control() {
        let mut input = HostInputHandler::default();

        input.handle_key_code(KeyCode::ArrowUp, ElementState::Pressed);
        input.handle_key_code(KeyCode::Escape, ElementState::Pressed);
        input.clear_guest_signals();

        assert_no_pad_signal(input.signals);
        assert!(input.take_home_requested());
    }
}
