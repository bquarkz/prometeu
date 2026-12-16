use prometeu_hal::app_mode::AppMode;
use prometeu_hal::title_identity::AppId;
use prometeu_hal::{
    FrameId, Game2DFramePacket, OwnedRgba8888Frame, RenderOwnership, RenderSubmission,
    RenderWorkerError, ShellUiFramePacket,
};
use std::sync::{Arc, Condvar, Mutex};

#[derive(Debug, Default)]
struct RenderGateState {
    entered: u64,
    released: u64,
}

#[derive(Clone, Debug, Default)]
pub(crate) struct RenderGate {
    state: Arc<(Mutex<RenderGateState>, Condvar)>,
}

impl RenderGate {
    pub(crate) fn block_until_released(&self) {
        let (lock, condvar) = &*self.state;
        let mut state = lock.lock().unwrap();
        state.entered = state.entered.wrapping_add(1);
        let entry = state.entered;
        condvar.notify_all();
        while state.released < entry {
            state = condvar.wait(state).unwrap();
        }
    }

    pub(crate) fn wait_for_entries(&self, count: u64) {
        let (lock, condvar) = &*self.state;
        let mut state = lock.lock().unwrap();
        while state.entered < count {
            state = condvar.wait(state).unwrap();
        }
    }

    pub(crate) fn release_one(&self) {
        let (lock, condvar) = &*self.state;
        let mut state = lock.lock().unwrap();
        state.released = state.released.wrapping_add(1);
        condvar.notify_all();
    }
}

#[derive(Debug, Default)]
pub(crate) struct FakeRenderBackend {
    gate: Option<RenderGate>,
    next_error: Mutex<Option<RenderWorkerError>>,
    published_frames: Mutex<Vec<OwnedRgba8888Frame>>,
}

impl FakeRenderBackend {
    pub(crate) fn with_gate(gate: RenderGate) -> Self {
        Self { gate: Some(gate), ..Default::default() }
    }

    pub(crate) fn fail_next(&self, error: RenderWorkerError) {
        *self.next_error.lock().unwrap() = Some(error);
    }

    pub(crate) fn render(
        &self,
        submission: &RenderSubmission,
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        if let Some(gate) = &self.gate {
            gate.block_until_released();
        }

        if let Some(error) = self.next_error.lock().unwrap().take() {
            return Err(error);
        }

        OwnedRgba8888Frame::packed(
            submission.frame_id,
            submission.ownership,
            1,
            1,
            vec![0xff00_0000 | submission.frame_id.get() as u32],
        )
        .map_err(|_| RenderWorkerError::InternalFailure)
    }

    pub(crate) fn publish(&self, frame: OwnedRgba8888Frame) {
        self.published_frames.lock().unwrap().push(frame);
    }

    pub(crate) fn published_frames(&self) -> Vec<OwnedRgba8888Frame> {
        self.published_frames.lock().unwrap().clone()
    }
}

pub(crate) fn game_submission(frame_id: u64, epoch: u64, app_id: AppId) -> RenderSubmission {
    RenderSubmission::game2d(FrameId::new(frame_id), Game2DFramePacket::default())
        .with_ownership(RenderOwnership::new(epoch, AppMode::Game, app_id))
}

pub(crate) fn shell_submission(frame_id: u64, epoch: u64, app_id: AppId) -> RenderSubmission {
    RenderSubmission::shell_ui(FrameId::new(frame_id), ShellUiFramePacket::new(Vec::new()))
        .with_ownership(RenderOwnership::new(epoch, AppMode::Shell, app_id))
}

pub(crate) fn owned_frame(frame_id: FrameId, pixel: u32) -> OwnedRgba8888Frame {
    OwnedRgba8888Frame::packed(
        frame_id,
        RenderOwnership::new(0, AppMode::Game, prometeu_hal::title_identity::AppId::SYSTEM),
        1,
        1,
        vec![pixel],
    )
    .expect("test frame should be valid")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::thread;

    #[test]
    fn render_worker_harness_blocks_and_releases_render_without_timing_delay() {
        let gate = RenderGate::default();
        let backend = Arc::new(FakeRenderBackend::with_gate(gate.clone()));
        let render_backend = Arc::clone(&backend);
        let submission = game_submission(
            4,
            1,
            "00000000-0000-4000-8000-000000000009"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let (done_tx, done_rx) = mpsc::channel();

        let worker = thread::spawn(move || {
            let frame = render_backend.render(&submission).expect("render should succeed");
            done_tx.send(frame.frame_id).unwrap();
        });

        gate.wait_for_entries(1);
        assert!(done_rx.try_recv().is_err());
        gate.release_one();

        assert_eq!(done_rx.recv().expect("render should finish"), FrameId::new(4));
        worker.join().expect("worker thread should finish");
    }

    #[test]
    fn render_worker_harness_records_published_owned_frames() {
        let backend = FakeRenderBackend::default();
        let frame = owned_frame(FrameId::new(8), 0xff00_ff00);

        backend.publish(frame.clone());

        assert_eq!(backend.published_frames(), vec![frame]);
    }

    #[test]
    fn render_worker_harness_injects_backend_errors() {
        let backend = FakeRenderBackend::default();
        backend.fail_next(RenderWorkerError::RenderFailed);

        let error = backend
            .render(&game_submission(
                5,
                1,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ))
            .expect_err("render should fail");

        assert_eq!(error, RenderWorkerError::RenderFailed);
        assert!(
            backend
                .render(&game_submission(
                    6,
                    1,
                    "00000000-0000-4000-8000-000000000001"
                        .parse::<prometeu_hal::title_identity::AppId>()
                        .unwrap()
                ))
                .is_ok()
        );
    }

    #[test]
    fn render_worker_harness_builds_game_and_shell_submissions() {
        let game = game_submission(
            1,
            2,
            "00000000-0000-4000-8000-000000000003"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let shell = shell_submission(
            4,
            5,
            "00000000-0000-4000-8000-000000000006"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );

        assert_eq!(game.frame_id, FrameId::new(1));
        assert_eq!(
            game.ownership,
            RenderOwnership::new(
                2,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000003"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
            )
        );
        assert_eq!(shell.frame_id, FrameId::new(4));
        assert_eq!(
            shell.ownership,
            RenderOwnership::new(
                5,
                AppMode::Shell,
                "00000000-0000-4000-8000-000000000006"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap()
            )
        );
    }
}
