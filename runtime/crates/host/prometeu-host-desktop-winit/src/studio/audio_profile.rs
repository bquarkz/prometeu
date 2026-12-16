//! One callback writer. Readers sample cumulative busy time, including a callback in flight.
use std::sync::{
    Arc,
    atomic::{AtomicU64, Ordering::SeqCst},
};
use std::time::Instant;

#[derive(Clone, Copy)]
pub(super) struct Reading {
    pub busy: u64,
    pub block_work: u64,
    pub block_budget: u64,
    pub voices: u64,
}

pub(crate) struct AudioProbe {
    origin: Instant,
    sequence: AtomicU64,
    completed: AtomicU64,
    started: AtomicU64,
    block_work: AtomicU64,
    block_budget: AtomicU64,
    voices: AtomicU64,
}

impl Default for AudioProbe {
    fn default() -> Self {
        Self {
            origin: Instant::now(),
            sequence: 0.into(),
            completed: 0.into(),
            started: 0.into(),
            block_work: 0.into(),
            block_budget: 0.into(),
            voices: 0.into(),
        }
    }
}

impl AudioProbe {
    // Offset zero is the idle sentinel.
    fn nanos(&self, now: Instant) -> u64 {
        (now - self.origin).as_nanos() as u64 + 1
    }

    pub(super) fn read(&self) -> (Instant, Option<Reading>) {
        self.read_at(Instant::now)
    }

    fn read_at(&self, clock: impl Fn() -> Instant) -> (Instant, Option<Reading>) {
        // A contended diagnostic may be omitted. Never delay either real-time path.
        for _ in 0..3 {
            let seq = self.sequence.load(SeqCst);
            if !seq.is_multiple_of(2) {
                continue;
            }
            let now = clock();
            let start = self.started.load(SeqCst);
            let work = self.completed.load(SeqCst);
            let block_budget = self.block_budget.load(SeqCst);
            let block_work = self.block_work.load(SeqCst);
            let voices = self.voices.load(SeqCst);
            if self.sequence.load(SeqCst) == seq {
                let active = if start == 0 { 0 } else { self.nanos(now).saturating_sub(start) };
                return (
                    now,
                    (block_budget > 0).then_some(Reading {
                        busy: work + active,
                        block_budget,
                        block_work,
                        voices,
                    }),
                );
            }
        }
        (clock(), None)
    }
}

/// Owned by the audio stream closure. Dropping it invalidates stale device measurements.
pub(crate) struct CallbackMeter(pub Arc<AudioProbe>);
impl CallbackMeter {
    pub fn render(&mut self, frames: usize, render: impl FnOnce() -> usize) {
        let p = &self.0;
        p.sequence.fetch_add(1, SeqCst);
        let start = p.nanos(Instant::now());
        p.started.store(start, SeqCst);
        p.sequence.fetch_add(1, SeqCst);

        let voices = render();

        p.sequence.fetch_add(1, SeqCst);
        let elapsed = p.nanos(Instant::now()) - start;
        p.started.store(0, SeqCst);
        p.completed.fetch_add(elapsed, SeqCst);
        p.block_work.store(elapsed, SeqCst);
        p.block_budget.store(
            frames as u64 * 1_000_000_000 / u64::from(prometeu_drivers::OUTPUT_SAMPLE_RATE),
            SeqCst,
        );
        p.voices.store(voices as u64, SeqCst);
        p.sequence.fetch_add(1, SeqCst);
    }
}
impl Drop for CallbackMeter {
    fn drop(&mut self) {
        self.0.sequence.fetch_add(1, SeqCst);
        self.0.block_budget.store(0, SeqCst);
        self.0.started.store(0, SeqCst);
        self.0.sequence.fetch_add(1, SeqCst);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;
    #[test]
    fn frame_overlap_clips_in_flight_work_and_device_loss_clears_the_sample() {
        let p = Arc::new(AudioProbe::default());
        let at = |ns| p.read_at(|| p.origin + Duration::from_nanos(ns)).1;
        assert!(at(0).is_none());
        let meter = CallbackMeter(p.clone());
        p.block_budget.store(1000, SeqCst);
        p.started.store(101, SeqCst); // callback covers [100, 200]
        let before = at(125).unwrap();
        assert_eq!(before.busy, 25);
        p.started.store(0, SeqCst);
        p.completed.store(100, SeqCst);
        assert_eq!(at(250).unwrap().busy - before.busy, 75);
        assert_eq!(at(260).unwrap().busy - at(250).unwrap().busy, 0);
        drop(meter);
        assert!(at(300).is_none());
    }
}
