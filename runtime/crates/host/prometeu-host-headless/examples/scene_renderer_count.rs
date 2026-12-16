//! Host-only probe for experimental managed-renderer binding fixtures.
use prometeu_host_headless::HeadlessHost;

fn main() {
    let path = std::env::args().nth(1).expect("cartridge or unpacked bundle path");
    let frames: usize = std::env::args().nth(2).unwrap_or_else(|| "3".into()).parse().unwrap();
    let mut host = HeadlessHost::new();
    host.boot(path).expect("boot");
    for frame in 1..=frames {
        let outcome = host.advance_frame().expect("advance");
        println!(
            "frame={frame} renderers={} cycles={} outcome={outcome:?}",
            host.last_scene_renderer_count(),
            host.last_frame_cycles()
        );
    }
}
