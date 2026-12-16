use super::*;
use prometeu_bytecode::{
    ResourceFailure, ResourceReason, RuntimeResource, SourceSpan, TRAP_RESOURCE_LIMIT, TrapInfo,
};

#[test]
fn native_reference_wire_is_opaque() {
    let token = prometeu_bytecode::NativeRef::issue(1234, 5678).unwrap();
    assert_eq!(stack_value(&VmValue::NativeRef(token)), json!({"kind":"native_ref"}));
}

#[test]
fn explicit_cause_is_optional_and_preserved_in_wire() {
    let mut trap = TrapInfo {
        code: 2,
        opcode: 6,
        cause_code: Some(1),
        pc: 12,
        message: "trap".into(),
        span: None,
        resource: None,
    };
    assert_eq!(fault(&CrashReport::VmTrap { trap: trap.clone() })["trap"]["causeCode"], 1);
    trap.cause_code = None;
    assert!(fault(&CrashReport::VmTrap { trap })["trap"].get("causeCode").is_none());
}

#[test]
fn resource_trap_wire_preserves_native_fields_and_source_span() {
    let report = CrashReport::VmTrap {
        trap: TrapInfo {
            cause_code: None,
            code: TRAP_RESOURCE_LIMIT,
            opcode: 0x90,
            pc: 18,
            message: "localized human wording".into(),
            span: Some(SourceSpan { file_id: 7, start: 4, end: 9 }),
            resource: Some(ResourceFailure {
                resource: RuntimeResource::HandleSlots,
                reason: ResourceReason::Limit,
                requested: 3,
                limit: 2,
            }),
        },
    };
    let wire = fault(&report);
    assert_eq!(wire["trap"]["code"], 0x10);
    assert_eq!(wire["trap"]["opcode"], 0x90);
    assert_eq!(wire["trap"]["pc"], 18);
    assert_eq!(wire["trap"]["span"]["file_id"], 7);
    assert_eq!(wire["trap"]["resource"]["resource"], "HandleSlots");
    assert_eq!(wire["trap"]["resource"]["requested"], 3);
    assert_eq!(wire["trap"]["resource"]["limit"], 2);
}

#[test]
fn load_failure_wire_uses_shared_structured_serializer_and_no_runtime_pc() {
    use prometeu_bytecode::load_limits::{LoadCode, LoadFailure, LoadReason, LoadResource};
    let mut error = LoadFailure::resource(LoadResource::Work, 23, 22).in_function(1, Some(6));
    error.code = LoadCode::ResourceLimit;
    error.reason = LoadReason::Limit;
    let report = CrashReport::VmInit { error: prometeu_vm::VmInitError::RegistryLoadFailed(error) };
    let wire = fault(&report);
    assert_eq!(wire["pc"], Value::Null);
    assert_eq!(wire["initError"], report.init_diagnostic().unwrap());
    assert_eq!(wire["initError"]["load"]["code"], "LOAD_RESOURCE_LIMIT");
    assert_eq!(wire["initError"]["load"]["resource"], "Work");
    assert_eq!(wire["initError"]["load"]["requested"], 23);
    assert_eq!(wire["initError"]["load"]["limit"], 22);
}

