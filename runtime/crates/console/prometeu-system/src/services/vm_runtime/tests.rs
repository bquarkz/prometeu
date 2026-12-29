use super::*;
use crate::fs::{FsState, VirtualFS};
use crate::services::memcard::MemcardService;
use prometeu_bytecode::TRAP_TYPE;
use prometeu_bytecode::Value;
use prometeu_bytecode::assembler::assemble;
use prometeu_bytecode::model::{ConstantPoolEntry, SyscallDecl};
use prometeu_bytecode::registry::FunctionDecl;
use prometeu_drivers::TestPlatform;
use prometeu_drivers::{GlyphBankPoolInstaller, MemoryBanks, TilemapBankPoolInstaller};
use prometeu_hal::AudioOpStatus;
use prometeu_hal::ComposerOpStatus;
use prometeu_hal::asset::{
    AssetCodec, AssetEntry, AssetLoadError, AssetOpStatus, BankType, LoadStatus,
};
use prometeu_hal::cartridge::{AssetsPayloadSource, Cartridge};
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::glyph_bank::{GLYPH_BANK_MAX_PALETTE_COUNT_V1, GlyphBank, TileSize};
use prometeu_hal::syscalls::caps;
use prometeu_hal::tile::Tile;
use prometeu_hal::tilemap::TileMap;
use prometeu_hal::tilemap_bank::TilemapBank;
use prometeu_hal::tilemap_layer::{ParallaxFactor, TilemapLayer};
use prometeu_hal::{InputSignals, RuntimePlatform};
use prometeu_test_support::program::{TestProgram, int64_signature};
use prometeu_vm::VmInitError;
use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::Ordering;

fn cartridge_with_program_and_mode(
    program: Vec<u8>,
    capabilities: u64,
    app_mode: AppMode,
) -> Cartridge {
    Cartridge {
        identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
            .parse()
            .unwrap(),
        memcard_slots: None,
        app_id: "00000000-0000-4000-8000-00000000002a"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap(),
        title: "Test Cart".into(),
        app_version: "1.0.0".into(),
        app_mode,
        capabilities,
        program,
        assets: AssetsPayloadSource::empty(),
        asset_table: vec![],
        preload: vec![],
    }
}

fn cartridge_with_program(program: Vec<u8>, capabilities: u64) -> Cartridge {
    cartridge_with_program_and_mode(program, capabilities, AppMode::Game)
}

fn serialized_single_function_module(code: Vec<u8>, syscalls: Vec<SyscallDecl>) -> Vec<u8> {
    serialized_single_function_module_with_consts(code, vec![], syscalls)
}

fn serialized_single_function_module_with_consts(
    code: Vec<u8>,
    const_pool: Vec<ConstantPoolEntry>,
    syscalls: Vec<SyscallDecl>,
) -> Vec<u8> {
    TestProgram {
        const_pool,
        functions: vec![FunctionDecl {
            lifecycle_role: Default::default(),
            code_offset: 0,
            code_len: code.len() as u32,

            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        }],
        code,
        debug_info: None,
        exports: vec![],
        syscalls,
    }
    .serialize()
}

fn test_glyph_payload_size(width: usize, height: usize) -> usize {
    (width * height).div_ceil(2)
        + (GLYPH_BANK_MAX_PALETTE_COUNT_V1 * 16 * std::mem::size_of::<u32>())
}

fn test_glyph_decoded_size(width: usize, height: usize) -> usize {
    width * height + (GLYPH_BANK_MAX_PALETTE_COUNT_V1 * 16 * std::mem::size_of::<u32>())
}

fn test_glyph_asset_entry(asset_name: &str, data_len: usize) -> AssetEntry {
    AssetEntry {
        asset_id: 7,
        asset_name: asset_name.to_string(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: data_len as u64,
        decoded_size: test_glyph_decoded_size(16, 16) as u64,
        codec: AssetCodec::None,
        metadata: serde_json::json!({
            "tile_size": 16,
            "width": 16,
            "height": 16,
            "palette_count": GLYPH_BANK_MAX_PALETTE_COUNT_V1,
            "palette_authored": GLYPH_BANK_MAX_PALETTE_COUNT_V1
        }),
    }
}

fn test_glyph_asset_data() -> Vec<u8> {
    let mut data =
        vec![0x11u8; test_glyph_payload_size(16, 16) - (GLYPH_BANK_MAX_PALETTE_COUNT_V1 * 16 * 4)];
    data.extend_from_slice(&[0u8; GLYPH_BANK_MAX_PALETTE_COUNT_V1 * 16 * 4]);
    data
}

fn runtime_test_glyph_bank(tile_size: TileSize, palette_id: u8, color: Color) -> GlyphBank {
    let size = tile_size as usize;
    let mut bank = GlyphBank::with_palette_count(tile_size, size, size, palette_id as usize + 1);
    bank.palette_mut(palette_id).unwrap()[1] = color;
    bank.glyphs.iter_mut().for_each(|g| g.pixels.fill(1));
    bank
}

fn runtime_test_tilemap(glyph_asset_id: i32, palette_id: u8, tile_size: TileSize) -> TilemapBank {
    let layer = TilemapLayer {
        active: true,
        glyph_asset_id,
        tile_size,
        parallax_factor: ParallaxFactor { x: 1.0, y: 1.0 },
        tilemap: TileMap {
            width: 2,
            height: 2,
            tiles: vec![
                Tile {
                    active: true,
                    glyph: Glyph { glyph_id: 0, palette_id },
                    flip_x: false,
                    flip_y: false,
                };
                4
            ],
        },
    };

    TilemapBank { layers: std::array::from_fn(|_| layer.clone()) }
}

#[path = "tests_asset_bank.rs"]
mod asset_bank;

#[test]
fn failure_during_pause_obeys_publication_boundary() {
    use prometeu_bytecode::registry::LifecycleRole;
    use prometeu_vm::LogicalFrameEndingReason;
    for read_before_pause in [false, true] {
        // Model the phase read and publication around a lifecycle interruption.
        let mut main = assemble("PUSH_I32 1\nSET_GLOBAL 0\n").unwrap();
        if read_before_pause {
            main.extend(assemble("GET_GLOBAL 0\n").unwrap());
        }
        main.extend(assemble("FRAME_SYNC\n").unwrap());
        if !read_before_pause {
            main.extend(assemble("GET_GLOBAL 0\n").unwrap());
        }
        main.extend(assemble("SET_GLOBAL 1\nGET_GLOBAL 0\nGET_GLOBAL 1\nHALT").unwrap());
        let hook = assemble("PUSH_I32 2\nSET_GLOBAL 0\nRET").unwrap();
        let function = |offset, len, role| FunctionDecl {
            lifecycle_role: role,
            code_offset: offset,
            code_len: len,
            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        };
        let program = TestProgram {
            const_pool: vec![],
            functions: vec![
                function(0, main.len() as u32, LifecycleRole::default()),
                function(main.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
            ],
            code: [main, hook].concat(),
            debug_info: None,
            exports: vec![],
            syscalls: vec![],
        };
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        runtime
            .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program.serialize(), 0))
            .unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
        assert_eq!(
            runtime.tick_lifecycle(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &mut platform,
                false
            ),
            LogicalFrameEndingReason::LifecycleComplete
        );
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(
            vm.operand_stack_top(2),
            vec![Value::Int32(if read_before_pause { 1 } else { 2 }), Value::Int32(2)]
        );
    }
}

