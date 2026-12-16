use super::collection_test_support as support;
use super::*;
use crate::ValidatedProgramImage;
use prometeu_bytecode::{assemble, registry::TypeId};
use support::Native;

fn machine(instruction: &str, count: usize) -> VirtualMachine {
    let mut text = String::new();
    for i in 0..count {
        text += &format!("GET_GLOBAL {i}\n");
    }
    text += instruction;
    text += "\nHALT";
    let mut vm = VirtualMachine::from_image(
        support::load(&assemble(&text).unwrap()).unwrap(),
        RuntimeLimits::default(),
    );
    vm.prepare_boot_call().unwrap();
    vm
}
fn operands(vm: &mut VirtualMachine, values: &[Value]) {
    vm.globals.extend_from_slice(values).unwrap();
    for _ in values {
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    }
}
fn step(vm: &mut VirtualMachine) -> Result<(), LogicalFrameEndingReason> {
    vm.step(&mut Native, &mut HostContext::new(None))
}
#[test]
fn raw_copy_preserves_absence_and_box_identity_without_heap_allocations() {
    let mut vm = machine("ARRAY_COPY 15", 5);
    let registry = vm.validated_image.as_ref().unwrap().registry().clone();
    let a = vm.heap.allocate_typed_array(registry.clone(), TypeId(15), 4).unwrap();
    let boxed = vm
        .heap
        .allocate_dynamic_box(registry.clone(), TypeId(5), &[Value::Float(1.), Value::Float(2.)])
        .unwrap();
    let present = [Value::Int64(5), Value::HeapRef(boxed)];
    vm.heap.store_typed(&registry, a, 0, &present).unwrap();
    operands(
        &mut vm,
        &[Value::HeapRef(a), Value::Int64(0), Value::HeapRef(a), Value::Int64(1), Value::Int64(3)],
    );
    let before = vm.heap.allocation_count();
    vm.budget
        .test_lower_limit(RuntimeResource::GuestBytes, vm.budget.used(RuntimeResource::GuestBytes));
    step(&mut vm).unwrap();
    assert_eq!(vm.heap.allocation_count(), before);
    assert_eq!(vm.heap.load_typed(&registry, a, 1).unwrap().as_slice(), present);
    for i in [2, 3] {
        assert_eq!(
            vm.heap.load_typed(&registry, a, i).unwrap().as_slice(),
            [Value::Null, Value::Null]
        );
    }
}

fn pair(ty: u32, len: u32) -> (VirtualMachine, HeapRef, HeapRef) {
    let mut vm = machine(&format!("ARRAY_COPY {ty}"), 5);
    let registry = vm.validated_image.as_ref().unwrap().registry().clone();
    let source = vm.heap.allocate_typed_array(registry.clone(), TypeId(ty), len).unwrap();
    let target = vm.heap.allocate_typed_array(registry, TypeId(ty), len).unwrap();
    (vm, source, target)
}
fn copy_inputs(source: HeapRef, target: HeapRef, count: i64) -> [Value; 5] {
    [
        Value::HeapRef(source),
        Value::Int64(0),
        Value::HeapRef(target),
        Value::Int64(0),
        Value::Int64(count),
    ]
}
fn refused(vm: &mut VirtualMachine, code: u32, cost: u64) {
    let inputs = vm.operand_stack.as_slice().to_vec();
    let (pc, cycles, temporary, objects) =
        (vm.pc, vm.cycles, vm.budget.used(RuntimeResource::TemporaryBytes), vm.heap.len());
    let LogicalFrameEndingReason::Trap(info) = step(vm).unwrap_err() else { panic!() };
    assert_eq!((info.code, info.opcode, info.pc), (code, 0xa9, pc as u32));
    assert_eq!(vm.cycles - cycles, cost);
    assert_eq!(vm.operand_stack.as_slice(), inputs);
    assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), temporary);
    assert_eq!(vm.heap.len(), objects);
}

