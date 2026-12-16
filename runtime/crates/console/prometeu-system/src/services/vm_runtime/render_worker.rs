use crate::services::vm_runtime::RenderWorkerHandoff;
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::{
    FrameId, OwnedRgba8888Frame, RenderOwnership, RenderWorkerBackend, RenderWorkerError,
    RenderWorkerFrameSink, RenderWorkerTelemetry,
};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RenderWorkerConfig {
    pub shutdown_timeout: Duration,
}

impl Default for RenderWorkerConfig {
    fn default() -> Self {
        Self { shutdown_timeout: Duration::from_millis(250) }
    }
}

#[derive(Debug, Default)]
struct RenderWorkerState {
    telemetry: RenderWorkerTelemetry,
    last_error: Option<RenderWorkerError>,
    last_presented: Option<(RenderOwnership, FrameId)>,
}

#[derive(Clone, Debug, Default)]
pub struct LatestRenderFrameStore {
    latest: Arc<Mutex<Option<OwnedRgba8888Frame>>>,
}

impl LatestRenderFrameStore {
    pub fn publish_frame(&self, frame: OwnedRgba8888Frame) {
        *self.latest.lock().unwrap() = Some(frame);
    }

    pub fn latest_frame(&self) -> Option<OwnedRgba8888Frame> {
        self.latest.lock().unwrap().clone()
    }

    /// Copy only a different complete publication; paused observers need not copy pixels.
    pub fn latest_frame_after(
        &self,
        previous: Option<(RenderOwnership, FrameId)>,
    ) -> Option<OwnedRgba8888Frame> {
        self.latest
            .lock()
            .unwrap()
            .as_ref()
            .filter(|frame| previous != Some((frame.ownership, frame.frame_id)))
            .cloned()
    }
}

impl RenderWorkerFrameSink for LatestRenderFrameStore {
    fn publish(&self, frame: OwnedRgba8888Frame) -> Result<(), RenderWorkerError> {
        self.publish_frame(frame);
        Ok(())
    }
}

#[derive(Clone, Debug)]
pub struct RenderWorkerOwnership {
    active: Arc<Mutex<RenderOwnership>>,
}

impl Default for RenderWorkerOwnership {
    fn default() -> Self {
        Self::new(RenderOwnership::new(
            0,
            AppMode::Game,
            prometeu_hal::title_identity::AppId::SYSTEM,
        ))
    }
}

impl RenderWorkerOwnership {
    pub fn new(active: RenderOwnership) -> Self {
        Self { active: Arc::new(Mutex::new(active)) }
    }

    pub fn snapshot(&self) -> RenderOwnership {
        *self.active.lock().unwrap()
    }

    pub fn set(&self, active: RenderOwnership) {
        *self.active.lock().unwrap() = active;
    }
}

#[derive(Debug)]
pub struct RenderWorkerController {
    config: RenderWorkerConfig,
    handoff: Arc<RenderWorkerHandoff>,
    ownership: RenderWorkerOwnership,
    state: Arc<Mutex<RenderWorkerState>>,
    handle: Option<JoinHandle<()>>,
    done_rx: Receiver<Result<(), RenderWorkerError>>,
}

impl RenderWorkerController {
    pub fn start<B, S>(
        config: RenderWorkerConfig,
        handoff: Arc<RenderWorkerHandoff>,
        ownership: RenderWorkerOwnership,
        backend: B,
        sink: S,
    ) -> Self
    where
        B: RenderWorkerBackend,
        S: RenderWorkerFrameSink,
    {
        let state = Arc::new(Mutex::new(RenderWorkerState::default()));
        let worker_handoff = Arc::clone(&handoff);
        let worker_ownership = ownership.clone();
        let worker_state = Arc::clone(&state);
        let panic_state = Arc::clone(&state);
        let (done_tx, done_rx) = mpsc::channel();

        let handle = thread::spawn(move || {
            let result = catch_unwind(AssertUnwindSafe(|| {
                run_worker_loop(worker_handoff, worker_ownership, worker_state, backend, sink);
            }))
            .map_err(|_| RenderWorkerError::WorkerPanic);
            if let Err(error) = result {
                record_error(&panic_state, error, FrameId::ZERO);
            }
            let _ = done_tx.send(result);
        });

        Self { config, handoff, ownership, state, handle: Some(handle), done_rx }
    }

