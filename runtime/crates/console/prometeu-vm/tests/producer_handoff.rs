use prometeu_bytecode::load_limits::LoadBudget;
use prometeu_bytecode::registry::{
    BuiltinId, FunctionDecl, NamedType, Registry, RegistryDeclarations, Signature, TypeDecl,
    TypeId, TypeKind,
};
use prometeu_bytecode::registry_codec::PbxModule;
use prometeu_bytecode::{Value, assemble};
use prometeu_hal::{HostContext, HostReturn, NativeInterface, syscalls::caps, vm_fault::VmFault};
use prometeu_vm::{
    LogicalFrameEndingReason, ValidatedProgramImage, VirtualMachine, resource_budget::RuntimeLimits,
};

struct NoNative;
impl NativeInterface for NoNative {
    fn syscall(
        &mut self,
        _id: u32,
        _args: &[Value],
        _ret: &mut HostReturn,
        _ctx: &mut HostContext,
    ) -> Result<(), VmFault> {
        panic!("oracle has no native calls")
    }
}

#[test]
fn named_arguments_preserve_source_effect_order_and_call_in_signature_order_without_debug() {
    // Frontend oracle: combine(y: effectY(20), x: effectX(10)).
    // Trace appends Y=2 before X=1; combine(x,y) computes x*100+y.
    let bodies=[
        assemble("PUSH_I32 0\nSET_GLOBAL 0\nCALL 2\nSET_LOCAL 0\nCALL 1\nSET_LOCAL 1\nGET_LOCAL 1\nGET_LOCAL 0\nCALL 3\nSET_GLOBAL 1\nGET_GLOBAL 0\nGET_GLOBAL 1\nHALT").unwrap(),
        assemble("GET_GLOBAL 0\nPUSH_I32 10\nMUL\nPUSH_I32 1\nADD\nSET_GLOBAL 0\nPUSH_I32 10\nRET").unwrap(),
        assemble("GET_GLOBAL 0\nPUSH_I32 10\nMUL\nPUSH_I32 2\nADD\nSET_GLOBAL 0\nPUSH_I32 20\nRET").unwrap(),
        assemble("GET_LOCAL 0\nPUSH_I32 100\nMUL\nGET_LOCAL 1\nADD\nRET").unwrap(),
    ];
    let mut code = vec![];
    let mut functions = vec![];
    for (index, body) in bodies.iter().enumerate() {
        let parameters = if index == 3 {
            vec![
                NamedType { type_id: TypeId(0), name: Some("x".into()) },
                NamedType { type_id: TypeId(0), name: Some("y".into()) },
            ]
        } else {
            vec![]
        };
        functions.push(FunctionDecl {
            lifecycle_role: Default::default(),
            captures: vec![],
            name: Some(["main", "effectX", "effectY", "combine"][index].into()),
            signature: Signature {
                parameters,
                results: if index == 0 { vec![] } else { vec![TypeId(0)] },
            },
            code_offset: code.len() as u32,
            code_len: body.len() as u32,
            local_slots: if index == 0 { 2 } else { 0 },
            max_stack_slots: 2,
        });
        code.extend_from_slice(body);
    }
    let registry = Registry::resolve(
        RegistryDeclarations {
            types: vec![TypeDecl { name: None, kind: TypeKind::Builtin(BuiltinId::INT32) }],
            functions,
            ..Default::default()
        },
        code.len(),
        &mut LoadBudget::new(Default::default()),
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
    .serialize(&mut LoadBudget::new(Default::default()))
    .unwrap();
    let image =
        ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), caps::NONE)
            .unwrap();
    assert!(image.debug().is_none());
    let parameters = &image.registry().declarations().functions[3].signature.parameters;
    assert_eq!(parameters[0].name.as_deref(), Some("x"));
    assert_eq!(parameters[1].name.as_deref(), Some("y"));
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    vm.prepare_boot_call().unwrap();
    let report = vm.run_budget(10_000, &mut NoNative, &mut HostContext::new(None)).unwrap();
    assert_eq!(report.reason, LogicalFrameEndingReason::Halted);
    assert_eq!(vm.operand_stack_top(2), vec![Value::Int32(1020), Value::Int32(21)]);
}

