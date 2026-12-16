//! Timing is host wall time for advance_frame; capture and hashing are excluded.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;
fn main() {
    let args: Vec<_> = std::env::args().collect();
    let mut host = HeadlessHost::new();
    host.boot(args[1].clone()).unwrap();
    let mut ready = false;
    for _ in 0..200 {
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
        if host.sprite_metrics().submitted == 512 {
            ready = true;
            break;
        }
    }
    assert!(ready);
    for _ in 0..10 {
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
    }
    for sample in 0..200 {
        let start = Instant::now();
        let result = host.advance_frame().unwrap();
        let ns = start.elapsed().as_nanos();
        assert!(matches!(result, AdvanceFrameOutcome::FrameCompleted { .. }));
        assert_eq!(host.sprite_metrics().submitted, 512);
        println!("{sample},{ns},{}", host.last_frame_telemetry().cycles_used);
    }
}
