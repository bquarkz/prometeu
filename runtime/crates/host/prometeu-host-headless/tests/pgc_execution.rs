use prometeu_hal::pgc_writer::{Collection, publish};
use prometeu_host_headless::HeadlessHost;
use std::fs;
use std::path::Path;

#[test]
fn packed_and_directory_stress_console_produce_the_same_frames() {
    let build =
        Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../test-cartridges/stress-console");
    let temp =
        std::env::temp_dir().join(format!("prometeu-pgc-headless-{}.pgc", std::process::id()));
    let cover = vec![0; 192 * 256 * 3];
    publish(
        &build,
        &temp,
        1,
        Some(Collection {
            developer: "Prometeu",
            description: "Stress Console",
            cover_rgb: &cover,
        }),
    )
    .unwrap();
    let mut directory = HeadlessHost::new();
    let mut packed = HeadlessHost::new();
    directory.boot(build.to_string_lossy()).unwrap();
    packed.boot(temp.to_string_lossy()).unwrap();
    for _ in 0..6 {
        directory.advance_frame().unwrap();
        packed.advance_frame().unwrap();
        assert_eq!(
            directory.capture_frame().unwrap().frame.pixels,
            packed.capture_frame().unwrap().frame.pixels
        );
    }
    fs::remove_file(temp).unwrap();
}