#[test]
fn monotonic_unload_latch_survives_pause_between_snapshot_and_clear() {
    use prometeu_bytecode::registry::{LifecycleRole, NamedType, TypeDecl, TypeId, TypeKind};
    use prometeu_test_support::program::scalar_catalog;
    use prometeu_vm::LogicalFrameEndingReason;
    for clear_after_snapshot in [true, false] {
        // Reconstructed instruction sequence, not a historical compiled PBX.
        let mut main = assemble("STRUCT_NEW 9\nSET_GLOBAL 0\nGET_GLOBAL 0\nSTRUCT_GET type=9, field=0\nFRAME_SYNC\nSET_GLOBAL 1\n").unwrap();
        if clear_after_snapshot {
            main.extend(
                assemble("GET_GLOBAL 0\nPUSH_BOOL 0\nSTRUCT_SET type=9, field=0\n").unwrap(),
            );
        }
        main.extend(assemble("GET_GLOBAL 0\nSTRUCT_GET type=9, field=0\nHALT").unwrap());
        let hook = assemble("GET_GLOBAL 0\nPUSH_BOOL 1\nSTRUCT_SET type=9, field=0\nRET").unwrap();
        let function = |offset, len, role| FunctionDecl {
            lifecycle_role: role,
            code_offset: offset,
            code_len: len,
            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        };
        let program = TestProgram {
            const_pool: vec![],
            functions: vec![
                function(0, main.len() as u32, LifecycleRole::default()),
                function(main.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
            ],
            code: [main, hook].concat(),
            debug_info: None,
            exports: vec![],
            syscalls: vec![],
        };
        let mut types = scalar_catalog();
        types.push(TypeDecl {
            name: None,
            kind: TypeKind::Struct(vec![NamedType { type_id: TypeId(3), name: None }]),
        });
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        runtime
            .initialize_vm(
                &mut log,
                &mut vm,
                &cartridge_with_program(program.serialize_with_types(types), 0),
            )
            .unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
        assert_eq!(
            runtime.tick_lifecycle(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &mut platform,
                false
            ),
            LogicalFrameEndingReason::LifecycleComplete
        );
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(vm.operand_stack_top(1), vec![Value::Boolean(!clear_after_snapshot)]);
    }
}

#[test]
fn post_reservation_owner_check_prevents_overwrite_after_pause() {
    use prometeu_bytecode::registry::{LifecycleRole, NamedType, TypeDecl, TypeId, TypeKind};
    use prometeu_test_support::program::scalar_catalog;
    use prometeu_vm::LogicalFrameEndingReason;
    for recheck in [false, true] {
        // Models the instruction gap after the initial busy check and before its store.
        let mut main = assemble("STRUCT_NEW 9\nSET_GLOBAL 0\nGET_GLOBAL 0\nSTRUCT_GET type=9, field=0\nPOP\nFRAME_SYNC\nGET_GLOBAL 0\nPUSH_BOOL 1\nSTRUCT_SET type=9, field=0\n").unwrap();
        let mutation = assemble("PUSH_I32 2\nSET_GLOBAL 1\n").unwrap();
        if recheck {
            main.extend(assemble("GET_GLOBAL 0\nSTRUCT_GET type=9, field=1\n").unwrap());
            let branch_len = assemble("JMP_IF_TRUE 0").unwrap().len();
            let skip = main.len() + branch_len + mutation.len();
            main.extend(assemble(&format!("JMP_IF_TRUE {skip}")).unwrap());
        }
        main.extend(mutation);
        main.extend(assemble("GET_GLOBAL 1\nHALT").unwrap());
        let hook = assemble("GET_GLOBAL 0\nPUSH_BOOL 1\nSTRUCT_SET type=9, field=0\nGET_GLOBAL 0\nPUSH_BOOL 1\nSTRUCT_SET type=9, field=1\nPUSH_I32 1\nSET_GLOBAL 1\nGET_GLOBAL 0\nPUSH_BOOL 0\nSTRUCT_SET type=9, field=0\nRET").unwrap();
        let function = |offset, len, role| FunctionDecl {
            lifecycle_role: role,
            code_offset: offset,
            code_len: len,
            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        };
        let program = TestProgram {
            const_pool: vec![],
            functions: vec![
                function(0, main.len() as u32, LifecycleRole::default()),
                function(main.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
            ],
            code: [main, hook].concat(),
            debug_info: None,
            exports: vec![],
            syscalls: vec![],
        };
        let named = |index| NamedType { type_id: TypeId(index), name: None };
        let mut types = scalar_catalog();
        types.push(TypeDecl { name: None, kind: TypeKind::Struct(vec![named(3), named(3)]) });
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        runtime
            .initialize_vm(
                &mut log,
                &mut vm,
                &cartridge_with_program(program.serialize_with_types(types), 0),
            )
            .unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
        assert_eq!(
            runtime.tick_lifecycle(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &mut platform,
                false
            ),
            LogicalFrameEndingReason::LifecycleComplete
        );
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(vm.operand_stack_top(1), vec![Value::Int32(if recheck { 1 } else { 2 })]);
    }
}

#[test]
fn transform_access_checks_captured_reference_after_pause() {
    use prometeu_bytecode::registry::{BuiltinId, LifecycleRole, TypeDecl, TypeKind};
    use prometeu_test_support::program::scalar_catalog;
    use prometeu_vm::LogicalFrameEndingReason;
    for (atomic, write, world, invalidation) in (0..3).flat_map(|invalidation| {
        [
            (false, false, false),
            (true, false, false),
            (false, true, false),
            (true, true, false),
            (true, false, true),
        ]
        .map(move |(a, w, world)| (a, w, world, invalidation))
    }) {
        let selected = match (atomic, write, world) {
            (true, false, true) => "world_position",
            (true, false, false) => "transform_read",
            (false, false, _) => "position_read",
            (true, true, _) => "transform_write",
            (false, true, _) => "position_set",
        };
        let tail = if write {
            "PUSH_F64 f64:0x4022000000000000\nPUSH_F64 f64:0x4024000000000000\nHOSTCALL 2\nHALT"
        } else {
            "HOSTCALL 2\nHALT"
        };
        let main = assemble(&format!("HOSTCALL 0\nSET_GLOBAL 0\nGET_GLOBAL 0\nPUSH_I32 0\nPUSH_F64 f64:0x401c000000000000\nPUSH_F64 f64:0x4020000000000000\nHOSTCALL 1\nSET_GLOBAL 1\nGET_GLOBAL 1\nFRAME_SYNC\n{tail}")).unwrap();
        let hook = assemble(match invalidation {
            0 => "RET",
            1 => "GET_GLOBAL 0\nHOSTCALL 3\nPOP\nRET",
            _ => "GET_GLOBAL 1\nHOSTCALL 3\nPOP\nGET_GLOBAL 0\nPUSH_I32 0\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nHOSTCALL 1\nPOP\nPOP\nRET",
        }).unwrap();
        let function = |offset, len, role| FunctionDecl {
            lifecycle_role: role,
            code_offset: offset,
            code_len: len,
            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        };
        let mut declarations = vec![
            ("open", 0, 2),
            ("entity_create_root", 4, 2),
            (selected, if write { 3 } else { 1 }, if write { 1 } else { 3 }),
        ];
        if invalidation == 1 {
            declarations.push(("close", 1, 1));
        }
        if invalidation == 2 {
            declarations.push(("entity_release", 1, 1));
        }
        let declarations = declarations
            .into_iter()
            .map(|(name, arg_slots, ret_slots)| SyscallDecl {
                module: "scene_arena".into(),
                name: name.into(),
                version: 1,
                arg_slots,
                ret_slots,
            })
            .collect();
        let program = TestProgram {
            const_pool: vec![],
            functions: vec![
                function(0, main.len() as u32, LifecycleRole::default()),
                function(main.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
            ],
            code: [main, hook].concat(),
            debug_info: None,
            exports: vec![],
            syscalls: declarations,
        };
        let mut types = scalar_catalog();
        types.push(TypeDecl { name: None, kind: TypeKind::Builtin(BuiltinId::NATIVE_REF) });
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        runtime
            .initialize_vm(
                &mut log,
                &mut vm,
                &cartridge_with_program(program.serialize_with_types(types), caps::SCENE),
            )
            .unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        let signals = InputSignals::default();
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &signals,
                    &mut platform
                )
                .is_none()
        );
        assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
        assert_eq!(
            runtime.tick_lifecycle(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &mut platform,
                false
            ),
            LogicalFrameEndingReason::LifecycleComplete
        );
        let crash = runtime.tick(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &signals,
            &mut platform,
        );
        if invalidation == 0 {
            assert!(crash.is_none());
            let values = vm.operand_stack_top(if write { 1 } else { 3 });
            if write {
                assert_eq!(&*values, &[Value::Int32(0)]);
            } else {
                assert_eq!(&*values, &[Value::Float(8.0), Value::Float(7.0), Value::Int32(0)]);
            }
        } else if atomic {
            let crate::CrashReport::VmTrap { trap } = crash.expect("invalid transform must trap")
            else {
                panic!("expected trap");
            };
            assert_eq!(trap.code, prometeu_bytecode::TRAP_INVALID_HANDLE);
            assert!(trap.message.contains(if write { "write" } else { "read" }));
        } else {
            assert!(crash.is_none());
            let values = vm.operand_stack_top(if write { 1 } else { 3 });
            if write {
                assert_eq!(&*values, &[Value::Int32(1)]);
            } else {
                assert_eq!(&*values, &[Value::Float(0.0), Value::Float(0.0), Value::Int32(1)]);
            }
        }
    }
}

#[test]
fn renderer_emit_requires_both_capabilities_and_game_profile() {
    let program = serialized_single_function_module_with_consts(
        assemble("PUSH_CONST 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHALT").unwrap(),
        vec![ConstantPoolEntry::Null], vec![SyscallDecl { module: "scene_arena".into(),
            name: "renderer_emit_world".into(), version: 1, arg_slots: 6, ret_slots: 1 }],
    );
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    for caps in [caps::SCENE, caps::COMPOSER] {
        assert!(
            runtime
                .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program.clone(), caps))
                .is_err()
        );
    }
    runtime
        .initialize_vm(
            &mut log,
            &mut vm,
            &cartridge_with_program_and_mode(program, caps::SCENE | caps::COMPOSER, AppMode::Shell),
        )
        .unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let report = runtime
        .tick(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &InputSignals::default(),
            &mut platform,
        )
        .unwrap();
    assert!(
        matches!(report, CrashReport::VmTrap { trap } if trap.code == prometeu_bytecode::TRAP_INVALID_SYSCALL)
    );
}

