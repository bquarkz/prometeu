use super::*;
use crate::{HostReturn, ValidatedProgramImage};
use prometeu_bytecode::load_limits::LoadBudget;
use prometeu_bytecode::registry::{
    BuiltinId as B, FunctionDecl, ImplementationDecl, NamedType, Registry, RegistryDeclarations,
    Signature, TypeDecl, TypeId, TypeKind,
};
use prometeu_bytecode::registry_codec::PbxModule;
use std::sync::Arc;

struct Native;
impl NativeInterface for Native {
    fn syscall(
        &mut self,
        _id: u32,
        _args: &[Value],
        _ret: &mut HostReturn,
        _ctx: &mut HostContext,
    ) -> Result<(), VmFault> {
        Ok(())
    }
}
fn op(code: &mut Vec<u8>, opcode: OpCode) {
    code.extend_from_slice(&(opcode as u16).to_le_bytes());
}
fn arg(code: &mut Vec<u8>, opcode: OpCode, argument: u32) {
    op(code, opcode);
    code.extend_from_slice(&argument.to_le_bytes());
}
fn function(
    offset: usize,
    len: usize,
    parameters: &[u32],
    results: &[u32],
    locals: u32,
    max: u32,
) -> FunctionDecl {
    FunctionDecl {
        lifecycle_role: Default::default(),
        captures: vec![],
        name: Some(format!("f{offset}")),
        code_offset: offset as u32,
        code_len: len as u32,
        local_slots: locals,
        max_stack_slots: max,
        signature: Signature {
            parameters: parameters
                .iter()
                .map(|&id| NamedType { type_id: TypeId(id), name: None })
                .collect(),
            results: results.iter().copied().map(TypeId).collect(),
        },
    }
}
fn image(code: &[u8], functions: Vec<FunctionDecl>) -> Arc<ValidatedProgramImage> {
    let kind = |kind| TypeDecl { name: None, kind };
    let mut types: Vec<_> =
        [B::INT32, B::INT64, B::FLOAT, B::BOOL, B::STRING, B::VEC2, B::COLOR, B::PIXEL, B::DYNAMIC]
            .into_iter()
            .map(|id| kind(TypeKind::Builtin(id)))
            .collect();
    types.extend([
        kind(TypeKind::Struct(vec![])),
        kind(TypeKind::Struct(vec![])),
        kind(TypeKind::Trait(vec![])),
        kind(TypeKind::Trait(vec![])),
        kind(TypeKind::Array(TypeId(0))),
        kind(TypeKind::Array(TypeId(3))),
    ]);
    let registry = Registry::resolve(
        RegistryDeclarations {
            types,
            functions,
            implementations: vec![
                ImplementationDecl { owner: TypeId(9), trait_id: TypeId(11), methods: vec![] },
                ImplementationDecl { owner: TypeId(9), trait_id: TypeId(12), methods: vec![] },
            ],
        },
        code.len(),
        &mut LoadBudget::new(Default::default()),
    )
    .unwrap();
    let bytes = PbxModule {
        registry: &registry,
        code,
        constants: &[],
        debug: None,
        exports: &[],
        syscalls: &[],
    }
    .serialize(&mut LoadBudget::new(Default::default()))
    .unwrap();
    ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), NONE).unwrap()
}
fn run(vm: &mut VirtualMachine) -> LogicalFrameEndingReason {
    vm.run_budget(1000, &mut Native, &mut HostContext::new(None)).unwrap().reason
}

fn dynamic_vm(
    operation: OpCode,
    target: u32,
    input_slots: usize,
    output_slots: usize,
    limits: RuntimeLimits,
) -> VirtualMachine {
    let mut code = vec![];
    for slot in 0..input_slots {
        arg(&mut code, OpCode::GetGlobal, slot as u32);
    }
    arg(&mut code, operation, target);
    op(&mut code, OpCode::Halt);
    let image = image(
        &code,
        vec![function(0, code.len(), &[], &[], 0, input_slots.max(output_slots) as u32)],
    );
    let mut vm = VirtualMachine::from_image(image, limits);
    vm.prepare_boot_call().unwrap();
    vm
}
fn load_globals_and_step(
    vm: &mut VirtualMachine,
    inputs: &[Value],
) -> Result<(), LogicalFrameEndingReason> {
    vm.globals.extend_from_slice(inputs).unwrap();
    for _ in inputs {
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    }
    let before = vm.cycles;
    let opcode = decode_next(vm.pc, &vm.program.rom).unwrap().opcode;
    let result = vm.step(&mut Native, &mut HostContext::new(None));
    let expected = match opcode {
        OpCode::DynPack => 8,
        OpCode::DynUnpack => 4,
        OpCode::DynCanUnpack => 3,
        OpCode::RefIsExact | OpCode::RefImplements | OpCode::RefCast => 4,
        OpCode::RefToTrait => 5,
        _ => panic!("not a typed conversion"),
    };
    assert_eq!(vm.cycles - before, expected);
    result
}

