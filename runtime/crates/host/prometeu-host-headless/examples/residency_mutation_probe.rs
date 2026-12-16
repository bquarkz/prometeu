//! PBS-driven residency state, sprite, late camera and stale-handle oracle.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
fn main() {
    let mut host = HeadlessHost::new();
    host.boot(std::env::args().nth(1).expect("bundle")).unwrap();
    let mut frames = Vec::new();
    for (index, expected) in [2, 2, 2, 1, 1, 0, 1, 0].into_iter().enumerate() {
        let result = host.advance_frame().expect("advance");
        assert!(
            matches!(result, AdvanceFrameOutcome::FrameCompleted { .. }),
            "{index}: {result:?}"
        );
        let metrics = host.sprite_metrics();
        assert_eq!(metrics.submitted, expected, "frame {index}");
        assert_eq!(metrics.invalid, 0);
        assert_eq!(metrics.candidate_overflow, 0);
        assert_eq!(metrics.visible_overflow, 0);
        frames.push(host.capture_frame().expect("capture").frame.pixels);
        println!(
            "frame={index} submitted={} visible={} admitted={} nonzero={}",
            metrics.submitted,
            metrics.visible,
            metrics.admitted,
            frames[index].iter().filter(|p| **p != 0).count()
        );
    }
    assert!(frames[0] == frames[1], "late camera and deferred disable");
    assert!(frames[1] != frames[2], "different final camera must change the frame");
    assert!(frames[1] != frames[3], "snapshot must publish disable");
    assert!(frames[3] != frames[4], "position and sprite mutation must be visible");
    assert!(frames[4] != frames[5], "remove must suppress emission");
    assert!(frames[4] == frames[6], "reinsert must emit the changed sprite");
    assert!(frames[5] == frames[7], "stale paint must not emit");
    println!("PBS status checks, visible mutations and late camera passed");
}