#[test]
fn renderer_emit_and_composer_share_fifo_and_validation() {
    let code = assemble("HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_I32 1\nPUSH_I32 2\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 2\nDUP\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 10\nPUSH_I32 10\nPUSH_I32 0\nHOSTCALL 3\nPOP\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 20\nPUSH_I32 10\nPUSH_I32 1\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 2\nHOSTCALL 4\nPOP\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 30\nPUSH_I32 10\nPUSH_I32 0\nHOSTCALL 3\nPUSH_I32 3\nPUSH_I32 0\nHOSTCALL 5\nHALT").unwrap();
    let declarations = [
        ("scene_arena", "open", 0, 2),
        ("scene_arena", "entity_create_root", 4, 2),
        ("scene_arena", "renderer_create", 10, 2),
        ("scene_arena", "renderer_emit_world", 6, 1),
        ("composer", "emit_world_sprite", 9, 1),
        ("composer", "set_camera", 2, 0),
    ]
    .into_iter()
    .map(|(module, name, arg_slots, ret_slots)| SyscallDecl {
        module: module.into(),
        name: name.into(),
        version: 1,
        arg_slots,
        ret_slots,
    })
    .collect();
    let program = serialized_single_function_module(code, declarations);
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime
        .initialize_vm(
            &mut log,
            &mut vm,
            &cartridge_with_program(program, caps::SCENE | caps::COMPOSER),
        )
        .unwrap();
    let banks = Arc::new(MemoryBanks::new());
    banks.install_glyph_bank(0, Arc::new(runtime_test_glyph_bank(TileSize::Size8, 0, Color::BLUE)));
    let mut platform = TestPlatform::new_with_memory_banks(banks);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform
            )
            .is_none()
    );
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::Ok as i64)]);
    let packet = platform.game2d_frame_composer().close_game2d_packet();
    assert_eq!(
        packet.composer.sprites.iter().map(|sprite| sprite.x).collect::<Vec<_>>(),
        vec![7, 17, 27]
    );
    assert!(packet.composer.sprites.iter().all(|sprite| sprite.layer == 1 && sprite.priority == 2));
}

#[test]
fn renderer_emit_matches_composer_error_statuses() {
    for (glyph, palette, layer, bank, priority) in [
        (-1, 0, 0, 0, 0),
        (0, 64, 0, 0, 0),
        (0, 0, 4, 0, 0),
        (0, 0, 0, -1, 0),
        (0, 0, 0, 0, 256),
        (0, 0, 0, 0, 0),
    ] {
        let code = assemble(&format!("HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_I32 {layer}\nPUSH_I32 {priority}\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 2\nDUP\nPUSH_I32 {glyph}\nPUSH_I32 {palette}\nPUSH_I32 10\nPUSH_I32 10\nPUSH_I32 {bank}\nHOSTCALL 3\nPUSH_I32 {glyph}\nPUSH_I32 {palette}\nPUSH_I32 10\nPUSH_I32 10\nPUSH_I32 {layer}\nPUSH_I32 {bank}\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 {priority}\nHOSTCALL 4\nHALT")).unwrap();
        let declarations = [
            ("scene_arena", "open", 0, 2),
            ("scene_arena", "entity_create_root", 4, 2),
            ("scene_arena", "renderer_create", 10, 2),
            ("scene_arena", "renderer_emit_world", 6, 1),
            ("composer", "emit_world_sprite", 9, 1),
        ]
        .into_iter()
        .map(|(module, name, arg_slots, ret_slots)| SyscallDecl {
            module: module.into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots,
        })
        .collect();
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        runtime
            .initialize_vm(
                &mut log,
                &mut vm,
                &cartridge_with_program(
                    serialized_single_function_module(code, declarations),
                    caps::SCENE | caps::COMPOSER,
                ),
            )
            .unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &InputSignals::default(),
                    &mut platform
                )
                .is_none()
        );
        let statuses = vm.operand_stack_top(2);
        assert_eq!(
            statuses[0], statuses[1],
            "glyph={glyph} palette={palette} layer={layer} bank={bank} priority={priority}"
        );
    }
}

#[test]
fn renderer_emit_and_composer_match_at_candidate_and_visible_limits() {
    let mut observed = Vec::new();
    for renderer in [false, true] {
        let mut code = String::from(
            "HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_I32 1\nPUSH_I32 2\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 2\n",
        );
        for i in 0..1025 {
            if renderer {
                code.push_str("DUP\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 10\nPUSH_I32 10\nPUSH_I32 0\nHOSTCALL 3\n");
            } else {
                code.push_str("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 10\nPUSH_I32 10\nPUSH_I32 1\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 2\nHOSTCALL 3\n");
            }
            if i != 1024 {
                code.push_str("POP\n");
            }
        }
        code.push_str("HALT\n");
        let emit = if renderer {
            ("scene_arena", "renderer_emit_world", 6, 1)
        } else {
            ("composer", "emit_world_sprite", 9, 1)
        };
        let declarations = [
            ("scene_arena", "open", 0, 2),
            ("scene_arena", "entity_create_root", 4, 2),
            ("scene_arena", "renderer_create", 10, 2),
            emit,
        ]
        .into_iter()
        .map(|(module, name, arg_slots, ret_slots)| SyscallDecl {
            module: module.into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots,
        })
        .collect();
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        let program = serialized_single_function_module(assemble(&code).unwrap(), declarations);
        runtime
            .initialize_vm(
                &mut log,
                &mut vm,
                &cartridge_with_program(program, caps::SCENE | caps::COMPOSER),
            )
            .unwrap();
        let banks = Arc::new(MemoryBanks::new());
        banks.install_glyph_bank(
            0,
            Arc::new(runtime_test_glyph_bank(TileSize::Size8, 0, Color::BLUE)),
        );
        let mut platform = TestPlatform::new_with_memory_banks(banks);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &InputSignals::default(),
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(
            vm.operand_stack_top(1),
            vec![Value::Int64(ComposerOpStatus::CandidateOverflow as i64)]
        );
        let packet = platform.game2d_frame_composer().close_game2d_packet();
        observed.push((packet.composer.sprite_metrics, packet.composer.sprites));
    }
    assert_eq!(observed[0], observed[1]);
    assert_eq!(observed[0].0.candidate_overflow, 1);
    assert_eq!(observed[0].0.admitted, 512);
}

#[test]
fn renderer_hostcalls_write_one_field_after_pause_without_changing_others() {
    use prometeu_bytecode::registry::LifecycleRole;
    use prometeu_vm::LogicalFrameEndingReason;
    let code = assemble("HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nPUSH_F64 f64:0x4008000000000000\nPUSH_F64 f64:0x4010000000000000\nPUSH_I32 1\nPUSH_I32 2\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 2\nFRAME_SYNC\nDUP\nPUSH_I32 9\nHOSTCALL 3\nPOP\nHOSTCALL 4\nFRAME_SYNC\nHALT").unwrap();
    let declarations = [
        ("open", 0, 2),
        ("entity_create_root", 4, 2),
        ("renderer_create", 10, 2),
        ("renderer_set_priority", 2, 1),
        ("renderer_read", 1, 7),
    ]
    .into_iter()
    .map(|(name, arg_slots, ret_slots)| SyscallDecl {
        module: "scene_arena".into(),
        name: name.into(),
        version: 1,
        arg_slots,
        ret_slots,
    })
    .collect();
    let hook = assemble("RET").unwrap();
    let function = |offset, len, role| FunctionDecl {
        lifecycle_role: role,
        code_offset: offset,
        code_len: len,
        signature: int64_signature(0, 0),
        captures: vec![],
        name: None,
        local_slots: 0,
        max_stack_slots: 256,
    };
    let program = TestProgram {
        const_pool: vec![],
        functions: vec![
            function(0, code.len() as u32, LifecycleRole::default()),
            function(code.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
            function(
                (code.len() + hook.len()) as u32,
                hook.len() as u32,
                LifecycleRole::BeforeResume,
            ),
        ],
        code: [code, hook.clone(), hook].concat(),
        debug_info: None,
        exports: vec![],
        syscalls: declarations,
    }
    .serialize();
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime
        .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::SCENE))
        .unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform
            )
            .is_none()
    );
    assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
    assert_eq!(
        runtime.tick_lifecycle(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &mut platform,
            false
        ),
        LogicalFrameEndingReason::LifecycleComplete
    );
    assert!(vm.begin_lifecycle(LifecycleRole::BeforeResume).unwrap());
    assert_eq!(
        runtime.tick_lifecycle(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &mut platform,
            false
        ),
        LogicalFrameEndingReason::LifecycleComplete
    );
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform
            )
            .is_none()
    );
    let values = vm.operand_stack_top(7);
    assert_eq!(
        &*values,
        &[
            Value::Int32(9),
            Value::Int32(1),
            Value::Float(4.0),
            Value::Float(3.0),
            Value::Float(2.0),
            Value::Float(1.0),
            Value::Int32(0)
        ]
    );
}

