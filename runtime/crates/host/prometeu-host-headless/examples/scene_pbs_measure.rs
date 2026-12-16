//! Measures complete headless frames of a compiler-generated Scene workload.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::{
    env, fs,
    io::{BufWriter, Write},
    time::Instant,
};

fn main() {
    let mut args = env::args().skip(1);
    let pbx = args.next().expect("PBX path");
    let output = args.next().expect("CSV output path");
    let frames: usize = args.next().unwrap_or("200".into()).parse().expect("frame count");
    let warmup: usize = args.next().unwrap_or("10".into()).parse().expect("warmup count");
    let cap_enabled = args.next().is_some_and(|arg| arg == "cap");
    assert!(frames > 0);
    let root = env::temp_dir().join(format!("prometeu-scene-measure-{}", std::process::id()));
    fs::create_dir(&root).expect("create fixture directory");
    fs::copy(pbx, root.join("program.pbx")).expect("copy PBX");
    let manifest = format!(
        "{{\"magic\":\"PMTU\",\"cartridge_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000000003e9\",\"identity_sha256\":\"{}\",\"title\":\"Scene workload\",\"app_version\":\"1.0.0\",\"app_mode\":\"Game\",\"capabilities\":[\"scene\",\"gfx2d\"]}}",
        "0".repeat(64)
    );
    fs::write(root.join("manifest.json"), manifest).expect("write manifest");
    let packed = root.join("fixture.pgc");
    prometeu_hal::pgc_writer::publish(&root, &packed, 1, None).expect("publish PGC");
    let mut host = if cap_enabled {
        HeadlessHost::new_with_certification(prometeu_hal::telemetry::CertificationConfig {
            enabled: true,
            cycles_budget_per_frame: Some(1),
            ..Default::default()
        })
    } else {
        HeadlessHost::new()
    };
    host.boot(packed.to_string_lossy().into_owned()).expect("boot");
    let mut out = BufWriter::new(fs::File::create(output).expect("create CSV"));
    writeln!(out, "frame,elapsed_us,cycles,structural_ops,query_visits,bank_changes,resident_capacity_bytes,cap_violations").unwrap();
    for frame in 0..frames + warmup {
        let start = Instant::now();
        let outcome = host.advance_frame().expect("advance frame");
        let elapsed = start.elapsed().as_micros();
        assert!(
            matches!(outcome, AdvanceFrameOutcome::FrameCompleted { .. }),
            "frame={frame}: {outcome:?}"
        );
        let capture = host.capture_frame().expect("capture frame");
        assert_eq!(capture.frame.pixels[0], 0x1f3f7fff, "frame={frame}");
        let cycles = host.last_frame_cycles();
        let (ops, visits, changes, bytes) = host.last_scene_metrics();
        let violations = host.last_frame_violations();
        assert_eq!(violations > 0, cap_enabled, "unexpected CAP state at frame {frame}");
        if frame >= warmup {
            writeln!(
                out,
                "{},{elapsed},{cycles},{ops},{visits},{changes},{bytes},{violations}",
                frame - warmup
            )
            .unwrap();
        }
    }
    out.flush().unwrap();
}
