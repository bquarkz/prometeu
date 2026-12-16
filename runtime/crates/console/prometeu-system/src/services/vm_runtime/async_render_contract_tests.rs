use super::FrameScheduler;
use super::frame_scheduler::FrameAuthorizationError;
use super::render_manager::{
    LocalRenderWorker, RenderConsumeOutcome, RenderConsumerPath, RenderExecutionPolicy,
    RenderPacingPolicy, RenderPolicy, RenderRuntimeCapabilities, RenderSurface,
};
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::telemetry::AtomicTelemetry;
use prometeu_hal::{
    FrameId, Game2DFramePacket, RenderOwnership, RenderSubmission, RenderSubmissionPacket,
    ShellUiFramePacket,
};
use std::sync::Arc;
use std::sync::atomic::AtomicU32;

use super::render_manager::RenderManager;

#[derive(Default)]
struct RecordingSurface {
    seen: Vec<FrameId>,
}

impl RenderSurface for RecordingSurface {
    fn consume_submission(&mut self, submission: &RenderSubmission) {
        self.seen.push(submission.frame_id);
    }
}

struct PanickingSurface;

impl RenderSurface for PanickingSurface {
    fn consume_submission(&mut self, _submission: &RenderSubmission) {
        panic!("matrix present failure");
    }
}

fn close_game(manager: &mut RenderManager) {
    manager
        .close_frame_with_packet(RenderSubmissionPacket::Game2D(Game2DFramePacket::default()))
        .expect("game packet must match Game mode");
}

fn close_shell(manager: &mut RenderManager) {
    manager
        .close_frame_with_packet(RenderSubmissionPacket::ShellUi(ShellUiFramePacket::new(
            Vec::new(),
        )))
        .expect("shell packet must match Shell mode");
}

#[test]
fn matrix_packet_policy_and_pacing_are_mode_specific() {
    let game_policy = RenderPolicy::for_app_mode(AppMode::Game);
    assert_eq!(game_policy.pacing, RenderPacingPolicy::FrameScheduled);
    assert_eq!(game_policy.execution, RenderExecutionPolicy::WorkerCapableWithLocalFallback);
    assert_eq!(
        game_policy.resolve_consumer_path(RenderRuntimeCapabilities { game_render_worker: true }),
        RenderConsumerPath::RealWorker
    );

    let shell_policy = RenderPolicy::for_app_mode(AppMode::Shell);
    assert_eq!(shell_policy.pacing, RenderPacingPolicy::LifecycleDriven);
    assert_eq!(shell_policy.execution, RenderExecutionPolicy::LocalSynchronous);
    assert_eq!(
        shell_policy.resolve_consumer_path(RenderRuntimeCapabilities { game_render_worker: true }),
        RenderConsumerPath::LocalSynchronous
    );

    let mut game_manager = RenderManager::new(AppMode::Game);
    close_game(&mut game_manager);
    assert!(
        game_manager
            .close_frame_with_packet(RenderSubmissionPacket::ShellUi(ShellUiFramePacket::new(
                Vec::new()
            )))
            .is_err()
    );

    let mut shell_manager = RenderManager::new(AppMode::Shell);
    close_shell(&mut shell_manager);
    assert!(
        shell_manager
            .close_frame_with_packet(RenderSubmissionPacket::Game2D(Game2DFramePacket::default()))
            .is_err()
    );

    let mut scheduler = FrameScheduler::default();
    assert_eq!(scheduler.authorize_game_frame(), Ok(FrameId::ZERO));
    scheduler.record_logical_frame_overrun();
    assert_eq!(
        scheduler.authorize_game_frame(),
        Err(FrameAuthorizationError::GameFrameAlreadyActive { active_frame_id: FrameId::ZERO })
    );
    assert_eq!(scheduler.complete_game_frame(), Some(FrameId::ZERO));
    assert_eq!(scheduler.authorize_game_frame(), Ok(FrameId::new(1)));
}