#[test]
fn decoded_dynamic_scalar_string_reference_and_null_paths_have_exact_attempt_costs() {
    for (ty, value) in [
        (0, Value::Int32(17)),
        (1, Value::Int64(17)),
        (2, Value::Float(17.)),
        (3, Value::Boolean(true)),
        (4, Value::String(Arc::from("shared"))),
        (4, Value::Null),
        (9, Value::Null),
        (13, Value::Null),
    ] {
        let mut pack = dynamic_vm(OpCode::DynPack, ty, 1, 2, RuntimeLimits::default());
        load_globals_and_step(&mut pack, std::slice::from_ref(&value)).unwrap();
        assert_eq!(pack.operand_stack.as_slice(), &[Value::Int64(ty.into()), value.clone()]);
        let pair = pack.operand_stack.as_slice();
        let mut unpack = dynamic_vm(OpCode::DynUnpack, ty, 2, 1, RuntimeLimits::default());
        load_globals_and_step(&mut unpack, pair).unwrap();
        assert_eq!(unpack.operand_stack.as_slice(), &[value]);
    }
    for (target, expected) in [(0, false), (4, true), (5, false), (8, true), (11, true)] {
        let mut vm = dynamic_vm(OpCode::DynCanUnpack, target, 2, 1, RuntimeLimits::default());
        load_globals_and_step(&mut vm, &[Value::Null, Value::Null]).unwrap();
        assert_eq!(vm.operand_stack.as_slice(), &[Value::Boolean(expected)]);
        assert_eq!(vm.heap.len(), 0); // Only the entry coroutine, no query allocation.
    }
}

#[test]
fn decoded_dynamic_box_roundtrip_and_identity_never_nest_boxes() {
    for (ty, values) in [
        (5, vec![Value::Float(1.), Value::Float(2.)]),
        (7, vec![Value::Int64(-1), Value::Int64(2), Value::Int64(u32::MAX as i64)]),
    ] {
        let mut code = vec![];
        for slot in 0..values.len() {
            arg(&mut code, OpCode::GetGlobal, slot as u32);
        }
        arg(&mut code, OpCode::DynPack, ty);
        arg(&mut code, OpCode::DynPack, 8);
        arg(&mut code, OpCode::DynUnpack, 8);
        arg(&mut code, OpCode::DynUnpack, ty);
        op(&mut code, OpCode::Halt);
        let image = image(&code, vec![function(0, code.len(), &[], &[], 0, 3)]);
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_boot_call().unwrap();
        load_globals_and_step(&mut vm, &values).unwrap();
        let heap_len = vm.heap.len();
        let boxed = vm.operand_stack[1].clone();
        for _ in 0..2 {
            let opcode = decode_next(vm.pc, &vm.program.rom).unwrap().opcode;
            let before = vm.cycles;
            vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
            assert_eq!(vm.cycles - before, if opcode == OpCode::DynPack { 8 } else { 4 });
            assert_eq!(vm.heap.len(), heap_len);
            assert_eq!(vm.operand_stack[1], boxed);
        }
        let before = vm.cycles;
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!(vm.cycles - before, 4);
        assert_eq!(vm.operand_stack.as_slice(), values.as_slice());
        assert_eq!(vm.heap.len(), 1);
    }
}

#[test]
fn decoded_trait_box_is_the_only_receiver_root_across_frame_sync_gc() {
    let mut code = vec![];
    arg(&mut code, OpCode::GetGlobal, 0);
    arg(&mut code, OpCode::GetGlobal, 1);
    arg(&mut code, OpCode::DynPack, 11);
    op(&mut code, OpCode::FrameSync);
    arg(&mut code, OpCode::DynUnpack, 11);
    op(&mut code, OpCode::Pop);
    op(&mut code, OpCode::Pop);
    op(&mut code, OpCode::FrameSync);
    op(&mut code, OpCode::Halt);
    let image = image(&code, vec![function(0, code.len(), &[], &[], 0, 2)]);
    let registry = image.registry().clone();
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    vm.prepare_boot_call().unwrap();
    let receiver = vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap();
    load_globals_and_step(&mut vm, &[Value::HeapRef(receiver), Value::Int64(0)]).unwrap();
    let Value::HeapRef(box_handle) = vm.operand_stack[1] else { panic!("box handle") };
    vm.globals.clear();
    vm.gc_alloc_threshold = 1;
    vm.last_gc_live_count = 0;
    assert!(matches!(
        vm.step(&mut Native, &mut HostContext::new(None)),
        Err(LogicalFrameEndingReason::FrameSync)
    ));
    assert!(vm.heap.is_valid(receiver));
    assert!(vm.heap.is_valid(box_handle));
    assert_eq!(vm.heap.len(), 2); // Immutable box and its receiver.
    vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    assert_eq!(vm.operand_stack.as_slice(), &[Value::HeapRef(receiver), Value::Int64(0)]);
    vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    // Force the next permitted GC even though no allocation occurred between safepoints.
    vm.last_gc_live_count = 0;
    assert!(matches!(
        vm.step(&mut Native, &mut HostContext::new(None)),
        Err(LogicalFrameEndingReason::FrameSync)
    ));
    assert!(!vm.heap.is_valid(receiver));
    assert!(!vm.heap.is_valid(box_handle));
    assert_eq!(vm.heap.len(), 0);
}

#[test]
fn decoded_dynamic_malformed_pairs_trap_once_without_consuming_source() {
    for operation in [OpCode::DynUnpack, OpCode::DynCanUnpack] {
        for pair in [
            vec![Value::Null, Value::Int32(3)],
            vec![Value::Int64(0), Value::Boolean(true)],
            vec![Value::Int64(8), Value::Null],
            vec![Value::Int64(-1), Value::Null],
            vec![Value::Int64(5), Value::HeapRef(HeapRef { index: 99, generation: 1 })],
        ] {
            let mut vm = dynamic_vm(operation, 0, 2, 1, RuntimeLimits::default());
            let result = load_globals_and_step(&mut vm, &pair);
            assert!(
                matches!(result,Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_TYPE || info.code==TRAP_INVALID_HANDLE)
            );
            assert_eq!(vm.operand_stack.as_slice(), pair.as_slice());
        }
    }
}