    pub fn stop(&mut self) -> Result<(), RenderWorkerError> {
        self.handoff.request_shutdown();
        match self.done_rx.recv_timeout(self.config.shutdown_timeout) {
            Ok(result) => {
                if let Some(handle) = self.handle.take()
                    && handle.join().is_err()
                {
                    record_error(&self.state, RenderWorkerError::WorkerPanic, FrameId::ZERO);
                    return Err(RenderWorkerError::WorkerPanic);
                }
                result
            }
            Err(RecvTimeoutError::Timeout) => {
                record_error(&self.state, RenderWorkerError::ShutdownTimeout, FrameId::ZERO);
                Err(RenderWorkerError::ShutdownTimeout)
            }
            Err(RecvTimeoutError::Disconnected) => {
                record_error(&self.state, RenderWorkerError::InternalFailure, FrameId::ZERO);
                Err(RenderWorkerError::InternalFailure)
            }
        }
    }

    pub fn telemetry(&self) -> RenderWorkerTelemetry {
        let mut telemetry = self.handoff.telemetry();
        let state = self.state.lock().unwrap();
        telemetry.published_frames = state.telemetry.published_frames;
        telemetry.presented_frames = state.telemetry.presented_frames;
        telemetry.render_failures = state.telemetry.render_failures;
        telemetry.publish_failures = state.telemetry.publish_failures;
        telemetry.present_failures = state.telemetry.present_failures;
        telemetry.stale_submission_discards = state.telemetry.stale_submission_discards;
        telemetry.repeated_frames = state.telemetry.repeated_frames;
        telemetry.shutdown_timeouts = state.telemetry.shutdown_timeouts;
        telemetry.worker_panics = state.telemetry.worker_panics;
        telemetry.last_presented_frame_id = state.telemetry.last_presented_frame_id;
        if state.telemetry.stale_submission_discards > 0 {
            telemetry.last_dropped_frame_id = state.telemetry.last_dropped_frame_id;
        }
        telemetry.last_published_frame_id = state.telemetry.last_published_frame_id;
        telemetry.last_error_frame_id = state.telemetry.last_error_frame_id;
        telemetry
    }

    pub fn last_error(&self) -> Option<RenderWorkerError> {
        self.state.lock().unwrap().last_error
    }

    pub fn active_ownership(&self) -> RenderOwnership {
        self.ownership.snapshot()
    }

    /// Record only after a successful host presentation, never on publication.
    pub fn record_presented_frame(&self, ownership: RenderOwnership, frame_id: FrameId) {
        let mut state = self.state.lock().unwrap();
        if state.last_presented == Some((ownership, frame_id)) {
            state.telemetry.record_repeated_frame(frame_id.get());
        } else {
            state.telemetry.record_presented(frame_id.get());
        }
        state.last_presented = Some((ownership, frame_id));
    }

    pub fn record_repeated_frame(&self, frame_id: FrameId) {
        let mut state = self.state.lock().unwrap();
        state.telemetry.record_repeated_frame(frame_id.get());
    }
}

impl Drop for RenderWorkerController {
    fn drop(&mut self) {
        if self.handle.is_some() {
            let _ = self.stop();
        }
    }
}

