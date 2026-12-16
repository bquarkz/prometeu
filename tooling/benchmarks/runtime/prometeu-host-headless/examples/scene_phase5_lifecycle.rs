//! Direct headless lifecycle measurement; marker encodes reload iteration, age and callback count.
use prometeu_host_headless::{AdvanceFrameOutcome, HeadlessHost};
use std::time::Instant;
fn main() {
    let args: Vec<_> = std::env::args().collect();
    assert_eq!(args.len(), 2, "usage: scene_phase5_lifecycle BUNDLE");
    println!(
        "run,frame,ns,cycles,submitted,visible,admitted,invalid,candidate_overflow,visible_overflow,renderers,scene_capacity_bytes,heap_used_bytes,heap_allocations,syscalls,vm_steps,cap_violations,iteration,age,calls"
    );
    for run in 0..2 {
        let mut host = HeadlessHost::new();
        host.boot(args[1].clone()).unwrap();
        let mut max_iteration = 0;
        let mut transitions = [false; 4];
        let mut closed_capacity = [None; 3];
        let mut remounted_capacity = [None; 3];
        for frame in 0..150 {
            let start = Instant::now();
            let outcome = host.advance_frame().expect("advance");
            let ns = start.elapsed().as_nanos();
            assert!(
                matches!(outcome, AdvanceFrameOutcome::FrameCompleted { .. }),
                "{outcome:?} {:?}",
                host.get_state()
            );
            let m = host.sprite_metrics();
            let t = host.last_frame_telemetry();
            let image = host.capture_frame().unwrap().frame;
            let marker = image.pixels[48 * image.stride_pixels + 620];
            let iteration = (marker >> 24) & 255;
            let age = (marker >> 16) & 255;
            let calls = (marker >> 8) & 255;
            if iteration <= 3 {
                transitions[iteration as usize] = true;
                max_iteration = max_iteration.max(iteration);
            }
            if (1..=3).contains(&iteration) {
                let index = iteration as usize - 1;
                if age == 0 && t.scene_live_renderers == 0 {
                    closed_capacity[index] = Some(t.scene_resident_capacity_bytes);
                }
                if age >= 2 && calls > 0 && t.scene_live_renderers == 2 {
                    remounted_capacity[index] = Some(t.scene_resident_capacity_bytes);
                }
            }
            println!(
                "{run},{frame},{ns},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{iteration},{age},{calls}",
                t.cycles_used,
                m.submitted,
                m.visible,
                m.admitted,
                m.invalid,
                m.candidate_overflow,
                m.visible_overflow,
                t.scene_live_renderers,
                t.scene_resident_capacity_bytes,
                t.heap_used_bytes,
                t.vm_heap_allocations,
                t.syscalls,
                t.vm_steps,
                t.violations
            );
        }
        assert_eq!(max_iteration, 3, "did not finish three reloads");
        assert!(transitions.iter().all(|v| *v), "missing iteration marker");
        assert!(closed_capacity.iter().all(Option::is_some), "each cleanup must retire renderers");
        assert!(remounted_capacity.iter().all(Option::is_some), "each reload must paint again");
        assert!(closed_capacity.windows(2).all(|pair| pair[0] == pair[1]), "cleanup capacity grew");
        assert!(
            remounted_capacity.windows(2).all(|pair| pair[0] == pair[1]),
            "remount capacity grew"
        );
    }
}