#[test]
fn decoded_box_quota_failure_leaves_unpacked_values_rooted_and_unchanged() {
    let mut vm = dynamic_vm(
        OpCode::DynPack,
        5,
        2,
        2,
        RuntimeLimits::default().lowered(RuntimeResource::HandleSlots, 0).unwrap(),
    );
    let input = [Value::Float(1.), Value::Float(2.)];
    let guest_before = vm.budget.used(RuntimeResource::GuestBytes);
    assert!(
        matches!(load_globals_and_step(&mut vm,&input),Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_RESOURCE_LIMIT)
    );
    assert_eq!(vm.operand_stack.as_slice(), &input);
    assert_eq!(vm.heap.len(), 0);
    assert_eq!(vm.budget.used(RuntimeResource::GuestBytes), guest_before);
}

#[test]
fn decoded_dynamic_preserves_present_struct_array_and_trait_identity_in_one_session() {
    for (ty, width) in [(9, 1), (13, 1), (11, 2)] {
        let mut code = vec![];
        for slot in 0..width {
            arg(&mut code, OpCode::GetGlobal, slot);
        }
        arg(&mut code, OpCode::DynPack, ty);
        arg(&mut code, OpCode::DynUnpack, ty);
        op(&mut code, OpCode::Halt);
        let image = image(&code, vec![function(0, code.len(), &[], &[], 0, 2)]);
        let registry = image.registry().clone();
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_boot_call().unwrap();
        let reference = if ty == 13 {
            vm.heap.allocate_typed_array(registry, TypeId(13), 4).unwrap()
        } else {
            vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap()
        };
        let values = if width == 2 {
            vec![Value::HeapRef(reference), Value::Int64(0)]
        } else {
            vec![Value::HeapRef(reference)]
        };
        let before = vm.heap.len();
        load_globals_and_step(&mut vm, &values).unwrap();
        assert_eq!(vm.heap.len(), before + if width == 2 { 1 } else { 0 });
        let cycles = vm.cycles;
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!(vm.cycles - cycles, 4);
        assert_eq!(vm.operand_stack.as_slice(), values.as_slice());
    }
}

#[test]
fn dynamic_query_consumes_pair_and_reports_fixed_cost_through_budget_report() {
    let mut vm = dynamic_vm(OpCode::DynCanUnpack, 0, 2, 1, RuntimeLimits::default());
    vm.globals.extend_from_slice(&[Value::Int64(0), Value::Int32(2)]).unwrap();
    for _ in 0..2 {
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    }
    let report = vm.run_budget(3, &mut Native, &mut HostContext::new(None)).unwrap();
    assert_eq!(report.cycles_used, 3);
    assert_eq!(report.steps_executed, 1);
    assert_eq!(report.reason, LogicalFrameEndingReason::BudgetExhausted);
    assert_eq!(vm.operand_stack.as_slice(), &[Value::Boolean(true)]);
}

fn reference_vm(operation: OpCode, source: u32, target: u32) -> VirtualMachine {
    let width = if matches!(source, 11 | 12) { 2 } else { 1 };
    let mut code = vec![];
    for slot in 0..width {
        arg(&mut code, OpCode::GetGlobal, slot);
    }
    arg(&mut code, operation, source);
    code.extend_from_slice(&target.to_le_bytes());
    op(&mut code, OpCode::Halt);
    let image = image(&code, vec![function(0, code.len(), &[], &[], 0, 2)]);
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    vm.prepare_boot_call().unwrap();
    vm
}

#[test]
fn decoded_cross_trait_conversion_and_concrete_cast_preserve_receiver_without_wrappers() {
    for (operation, target, expected) in [
        (OpCode::RefToTrait, 12, 1),
        (OpCode::RefCast, 9, 2),
        (OpCode::RefIsExact, 9, 3),
        (OpCode::RefImplements, 12, 3),
    ] {
        let mut vm = reference_vm(operation, 11, target);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let receiver = vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap();
        let before = vm.heap.len();
        load_globals_and_step(&mut vm, &[Value::HeapRef(receiver), Value::Int64(0)]).unwrap();
        let result = match expected {
            1 => vec![Value::HeapRef(receiver), Value::Int64(1)],
            2 => vec![Value::HeapRef(receiver)],
            _ => vec![Value::Boolean(true)],
        };
        assert_eq!(vm.operand_stack.as_slice(), result.as_slice());
        assert_eq!(vm.heap.len(), before);
    }
}

#[test]
fn decoded_null_queries_are_false_and_null_conversions_are_absent() {
    for (operation, target) in [
        (OpCode::RefIsExact, 9),
        (OpCode::RefImplements, 11),
        (OpCode::RefToTrait, 11),
        (OpCode::RefCast, 9),
    ] {
        for (source, input) in [(9, vec![Value::Null]), (12, vec![Value::Null, Value::Null])] {
            let mut vm = reference_vm(operation, source, target);
            load_globals_and_step(&mut vm, &input).unwrap();
            let expected = match operation {
                OpCode::RefIsExact | OpCode::RefImplements => vec![Value::Boolean(false)],
                OpCode::RefToTrait => vec![Value::Null, Value::Null],
                _ => vec![Value::Null],
            };
            assert_eq!(vm.operand_stack.as_slice(), expected.as_slice());
            assert_eq!(vm.heap.len(), 0);
        }
    }
}