#[test]
fn managed_open_is_reclaimed_after_guest_allocation_trap() {
    use prometeu_bytecode::registry::{TypeDecl, TypeId, TypeKind};
    use prometeu_test_support::program::scalar_catalog;
    let code = assemble("HOSTCALL 0\nPOP_N 2\nPUSH_I64 4294967296\nARRAY_NEW 9\nHALT").unwrap();
    let program = TestProgram {
        const_pool: vec![],
        functions: vec![FunctionDecl {
            lifecycle_role: Default::default(),
            code_offset: 0,
            code_len: code.len() as u32,
            signature: int64_signature(0, 0),
            captures: vec![],
            name: None,
            local_slots: 0,
            max_stack_slots: 256,
        }],
        code,
        debug_info: None,
        exports: vec![],
        syscalls: vec![SyscallDecl {
            module: "scene_arena".into(),
            name: "begin_managed".into(),
            version: 1,
            arg_slots: 0,
            ret_slots: 2,
        }],
    };
    let mut types = scalar_catalog();
    types.push(TypeDecl { name: None, kind: TypeKind::Array(TypeId(0)) });
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime
        .initialize_vm(
            &mut log,
            &mut vm,
            &cartridge_with_program(program.serialize_with_types(types), caps::SCENE),
        )
        .unwrap();
    let published = runtime.scene_arena.begin_managed_native().unwrap();
    let entity = runtime.scene_arena.create_entity_native(published, 0, None, [1.0, 2.0]).unwrap();
    runtime.scene_arena.publish_managed_native(published).unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let report = runtime
        .tick(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &InputSignals::default(),
            &mut platform,
        )
        .unwrap();
    assert!(
        matches!(report, CrashReport::VmTrap { trap } if trap.code == prometeu_bytecode::TRAP_RESOURCE_LIMIT)
    );
    assert_eq!(runtime.scene_arena.read_position_native(entity).unwrap(), [1.0, 2.0]);
    for _ in 0..63 {
        runtime.scene_arena.open_native().unwrap();
    }
    assert!(runtime.scene_arena.open_native().is_err());
}

#[test]
fn lifecycle_hook_preserves_provisional_scene_and_gameplay_continuation() {
    use prometeu_bytecode::registry::LifecycleRole;
    use prometeu_vm::LogicalFrameEndingReason;
    let main = assemble("FRAME_SYNC\nHALT").unwrap();
    let hook = assemble("RET").unwrap();
    let function = |offset, len, role| FunctionDecl {
        lifecycle_role: role,
        code_offset: offset,
        code_len: len,
        signature: int64_signature(0, 0),
        captures: vec![],
        name: None,
        local_slots: 0,
        max_stack_slots: 256,
    };
    let program = TestProgram {
        const_pool: vec![],
        functions: vec![
            function(0, main.len() as u32, LifecycleRole::default()),
            function(main.len() as u32, hook.len() as u32, LifecycleRole::BeforePause),
        ],
        code: [main, hook].concat(),
        debug_info: None,
        exports: vec![],
        syscalls: vec![],
    }
    .serialize();
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    runtime.initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, 0)).unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    let pending = runtime.scene_arena.begin_managed_native().unwrap();
    let entity = runtime.scene_arena.create_entity_native(pending, 0, None, [3.0, 4.0]).unwrap();
    assert!(vm.begin_lifecycle(LifecycleRole::BeforePause).unwrap());
    assert_eq!(
        runtime.tick_lifecycle(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &mut platform,
            false
        ),
        LogicalFrameEndingReason::LifecycleComplete
    );
    assert_eq!(runtime.scene_arena.read_position_native(entity).unwrap(), [3.0, 4.0]);
    runtime.scene_arena.publish_managed_native(pending).unwrap();
    let another = runtime.scene_arena.begin_managed_native().unwrap();
    runtime.record_terminal_crash(&CrashReport::VmPanic { message: "hook start".into(), pc: None });
    assert!(runtime.scene_arena.close_native(another).is_err());
    assert_eq!(runtime.scene_arena.read_position_native(entity).unwrap(), [3.0, 4.0]);
}

#[test]
fn terminal_trap_reclaims_only_provisional_scenes_after_frame_boundary() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("FRAME_SYNC\nPUSH_BOOL 1\nHOSTCALL 0\nHALT").unwrap();
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    runtime.initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::GFX)).unwrap();
    let published = runtime.scene_arena.begin_managed_native().unwrap();
    let keep = runtime.scene_arena.create_entity_native(published, 0, None, [1.0, 2.0]).unwrap();
    runtime.scene_arena.publish_managed_native(published).unwrap();
    let pending = runtime.scene_arena.begin_managed_native().unwrap();
    let discard = runtime.scene_arena.create_entity_native(pending, 0, None, [3.0, 4.0]).unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    assert_eq!(runtime.scene_arena.read_position_native(discard).unwrap(), [3.0, 4.0]);
    assert!(matches!(
        runtime.tick(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &signals,
            &mut platform
        ),
        Some(CrashReport::VmTrap { .. })
    ));
    assert!(runtime.scene_arena.read_position_native(discard).is_err());
    assert_eq!(runtime.scene_arena.read_position_native(keep).unwrap(), [1.0, 2.0]);

    let code = assemble("FRAME_SYNC\nPUSH_BOOL 1\nHOSTCALL 0\nHALT").unwrap();
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    runtime.initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::GFX)).unwrap();
    let pending = runtime.scene_arena.begin_managed_native().unwrap();
    let discard = runtime.scene_arena.create_entity_native(pending, 0, None, [3.0, 4.0]).unwrap();
    assert_eq!(runtime.scene_arena.loading_epoch(), 0);
    for _ in 0..2 {
        assert!(
            runtime
                .debug_step_instruction(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(runtime.scene_arena.read_position_native(discard).unwrap(), [3.0, 4.0]);
        assert_eq!(runtime.scene_arena.loading_epoch(), 1);
    }
    assert!(matches!(
        runtime.debug_step_instruction(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vm,
            &mut platform
        ),
        Some(CrashReport::VmTrap { .. })
    ));
    assert!(runtime.scene_arena.read_position_native(discard).is_err());
}

#[test]
fn scene_hostcalls_read_back_the_same_resident_position() {
    for (cap_enabled, native_write) in [(false, false), (true, false), (false, true), (true, true)]
    {
        let cap = prometeu_hal::telemetry::CertificationConfig {
            enabled: cap_enabled,
            cycles_budget_per_frame: Some(1),
            ..Default::default()
        };
        let mut runtime = VirtualMachineRuntime::new(Some(cap));
        let mut log = LogService::new(4096);
        let mut vm = VirtualMachine::default();
        let code = assemble("HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nHOSTCALL 1\nDUP\nPUSH_F64 f64:0x4014000000000000\nPUSH_F64 f64:0x4018000000000000\nHOSTCALL 2\nPOP\nHOSTCALL 3\nFRAME_SYNC\nHALT").unwrap();
        let declarations = [
            ("open", 0, 2),
            ("entity_create_root", 4, 2),
            (if native_write { "transform_write" } else { "position_set" }, 3, 1),
            (if native_write { "position_read" } else { "transform_read" }, 1, 3),
        ]
        .into_iter()
        .map(|(name, arg_slots, ret_slots)| SyscallDecl {
            module: "scene_arena".into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots,
        })
        .collect();
        let program = serialized_single_function_module_with_consts(
            code,
            vec![ConstantPoolEntry::Null],
            declarations,
        );
        let cartridge = cartridge_with_program(program, caps::SCENE);
        runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        assert!(
            runtime
                .debug_step_instruction(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &mut platform
                )
                .is_none()
        );
        let json = serde_json::to_string(&vm.operand_stack_top(2)).unwrap();
        assert!(json.contains("<native-reference>"));
        let restored: prometeu_hal::ValueSnapshot = serde_json::from_str(&json).unwrap();
        assert!(!restored.iter().any(|value| matches!(value, Value::NativeRef(_))));
        assert!(
            runtime
                .tick(
                    &mut log,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut files,
                    &mut next,
                    &mut vm,
                    &InputSignals::default(),
                    &mut platform
                )
                .is_none()
        );
        assert_eq!(
            &vm.operand_stack_top(3)[..],
            &[Value::Float(6.0), Value::Float(5.0), Value::Int32(0)]
        );
        assert_eq!(runtime.atomic_telemetry.snapshot().scene_structural_ops, 2);
        assert_eq!(runtime.atomic_telemetry.snapshot().violations > 0, cap_enabled);
    }
}

#[path = "tests_fs_memcard.rs"]
mod fs_memcard;

#[test]
fn scene_open_respects_zero_and_positive_budget() {
    let declaration = SyscallDecl {
        module: "scene_arena".into(),
        name: "open".into(),
        version: 1,
        arg_slots: 0,
        ret_slots: 2,
    };
    let program = serialized_single_function_module(
        assemble("HOSTCALL 0\nFRAME_SYNC\nHALT").unwrap(),
        vec![declaration],
    );
    let cartridge = cartridge_with_program(program, caps::SCENE);
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut vm = VirtualMachine::default();
    let mut log = LogService::new(4096);
    runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
    vm.prepare_boot_call().unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut host = super::dispatch::VmRuntimeHost {
        runtime: &mut runtime,
        log_service: &mut log,
        fs: &mut fs,
        fs_state: &mut fs_state,
        memcard: &mut memcard,
        open_files: &mut files,
        next_handle: &mut next,
    };
    let mut context = prometeu_hal::HostContext::new(None);
    let initial_pc = vm.pc();
    let zero = vm.run_budget(0, &mut host, &mut context).unwrap();
    assert_eq!(zero.cycles_used, 0);
    assert_eq!(vm.pc(), initial_pc);
    assert!(vm.operand_stack_top(1).is_empty());
    let one = vm.run_budget(1, &mut host, &mut context).unwrap();
    assert_eq!(one.cycles_used, 1);
    assert!(vm.pc() > initial_pc);
    assert!(matches!(&vm.operand_stack_top(2)[..], [Value::NativeRef(_), Value::Int32(0)]));
}

#[test]
fn scene_child_create_with_null_parent_does_not_create_root() {
    let declarations = [("open", 0, 2), ("entity_create", 5, 2)]
        .into_iter()
        .map(|(name, arg_slots, ret_slots)| SyscallDecl {
            module: "scene_arena".into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots,
        })
        .collect();
    let code = assemble("HOSTCALL 0\nPUSH_I32 0\nPUSH_CONST 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nFRAME_SYNC\nHALT").unwrap();
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::Null],
        declarations,
    );
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut vm = VirtualMachine::default();
    let mut log = LogService::new(4096);
    runtime
        .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::SCENE))
        .unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform
            )
            .is_none()
    );
    assert_eq!(&vm.operand_stack_top(2)[..], &[Value::Null, Value::Int32(1)]);
    assert_eq!(runtime.atomic_telemetry.snapshot().scene_structural_ops, 1);
}

