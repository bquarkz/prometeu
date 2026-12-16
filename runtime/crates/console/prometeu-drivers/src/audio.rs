use prometeu_hal::music_bank::MusicBank;
use prometeu_hal::{AudioBridge, AudioOpStatus, audio_bridge::AudioControl};
use std::sync::Arc;
use std::sync::atomic::AtomicBool;
pub mod bank_format;

/// Maximum number of simultaneous audio voices supported by the hardware.
pub const MAX_CHANNELS: usize = 32;
pub const SFX_CHANNELS: usize = 8;
pub const SFX_START: usize = 24;
pub mod engine;
/// Standard sample rate for the final audio output.
pub const OUTPUT_SAMPLE_RATE: u32 = 48000;

use crate::memory_banks::SoundBankPoolAccess;
/// Looping mode for samples (re-exported from the hardware contract).
pub use prometeu_hal::LoopMode;
use prometeu_hal::sample::Sample;

/// State of a single playback voice (channel).
///
/// This state belongs exclusively to the mixer, which observes natural completion.
pub struct Channel {
    /// The actual sample data being played.
    pub sample: Option<Arc<Sample>>,
    /// Whether this channel is currently active.
    pub active: bool,
    pub alive: Option<Arc<AtomicBool>>,
    /// Current playback position within the sample (fractional for pitch shifting).
    pub pos: f64,
    /// Playback speed multiplier (1.0 = original speed).
    pub pitch: f64,
    /// Voice volume (0-255).
    pub volume: u8,
    /// Stereo panning (0=Full Left, 128=Center, 255=Full Right).
    pub pan: u8,
    /// Loop configuration for this voice.
    pub loop_mode: LoopMode,
    /// Internal priority metadata; the guest explicitly selects its voice.
    pub priority: u8,
}

impl Default for Channel {
    fn default() -> Self {
        Self {
            sample: None,
            active: false,
            alive: None,
            pos: 0.0,
            pitch: 1.0,
            volume: 255,
            pan: 128,
            loop_mode: LoopMode::Off,
            priority: 0,
        }
    }
}

/// Commands sent from the Core to the Host audio backend.
///
/// Because the Core logic runs at 60Hz and Audio is generated at 48kHz,
/// we use an asynchronous command queue to synchronize them.
pub enum AudioCommand {
    MusicPlay {
        group: usize,
        bank: Arc<MusicBank>,
        looping: bool,
    },
    Control(AudioControl),
    /// Start playing a sample on a specific voice.
    Play {
        sample: Arc<Sample>,
        alive: Option<Arc<AtomicBool>>,
        voice_id: usize,
        volume: u8,
        pan: u8,
        pitch: f64,
        priority: u8,
        loop_mode: LoopMode,
    },
    /// Stop playback on a voice when this command is applied.
    Stop {
        voice_id: usize,
    },
    /// Update volume of an ongoing playback.
    SetVolume {
        voice_id: usize,
        volume: u8,
    },
    /// Update panning of an ongoing playback.
    SetPan {
        voice_id: usize,
        pan: u8,
    },
    /// Update pitch of an ongoing playback.
    SetPitch {
        voice_id: usize,
        pitch: f64,
    },
}

mod transport;
pub use transport::{AudioDelivery, AudioTransport};

pub const MAX_COMMANDS_PER_FRAME: usize = 1024;

/// Bounded producer staging. Samples belong to staged/published commands and the
/// mixer, never to a second playback mirror that cannot observe completion.
pub struct Audio {
    commands: Vec<AudioCommand>,
    /// Admission survives an early lifecycle flush of the interrupted frame.
    frame_commands_admitted: usize,
    lifecycle_commands: Vec<AudioCommand>,
    in_lifecycle: bool,
    session: Option<u32>,
    transport: AudioTransport,
    pub sound_banks: Arc<dyn SoundBankPoolAccess>,
}