#[test]
fn decoded_reference_malformed_source_never_becomes_false_or_null() {
    for (operation, target) in [
        (OpCode::RefIsExact, 9),
        (OpCode::RefImplements, 11),
        (OpCode::RefToTrait, 11),
        (OpCode::RefCast, 9),
    ] {
        for input in [
            vec![Value::Null, Value::Int64(0)],
            vec![Value::HeapRef(HeapRef { index: 99, generation: 1 }), Value::Int64(0)],
            vec![Value::HeapRef(HeapRef::NULL), Value::Int64(0)],
        ] {
            let mut vm = reference_vm(operation, 11, target);
            assert!(
                matches!(load_globals_and_step(&mut vm,&input),Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_TYPE || info.code==TRAP_INVALID_HANDLE)
            );
            assert_eq!(vm.operand_stack.as_slice(), input.as_slice());
        }
        let mut vm = reference_vm(operation, 11, target);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let receiver = vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap();
        let input = [Value::HeapRef(receiver), Value::Int64(1)]; // Implementation 1 belongs to trait 12, not source trait 11.
        assert!(
            matches!(load_globals_and_step(&mut vm,&input),Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_TYPE)
        );
        assert_eq!(vm.operand_stack.as_slice(), &input);
    }
}

#[test]
fn decoded_array_identity_is_invariant_and_arrays_have_no_trait_implementation() {
    for (operation, target, expected) in [
        (OpCode::RefIsExact, 13, true),
        (OpCode::RefIsExact, 14, false),
        (OpCode::RefImplements, 11, false),
    ] {
        let mut vm = reference_vm(operation, 13, target);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let array = vm.heap.allocate_typed_array(registry, TypeId(13), 3).unwrap();
        load_globals_and_step(&mut vm, &[Value::HeapRef(array)]).unwrap();
        assert_eq!(vm.operand_stack.as_slice(), &[Value::Boolean(expected)]);
    }
    for (operation, target) in [(OpCode::RefToTrait, 11), (OpCode::RefCast, 14)] {
        let mut vm = reference_vm(operation, 13, target);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let array = vm.heap.allocate_typed_array(registry, TypeId(13), 3).unwrap();
        let input = [Value::HeapRef(array)];
        assert!(
            matches!(load_globals_and_step(&mut vm,&input),Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_TYPE)
        );
        assert_eq!(vm.operand_stack.as_slice(), &input);
    }
}

#[test]
fn decoded_stale_handle_is_an_invalid_handle_even_when_target_type_differs() {
    for (operation, target) in [
        (OpCode::RefIsExact, 10),
        (OpCode::RefImplements, 12),
        (OpCode::RefToTrait, 12),
        (OpCode::RefCast, 10),
    ] {
        let mut vm = reference_vm(operation, 9, target);
        let registry = vm.validated_image.as_ref().unwrap().registry().clone();
        let receiver = vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap();
        vm.heap.mark_from_roots([]).unwrap();
        vm.heap.sweep();
        let input = [Value::HeapRef(receiver)];
        assert!(
            matches!(load_globals_and_step(&mut vm,&input),Err(LogicalFrameEndingReason::Trap(info)) if info.code==TRAP_INVALID_HANDLE)
        );
        assert_eq!(vm.operand_stack.as_slice(), &input);
    }
}

#[test]
fn decoded_string_add_accounts_content_and_preserves_inputs_on_quota_refusal() {
    let mut code = vec![];
    arg(&mut code, OpCode::GetLocal, 0);
    arg(&mut code, OpCode::GetLocal, 1);
    op(&mut code, OpCode::Add);
    op(&mut code, OpCode::Halt);
    let image = image(&code, vec![function(0, code.len(), &[4, 0], &[], 0, 2)]);
    for (ceiling, success) in [(4, false), (5, true)] {
        let mut vm = VirtualMachine::from_image(
            image.clone(),
            RuntimeLimits::default().lowered(RuntimeResource::StringBytes, ceiling).unwrap(),
        );
        vm.prepare_call_with_args("0", &[Value::String(Arc::from("é")), Value::Int32(7)]).unwrap();
        assert_eq!(vm.budget.used(RuntimeResource::StringBytes), 2);
        let result = run(&mut vm);
        if success {
            assert_eq!(result, LogicalFrameEndingReason::Halted);
            assert_eq!(vm.operand_stack.last(), Some(&Value::String(Arc::from("é7"))));
            assert_eq!(vm.budget.used(RuntimeResource::StringBytes), 5);
            assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 2);
        } else {
            assert!(
                matches!(result,LogicalFrameEndingReason::Trap(info) if info.code==TRAP_RESOURCE_LIMIT && info.pc==12)
            );
            assert_eq!(vm.operand_stack.len(), 4);
            assert_eq!(vm.operand_stack[2..], vm.operand_stack[..2]);
            assert_eq!(vm.budget.used(RuntimeResource::StringBytes), 2);
            assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 1);
        }
        assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), 0);
    }
}

