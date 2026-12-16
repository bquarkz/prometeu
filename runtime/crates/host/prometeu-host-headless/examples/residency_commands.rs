//! Untimed comparison of every pre-culling Composer submission.
use prometeu_hal::sprite::CoordinateSpace;
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
fn advance(host: &mut HeadlessHost) {
    assert!(matches!(
        host.advance_frame().expect("advance"),
        AdvanceFrameOutcome::FrameCompleted { .. }
    ));
}
fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert_eq!(args.len(), 3, "walker bundle, resident bundle");
    let mut hosts = [HeadlessHost::new(), HeadlessHost::new()];
    for i in 0..2 {
        hosts[i].boot(args[i + 1].clone()).expect("boot");
        let mut ready = false;
        for _ in 0..200 {
            advance(&mut hosts[i]);
            if hosts[i].sprite_metrics().submitted == 512 {
                ready = true;
                break;
            }
        }
        assert!(ready);
    }
    for frame in 0..40 {
        advance(&mut hosts[0]);
        advance(&mut hosts[1]);
        let walker = hosts[0].diagnostic_sprite_commands();
        let resident = hosts[1].diagnostic_sprite_commands();
        assert_eq!(walker.len(), 512);
        assert_eq!(resident.len(), 512);
        assert_eq!(walker, resident, "ordered commands frame {frame}");
        for (i, command) in walker.iter().enumerate() {
            let x = 16 + (i % 24) as i32 * 24;
            let y = 16 + (i / 24) as i32 * 20;
            assert_eq!(
                *command,
                (27, 0, x, y, 1, 0, false, false, false, 2, CoordinateSpace::World),
                "frame {frame}, command {i}"
            );
        }
        println!("frame={frame} ordered_commands=512 equal=true");
    }
}