#[test]
fn calculable_work_is_precharged_on_receivers_carriers_and_ranges_in_fault_order() {
    for case in 0..20 {
        let (mut vm, source, target) = pair(11, 10);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let wrong = vm.heap.allocate_typed_struct(registry.clone(), TypeId(19)).unwrap();
        let foreign = support::load(&assemble("HALT").unwrap()).unwrap();
        let foreign_ref =
            vm.heap.allocate_typed_array(foreign.registry().clone(), TypeId(11), 10).unwrap();
        let stale = HeapRef { index: source.index, generation: source.generation + 1 };
        let mut inputs = copy_inputs(source, target, 10);
        let (offset, value, code) = match case {
            0 => (0, Value::Null, TRAP_NULL_REFERENCE),
            1 => (2, Value::Null, TRAP_NULL_REFERENCE),
            2 => (0, Value::HeapRef(stale), TRAP_INVALID_HANDLE),
            3 => (2, Value::HeapRef(stale), TRAP_INVALID_HANDLE),
            4 => (0, Value::HeapRef(wrong), TRAP_TYPE),
            5 => (2, Value::HeapRef(wrong), TRAP_TYPE),
            6 => (0, Value::HeapRef(foreign_ref), TRAP_TYPE),
            7 => (2, Value::Int32(0), TRAP_TYPE),
            8 => (1, Value::Int32(0), TRAP_TYPE),
            9 => (3, Value::Null, TRAP_TYPE),
            10 => (1, Value::Int64(-1), TRAP_OOB),
            11 => (3, Value::Int64(-1), TRAP_OOB),
            12 => (1, Value::Int64(1), TRAP_OOB),
            13 => (3, Value::Int64(1), TRAP_OOB),
            14 => {
                inputs[1] = Value::Int32(0); // Receiver fault precedes offset carrier.
                (2, Value::Null, TRAP_NULL_REFERENCE)
            }
            15 => {
                inputs[1] = Value::Int64(-1); // All carriers precede source range.
                (3, Value::Int32(0), TRAP_TYPE)
            }
            16 => (0, Value::Int32(0), TRAP_TYPE),
            17 => {
                let wrong_array =
                    vm.heap.allocate_typed_array(registry.clone(), TypeId(22), 10).unwrap();
                (2, Value::HeapRef(wrong_array), TRAP_TYPE)
            }
            18 => (1, Value::Int64(i64::MAX), TRAP_OOB),
            _ => (3, Value::Int64(i64::MAX), TRAP_OOB),
        };
        inputs[offset] = value;
        operands(&mut vm, &inputs);
        // Quota refusal must not mask earlier faults, even with full cost selected.
        vm.budget.test_lower_limit(
            RuntimeResource::TemporaryBytes,
            vm.budget.used(RuntimeResource::TemporaryBytes),
        );
        refused(&mut vm, code, 24);
        for i in 0..10 {
            assert_eq!(
                vm.heap.load_typed(&registry, target, i).unwrap().as_slice(),
                [Value::Int32(0)]
            );
        }
    }
}

#[test]
fn invalid_count_selects_only_base_without_reordering_ordinary_faults() {
    for count in [
        Value::Int32(10),
        Value::Null,
        Value::Int64(-1),
        Value::Int64(u32::MAX as i64 + 1),
        Value::Int64(i64::MAX),
    ] {
        for bad_receiver in [false, true] {
            let (mut vm, source, target) = pair(11, 10);
            let mut inputs = copy_inputs(source, target, 0);
            inputs[4] = count.clone();
            if bad_receiver {
                inputs[0] = Value::Null;
            }
            operands(&mut vm, &inputs);
            let code = if bad_receiver {
                TRAP_NULL_REFERENCE
            } else if matches!(count, Value::Int64(_)) {
                TRAP_OOB
            } else {
                TRAP_TYPE
            };
            refused(&mut vm, code, 4);
        }
    }
}