#[test]
fn finite_loop_preserves_host_order_direct_call_and_intrinsic_result() {
    use prometeu_bytecode::model::SyscallDecl;
    struct Trace(Vec<u32>);
    impl NativeInterface for Trace {
        fn syscall(
            &mut self,
            id: u32,
            args: &[Value],
            ret: &mut HostReturn,
            _: &mut HostContext,
        ) -> Result<(), VmFault> {
            assert_eq!(id, prometeu_hal::syscalls::Syscall::SystemPlayRegister as u32);
            assert!(args.is_empty());
            self.0.push(id);
            ret.push_i32(self.0.len() as i32);
            Ok(())
        }
    }
    // Three native results are accumulated in order; a direct call makes a fourth.
    let prelude = assemble("PUSH_I32 3\nSET_LOCAL 0\nPUSH_I32 0\nSET_LOCAL 1").unwrap();
    let condition = assemble("GET_LOCAL 0\nPUSH_I32 0\nGT").unwrap();
    let body=assemble(&format!("GET_LOCAL 1\nHOSTCALL 0\nADD\nSET_LOCAL 1\nGET_LOCAL 0\nPUSH_I32 1\nSUB\nSET_LOCAL 0\nJMP {}",prelude.len())).unwrap();
    let exit = prelude.len() + condition.len() + 6 + body.len();
    let mut main = prelude;
    main.extend(condition);
    main.extend(assemble(&format!("JMP_IF_FALSE {exit}")).unwrap());
    main.extend(body);
    main.extend(assemble("GET_LOCAL 1\nCALL 1\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nPUSH_F64 f64:0x4008000000000000\nPUSH_F64 f64:0x4010000000000000\nINTRINSIC 0x1000\nHALT").unwrap());
    let worker = assemble("HOSTCALL 0\nRET").unwrap();
    let mut code = main.clone();
    code.extend(&worker);
    let int = TypeDecl { name: None, kind: TypeKind::Builtin(BuiltinId::INT32) };
    let functions = vec![
        FunctionDecl {
            code_len: main.len() as u32,
            local_slots: 2,
            max_stack_slots: 6,
            ..Default::default()
        },
        FunctionDecl {
            code_offset: main.len() as u32,
            code_len: worker.len() as u32,
            max_stack_slots: 1,
            signature: Signature { parameters: vec![], results: vec![TypeId(0)] },
            ..Default::default()
        },
    ];
    let registry = Registry::resolve(
        RegistryDeclarations { types: vec![int], functions, ..Default::default() },
        code.len(),
        &mut LoadBudget::new(Default::default()),
    )
    .unwrap();
    let syscalls = [SyscallDecl {
        module: "system".into(),
        name: "play_register".into(),
        version: 1,
        arg_slots: 0,
        ret_slots: 1,
    }];
    let bytes = PbxModule {
        registry: &registry,
        code: &code,
        constants: &[],
        debug: None,
        exports: &[],
        syscalls: &syscalls,
    }
    .serialize(&mut LoadBudget::new(Default::default()))
    .unwrap();
    let image =
        ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), caps::SYSTEM)
            .unwrap();
    let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
    vm.prepare_boot_call().unwrap();
    let mut trace = Trace(vec![]);
    assert_eq!(
        vm.run_budget(10_000, &mut trace, &mut HostContext::new(None)).unwrap().reason,
        LogicalFrameEndingReason::Halted
    );
    assert_eq!(trace.0.len(), 4);
    assert_eq!(vm.operand_stack_top(3), vec![Value::Float(11.0), Value::Int32(4), Value::Int32(6)]);
}
