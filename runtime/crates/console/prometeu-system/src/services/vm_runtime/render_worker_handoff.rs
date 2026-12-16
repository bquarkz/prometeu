use prometeu_hal::{RenderSubmission, RenderWorkerTelemetry};
use std::sync::{Condvar, Mutex};

pub type RenderWorkerHandoffWait = Option<RenderSubmission>;

#[derive(Debug, Default)]
struct RenderWorkerHandoffState {
    pending: Option<RenderSubmission>,
    shutdown_requested: bool,
    telemetry: RenderWorkerTelemetry,
}

#[derive(Debug, Default)]
pub struct RenderWorkerHandoff {
    state: Mutex<RenderWorkerHandoffState>,
    ready: Condvar,
}

impl RenderWorkerHandoff {
    pub fn publish(&self, submission: RenderSubmission) {
        let mut state = self.state.lock().unwrap();
        if state.shutdown_requested {
            state.telemetry.record_produced(submission.frame_id.get());
            state.telemetry.shutdown_discards += 1;
            state.telemetry.last_dropped_frame_id = submission.frame_id.get();
            // A stopped queue cannot acquire a new resource lease.
            return;
        }
        if let Some(replaced) = state.pending.replace(submission) {
            state.telemetry.record_replaced_before_consume(replaced.frame_id.get());
        }
        let frame_id = state.pending.as_ref().expect("submission was just stored").frame_id;
        state.telemetry.record_produced(frame_id.get());
        self.ready.notify_one();
    }

    pub fn take_latest(&self) -> Option<RenderSubmission> {
        let mut state = self.state.lock().unwrap();
        let submission = state.pending.take()?;
        state.telemetry.record_consumed(submission.frame_id.get());
        Some(submission)
    }

    pub fn wait_take(&self) -> RenderWorkerHandoffWait {
        self.wait_take_with_hook(|| {})
    }

    pub fn request_shutdown(&self) {
        let mut state = self.state.lock().unwrap();
        state.shutdown_requested = true;
        if let Some(discarded) = state.pending.take() {
            state.telemetry.shutdown_discards += 1;
            state.telemetry.last_dropped_frame_id = discarded.frame_id.get();
        }
        self.ready.notify_all();
    }

    pub fn telemetry(&self) -> RenderWorkerTelemetry {
        self.state.lock().unwrap().telemetry
    }

    fn wait_take_with_hook(&self, mut before_wait: impl FnMut()) -> RenderWorkerHandoffWait {
        let mut state = self.state.lock().unwrap();
        loop {
            if let Some(submission) = state.pending.take() {
                state.telemetry.record_consumed(submission.frame_id.get());
                return Some(submission);
            }
            if state.shutdown_requested {
                return None;
            }
            before_wait();
            state = self.ready.wait(state).unwrap();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::{FrameId, Game2DFramePacket};
    use std::sync::Arc;
    use std::sync::mpsc;
    use std::thread;

    fn submission(frame_id: u64) -> RenderSubmission {
        RenderSubmission::game2d(FrameId::new(frame_id), Game2DFramePacket::default())
    }

    #[test]
    fn render_worker_handoff_takes_owned_submission() {
        let handoff = RenderWorkerHandoff::default();

        assert!(handoff.take_latest().is_none());
        handoff.publish(submission(7));

        let taken = handoff.take_latest().expect("pending submission");
        assert_eq!(taken.frame_id, FrameId::new(7));
        assert!(handoff.take_latest().is_none());
        assert_eq!(handoff.telemetry().produced_submissions, 1);
        assert_eq!(handoff.telemetry().consumed_submissions, 1);
    }

    #[test]
    fn render_worker_handoff_wait_take_returns_pending_without_blocking() {
        let handoff = RenderWorkerHandoff::default();
        handoff.publish(submission(8));

        assert_eq!(handoff.wait_take(), Some(submission(8)));
        assert!(handoff.take_latest().is_none());
    }

    #[test]
    fn render_worker_handoff_is_latest_wins_and_counts_replacements() {
        let handoff = RenderWorkerHandoff::default();

        handoff.publish(submission(1));
        handoff.publish(submission(2));
        handoff.publish(submission(3));

        let taken = handoff.take_latest().expect("latest submission");
        let telemetry = handoff.telemetry();
        assert_eq!(taken.frame_id, FrameId::new(3));
        assert_eq!(telemetry.produced_submissions, 3);
        assert_eq!(telemetry.replaced_before_consume, 2);
        assert_eq!(telemetry.consumed_submissions, 1);
        assert_eq!(telemetry.last_produced_frame_id, 3);
        assert_eq!(telemetry.last_dropped_frame_id, 2);
    }

    #[test]
    fn render_worker_handoff_waits_for_publish_without_timing_delay() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let consumer_handoff = Arc::clone(&handoff);
        let (waiting_tx, waiting_rx) = mpsc::channel();

        let consumer = thread::spawn(move || {
            let mut waiting_tx = Some(waiting_tx);
            consumer_handoff.wait_take_with_hook(|| {
                if let Some(tx) = waiting_tx.take() {
                    tx.send(()).unwrap();
                }
            })
        });

        waiting_rx.recv().expect("consumer reached condvar wait");
        handoff.publish(submission(42));

        assert_eq!(consumer.join().expect("consumer thread should finish"), Some(submission(42)));
        assert_eq!(handoff.telemetry().consumed_submissions, 1);
    }

    #[test]
    fn render_worker_handoff_wait_returns_shutdown_signal() {
        let handoff = Arc::new(RenderWorkerHandoff::default());
        let consumer_handoff = Arc::clone(&handoff);
        let (waiting_tx, waiting_rx) = mpsc::channel();

        let consumer = thread::spawn(move || {
            let mut waiting_tx = Some(waiting_tx);
            consumer_handoff.wait_take_with_hook(|| {
                if let Some(tx) = waiting_tx.take() {
                    tx.send(()).unwrap();
                }
            })
        });

        waiting_rx.recv().expect("consumer reached condvar wait");
        handoff.request_shutdown();

        assert_eq!(consumer.join().expect("consumer thread should finish"), None);
    }
}
