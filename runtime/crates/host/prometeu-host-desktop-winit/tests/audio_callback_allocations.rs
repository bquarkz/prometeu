use prometeu_drivers::{Audio, MemoryBanks};
use prometeu_hal::{AudioBridge, LoopMode, sample::Sample};
use prometeu_host_desktop_winit::audio::AudioCallback;
use std::alloc::{GlobalAlloc, Layout, System};
use std::cell::Cell;
use std::sync::Arc;

thread_local! {
    static COUNTS: Cell<Option<(usize, usize)>> = const { Cell::new(None) };
}
struct Counter;
fn count(alloc: usize, free: usize) {
    let _ = COUNTS.try_with(|c| {
        if let Some((a, d)) = c.get() {
            c.set(Some((a + alloc, d + free)));
        }
    });
}
unsafe impl GlobalAlloc for Counter {
    unsafe fn alloc(&self, l: Layout) -> *mut u8 {
        count(1, 0);
        unsafe { System.alloc(l) }
    }
    unsafe fn alloc_zeroed(&self, l: Layout) -> *mut u8 {
        count(1, 0);
        unsafe { System.alloc_zeroed(l) }
    }
    unsafe fn dealloc(&self, p: *mut u8, l: Layout) {
        count(0, 1);
        unsafe { System.dealloc(p, l) }
    }
    unsafe fn realloc(&self, p: *mut u8, l: Layout, n: usize) -> *mut u8 {
        count(1, 1);
        unsafe { System.realloc(p, l, n) }
    }
}
#[global_allocator]
static ALLOCATOR: Counter = Counter;

fn measured(f: impl FnOnce()) -> (usize, usize) {
    COUNTS.with(|c| c.set(Some((0, 0))));
    f();
    COUNTS.with(|c| c.replace(None).unwrap())
}

fn play(audio: &mut Audio, voice: usize, looping: bool) -> std::sync::Weak<Sample> {
    let sample = Arc::new(Sample::new(48000, vec![1000; 4]));
    let weak = Arc::downgrade(&sample);
    assert_eq!(
        audio.play_sample(
            sample,
            voice,
            255,
            0,
            1.0,
            0,
            if looping { LoopMode::On } else { LoopMode::Off }
        ),
        prometeu_hal::AudioOpStatus::Ok
    );
    weak
}
fn render(callback: &mut AudioCallback, audio: &Audio, pcm: &mut [f32], label: &str) {
    let counts = measured(|| callback.render(&audio.transport(), pcm));
    println!("{label}: {counts:?}");
    assert_eq!(counts, (0, 0), "{label}");
}

#[test]
fn callback_owners_do_not_use_allocator() {
    let mut audio = Audio::new(Arc::new(MemoryBanks::new()));
    let (mut callback, mut reclaimer) = AudioCallback::new();
    let mut pcm = [0.0; 32];
    let weak = play(&mut audio, 0, false);
    audio.finish_frame();
    render(&mut callback, &audio, &mut pcm, "natural_completion_and_batch");
    assert!(weak.upgrade().is_some(), "owner must await service");
    reclaimer.service(&audio.transport());
    assert!(weak.upgrade().is_none());
    for _ in 0..8 {
        play(&mut audio, 0, true);
        audio.stop(0);
        let replacement = play(&mut audio, 0, true);
        audio.finish_frame();
        render(&mut callback, &audio, &mut pcm, "replacement_stop_fifo");
        assert!(pcm.iter().step_by(2).all(|&v| v == 1000.0 / 32768.0));
        reclaimer.service(&audio.transport());
        audio.set_paused(true);
        render(&mut callback, &audio, &mut pcm, "pause");
        assert!(pcm.iter().all(|&v| v == 0.0));
        reclaimer.service(&audio.transport());
        audio.reset();
        render(&mut callback, &audio, &mut pcm, "epoch_reset");
        assert!(replacement.upgrade().is_some());
        reclaimer.service(&audio.transport());
        assert!(replacement.upgrade().is_none());
    }
    audio.stop(0);
    audio.finish_frame();
    render(&mut callback, &audio, &mut pcm, "control_batch");
}

