use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};

fn main() {
    let args: Vec<_> = std::env::args().collect();
    let mut host = HeadlessHost::new();
    host.boot(args[1].clone()).unwrap();
    for frame in 0..40 {
        assert!(matches!(
            host.advance_frame().unwrap(),
            AdvanceFrameOutcome::FrameCompleted { .. }
        ));
        let image = host.capture_frame().unwrap().frame;
        let mut bytes = Vec::with_capacity(image.pixels.len() * 4);
        for pixel in image.pixels {
            bytes.extend_from_slice(&pixel.to_le_bytes());
        }
        std::fs::write(format!("{}/{frame:02}.rgba", args[2]), bytes).unwrap();
        println!("frame={frame} sprites={:?}", host.sprite_metrics());
    }
}
