//! Paired full-frame timing; pixel and metrics comparisons occur outside timing.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;
fn step(host: &mut HeadlessHost) -> u128 {
    let t = Instant::now();
    let result = host.advance_frame().expect("advance");
    let ns = t.elapsed().as_nanos();
    assert!(matches!(result, AdvanceFrameOutcome::FrameCompleted { .. }), "{result:?}");
    ns
}
fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert_eq!(args.len(), 3, "walker bundle, resident bundle");
    println!(
        "run,phase,frame,mode,ns,cycles,submitted,visible,admitted,culled,invalid,candidate_overflow,visible_overflow,heap_bytes,resident_bytes"
    );
    for run in 0..1 {
        let mut hosts = [HeadlessHost::new(), HeadlessHost::new()];
        for i in 0..2 {
            hosts[i].boot(args[i + 1].clone()).expect("boot");
        }
        let mut ready = [false; 2];
        for frame in 0..200 {
            for i in [frame % 2, 1 - frame % 2] {
                if ready[i] {
                    continue;
                }
                let ns = step(&mut hosts[i]);
                let m = hosts[i].sprite_metrics();
                let t = hosts[i].last_frame_telemetry();
                println!(
                    "{run},bootstrap,{frame},{},{ns},{},{},{},{},{},{},{},{},{},{}",
                    if i == 0 { "walker" } else { "resident" },
                    t.cycles_used,
                    m.submitted,
                    m.visible,
                    m.admitted,
                    m.culled,
                    m.invalid,
                    m.candidate_overflow,
                    m.visible_overflow,
                    t.heap_used_bytes,
                    t.scene_resident_capacity_bytes
                );
                ready[i] = m.submitted == 512;
            }
            if ready.iter().all(|v| *v) {
                break;
            }
        }
        assert!(ready.iter().all(|v| *v), "both workloads must reach paint");
        for frame in 0..220 {
            for i in [(frame + run) % 2, 1 - (frame + run) % 2] {
                let ns = step(&mut hosts[i]);
                let m = hosts[i].sprite_metrics();
                let t = hosts[i].last_frame_telemetry();
                assert_eq!(m.submitted, 512);
                if frame >= 20 {
                    println!(
                        "{run},steady,{},{},{ns},{},{},{},{},{},{},{},{},{},{}",
                        frame - 20,
                        if i == 0 { "walker" } else { "resident" },
                        t.cycles_used,
                        m.submitted,
                        m.visible,
                        m.admitted,
                        m.culled,
                        m.invalid,
                        m.candidate_overflow,
                        m.visible_overflow,
                        t.heap_used_bytes,
                        t.scene_resident_capacity_bytes
                    );
                }
            }
            assert_eq!(
                hosts[0].sprite_metrics(),
                hosts[1].sprite_metrics(),
                "metrics frame {frame}"
            );
            let a = hosts[0].capture_frame().expect("walker capture").frame;
            let b = hosts[1].capture_frame().expect("resident capture").frame;
            assert!(a.pixels == b.pixels, "pixels frame {frame}");
            assert!(
                a.pixels.iter().any(|pixel| *pixel != a.pixels[0]),
                "frame {frame} must contain visible sprite pixels"
            );
        }
    }
}
