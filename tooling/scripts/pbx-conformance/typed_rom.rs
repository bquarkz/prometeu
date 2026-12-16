//! Execute cartridges published by TypedRomAssetTest through the resident firmware.
use super::*;
use prometeu_hal::InputSignals;
use prometeu_system::task::TaskState;
use prometeu_vm::{LogicalFrameEndingReason, resource_budget::RuntimeResource};
use std::{path::Path, sync::Arc};

fn query(image: &ValidatedProgramImage, vm: &mut VirtualMachine, function: &str) -> Value {
    let (index, _) = image
        .debug()
        .unwrap()
        .function_names
        .iter()
        .find(|(_, name)| name == function)
        .unwrap();
    vm.prepare_call(&index.to_string()).unwrap();
    let report = vm
        .run_budget(1000, &mut NoNative, &mut HostContext::new(None))
        .unwrap();
    assert!(
        matches!(
            report.reason,
            LogicalFrameEndingReason::EndOfRom | LogicalFrameEndingReason::Halted
        ),
        "{function}: {report:?}"
    );
    vm.operand_stack_top(1)[0].clone()
}

fn text(value: Value) -> Arc<str> {
    let Value::String(content) = value else {
        panic!("expected str, got {value:?}")
    };
    content
}

pub(super) fn verify(root: &Path) {
    verify_arrays(root);
    verify_maps(root);
    verify_references(root);
    verify_reference_arrays(root);
    verify_reference_maps(root);
    for (name, hp, wolf_name) in [
        ("wolf-12", 12, "Lobo"),
        ("wolf-17", 17, "Lobo"),
        ("wolf-17-renamed", 17, "Lobo cinzento"),
    ] {
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let admit = || {
            ValidatedProgramImage::load(
                &bytes,
                &mut LoadBudget::new(Default::default()),
                caps::NONE,
            )
            .unwrap()
        };
        let image = admit();
        let reference = image.rom_asset(1).unwrap();
        assert_eq!(image.read_rom_i32(reference, 4), Some(hp));
        assert_eq!(image.read_rom_i32(reference, 13), None);
        assert_eq!(image.read_rom_i32(reference, u32::MAX), None);
        assert_eq!(admit().read_rom_i32(reference, 4), None);
        assert!(image.rom_asset(99).is_none());

        for (id, expected) in [(1, wolf_name), (2, "Guará"), (3, "Guará")] {
            let asset = image.rom_asset(id).unwrap();
            for (offset, content) in [(8, expected), (12, "")] {
                let index = image.read_rom_i32(asset, offset).unwrap() as usize;
                assert_eq!(
                    image.lease_constant(index).unwrap().content().as_ref(),
                    content
                );
                assert_eq!(
                    image
                        .constants()
                        .iter()
                        .filter(|v| matches!(v, Value::String(s) if s.as_ref() == content))
                        .count(),
                    1
                );
            }
        }

        let (mut firmware, mut platform, task) = lifecycle::firmware(root, name);
        firmware.request_home_from_host();
        firmware.tick(&InputSignals::default(), &mut platform);
        firmware.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            firmware.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(firmware.resume_resident_game_from_home());
        firmware.tick(&InputSignals::default(), &mut platform);
        assert!(firmware.os.vm().last_crash_report().is_none());
        let mut sessions = firmware.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let allocations = vm.heap().allocation_count();
        let budget = vm.resource_observer();
        let strings = budget.used(RuntimeResource::StringAllocations);
        for (function, expected) in [
            ("observedWolf", hp),
            ("observedBandit", 30),
            ("retainedHp", hp),
        ] {
            assert_eq!(query(&image, vm, function), Value::Int32(expected));
        }
        let direct = text(query(&image, vm, "wolfName"));
        assert_eq!(direct.as_ref(), wolf_name);
        assert!(Arc::ptr_eq(
            &direct,
            &text(query(&image, vm, "retainedName"))
        ));
        assert!(Arc::ptr_eq(&direct, &text(query(&image, vm, "wolfName"))));
        let literal = text(query(&image, vm, "sharedLiteral"));
        assert_eq!(literal.as_ref(), "Guará");
        assert!(Arc::ptr_eq(&literal, &text(query(&image, vm, "otherName"))));
        assert_eq!(text(query(&image, vm, "emptyNote")).as_ref(), "");
        assert_eq!(vm.heap().allocation_count(), allocations);
        assert_eq!(budget.used(RuntimeResource::StringAllocations), strings);
        println!(
            "ROM PASS {name}: wolf={hp}, bandit=30, name={wolf_name:?}, shared str after foreground pause/resume"
        );
    }
}

