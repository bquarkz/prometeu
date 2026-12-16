mod support {
    pub mod callables;
}
use prometeu_bytecode::{
    Value,
    load_limits::{LoadCode, LoadReason},
    registry::*,
};
use prometeu_vm::{
    LogicalFrameEndingReason, VirtualMachine, VmInitError,
    resource_budget::{RuntimeLimits, RuntimeResource},
};
use support::callables::*;
#[test]
fn captures_are_not_public_parameters_and_survive_creator_return() {
    let mut vm = vm(&[
        ("CALL 1\nSET_GLOBAL 0\nGET_GLOBAL 0\nCALL_CLOSURE 4\nRET", sig(&[], &[0]), vec![]),
        ("PUSH_I32 42\nMAKE_CLOSURE fn=2,type=4\nRET", sig(&[], &[4]), vec![]),
        ("GET_CAPTURE 0\nRET", sig(&[], &[0]), vec![TypeId(0)]),
    ]);
    assert_eq!(run(&mut vm, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack_top(1).to_vec(), vec![Value::Int32(42)]);
}

#[test]
fn factory_returns_two_callbacks_sharing_a_mutable_cell() {
    let factory = "STRUCT_NEW 5\nSET_LOCAL 0\nGET_LOCAL 0\nMAKE_CLOSURE fn=2,type=4\nGET_LOCAL 0\nMAKE_CLOSURE fn=3,type=4\nRET";
    let increment = "GET_CAPTURE 0\nDUP\nSTRUCT_GET type=5,field=0\nPUSH_I32 1\nADD\nSTRUCT_SET type=5,field=0\nGET_CAPTURE 0\nSTRUCT_GET type=5,field=0\nRET";
    let mut vm = vm(&[
        (
            "CALL 1\nSET_GLOBAL 1\nSET_GLOBAL 0\nGET_GLOBAL 0\nCALL_CLOSURE 4\nPOP\nGET_GLOBAL 0\nCALL_CLOSURE 4\nPOP\nGET_GLOBAL 1\nCALL_CLOSURE 4\nRET",
            sig(&[], &[0]),
            vec![],
        ),
        (factory, sig(&[], &[4, 4]), vec![]),
        (increment, sig(&[], &[0]), vec![TypeId(5)]),
        ("GET_CAPTURE 0\nSTRUCT_GET type=5,field=0\nRET", sig(&[], &[0]), vec![TypeId(5)]),
    ]);
    assert_eq!(run(&mut vm, 10000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack_top(1).to_vec(), vec![Value::Int32(2)]);
}

#[test]
fn independent_factories_do_not_share_mutable_cells() {
    let factory = "STRUCT_NEW 5\nSET_LOCAL 0\nGET_LOCAL 0\nMAKE_CLOSURE fn=2,type=4\nGET_LOCAL 0\nMAKE_CLOSURE fn=3,type=4\nRET";
    let increment = "GET_CAPTURE 0\nDUP\nSTRUCT_GET type=5,field=0\nPUSH_I32 1\nADD\nSTRUCT_SET type=5,field=0\nGET_CAPTURE 0\nSTRUCT_GET type=5,field=0\nRET";
    let root = "CALL 1\nSET_GLOBAL 1\nSET_GLOBAL 0\nCALL 1\nSET_GLOBAL 3\nSET_GLOBAL 2\nGET_GLOBAL 0\nCALL_CLOSURE 4\nPOP\nGET_GLOBAL 1\nCALL_CLOSURE 4\nGET_GLOBAL 3\nCALL_CLOSURE 4\nRET";
    let mut v = vm(&[
        (root, sig(&[], &[0, 0]), vec![]),
        (factory, sig(&[], &[4, 4]), vec![]),
        (increment, sig(&[], &[0]), vec![TypeId(5)]),
        ("GET_CAPTURE 0\nSTRUCT_GET type=5,field=0\nRET", sig(&[], &[0]), vec![TypeId(5)]),
    ]);
    assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(v.operand_stack_top(2), vec![Value::Int32(0), Value::Int32(1)]);
}

#[test]
fn captured_direct_calls_and_invalid_capture_indices_reject_at_load() {
    for (root, body, captures, reason) in [
        ("CALL 1\nRET", "GET_CAPTURE 0\nRET", vec![TypeId(0)], LoadReason::CapturedDirectCall),
        (
            "PUSH_I32 1\nMAKE_CLOSURE fn=1,type=4\nCALL_CLOSURE 4\nRET",
            "GET_CAPTURE 1\nRET",
            vec![TypeId(0)],
            LoadReason::CaptureIndex,
        ),
    ] {
        assert!(
            matches!(image(&[(root,sig(&[],&[0]),vec![]),(body,sig(&[],&[0]),captures)],vec![]),Err(VmInitError::RegistryLoadFailed(e)) if e.reason==reason)
        );
    }
}

#[test]
fn host_cannot_prepare_a_capturing_body_or_capturant_trait_implementation() {
    let image = image(
        &[("RET", sig(&[], &[]), vec![]), ("GET_CAPTURE 0\nRET", sig(&[], &[0]), vec![TypeId(0)])],
        vec![],
    )
    .unwrap();
    let mut v = VirtualMachine::from_image(image, Default::default());
    assert!(
        matches!(v.prepare_call("1"),Err(VmInitError::RegistryLoadFailed(e)) if e.code==LoadCode::InvalidEntrypoint && e.reason==LoadReason::CapturedDirectCall)
    );
    let result = support::callables::image(
        &[("RET", sig(&[], &[]), vec![]), ("GET_CAPTURE 0\nRET", sig(&[5], &[0]), vec![TypeId(0)])],
        vec![ImplementationDecl {
            owner: TypeId(5),
            trait_id: TypeId(7),
            methods: vec![FunctionId(1)],
        }],
    );
    assert!(
        matches!(result,Err(VmInitError::RegistryLoadFailed(e)) if e.code==LoadCode::InvalidRegistry && e.reason==LoadReason::CapturedDirectCall)
    );
}

#[test]
fn sync_and_gc_retain_active_frame_environment_after_fn_operand_is_consumed() {
    let mut body = "MAKE_CLOSURE fn=2,type=4\nPOP\n".repeat(1030);
    body.push_str("FRAME_SYNC\nGET_CAPTURE 0\nRET");
    let mut vm = vm(&[
        ("PUSH_I32 73\nMAKE_CLOSURE fn=1,type=4\nCALL_CLOSURE 4\nRET", sig(&[], &[0]), vec![]),
        (&body, sig(&[], &[0]), vec![TypeId(0)]),
        ("PUSH_I32 1\nRET", sig(&[], &[0]), vec![]),
    ]);
    assert_eq!(run(&mut vm, 100000).reason, LogicalFrameEndingReason::FrameSync);
    assert_eq!(vm.heap().len(), 1);
    assert!(!vm.call_stack_is_empty());
    assert_eq!(run(&mut vm, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack_top(1).to_vec(), vec![Value::Int32(73)]);
}

#[test]
fn recurring_roots_use_no_heap_execution_objects_or_handle_quota() {
    let image = image(&[("RET", sig(&[], &[]), vec![])], vec![]).unwrap();
    let limits = RuntimeLimits::default().lowered(RuntimeResource::HandleSlots, 0).unwrap();
    let mut vm = VirtualMachine::from_image(image, limits);
    for _ in 0..3000 {
        vm.prepare_boot_call().unwrap();
        assert_eq!(run(&mut vm, 20).reason, LogicalFrameEndingReason::EndOfRom);
    }
    assert_eq!(vm.heap().allocation_count(), 0);
    assert_eq!(vm.heap().len(), 0);
}

#[test]
fn logical_result_groups_distinguish_equal_width_signatures_at_load() {
    let result = image(
        &[
            ("MAKE_CLOSURE fn=1,type=14\nPOP\nRET", sig(&[], &[]), vec![]),
            (
                "PUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nRET",
                sig(&[], &[2]),
                vec![],
            ),
        ],
        vec![],
    );
    assert!(
        matches!(result,Err(VmInitError::RegistryLoadFailed(e)) if e.code==LoadCode::InvalidCode && e.reason==LoadReason::Signature)
    );
}

#[test]
fn trait_dispatch_selects_exact_receiver_first_implementation() {
    let bodies = [
        (
            "STRUCT_NEW 5\nREF_TO_TRAIT source=5,target=7\nCALL_TRAIT type=7,method=0\nSTRUCT_NEW 8\nREF_TO_TRAIT source=8,target=7\nCALL_TRAIT type=7,method=0\nADD\nRET",
            sig(&[], &[0]),
            vec![],
        ),
        ("PUSH_I32 10\nRET", sig(&[5], &[0]), vec![]),
        ("PUSH_I32 20\nRET", sig(&[8], &[0]), vec![]),
    ];
    let impls = vec![
        ImplementationDecl { owner: TypeId(5), trait_id: TypeId(7), methods: vec![FunctionId(1)] },
        ImplementationDecl { owner: TypeId(8), trait_id: TypeId(7), methods: vec![FunctionId(2)] },
    ];
    let mut vm =
        VirtualMachine::from_image(image(&bodies, impls).unwrap(), RuntimeLimits::default());
    vm.prepare_boot_call().unwrap();
    assert_eq!(run(&mut vm, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack_top(1).to_vec(), vec![Value::Int32(30)]);
}

#[test]
fn fn_survives_struct_array_dynamic_storage_and_pass_return() {
    let source = "STRUCT_NEW 15\nSET_LOCAL 0\nGET_LOCAL 0\nMAKE_CLOSURE fn=2,type=4\nSTRUCT_SET type=15,field=0\nPUSH_I64 1\nARRAY_NEW 10\nSET_LOCAL 1\nGET_LOCAL 1\nPUSH_I64 0\nGET_LOCAL 0\nSTRUCT_GET type=15,field=0\nARRAY_SET 10\nGET_LOCAL 1\nPUSH_I64 0\nARRAY_GET 10\nDYN_PACK 4\nDYN_UNPACK 4\nCALL 1\nCALL_CLOSURE 4\nRET";
    let mut v = vm(&[
        (source, sig(&[], &[0]), vec![]),
        ("GET_LOCAL 0\nRET", sig(&[4], &[4]), vec![]),
        ("PUSH_I32 81\nRET", sig(&[], &[0]), vec![]),
    ]);
    assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(v.operand_stack_top(1), vec![Value::Int32(81)]);
}

#[test]
fn branch_selects_unknown_concrete_target_under_one_signature() {
    for selected in [false, true] {
        let mut code = prometeu_bytecode::assemble(&format!(
            "PUSH_BOOL {}\nJMP_IF_FALSE 0\nMAKE_CLOSURE fn=1,type=4\nJMP 0",
            u8::from(selected)
        ))
        .unwrap();
        let otherwise = code.len() as u32;
        code.extend(prometeu_bytecode::assemble("MAKE_CLOSURE fn=2,type=4").unwrap());
        let join = code.len() as u32;
        code.extend(prometeu_bytecode::assemble("CALL_CLOSURE 4\nRET").unwrap());
        code[5..9].copy_from_slice(&otherwise.to_le_bytes());
        code[21..25].copy_from_slice(&join.to_le_bytes());
        let source = prometeu_bytecode::disassemble(&code).unwrap();
        let mut v = vm(&[
            (&source, sig(&[], &[0]), vec![]),
            ("PUSH_I32 12\nRET", sig(&[], &[0]), vec![]),
            ("PUSH_I32 34\nRET", sig(&[], &[0]), vec![]),
        ]);
        assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
        assert_eq!(v.operand_stack_top(1), vec![Value::Int32(if selected { 12 } else { 34 })]);
    }
}

#[test]
fn bound_trait_receiver_adapter_keeps_view_in_capture_environment() {
    let bodies = [
        (
            "STRUCT_NEW 5\nREF_TO_TRAIT source=5,target=7\nMAKE_CLOSURE fn=2,type=4\nCALL_CLOSURE 4\nRET",
            sig(&[], &[0]),
            vec![],
        ),
        ("PUSH_I32 91\nRET", sig(&[5], &[0]), vec![]),
        ("GET_CAPTURE 0\nCALL_TRAIT type=7,method=0\nRET", sig(&[], &[0]), vec![TypeId(7)]),
    ];
    let implementation =
        ImplementationDecl { owner: TypeId(5), trait_id: TypeId(7), methods: vec![FunctionId(1)] };
    let mut v = VirtualMachine::from_image(
        image(&bodies, vec![implementation]).unwrap(),
        Default::default(),
    );
    v.prepare_boot_call().unwrap();
    assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(v.operand_stack_top(1), vec![Value::Int32(91)]);
}

#[test]
fn native_string_capture_survives_factory_return() {
    let bodies = [
        ("CALL 1\nCALL_CLOSURE 16\nRET", sig(&[], &[3]), vec![]),
        ("PUSH_CONST 0\nMAKE_CLOSURE fn=2,type=16\nRET", sig(&[], &[16]), vec![]),
        ("GET_CAPTURE 0\nRET", sig(&[], &[3]), vec![TypeId(3)]),
    ];
    let mut v = VirtualMachine::from_image(
        image_constants(
            &bodies,
            vec![],
            &[prometeu_bytecode::model::ConstantPoolEntry::String("escaped owner".into())],
        )
        .unwrap(),
        Default::default(),
    );
    v.prepare_boot_call().unwrap();
    assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(v.operand_stack_top(1), vec![Value::string("escaped owner")]);
}