#[test]
fn scene_import_is_rejected_without_capability_and_in_shell() {
    for name in ["open", "begin_managed"] {
        let declaration = SyscallDecl {
            module: "scene_arena".into(),
            name: name.into(),
            version: 1,
            arg_slots: 0,
            ret_slots: 2,
        };
        let program = serialized_single_function_module(
            assemble("HOSTCALL 0\nFRAME_SYNC\nHALT").unwrap(),
            vec![declaration],
        );
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut vm = VirtualMachine::default();
        let mut log = LogService::new(4096);
        assert!(
            runtime
                .initialize_vm(
                    &mut log,
                    &mut vm,
                    &cartridge_with_program(program.clone(), caps::NONE)
                )
                .is_err()
        );
        let shell = cartridge_with_program_and_mode(program, caps::SCENE, AppMode::Shell);
        runtime.initialize_vm(&mut log, &mut vm, &shell).unwrap();
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut platform = TestPlatform::new();
        let report = runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform,
            )
            .unwrap();
        assert!(
            matches!(report, CrashReport::VmTrap { trap } if trap.code == prometeu_bytecode::TRAP_INVALID_SYSCALL)
        );
        assert_eq!(runtime.scene_arena.frame_telemetry().0, 0);
    }
}

#[test]
fn scene_foreign_reference_from_rust_is_refused_by_destination_vm() {
    let open = || SyscallDecl {
        module: "scene_arena".into(),
        name: "open".into(),
        version: 1,
        arg_slots: 0,
        ret_slots: 2,
    };
    let create = || SyscallDecl {
        module: "scene_arena".into(),
        name: "entity_create_root".into(),
        version: 1,
        arg_slots: 4,
        ret_slots: 2,
    };
    let read = SyscallDecl {
        module: "scene_arena".into(),
        name: "position_read".into(),
        version: 1,
        arg_slots: 1,
        ret_slots: 3,
    };
    let mut a = VirtualMachineRuntime::new(None);
    let mut va = VirtualMachine::default();
    let mut b = VirtualMachineRuntime::new(None);
    let mut vb = VirtualMachine::default();
    let mut log = LogService::new(4096);
    let setup = "HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\n";
    let pa = serialized_single_function_module_with_consts(
        assemble(&format!("{setup}FRAME_SYNC\nHALT")).unwrap(),
        vec![ConstantPoolEntry::Null],
        vec![open(), create()],
    );
    let pb = serialized_single_function_module_with_consts(
        assemble(&format!("{setup}HOSTCALL 2\nFRAME_SYNC\nHALT")).unwrap(),
        vec![ConstantPoolEntry::Null],
        vec![open(), create(), read],
    );
    a.initialize_vm(&mut log, &mut va, &cartridge_with_program(pa, caps::SCENE)).unwrap();
    b.initialize_vm(&mut log, &mut vb, &cartridge_with_program(pb, caps::SCENE)).unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    assert!(
        a.tick(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut va,
            &InputSignals::default(),
            &mut platform
        )
        .is_none()
    );
    let foreign = va.operand_stack_top(1)[0].clone();
    assert!(matches!(foreign, Value::NativeRef(_)));
    let target_pc = assemble(setup).unwrap().len();
    for _ in 0..5 {
        assert!(
            b.debug_step_instruction(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vb,
                &mut platform
            )
            .is_none()
        );
    }
    assert_eq!(vb.pc(), target_pc);
    vb.push(foreign.clone()).unwrap();
    assert!(
        b.debug_step_instruction(
            &mut log,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut files,
            &mut next,
            &mut vb,
            &mut platform
        )
        .is_none()
    );
    assert_eq!(
        &vb.operand_stack_top(3)[..],
        &[Value::Float(0.0), Value::Float(0.0), Value::Int32(1)]
    );
    assert_eq!(va.operand_stack_top(1)[0], foreign);
}

#[test]
fn scene_query_hostcalls_consume_the_resident_result() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("HOSTCALL 0\nDUP\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 5\nPUSH_BOOL 1\nPUSH_I32 11\nPUSH_I32 12\nPUSH_I32 13\nPUSH_I32 14\nPUSH_I32 15\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nPUSH_F64 f64:0x4008000000000000\nPUSH_F64 f64:0x4010000000000000\nPUSH_BOOL 1\nPUSH_BOOL 0\nHOSTCALL 2\nPOP\nPOP\nPOP\nHOSTCALL 3\nPUSH_I32 13\nHOSTCALL 4\nFRAME_SYNC\nHALT").unwrap();
    let declarations = [
        ("open", 0, 2),
        ("entity_create_root", 4, 2),
        ("sprite_set", 13, 1),
        ("query_sprites", 1, 2),
        ("count_sprites", 2, 2),
        ("renderer_create", 10, 2),
    ]
    .into_iter()
    .map(|(name, arg_slots, ret_slots)| SyscallDecl {
        module: "scene_arena".into(),
        name: name.into(),
        version: 1,
        arg_slots,
        ret_slots,
    })
    .collect();
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::Null],
        declarations,
    );
    runtime
        .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::SCENE))
        .unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    let report = runtime.tick(
        &mut log,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut files,
        &mut next,
        &mut vm,
        &InputSignals::default(),
        &mut platform,
    );
    assert!(report.is_none(), "{report:?}");
    assert_eq!(&vm.operand_stack_top(2)[..], &[Value::Int32(1), Value::Int32(0)]);
    assert_eq!(runtime.atomic_telemetry.snapshot().scene_query_visits, 1);
}

#[test]
fn scene_sprite_hostcalls_round_trip_resident_fields() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("HOSTCALL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 4\nDUP\nPUSH_BOOL 1\nPUSH_I32 11\nPUSH_I32 12\nPUSH_I32 13\nPUSH_I32 14\nPUSH_I32 15\nPUSH_F64 f64:0x3ff0000000000000\nPUSH_F64 f64:0x4000000000000000\nPUSH_F64 f64:0x4008000000000000\nPUSH_F64 f64:0x4010000000000000\nPUSH_BOOL 1\nPUSH_BOOL 0\nHOSTCALL 2\nPOP\nHOSTCALL 3\nFRAME_SYNC\nHALT").unwrap();
    let declarations = [
        ("open", 0, 2),
        ("entity_create_root", 4, 2),
        ("sprite_set", 13, 1),
        ("sprite_read", 1, 13),
        ("renderer_create", 10, 2),
    ]
    .into_iter()
    .map(|(name, arg_slots, ret_slots)| SyscallDecl {
        module: "scene_arena".into(),
        name: name.into(),
        version: 1,
        arg_slots,
        ret_slots,
    })
    .collect();
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::Null],
        declarations,
    );
    runtime
        .initialize_vm(&mut log, &mut vm, &cartridge_with_program(program, caps::SCENE))
        .unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut files = HashMap::new();
    let mut next = 1;
    let mut platform = TestPlatform::new();
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut files,
                &mut next,
                &mut vm,
                &InputSignals::default(),
                &mut platform
            )
            .is_none()
    );
    assert_eq!(
        &vm.operand_stack_top(13)[..],
        &[
            Value::Boolean(false),
            Value::Boolean(true),
            Value::Float(4.0),
            Value::Float(3.0),
            Value::Float(2.0),
            Value::Float(1.0),
            Value::Int32(15),
            Value::Int32(14),
            Value::Int32(13),
            Value::Int32(12),
            Value::Int32(11),
            Value::Boolean(true),
            Value::Int32(0)
        ]
    );
}

#[test]
fn initialize_vm_applies_cartridge_capabilities_before_loader_resolution() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::NONE);

    let res = runtime.initialize_vm(&mut log_service, &mut vm, &cartridge);

    assert!(matches!(res, Err(CrashReport::VmInit { error: VmInitError::LoaderPatchFailed(_) })));
    assert_eq!(runtime.current_app_id, prometeu_hal::title_identity::AppId::SYSTEM);
    assert_eq!(vm.pc(), 0);
    assert_eq!(vm.operand_stack_top(1), Vec::<Value>::new());
}

#[test]
fn initialize_vm_succeeds_when_cartridge_capabilities_cover_hostcalls() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut vm = VirtualMachine::default();
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

    let res = runtime.initialize_vm(&mut log_service, &mut vm, &cartridge);

    assert!(res.is_ok());
    assert_eq!(
        runtime.current_app_id,
        "00000000-0000-4000-8000-00000000002a"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap()
    );
    assert!(vm.is_halted());
    vm.prepare_boot_call().unwrap();
    assert!(!vm.is_halted());
}

