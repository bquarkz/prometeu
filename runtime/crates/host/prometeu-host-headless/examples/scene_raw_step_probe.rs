//! Replays the Scene-independent raw-step continuation fixture captured by Studio.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};

fn main() {
    let mut args = std::env::args().skip(1);
    let bundle = args.next().expect("usage: scene_raw_step_probe BUNDLE");
    assert!(args.next().is_none(), "expected one bundle");
    let mut host = HeadlessHost::new();
    host.boot(bundle).expect("boot fixture");
    assert!(matches!(
        host.advance_frame().expect("first frame"),
        AdvanceFrameOutcome::FrameCompleted { .. }
    ));
    let frame = host.capture_frame().expect("capture first frame").frame;
    assert_eq!(frame.pixels[48 * frame.stride_pixels + 620], 0x010100ff);
    let previous_frame = host.get_state().frame_index;
    let mut found = false;
    for _ in 0..20_000 {
        assert!(host.step().expect("single step").is_none());
        if let Some((_, frames)) = host.active_inspection_frames(0, 12)
            && frames.iter().any(|frame| {
                frame
                    .function_name
                    .as_deref()
                    .is_some_and(|name| name.ends_with(".helper") || name == "helper")
            })
        {
            found = true;
            break;
        }
    }
    assert!(found, "helper was not reached");
    assert!(matches!(
        host.advance_frame().expect("resume frame"),
        AdvanceFrameOutcome::FrameCompleted { .. }
    ));
    let frame = host.capture_frame().expect("capture resumed frame").frame;
    assert_eq!(frame.pixels[48 * frame.stride_pixels + 620], 0x020200ff);
    assert_eq!(host.get_state().frame_index, previous_frame + 1);
    println!("entries=2 effects=2 frame_advance=1");
}
