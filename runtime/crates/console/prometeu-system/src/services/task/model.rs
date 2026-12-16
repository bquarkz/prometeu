use crate::process::ProcessId;
use crate::task::{TaskKind, TaskState};
use prometeu_hal::title_identity::AppId;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct TaskId(pub u32);

#[derive(Debug, Clone)]
pub struct Task {
    pub id: TaskId,
    pub process_id: ProcessId,
    pub app_id: AppId,
    pub title: String,
    pub kind: TaskKind,
    pub state: TaskState,
}

impl Task {
    pub fn new(
        id: TaskId,
        process_id: ProcessId,
        app_id: AppId,
        title: impl Into<String>,
        kind: TaskKind,
    ) -> Self {
        Self { id, process_id, app_id, title: title.into(), kind, state: TaskState::Background }
    }

    pub fn mark_foreground(&mut self) {
        self.state = TaskState::Foreground;
    }

    pub fn mark_background(&mut self) {
        self.state = TaskState::Background;
    }

    pub fn mark_suspended(&mut self) {
        self.state = TaskState::Suspended;
    }

    pub fn mark_closed(&mut self) {
        self.state = TaskState::Closed;
    }

    pub fn mark_crashed(&mut self) {
        self.state = TaskState::Crashed;
    }

    pub fn is_active(&self) -> bool {
        matches!(self.state, TaskState::Foreground | TaskState::Background | TaskState::Suspended)
    }
}