#[test]
fn tick_returns_error_when_vm_ends_slice_with_trap() {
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
    let code = assemble("PUSH_BOOL 1\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");

    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("trap must surface as runtime error");

    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, TRAP_TYPE);
            assert!(trap.message.contains("Expected integer at index 0"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
    assert!(matches!(runtime.last_crash_report, Some(CrashReport::VmTrap { .. })));
}

#[test]
fn tick_system_profile_rejects_gfx_game_surface() {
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
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program_and_mode(program, caps::GFX, AppMode::Shell);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("system gfx call must trap");

    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, prometeu_bytecode::TRAP_INVALID_SYSCALL);
            assert!(trap.message.contains("GfxClear is only available to the Game profile"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
}

#[test]
fn reserve_uninstalled_tilemap_traps_and_emits_diagnostic() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    let code =
        assemble("PUSH_I32 7\nPUSH_I32 3\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHALT").unwrap();
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "reserve_tilemap".into(),
            version: 1,
            arg_slots: 4,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);
    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).unwrap();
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
    assert!(matches!(report, Some(CrashReport::VmTrap { .. })));
    let messages: Vec<_> =
        log_service.get_recent(20).iter().map(|event| event.body.message().to_owned()).collect();
    assert!(
        messages.iter().any(|message| message.contains("Tilemap reserve failed")
            && message.contains("TilemapBankUnavailable")),
        "{messages:?}"
    );
}

#[test]
fn tick_system_profile_rejects_composer_game_surface() {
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
    let code = assemble("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHALT")
        .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "reserve_tilemap".into(),
            version: 1,
            arg_slots: 4,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program_and_mode(program, caps::GFX, AppMode::Shell);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("system composer call must trap");

    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, prometeu_bytecode::TRAP_INVALID_SYSCALL);
            assert!(
                trap.message
                    .contains("ComposerReserveTilemap is only available to the Game profile")
            );
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
}

#[test]
fn tick_game_profile_rejects_gfxui_shell_surface() {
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
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfxui".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program_and_mode(program, caps::GFXUI, AppMode::Game);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("game gfxui call must trap");

    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, prometeu_bytecode::TRAP_INVALID_SYSCALL);
            assert!(trap.message.contains("GfxUiClear is only available to the Shell profile"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
}

#[test]
fn tick_shell_profile_closes_gfxui_commands_into_shell_packet() {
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
    let code = assemble("PUSH_I32 287454020\nHOSTCALL 0\nFRAME_SYNC\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfxui".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program_and_mode(program, caps::GFXUI, AppMode::Shell);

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

    assert!(report.is_none());
    let submission =
        runtime.render_manager.latest_complete_submission().expect("closed submission");
    let prometeu_hal::RenderSubmissionPacket::ShellUi(packet) = &submission.packet else {
        panic!("expected ShellUi submission");
    };
    assert_eq!(packet.commands.len(), 1);
    assert!(matches!(packet.commands[0], prometeu_hal::GfxUiCommand::Clear { .. }));
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x11223344).raw());
    assert_eq!(runtime.frame_scheduler.completed_game_frames(), 0);
    assert_eq!(runtime.frame_scheduler.active_game_frame_id(), None);
}

#[test]
fn tick_gfx2d_clear_buffers_without_immediate_pixel_mutation_before_frame_close() {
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
    let code = assemble("PUSH_I32 287454020\nHOSTCALL 0\nJMP 0").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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

    assert!(report.is_none());
    assert!(runtime.render_manager.latest_complete_submission().is_none());
    assert!(matches!(
        runtime.gfx2d_commands.first(),
        Some(prometeu_hal::Gfx2dCommand::Clear { color })
            if *color == Color::from_raw(0x11223344)
    ));
    assert_ne!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x11223344).raw());
}

#[test]
fn tick_gfx2d_draw_text_buffers_without_immediate_pixel_mutation_before_frame_close() {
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
    let code =
        assemble("PUSH_I32 0\nPUSH_I32 0\nPUSH_CONST 0\nPUSH_I32 287454020\nHOSTCALL 0\nJMP 0")
            .expect("assemble");
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::String("I".into())],
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "draw_text".into(),
            version: 1,
            arg_slots: 4,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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

    assert!(report.is_none());
    assert!(runtime.render_manager.latest_complete_submission().is_none());
    assert!(matches!(
        runtime.gfx2d_commands.first(),
        Some(prometeu_hal::Gfx2dCommand::DrawText { x: 0, y: 0, text, color })
            if text == "I" && *color == Color::from_raw(0x11223344)
    ));
    assert_ne!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x11223344).raw());
}

#[test]
fn tick_system_profile_rejects_bank_game_surface() {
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
    let cartridge = cartridge_with_program_and_mode(program, caps::BANK, AppMode::Shell);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("system bank call must trap");

    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, prometeu_bytecode::TRAP_INVALID_SYSCALL);
            assert!(trap.message.contains("BankInfo is only available to the Game profile"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
}

#[test]
fn tick_system_profile_can_use_shared_log_transport() {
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
    let code = assemble("PUSH_I32 2\nPUSH_CONST 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::String("system log".into())],
        vec![SyscallDecl {
            module: "log".into(),
            name: "write".into(),
            version: 1,
            arg_slots: 2,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program_and_mode(program, caps::LOG, AppMode::Shell);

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

    assert!(report.is_none(), "system log transport must remain internally shared");
    assert!(vm.is_halted());
}

#[test]
fn unpatched_hostcall_is_rejected_before_tick() {
    let bytes = serialized_single_function_module(assemble("HOSTCALL 0\nHALT").unwrap(), vec![]);
    let mut vm = VirtualMachine::default();
    assert!(vm.initialize(bytes).is_err());
    assert!(vm.is_halted());
}

#[test]
fn tick_renders_bound_eight_pixel_tilemap_through_frame_composer_path() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let signals = InputSignals::default();
    let program =
        serialized_single_function_module(assemble("FRAME_SYNC\nHALT").expect("assemble"), vec![]);
    let cartridge = cartridge_with_program(program, caps::NONE);

    let banks = Arc::new(MemoryBanks::new());
    banks.install_glyph_bank(0, Arc::new(runtime_test_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
    banks.install_tilemap_bank(0, Arc::new(runtime_test_tilemap(0, 2, TileSize::Size8)));
    let mut platform = TestPlatform::new_with_memory_banks(Arc::clone(&banks));
    let glyph_slot_index = platform.local_hardware().assets.glyph_asset_slot_index();
    let mut slots = [None; 16];
    slots[0] = Some(0);
    glyph_slot_index.rebuild_from_slots(&slots);
    let binding = platform.game2d_frame_composer().reserve_tilemap(0, 0, 0, 0).unwrap();
    assert_eq!(
        platform.game2d_frame_composer().set_tilemap_enabled(binding, true),
        ComposerOpStatus::Ok
    );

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

    assert!(report.is_none(), "frame render path must not crash");
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::BLUE.raw());
}

#[test]
fn tick_renders_tilemap_through_public_composer_syscalls() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let signals = InputSignals::default();
    let code = assemble(
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 0\nHOSTCALL 3\nPOP_N 1\n\
         PUSH_I32 0\nPUSH_I32 0\nHOSTCALL 1\n\
         PUSH_I32 0\nPUSH_I32 2\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 2\n\
         FRAME_SYNC\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![
            SyscallDecl {
                module: "composer".into(),
                name: "reserve_tilemap".into(),
                version: 1,
                arg_slots: 4,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "composer".into(),
                name: "set_camera".into(),
                version: 1,
                arg_slots: 2,
                ret_slots: 0,
            },
            SyscallDecl {
                module: "composer".into(),
                name: "emit_screen_sprite".into(),
                version: 1,
                arg_slots: 9,
                ret_slots: 1,
            },
            SyscallDecl {
                module: "composer".into(),
                name: "enable_tilemap".into(),
                version: 1,
                arg_slots: 1,
                ret_slots: 1,
            },
        ],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

    let banks = Arc::new(MemoryBanks::new());
    banks.install_glyph_bank(0, Arc::new(runtime_test_glyph_bank(TileSize::Size8, 2, Color::BLUE)));
    banks.install_tilemap_bank(0, Arc::new(runtime_test_tilemap(0, 2, TileSize::Size8)));
    let mut platform = TestPlatform::new_with_memory_banks(Arc::clone(&banks));
    let glyph_slot_index = platform.local_hardware().assets.glyph_asset_slot_index();
    let mut slots = [None; 16];
    slots[0] = Some(0);
    glyph_slot_index.rebuild_from_slots(&slots);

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

    assert!(report.is_none(), "public composer path must not crash");
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::Ok as i64)]);
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::BLUE.raw());
}

#[test]
fn tick_draw_text_survives_no_tilemap_frame_path() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let signals = InputSignals::default();
    let code = assemble(
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_CONST 0\nPUSH_I32 287454020\nHOSTCALL 0\nFRAME_SYNC\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::String("I".into())],
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "draw_text".into(),
            version: 1,
            arg_slots: 4,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);
    let mut platform = TestPlatform::new();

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

    assert!(report.is_none(), "no-tilemap overlay text must not crash");
    let submission =
        runtime.render_manager.latest_complete_submission().expect("closed submission");
    let prometeu_hal::RenderSubmissionPacket::Game2D(packet) = &submission.packet else {
        panic!("expected Game2D submission");
    };
    assert_eq!(packet.gfx2d.len(), 1);
    assert!(matches!(packet.gfx2d[0], prometeu_hal::Gfx2dCommand::DrawText { .. }));
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x11223344).raw());
}