#[test]
fn native_import_and_snapshot_retention_preserve_domain_across_session_close() {
    let image = image(&[1, 0], vec![function(0, 2, &[], &[], 0, 1)]);
    let mut vm = VirtualMachine::from_image(image.clone(), RuntimeLimits::default());
    let external: Arc<str> = Arc::from("same");
    vm.push(Value::String(external.clone())).unwrap();
    let Value::String(first) = &vm.operand_stack[0] else { panic!() };
    let first = first.clone();
    assert!(!Arc::ptr_eq(&first, &external));
    vm.push(Value::String(first.clone())).unwrap();
    assert_eq!(vm.budget.used(RuntimeResource::StringBytes), 4);
    let snapshot = vm.operand_stack_top(2);
    assert_eq!(snapshot.retained_domains(), 1);
    let budget = vm.budget.clone();
    drop(first);
    drop(vm);
    assert_eq!(budget.used(RuntimeResource::StringBytes), 4);
    let retained = snapshot.clone();
    drop(snapshot);
    assert_eq!(budget.used(RuntimeResource::StringAllocations), 1);
    let mut destination = VirtualMachine::from_image(image, RuntimeLimits::default());
    destination.push(retained[0].clone()).unwrap();
    let (Value::String(source), Value::String(imported)) =
        (&retained[0], &destination.operand_stack[0])
    else {
        panic!()
    };
    assert!(!Arc::ptr_eq(source, imported));
    assert_eq!(destination.budget.used(RuntimeResource::StringBytes), 4);
    drop(retained);
    assert_eq!(budget.used(RuntimeResource::StringBytes), 0);
    assert_eq!(budget.used(RuntimeResource::StringAllocations), 0);
}

#[test]
fn native_string_failures_cannot_publish_partial_results_even_if_handler_ignores_error() {
    struct ReturnsString;
    impl NativeInterface for ReturnsString {
        fn syscall(
            &mut self,
            _id: u32,
            _args: &[Value],
            ret: &mut HostReturn,
            _ctx: &mut HostContext,
        ) -> Result<(), VmFault> {
            let _ = ret.push_string("abc");
            Ok(())
        }
    }
    let code = prometeu_bytecode::assemble("HOSTCALL 0\nHALT").unwrap();
    let mut program =
        prometeu_test_support::program::TestProgram::single(code, Default::default(), 0, 1);
    program.syscalls = vec![prometeu_bytecode::model::SyscallDecl {
        module: "system".into(),
        name: "play_register".into(),
        version: 1,
        arg_slots: 0,
        ret_slots: 1,
    }];
    let image = crate::ValidatedProgramImage::load(
        &program.serialize(),
        &mut LoadBudget::new(Default::default()),
        prometeu_hal::syscalls::caps::SYSTEM,
    )
    .unwrap();
    let mut vm = VirtualMachine::from_image(
        image,
        RuntimeLimits::default().lowered(RuntimeResource::StringBytes, 2).unwrap(),
    );
    vm.prepare_boot_call().unwrap();
    let report = vm.run_budget(100, &mut ReturnsString, &mut HostContext::new(None)).unwrap();
    // This synthetic native implementation tests the bounded writer, not the
    // play_register handler's ordinary status semantic contract.
    assert!(
        matches!(report.reason,LogicalFrameEndingReason::Trap(info) if info.code==TRAP_RESOURCE_LIMIT && info.pc==0 && info.resource.is_some_and(|resource|resource.resource==RuntimeResource::StringBytes && resource.requested==3 && resource.limit==2))
    );
    assert!(vm.operand_stack.is_empty());
    assert_eq!(vm.budget.used(RuntimeResource::StringBytes), 0);
    assert_eq!(vm.budget.used(RuntimeResource::StringAllocations), 0);
}

#[test]
fn typed_sessions_share_image_but_have_independent_execution_and_heap() {
    let image = image(&[1, 0], vec![function(0, 2, &[], &[], 0, 0)]);
    let mut first = VirtualMachine::from_image(image.clone(), RuntimeLimits::default());
    let mut second = VirtualMachine::from_image(image.clone(), RuntimeLimits::default());
    assert!(Arc::ptr_eq(&first.program.rom, &second.program.rom));
    assert!(Arc::ptr_eq(&first.program.constant_pool, &second.program.constant_pool));
    first.prepare_boot_call().unwrap();
    second.prepare_boot_call().unwrap();
    assert_eq!(run(&mut first), LogicalFrameEndingReason::Halted);
    assert!(!second.halted);
    assert_eq!(second.pc, 0);
    drop(first);
    drop(image);
    assert_eq!(run(&mut second), LogicalFrameEndingReason::Halted);
}

#[test]
fn entry_rejects_bad_complete_groups_before_frame_or_heap_publication() {
    let image = image(&[1, 0], vec![function(0, 2, &[5, 8], &[], 2, 0)]);
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    for args in [
        vec![],
        vec![Value::Float(1.), Value::Int32(2), Value::Null, Value::Null],
        vec![Value::Float(1.), Value::Float(2.), Value::Int64(0), Value::Boolean(true)],
    ] {
        assert!(matches!(
            vm.prepare_call_with_args("0", &args),
            Err(VmInitError::EntrypointArgumentsInvalid { trap_code: TRAP_TYPE, .. })
        ));
        assert_eq!(vm.heap.len(), 0);
        assert!(vm.call_stack.is_empty());
        assert!(vm.operand_stack.is_empty());
        assert_eq!(vm.budget.used(RuntimeResource::AuxiliaryBytes), 0);
    }
    vm.prepare_call_with_args("0", &[Value::Float(1.), Value::Float(2.), Value::Null, Value::Null])
        .unwrap();
    assert_eq!(&vm.operand_stack[4..], &[Value::Null, Value::Null]);
    assert!(vm.pop().is_err()); // A generic pop cannot consume parameters/locals.
}

