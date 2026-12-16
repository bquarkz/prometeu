//! Paired managed-renderer experiment. Frame capture/comparison is outside timing.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;

fn advance(host: &mut HeadlessHost, run: usize, phase: &str, frame: usize, mode: &str) -> u128 {
    let start = Instant::now();
    let outcome = host.advance_frame().expect("advance failed");
    let ns = start.elapsed().as_nanos();
    assert!(
        matches!(outcome, AdvanceFrameOutcome::FrameCompleted { .. }),
        "{mode} {phase} {frame}: {outcome:?}, {:?}",
        host.get_state()
    );
    let m = host.sprite_metrics();
    let count = host.last_scene_renderer_count();
    let bytes = host.last_scene_metrics().3;
    println!(
        "sample,{run},{phase},{frame},{mode},{ns},{},{},{},{},{},{},{},{},{count},{bytes}",
        host.last_frame_cycles(),
        m.submitted,
        m.visible,
        m.admitted,
        m.culled,
        m.invalid,
        m.candidate_overflow,
        m.visible_overflow
    );
    ns
}

fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert!(args.len() == 4, "usage: renderer_paired_measure LEGACY NATIVE EXPECTED_SPRITES");
    let expected: u64 = args[3].parse().unwrap();
    println!(
        "kind,run,phase,frame,mode,ns,cycles,submitted,visible,admitted,culled,invalid,candidate_overflow,visible_overflow,native_renderers,resident_capacity_bytes"
    );
    for run in 0..2 {
        let mut hosts = [HeadlessHost::new(), HeadlessHost::new()];
        for i in 0..2 {
            let start = Instant::now();
            hosts[i].boot(args[i + 1].clone()).expect("boot");
            println!(
                "boot,{run},{},{}",
                if i == 0 { "legacy" } else { "native" },
                start.elapsed().as_nanos()
            );
        }
        let mut ready = [false; 2];
        for frame in 0..200 {
            for i in [frame % 2, 1 - frame % 2] {
                if ready[i] {
                    continue;
                }
                advance(
                    &mut hosts[i],
                    run,
                    "bootstrap",
                    frame,
                    if i == 0 { "legacy" } else { "native" },
                );
                let metrics = hosts[i].sprite_metrics();
                ready[i] = metrics.submitted == expected
                    && (i == 0 || hosts[i].last_scene_renderer_count() == expected as u32);
            }
            if ready.iter().all(|v| *v) {
                break;
            }
        }
        assert!(ready.iter().all(|v| *v), "fixtures did not become ready: {ready:?}");
        for frame in 0..220 {
            let phase = if frame < 20 { "warmup" } else { "sample" };
            for i in [frame % 2, 1 - frame % 2] {
                advance(&mut hosts[i], run, phase, frame, if i == 0 { "legacy" } else { "native" });
            }
            let a = hosts[0].sprite_metrics();
            let b = hosts[1].sprite_metrics();
            assert_eq!(a, b, "metrics run={run} frame={frame}");
            assert_eq!(a.submitted, expected);
            assert_eq!(a.invalid + a.candidate_overflow + a.visible_overflow, 0);
            assert_eq!(hosts[0].last_scene_renderer_count(), expected as u32);
            assert_eq!(hosts[1].last_scene_renderer_count(), expected as u32);
            let a = hosts[0].capture_frame().unwrap().frame;
            let b = hosts[1].capture_frame().unwrap().frame;
            assert_eq!((a.width, a.height, a.stride_pixels), (b.width, b.height, b.stride_pixels));
            assert!(a.pixels == b.pixels, "framebuffer differs run={run} frame={frame}");
        }
    }
}