fn verify_arrays(root: &Path) {
    for middle in [8, 11] {
        let name = format!("damage-{middle}");
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let image = ValidatedProgramImage::load(
            &bytes,
            &mut LoadBudget::new(Default::default()),
            caps::NONE,
        )
        .unwrap();
        let (mut fw, mut platform, task) = lifecycle::firmware(root, &name);
        fw.request_home_from_host();
        fw.tick(&InputSignals::default(), &mut platform);
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let mut sessions = fw.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let allocations = vm.heap().allocation_count();
        for _ in 0..2 {
            for (function, expected) in [
                ("direct", middle),
                ("throughCall", middle),
                ("first", 3),
                ("last", 13),
                ("zero", 0),
                ("negative", -9),
                ("health", 17),
            ] {
                assert_eq!(query(&image, vm, function), Value::Int32(expected));
            }
            assert_eq!(query(&image, vm, "count"), Value::Int64(3));
            assert_eq!(query(&image, vm, "emptyLength"), Value::Int64(0));
            assert_eq!(text(query(&image, vm, "label")).as_ref(), "bandit");
        }
        assert_eq!(vm.heap().allocation_count(), allocations);
        for function in ["pastEnd", "beforeStart", "emptyRead"] {
            assert_oob(&image, function);
        }
        println!(
            "ROM ARRAY PASS {name}: direct={middle}, retained={middle}, length=3, empty=0, bounds checked after resume"
        );
    }
}

fn verify_maps(root: &Path) {
    for ice in [-3, -7] {
        let name = format!("resist{ice}");
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let image = ValidatedProgramImage::load(
            &bytes,
            &mut LoadBudget::new(Default::default()),
            caps::NONE,
        )
        .unwrap();
        let wolf = image.rom_asset(1).unwrap();
        let start = image.read_rom_i32(wolf, 0).unwrap() as u32;
        assert_eq!(image.read_rom_i32(wolf, 4), Some(5));
        for (i, key) in ["", "fire", "ice", "\u{e000}", "\u{10000}"]
            .iter()
            .enumerate()
        {
            let index = image.read_rom_i32(wolf, start + 8 * i as u32).unwrap() as usize;
            assert_eq!(
                image.lease_constant(index).unwrap().content().as_ref(),
                *key
            );
            assert_eq!(
                image
                    .constants()
                    .iter()
                    .filter(|v| matches!(v, Value::String(s) if s.as_ref() == *key))
                    .count(),
                1
            );
        }
        let (mut fw, mut platform, task) = lifecycle::firmware(root, &name);
        fw.request_home_from_host();
        fw.tick(&InputSignals::default(), &mut platform);
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let mut sessions = fw.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let budget = vm.resource_observer();
        let strings = budget.used(RuntimeResource::StringAllocations);
        for _ in 0..2 {
            for (function, expected) in [
                ("ice", ice),
                ("fire", 0),
                ("wind", 99),
                ("emptyMap", 99),
                ("emptyKey", 3),
                ("bmp", 4),
                ("supplementary", 5),
            ] {
                assert_eq!(
                    query(&image, vm, function),
                    Value::Int32(expected),
                    "{function}"
                );
            }
            assert_eq!(text(query(&image, vm, "label")).as_ref(), "wolf");
        }
        assert_eq!(budget.used(RuntimeResource::StringAllocations), strings);
        println!(
            "ROM MAP PASS {name}: RAM key ice={ice}, fire=some(0), wind=none, UTF-8 order and retained view after resume"
        );
    }
}