#[test]
fn incomplete_temporary_operands_never_read_frame_locals_for_cost() {
    let code = assemble(
        "GET_GLOBAL 0\nGET_GLOBAL 1\nGET_GLOBAL 2\nGET_GLOBAL 3\nGET_GLOBAL 4\nARRAY_COPY 11\nHALT",
    )
    .unwrap();
    for available in 0..5 {
        let mut declarations = support::declarations(code.len());
        declarations.functions[0].local_slots = 5;
        let image = ValidatedProgramImage::load(
            &support::bytes_with(&code, declarations),
            &mut prometeu_bytecode::load_limits::LoadBudget::new(Default::default()),
            prometeu_hal::syscalls::caps::NONE,
        )
        .unwrap();
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_boot_call().unwrap();
        // Internal defense: skip the verified producers, leaving only locals and
        // an incomplete temporary group. This is not an admitted bad program.
        vm.operand_stack[4] = Value::Int64(10);
        vm.operand_stack.extend_from_slice(&vec![Value::Int64(10); available]).unwrap();
        vm.pc = 30;
        refused(&mut vm, TRAP_STACK_UNDERFLOW, 4);
    }
}

#[test]
fn overlap_snapshots_complete_multislot_groups_and_has_no_identity_discount() {
    for (source_start, target_start, count) in [(0, 1, 3), (1, 0, 3), (0, 0, 4)] {
        for refuse in [false, true] {
            let mut vm = machine("ARRAY_COPY 12", 5);
            let registry = vm.validated_image.as_ref().unwrap().registry().clone();
            let array = vm.heap.allocate_typed_array(registry.clone(), TypeId(12), 4).unwrap();
            for i in 0..4 {
                vm.heap
                    .store_typed(
                        &registry,
                        array,
                        i,
                        &[Value::Float(i as f64), Value::Float(i as f64 + 10.)],
                    )
                    .unwrap();
            }
            let before: Vec<_> = (0..4)
                .map(|i| vm.heap.load_typed(&registry, array, i).unwrap().as_slice().to_vec())
                .collect();
            operands(
                &mut vm,
                &[
                    Value::HeapRef(array),
                    Value::Int64(source_start),
                    Value::HeapRef(array),
                    Value::Int64(target_start),
                    Value::Int64(count),
                ],
            );
            let temporary = vm.budget.used(RuntimeResource::TemporaryBytes);
            if refuse {
                vm.budget.test_lower_limit(RuntimeResource::TemporaryBytes, temporary);
                refused(&mut vm, TRAP_RESOURCE_LIMIT, if count == 3 { 16 } else { 20 });
            } else {
                let cycles = vm.cycles;
                step(&mut vm).unwrap();
                assert_eq!(vm.cycles - cycles, if count == 3 { 16 } else { 20 });
                assert!(vm.operand_stack.is_empty());
            }
            for i in 0..4 {
                let expected =
                    if !refuse && i >= target_start as usize && i < (target_start + count) as usize
                    {
                        &before[(i as i64 - target_start + source_start) as usize]
                    } else {
                        &before[i]
                    };
                assert_eq!(vm.heap.load_typed(&registry, array, i).unwrap().as_slice(), expected);
            }
            assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), temporary);
        }
    }
}

#[test]
fn scratch_quota_and_allocator_refusals_preserve_all_destinations_and_work() {
    for allocation_failure in [false, true] {
        let (mut vm, source, target) = pair(11, 10);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        for i in 0..10 {
            vm.heap.store_typed(&registry, source, i, &[Value::Int32(i as i32 + 1)]).unwrap();
        }
        operands(&mut vm, &copy_inputs(source, target, 10));
        if allocation_failure {
            crate::resource_budget::FAIL_NEXT_VEC_ALLOCATION.with(|fail| fail.set(true));
        } else {
            vm.budget.test_lower_limit(
                RuntimeResource::TemporaryBytes,
                vm.budget.used(RuntimeResource::TemporaryBytes),
            );
        }
        let (cycles, temporary) = (vm.cycles, vm.budget.used(RuntimeResource::TemporaryBytes));
        let LogicalFrameEndingReason::Trap(info) = step(&mut vm).unwrap_err() else { panic!() };
        assert_eq!((info.code, info.opcode, info.pc), (TRAP_RESOURCE_LIMIT, 0xa9, 30));
        let resource = info.resource.unwrap();
        assert_eq!(resource.resource, RuntimeResource::TemporaryBytes);
        assert_eq!(
            resource.reason,
            if allocation_failure {
                crate::resource_budget::ResourceReason::AllocationFailed
            } else {
                crate::resource_budget::ResourceReason::Limit
            }
        );
        assert_eq!(vm.cycles - cycles, 24);
        assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), temporary);
        assert_eq!(vm.operand_stack.as_slice(), copy_inputs(source, target, 10));
        for i in 0..10 {
            assert_eq!(
                vm.heap.load_typed(&registry, target, i).unwrap().as_slice(),
                [Value::Int32(0)]
            );
        }
    }
}