#[test]
fn tick_game_submissions_are_immutable_and_latest_complete_wins() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let signals = InputSignals::default();
    let code = assemble("PUSH_I32 287454020\nHOSTCALL 0\nFRAME_SYNC\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);
    let mut platform = TestPlatform::new();

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let first_report = runtime.tick(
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
    assert!(first_report.is_none());
    let first_submission =
        runtime.render_manager.latest_complete_submission().expect("first submission").clone();
    let prometeu_hal::RenderSubmissionPacket::Game2D(first_packet) = &first_submission.packet
    else {
        panic!("expected first Game2D submission");
    };
    assert_eq!(first_packet.gfx2d.len(), 1);
    assert!(matches!(
        first_packet.gfx2d[0],
        prometeu_hal::Gfx2dCommand::Clear { color } if color == Color::from_raw(0x11223344)
    ));
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x11223344).raw());
    assert_eq!(runtime.frame_scheduler.completed_game_frames(), 1);

    let second_packet = prometeu_hal::Game2DFramePacket::new(
        Default::default(),
        vec![prometeu_hal::Gfx2dCommand::Clear { color: Color::from_raw(0x55667788) }],
    );
    runtime
        .render_manager
        .close_frame_with_packet(prometeu_hal::RenderSubmissionPacket::Game2D(second_packet))
        .expect("manual Game2D packet matches active mode");
    let latest = runtime.render_manager.latest_complete_submission().expect("latest submission");
    assert_ne!(latest.frame_id, first_submission.frame_id);
    let prometeu_hal::RenderSubmissionPacket::Game2D(latest_packet) = &latest.packet else {
        panic!("expected latest Game2D submission");
    };
    let prometeu_hal::Gfx2dCommand::Clear { color: latest_color } = latest_packet.gfx2d[0] else {
        panic!("expected latest clear command");
    };
    assert_eq!(latest_color, Color::from_raw(0x55667788));
    assert!(matches!(
        first_packet.gfx2d[0],
        prometeu_hal::Gfx2dCommand::Clear { color } if color == Color::from_raw(0x11223344)
    ));
    platform
        .render_submission_sink()
        .submit_render_submission(latest.clone())
        .expect("local sink should publish latest submission");
    assert_eq!(platform.local_hardware().gfx.front_buffer()[0], Color::from_raw(0x55667788).raw());
}

#[test]
fn initialize_vm_success_clears_previous_crash_report() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    runtime.last_crash_report = Some(CrashReport::VmPanic { message: "stale".into(), pc: Some(1) });

    let mut vm = VirtualMachine::default();
    let code = assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    assert!(runtime.last_crash_report.is_none());
}

#[test]
fn reset_clears_cartridge_scoped_runtime_state() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut vm = VirtualMachine::default();
    let fs_state = FsState::Mounted;
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let next_handle = 9;

    runtime.tick_index = 77;
    runtime.logical_frame_index = 12;
    runtime.logical_frame_active = true;
    runtime.logical_frame_remaining_cycles = 345;
    runtime.last_frame_cpu_time_us = 678;
    open_files.insert(7, "/save.dat".into());
    runtime.current_app_id = "00000000-0000-4000-8000-00000000002a"
        .parse::<prometeu_hal::title_identity::AppId>()
        .unwrap();
    runtime.current_cartridge_title = "Cart".into();
    runtime.current_cartridge_app_version = "1.2.3".into();
    runtime.current_cartridge_app_mode = AppMode::Shell;
    runtime.logs_written_this_frame.insert(
        "00000000-0000-4000-8000-00000000002a"
            .parse::<prometeu_hal::title_identity::AppId>()
            .unwrap(),
        3,
    );
    runtime.atomic_telemetry.logs_count.store(5, Ordering::Relaxed);
    runtime.atomic_telemetry.current_logs_count.store(8, Ordering::Relaxed);
    runtime.atomic_telemetry.frame_index.store(8, Ordering::Relaxed);
    runtime.atomic_telemetry.cycles_used.store(99, Ordering::Relaxed);
    runtime.atomic_telemetry.completed_logical_frames.store(2, Ordering::Relaxed);
    runtime.last_crash_report =
        Some(CrashReport::VmPanic { message: "stale".into(), pc: Some(55) });
    runtime.paused = true;
    runtime.debug_step_request = true;
    runtime.frame_start_heap_allocations = 11;
    runtime.frame_start_string_materializations = 22;
    runtime.needs_prepare_entry_call = true;
    runtime
        .gfxui_commands
        .push(prometeu_hal::GfxUiCommand::Clear { color: Color::from_raw(0x11223344) });

    runtime.reset(&mut vm);

    assert_eq!(runtime.tick_index, 77);
    assert_eq!(fs_state, FsState::Mounted);
    assert_eq!(runtime.logical_frame_index, 0);
    assert!(!runtime.logical_frame_active);
    assert_eq!(runtime.logical_frame_remaining_cycles, 0);
    assert_eq!(runtime.last_frame_cpu_time_us, 0);
    assert_eq!(open_files.len(), 1);
    assert_eq!(next_handle, 9);
    assert_eq!(runtime.current_app_id, prometeu_hal::title_identity::AppId::SYSTEM);
    assert!(runtime.current_cartridge_title.is_empty());
    assert!(runtime.current_cartridge_app_version.is_empty());
    assert_eq!(runtime.current_cartridge_app_mode, AppMode::Game);
    assert!(runtime.logs_written_this_frame.is_empty());
    assert!(runtime.gfxui_commands.is_empty());
    assert_eq!(runtime.atomic_telemetry.logs_count.load(Ordering::Relaxed), 0);
    assert_eq!(runtime.atomic_telemetry.current_logs_count.load(Ordering::Relaxed), 0);
    assert_eq!(runtime.atomic_telemetry.frame_index.load(Ordering::Relaxed), 0);
    assert_eq!(runtime.atomic_telemetry.cycles_used.load(Ordering::Relaxed), 0);
    assert_eq!(runtime.atomic_telemetry.completed_logical_frames.load(Ordering::Relaxed), 0);
    assert!(runtime.last_crash_report.is_none());
    assert!(!runtime.paused);
    assert!(!runtime.debug_step_request);
    assert_eq!(runtime.frame_start_heap_allocations, 0);
    assert_eq!(runtime.frame_start_string_materializations, 0);
    assert!(!runtime.needs_prepare_entry_call);
    assert_eq!(vm.pc(), 0);
}

#[test]
fn tick_numeric_happy_path_records_zero_internal_allocations() {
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
    let code =
        assemble("PUSH_I32 1\nPUSH_I32 2\nADD\nPOP_N 1\nFRAME_SYNC\nHALT").expect("assemble");
    let program = serialized_single_function_module(code, vec![]);
    let cartridge = cartridge_with_program(program, caps::NONE);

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

    assert!(report.is_none());
    let snapshot = runtime.atomic_telemetry.snapshot();
    assert_eq!(snapshot.vm_heap_allocations, 0);
    assert_eq!(snapshot.vm_string_materializations, 0);
}

#[test]
fn tick_already_materialized_string_path_records_zero_internal_allocations() {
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
    let code = assemble("PUSH_CONST 0\nSET_GLOBAL 0\nGET_GLOBAL 0\nPOP_N 1\nFRAME_SYNC\nHALT")
        .expect("assemble");
    let program = serialized_single_function_module_with_consts(
        code,
        vec![ConstantPoolEntry::String("steady".into())],
        vec![],
    );
    let cartridge = cartridge_with_program(program, caps::NONE);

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

    assert!(report.is_none());
    let snapshot = runtime.atomic_telemetry.snapshot();
    assert_eq!(snapshot.vm_heap_allocations, 0);
    assert_eq!(snapshot.vm_string_materializations, 0);
}

#[test]
fn initialize_vm_failure_clears_previous_identity_and_handles() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut vm = VirtualMachine::default();

    let good_program = serialized_single_function_module(
        assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble"),
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let good_cartridge = cartridge_with_program(good_program, caps::GFX);
    runtime
        .initialize_vm(&mut log_service, &mut vm, &good_cartridge)
        .expect("runtime must initialize");

    open_files.insert(5, "/save.dat".into());

    let next_handle = 6;
    runtime.paused = true;
    runtime.debug_step_request = true;
    runtime.atomic_telemetry.cycles_used.store(123, Ordering::Relaxed);

    let bad_program = serialized_single_function_module(
        assemble("PUSH_I32 0\nHOSTCALL 0\nHALT").expect("assemble"),
        vec![SyscallDecl {
            module: "gfx2d".into(),
            name: "clear".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 0,
        }],
    );
    let bad_cartridge = cartridge_with_program(bad_program, caps::NONE);

    let res = runtime.initialize_vm(&mut log_service, &mut vm, &bad_cartridge);

    assert!(matches!(res, Err(CrashReport::VmInit { error: VmInitError::LoaderPatchFailed(_) })));
    assert_eq!(runtime.current_app_id, prometeu_hal::title_identity::AppId::SYSTEM);
    assert!(runtime.current_cartridge_title.is_empty());
    assert!(runtime.current_cartridge_app_version.is_empty());
    assert_eq!(runtime.current_cartridge_app_mode, AppMode::Game);
    assert_eq!(open_files.len(), 1);
    assert_eq!(next_handle, 6);
    assert!(!runtime.paused);
    assert!(!runtime.debug_step_request);
    assert_eq!(runtime.atomic_telemetry.cycles_used.load(Ordering::Relaxed), 0);
    assert!(matches!(runtime.last_crash_report, Some(CrashReport::VmInit { .. })));
}

