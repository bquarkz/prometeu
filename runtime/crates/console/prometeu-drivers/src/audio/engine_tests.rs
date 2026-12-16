use super::*;
use crate::{Audio, MemoryBanks, SoundBankPoolAccess, SoundBankPoolInstaller};
use prometeu_hal::{AudioBridge, AudioOpStatus, music_bank::AUDIO_PPQ, sound_bank::SoundBank};
fn note(tick: u32, id: u32) -> MusicEvent {
    MusicEvent { tick, kind: 1, a: id, c: 60, d: 255, ..Default::default() }
}
fn bank(events: Vec<MusicEvent>, inst: Instrument, tempo: u32, duration: u32) -> Arc<MusicBank> {
    Arc::new(
        MusicBank::compile(
            "test".into(),
            vec![Arc::new(
                Sample::new(48_000, vec![1024, -2048, 1024, -2048])
                    .with_channels(2)
                    .unwrap()
                    .with_loop(0, 2),
            )],
            vec![inst],
            events,
            AUDIO_PPQ,
            tempo,
            duration,
            None,
            1,
        )
        .unwrap(),
    )
}
fn pair() -> (Arc<MemoryBanks>, Audio, AudioMixer) {
    let banks = Arc::new(MemoryBanks::new());
    (banks.clone(), Audio::new(banks), AudioMixer::new())
}
fn publish(audio: &mut Audio, mixer: &mut AudioMixer) {
    audio.finish_frame();
    mixer.apply_delivery(audio.transport().try_take().unwrap());
}
fn install(banks: &MemoryBanks, slot: usize, events: Vec<MusicEvent>) {
    banks.install_music_bank(
        slot,
        bank(events, Instrument { looping: true, ..Default::default() }, 20_000, 100_000),
    );
}
#[test]
fn thirty_two_stereo_voices_have_fixed_group_ownership_and_safe_clipping() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, (0..12).map(|n| note(0, n)).collect());
    assert_eq!(audio.music_play(0, 0, true), AudioOpStatus::Ok);
    assert_eq!(audio.music_play(1, 0, true), AudioOpStatus::Ok);
    let sample = Arc::new(Sample::new(48_000, vec![1024, -2048]));
    // Stereo uses one cursor/slot; no channel consumes a second voice.
    let sample = Arc::new(
        Sample::new(48_000, sample.data.clone()).with_channels(2).unwrap().with_loop(0, 1),
    );
    for i in 0..8 {
        assert_eq!(
            audio.play_sample(sample.clone(), i, 255, 128, 1.0, 0, LoopMode::On),
            AudioOpStatus::Ok
        );
    }
    assert_eq!(audio.stop(8), AudioOpStatus::VoiceInvalid);
    publish(&mut audio, &mut mixer);
    let mut pcm = [0.0; 2];
    mixer.mix(&mut pcm);
    assert_eq!(mixer.voices.iter().filter(|v| v.active).count(), 32);
    assert_eq!(mixer.diagnostics.maximum_voices, 32);
    assert_eq!(pcm, [1.0, -1.0]);
    audio.control(AudioControl::MusicStop { group: 0 });
    publish(&mut audio, &mut mixer);
    assert!(mixer.voices[..12].iter().all(|v| !v.active));
    assert!(mixer.voices[12..].iter().all(|v| v.active));
    for i in 0..8 {
        audio.stop(i);
    }
    publish(&mut audio, &mut mixer);
    assert!(mixer.voices[12..24].iter().all(|v| v.active));
}
#[test]
fn audio_time_does_not_wait_for_frame_sync_and_buffer_partition_is_invariant() {
    let (banks, mut audio, mut a) = pair();
    install(&banks, 0, vec![note(17, 1)]);
    audio.music_play(0, 0, false);
    publish(&mut audio, &mut a);
    let mut b = AudioMixer::new();
    let resident = banks.music_bank_slot(0).unwrap();
    b.process_command(
        AudioCommand::MusicPlay { group: 0, bank: resident, looping: false },
        &mut Packet::new(),
    );
    let mut whole = vec![0.0; 4000];
    a.mix(&mut whole);
    let mut pieces = vec![0.0; 4000];
    for piece in pieces.chunks_mut(14) {
        b.mix(piece);
    }
    assert_eq!(whole, pieces);
    assert!(whole[..34].iter().all(|&v| v == 0.0));
    assert_ne!(whole[34], 0.0);
    assert_eq!(a.groups[0].frame, 2000);
}
#[test]
fn fractional_tempo_changes_and_loop_remainder_have_no_cumulative_drift() {
    let events = vec![MusicEvent { tick: 2, kind: 3, a: 30_001, ..Default::default() }, note(3, 1)];
    let music = bank(events, Instrument::default(), 20_001, 5);
    assert_eq!(music.events[1].time, 2 * 20_001u128 * 48_000 + 30_001u128 * 48_000);
    let mut mixer = AudioMixer::new();
    let end = music.end_time;
    let den = music.denominator;
    mixer.process_command(
        AudioCommand::MusicPlay { group: 0, bank: music, looping: true },
        &mut Packet::new(),
    );
    let n = 100_000;
    mixer.mix(&mut vec![0.0; n * 2]);
    // The first event of a loop is evaluated before the rendered frame.
    assert_eq!(mixer.groups[0].iteration, ((n - 1) as u128 * den / end) as u64);
    assert_eq!(mixer.groups[0].time, n as u128 * den - mixer.groups[0].iteration as u128 * end);
}
#[test]
fn music_allocator_uses_free_then_release_then_oldest_and_stale_off_does_not_stop_reuse() {
    let (banks, mut audio, mut mixer) = pair();
    let mut events: Vec<_> = (0..12).map(|n| note(0, n)).collect();
    events.push(MusicEvent { tick: 1, kind: 2, a: 3, ..Default::default() });
    events.push(note(2, 12));
    events.push(MusicEvent { tick: 3, kind: 2, a: 3, ..Default::default() });
    events.push(note(4, 13));
    banks.install_music_bank(
        0,
        bank(
            events,
            Instrument { looping: true, release_us: 1_000_000, ..Default::default() },
            20_000,
            1000,
        ),
    );
    audio.music_play(0, 0, false);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 10]);
    assert_eq!(mixer.states[3].note_id, 12);
    assert_eq!(mixer.states[0].note_id, 13);
    assert!(mixer.states[3].release_age.is_none());
}
#[test]
fn envelopes_have_exact_endpoints_and_note_off_releases() {
    let mut state = VoiceState {
        inst: Instrument {
            attack_us: 1000,
            decay_us: 1000,
            sustain: 32768,
            release_us: 1000,
            curve: 0,
            ..Default::default()
        },
        ..Default::default()
    };
    let mut mixer = AudioMixer::new();
    for (age, value) in [(0, 0.0), (24, 0.5), (48, 1.0), (96, 32768.0 / 65535.0)] {
        state.age = age;
        assert!((envelope(&state, &mixer.exponential) - value).abs() < 1e-12);
    }
    state.release_age = Some(96);
    state.release_level = 0.5;
    for (age, value) in [(96, 0.5), (120, 0.25), (144, 0.0)] {
        state.age = age;
        assert!((envelope(&state, &mixer.exponential) - value).abs() < 1e-12);
    }
    for i in 0..10_000 {
        let x = i as f64 / 10_000.0;
        state.inst.curve = 1;
        state.inst.release_us = 1_000_000;
        state.release_age = Some(0);
        state.release_level = 1.0;
        state.age = (x * 48_000.0) as u64;
        let x = state.age as f64 / 48_000.0;
        let expected = ((-6.0 * x).exp() - (-6.0f64).exp()) / (1.0 - (-6.0f64).exp());
        assert!((envelope(&state, &mixer.exponential) - expected).abs() < 1e-4);
    }
    let music = bank(
        vec![note(0, 1), MusicEvent { tick: 2, kind: 2, a: 1, ..Default::default() }],
        Instrument { looping: true, release_us: 1000, ..Default::default() },
        20_000,
        1000,
    );
    mixer.process_command(
        AudioCommand::MusicPlay { group: 0, bank: music, looping: false },
        &mut Packet::new(),
    );
    mixer.mix(&mut [0.0; 8]);
    assert!(mixer.voices[0].active);
    mixer.mix(&mut [0.0; 100]);
    assert!(!mixer.voices[0].active);
}
#[test]
fn legato_retains_cursor_and_envelope_only_for_same_zone() {
    let (banks, mut audio, mut mixer) = pair();
    let mut legato = note(1, 2);
    legato.flags = 1;
    legato.c = 72;
    legato.duration_frames = 10;
    legato.curve = 1;
    install(&banks, 0, vec![note(0, 1), legato]);
    audio.music_play(0, 0, false);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 8]);
    assert_eq!(mixer.voices[..12].iter().filter(|v| v.active).count(), 1);
    assert_eq!(mixer.states[0].age, 4);
    assert!((mixer.states[0].cached_cents - 124.8).abs() < 1e-10);
    assert_eq!(mixer.states[0].note_id, 2);
    assert_eq!(mixer.states[0].glide.to, 1200.0);
}
#[test]
fn pause_freezes_sequence_envelopes_fade_and_effect_timeline() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, vec![note(0, 1)]);
    audio.music_play(0, 0, true);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 6]);
    audio.control(AudioControl::MusicPause { group: 0, paused: true });
    publish(&mut audio, &mut mixer);
    let before = (mixer.groups[0].time, mixer.states[0].age, mixer.effects[0].write);
    let mut pcm = [1.0; 200];
    mixer.mix(&mut pcm);
    assert_eq!(pcm, [0.0; 200]);
    assert_eq!(before, (mixer.groups[0].time, mixer.states[0].age, mixer.effects[0].write));
    audio.control(AudioControl::MusicPause { group: 0, paused: false });
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 2]);
    assert_eq!(mixer.states[0].age, before.1 + 1);
}
#[test]
fn crossfade_stops_outgoing_group_and_target_keeps_its_sequence() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, vec![note(0, 1)]);
    audio.music_play(0, 0, true);
    audio.music_play(1, 0, true);
    audio.control(AudioControl::MusicVolume { group: 1, gain: 0 });
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 10]);
    audio.control(AudioControl::Crossfade { source: 0, target: 1, frames: 10, smooth: true });
    publish(&mut audio, &mut mixer);
    mixer.fill_buffer(&mut [0.0; 20]);
    assert!(mixer.groups[0].bank.is_none());
    assert_eq!(mixer.groups[1].frame, 15);
    assert_eq!(mixer.groups[1].gain.at(15), 1.0);
    assert!(mixer.voices[12].active);
}
#[test]
fn shared_delay_has_selective_sends_and_sfx_tails_survive_unload() {
    let (banks, mut audio, mut mixer) = pair();
    banks.install_sound_bank(
        0,
        Arc::new(SoundBank::new(vec![Arc::new(Sample::new(48_000, vec![16384]))])),
    );
    audio.control(AudioControl::Effect {
        group: 2,
        cutoff_hz: 0,
        delay_frames: 2,
        feedback: 0.5,
        wet: 1.0,
        dry: 0.0,
    });
    audio.play(0, 0, 0, 255, 0, 1.0, 0, LoopMode::Off);
    audio.control(AudioControl::SfxSend { voice: 0, gain: 255 });
    publish(&mut audio, &mut mixer);
    let mut first = [0.0; 2];
    mixer.mix(&mut first);
    assert_eq!(first, [0.0; 2]);
    banks.unload_audio_bank(false, 0);
    let mut tail = [0.0; 8];
    mixer.fill_buffer(&mut tail);
    assert_eq!(tail, [0.0, 0.0, 0.5, 0.0, 0.0, 0.0, 0.25, 0.0]);
}
#[test]
fn replacing_or_unloading_bank_invalidates_queued_play_and_only_its_resident_instance() {
    let (banks, mut audio, mut mixer) = pair();
    let source = Arc::new(SoundBank::new(vec![Arc::new(Sample::new(48_000, vec![16384; 4]))]));
    banks.install_sound_bank(0, source.clone());
    banks.install_sound_bank(1, source);
    audio.play(0, 0, 0, 255, 0, 1.0, 0, LoopMode::On);
    audio.play(1, 0, 1, 255, 0, 1.0, 0, LoopMode::On);
    audio.finish_frame();
    banks.unload_audio_bank(false, 0);
    mixer.apply_delivery(audio.transport().try_take().unwrap());
    assert!(!mixer.voices[24].active);
    assert!(mixer.voices[25].active);
    install(&banks, 0, vec![note(0, 1)]);
    audio.music_play(0, 0, true);
    audio.music_play(1, 0, true);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 2]);
    banks.unload_audio_bank(true, 0);
    mixer.fill_buffer(&mut [0.0; 2]);
    assert!(mixer.voices[..24].iter().all(|v| !v.active));
    assert!(mixer.groups.iter().all(|g| g.bank.is_none()));
    assert!(mixer.voices[25].active);
}

