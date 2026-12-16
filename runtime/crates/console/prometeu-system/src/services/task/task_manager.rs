use super::{Task, TaskId, TaskKind, TaskState};
use crate::services::process::ProcessId;
use prometeu_hal::title_identity::AppId;
use std::collections::HashMap;

#[derive(Debug, Default)]
pub struct TaskManager {
    next_id: u32,
    tasks: HashMap<TaskId, Task>,
    foreground_task: Option<TaskId>,
}

impl TaskManager {
    pub fn new() -> Self {
        Self { next_id: 1, tasks: HashMap::new(), foreground_task: None }
    }

    pub fn create_game_task(
        &mut self,
        process_id: ProcessId,
        app_id: AppId,
        title: impl Into<String>,
    ) -> TaskId {
        self.create(process_id, app_id, title, TaskKind::Game)
    }

    pub fn create_shell_task(
        &mut self,
        process_id: ProcessId,
        app_id: AppId,
        title: impl Into<String>,
    ) -> TaskId {
        self.create(process_id, app_id, title, TaskKind::Shell)
    }

    fn create(
        &mut self,
        process_id: ProcessId,
        app_id: AppId,
        title: impl Into<String>,
        kind: TaskKind,
    ) -> TaskId {
        let id = TaskId(self.next_id);
        self.next_id += 1;

        let task = Task::new(id, process_id, app_id, title, kind);
        self.tasks.insert(id, task);

        id
    }

    pub fn get(&self, id: TaskId) -> Option<&Task> {
        self.tasks.get(&id)
    }

    pub fn get_mut(&mut self, id: TaskId) -> Option<&mut Task> {
        self.tasks.get_mut(&id)
    }

    pub fn contains(&self, id: TaskId) -> bool {
        self.tasks.contains_key(&id)
    }

    pub fn all(&self) -> impl Iterator<Item = &Task> {
        self.tasks.values()
    }

    pub fn foreground_task(&self) -> Option<TaskId> {
        self.foreground_task
    }

    pub fn foreground(&self) -> Option<&Task> {
        self.foreground_task.and_then(|id| self.get(id))
    }

    pub fn set_foreground(&mut self, id: TaskId) -> bool {
        if !self.tasks.contains_key(&id) {
            return false;
        }

        if let Some(current_id) = self.foreground_task
            && current_id != id
            && let Some(current) = self.tasks.get_mut(&current_id)
            && current.state == TaskState::Foreground
        {
            current.mark_background();
        }

        let Some(task) = self.tasks.get_mut(&id) else {
            return false;
        };

        task.mark_foreground();
        self.foreground_task = Some(id);

        true
    }

    pub fn clear_foreground(&mut self) {
        if let Some(id) = self.foreground_task.take()
            && let Some(task) = self.tasks.get_mut(&id)
            && task.state == TaskState::Foreground
        {
            task.mark_background();
        }
    }

    pub fn mark_background(&mut self, id: TaskId) -> bool {
        let Some(task) = self.tasks.get_mut(&id) else {
            return false;
        };

        task.mark_background();

        if self.foreground_task == Some(id) {
            self.foreground_task = None;
        }

        true
    }

    pub fn mark_suspended(&mut self, id: TaskId) -> bool {
        let Some(task) = self.tasks.get_mut(&id) else {
            return false;
        };

        task.mark_suspended();

        if self.foreground_task == Some(id) {
            self.foreground_task = None;
        }

        true
    }

    pub fn close_task(&mut self, id: TaskId) -> bool {
        let Some(task) = self.tasks.get_mut(&id) else {
            return false;
        };

        task.mark_closed();

        if self.foreground_task == Some(id) {
            self.foreground_task = None;
        }

        true
    }

    pub fn mark_crashed(&mut self, id: TaskId) -> bool {
        let Some(task) = self.tasks.get_mut(&id) else {
            return false;
        };

        task.mark_crashed();

        if self.foreground_task == Some(id) {
            self.foreground_task = None;
        }

        true
    }

    pub fn remove_closed(&mut self) {
        self.tasks.retain(|id, task| {
            let should_keep = task.state != TaskState::Closed;
            if !should_keep && self.foreground_task == Some(*id) {
                self.foreground_task = None;
            }
            should_keep
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::services::process::ProcessId;

    #[test]
    fn create_game_task_registers_task() {
        let mut manager = TaskManager::new();
        let process_id = ProcessId(7);

        let task_id = manager.create_game_task(
            process_id,
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Sector Crawl",
        );

        let task = manager.get(task_id).expect("task should exist");

        assert_eq!(task.id, task_id);
        assert_eq!(task.process_id, process_id);
        assert_eq!(
            task.app_id,
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        assert_eq!(task.title, "Sector Crawl");
        assert_eq!(task.kind, TaskKind::Game);
        assert_eq!(task.state, TaskState::Background);
    }

    #[test]
    fn set_foreground_marks_task_as_foreground() {
        let mut manager = TaskManager::new();
        let task_id = manager.create_game_task(
            ProcessId(1),
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Sector Crawl",
        );

        assert!(manager.set_foreground(task_id));

        let task = manager.get(task_id).expect("task should exist");

        assert_eq!(manager.foreground_task(), Some(task_id));
        assert_eq!(task.state, TaskState::Foreground);
    }

    #[test]
    fn set_foreground_moves_previous_task_to_background() {
        let mut manager = TaskManager::new();

        let first = manager.create_game_task(
            ProcessId(1),
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "First",
        );
        let second = manager.create_game_task(
            ProcessId(2),
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Second",
        );

        assert!(manager.set_foreground(first));
        assert!(manager.set_foreground(second));

        assert_eq!(manager.foreground_task(), Some(second));
        assert_eq!(
            manager.get(first).expect("first task should exist").state,
            TaskState::Background
        );
        assert_eq!(
            manager.get(second).expect("second task should exist").state,
            TaskState::Foreground
        );
    }

    #[test]
    fn set_foreground_unknown_task_returns_false() {
        let mut manager = TaskManager::new();

        assert!(!manager.set_foreground(TaskId(999)));
        assert_eq!(manager.foreground_task(), None);
    }

    #[test]
    fn close_foreground_task_clears_foreground() {
        let mut manager = TaskManager::new();

        let task_id = manager.create_game_task(
            ProcessId(1),
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Sector Crawl",
        );

        assert!(manager.set_foreground(task_id));
        assert!(manager.close_task(task_id));

        let task = manager.get(task_id).expect("task should exist");

        assert_eq!(task.state, TaskState::Closed);
        assert_eq!(manager.foreground_task(), None);
    }

    #[test]
    fn suspend_foreground_task_clears_foreground() {
        let mut manager = TaskManager::new();

        let task_id = manager.create_game_task(
            ProcessId(1),
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Sector Crawl",
        );

        assert!(manager.set_foreground(task_id));
        assert!(manager.mark_suspended(task_id));

        let task = manager.get(task_id).expect("task should exist");

        assert_eq!(task.state, TaskState::Suspended);
        assert_eq!(manager.foreground_task(), None);
    }

    #[test]
    fn crashed_foreground_task_clears_foreground() {
        let mut manager = TaskManager::new();

        let task_id = manager.create_game_task(
            ProcessId(1),
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "Sector Crawl",
        );

        assert!(manager.set_foreground(task_id));
        assert!(manager.mark_crashed(task_id));

        let task = manager.get(task_id).expect("task should exist");

        assert_eq!(task.state, TaskState::Crashed);
        assert_eq!(manager.foreground_task(), None);
    }
}
