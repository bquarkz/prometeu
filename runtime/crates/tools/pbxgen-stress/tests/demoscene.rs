use pbxgen_stress::{Preset, DEFAULT_SEED};
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::path::PathBuf;
struct Cart(PathBuf);
impl Cart {
    fn new(seed: i64) -> Self {
        let unique =
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
        let path =
            std::env::temp_dir().join(format!("prometeu-demo-{}-{unique}", std::process::id()));
        pbxgen_stress::generate_with(Preset::Normal, seed, Some(path.clone())).unwrap();
        Self(path)
    }
    fn boot(&self) -> HeadlessHost {
        let mut h = HeadlessHost::new();
        h.boot(self.0.to_string_lossy()).unwrap();
        h
    }
}
impl Drop for Cart {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}
fn advance(h: &mut HeadlessHost) -> Vec<u32> {
    assert!(matches!(h.advance_frame().unwrap(), AdvanceFrameOutcome::FrameCompleted { .. }));
    assert!(h.get_fault().is_none());
    h.capture_frame().unwrap().frame.pixels
}
fn hash(v: &[u32]) -> u64 {
    v.iter().fold(14695981039346656037, |h, &p| (h ^ u64::from(p)).wrapping_mul(1099511628211))
}
#[test]
fn native_visual_replay_seed_and_pause_resume() {
    let cart = Cart::new(DEFAULT_SEED);
    let other = Cart::new(DEFAULT_SEED + 1);
    let mut a = cart.boot();
    let mut b = cart.boot();
    let mut changed = other.boot();
    let mut last = vec![];
    let mut hashes = vec![];
    for frame in 0..6 {
        let actual = advance(&mut a);
        let expected = advance(&mut b);
        assert_eq!(actual, expected);
        assert_ne!(actual, last);
        hashes.push(hash(&actual));
        if frame == 0 {
            assert_ne!(actual, advance(&mut changed));
        }
        // Explicit pause freezes audio and does not alter the displayed guest state.
        a.resume().unwrap();
        a.pause().unwrap();
        let before = a.audio_diagnostics().frames;
        let mut silence = [1.0; 1600];
        a.render_audio(&mut silence);
        assert_eq!(silence, [0.0; 1600]);
        assert_eq!(a.audio_diagnostics().frames, before);
        assert_eq!(a.capture_frame().unwrap().frame.pixels, actual);
        a.resume().unwrap();
        b.resume().unwrap();
        let mut left = [0.0; 1600];
        let mut right = [0.0; 1600];
        a.render_audio(&mut left);
        b.render_audio(&mut right);
        assert_eq!(left, right);
        last = actual;
    }
    assert!(a.audio_diagnostics().maximum_voices > 0);
    println!("visual_hashes={hashes:?}");
    assert_eq!(
        hashes,
        [
            12218200513484182565,
            5125815870144212005,
            15327397507669960997,
            16869051513526181669,
            14544067609888488997,
            7812834278525005093
        ]
    );
}

#[test]
fn published_v1_stress_cartridge_boots_and_renders() {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../../test-cartridges/stress-console.pgc");
    let mut host = HeadlessHost::new();
    host.boot(path.to_string_lossy()).unwrap();
    let pixels = advance(&mut host);
    assert!(pixels.iter().any(|&p| p != 0x000000ff));
}