#[test]
fn late_invalid_source_group_releases_partial_preparation_without_any_write() {
    let (mut vm, source, target) = pair(17, 10);
    let registry = vm.validated_image.as_ref().unwrap().registry().clone();
    let node = vm.heap.allocate_typed_struct(registry.clone(), TypeId(9)).unwrap();
    vm.heap.store_typed(&registry, source, 0, &[Value::HeapRef(node)]).unwrap();
    // Internal corruption of the last stored handle exercises a late read fault.
    vm.heap.commit_typed(
        source,
        9,
        &[Value::HeapRef(HeapRef { index: node.index, generation: node.generation + 1 })],
    );
    operands(&mut vm, &copy_inputs(source, target, 10));
    refused(&mut vm, TRAP_INVALID_HANDLE, 24);
    for i in 0..10 {
        assert_eq!(vm.heap.load_typed(&registry, target, i).unwrap().as_slice(), [Value::Null]);
    }
}

#[test]
fn empty_copy_validates_both_receivers_and_strict_ranges_without_scratch() {
    for case in 0..5 {
        let (mut vm, source, target) = pair(11, 2);
        let mut inputs = copy_inputs(source, target, 0);
        inputs[1] = Value::Int64(2);
        inputs[3] = Value::Int64(2);
        let code = match case {
            0 => None,
            1 => {
                inputs[0] = Value::Null;
                Some(TRAP_NULL_REFERENCE)
            }
            2 => {
                inputs[2] = Value::Null;
                Some(TRAP_NULL_REFERENCE)
            }
            3 => {
                inputs[1] = Value::Int64(3);
                Some(TRAP_OOB)
            }
            _ => {
                inputs[3] = Value::Int64(-1);
                Some(TRAP_OOB)
            }
        };
        operands(&mut vm, &inputs);
        vm.budget.test_lower_limit(
            RuntimeResource::TemporaryBytes,
            vm.budget.used(RuntimeResource::TemporaryBytes),
        );
        if let Some(code) = code {
            refused(&mut vm, code, 4);
        } else {
            let cycles = vm.cycles;
            step(&mut vm).unwrap();
            assert_eq!(vm.cycles - cycles, 4);
            assert!(vm.operand_stack.is_empty());
        }
    }
}

