use crate::os::SystemOS;
use crate::task::TaskId;
use crate::windows::{Window, WindowId, WindowOwner};
use prometeu_hal::color::Color;
use prometeu_hal::primitives::Rect;

pub struct WindowFacade<'a> {
    pub(in crate::os) os: &'a mut SystemOS,
}

impl<'a> WindowFacade<'a> {
    pub fn add_window(
        &mut self,
        title: String,
        owner: WindowOwner,
        viewport: Rect,
        color: Color,
    ) -> WindowId {
        self.os.window_manager.add_window(title, owner, viewport, color)
    }

    pub fn set_focus(&mut self, id: WindowId) {
        self.os.window_manager.set_focus(id);
    }

    pub fn focused_window(&self) -> Option<WindowId> {
        self.os.window_manager.focused
    }

    pub fn focused_window_belongs_to_task(&self, task_id: TaskId) -> bool {
        self.os.window_manager.focused_window_belongs_to_task(task_id)
    }

    pub fn close_window(&mut self, id: WindowId) {
        self.os.window_manager.remove_window(id);
    }

    pub fn remove_all_windows(&mut self) {
        self.os.window_manager.remove_all_windows();
    }

    pub fn windows(&self) -> &[Window] {
        &self.os.window_manager.windows
    }

    pub fn window_count(&self) -> usize {
        self.os.window_manager.windows.len()
    }
}