#[test]
fn matrix_sync_and_worker_paths_share_latest_wins_handoff_contract() {
    fn consume_with(path: RenderConsumerPath) -> (RenderConsumeOutcome, Vec<FrameId>, u64) {
        let mut manager = RenderManager::new(AppMode::Game);
        let mut surface = RecordingSurface::default();

        close_game(&mut manager);
        close_game(&mut manager);

        let outcome = match path {
            RenderConsumerPath::LocalSynchronous => manager.consume_latest(&mut surface),
            RenderConsumerPath::RealWorker => {
                let mut worker = LocalRenderWorker;
                worker.consume_latest(&mut manager, &mut surface)
            }
        };

        (outcome, surface.seen, manager.render_telemetry().replaced_before_consume)
    }

    for path in [RenderConsumerPath::LocalSynchronous, RenderConsumerPath::RealWorker] {
        let (outcome, seen, replaced) = consume_with(path);
        assert_eq!(outcome, RenderConsumeOutcome::Presented { frame_id: FrameId::new(1) });
        assert_eq!(seen, vec![FrameId::new(1)]);
        assert_eq!(replaced, 1);
    }
}

#[test]
fn matrix_epoch_stale_discard_and_telemetry_sync_remain_consistent() {
    let mut manager = RenderManager::new(AppMode::Game);
    let mut surface = RecordingSurface::default();
    let atomic = AtomicTelemetry::new(Arc::new(AtomicU32::new(0)));

    manager.transition_render_owner(
        AppMode::Game,
        "00000000-0000-4000-8000-000000000007"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap(),
    );
    close_game(&mut manager);
    manager.transition_render_owner(
        AppMode::Game,
        "00000000-0000-4000-8000-000000000008"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap(),
    );

    assert_eq!(
        manager.consume_latest(&mut surface),
        RenderConsumeOutcome::DiscardedStaleEpoch { frame_id: FrameId::ZERO }
    );
    assert!(surface.seen.is_empty());

    manager.sync_telemetry(&atomic);
    let snapshot = atomic.snapshot();
    assert_eq!(snapshot.produced_submissions, 1);
    assert_eq!(snapshot.stale_epoch_discards, 1);
    assert_eq!(snapshot.presented_frames, 0);
    assert_eq!(snapshot.last_dropped_frame_id, 0);
    assert_eq!(snapshot.active_render_epoch, 2);
    assert_eq!(
        manager.active_ownership(),
        RenderOwnership::new(
            2,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000008"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        )
    );
}

#[test]
fn matrix_shutdown_failure_and_repeat_are_observable() {
    let mut manager = RenderManager::new(AppMode::Game);

    close_game(&mut manager);
    let discarded = manager.request_shutdown().expect("pending frame discarded");
    assert_eq!(discarded.frame_id, FrameId::ZERO);

    manager.resume_consumer();
    close_game(&mut manager);
    let mut surface = PanickingSurface;
    assert_eq!(
        manager.consume_latest(&mut surface),
        RenderConsumeOutcome::PresentFailed {
            frame_id: FrameId::new(1),
            message: "matrix present failure".to_string()
        }
    );
    manager.record_repeated_present(FrameId::new(1));

    let telemetry = manager.render_telemetry();
    assert_eq!(telemetry.shutdown_discards, 1);
    assert_eq!(telemetry.present_errors, 1);
    assert_eq!(telemetry.presented_frames, 0);
    assert_eq!(telemetry.repeated_presents, 1);
    assert_eq!(telemetry.last_error_frame_id, 1);
    assert_eq!(telemetry.last_presented_frame_id, 1);
}

struct TrackedResources(Arc<std::sync::atomic::AtomicUsize>);
impl Drop for TrackedResources {
    fn drop(&mut self) {
        self.0.fetch_sub(1, std::sync::atomic::Ordering::SeqCst);
    }
}
impl prometeu_hal::render_resources::ClosedGraphicsResources for TrackedResources {
    fn is_valid(&self) -> bool {
        true
    }
    fn domain(&self) -> u64 {
        99
    }
    fn with_glyph(
        &self,
        _: usize,
        _: &mut dyn FnMut(&prometeu_hal::glyph_bank::GlyphBank),
    ) -> bool {
        false
    }
    fn with_tilemap(&self, _: &mut dyn FnMut(&prometeu_hal::tilemap_bank::TilemapBank)) -> bool {
        false
    }
    fn layer_slots(&self) -> [Option<usize>; 4] {
        [None; 4]
    }
    fn tilemap_identity(&self) -> Option<u64> {
        None
    }
}
fn tracked_packet(live: &Arc<std::sync::atomic::AtomicUsize>) -> Game2DFramePacket {
    live.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    Game2DFramePacket {
        resources: Some(prometeu_hal::render_resources::GraphicsResourceHandle::new(
            99,
            TrackedResources(live.clone()),
        )),
        ..Default::default()
    }
}
#[test]
fn closed_resource_leases_end_on_sync_success_error_stale_and_shutdown() {
    use std::sync::atomic::{AtomicUsize, Ordering};
    let live = Arc::new(AtomicUsize::new(0));
    let mut manager = RenderManager::new(AppMode::Game);
    for case in 0..4 {
        manager
            .close_frame_with_packet(RenderSubmissionPacket::Game2D(tracked_packet(&live)))
            .unwrap();
        assert_eq!(live.load(Ordering::SeqCst), 1);
        match case {
            0 => {
                manager.consume_latest(&mut RecordingSurface::default());
            }
            1 => {
                manager.consume_latest(&mut PanickingSurface);
            }
            2 => {
                manager.transition_render_owner(
                    AppMode::Game,
                    "00000000-0000-4000-8000-000000000008"
                        .parse::<prometeu_hal::title_identity::AppId>()
                        .unwrap(),
                );
                manager.consume_latest(&mut RecordingSurface::default());
            }
            _ => {
                drop(manager.request_shutdown());
            }
        }
        assert_eq!(
            live.load(Ordering::SeqCst),
            0,
            "diagnostic last-consumed must not retain resources"
        );
    }
}
#[test]
fn real_worker_releases_resources_on_finish_error_panic_and_shutdown() {
    use super::render_worker::{RenderWorkerConfig, RenderWorkerController, RenderWorkerOwnership};
    use super::render_worker_handoff::RenderWorkerHandoff;
    use super::render_worker_test_harness::RenderGate;
    use prometeu_hal::{
        OwnedRgba8888Frame, RenderWorkerBackend, RenderWorkerError, RenderWorkerFrameSink,
    };
    use std::sync::{
        atomic::{AtomicUsize, Ordering},
        mpsc,
    };
    struct Backend {
        gate: RenderGate,
        case: u8,
    }
    impl RenderWorkerBackend for Backend {
        fn render(&self, s: &RenderSubmission) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
            self.gate.block_until_released();
            if self.case == 1 {
                return Err(RenderWorkerError::RenderFailed);
            }
            assert_ne!(self.case, 2, "forced backend panic");
            OwnedRgba8888Frame::packed(s.frame_id, s.ownership, 1, 1, vec![0])
                .map_err(|_| RenderWorkerError::InternalFailure)
        }
    }
    struct Sink {
        tx: mpsc::Sender<usize>,
        live: Arc<AtomicUsize>,
    }
    impl RenderWorkerFrameSink for Sink {
        fn publish(&self, _: OwnedRgba8888Frame) -> Result<(), RenderWorkerError> {
            self.tx.send(self.live.load(Ordering::SeqCst)).unwrap();
            Ok(())
        }
    }
    for case in 0..3 {
        let live = Arc::new(AtomicUsize::new(0));
        let gate = RenderGate::default();
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let (tx, rx) = mpsc::channel();
        let mut worker = RenderWorkerController::start(
            RenderWorkerConfig::default(),
            handoff.clone(),
            RenderWorkerOwnership::default(),
            Backend { gate: gate.clone(), case },
            Sink { tx, live: live.clone() },
        );
        handoff.publish(RenderSubmission::game2d(FrameId::new(10), tracked_packet(&live)));
        gate.wait_for_entries(1);
        handoff.publish(RenderSubmission::game2d(FrameId::new(11), tracked_packet(&live)));
        handoff.publish(RenderSubmission::game2d(FrameId::new(12), tracked_packet(&live)));
        assert_eq!(live.load(Ordering::SeqCst), 2);
        assert_eq!(handoff.telemetry().replaced_before_consume, 1);
        handoff.request_shutdown();
        assert_eq!(live.load(Ordering::SeqCst), 1);
        assert_eq!(handoff.telemetry().shutdown_discards, 1);
        gate.release_one();
        if case == 0 {
            assert_eq!(rx.recv_timeout(std::time::Duration::from_secs(2)).unwrap(), 0);
        }
        worker.stop().unwrap();
        assert_eq!(live.load(Ordering::SeqCst), 0);
        handoff.publish(RenderSubmission::game2d(FrameId::new(13), tracked_packet(&live)));
        assert_eq!(live.load(Ordering::SeqCst), 0);
    }
}
