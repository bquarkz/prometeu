use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::AudioPlaySample, "audio", "play_sample")
        .args(5)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioPlay, "audio", "play")
        .args(7)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioStop, "audio", "stop")
        .args(1)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetVolume, "audio", "set_volume")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetPan, "audio", "set_pan")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetPitch, "audio", "set_pitch")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicPlay, "music", "play")
        .args(3)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicStop, "music", "stop")
        .args(1)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicPause, "music", "pause")
        .args(1)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicResume, "music", "resume")
        .args(1)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicSetVolume, "music", "set_volume")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicFadeTo, "music", "fade_to")
        .args(4)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::MusicCrossfade, "music", "crossfade")
        .args(4)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetBusVolume, "audio", "set_bus_volume")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetEffect, "audio", "set_effect")
        .args(6)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetSend, "audio", "set_send")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioUnloadBank, "audio", "unload_bank")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
    SyscallRegistryEntry::builder(Syscall::AudioSetGroupVolume, "audio", "set_group_volume")
        .args(2)
        .rets(1)
        .caps(caps::AUDIO)
        .cost(5),
];