#[test]
fn unknown_at_call_is_checked_after_branch_merge_without_publishing_bad_frame() {
    let mut code = vec![];
    arg(&mut code, OpCode::GetLocal, 0);
    let branch = code.len();
    arg(&mut code, OpCode::JmpIfTrue, 0);
    arg(&mut code, OpCode::PushI32, 17);
    let jump = code.len();
    arg(&mut code, OpCode::Jmp, 0);
    let right = code.len();
    op(&mut code, OpCode::PushBool);
    code.push(1);
    let join = code.len();
    arg(&mut code, OpCode::Call, 1);
    op(&mut code, OpCode::Halt);
    let end = code.len();
    op(&mut code, OpCode::Ret);
    code[branch + 2..branch + 6].copy_from_slice(&(right as u32).to_le_bytes());
    code[jump + 2..jump + 6].copy_from_slice(&(join as u32).to_le_bytes());
    let image =
        image(&code, vec![function(0, end, &[3], &[], 0, 1), function(end, 2, &[0], &[], 0, 0)]);
    for (condition, success) in [(false, true), (true, false)] {
        let mut vm = VirtualMachine::from_image(image.clone(), RuntimeLimits::default());
        vm.prepare_call_with_args("0", &[Value::Boolean(condition)]).unwrap();
        let result = run(&mut vm);
        if success {
            assert_eq!(result, LogicalFrameEndingReason::Halted);
        } else {
            assert!(
                matches!(result,LogicalFrameEndingReason::Trap(info) if info.code==TRAP_TYPE && info.pc==join as u32 && info.opcode==OpCode::Call as u16)
            );
            assert_eq!(vm.call_stack.len(), 1);
            assert_eq!(vm.operand_stack.last(), Some(&Value::Boolean(true)));
        }
    }
}

#[test]
fn ordered_multi_group_return_preserves_native_owners_and_receiver_identity() {
    let mut code = vec![];
    // vec2, trait, Dynamic and string occupy seven slots together.
    for slot in 0..7 {
        arg(&mut code, OpCode::GetLocal, slot);
    }
    op(&mut code, OpCode::Ret);
    let image = image(&code, vec![function(0, code.len(), &[5, 11, 8, 4], &[5, 11, 8, 4], 2, 7)]);
    let registry = image.registry().clone();
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    let receiver = vm.heap.allocate_typed_struct(registry, TypeId(9)).unwrap();
    let text: Arc<str> = Arc::from("retained");
    let args = [
        Value::Float(1.),
        Value::Float(2.),
        Value::HeapRef(receiver),
        Value::Int64(0),
        Value::Int64(0),
        Value::Int32(17),
        Value::String(text.clone()),
    ];
    vm.prepare_call_with_args("0", &args).unwrap();
    let Value::String(imported) = &vm.operand_stack[6] else { panic!() };
    let imported = imported.clone();
    assert!(!Arc::ptr_eq(&imported, &text));
    assert_eq!(run(&mut vm), LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack.as_slice(), &args);
    assert!(vm.call_stack.is_empty());
    let Value::String(returned) = &vm.operand_stack[6] else { panic!() };
    assert!(Arc::ptr_eq(returned, &imported));
}

#[test]
fn unknown_return_refusal_keeps_frame_but_valid_return_needs_no_scratch() {
    let mut code = vec![];
    arg(&mut code, OpCode::GetGlobal, 0);
    op(&mut code, OpCode::Ret);
    let image = image(&code, vec![function(0, code.len(), &[], &[0], 0, 1)]);
    for value in [Value::Boolean(true), Value::Int32(3)] {
        let limits = RuntimeLimits::default().lowered(RuntimeResource::TemporaryBytes, 0).unwrap();
        let mut vm = VirtualMachine::from_image(image.clone(), limits);
        vm.prepare_boot_call().unwrap();
        vm.globals.push(value.clone()).unwrap();
        let result = run(&mut vm);
        if matches!(value, Value::Boolean(_)) {
            assert!(
                matches!(result, LogicalFrameEndingReason::Trap(info) if info.code == TRAP_TYPE && info.pc == 6)
            );
            assert_eq!(vm.call_stack.len(), 1);
        } else {
            assert_eq!(result, LogicalFrameEndingReason::EndOfRom);
            assert!(vm.call_stack.is_empty());
        }
        assert_eq!(vm.operand_stack.as_slice(), &[value]);
        assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), 0);
    }
}