#[test]
fn zero_budget_and_positive_overshoot_preserve_trap_priority_and_step_count() {
    for fail in [false, true] {
        let (mut vm, source, target) = pair(11, 10);
        operands(&mut vm, &copy_inputs(source, target, 10));
        if fail {
            vm.budget.test_lower_limit(
                RuntimeResource::TemporaryBytes,
                vm.budget.used(RuntimeResource::TemporaryBytes),
            );
        }
        let (pc, cycles, inputs) = (vm.pc, vm.cycles, vm.operand_stack.as_slice().to_vec());
        let report = vm.run_budget(0, &mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!((report.cycles_used, report.steps_executed), (0, 0));
        assert_eq!((vm.pc, vm.cycles), (pc, cycles));
        assert_eq!(vm.operand_stack.as_slice(), inputs);
        let report = vm.run_budget(1, &mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!((report.cycles_used, report.steps_executed), (24, if fail { 0 } else { 1 }));
        if fail {
            let LogicalFrameEndingReason::Trap(info) = report.reason else { panic!() };
            assert_eq!((info.code, info.opcode, info.pc), (TRAP_RESOURCE_LIMIT, 0xa9, pc as u32));
            assert_eq!(vm.operand_stack.as_slice(), inputs);
        } else {
            assert_eq!(report.reason, LogicalFrameEndingReason::BudgetExhausted);
        }
    }
}

#[test]
fn copied_groups_preserve_owners_and_references_through_collection_without_guest_growth() {
    for ty in [11, 12, 13, 14, 15, 16, 17] {
        let (mut vm, source, target) = pair(ty, 1);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let node = vm.heap.allocate_typed_struct(registry.clone(), TypeId(9)).unwrap();
        vm.push(Value::String(std::sync::Arc::from("copy owner"))).unwrap();
        let string = vm.pop().unwrap();
        let group = match ty {
            11 => vec![Value::Int32(7)],
            12 => vec![Value::Float(1.), Value::Float(2.)],
            13 => vec![Value::Int64(1), Value::Int64(2), Value::Int64(3)],
            14 => vec![string.clone()],
            15 => vec![Value::Int64(4), string.clone()],
            16 => vec![Value::HeapRef(node), Value::Int64(0)],
            _ => vec![Value::HeapRef(node)],
        };
        vm.heap.store_typed(&registry, source, 0, &group).unwrap();
        operands(&mut vm, &copy_inputs(source, target, 1));
        let objects = vm.heap.allocation_count();
        let guest = vm.budget.used(RuntimeResource::GuestBytes);
        for q in [
            RuntimeResource::GuestBytes,
            RuntimeResource::HandleSlots,
            RuntimeResource::AuxiliaryBytes,
        ] {
            vm.budget.test_lower_limit(q, vm.budget.used(q));
        }
        let cycles = vm.cycles;
        step(&mut vm).unwrap();
        assert_eq!(
            vm.cycles - cycles,
            match ty {
                12 | 15 | 16 => 8,
                13 => 10,
                _ => 6,
            }
        );
        assert_eq!(vm.heap.allocation_count(), objects);
        assert_eq!(vm.budget.used(RuntimeResource::GuestBytes), guest);
        assert_eq!(vm.heap.load_typed(&registry, target, 0).unwrap().as_slice(), group);
        drop(group);
        drop(string);
        vm.globals.clear();
        vm.globals.push(Value::HeapRef(target)).unwrap();
        vm.gc_alloc_threshold = 1;
        vm.handle_safepoint().unwrap();
        assert!(!vm.heap.is_valid(source));
        assert!(vm.heap.is_valid(target));
        if [16, 17].contains(&ty) {
            assert!(vm.heap.is_valid(node));
        }
        if [14, 15].contains(&ty) {
            assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 1);
        }
        // Remove all roots and collect using the actual session root traversal.
        vm.globals.clear();
        vm.last_gc_live_count = 0;
        vm.handle_safepoint().unwrap();
        assert_eq!(vm.heap.len(), 0);
        assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 0);
    }
}

#[test]
fn refused_copy_keeps_source_and_previous_target_native_owners_rooted() {
    let (mut vm, source, target) = pair(14, 1);
    let registry = vm.validated_image.as_ref().unwrap().registry().clone();
    for (array, text) in [(source, "candidate owner"), (target, "previous owner")] {
        vm.push(Value::String(std::sync::Arc::from(text))).unwrap();
        let value = vm.pop().unwrap();
        vm.heap.store_typed(&registry, array, 0, &[value]).unwrap();
    }
    operands(&mut vm, &copy_inputs(source, target, 1));
    let temporary = vm.budget.used(RuntimeResource::TemporaryBytes);
    vm.budget.test_lower_limit(RuntimeResource::TemporaryBytes, temporary);
    refused(&mut vm, TRAP_RESOURCE_LIMIT, 6);
    assert_eq!(
        vm.heap.load_typed(&registry, source, 0).unwrap().as_slice(),
        [Value::String(std::sync::Arc::from("candidate owner"))]
    );
    assert_eq!(
        vm.heap.load_typed(&registry, target, 0).unwrap().as_slice(),
        [Value::String(std::sync::Arc::from("previous owner"))]
    );
    vm.budget.test_lower_limit(
        RuntimeResource::TemporaryBytes,
        RuntimeLimits::default().get(RuntimeResource::TemporaryBytes),
    );
    vm.globals.clear(); // Failed operands are now the only session roots.
    vm.gc_alloc_threshold = 1;
    vm.handle_safepoint().unwrap();
    assert!(vm.heap.is_valid(source) && vm.heap.is_valid(target));
    assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 2);
    vm.operand_stack.clear();
    vm.last_gc_live_count = 0;
    vm.handle_safepoint().unwrap();
    assert_eq!(vm.heap.len(), 0);
    assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 0);
}