fn verify_references(root: &Path) {
    for hp in [12, 17] {
        let name = format!("encounter-{hp}");
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let image = ValidatedProgramImage::load(
            &bytes,
            &mut LoadBudget::new(Default::default()),
            caps::NONE,
        )
        .unwrap();
        // Three encounters were registered first; each points to the one Enemy record.
        let wolf = image.rom_asset(4).unwrap();
        for id in [1, 2, 3] {
            let encounter = image.rom_asset(id).unwrap();
            assert_eq!(image.read_rom_ref(encounter, 4), Some(wolf));
            assert_eq!(image.read_rom_i32(encounter, 4), Some(4));
        }
        assert_eq!(image.read_rom_i32(wolf, 0), Some(hp));
        let (mut fw, mut platform, task) = lifecycle::firmware(root, &name);
        fw.request_home_from_host();
        fw.tick(&InputSignals::default(), &mut platform);
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let mut sessions = fw.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let allocations = vm.heap().allocation_count();
        for _ in 0..2 {
            for function in ["forestHp", "caveHp", "heldHp"] {
                assert_eq!(query(&image, vm, function), Value::Int32(hp), "{function}");
            }
        }
        assert_eq!(vm.heap().allocation_count(), allocations);
        println!(
            "ROM REF PASS {name}: forest={hp}, cave={hp}, retained={hp}, one shared target after resume"
        );
    }
}

fn assert_oob(image: &std::sync::Arc<ValidatedProgramImage>, function: &str) {
    assert_rom_trap(image, function, prometeu_bytecode::TRAP_OOB);
}

fn assert_rom_trap(
    image: &std::sync::Arc<ValidatedProgramImage>,
    function: &str,
    expected_code: u32,
) {
    let mut vm = VirtualMachine::from_image(image.clone(), Default::default());
    vm.prepare_boot_call().unwrap();
    vm.run_budget(1000, &mut NoNative, &mut HostContext::new(None))
        .unwrap();
    let (id, _) = image
        .debug()
        .unwrap()
        .function_names
        .iter()
        .find(|(_, f)| f == function)
        .unwrap();
    vm.prepare_call(&id.to_string()).unwrap();
    let report = vm
        .run_budget(1000, &mut NoNative, &mut HostContext::new(None))
        .unwrap();
    assert!(
        matches!(report.reason, LogicalFrameEndingReason::Trap(ref fault) if fault.code == expected_code),
        "{function}: {report:?}"
    );
}

fn verify_reference_arrays(root: &Path) {
    for hp in [12, 17] {
        let name = format!("troop-{hp}");
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let load = |input: &[u8]| {
            ValidatedProgramImage::load(input, &mut LoadBudget::new(Default::default()), caps::NONE)
                .unwrap()
        };
        let image = load(&bytes);
        let forest = image.rom_asset(1).unwrap();
        let start = image.read_rom_i32(forest, 0).unwrap() as u32;
        assert_eq!(image.read_rom_i32(forest, 4), Some(3));
        for (i, id) in [4, 4, 5].into_iter().enumerate() {
            assert_eq!(image.read_rom_i32(forest, start + i as u32 * 4), Some(id));
        }

        let (mut fw, mut platform, task) = lifecycle::firmware(root, &name);
        fw.request_home_from_host();
        fw.tick(&InputSignals::default(), &mut platform);
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let mut sessions = fw.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let allocations = vm.heap().allocation_count();
        for _ in 0..2 {
            for (function, expected) in [
                ("first", hp),
                ("second", hp),
                ("last", 53),
                ("retained", hp),
                ("reward", 9),
            ] {
                assert_eq!(
                    query(&image, vm, function),
                    Value::Int32(expected),
                    "{function}"
                );
            }
            assert_eq!(query(&image, vm, "count"), Value::Int64(3));
            assert_eq!(query(&image, vm, "emptyLength"), Value::Int64(0));
            let wolf = query(&image, vm, "firstEnemy");
            assert!(matches!(wolf, Value::RomRef(_)));
            assert_eq!(wolf, query(&image, vm, "secondEnemy"));
            assert_ne!(wolf, query(&image, vm, "lastEnemy"));
        }
        assert_eq!(vm.heap().allocation_count(), allocations);
        for function in ["beforeStart", "pastEnd", "emptyRead"] {
            assert_oob(&image, function);
        }
        if hp == 12 {
            let rom = section(&bytes, 9);
            let payload = 4 + 12 * word(rom, 0);
            let mut bad_target = rom.to_vec();
            bad_target[payload + start as usize..payload + start as usize + 4]
                .copy_from_slice(&u32::MAX.to_le_bytes());
            assert_oob(&load(&replace(&bytes, 9, &bad_target)), "first");
            let empty_record = payload + word(rom, 4 + 12 + 4);
            let mut bad_range = rom.to_vec();
            bad_range[empty_record + 4..empty_record + 8].copy_from_slice(&u32::MAX.to_le_bytes());
            assert_oob(&load(&replace(&bytes, 9, &bad_range)), "emptyLength");
        }
        println!(
            "ROM REF ARRAY PASS {name}: ordered=[{hp},{hp},53], shared wolf, empty=0, retained after resume"
        );
    }
}

