use crate::task::TaskId;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ForegroundOwner {
    Hub,
    Game(TaskId),
    Shell(TaskId),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ResidentGameState {
    Foreground,
    PauseRequested { remaining_ticks: u8 },
    ResumeRequested,
    PausedSuspended,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ResidentGame {
    pub task_id: TaskId,
    pub state: ResidentGameState,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ForegroundStackError {
    ResidentGameAlreadyExists { existing: TaskId, requested: TaskId },
    ForegroundShellAlreadyExists { existing: TaskId, requested: TaskId },
    TaskIsNotResidentGame(TaskId),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ForegroundStack {
    owner: ForegroundOwner,
    resident_game: Option<ResidentGame>,
}

impl Default for ForegroundStack {
    fn default() -> Self {
        Self { owner: ForegroundOwner::Hub, resident_game: None }
    }
}

impl ForegroundStack {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn owner(&self) -> ForegroundOwner {
        self.owner
    }

    pub fn resident_game(&self) -> Option<ResidentGame> {
        self.resident_game
    }

    pub fn resident_game_task(&self) -> Option<TaskId> {
        self.resident_game.map(|game| game.task_id)
    }

    pub fn set_game_foreground(&mut self, task_id: TaskId) -> Result<(), ForegroundStackError> {
        if let Some(game) = self.resident_game
            && game.task_id != task_id
        {
            return Err(ForegroundStackError::ResidentGameAlreadyExists {
                existing: game.task_id,
                requested: task_id,
            });
        }

        self.resident_game = Some(ResidentGame { task_id, state: ResidentGameState::Foreground });
        self.owner = ForegroundOwner::Game(task_id);
        Ok(())
    }

    pub fn request_home_from_game(
        &mut self,
        task_id: TaskId,
        pause_budget_ticks: u8,
    ) -> Result<(), ForegroundStackError> {
        match self.resident_game {
            Some(game) if game.task_id == task_id => {
                if !matches!(
                    game.state,
                    ResidentGameState::PauseRequested { .. } | ResidentGameState::PausedSuspended
                ) {
                    self.resident_game = Some(ResidentGame {
                        task_id,
                        state: ResidentGameState::PauseRequested {
                            remaining_ticks: pause_budget_ticks.max(1),
                        },
                    });
                }
                Ok(())
            }
            _ => Err(ForegroundStackError::TaskIsNotResidentGame(task_id)),
        }
    }

    pub fn advance_pause_budget(&mut self, task_id: TaskId) -> Result<bool, ForegroundStackError> {
        match self.resident_game {
            Some(game)
                if game.task_id == task_id
                    && matches!(
                        game.state,
                        ResidentGameState::PauseRequested { remaining_ticks: 1 }
                    ) =>
            {
                self.resident_game =
                    Some(ResidentGame { task_id, state: ResidentGameState::PausedSuspended });
                self.owner = ForegroundOwner::Hub;
                Ok(true)
            }
            Some(game)
                if game.task_id == task_id
                    && matches!(game.state, ResidentGameState::PauseRequested { .. }) =>
            {
                let ResidentGameState::PauseRequested { remaining_ticks } = game.state else {
                    unreachable!();
                };
                self.resident_game = Some(ResidentGame {
                    task_id,
                    state: ResidentGameState::PauseRequested {
                        remaining_ticks: remaining_ticks.saturating_sub(1).max(1),
                    },
                });
                Ok(false)
            }
            Some(game) if game.task_id == task_id => Ok(false),
            _ => Err(ForegroundStackError::TaskIsNotResidentGame(task_id)),
        }
    }

    pub fn request_resume_game(&mut self, task_id: TaskId) -> Result<(), ForegroundStackError> {
        match self.resident_game {
            Some(game) if game.task_id == task_id => {
                self.resident_game =
                    Some(ResidentGame { task_id, state: ResidentGameState::ResumeRequested });
                Ok(())
            }
            _ => Err(ForegroundStackError::TaskIsNotResidentGame(task_id)),
        }
    }

    pub fn complete_resume_game(&mut self, task_id: TaskId) -> Result<(), ForegroundStackError> {
        match self.resident_game {
            Some(game) if game.task_id == task_id => {
                self.resident_game =
                    Some(ResidentGame { task_id, state: ResidentGameState::Foreground });
                self.owner = ForegroundOwner::Game(task_id);
                Ok(())
            }
            _ => Err(ForegroundStackError::TaskIsNotResidentGame(task_id)),
        }
    }

    pub fn set_shell_foreground(&mut self, task_id: TaskId) -> Result<(), ForegroundStackError> {
        if let ForegroundOwner::Shell(existing) = self.owner
            && existing != task_id
        {
            return Err(ForegroundStackError::ForegroundShellAlreadyExists {
                existing,
                requested: task_id,
            });
        }

        if let Some(game) = self.resident_game {
            self.resident_game = Some(ResidentGame {
                task_id: game.task_id,
                state: ResidentGameState::PausedSuspended,
            });
        }
        self.owner = ForegroundOwner::Shell(task_id);
        Ok(())
    }

    pub fn return_to_hub(&mut self) {
        self.owner = ForegroundOwner::Hub;
    }

    pub fn clear_resident_game(&mut self, task_id: TaskId) {
        if self.resident_game_task() == Some(task_id) {
            self.resident_game = None;
        }

        if self.owner == ForegroundOwner::Game(task_id) {
            self.owner = ForegroundOwner::Hub;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn foreground_stack_starts_at_hub() {
        let stack = ForegroundStack::new();

        assert_eq!(stack.owner(), ForegroundOwner::Hub);
        assert_eq!(stack.resident_game(), None);
    }

    #[test]
    fn setting_game_foreground_registers_resident_game() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(7);

        stack.set_game_foreground(game).expect("game should become foreground");

        assert_eq!(stack.owner(), ForegroundOwner::Game(game));
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame { task_id: game, state: ResidentGameState::Foreground })
        );
    }

    #[test]
    fn second_resident_game_is_rejected() {
        let mut stack = ForegroundStack::new();

        stack.set_game_foreground(TaskId(1)).expect("first game should be accepted");

        assert_eq!(
            stack.set_game_foreground(TaskId(2)),
            Err(ForegroundStackError::ResidentGameAlreadyExists {
                existing: TaskId(1),
                requested: TaskId(2),
            })
        );
    }

    #[test]
    fn home_request_moves_resident_game_to_pause_requested() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(3);

        stack.set_game_foreground(game).expect("game should be foreground");
        stack.request_home_from_game(game, 2).expect("home request should pause game");

        assert_eq!(stack.owner(), ForegroundOwner::Game(game));
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame {
                task_id: game,
                state: ResidentGameState::PauseRequested { remaining_ticks: 2 },
            })
        );
    }

    #[test]
    fn pause_budget_expiry_suspends_game_and_returns_to_hub() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(3);

        stack.set_game_foreground(game).expect("game should be foreground");
        stack.request_home_from_game(game, 1).expect("home request should pause game");

        assert!(stack.advance_pause_budget(game).expect("budget should advance"));
        assert_eq!(stack.owner(), ForegroundOwner::Hub);
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame { task_id: game, state: ResidentGameState::PausedSuspended })
        );
    }

    #[test]
    fn pause_budget_decrements_before_expiry() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(3);

        stack.set_game_foreground(game).expect("game should be foreground");
        stack.request_home_from_game(game, 2).expect("home request should pause game");

        assert!(!stack.advance_pause_budget(game).expect("budget should advance"));
        assert_eq!(stack.owner(), ForegroundOwner::Game(game));
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame {
                task_id: game,
                state: ResidentGameState::PauseRequested { remaining_ticks: 1 },
            })
        );

        assert!(stack.advance_pause_budget(game).expect("budget should expire"));
        assert_eq!(stack.owner(), ForegroundOwner::Hub);
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame { task_id: game, state: ResidentGameState::PausedSuspended })
        );
    }

    #[test]
    fn resume_request_precedes_game_foreground_restore() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(3);

        stack.set_game_foreground(game).expect("game should be foreground");
        stack.request_home_from_game(game, 1).expect("home request should pause game");
        stack.advance_pause_budget(game).expect("budget should expire");

        stack.request_resume_game(game).expect("resume should be requested");
        assert_eq!(stack.owner(), ForegroundOwner::Hub);
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame { task_id: game, state: ResidentGameState::ResumeRequested })
        );

        stack.complete_resume_game(game).expect("resume should complete");
        assert_eq!(stack.owner(), ForegroundOwner::Game(game));
        assert_eq!(
            stack.resident_game(),
            Some(ResidentGame { task_id: game, state: ResidentGameState::Foreground })
        );
    }

    #[test]
    fn shell_foreground_keeps_resident_game() {
        let mut stack = ForegroundStack::new();
        let game = TaskId(3);
        let shell = TaskId(4);

        stack.set_game_foreground(game).expect("game should be foreground");
        stack.request_home_from_game(game, 1).expect("home request should suspend game");
        stack.advance_pause_budget(game).expect("budget should expire");
        stack.set_shell_foreground(shell).expect("shell should become foreground");

        assert_eq!(stack.owner(), ForegroundOwner::Shell(shell));
        assert_eq!(stack.resident_game_task(), Some(game));
    }
}