#[test]
fn stalled_service_bounds_retention_and_recovers_pending_delivery() {
    let mut audio = Audio::new(Arc::new(MemoryBanks::new()));
    let (mut callback, mut reclaimer) = AudioCallback::new();
    let owners: Vec<_> = (0..8).map(|voice| play(&mut audio, voice, false)).collect();
    audio.finish_frame();
    // Keep all voices playing until both packets have been returned.
    render(&mut callback, &audio, &mut [], "start_16");
    render(&mut callback, &audio, &mut [], "exhaust_pool");
    let mut pcm = [0.0; 32];
    render(&mut callback, &audio, &mut pcm, "finish_16_without_packet");
    assert!(owners.iter().all(|owner| owner.upgrade().is_some()));
    let next = play(&mut audio, 0, true);
    audio.finish_frame();
    for _ in 0..10 {
        render(&mut callback, &audio, &mut pcm, "starved_silent_pending");
        assert!(!audio.ready());
        assert!(pcm.iter().all(|&v| v == 0.0));
    }
    reclaimer.service(&audio.transport());
    render(&mut callback, &audio, &mut pcm, "recover");
    assert!(audio.ready());
    reclaimer.service(&audio.transport());
    assert!(owners.iter().all(|owner| owner.upgrade().is_none()));
    assert!(next.upgrade().is_some());
    drop(callback); // Teardown belongs to the service/main thread.
    drop(reclaimer);
    assert!(next.upgrade().is_none());
}

#[test]
fn full_frame_and_combined_lifecycle_fit_one_packet() {
    let mut audio = Audio::new(Arc::new(MemoryBanks::new()));
    let (mut callback, mut reclaimer) = AudioCallback::new();
    let mut owners = Vec::new();
    for voice in 0..8 {
        owners.push(play(&mut audio, voice, false));
    }
    audio.finish_frame();
    render(&mut callback, &audio, &mut [], "initial_16");
    reclaimer.service(&audio.transport());
    // The published frame, interrupted next-frame prefix and lifecycle each
    // admit 1024 commands. Every command replaces an owner on the same voice.
    for _ in 0..1024 {
        owners.push(play(&mut audio, 0, false));
    }
    audio.finish_frame();
    for _ in 0..1024 {
        owners.push(play(&mut audio, 0, false));
    }
    audio.begin_lifecycle();
    for _ in 0..1024 {
        owners.push(play(&mut audio, 0, false));
    }
    audio.finish_lifecycle(true);
    let mut pcm = [0.0; 32];
    render(&mut callback, &audio, &mut pcm, "3072_commands_plus_completion");
    reclaimer.service(&audio.transport());
    assert!(owners.iter().skip(8).all(|owner| owner.upgrade().is_none()));
    audio.reset();
    render(&mut callback, &audio, &mut pcm, "reset_remaining_voices");
    reclaimer.service(&audio.transport());
    assert!(owners.iter().all(|owner| owner.upgrade().is_none()));
}

/// Physical observations, deliberately excluded from ordinary CI. The pressure
/// fixture reads the checked-in asset pack and writes a temporary host save;
/// it does not certify asset decoding or guest memcard scheduling.


#[test]
fn unloaded_banks_empty_samples_and_controls_reclaim_on_service() {
    use prometeu_drivers::SoundBankPoolInstaller;
    use prometeu_hal::sound_bank::SoundBank;
    let banks = Arc::new(MemoryBanks::new());
    let sample = Arc::new(Sample::new(48000, vec![1000; 16]));
    let weak = Arc::downgrade(&sample);
    banks.install_sound_bank(0, Arc::new(SoundBank::new(vec![sample])));
    let mut audio = Audio::new(banks.clone());
    let (mut callback, mut reclaimer) = AudioCallback::new();
    audio.play(0, 0, 0, 255, 0, 1.0, 0, LoopMode::On);
    audio.finish_frame();
    banks.clear_sound_banks();
    let mut pcm = [0.0; 16];
    render(&mut callback, &audio, &mut pcm, "unloaded_bank");
    assert!(weak.upgrade().is_some());
    reclaimer.service(&audio.transport());
    audio.set_volume(0, 127);
    audio.set_pan(0, 255);
    audio.set_pitch(0, 0.5);
    audio.stop(0);
    let empty = Arc::new(Sample::new(48000, vec![]));
    let weak_empty = Arc::downgrade(&empty);
    audio.play_sample(empty, 1, 255, 0, 1.0, 0, LoopMode::Off);
    audio.finish_frame();
    render(&mut callback, &audio, &mut pcm, "controls_stop_empty");
    assert!(pcm.iter().all(|&sample| sample == 0.0));
    assert!(weak.upgrade().is_none() && weak_empty.upgrade().is_some());
    reclaimer.service(&audio.transport());
    assert!(weak.upgrade().is_none() && weak_empty.upgrade().is_none());
}