impl Audio {
    pub fn new(sound_banks: Arc<dyn SoundBankPoolAccess>) -> Self {
        Self {
            commands: Vec::new(),
            frame_commands_admitted: 0,
            lifecycle_commands: Vec::new(),
            in_lifecycle: false,
            session: None,
            transport: AudioTransport::default(),
            sound_banks,
        }
    }

    pub fn transport(&self) -> AudioTransport {
        self.transport.clone()
    }

    fn enqueue(&mut self, voice: usize, command: AudioCommand) -> AudioOpStatus {
        if voice >= SFX_CHANNELS {
            return AudioOpStatus::VoiceInvalid;
        }
        let admitted = if self.in_lifecycle {
            self.lifecycle_commands.len()
        } else {
            self.frame_commands_admitted
        };
        if admitted >= MAX_COMMANDS_PER_FRAME {
            return AudioOpStatus::CommandLimit;
        }
        if self.in_lifecycle {
            self.lifecycle_commands.push(command);
        } else {
            self.commands.push(command);
            self.frame_commands_admitted += 1;
        }
        AudioOpStatus::Ok
    }
}

impl AudioBridge for Audio {
    fn play(
        &mut self,
        bank_id: u8,
        sample_id: u16,
        voice_id: usize,
        volume: u8,
        pan: u8,
        pitch: f64,
        priority: u8,
        loop_mode: LoopMode,
    ) -> AudioOpStatus {
        if voice_id >= SFX_CHANNELS {
            return AudioOpStatus::VoiceInvalid;
        }
        if !pitch.is_finite() || pitch <= 0.0 {
            return AudioOpStatus::ArgRangeInvalid;
        }
        let Some(bank) = self.sound_banks.sound_bank_slot(bank_id as usize) else {
            return AudioOpStatus::BankInvalid;
        };
        let Some(sample) = bank.samples.get(sample_id as usize).cloned() else {
            return AudioOpStatus::SampleNotFound;
        };
        self.enqueue(
            voice_id,
            AudioCommand::Play {
                sample,
                alive: Some(bank.alive.clone()),
                voice_id,
                volume,
                pan,
                pitch,
                priority,
                loop_mode,
            },
        )
    }

    fn play_sample(
        &mut self,
        sample: Arc<Sample>,
        voice_id: usize,
        volume: u8,
        pan: u8,
        pitch: f64,
        priority: u8,
        loop_mode: LoopMode,
    ) -> AudioOpStatus {
        if voice_id >= SFX_CHANNELS {
            return AudioOpStatus::VoiceInvalid;
        }
        if !pitch.is_finite() || pitch <= 0.0 {
            return AudioOpStatus::ArgRangeInvalid;
        }
        self.enqueue(
            voice_id,
            AudioCommand::Play {
                sample,
                alive: None,
                voice_id,
                volume,
                pan,
                pitch,
                priority,
                loop_mode,
            },
        )
    }

