use super::*;

#[test]
fn tick_asset_commit_operational_error_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 999\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "commit".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "operational error must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AssetOpStatus::UnknownHandle as i64)]);
}

#[test]
fn tick_asset_load_missing_asset_returns_status_and_zero_handle() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 999\nPUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "load".into(),
            version: 1,
            arg_slots: 2,
            ret_slots: 2,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "missing asset must not crash");
    assert!(vm.is_halted());
    assert_eq!(
        vm.operand_stack_top(2),
        vec![Value::Int64(0), Value::Int64(AssetLoadError::AssetNotFound as i64)]
    );
}

#[test]
fn tick_asset_load_invalid_slot_returns_status_and_zero_handle() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let asset_data = test_glyph_asset_data();
    platform.local_hardware().assets.initialize_for_cartridge(
        vec![test_glyph_asset_entry("tile_asset", asset_data.len())],
        vec![],
        AssetsPayloadSource::from_bytes(asset_data),
    );
    let code = assemble("PUSH_I32 7\nPUSH_I32 16\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "load".into(),
            version: 1,
            arg_slots: 2,
            ret_slots: 2,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "invalid slot must not crash");
    assert!(vm.is_halted());
    assert_eq!(
        vm.operand_stack_top(2),
        vec![Value::Int64(0), Value::Int64(AssetLoadError::SlotIndexInvalid as i64)]
    );
}

#[test]
fn tick_asset_status_unknown_handle_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 999\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "status".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "unknown asset handle must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(LoadStatus::UnknownHandle as i64)]);
}

#[test]
fn tick_asset_target_status_empty_slot_returns_status_first_payload() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "target_status".into(),
            version: 1,
            arg_slots: 2,
            ret_slots: 6,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );

    assert!(report.is_none(), "target_status must not crash for empty slots");
    assert!(vm.is_halted());
    assert_eq!(
        vm.operand_stack_top(6),
        vec![
            Value::Int64(0),
            Value::Int64(0),
            Value::Int64(LoadStatus::EMPTY as i64),
            Value::Int64(1),
            Value::Int64(0),
            Value::Int64(AssetOpStatus::Ok as i64),
        ]
    );
}

#[test]
fn tick_asset_backlog_promote_unknown_handle_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 999\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "backlog_promote".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );

    assert!(report.is_none(), "unknown backlog handle must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AssetOpStatus::UnknownHandle as i64)]);
}

#[test]
fn tick_bank_info_returns_slot_summary_not_json() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let asset_data = test_glyph_asset_data();
    platform.local_hardware().assets.initialize_for_cartridge(
        vec![test_glyph_asset_entry("tile_asset", asset_data.len())],
        vec![prometeu_hal::asset::PreloadEntry { asset_id: 7, slot: 0 }],
        AssetsPayloadSource::from_bytes(asset_data),
    );
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "bank".into(),
            name: "info".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 2,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::BANK);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "bank summary must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(2), vec![Value::Int64(16), Value::Int64(1)]);
}

#[test]
fn initialize_vm_rejects_removed_bank_slot_info_syscall_identity() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("PUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "bank".into(),
            name: "slot_info".into(),
            version: 1,
            arg_slots: 2,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::BANK);

    let res = runtime.initialize_vm(&mut log_service, &mut vm, &cartridge);

    assert!(matches!(res, Err(CrashReport::VmInit { error: VmInitError::LoaderPatchFailed(_) })));
}

#[test]
fn tick_asset_commit_invalid_transition_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 1\nHOSTCALL 0\nPOP_N 1\nPUSH_I32 1\nHOSTCALL 1\nHALT")
        .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![
            SyscallDecl {
                module: "asset".into(),
                name: "cancel".into(),
                version: 1,
                arg_slots: 1,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "asset".into(),
                name: "commit".into(),
                version: 1,
                arg_slots: 1,
                ret_slots: 1,
            },
        ],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    let asset_data = test_glyph_asset_data();
    platform.local_hardware().assets.initialize_for_cartridge(
        vec![test_glyph_asset_entry("tile_asset", asset_data.len())],
        vec![],
        AssetsPayloadSource::from_bytes(asset_data),
    );
    let handle =
        platform.local_hardware().assets.load(7, 0).expect("asset handle must be allocated");

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "invalid transition must not crash");
    assert!(vm.is_halted());
    assert_eq!(handle, 1);
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AssetOpStatus::InvalidState as i64)]);
}

#[test]
fn tick_asset_cancel_unknown_handle_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 999\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "cancel".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "unknown handle cancel must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AssetOpStatus::UnknownHandle as i64)]);
}

#[test]
fn tick_asset_cancel_invalid_transition_returns_status_not_crash() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 1\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "asset".into(),
            name: "cancel".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::ASSET);

    let asset_data = test_glyph_asset_data();
    platform.local_hardware().assets.initialize_for_cartridge(
        vec![test_glyph_asset_entry("tile_asset", asset_data.len())],
        vec![],
        AssetsPayloadSource::from_bytes(asset_data),
    );
    let handle =
        platform.local_hardware().assets.load(7, 0).expect("asset handle must be allocated");

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");

    let start = Instant::now();
    let mut status = platform.local_hardware().assets.status(handle);
    while matches!(status, LoadStatus::PENDING | LoadStatus::LOADING)
        && start.elapsed() < std::time::Duration::from_secs(5)
    {
        std::thread::sleep(std::time::Duration::from_millis(10));
        status = platform.local_hardware().assets.status(handle);
    }
    assert_eq!(status, LoadStatus::READY, "asset did not become ready before commit");

    assert_eq!(platform.local_hardware().assets.commit(handle), AssetOpStatus::Ok);
    platform.local_hardware().assets.apply_commits();
    assert_eq!(platform.local_hardware().assets.status(handle), LoadStatus::COMMITTED);

    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "cancel after commit must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AssetOpStatus::InvalidState as i64)]);
}

#[test]
fn tick_status_first_surface_smoke_across_composer_audio_and_asset() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code = assemble(
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\n\
         PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 255\nPUSH_I32 128\nPUSH_I32 1\nPUSH_I32 0\nHOSTCALL 1\n\
         PUSH_I32 999\nPUSH_I32 0\nHOSTCALL 2\n\
         HALT"
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![
            SyscallDecl {
                module: "composer".into(),
                name: "emit_screen_sprite".into(),
                version: 1,
                arg_slots: 9,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "audio".into(),
                name: "play".into(),
                version: 1,
                arg_slots: 7,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "asset".into(),
                name: "load".into(),
                version: 1,
                arg_slots: 2,
                ret_slots: 2,
            },
        ],
    );
    let cartridge = cartridge_with_program(program, caps::GFX | caps::AUDIO | caps::ASSET);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &signals,
        &mut platform,
    );
    assert!(report.is_none(), "mixed status-first surface must not crash");
    assert!(vm.is_halted());
    assert_eq!(
        vm.operand_stack_top(4),
        vec![
            Value::Int64(0),
            Value::Int64(AssetLoadError::AssetNotFound as i64),
            Value::Int64(AudioOpStatus::BankInvalid as i64),
            Value::Int64(ComposerOpStatus::BankInvalid as i64),
        ]
    );
}