#[test]
fn executed_closure_quota_refusal_reaches_wire_with_machine_fields() {
    use prometeu_bytecode::{
        assemble, load_limits::LoadBudget, registry::*, registry_codec::PbxModule,
    };
    use prometeu_hal::{HostContext, HostReturn, NativeInterface};
    use prometeu_vm::{
        LogicalFrameEndingReason, ValidatedProgramImage, VirtualMachine,
        resource_budget::RuntimeLimits,
    };
    let mut code = assemble("MAKE_CLOSURE fn=1,type=0\nPOP\nRET").unwrap();
    let end = code.len() as u32;
    code.extend(assemble("RET").unwrap());
    let mut budget = LoadBudget::new(Default::default());
    let registry = Registry::resolve(
        RegistryDeclarations {
            types: vec![TypeDecl { name: None, kind: TypeKind::Fn(Default::default()) }],
            functions: vec![
                FunctionDecl {
                    lifecycle_role: Default::default(),
                    code_len: end,
                    max_stack_slots: 1,
                    ..Default::default()
                },
                FunctionDecl {
                    lifecycle_role: Default::default(),
                    code_offset: end,
                    code_len: 2,
                    ..Default::default()
                },
            ],
            implementations: vec![],
        },
        code.len(),
        &mut budget,
    )
    .unwrap();
    let bytes = PbxModule {
        registry: &registry,
        code: &code,
        constants: &[],
        debug: None,
        exports: &[],
        syscalls: &[],
    }
    .serialize(&mut budget)
    .unwrap();
    let image =
        ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), 0).unwrap();
    let mut vm = VirtualMachine::from_image(
        image,
        RuntimeLimits::default().lowered(RuntimeResource::HandleSlots, 0).unwrap(),
    );
    vm.prepare_boot_call().unwrap();
    struct NoNative;
    impl NativeInterface for NoNative {
        fn syscall(
            &mut self,
            _: u32,
            _: &[prometeu_bytecode::Value],
            _: &mut HostReturn,
            _: &mut HostContext,
        ) -> Result<(), prometeu_hal::vm_fault::VmFault> {
            panic!("no native call expected")
        }
    }
    let LogicalFrameEndingReason::Trap(trap) =
        vm.run_budget(100, &mut NoNative, &mut HostContext::new(None)).unwrap().reason
    else {
        panic!("quota must refuse creation")
    };
    let wire = fault(&CrashReport::VmTrap { trap });
    assert_eq!(wire["trap"]["code"], TRAP_RESOURCE_LIMIT);
    assert_eq!(wire["trap"]["opcode"], 0x52);
    assert_eq!(wire["trap"]["pc"], 0);
    assert_eq!(wire["trap"]["resource"]["resource"], "HandleSlots");
    assert_eq!(wire["trap"]["resource"]["requested"], 1);
    assert_eq!(wire["trap"]["resource"]["limit"], 0);
}

#[test]
fn active_host_native_type_fault_preserves_wire_machine_fields() {
    use prometeu_bytecode::{assemble, model::SyscallDecl};
    let mut program = prometeu_test_support::program::TestProgram::single(
        assemble("PUSH_BOOL 1\nHOSTCALL 0\nRET").unwrap(),
        Default::default(),
        0,
        1,
    );
    program.syscalls.push(SyscallDecl {
        module: "gfx2d".into(),
        name: "clear".into(),
        version: 1,
        arg_slots: 1,
        ret_slots: 0,
    });
    let dir = std::env::temp_dir().join(format!("prometeu-native-wire-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("program.pbx"), program.serialize()).unwrap();
    std::fs::write(dir.join("manifest.json"), r#"{"magic":"PMTU","cartridge_version": 2,"app_id": "00000000-0000-4000-8000-00000000004e", "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000","title":"Native fault","app_version":"1.0.0","app_mode":"Game","capabilities":["gfx2d"]}"#).unwrap();
    let mut host = crate::HeadlessHost::new();
    host.boot(dir.to_string_lossy()).unwrap();
    let crate::AdvanceFrameOutcome::Faulted(report) = host.advance_frame().unwrap() else {
        panic!("clear requires an integer color")
    };
    let wire = fault(&report);
    assert_eq!(wire["trap"]["code"], prometeu_bytecode::TRAP_TYPE);
    assert_eq!(wire["trap"]["opcode"], 0x70);
    assert_eq!(wire["trap"]["pc"], 3);
    assert_eq!(wire["pc"], 3);
    assert_eq!(wire["initError"], Value::Null);
    std::fs::remove_dir_all(dir).unwrap();
}