    fn music_play(&mut self, group: usize, bank: usize, looping: bool) -> AudioOpStatus {
        if group > 1 {
            return AudioOpStatus::ArgRangeInvalid;
        }
        let Some(bank) = self.sound_banks.music_bank_slot(bank) else {
            return AudioOpStatus::BankInvalid;
        };
        self.enqueue(0, AudioCommand::MusicPlay { group, bank, looping })
    }
    fn control(&mut self, control: AudioControl) -> AudioOpStatus {
        let valid = match control {
            AudioControl::MusicStop { group }
            | AudioControl::MusicPause { group, .. }
            | AudioControl::MusicVolume { group, .. }
            | AudioControl::MusicFade { group, .. } => group < 2,
            AudioControl::Crossfade { source, target, .. } => {
                source < 2 && target < 2 && source != target
            }
            AudioControl::BusVolume { bus, .. } => bus < 3,
            AudioControl::GroupVolume { group, .. } => group < 3,
            AudioControl::SfxSend { voice, .. } => voice < SFX_CHANNELS,
            AudioControl::Effect { group, cutoff_hz, delay_frames, feedback, wet, dry } => {
                group < 3
                    && cutoff_hz <= OUTPUT_SAMPLE_RATE / 2
                    && delay_frames <= 96_000
                    && feedback.is_finite()
                    && feedback.abs() < 1.0
                    && wet.is_finite()
                    && dry.is_finite()
                    && (0.0..=1.0).contains(&wet)
                    && (0.0..=1.0).contains(&dry)
            }
        };
        if !valid {
            return AudioOpStatus::ArgRangeInvalid;
        }
        self.enqueue(0, AudioCommand::Control(control))
    }
    fn stop(&mut self, voice_id: usize) -> AudioOpStatus {
        self.enqueue(voice_id, AudioCommand::Stop { voice_id })
    }
    fn set_volume(&mut self, voice_id: usize, volume: u8) -> AudioOpStatus {
        self.enqueue(voice_id, AudioCommand::SetVolume { voice_id, volume })
    }
    fn set_pan(&mut self, voice_id: usize, pan: u8) -> AudioOpStatus {
        self.enqueue(voice_id, AudioCommand::SetPan { voice_id, pan })
    }
    fn set_pitch(&mut self, voice_id: usize, pitch: f64) -> AudioOpStatus {
        if voice_id >= SFX_CHANNELS {
            return AudioOpStatus::VoiceInvalid;
        }
        if !pitch.is_finite() || pitch <= 0.0 {
            return AudioOpStatus::ArgRangeInvalid;
        }
        self.enqueue(voice_id, AudioCommand::SetPitch { voice_id, pitch })
    }
    fn ready(&self) -> bool {
        self.transport.ready()
    }
    fn begin_frame(&mut self) { /* Staging may already contain debugger steps. */
    }
    fn finish_frame(&mut self) {
        let commands = std::mem::replace(&mut self.commands, self.transport.take_buffer());
        self.transport.publish(commands, false);
        self.frame_commands_admitted = 0;
    }
    fn abort_frame(&mut self) {
        self.commands.clear();
        self.frame_commands_admitted = 0;
    }
    fn lifecycle_ready(&self) -> bool {
        self.transport.lifecycle_ready()
    }
    fn begin_lifecycle(&mut self) {
        self.in_lifecycle = true;
    }
    fn finish_lifecycle(&mut self, success: bool) {
        self.in_lifecycle = false;
        if success {
            // Publish the earlier frame prefix first so a callback stop cannot
            // be undone by an old play on resume. Do not replenish frame quota.
            let mut commands = std::mem::replace(&mut self.commands, self.transport.take_buffer());
            commands.append(&mut self.lifecycle_commands);
            self.transport.publish(commands, true);
        } else {
            self.lifecycle_commands.clear();
            self.abort_frame();
        }
    }
    fn set_session(&mut self, session: Option<u32>) {
        if self.session != session {
            self.reset();
            self.session = session;
        }
    }
    fn reset(&mut self) {
        self.abort_frame();
        self.lifecycle_commands.clear();
        self.in_lifecycle = false;
        self.transport.reset();
    }
    fn set_paused(&mut self, paused: bool) {
        self.transport.set_paused(paused);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory_banks::{MemoryBanks, SoundBankPoolAccess, SoundBankPoolInstaller};
    use prometeu_hal::sound_bank::SoundBank;

    fn sample() -> Arc<Sample> {
        Arc::new(Sample::new(44_100, vec![0, 1, 0, -1]))
    }

    #[test]
    fn play_returns_voice_invalid_for_out_of_range_voice() {
        let banks = Arc::new(MemoryBanks::new());
        let sound_banks = Arc::clone(&banks) as Arc<dyn SoundBankPoolAccess>;
        let mut audio = Audio::new(sound_banks);

        let status = audio.play(0, 0, MAX_CHANNELS, 255, 128, 1.0, 0, LoopMode::Off);

        assert_eq!(status, AudioOpStatus::VoiceInvalid);
        assert!(audio.commands.is_empty());
    }

    #[test]
    fn play_returns_sample_not_found_when_sample_is_missing() {
        let banks = Arc::new(MemoryBanks::new());
        let installer = Arc::clone(&banks) as Arc<dyn SoundBankPoolInstaller>;
        installer.install_sound_bank(0, Arc::new(SoundBank::new(vec![sample()])));
        let sound_banks = Arc::clone(&banks) as Arc<dyn SoundBankPoolAccess>;
        let mut audio = Audio::new(sound_banks);

        let status = audio.play(0, 1, 0, 255, 128, 1.0, 0, LoopMode::Off);

        assert_eq!(status, AudioOpStatus::SampleNotFound);
        assert!(audio.commands.is_empty());
    }

    #[test]
    fn play_sample_returns_voice_invalid_without_side_effects() {
        let banks = Arc::new(MemoryBanks::new());
        let sound_banks = Arc::clone(&banks) as Arc<dyn SoundBankPoolAccess>;
        let mut audio = Audio::new(sound_banks);

        let status = audio.play_sample(sample(), MAX_CHANNELS, 255, 128, 1.0, 0, LoopMode::Off);

        assert_eq!(status, AudioOpStatus::VoiceInvalid);
        assert!(audio.commands.is_empty());
    }
}

#[cfg(test)]
mod control_tests {
    use super::*;
    use crate::MemoryBanks;

