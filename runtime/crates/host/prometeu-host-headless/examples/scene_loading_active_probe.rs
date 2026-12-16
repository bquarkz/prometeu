use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
fn main() {
    let args: Vec<_> = std::env::args().collect();
    for run in 0..2 {
        let mut h = HeadlessHost::new();
        h.boot(args[1].clone()).unwrap();
        let mut prior = 0u32;
        let mut observed = 0;
        let mut done = false;
        for frame in 0..100 {
            assert!(matches!(
                h.advance_frame().unwrap(),
                AdvanceFrameOutcome::FrameCompleted { .. }
            ));
            let img = h.capture_frame().unwrap().frame;
            let px = img.pixels[48 * img.stride_pixels + 620];
            let red = (px >> 24) & 255;
            let t = h.last_frame_telemetry();
            println!(
                "run={run} frame={frame} marker={red} submitted={} live={} cycles={}",
                h.sprite_metrics().submitted,
                t.scene_live_renderers,
                t.cycles_used
            );
            if red > 0 && h.sprite_metrics().submitted == 0 {
                if prior > 0 {
                    assert!(red > prior);
                    observed += 1;
                }
                prior = red;
            }
            if h.sprite_metrics().submitted == 512 {
                done = true;
                break;
            }
        }
        assert!(
            done && observed >= 5,
            "active scene must update during loading and loading must finish"
        );
    }
}