#[test]
fn direct_call_returns_zero_or_one_result_and_initializes_generic_locals() {
    for results in [&[][..], &[0][..]] {
        let mut code = vec![];
        arg(&mut code, OpCode::Call, 1);
        op(&mut code, OpCode::Halt);
        let end = code.len();
        if !results.is_empty() {
            arg(&mut code, OpCode::PushI32, 42);
        }
        op(&mut code, OpCode::Ret);
        let image = image(
            &code,
            vec![
                function(0, end, &[], &[], 0, 1),
                function(end, code.len() - end, &[], results, 3, results.len() as u32),
            ],
        );
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_boot_call().unwrap();
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!(vm.call_stack.len(), 2);
        assert_eq!(vm.operand_stack.as_slice(), &[Value::Null, Value::Null, Value::Null]);
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::Halted);
        assert_eq!(vm.operand_stack.len(), results.len());
        if !results.is_empty() {
            assert_eq!(vm.operand_stack[0], Value::Int32(42));
        }
    }
}

#[test]
fn call_growth_refusal_does_not_publish_frame_or_keep_provisional_capacity() {
    let mut code = vec![];
    arg(&mut code, OpCode::Call, 1);
    op(&mut code, OpCode::Halt);
    let end = code.len();
    op(&mut code, OpCode::Ret);
    let image =
        image(&code, vec![function(0, end, &[], &[], 0, 0), function(end, 2, &[], &[], 100, 0)]);
    let mut vm = VirtualMachine::from_image(
        image,
        RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, 2048).unwrap(),
    );
    vm.prepare_boot_call().unwrap();
    let before = vm.budget.used(RuntimeResource::AuxiliaryBytes);
    assert!(
        matches!(run(&mut vm),LogicalFrameEndingReason::Trap(info) if info.code==TRAP_RESOURCE_LIMIT && info.pc==0)
    );
    assert_eq!(vm.call_stack.len(), 1);
    assert!(vm.operand_stack.is_empty());
    assert_eq!(vm.budget.used(RuntimeResource::AuxiliaryBytes), before);
    assert_eq!(vm.budget.used(RuntimeResource::TemporaryBytes), 0);
}

mod lifecycle_tests {
    use super::*;
    use prometeu_bytecode::registry::LifecycleRole;