    fn audio() -> Audio {
        Audio::new(Arc::new(MemoryBanks::new()))
    }

    #[test]
    fn quota_is_shared_and_rejections_never_publish_partial_effects() {
        let mut audio = audio();
        for _ in 0..MAX_COMMANDS_PER_FRAME - 1 {
            assert_eq!(audio.stop(0), AudioOpStatus::Ok);
        }
        assert_eq!(audio.set_volume(7, 0), AudioOpStatus::Ok);
        assert_eq!(audio.set_pan(0, 255), AudioOpStatus::CommandLimit);
        assert_eq!(audio.set_pitch(16, f64::NAN), AudioOpStatus::VoiceInvalid);
        assert_eq!(audio.set_pitch(0, f64::NAN), AudioOpStatus::ArgRangeInvalid);
        let sample = Arc::new(Sample::new(48_000, vec![1]));
        assert_eq!(
            audio.play_sample(sample.clone(), 0, 255, 0, 1.0, 0, LoopMode::Off),
            AudioOpStatus::CommandLimit
        );
        assert_eq!(Arc::strong_count(&sample), 1);
        assert!(audio.transport.try_take().unwrap().frame.is_none());
        audio.finish_frame();
        assert!(!audio.ready());
        assert_eq!(
            audio.transport.try_take().unwrap().frame.unwrap().len(),
            MAX_COMMANDS_PER_FRAME
        );
        assert!(audio.ready());
        audio.begin_frame();
        assert_eq!(audio.stop(0), AudioOpStatus::Ok);
    }

    #[test]
    fn lifecycle_and_reset_bypass_full_guest_batch_and_release_samples() {
        let mut audio = audio();
        audio.set_session(Some(1));
        let sample = Arc::new(Sample::new(48_000, vec![1]));
        let weak = Arc::downgrade(&sample);
        assert_eq!(audio.play_sample(sample, 0, 255, 0, 1.0, 0, LoopMode::On), AudioOpStatus::Ok);
        for _ in 1..MAX_COMMANDS_PER_FRAME {
            audio.stop(1);
        }
        audio.finish_frame();
        assert!(!audio.ready());
        assert!(audio.lifecycle_ready());
        audio.begin_lifecycle();
        assert_eq!(audio.stop(0), AudioOpStatus::Ok);
        audio.finish_lifecycle(true);
        audio.set_paused(true);
        let delivery = audio.transport.try_take().unwrap();
        assert!(delivery.paused);
        assert_eq!(delivery.frame.as_ref().unwrap().len(), MAX_COMMANDS_PER_FRAME);
        assert!(matches!(
            delivery.lifecycle.as_ref().unwrap()[0],
            AudioCommand::Stop { voice_id: 0 }
        ));
        let old_epoch = delivery.epoch;
        drop(delivery);
        assert!(weak.upgrade().is_none(), "driver must not retain a playback mirror");
        audio.stop(0);
        audio.finish_frame();
        audio.begin_lifecycle();
        audio.stop(1);
        audio.finish_lifecycle(true);
        audio.set_session(Some(2));
        let delivery = audio.transport.try_take().unwrap();
        assert!(delivery.epoch > old_epoch);
        assert!(delivery.frame.is_none() && delivery.lifecycle.is_none());
        assert!(audio.ready());
    }

