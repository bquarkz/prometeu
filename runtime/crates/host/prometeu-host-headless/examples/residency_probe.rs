//! Native-only residency fixture diagnostic; no Studio or Arena adapter involved.
use prometeu_host_headless::HeadlessHost;
fn main() {
    let mut host = HeadlessHost::new();
    host.boot(std::env::args().nth(1).expect("bundle")).unwrap();
    for i in 0..50 {
        let result = host.advance_frame();
        println!(
            "frame={i} outcome={result:?} state={:?} metrics={:?}",
            host.get_state(),
            host.sprite_metrics()
        );
        if result.is_err() {
            break;
        }
    }
}
