use super::*;
use prometeu_bytecode::registry::{LifecycleRole, NamedType, Signature, TypeId};

fn memcard_cartridge(app_mode: AppMode, hook: &str) -> Cartridge {
    let boot =
        assemble("HOSTCALL 0\nPOP_N 1\nGET_GLOBAL 0\nGET_GLOBAL 1\nFRAME_SYNC\nHALT").unwrap();
    let callback = assemble(hook).unwrap();
    let mut code = boot.clone();
    code.extend(&callback);
    let program = TestProgram {
        code,
        functions: vec![
            FunctionDecl { code_len: boot.len() as u32, max_stack_slots: 16, ..Default::default() },
            FunctionDecl {
                lifecycle_role: LifecycleRole::MemcardBoot,
                code_offset: boot.len() as u32,
                code_len: callback.len() as u32,
                max_stack_slots: 16,
                signature: Signature {
                    parameters: vec![NamedType { type_id: TypeId(0), name: None }],
                    results: vec![TypeId(1)],
                },
                ..Default::default()
            },
        ],
        syscalls: vec![
            SyscallDecl {
                module: "mem".into(),
                name: "bootstrap".into(),
                version: 1,
                arg_slots: 0,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "mem".into(),
                name: "slot_count".into(),
                version: 1,
                arg_slots: 1,
                ret_slots: 2,
            },
            SyscallDecl {
                module: "mem".into(),
                name: "slot_commit".into(),
                version: 1,
                arg_slots: 2,
                ret_slots: 2,
            },
        ],
        ..Default::default()
    };
    Cartridge {
        identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
            .parse()
            .unwrap(),
        memcard_slots: Some(2),
        app_id: "00000000-0000-4000-8000-00000000002a"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap(),
        title: "Memcard test".into(),
        app_version: "1".into(),
        app_mode,
        capabilities: caps::MEMCARD,
        program: program.serialize(),
        assets: AssetsPayloadSource::empty(),
        asset_table: vec![],
        preload: vec![],
    }
}

#[test]
fn tick_memcard_boot_receives_admitted_context_and_precedes_first_frame() {
    let cartridge = memcard_cartridge(
        AppMode::Game,
        "GET_LOCAL 0\nHOSTCALL 1\nSET_GLOBAL 0\nPOP_N 1\nGET_LOCAL 0\nPUSH_I32 0\nHOSTCALL 2\nSET_GLOBAL 1\nPOP_N 1\nPUSH_I32 0\nRET",
    );
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
    let mut memcard = MemcardService::new();
    let context = memcard
        .session
        .start_memory(
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "0000000000000000000000000000000000000000000000000000000000000000".parse().unwrap(),
            2,
            1024 * 1024,
        )
        .unwrap();
    memcard.session.begin_boot();
    memcard.session.set_presentation(context, "Test", 1, 1, 1, &[0; 560], 0).unwrap();
    let mut fs = VirtualFS::new();
    let mut state = FsState::Unmounted;
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    for expected in [None, Some(0)] {
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(vm.memcard_boot_result(), expected);
        assert_eq!(runtime.logical_frame_index, 0);
    }
    let request = 1;
    assert_eq!(
        memcard.session.query(context, request).unwrap().state,
        crate::memcard::session::RequestState::MemoryOnly
    );
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    assert_eq!(runtime.logical_frame_index, 1);
    assert_eq!(vm.operand_stack_top(2), vec![Value::Int64(1), Value::Int64(2)]);
    assert!(vm.begin_memcard_boot(context as i64).is_err());
}

#[test]
fn tick_memcard_boot_is_denied_for_non_game_profile() {
    let cartridge = memcard_cartridge(
        AppMode::Shell,
        "GET_LOCAL 0\nHOSTCALL 1\nPOP_N 2\nGET_LOCAL 0\nPUSH_I32 0\nHOSTCALL 2\nPOP_N 2\nPUSH_I32 0\nRET",
    );
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
    let mut memcard = MemcardService::new();
    memcard
        .session
        .start_memory(
            "00000000-0000-4000-8000-00000000002a"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
            "0000000000000000000000000000000000000000000000000000000000000000".parse().unwrap(),
            2,
            1024 * 1024,
        )
        .unwrap();
    memcard.session.begin_boot();
    let report = runtime.tick(
        &mut log,
        &mut VirtualFS::new(),
        &mut FsState::Unmounted,
        &mut memcard,
        &mut HashMap::new(),
        &mut 1,
        &mut vm,
        &InputSignals::default(),
        &mut TestPlatform::new(),
    );
    assert!(matches!(report, Some(CrashReport::VmTrap { .. })));
    assert_eq!(vm.memcard_boot_result(), None);
}
