use crate::sample::Sample;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

#[derive(Debug, Clone, Copy, Default)]
pub struct AudioBankMetrics {
    pub cartridge_bytes: usize,
    pub pcm_bytes: usize,
    pub canonical_decoded_bytes: usize,
    pub materialization_ns: u64,
}

/// A container for audio assets.
///
/// A SoundBank stores multiple audio samples that can be played by the
/// audio subsystem.
#[derive(Debug)]
pub struct SoundBank {
    pub samples: Arc<Vec<Arc<Sample>>>,
    pub name: String,
    pub alive: Arc<AtomicBool>,
    pub metrics: AudioBankMetrics,
}

impl SoundBank {
    pub fn new(samples: Vec<Arc<Sample>>) -> Self {
        let pcm_bytes = samples.iter().map(|s| s.data.len() * 2).sum();
        Self {
            samples: Arc::new(samples),
            name: String::new(),
            alive: Arc::new(AtomicBool::new(true)),
            metrics: AudioBankMetrics { pcm_bytes, ..Default::default() },
        }
    }

    pub fn invalidate(&self) {
        self.alive.store(false, Ordering::Release);
    }
    pub fn resident_copy(&self) -> Self {
        Self {
            samples: self.samples.clone(),
            name: self.name.clone(),
            alive: Arc::new(AtomicBool::new(true)),
            metrics: self.metrics,
        }
    }
}
