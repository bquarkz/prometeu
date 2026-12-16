//! Diagnostic only: report bootstrap outcomes and paused stack without changing budgets.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;
fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert_eq!(args.len(), 3, "usage: scene_phase5_boot_probe BUNDLE EXPECTED_SPRITES");
    let expected: u64 = args[2].parse().unwrap();
    for run in 0..2 {
        let mut host = HeadlessHost::new();
        host.boot(args[1].clone()).unwrap();
        let mut ready = false;
        for frame in 0..200 {
            let start = Instant::now();
            let outcome = host.advance_frame();
            let ns = start.elapsed().as_nanos();
            let t = host.last_frame_telemetry();
            println!(
                "run={run} bootstrap={frame} ns={ns} outcome={outcome:?} cycles={} submitted={} live={} heap={} scene_bytes={}",
                t.cycles_used,
                host.sprite_metrics().submitted,
                t.scene_live_renderers,
                t.heap_used_bytes,
                t.scene_resident_capacity_bytes
            );
            match outcome {
                Ok(AdvanceFrameOutcome::FrameCompleted { .. }) => {
                    if host.sprite_metrics().submitted == expected
                        && t.scene_live_renderers == expected as u32
                    {
                        ready = true;
                        break;
                    }
                }
                other => {
                    println!(
                        "STOP {other:?} state={:?} frames={:?}",
                        host.get_state(),
                        host.active_inspection_frames(0, 12)
                    );
                    break;
                }
            }
        }
        println!("run={run} ready={ready}");
    }
}
