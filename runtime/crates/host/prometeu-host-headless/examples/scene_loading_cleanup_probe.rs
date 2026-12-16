//! Replays the native-loading cancellation fixture captured by Studio.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};

fn main() {
    let mut args = std::env::args().skip(1);
    let bundle = args.next().expect("usage: scene_loading_cleanup_probe BUNDLE");
    assert!(args.next().is_none(), "expected one bundle");
    for run in 0..2 {
        let mut host = HeadlessHost::new();
        host.boot(bundle.clone()).expect("boot fixture");
        for _ in 0..20 {
            assert!(matches!(
                host.advance_frame().expect("advance fixture"),
                AdvanceFrameOutcome::FrameCompleted { .. }
            ));
        }
        let frame = host.capture_frame().expect("capture fixture").frame;
        let row = 48 * frame.stride_pixels;
        let markers = (frame.pixels[row + 620], frame.pixels[row + 621]);
        assert_eq!(markers, (0x010100ff, 0x021501ff), "unexpected lifecycle markers");
        println!("run={run} markers={markers:?}");
    }
}