fn verify_reference_maps(root: &Path) {
    for hp in [12, 17] {
        let name = format!("roles-{hp}");
        let bytes = std::fs::read(root.join(format!("{name}.pbx"))).unwrap();
        let load = |input: &[u8]| {
            ValidatedProgramImage::load(input, &mut LoadBudget::new(Default::default()), caps::NONE)
                .unwrap()
        };
        let image = load(&bytes);
        let forest = image.rom_asset(1).unwrap();
        let start = image.read_rom_i32(forest, 0).unwrap() as u32;
        assert_eq!(image.read_rom_i32(forest, 4), Some(3));
        for (i, (key, id)) in [("backup", 4), ("boss", 5), ("sentry", 4)]
            .into_iter()
            .enumerate()
        {
            let offset = start + i as u32 * 8;
            let index = image.read_rom_i32(forest, offset).unwrap() as usize;
            assert_eq!(image.lease_constant(index).unwrap().content().as_ref(), key);
            assert_eq!(image.read_rom_i32(forest, offset + 4), Some(id));
        }
        let (mut fw, mut platform, task) = lifecycle::firmware(root, &name);
        fw.request_home_from_host();
        fw.tick(&InputSignals::default(), &mut platform);
        fw.tick(&InputSignals::default(), &mut platform);
        assert_eq!(
            fw.os.lifecycle().task_state(task),
            Some(TaskState::Suspended)
        );
        assert!(fw.resume_resident_game_from_home());
        fw.tick(&InputSignals::default(), &mut platform);
        let mut sessions = fw.os.sessions();
        let vm = &mut sessions.vm_session_for_task_mut(task).unwrap().vm;
        let budget = vm.resource_observer();
        let strings = budget.used(RuntimeResource::StringAllocations);
        for _ in 0..2 {
            for (function, expected) in [
                ("sentryHp", hp),
                ("backupHp", hp),
                ("bossHp", 53),
                ("heldHp", hp),
                ("reward", 9),
            ] {
                assert_eq!(
                    query(&image, vm, function),
                    Value::Int32(expected),
                    "{function}"
                );
            }
            for function in ["missing", "empty", "present"] {
                assert_eq!(
                    query(&image, vm, function),
                    Value::Boolean(true),
                    "{function}"
                );
            }
            let wolf = query(&image, vm, "sentry");
            assert!(matches!(wolf, Value::RomRef(_)));
            assert_eq!(wolf, query(&image, vm, "backup"));
            assert_ne!(wolf, query(&image, vm, "boss"));
        }
        assert_eq!(budget.used(RuntimeResource::StringAllocations), strings);
        if hp == 12 {
            let rom = section(&bytes, 9);
            let payload = 4 + 12 * word(rom, 0);
            let entry = payload + start as usize;
            let empty_record = payload + word(rom, 4 + 12 + 4);
            for (offset, probe) in [
                (entry, "backupHp"),
                (entry + 4, "backupHp"),
                (empty_record + 4, "empty"),
            ] {
                let mut changed = rom.to_vec();
                changed[offset..offset + 4].copy_from_slice(&u32::MAX.to_le_bytes());
                assert_oob(&load(&replace(&bytes, 9, &changed)), probe);
            }
            // Install a valid non-text pool entry, then point a probed key at it.
            let mut pool = section(&bytes, 0).to_vec();
            let index = word(&pool, 0) as u32;
            pool[..4].copy_from_slice(&(index + 1).to_le_bytes());
            pool.push(0); // Null constant
            let mut bad_key = rom.to_vec();
            bad_key[entry..entry + 4].copy_from_slice(&index.to_le_bytes());
            let wrong_type = replace(&replace(&bytes, 0, &pool), 9, &bad_key);
            assert_rom_trap(&load(&wrong_type), "backupHp", prometeu_bytecode::TRAP_TYPE);
        }
        println!(
            "ROM REF MAP PASS {name}: sentry={hp}, backup={hp}, boss=53, missing=none, shared target after resume"
        );
    }
}