fn music_fixture() -> Arc<prometeu_hal::music_bank::MusicBank> {
    use prometeu_hal::music_bank::{Instrument, MusicBank, MusicEvent};
    let sample =
        Arc::new(Sample::new(48000, vec![1000, -1500]).with_channels(2).unwrap().with_loop(0, 1));
    let mut events: Vec<_> = (0..12)
        .map(|id| MusicEvent { kind: 1, a: id, c: 60, d: 255, ..Default::default() })
        .collect();
    // Every frame replaces a voice while envelopes and modulation keep running.
    for tick in 1..500 {
        events.push(MusicEvent {
            tick,
            kind: 1,
            a: 12 + tick,
            c: 60 + (tick % 12) as i32,
            d: 180,
            ..Default::default()
        });
    }
    Arc::new(
        MusicBank::compile(
            "rt".into(),
            vec![sample],
            vec![Instrument {
                looping: true,
                attack_us: 100,
                release_us: 1000,
                vibrato_millihz: 6000,
                vibrato_cents: 20,
                tremolo_millihz: 4000,
                tremolo_depth: 1000,
                send: 32768,
                ..Default::default()
            }],
            events,
            960,
            20_000,
            1000,
            None,
            1,
        )
        .unwrap(),
    )
}
#[test]
fn thirty_two_stereo_voices_sequences_dsp_and_bank_retirement_never_call_allocator() {
    use prometeu_drivers::SoundBankPoolInstaller;
    use prometeu_hal::audio_bridge::AudioControl;
    let banks = Arc::new(MemoryBanks::new());
    let mut audio = Audio::new(banks.clone());
    banks.install_music_bank(0, music_fixture());
    audio.music_play(0, 0, true);
    audio.music_play(1, 0, true);
    for voice in 0..8 {
        let sample =
            Arc::new(Sample::new(48000, vec![500, -500]).with_channels(2).unwrap().with_loop(0, 1));
        audio.play_sample(sample, voice, 255, 128, 1.0, 0, LoopMode::On);
    }
    for group in 0..3 {
        audio.control(AudioControl::Effect {
            group,
            cutoff_hz: 6000,
            delay_frames: 48,
            feedback: 0.5,
            wet: 0.3,
            dry: 0.7,
        });
    }
    audio.finish_frame();
    let (mut callback, mut reclaimer) = AudioCallback::new();
    let mut pcm = [0.0; 512];
    render(&mut callback, &audio, &mut pcm, "32_stereo_sequencers_adsr_modulation_dsp");
    assert_eq!(callback.diagnostics().maximum_voices, 32);
    reclaimer.service(&audio.transport());
    for _ in 0..20 {
        banks.install_music_bank(0, music_fixture());
        audio.music_play(0, 0, true);
        audio.music_play(1, 0, true);
        audio.control(AudioControl::Crossfade { source: 0, target: 1, frames: 48, smooth: true });
        audio.finish_frame();
        render(&mut callback, &audio, &mut pcm, "32_bank_replacement_and_crossfade");
        reclaimer.service(&audio.transport());
    }
    // Exhaust both packets, then invalidate banks and keep processing safely.
    render(&mut callback, &audio, &mut pcm, "pool_first");
    render(&mut callback, &audio, &mut pcm, "pool_second");
    banks.unload_audio_bank(true, 0);
    for _ in 0..10 {
        render(&mut callback, &audio, &mut pcm, "music_invalidated_without_packet");
    }
    reclaimer.service(&audio.transport());
    render(&mut callback, &audio, &mut pcm, "retire_after_starvation");
    reclaimer.service(&audio.transport());
}