#[test]
fn stealing_respects_release_order_and_serialized_onsets_within_one_frame() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, (0..14).map(|n| note(0, n)).collect());
    audio.music_play(0, 0, false);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 2]);
    assert_eq!(mixer.states[0].note_id, 12);
    assert_eq!(mixer.states[1].note_id, 13);
    let mut events: Vec<_> = (0..12).map(|n| note(0, n)).collect();
    events.push(MusicEvent { tick: 1, kind: 2, a: 4, ..Default::default() });
    events.push(MusicEvent { tick: 2, kind: 2, a: 2, ..Default::default() });
    events.push(note(3, 20));
    banks.install_music_bank(
        0,
        bank(
            events,
            Instrument { looping: true, release_us: 1_000_000, ..Default::default() },
            20000,
            1000,
        ),
    );
    audio.music_play(0, 0, false);
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 8]);
    assert_eq!(mixer.states[4].note_id, 20);
    assert!(mixer.states[2].release_age.is_some());
}
#[test]
fn incompatible_legato_retriggers_the_same_voice_with_no_hidden_polyphony() {
    let sample = Arc::new(Sample::new(48000, vec![1000; 8]).with_loop(0, 8));
    let mut legato = note(2, 2);
    legato.flags = 1;
    legato.c = 72;
    let music = MusicBank::compile(
        "zones".into(),
        vec![sample.clone(), sample],
        vec![
            Instrument { low: 0, high: 63, looping: true, ..Default::default() },
            Instrument { low: 64, high: 127, sample: 1, looping: true, ..Default::default() },
        ],
        vec![note(0, 1), legato],
        960,
        20000,
        1000,
        None,
        1,
    )
    .unwrap();
    let mut mixer = AudioMixer::new();
    mixer.process_command(
        AudioCommand::MusicPlay { group: 0, bank: Arc::new(music), looping: false },
        &mut Packet::new(),
    );
    mixer.mix(&mut [0.0; 6]);
    assert_eq!(mixer.voices[..12].iter().filter(|v| v.active).count(), 1);
    assert_eq!(mixer.states[0].age, 1);
    assert_eq!(mixer.states[0].zone, 1);
    assert_eq!(mixer.states[0].note_id, 2);
}
#[test]
fn parameter_ramps_lfos_and_send_override_use_the_current_audio_value() {
    let mut send = SendRamp::default();
    assert_eq!(send.at(0, 0.8), 0.8);
    send.set(0.0, 0, 100, false);
    assert_eq!(send.at(50, 0.8), 0.4);
    send.set(1.0, 50, 100, false);
    assert_eq!(send.at(50, 0.8), 0.4);
    assert!((send.at(100, 0.8) - 0.7).abs() < 1e-12);
    assert_eq!(send.at(150, 0.8), 1.0);
    let events = vec![
        note(0, 1),
        MusicEvent { kind: 4, c: 0, duration_frames: 480, ..Default::default() },
        MusicEvent { kind: 5, c: 255, duration_frames: 480, ..Default::default() },
        MusicEvent { kind: 6, c: 1200, duration_frames: 480, ..Default::default() },
        MusicEvent { kind: 7, a: 100000, c: 1200, ..Default::default() },
        MusicEvent { kind: 8, a: 100000, c: 65535, ..Default::default() },
    ];
    let mut mixer = AudioMixer::new();
    mixer.process_command(
        AudioCommand::MusicPlay {
            group: 0,
            bank: bank(events, Instrument { looping: true, ..Default::default() }, 20000, 1000),
            looping: false,
        },
        &mut Packet::new(),
    );
    let mut pcm = [0.0; 962];
    mixer.mix(&mut pcm);
    assert_eq!(&pcm[..2], &[1.0 / 64.0, -1.0 / 32.0]);
    assert!(pcm[240].abs() < 1e-8 && pcm[241].abs() < 1e-8);
    assert_eq!(&pcm[960..], &[0.0, 0.0]);
    assert!(mixer.voices[0].active);
    assert_eq!(mixer.groups[0].tracks[0].gain.at(240), 0.5);
    assert_eq!(mixer.groups[0].tracks[0].pan.at(240), 191.5);
    assert_eq!(mixer.groups[0].tracks[0].pitch.at(240), 600.0);
    let mut ramp = Ramp::constant(0.0);
    ramp.set(1.0, 0, 100, true);
    assert_eq!(ramp.at(0), 0.0);
    assert_eq!(ramp.at(50), 0.5);
    assert_eq!(ramp.at(100), 1.0);
    let endpoint = 1.0 / 65535.0;
    ramp.set(endpoint, 100, 100, false);
    assert_eq!(ramp.at(200), endpoint);
    assert_eq!(ramp.at(1000), endpoint);
}
#[test]
fn music_sfx_and_master_gains_remain_independent_of_group_gain() {
    let (_, mut audio, mut mixer) = pair();
    audio.play_sample(
        Arc::new(Sample::new(48000, vec![16384; 4])),
        0,
        255,
        0,
        1.0,
        0,
        LoopMode::On,
    );
    audio.control(AudioControl::GroupVolume { group: 2, gain: 128 });
    audio.control(AudioControl::BusVolume { bus: 1, gain: 128 });
    audio.control(AudioControl::BusVolume { bus: 2, gain: 128 });
    publish(&mut audio, &mut mixer);
    let mut pcm = [0.0; 2];
    mixer.mix(&mut pcm);
    assert!((pcm[0] - 0.5 * (128.0f32 / 255.0).powi(3)).abs() < 1e-7);
    assert_eq!(pcm[1], 0.0);
}
#[test]
fn invalidating_one_music_slot_clears_only_its_effect_history() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, vec![note(0, 1)]);
    install(&banks, 1, vec![note(0, 1)]);
    audio.music_play(0, 0, true);
    audio.music_play(1, 1, true);
    for group in 0..2 {
        audio.control(AudioControl::Effect {
            group,
            cutoff_hz: 6000,
            delay_frames: 48,
            feedback: 0.5,
            wet: 0.3,
            dry: 0.7,
        });
    }
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 100]);
    banks.unload_audio_bank(true, 0);
    mixer.retire_inactive(&mut Packet::new());
    assert_eq!(mixer.effects[0].history, 0);
    assert_eq!(mixer.effects[1].history, 50);
    assert!(mixer.voices[12].active);
}
#[test]
fn crossfade_with_absent_target_does_not_silence_the_active_source() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, vec![note(0, 1)]);
    audio.music_play(0, 0, true);
    audio.control(AudioControl::Crossfade { source: 0, target: 1, frames: 0, smooth: false });
    publish(&mut audio, &mut mixer);
    mixer.mix(&mut [0.0; 2]);
    assert!(mixer.groups[0].active);
    assert_eq!(mixer.groups[0].gain.at(1), 1.0);
}
#[test]
fn resident_memory_diagnostics_deduplicate_shared_pcm_across_all_slots() {
    let banks = MemoryBanks::new();
    let sample = Arc::new(Sample::new(48000, vec![1, 2, 3, 4]));
    let source = Arc::new(SoundBank::new(vec![sample]));
    for slot in 0..16 {
        banks.install_sound_bank(slot, source.clone());
        banks.install_music_bank(slot, bank(vec![note(0, 1)], Instrument::default(), 20000, 1000));
    }
    let snapshot = banks.audio_memory();
    assert_eq!(snapshot.banks.len(), 32);
    assert_eq!(snapshot.unique_pcm_bytes, 8 + 16 * 8);
    assert!(snapshot.metadata_bytes > 0);
    assert_eq!(
        snapshot.total_accounted_bytes,
        snapshot.allocated_pcm_bytes + snapshot.metadata_bytes
    );
}
#[test]
fn group_configuration_survives_play_stop_and_replacement_but_not_session_reset() {
    let (banks, mut audio, mut mixer) = pair();
    install(&banks, 0, vec![note(0, 1)]);
    audio.control(AudioControl::MusicVolume { group: 0, gain: 0 });
    audio.music_play(0, 0, true);
    publish(&mut audio, &mut mixer);
    let mut pcm = [1.0; 2];
    mixer.mix(&mut pcm);
    assert_eq!(pcm, [0.0; 2]);
    assert_eq!(mixer.groups[0].gain.at(0), 0.0);
    audio.control(AudioControl::Effect {
        group: 0,
        cutoff_hz: 1000,
        delay_frames: 48,
        feedback: 0.5,
        wet: 0.5,
        dry: 0.5,
    });
    audio.control(AudioControl::MusicStop { group: 0 });
    audio.music_play(0, 0, true);
    publish(&mut audio, &mut mixer);
    assert_eq!(mixer.groups[0].gain.at(0), 0.0);
    assert_eq!(mixer.effects[0].frames, 48);
    audio.reset();
    mixer.apply_delivery(audio.transport().try_take().unwrap());
    assert_eq!(mixer.groups[0].gain.at(0), 1.0);
    assert_eq!(mixer.effects[0].frames, 0);
    assert_eq!(mixer.effects[0].coefficient, 1.0);
    assert_eq!(mixer.effects[0].wet, 0.0);
    assert_eq!(mixer.effects[0].dry, 1.0);
}
