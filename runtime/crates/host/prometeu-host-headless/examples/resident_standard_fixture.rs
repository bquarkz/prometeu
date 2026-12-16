//! Focused authored parent/child SpriteRenderer composition probe.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
fn main() {
    let mut host = HeadlessHost::new();
    host.boot(std::env::args().nth(1).expect("bundle")).unwrap();
    let mut frames = Vec::new();
    let mut started = false;
    for _ in 0..80 {
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
        let commands = host.diagnostic_sprite_commands();
        if !started && commands.is_empty() {
            continue;
        }
        started = true;
        let metrics = host.sprite_metrics();
        assert_eq!(metrics.submitted, commands.len() as u64);
        assert_eq!(
            (metrics.invalid, metrics.candidate_overflow, metrics.visible_overflow),
            (0, 0, 0)
        );
        let frame = host.capture_frame().unwrap().frame;
        let region: Vec<u32> = (105..137)
            .flat_map(|y| (117..149).map(move |x| (y, x)))
            .map(|(y, x)| frame.pixels[y * frame.stride_pixels + x])
            .collect();
        let marker = frame.pixels[48 * frame.stride_pixels + 620];
        frames.push((commands, region, marker));
    }
    assert!(frames.len() >= 11, "scene did not reach active state and unload");
    let lengths: Vec<usize> = frames[..11].iter().map(|(commands, _, _)| commands.len()).collect();
    assert_eq!(
        lengths,
        [4, 4, 4, 3, 4, 3, 2, 0, 2, 2, 0],
        "individual activation, removal, parent activation and unload"
    );
    for index in [0, 1, 2, 4] {
        let commands = &frames[index].0;
        assert_eq!((commands[3].2, commands[3].3), (180, 180), "custom follows natives");
    }
    assert_eq!((frames[0].0[1].2, frames[0].0[1].3), (100, 100), "child initial world");
    assert_eq!((frames[1].0[1].2, frames[1].0[1].3), (120, 110), "child follows parent");
    assert_eq!((frames[2].0[1].0, frames[2].0[1].1), (1, 1), "updated glyph/palette");
    assert_eq!((frames[1].0[2].2, frames[1].0[2].3), (160, 110), "sibling follows parent");
    assert_eq!((frames[2].0[2].0, frames[2].0[2].1), (0, 0), "sibling image remains independent");
    assert_eq!((frames[3].0[1].2, frames[3].0[1].3), (160, 110), "disabled first keeps sibling");
    assert_eq!((frames[5].0[1].2, frames[5].0[1].3), (160, 110), "removed first keeps sibling");
    assert!(
        frames[..10].iter().all(|(_, _, marker)| *marker == 0x00ff00ff),
        "child local position changed"
    );
    assert_ne!(frames[2].1, frames[3].1, "disabled renderer must hide its pixels");
    assert_eq!(frames[2].1, frames[4].1, "reactivation restores child pixels");
    assert_eq!(frames[3].1, frames[5].1, "removed first stays absent");
    assert!(
        frames[10..].iter().all(|(commands, _, _)| commands.is_empty()),
        "unloaded scene resumed"
    );
    println!(
        "authored renderer and native sibling: movement, independent activation/removal and cleanup passed"
    );
}