    fn machine(hook: Vec<u8>) -> VirtualMachine {
        let mut code = vec![];
        arg(&mut code, OpCode::PushI32, 17);
        op(&mut code, OpCode::FrameSync);
        arg(&mut code, OpCode::SetGlobal, 0);
        op(&mut code, OpCode::Ret);
        let len = code.len();
        code.extend(&hook);
        let mut callback = function(len, hook.len(), &[], &[], 0, 8);
        callback.lifecycle_role = LifecycleRole::BeforePause;
        let image = image(&code, vec![function(0, len, &[], &[], 0, 8), callback]);
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_boot_call().unwrap();
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::FrameSync);
        vm
    }

    #[test]
    fn lifecycle_preserves_continuation_and_does_not_run_gameplay_after_return() {
        let mut hook = vec![];
        arg(&mut hook, OpCode::PushI32, 42);
        arg(&mut hook, OpCode::SetGlobal, 1);
        op(&mut hook, OpCode::Ret);
        let mut vm = machine(hook);
        let pc = vm.pc;
        let depth = vm.call_stack.len();
        let stack = vm.operand_stack.to_vec();
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).is_err());
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::LifecycleComplete);
        assert_eq!(vm.pc, pc);
        assert_eq!(vm.call_stack.len(), depth);
        assert_eq!(&vm.operand_stack[..], stack.as_slice());
        assert_eq!(vm.globals[1], Value::Int32(42));
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::EndOfRom);
        assert_eq!(vm.globals[0], Value::Int32(17));
        assert!(!vm.begin_lifecycle(LifecycleRole::BeforeResume).unwrap());
    }

    #[test]
    fn lifecycle_budget_survives_slices_breakpoints_and_single_steps() {
        let mut hook = vec![];
        arg(&mut hook, OpCode::Jmp, 0);
        let mut vm = machine(hook);
        vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
        vm.insert_breakpoint(vm.pc);
        let rep = vm.run_budget(u64::MAX, &mut Native, &mut HostContext::new(None)).unwrap();
        assert_eq!(rep.reason, LogicalFrameEndingReason::Breakpoint);
        assert_eq!(rep.cycles_used, 0);
        let before = vm.lifecycle_remaining_cycles().unwrap();
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
        assert!(vm.lifecycle_remaining_cycles().unwrap() < before);
        vm.breakpoints.clear();
        let mut total = VirtualMachine::LIFECYCLE_CYCLES - vm.lifecycle_remaining_cycles().unwrap();
        loop {
            let rep = vm.run_budget(u64::MAX, &mut Native, &mut HostContext::new(None)).unwrap();
            assert!(rep.cycles_used <= VirtualMachine::LIFECYCLE_SLICE + OpCode::Jmp.cycles());
            total += rep.cycles_used;
            if let LogicalFrameEndingReason::Panic(message) = rep.reason {
                assert!(message.contains("total cycle budget"));
                break;
            }
            assert_eq!(rep.reason, LogicalFrameEndingReason::BudgetExhausted);
        }
        assert!(total >= VirtualMachine::LIFECYCLE_CYCLES);
        let pc = vm.pc;
        assert!(vm.step(&mut Native, &mut HostContext::new(None)).is_err());
        assert_eq!(vm.pc, pc);
    }

    #[test]
    fn lifecycle_normal_return_wins_at_budget_boundary_and_halt_does_not_complete() {
        for remaining in [1, OpCode::Ret.cycles()] {
            let mut hook = vec![];
            op(&mut hook, OpCode::Ret);
            let mut vm = machine(hook);
            vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
            vm.lifecycle.as_mut().unwrap().remaining = remaining;
            assert_eq!(run(&mut vm), LogicalFrameEndingReason::LifecycleComplete);
        }
        let mut hook = vec![];
        op(&mut hook, OpCode::Halt);
        let mut vm = machine(hook);
        vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::Halted);
        assert!(vm.lifecycle_active());
    }

    #[test]
    fn lifecycle_forbids_frame_sync_and_preserves_failure() {
        let mut hook = vec![];
        op(&mut hook, OpCode::FrameSync);
        op(&mut hook, OpCode::Ret);
        let mut vm = machine(hook);
        vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
        let reason = run(&mut vm);
        assert!(
            matches!(&reason, LogicalFrameEndingReason::Trap(t) if t.message.contains("FRAME_SYNC"))
        );
        assert_eq!(run(&mut vm), reason);
    }
    #[test]
    fn lifecycle_nested_calls_keep_saved_roots_and_branch_returns_stop_at_boundary() {
        let main = prometeu_bytecode::assembler::assemble("FRAME_SYNC\nRET").unwrap();
        let hook = prometeu_bytecode::assembler::assemble("CALL 2\nJMP 12").unwrap();
        for callee_source in ["PUSH_I32 9\nSET_GLOBAL 0\nRET", "FRAME_SYNC\nRET"] {
            let callee = prometeu_bytecode::assembler::assemble(callee_source).unwrap();
            let mut callback = function(main.len(), hook.len(), &[], &[], 0, 8);
            callback.lifecycle_role = LifecycleRole::BeforePause;
            let code = [main.as_slice(), hook.as_slice(), callee.as_slice()].concat();
            let image = image(
                &code,
                vec![
                    function(0, main.len(), &[], &[], 0, 8),
                    callback,
                    function(main.len() + hook.len(), callee.len(), &[], &[], 0, 8),
                ],
            );
            let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
            vm.prepare_boot_call().unwrap();
            assert_eq!(run(&mut vm), LogicalFrameEndingReason::FrameSync);
            let retained = vm.heap.alloc_closure(0, &[]).unwrap();
            vm.operand_stack.push(Value::HeapRef(retained)).unwrap();
            vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
            vm.gc_alloc_threshold = 1;
            vm.handle_safepoint().unwrap();
            assert!(vm.heap.is_valid(retained));
            let result = run(&mut vm);
            if callee_source.starts_with("FRAME_SYNC") {
                assert!(matches!(result, LogicalFrameEndingReason::Trap(_)));
            } else {
                assert_eq!(result, LogicalFrameEndingReason::LifecycleComplete);
                assert_eq!(vm.call_stack.len(), 1);
                assert_eq!(vm.operand_stack.last(), Some(&Value::HeapRef(retained)));
                assert_eq!(vm.globals[0], Value::Int32(9));
            }
        }
    }

    #[test]
    fn lifecycle_entry_quota_refusal_is_transactional_and_empty_context_is_supported() {
        let mut vm = machine(prometeu_bytecode::assembler::assemble("RET").unwrap());
        let image = vm.validated_image.clone().unwrap();
        let limits = RuntimeLimits::default().lowered(RuntimeResource::CallDepth, 1).unwrap();
        vm = VirtualMachine::from_image(image.clone(), limits);
        vm.prepare_boot_call().unwrap();
        let pc = vm.pc;
        let stack = vm.operand_stack.to_vec();
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).is_err());
        assert_eq!(vm.pc, pc);
        assert_eq!(&vm.operand_stack[..], stack.as_slice());
        assert_eq!(vm.call_stack.len(), 1);
        assert!(!vm.lifecycle_active());
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        let halted = vm.halted;
        let pc = vm.pc;
        vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap();
        assert_eq!(run(&mut vm), LogicalFrameEndingReason::LifecycleComplete);
        assert_eq!(vm.pc, pc);
        assert_eq!(vm.halted, halted);
        assert!(vm.call_stack.is_empty());
    }
}

#[test]
fn native_byte_carrier_validates_entire_input_before_copy_and_charges_work() {
    use prometeu_hal::host_return::GuestByteArrays;
    let mut code = Vec::new();
    op(&mut code, OpCode::Halt);
    let image = image(&code, vec![function(0, code.len(), &[], &[], 0, 0)]);
    let registry = image.registry().clone();
    let mut vm = VirtualMachine::default();
    let handle = vm.heap.allocate_typed_array(registry.clone(), TypeId(13), 3).unwrap();
    vm.heap.store_typed(&registry, handle, 0, &[Value::Int32(255)]).unwrap();
    vm.heap.store_typed(&registry, handle, 2, &[Value::Int32(256)]).unwrap();
    let wrong = vm.heap.allocate_typed_array(registry.clone(), TypeId(14), 3).unwrap();
    let mut access = super::native_arrays::SessionArrays {
        heap: &mut vm.heap,
        registry: Some(&registry),
        work: 0,
    };
    let mut out = [17; 3];
    assert!(access.read(handle, 0, &mut out).is_err());
    assert_eq!(out, [17; 3]);
    assert!(access.validate(wrong, 0, 3).is_err());
    assert!(access.write(handle, 2, &[1, 2]).is_err());
    access.write(handle, 2, &[42]).unwrap();
    access.read(handle, 0, &mut out).unwrap();
    assert_eq!(out, [255, 0, 42]);
    assert!(access.work >= 12);
}