fn run_worker_loop<B, S>(
    handoff: Arc<RenderWorkerHandoff>,
    ownership: RenderWorkerOwnership,
    state: Arc<Mutex<RenderWorkerState>>,
    backend: B,
    sink: S,
) where
    B: RenderWorkerBackend,
    S: RenderWorkerFrameSink,
{
    let report_path = std::env::var_os("PROMETEU_GRAPHICS_METRICS").map(std::path::PathBuf::from);
    let mut measurements = Vec::new();
    let mut measured_frames = 0usize;
    while let Some(submission) = handoff.wait_take() {
        let frame_id = submission.frame_id;
        let render_begin = report_path.as_ref().map(|_| std::time::Instant::now());
        let render_result = catch_unwind(AssertUnwindSafe(|| backend.render(&submission)))
            .map_err(|_| RenderWorkerError::WorkerPanic);
        let frame = match render_result {
            Ok(Ok(frame)) => frame,
            Ok(Err(error)) | Err(error) => {
                record_error(&state, error, frame_id);
                continue;
            }
        };

        // The published pixel buffer owns no resource lease from the command packet.
        drop(submission);
        if frame.ownership != ownership.snapshot() {
            record_stale_discard(&state, frame_id);
            continue;
        }

        let render_us = render_begin.map(|start| start.elapsed().as_micros() as u64);
        let publish_begin = report_path.as_ref().map(|_| std::time::Instant::now());
        let publish_result = catch_unwind(AssertUnwindSafe(|| sink.publish(frame)))
            .map_err(|_| RenderWorkerError::WorkerPanic);
        if let (Some(render_us), Some(begin)) = (render_us, publish_begin) {
            let sample = (frame_id.get(), render_us, begin.elapsed().as_micros() as u64);
            if measurements.len() < 16384 {
                measurements.push(sample);
            } else {
                measurements[measured_frames % 16384] = sample;
            }
            measured_frames += 1;
        }
        match publish_result {
            Ok(Ok(())) => record_published(&state, frame_id),
            Ok(Err(error)) | Err(error) => record_error(&state, error, frame_id),
        }
    }
    if let Some(path) = report_path {
        use std::io::Write;
        let worker = state.lock().unwrap();
        let handoff = handoff.telemetry();
        let report = serde_json::json!({"schema":1,"source":"async_render_worker",
            "produced_submissions":handoff.produced_submissions,"consumed_submissions":handoff.consumed_submissions,
            "replaced_before_consume":handoff.replaced_before_consume,"shutdown_discards":handoff.shutdown_discards,
            "published_frames":worker.telemetry.published_frames,"first_presentations":worker.telemetry.presented_frames,
            "repeated_presentations":worker.telemetry.repeated_frames,
            "render_failures":worker.telemetry.render_failures,"publish_failures":worker.telemetry.publish_failures,
            "measured_frames":measured_frames,"samples_frame_render_publish_us":measurements,
            "physical_display_hz":null,
            "limitations":"last 16384 successful-render samples; render includes owned-frame copy; sink publication is not scanout; opt-in clock and storage overhead"});
        if let Ok(mut file) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(path.with_extension("renderer.jsonl"))
        {
            let _ = writeln!(file, "{report}");
        }
    }
}

fn record_published(state: &Arc<Mutex<RenderWorkerState>>, frame_id: FrameId) {
    let mut state = state.lock().unwrap();
    state.telemetry.record_published(frame_id.get());
}

fn record_stale_discard(state: &Arc<Mutex<RenderWorkerState>>, frame_id: FrameId) {
    state.lock().unwrap().telemetry.record_stale_submission_discarded(frame_id.get());
}