#[test]
fn tick_composer_release_invalid_binding_returns_error() {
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
    let code = assemble("PUSH_I32 99\nHOSTCALL 0\nHALT").expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "release_tilemap".into(),
            version: 1,
            arg_slots: 1,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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
    assert_eq!(
        vm.operand_stack_top(1),
        vec![Value::Int64(ComposerOpStatus::TilemapBindingInvalid as i64)]
    );
}

#[test]
fn tick_composer_emit_sprite_operational_error_returns_status_not_crash() {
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
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::BankInvalid as i64)]);
}

#[test]
fn tick_composer_hud_glyph_resolves_and_returns_status() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let banks = Arc::new(MemoryBanks::new());
    banks.install_glyph_bank(0, Arc::new(runtime_test_glyph_bank(TileSize::Size8, 0, Color::BLUE)));
    let mut platform = TestPlatform::new_with_memory_banks(banks);
    let code = assemble("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 4\nPUSH_I32 4\nHOSTCALL 0\nPOP\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 99\nPUSH_I32 4\nPUSH_I32 4\nHOSTCALL 0\nHALT").unwrap();
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_hud_glyph".into(),
            version: 1,
            arg_slots: 5,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);
    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).unwrap();
    let report = runtime.tick(
        &mut log_service,
        &mut fs,
        &mut fs_state,
        &mut memcard,
        &mut open_files,
        &mut next_handle,
        &mut vm,
        &InputSignals::default(),
        &mut platform,
    );
    assert!(report.is_none());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::BankInvalid as i64)]);
    assert!(
        platform
            .local_hardware()
            .frame_composer
            .close_game2d_packet()
            .composer
            .hud
            .commands
            .is_empty()
    );
}

#[test]
fn tick_composer_emit_sprite_invalid_palette_returns_bank_invalid() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut log_service = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files: HashMap<u32, String> = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let banks = Arc::new(MemoryBanks::new());
    banks.install_glyph_bank(0, Arc::new(runtime_test_glyph_bank(TileSize::Size8, 0, Color::BLUE)));
    let mut platform = TestPlatform::new_with_memory_banks(banks);
    let signals = InputSignals::default();
    let code = assemble(
        "PUSH_I32 0\nPUSH_I32 1\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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
    assert!(report.is_none(), "invalid palette must not crash VM execution");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::BankInvalid as i64)]);
}

#[test]
fn tick_composer_emit_sprite_invalid_layer_returns_status_not_crash() {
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
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 8\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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
    assert!(report.is_none(), "invalid layer must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::LayerInvalid as i64)]);
}

#[test]
fn tick_composer_emit_sprite_layer_seven_is_accepted() {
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
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 7\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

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
    assert!(report.is_none(), "layer 7 must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(ComposerOpStatus::BankInvalid as i64)]);
}

#[test]
fn tick_composer_emit_sprite_invalid_range_returns_status_not_crash() {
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
        "PUSH_I32 0\nPUSH_I32 64\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);
    let asset_data = test_glyph_asset_data();

    platform.local_hardware().assets.initialize_for_cartridge(
        vec![test_glyph_asset_entry("tile_asset", asset_data.len())],
        vec![prometeu_hal::asset::PreloadEntry { asset_id: 7, slot: 0 }],
        AssetsPayloadSource::from_bytes(asset_data),
    );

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
    assert!(report.is_none(), "invalid composer parameter range must not crash");
    assert!(vm.is_halted());
    assert_eq!(
        vm.operand_stack_top(1),
        vec![Value::Int64(ComposerOpStatus::ArgRangeInvalid as i64)]
    );
}

#[test]
fn tick_audio_play_sample_operational_error_returns_status_not_crash() {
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
        "PUSH_I32 -1\nPUSH_I32 0\nPUSH_I32 255\nPUSH_I32 128\nPUSH_I32 1\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "audio".into(),
            name: "play_sample".into(),
            version: 1,
            arg_slots: 5,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::AUDIO);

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
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AudioOpStatus::ArgRangeInvalid as i64)]);
}

#[test]
fn tick_audio_play_voice_invalid_returns_status_not_crash() {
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
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 16\nPUSH_I32 255\nPUSH_I32 128\nPUSH_I32 1\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "audio".into(),
            name: "play".into(),
            version: 1,
            arg_slots: 7,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::AUDIO);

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
    assert!(report.is_none(), "invalid voice must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AudioOpStatus::VoiceInvalid as i64)]);
}

#[test]
fn tick_audio_play_missing_asset_returns_status_not_crash() {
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
        "PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 255\nPUSH_I32 128\nPUSH_I32 1\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "audio".into(),
            name: "play".into(),
            version: 1,
            arg_slots: 7,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::AUDIO);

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
    assert!(report.is_none(), "missing audio asset must not crash");
    assert!(vm.is_halted());
    assert_eq!(vm.operand_stack_top(1), vec![Value::Int64(AudioOpStatus::BankInvalid as i64)]);
}

#[test]
fn tick_audio_play_type_mismatch_surfaces_trap_not_panic() {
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
        "PUSH_BOOL 1\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 255\nPUSH_I32 128\nPUSH_I32 1\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "audio".into(),
            name: "play".into(),
            version: 1,
            arg_slots: 7,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::AUDIO);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("type mismatch must surface as trap");
    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, TRAP_TYPE);
            assert!(trap.message.contains("Expected integer at index 0"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
    assert!(matches!(runtime.last_crash_report, Some(CrashReport::VmTrap { .. })));
}

#[test]
fn tick_composer_emit_sprite_type_mismatch_surfaces_trap_not_panic() {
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
        "PUSH_BOOL 1\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 0\nHOSTCALL 0\nHALT",
    )
    .expect("assemble");
    let program = serialized_single_function_module(
        code,
        vec![SyscallDecl {
            module: "composer".into(),
            name: "emit_screen_sprite".into(),
            version: 1,
            arg_slots: 9,
            ret_slots: 1,
        }],
    );
    let cartridge = cartridge_with_program(program, caps::GFX);

    runtime.initialize_vm(&mut log_service, &mut vm, &cartridge).expect("runtime must initialize");
    let report = runtime
        .tick(
            &mut log_service,
            &mut fs,
            &mut fs_state,
            &mut memcard,
            &mut open_files,
            &mut next_handle,
            &mut vm,
            &signals,
            &mut platform,
        )
        .expect("type mismatch must surface as trap");
    match report {
        CrashReport::VmTrap { trap } => {
            assert_eq!(trap.code, TRAP_TYPE);
            assert!(trap.message.contains("Expected integer at index 0"));
        }
        other => panic!("expected VmTrap crash report, got {:?}", other),
    }
    assert!(matches!(runtime.last_crash_report, Some(CrashReport::VmTrap { .. })));
}

#[path = "tests_audio.rs"]
mod audio_controls;

#[test]
fn registered_play_runs_cleanup_while_paused_and_only_completes_at_frame_end() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut logs = LogService::new(4096);
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files = HashMap::new();
    let mut next_handle = 1;
    let mut vm = VirtualMachine::default();
    let mut platform = TestPlatform::new();
    let declarations = [("play_register", 0), ("play_stop_requested", 0), ("play_report_stop", 1)]
        .map(|(name, arg_slots)| SyscallDecl {
            module: "system".into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots: 1,
        })
        .to_vec();
    // The first execution registers and attempts an out-of-order report. The
    // requested cleanup frame re-enters the function with the same syscalls.
    let code = assemble("HOSTCALL 0\nPOP\nHOSTCALL 1\nPOP\nPUSH_I32 1\nHOSTCALL 2\nPOP\nRET 0")
        .expect("assemble");
    let program = serialized_single_function_module(code, declarations);
    let cartridge = cartridge_with_program(program, caps::SYSTEM);
    runtime.initialize_vm(&mut logs, &mut vm, &cartridge).unwrap();

    let mut tick = |runtime: &mut VirtualMachineRuntime, vm: &mut VirtualMachine| {
        assert!(
            runtime
                .tick(
                    &mut logs,
                    &mut fs,
                    &mut fs_state,
                    &mut memcard,
                    &mut open_files,
                    &mut next_handle,
                    vm,
                    &InputSignals::default(),
                    &mut platform,
                )
                .is_none()
        );
    };
    assert_eq!(runtime.request_play_stop(), PlayStopState::Unregistered);
    tick(&mut runtime, &mut vm);
    assert_eq!(runtime.play_stop_state(), PlayStopState::Registered);
    runtime.paused = true;
    tick(&mut runtime, &mut vm);
    assert_eq!(runtime.logical_frame_index, 1);
    assert_eq!(runtime.request_play_stop(), PlayStopState::Requested);
    tick(&mut runtime, &mut vm);
    assert_eq!(runtime.play_stop_state(), PlayStopState::Completed);
    assert_eq!(runtime.logical_frame_index, 2);
    tick(&mut runtime, &mut vm);
    assert_eq!(runtime.logical_frame_index, 2);
    runtime.reset(&mut vm);
    assert_eq!(runtime.play_stop_state(), PlayStopState::Unregistered);
}
