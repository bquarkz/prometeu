//! Run the compiler's scene-native-ref PBX against the real headless host.
use prometeu_bytecode::Value;
use prometeu_host_headless::HeadlessHost;
use std::{env, fs};

fn main() {
    let pbx = env::args().nth(1).expect("path to compiled PBS scene-native-ref PBX");
    let frame_oracle = env::args().any(|arg| arg == "--frame-oracle");
    let expected_int = env::args()
        .find_map(|arg| {
            arg.strip_prefix("--expected-int=").map(|v| v.parse::<i32>().expect("expected int"))
        })
        .unwrap_or(0);
    let root = env::temp_dir().join(format!("prometeu-scene-pbs-{}", std::process::id()));
    fs::create_dir(&root).expect("create fixture directory");
    fs::copy(pbx, root.join("program.pbx")).expect("copy PBX");
    let manifest = format!(
        "{{\"magic\":\"PMTU\",\"cartridge_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000000003e9\",\"identity_sha256\":\"{}\",\"title\":\"Scene PBS probe\",\"app_version\":\"1.0.0\",\"app_mode\":\"Game\",\"capabilities\":[\"scene\",\"gfx2d\"]}}",
        "0".repeat(64)
    );
    fs::write(root.join("manifest.json"), manifest).expect("write manifest");
    let mut host = HeadlessHost::new();
    let packed = root.join("fixture.pgc");
    prometeu_hal::pgc_writer::publish(&root, &packed, 1, None).expect("publish PGC");
    host.boot(packed.to_string_lossy().into_owned()).expect("boot");
    #[cfg(feature = "resource-diagnostics")]
    let app = host.get_state().app_id;
    #[cfg(feature = "resource-diagnostics")]
    let before_gc = host.diagnostic_gc_collections(app).expect("resident session");
    let mut outcome = host.advance_frame().expect("advance");
    if frame_oracle {
        #[cfg(feature = "resource-diagnostics")]
        assert!(
            host.diagnostic_gc_collections(app).unwrap() > before_gc,
            "first safepoint must collect"
        );
        assert_ne!(host.capture_frame().expect("first capture").frame.pixels[0], 0x1f3f7fff);
        outcome = host.advance_frame().expect("advance after safepoint");
    }
    let state = host.get_state();
    if frame_oracle {
        let frame = host.capture_frame().expect("capture frame");
        assert_eq!(frame.frame.pixels[0], 0x1f3f7fff, "{outcome:?}, {state:?}");
    } else {
        assert!(
            matches!(state.stack_top.first(), Some(Value::Int32(value)) if *value == expected_int),
            "{outcome:?}, {state:?}"
        );
    }
    println!("PBS scene PGC executed: {outcome:?}, frame_oracle={frame_oracle}");
}