fn record_error(
    state: &Arc<Mutex<RenderWorkerState>>,
    error: RenderWorkerError,
    frame_id: FrameId,
) {
    let mut state = state.lock().unwrap();
    state.last_error = Some(error);
    state.telemetry.record_error(error, frame_id.get());
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::services::vm_runtime::VirtualMachineRuntime;
    use crate::services::vm_runtime::render_worker_test_harness::{
        FakeRenderBackend, RenderGate, game_submission,
    };
    use prometeu_hal::app_mode::AppMode;
    use prometeu_hal::{
        FrameId, Game2DFramePacket, OwnedRgba8888Frame, RenderOwnership, RenderSubmission,
    };

    fn await_observed(mut condition: impl FnMut() -> bool) {
        let deadline = std::time::Instant::now() + Duration::from_secs(2);
        while !condition() {
            assert!(std::time::Instant::now() < deadline, "worker observation timed out");
            std::thread::yield_now();
        }
    }

    #[derive(Clone, Debug)]
    struct SharedFakeBackend(Arc<FakeRenderBackend>);

    impl RenderWorkerBackend for SharedFakeBackend {
        fn render(
            &self,
            submission: &RenderSubmission,
        ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
            self.0.render(submission)
        }
    }

    impl RenderWorkerFrameSink for SharedFakeBackend {
        fn publish(&self, frame: OwnedRgba8888Frame) -> Result<(), RenderWorkerError> {
            self.0.publish(frame);
            Ok(())
        }
    }

    #[derive(Debug, Default)]
    struct PanickingBackend;

    impl RenderWorkerBackend for PanickingBackend {
        fn render(
            &self,
            _submission: &RenderSubmission,
        ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
            panic!("backend panic")
        }
    }

    #[derive(Debug, Default)]
    struct NoopSink;

    impl RenderWorkerFrameSink for NoopSink {
        fn publish(&self, _frame: OwnedRgba8888Frame) -> Result<(), RenderWorkerError> {
            Ok(())
        }
    }

    #[test]
    fn latest_render_frame_store_is_sink_and_observable_publication_source() {
        let store = LatestRenderFrameStore::default();
        let first = OwnedRgba8888Frame::packed(
            FrameId::new(1),
            RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            1,
            1,
            vec![0xFF0000FF],
        )
        .expect("first frame");
        let second = OwnedRgba8888Frame::packed(
            FrameId::new(2),
            RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            1,
            1,
            vec![0x00FF00FF],
        )
        .expect("second frame");

        store.publish(first).expect("publish first");
        assert_eq!(store.latest_frame().expect("first latest").frame_id, FrameId::new(1));

        store.publish(second).expect("publish second");
        let latest = store.latest_frame().expect("second latest");
        assert_eq!(latest.frame_id, FrameId::new(2));
        assert_eq!(latest.pixels, vec![0x00FF00FF]);
    }

    #[test]
    fn render_worker_controller_starts_and_stops_waiting_worker() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let backend = Arc::new(FakeRenderBackend::default());
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            Arc::clone(&handoff),
            RenderWorkerOwnership::default(),
            SharedFakeBackend(Arc::clone(&backend)),
            SharedFakeBackend(backend),
        );

        let first_session = RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000007"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        controller.record_presented_frame(first_session, FrameId::ZERO);
        controller.record_presented_frame(first_session, FrameId::ZERO);
        // Frame zero in a new epoch is a new image, not a repeat of the old session.
        controller.record_presented_frame(
            RenderOwnership::new(
                2,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000007"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            FrameId::ZERO,
        );
        assert_eq!(controller.telemetry().presented_frames, 2);
        assert_eq!(controller.telemetry().repeated_frames, 1);

        assert_eq!(controller.stop(), Ok(()));
        assert_eq!(controller.last_error(), None);
    }

    #[test]
    fn render_worker_controller_renders_and_publishes_submission() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let backend = Arc::new(FakeRenderBackend::default());
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            Arc::clone(&handoff),
            RenderWorkerOwnership::new(RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            )),
            SharedFakeBackend(Arc::clone(&backend)),
            SharedFakeBackend(Arc::clone(&backend)),
        );

        handoff.publish(game_submission(
            11,
            1,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        await_observed(|| controller.telemetry().published_frames == 1);
        assert_eq!(controller.stop(), Ok(()));

        let frames = backend.published_frames();
        assert_eq!(frames.len(), 1);
        assert_eq!(frames[0].frame_id, FrameId::new(11));
        assert_eq!(controller.telemetry().published_frames, 1);
    }

    #[test]
    fn render_worker_controller_reports_shutdown_timeout() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let gate = RenderGate::default();
        let backend = Arc::new(FakeRenderBackend::with_gate(gate.clone()));
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig { shutdown_timeout: Duration::from_millis(1) },
            Arc::clone(&handoff),
            RenderWorkerOwnership::default(),
            SharedFakeBackend(Arc::clone(&backend)),
            SharedFakeBackend(Arc::clone(&backend)),
        );

        handoff.publish(game_submission(
            12,
            1,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        gate.wait_for_entries(1);

        assert_eq!(controller.stop(), Err(RenderWorkerError::ShutdownTimeout));
        assert_eq!(controller.last_error(), Some(RenderWorkerError::ShutdownTimeout));
        assert_eq!(controller.telemetry().shutdown_timeouts, 1);

        gate.release_one();
        controller.config.shutdown_timeout = Duration::from_millis(250);
        assert_eq!(controller.stop(), Ok(()));
    }

    #[test]
    fn render_worker_controller_captures_backend_panic_as_typed_failure() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            Arc::clone(&handoff),
            RenderWorkerOwnership::default(),
            PanickingBackend,
            NoopSink,
        );

        handoff.publish(game_submission(
            13,
            1,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        await_observed(|| controller.last_error() == Some(RenderWorkerError::WorkerPanic));
        assert_eq!(controller.stop(), Ok(()));

        assert_eq!(controller.last_error(), Some(RenderWorkerError::WorkerPanic));
        assert_eq!(controller.telemetry().worker_panics, 1);
        assert_eq!(controller.telemetry().last_error_frame_id, 13);
    }

    #[test]
    fn render_worker_controller_discards_stale_frame_before_publish() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let gate = RenderGate::default();
        let backend = Arc::new(FakeRenderBackend::with_gate(gate.clone()));
        let ownership = RenderWorkerOwnership::new(RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            Arc::clone(&handoff),
            ownership.clone(),
            SharedFakeBackend(Arc::clone(&backend)),
            SharedFakeBackend(Arc::clone(&backend)),
        );

        handoff.publish(game_submission(
            21,
            1,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        gate.wait_for_entries(1);
        ownership.set(RenderOwnership::new(
            2,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        gate.release_one();

        assert_eq!(controller.stop(), Ok(()));
        assert!(backend.published_frames().is_empty());
        assert_eq!(controller.telemetry().stale_submission_discards, 1);
    }

    #[test]
    fn render_worker_controller_repeats_latest_published_frame_without_rendering() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let backend = Arc::new(FakeRenderBackend::default());
        let store = LatestRenderFrameStore::default();
        let mut controller = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            Arc::clone(&handoff),
            RenderWorkerOwnership::new(RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            )),
            SharedFakeBackend(Arc::clone(&backend)),
            store.clone(),
        );

        handoff.publish(game_submission(
            22,
            1,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        ));
        await_observed(|| controller.telemetry().published_frames == 1);
        assert_eq!(controller.stop(), Ok(()));

        let latest = store.latest_frame().expect("latest frame");
        controller.record_repeated_frame(latest.frame_id);
        let repeated = store.latest_frame().expect("repeated frame");

        assert_eq!(latest, repeated);
        assert!(backend.published_frames().is_empty());
        assert_eq!(controller.telemetry().repeated_frames, 1);
    }

    #[test]
    fn runtime_publishes_game_submissions_to_worker_without_waiting_for_render() {
        fn publish_pending(runtime: &mut VirtualMachineRuntime) -> bool {
            let Some(submission) = runtime.render_manager.take_pending_for_worker() else {
                return false;
            };
            runtime.render_worker_handoff.publish(submission);
            true
        }

        let gate = RenderGate::default();
        let backend = Arc::new(FakeRenderBackend::with_gate(gate.clone()));
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.start_render_worker(
            RenderWorkerConfig::default(),
            SharedFakeBackend(Arc::clone(&backend)),
            SharedFakeBackend(Arc::clone(&backend)),
        );

        runtime
            .render_manager
            .close_frame_with_packet(prometeu_hal::RenderSubmissionPacket::Game2D(
                Game2DFramePacket::default(),
            ))
            .expect("game packet should close");
        assert!(publish_pending(&mut runtime));
        gate.wait_for_entries(1);

        runtime
            .render_manager
            .close_frame_with_packet(prometeu_hal::RenderSubmissionPacket::Game2D(
                Game2DFramePacket::default(),
            ))
            .expect("second game packet should close");
        assert!(publish_pending(&mut runtime));
        runtime
            .render_manager
            .close_frame_with_packet(prometeu_hal::RenderSubmissionPacket::Game2D(
                Game2DFramePacket::default(),
            ))
            .expect("third game packet should close");
        assert!(publish_pending(&mut runtime));

        assert_eq!(runtime.render_worker_handoff.telemetry().replaced_before_consume, 1);

        gate.release_one();
        gate.wait_for_entries(2);
        gate.release_one();

        assert_eq!(runtime.stop_render_worker(), Ok(()));
        let frames = backend.published_frames();
        assert_eq!(frames.len(), 2);
        assert_eq!(frames[0].frame_id, FrameId::ZERO);
        assert_eq!(frames[1].frame_id, FrameId::new(2));
    }
}
