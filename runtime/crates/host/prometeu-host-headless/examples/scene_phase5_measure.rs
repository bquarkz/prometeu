//! Paired managed-renderer experiment. Frame capture/comparison is outside timing.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;

fn label(index: usize, control: &str) -> &str {
    if control == "cap" {
        if index == 0 { "cap-off" } else { "cap-on" }
    } else if index == 0 {
        control
    } else {
        "block"
    }
}

fn advance(host: &mut HeadlessHost, run: usize, phase: &str, frame: usize, mode: &str) -> u128 {
    let start = Instant::now();
    let outcome = host.advance_frame().expect("advance failed");
    let ns = start.elapsed().as_nanos();
    assert!(
        matches!(outcome, AdvanceFrameOutcome::FrameCompleted { .. }),
        "{mode} {phase} {frame}: {outcome:?}, {:?}",
        host.get_state()
    );
    let m = host.sprite_metrics();
    let count = host.last_scene_renderer_count();
    let telemetry = host.last_frame_telemetry();
    let bytes = telemetry.scene_resident_capacity_bytes;
    println!(
        "sample,{run},{phase},{frame},{mode},{ns},{},{},{},{},{},{},{},{},{count},{bytes},{},{},{},{},{}",
        host.last_frame_cycles(),
        m.submitted,
        m.visible,
        m.admitted,
        m.culled,
        m.invalid,
        m.candidate_overflow,
        m.visible_overflow,
        telemetry.heap_used_bytes,
        telemetry.vm_heap_allocations,
        telemetry.syscalls,
        telemetry.vm_steps,
        telemetry.violations
    );
    ns
}

fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert!(
        args.len() == 5 && matches!(args[4].as_str(), "callback" | "legacy" | "cap"),
        "usage: scene_phase5_measure CONTROL BLOCK COUNT callback|legacy|cap"
    );
    let control_count = if args[4] == "legacy" { 0 } else { args[3].parse::<u32>().unwrap() };
    let expected: u64 = args[3].parse().unwrap();
    println!(
        "kind,run,phase,frame,mode,ns,cycles,submitted,visible,admitted,culled,invalid,candidate_overflow,visible_overflow,native_renderers,resident_capacity_bytes,heap_used_bytes,heap_allocations,syscalls,vm_steps,cap_violations"
    );
    for run in 0..2 {
        let mut hosts = [
            HeadlessHost::new(),
            if args[4] == "cap" {
                HeadlessHost::new_with_certification(prometeu_hal::telemetry::CertificationConfig {
                    enabled: true,
                    cycles_budget_per_frame: Some(1),
                    ..Default::default()
                })
            } else {
                HeadlessHost::new()
            },
        ];
        for i in 0..2 {
            let start = Instant::now();
            hosts[i].boot(args[i + 1].clone()).expect("boot");
            println!("boot,{run},{},{}", label(i, &args[4]), start.elapsed().as_nanos());
        }
        let mut ready = [false; 2];
        for frame in 0..200 {
            for i in [frame % 2, 1 - frame % 2] {
                if ready[i] {
                    continue;
                }
                advance(&mut hosts[i], run, "bootstrap", frame, label(i, &args[4]));
                let metrics = hosts[i].sprite_metrics();
                let marker_ready = if expected == 0 {
                    let frame = hosts[i].capture_frame().unwrap().frame;
                    frame.pixels[48 * frame.stride_pixels as usize + 620] == 0x111d2bff
                } else {
                    true
                };
                ready[i] = metrics.submitted == expected
                    && marker_ready
                    && hosts[i].last_scene_renderer_count()
                        == if i == 0 { control_count } else { expected as u32 };
            }
            if ready.iter().all(|v| *v) {
                break;
            }
        }
        assert!(ready.iter().all(|v| *v), "fixtures did not become ready: {ready:?}");
        for frame in 0..220 {
            let phase = if frame < 20 { "warmup" } else { "sample" };
            for i in [frame % 2, 1 - frame % 2] {
                advance(&mut hosts[i], run, phase, frame, label(i, &args[4]));
            }
            let a = hosts[0].sprite_metrics();
            let b = hosts[1].sprite_metrics();
            assert_eq!(a, b, "metrics run={run} frame={frame}");
            assert_eq!(a.submitted, expected);
            assert_eq!(a.invalid + a.candidate_overflow + a.visible_overflow, 0);
            assert_eq!(hosts[0].last_scene_renderer_count(), control_count);
            assert_eq!(hosts[1].last_scene_renderer_count(), expected as u32);
            if args[4] == "cap" {
                assert_eq!(hosts[0].last_frame_violations(), 0);
                assert!(hosts[1].last_frame_violations() > 0);
            }
            let a = hosts[0].capture_frame().unwrap().frame;
            let b = hosts[1].capture_frame().unwrap().frame;
            assert_eq!((a.width, a.height, a.stride_pixels), (b.width, b.height, b.stride_pixels));
            assert!(a.pixels == b.pixels, "framebuffer differs run={run} frame={frame}");
            if expected == 0 {
                assert_eq!(
                    a.pixels[48 * a.stride_pixels as usize + 620],
                    0x111d2bff,
                    "empty scene did not remain Ready/Active"
                );
            }
        }
    }
}
