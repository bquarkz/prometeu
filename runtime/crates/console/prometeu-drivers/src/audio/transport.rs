use super::AudioCommand;
use std::sync::{Arc, Mutex};

/// One pending frame plus an independent lifecycle lane. Control state never
/// competes with guest commands for capacity. The lifecycle batch can include
/// an interrupted frame prefix (at most 1024 + 1024 commands). Only one consumer
/// may drain it.
#[derive(Clone, Default)]
pub struct AudioTransport(Arc<Mutex<Mailbox>>);

#[derive(Default)]
struct Mailbox {
    epoch: u64,
    paused: bool,
    frame: Option<Vec<AudioCommand>>,
    lifecycle: Option<Vec<AudioCommand>>,
    recycled: [Option<Vec<AudioCommand>>; 4],
}

pub struct AudioDelivery {
    pub epoch: u64,
    pub paused: bool,
    pub frame: Option<Vec<AudioCommand>>,
    pub lifecycle: Option<Vec<AudioCommand>>,
}

impl AudioTransport {
    /// The real-time consumer never waits for the producer's short critical section.
    pub fn try_take(&self) -> Option<AudioDelivery> {
        let mut state = self.0.try_lock().ok()?;
        Some(AudioDelivery {
            epoch: state.epoch,
            paused: state.paused,
            frame: state.frame.take(),
            lifecycle: state.lifecycle.take(),
        })
    }

    pub fn consume_silently(&self) {
        if let Some(delivery) = self.try_take() {
            for batch in [delivery.frame, delivery.lifecycle].into_iter().flatten() {
                self.recycle_commands(batch);
            }
        }
    }

    /// Main/service lane only: drop command owners and retain bounded empty storage.
    pub fn recycle_commands(&self, mut commands: Vec<AudioCommand>) {
        commands.clear();
        let mut state = self.0.lock().expect("audio mailbox");
        if let Some(slot) = state.recycled.iter_mut().find(|slot| slot.is_none()) {
            *slot = Some(commands);
        }
        // Excess empty buffers are destroyed here, never in the data callback.
    }

    pub(super) fn take_buffer(&self) -> Vec<AudioCommand> {
        self.0
            .lock()
            .expect("audio mailbox")
            .recycled
            .iter_mut()
            .find_map(Option::take)
            .unwrap_or_default()
    }

    pub fn ready(&self) -> bool {
        let state = self.0.lock().expect("audio mailbox");
        state.frame.is_none() && state.lifecycle.is_none()
    }

    pub fn lifecycle_ready(&self) -> bool {
        self.0.lock().expect("audio mailbox").lifecycle.is_none()
    }

    pub(super) fn publish(&self, commands: Vec<AudioCommand>, lifecycle: bool) {
        if commands.is_empty() {
            return;
        }
        let mut state = self.0.lock().expect("audio mailbox");
        let target = if lifecycle { &mut state.lifecycle } else { &mut state.frame };
        assert!(target.is_none(), "audio producer must respect backpressure");
        *target = Some(commands);
    }

    pub(super) fn reset(&self) {
        let mut state = self.0.lock().expect("audio mailbox");
        state.epoch = state.epoch.checked_add(1).expect("audio epoch exhausted");
        state.frame = None;
        state.lifecycle = None;
        state.paused = false;
    }

    pub(super) fn set_paused(&self, paused: bool) {
        self.0.lock().expect("audio mailbox").paused = paused;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn realtime_consumer_does_not_wait_for_publication_lock() {
        let transport = AudioTransport::default();
        let guard = transport.0.lock().unwrap();
        assert!(transport.try_take().is_none());
        drop(guard);
        assert!(transport.try_take().is_some());
    }
}

#[cfg(test)]
mod reuse_tests {
    use super::*;
    #[test]
    fn service_recycles_storage_and_releases_sample_owners() {
        use prometeu_hal::{LoopMode, sample::Sample};
        let transport = AudioTransport::default();
        let sample = Arc::new(Sample::new(48000, vec![1]));
        let weak = Arc::downgrade(&sample);
        let mut batch = Vec::with_capacity(1024);
        let allocation = batch.as_ptr();
        batch.push(AudioCommand::Play {
            sample,
            alive: None,
            voice_id: 0,
            volume: 255,
            pan: 0,
            pitch: 1.0,
            priority: 0,
            loop_mode: LoopMode::Off,
        });
        transport.recycle_commands(batch);
        assert!(weak.upgrade().is_none());
        let reused = transport.take_buffer();
        assert_eq!(reused.as_ptr(), allocation);
        assert_eq!(reused.capacity(), 1024);
        assert!(reused.is_empty());
        for _ in 0..8 {
            transport.recycle_commands(Vec::with_capacity(16));
        }
        assert_eq!(transport.0.lock().unwrap().recycled.iter().flatten().count(), 4);
    }
}