    #[test]
    fn lifecycle_publishes_prefix_first_and_aborted_batches_are_cancelled() {
        let mut audio = audio();
        audio.set_pan(0, 17);
        audio.begin_lifecycle();
        audio.stop(1);
        audio.finish_lifecycle(true);
        let delivery = audio.transport.try_take().unwrap();
        assert!(delivery.frame.is_none());
        let lifecycle = delivery.lifecycle.unwrap();
        assert!(matches!(lifecycle[0], AudioCommand::SetPan { pan: 17, .. }));
        assert!(matches!(lifecycle[1], AudioCommand::Stop { voice_id: 1 }));
        audio.set_volume(0, 23);
        audio.finish_frame();
        let commands = audio.transport.try_take().unwrap().frame.unwrap();
        assert_eq!(commands.len(), 1);
        assert!(matches!(commands[0], AudioCommand::SetVolume { volume: 23, .. }));
        audio.stop(0);
        audio.abort_frame();
        audio.finish_frame();
        audio.begin_lifecycle();
        audio.stop(1);
        audio.finish_lifecycle(false);
        let delivery = audio.transport.try_take().unwrap();
        assert!(delivery.frame.is_none() && delivery.lifecycle.is_none());
    }
    #[test]
    fn prefix_flush_preserves_quota_and_combined_delivery_is_bounded() {
        let mut audio = audio();
        for _ in 0..MAX_COMMANDS_PER_FRAME {
            assert_eq!(audio.stop(0), AudioOpStatus::Ok);
        }
        audio.begin_lifecycle();
        for _ in 0..MAX_COMMANDS_PER_FRAME {
            assert_eq!(audio.stop(1), AudioOpStatus::Ok);
        }
        assert_eq!(audio.stop(1), AudioOpStatus::CommandLimit);
        audio.finish_lifecycle(true);
        let delivery = audio.transport.try_take().unwrap().lifecycle.unwrap();
        assert_eq!(delivery.len(), 2 * MAX_COMMANDS_PER_FRAME);
        assert!(matches!(delivery[0], AudioCommand::Stop { voice_id: 0 }));
        assert!(matches!(delivery[MAX_COMMANDS_PER_FRAME], AudioCommand::Stop { voice_id: 1 }));
        assert_eq!(audio.stop(0), AudioOpStatus::CommandLimit);
        // Resume and another pause must not replenish the interrupted frame quota.
        for _ in 0..2 {
            audio.begin_lifecycle();
            audio.stop(1);
            audio.finish_lifecycle(true);
            audio.transport.consume_silently();
            assert_eq!(audio.stop(0), AudioOpStatus::CommandLimit);
        }
        audio.finish_frame();
        assert!(audio.transport.try_take().unwrap().frame.is_none());
        assert_eq!(audio.stop(0), AudioOpStatus::Ok);
    }

    #[test]
    fn failed_callback_cancels_unpublished_prefix_and_its_sample_reference() {
        let mut audio = audio();
        let sample = Arc::new(Sample::new(48_000, vec![1]));
        let weak = Arc::downgrade(&sample);
        audio.play_sample(sample, 0, 255, 0, 1.0, 0, LoopMode::On);
        audio.begin_lifecycle();
        audio.stop(0);
        audio.finish_lifecycle(false);
        audio.finish_frame();
        let delivery = audio.transport.try_take().unwrap();
        assert!(delivery.frame.is_none() && delivery.lifecycle.is_none());
        assert!(weak.upgrade().is_none());
    }
}
