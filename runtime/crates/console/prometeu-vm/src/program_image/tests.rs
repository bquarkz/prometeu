use super::*;
use crate::{HostContext, HostReturn, NativeInterface, VirtualMachine};
use prometeu_bytecode::load_limits::LoadLimits;
use prometeu_bytecode::registry::{
    BuiltinId, FunctionDecl, RegistryDeclarations, TypeDecl, TypeKind,
};
use prometeu_bytecode::registry_codec::PbxModule;
use prometeu_bytecode::{SourceSpan, SyscallDecl};
use prometeu_hal::syscalls::{Syscall, caps, meta_for};

struct Native;
impl NativeInterface for Native {
    fn syscall(
        &mut self,
        _id: u32,
        _args: &[Value],
        _ret: &mut HostReturn,
        _ctx: &mut HostContext,
    ) -> Result<(), prometeu_hal::vm_fault::VmFault> {
        Ok(())
    }
}

fn budget() -> LoadBudget {
    LoadBudget::new(LoadLimits::default())
}

fn fixture(
    code: &[u8],
    max: u32,
    constants: &[K],
    debug: Option<&DebugInfo>,
    syscalls: &[SyscallDecl],
) -> Vec<u8> {
    let registry = Registry::resolve(
        RegistryDeclarations {
            types: vec![TypeDecl {
                name: Some("boolean".into()),
                kind: TypeKind::Builtin(BuiltinId::BOOL),
            }],
            functions: vec![FunctionDecl {
                lifecycle_role: Default::default(),
                name: Some("boot".into()),
                code_len: code.len() as u32,
                max_stack_slots: max,
                ..Default::default()
            }],
            ..Default::default()
        },
        code.len(),
        &mut budget(),
    )
    .unwrap();
    PbxModule { registry: &registry, code, constants, debug, exports: &[], syscalls }
        .serialize(&mut budget())
        .unwrap()
}

fn play_register() -> SyscallDecl {
    let m = meta_for(Syscall::SystemPlayRegister);
    SyscallDecl {
        module: m.module.into(),
        name: m.name.into(),
        version: m.version,
        arg_slots: m.arg_slots as u16,
        ret_slots: m.ret_slots,
    }
}

fn hostcall_code() -> Vec<u8> {
    let mut code = (Op::Hostcall as u16).to_le_bytes().to_vec();
    code.extend_from_slice(&0u32.to_le_bytes());
    code.extend_from_slice(&(Op::Pop as u16).to_le_bytes());
    code.extend_from_slice(&(Op::Halt as u16).to_le_bytes());
    code
}

#[test]
fn publication_shares_owners_and_preserves_payload_bits_and_names() {
    let debug = DebugInfo {
        pc_to_span: vec![(0, SourceSpan { file_id: 7, start: 2, end: 3 })],
        function_names: vec![(0, "debug boot".into())],
    };
    let constants = [
        K::Null,
        K::String("é猫".into()),
        K::String(String::new()),
        K::Float64(f64::from_bits(0x0008000000000042)),
        K::Float64(-0.0),
    ];
    let bytes = fixture(&[1, 0], 0, &constants, Some(&debug), &[]);
    let mut b = budget();
    b.charge(Q::TemporaryBytes, 7).unwrap();
    let image = ValidatedProgramImage::load(&bytes, &mut b, caps::NONE).unwrap();
    assert_eq!(b.used(Q::TemporaryBytes), 7);
    assert!(image.payload_bytes() > 0 && image.registry_bytes() > 0);
    assert_eq!(image.registry().declarations().functions[0].name.as_deref(), Some("boot"));
    assert_eq!(image.execution.functions[0].max_stack_slots, 0);
    assert_eq!(image.constant_content(), (5, 2));
    assert!(image.lease_constant(0).is_none());
    let Value::Float(nan) = image.constants()[3] else { panic!() };
    let Value::Float(zero) = image.constants()[4] else { panic!() };
    assert_eq!(nan.to_bits(), 0x0008000000000042);
    assert_eq!(zero.to_bits(), (-0.0f64).to_bits());
    let projection = image.execution.clone();
    assert!(Arc::ptr_eq(&projection.rom, &image.execution.rom));
    assert!(Arc::ptr_eq(&projection.constant_pool, &image.execution.constant_pool));
    assert!(Arc::ptr_eq(
        projection.debug_info.as_ref().unwrap(),
        image.execution.debug_info.as_ref().unwrap()
    ));
    assert_eq!(image.debug().unwrap().function_names[0].1, "debug boot");
    let lease = image.lease_constant(1).unwrap();
    let Value::String(text) = &image.constants()[1] else { panic!() };
    assert!(Arc::ptr_eq(text, lease.content()));
    drop(bytes);
    drop(projection);
    drop(image);
    assert_eq!(lease.content().as_ref(), "é猫");
    assert_eq!(lease.retained_content(), (5, 1));
}

#[test]
fn binding_precedes_publication_and_does_not_mutate_input() {
    let code = hostcall_code();
    let bytes = fixture(&code, 1, &[], None, &[play_register()]);
    let original = bytes.clone();
    let image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::SYSTEM).unwrap();
    assert_eq!(bytes, original);
    assert_eq!(&image.code()[..2], &(Op::Syscall as u16).to_le_bytes());
    assert_eq!(&image.code()[2..6], &(Syscall::SystemPlayRegister as u32).to_le_bytes());
    assert_eq!(image.capabilities(), caps::SYSTEM);
}

#[test]
fn native_binding_errors_keep_identity_and_roll_back_image_ownership() {
    let code = hostcall_code();
    assert!(Syscall::from_u32(0x0001).is_none());
    assert!(
        !prometeu_hal::syscalls::catalogue()
            .any(|entry| entry.meta.module == "system" && entry.meta.name == "has_cart")
    );
    let mut unknown = play_register();
    unknown.name = "has_cart".into();
    let mut abi = play_register();
    abi.ret_slots = 2;
    for (decl, caps, expected) in
        [(unknown, caps::SYSTEM, 0), (play_register(), caps::NONE, 1), (abi, caps::SYSTEM, 2)]
    {
        let bytes = fixture(&code, 1, &[], None, &[decl]);
        let mut b = budget();
        b.charge(Q::TemporaryBytes, 7).unwrap();
        b.charge(Q::RegistryBytes, 3).unwrap();
        let error = ValidatedProgramImage::load(&bytes, &mut b, caps).unwrap_err();
        let VmInitError::LoaderPatchFailed(LoaderPatchError::ResolveFailed(error)) = error else {
            panic!("{error:?}")
        };
        assert!(matches!(
            (expected, error),
            (0, DeclaredLoadError::UnknownSyscall { .. })
                | (1, DeclaredLoadError::MissingCapability { .. })
                | (2, DeclaredLoadError::AbiMismatch { .. })
        ));
        assert_eq!(b.used(Q::TemporaryBytes), 7);
        assert_eq!(b.used(Q::RegistryBytes), 3);
        assert_eq!(b.used(Q::Functions), 0);
        assert_eq!(b.used(Q::ConstantEntries), 0);
        assert!(b.used(Q::Work) > 0);
    }
}

#[test]
fn raw_or_unbound_calls_cannot_reach_an_image() {
    let mut raw = hostcall_code();
    raw[..2].copy_from_slice(&(Op::Syscall as u16).to_le_bytes());
    let mut out_of_bounds = hostcall_code();
    out_of_bounds[2..6].copy_from_slice(&1u32.to_le_bytes());
    for (code, decls, kind) in [
        (&raw[..], vec![], 0),
        (&out_of_bounds[..], vec![play_register()], 1),
        (&[1, 0][..], vec![play_register()], 2),
    ] {
        let bytes = fixture(code, 1, &[], None, &decls);
        let error = ValidatedProgramImage::load(&bytes, &mut budget(), caps::SYSTEM).unwrap_err();
        let repeated =
            ValidatedProgramImage::load(&bytes, &mut budget(), caps::SYSTEM).unwrap_err();
        assert_eq!(format!("{error:?}"), format!("{repeated:?}"));
        assert!(matches!(
            (kind, error),
            (
                0,
                VmInitError::LoaderPatchFailed(
                    LoaderPatchError::RawSyscallInPreloadArtifact { .. }
                )
            ) | (
                1,
                VmInitError::LoaderPatchFailed(LoaderPatchError::HostcallIndexOutOfBounds { .. })
            ) | (2, VmInitError::LoaderPatchFailed(LoaderPatchError::UnusedSyscallDecl { .. }))
        ));
    }
}

#[test]
fn verification_rejects_unreachable_bad_instructions_and_underflow() {
    let pop = (Op::Pop as u16).to_le_bytes();
    for code in [&pop[..], &[1, 0, 0xff, 0xff][..]] {
        let bytes = fixture(code, 0, &[], None, &[]);
        let mut b = budget();
        let VmInitError::RegistryLoadFailed(error) =
            ValidatedProgramImage::load(&bytes, &mut b, caps::NONE).unwrap_err()
        else {
            panic!()
        };
        assert_eq!(error.function, Some(0));
        assert_eq!(b.used(Q::RegistryBytes), 0);
        assert_eq!(b.used(Q::TemporaryBytes), 0);
    }
}

#[test]
fn late_work_refusal_releases_all_new_owners() {
    let bytes = fixture(&[1, 0], 0, &[K::String("abc".into())], None, &[]);
    let mut full = budget();
    ValidatedProgramImage::load(&bytes, &mut full, caps::NONE).unwrap();
    let mut b = LoadBudget::new(LoadLimits { work: full.used(Q::Work) - 1, ..Default::default() });
    b.charge(Q::TemporaryBytes, 7).unwrap();
    b.charge(Q::RegistryBytes, 3).unwrap();
    let VmInitError::RegistryLoadFailed(error) =
        ValidatedProgramImage::load(&bytes, &mut b, caps::NONE).unwrap_err()
    else {
        panic!()
    };
    assert_eq!(error.resource, Some(Q::Work));
    assert_eq!(b.used(Q::TemporaryBytes), 7);
    assert_eq!(b.used(Q::RegistryBytes), 3);
    assert_eq!(b.used(Q::ConstantStringBytes), 0);
    assert_eq!(b.used(Q::PbxBytes), 0);
}

#[test]
fn constant_strings_share_image_domain_across_sessions_and_native_snapshots() {
    use crate::resource_budget::{RuntimeLimits, RuntimeResource};
    let mut code = (Op::PushConst as u16).to_le_bytes().to_vec();
    code.extend_from_slice(&0u32.to_le_bytes());
    code.extend_from_slice(&(Op::Halt as u16).to_le_bytes());
    let bytes = fixture(&code, 1, &[K::String("shared".into())], None, &[]);
    let image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    let lease = image.lease_constant(0).unwrap();
    let limits = RuntimeLimits::default().lowered(RuntimeResource::StringBytes, 0).unwrap();
    let mut first = VirtualMachine::from_image(image.clone(), limits.clone());
    let mut second = VirtualMachine::from_image(image.clone(), limits);
    first.prepare_boot_call().unwrap();
    second.prepare_boot_call().unwrap();
    for vm in [&mut first, &mut second] {
        vm.step(&mut Native, &mut HostContext::new(None)).unwrap();
    }
    let snapshot = first.operand_stack_top(1);
    let other = second.operand_stack_top(1);
    let (Value::String(left), Value::String(right)) = (&snapshot[0], &other[0]) else { panic!() };
    assert!(Arc::ptr_eq(left, right));
    assert_eq!(snapshot.retained_domains(), 1);
    drop(image);
    drop(first);
    drop(second);
    drop(other);
    assert_eq!(lease.retained_content(), (6, 1));
    drop(lease);
    let Value::String(text) = &snapshot[0] else { panic!() };
    assert_eq!(text.as_ref(), "shared");
}

#[test]
fn final_session_and_snapshot_drop_release_image_and_constant_domain() {
    let bytes = fixture(&[1, 0], 0, &[K::String("shared".into())], None, &[]);
    let image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    let image_weak = Arc::downgrade(&image);
    let registry_weak = Arc::downgrade(&image.registry);
    let strings_weak = Arc::downgrade(&image.strings);
    let lease = image.lease_constant(0).unwrap();
    let first = crate::VirtualMachine::from_image(image.clone(), Default::default());
    let second = crate::VirtualMachine::from_image(image.clone(), Default::default());
    drop(image);
    drop(first);
    assert!(image_weak.upgrade().is_some());
    drop(second);
    assert!(image_weak.upgrade().is_none());
    assert!(registry_weak.upgrade().is_none());
    assert_eq!(lease.retained_content(), (6, 1));
    assert!(strings_weak.upgrade().is_some());
    drop(lease);
    assert!(strings_weak.upgrade().is_none());
}

#[test]
#[ignore = "explicit release measurement; not a timing assertion"]
fn sealed_image_load_probe() {
    use std::time::Instant;
    let constants: Vec<_> =
        (0..512).map(|index| K::String(format!("{index:04}:{}", "x".repeat(59)))).collect();
    let bytes = fixture(&[1, 0], 0, &constants, None, &[]);
    let mut budget = budget();
    let start = Instant::now();
    let image = ValidatedProgramImage::load(&bytes, &mut budget, caps::NONE).unwrap();
    let elapsed = start.elapsed().as_nanos();
    assert_eq!(image.constant_content(), (32768, 512));
    assert_eq!(budget.used(Q::TemporaryBytes), 0);
    println!(
        "image arch={} pbx={} registry={} payload={} work={} peak_scratch={} retained_scratch={} strings={} allocations={} load_ns={}",
        std::env::consts::ARCH,
        bytes.len(),
        image.registry_bytes(),
        image.payload_bytes(),
        budget.used(Q::Work),
        budget.peak_usage(Q::TemporaryBytes),
        budget.used(Q::TemporaryBytes),
        image.constant_content().0,
        image.constant_content().1,
        elapsed
    );
}

#[test]
fn string_identity_binary_search_preserves_constant_order_and_lease_indices() {
    let constants = (0..1024).map(|i| K::String(format!("owner-{i}"))).collect::<Vec<_>>();
    let bytes = fixture(&[1, 0], 0, &constants, None, &[]);
    let image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    for (i, value) in image.constants().iter().enumerate() {
        let Value::String(text) = value else { panic!() };
        assert_eq!(&**text, format!("owner-{i}"));
        let (found, work) = image.lookup_work(text);
        assert!(found && work <= 11, "binary work={work}");
        assert!(Arc::ptr_eq(text, image.lease_constant(i).unwrap().content()));
        assert!(!image.lookup_work(&Arc::from(text.as_ref())).0);
    }
    let lease = image.lease_constant(1023).unwrap();
    drop(image);
    assert_eq!(lease.retained_content(), (10, 1));
    let domain = lease.domain.lock().unwrap();
    assert_eq!(record_identity(&domain.records[0]), Identity::of(lease.content()));
}

#[test]
fn string_heap_sort_precharges_each_comparison_and_swap_without_scratch() {
    let owners = (0..16).map(|_| Arc::<str>::from("same")).collect::<Vec<_>>();
    let source = owners.iter().rev().map(|v| (Arc::downgrade(v), v.len())).collect::<Vec<_>>();
    let mut full = budget();
    let mut records = source.clone();
    sort_string_records(&mut records, &mut full).unwrap();
    assert!(records.windows(2).all(|v| record_identity(&v[0]) < record_identity(&v[1])));
    assert_eq!(full.used(Q::TemporaryBytes), 0);
    for limit in 0..full.used(Q::Work) {
        let mut b = LoadBudget::new(LoadLimits { work: limit, ..Default::default() });
        let mut records = source.clone();
        let error = sort_string_records(&mut records, &mut b).unwrap_err();
        assert_eq!(error.resource, Some(Q::Work));
        assert!(b.used(Q::Work) <= limit);
        assert_eq!(b.used(Q::TemporaryBytes), 0);
        // Failed sort still owns exactly the original Weak identities.
        records.sort_unstable_by_key(record_identity);
        let mut expected = source.clone();
        expected.sort_unstable_by_key(record_identity);
        assert!(records.iter().zip(&expected).all(|(a, b)| Weak::ptr_eq(&a.0, &b.0)));
    }
}

#[test]
fn string_sort_exhaustion_rolls_back_sealed_load_domains() {
    let constants = vec![K::String("same".into()); 2];
    let bytes = fixture(&[1, 0], 0, &constants, None, &[]);
    let mut full = budget();
    ValidatedProgramImage::load(&bytes, &mut full, caps::NONE).unwrap();
    // Post-sort sharing costs 2 + 2 + 1 work units. Sorting two records
    // costs 9 or 13 units, depending on their addresses. Removing another
    // five leaves at most eight: failure is inside sorting for either order.
    let mut b =
        LoadBudget::new(LoadLimits { work: full.used(Q::Work) - 5 - 5, ..Default::default() });
    let error = ValidatedProgramImage::load(&bytes, &mut b, caps::NONE).unwrap_err();
    assert!(matches!(error,VmInitError::RegistryLoadFailed(e) if e.resource==Some(Q::Work)));
    for resource in DOMAINS {
        assert_eq!(b.used(resource), 0, "{resource:?}");
    }
}

#[test]
fn rom_string_fields_require_image_bounds_and_a_text_constant() {
    let bytes = fixture(&[1, 0], 0, &[K::String("Lobo".into()), K::Int32(12)], None, &[]);
    let mut image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    // One 12-byte asset with a valid index, a non-string index and an invalid index.
    Arc::get_mut(&mut image).unwrap().data_rom =
        [1u32, 1, 0, 12, 0, 1, u32::MAX].into_iter().flat_map(u32::to_le_bytes).collect();
    let handle = image.rom_asset(1).unwrap();
    let lease = image.lease_constant(0).unwrap();
    assert!(Arc::ptr_eq(&image.read_rom_str(handle, 0).unwrap(), lease.content()));
    assert_eq!(image.read_rom_str(handle, 4), Err(RomReadError::WrongConstantType));
    for offset in [8, 9, u32::MAX] {
        assert_eq!(image.read_rom_str(handle, offset), Err(RomReadError::OutOfBounds));
    }
    let foreign = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    assert_eq!(foreign.read_rom_str(handle, 0), Err(RomReadError::OutOfBounds));
}

#[test]
fn rom_array_views_are_bounded_to_their_record_and_image() {
    let bytes = fixture(&[1, 0], 0, &[], None, &[]);
    let mut image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    // Four records: valid, crossing into the next record, oversized count and empty at end.
    Arc::get_mut(&mut image).unwrap().data_rom =
        [4u32, 1, 0, 12, 2, 12, 8, 3, 20, 8, 4, 28, 8, 8, 1, 42, 8, 1, 8, u32::MAX, 8, 0]
            .into_iter()
            .flat_map(u32::to_le_bytes)
            .collect();
    let record = image.rom_asset(1).unwrap();
    let valid = image.rom_array_view(record, 0).unwrap();
    assert_eq!(image.rom_array_elements(valid).unwrap(), &[42i32.to_le_bytes()]);
    for id in [2, 3] {
        assert!(image.rom_array_view(image.rom_asset(id).unwrap(), 0).is_none());
    }
    let empty = image.rom_array_view(image.rom_asset(4).unwrap(), 0).unwrap();
    assert!(image.rom_array_elements(empty).unwrap().is_empty());
    for offset in [5, u32::MAX] {
        assert!(image.rom_array_view(record, offset).is_none());
    }
    let other = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    assert!(other.rom_array_elements(valid).is_none());
}

#[test]
fn rom_map_checks_record_and_constant_provenance() {
    let bytes = fixture(&[1, 0], 0, &[K::String("fire".into()), K::Int32(3)], None, &[]);
    let mut image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    let other = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    for (index, expected) in [
        (0, Ok(Some(0))),
        (1, Err(RomReadError::WrongConstantType)),
        (2, Err(RomReadError::OutOfBounds)),
    ] {
        Arc::get_mut(&mut image).unwrap().data_rom =
            [1u32, 1, 0, 16, 8, 1, index, 0].into_iter().flat_map(u32::to_le_bytes).collect();
        let record = image.rom_asset(1).unwrap();
        let view = image.rom_map_view(record, 0).unwrap();
        let mut cycles = 0;
        assert_eq!(image.rom_map_find_word(view, "fire", &mut cycles), expected);
        if index == 0 {
            assert_eq!(image.rom_map_find_word(view, "", &mut cycles), Ok(None));
            assert!(cycles > 0);
        }
        assert_eq!(
            other.rom_map_find_word(view, "fire", &mut cycles),
            Err(RomReadError::OutOfBounds)
        );
        assert!(image.rom_map_view(record, 12).is_none());
    }
    Arc::get_mut(&mut image).unwrap().data_rom =
        [1u32, 1, 0, 8, 8, u32::MAX].into_iter().flat_map(u32::to_le_bytes).collect();
    assert!(image.rom_map_view(image.rom_asset(1).unwrap(), 0).is_none());
}

#[test]
fn rom_reference_reads_check_source_field_and_resolve_in_the_same_image() {
    let bytes = fixture(&[1, 0], 0, &[], None, &[]);
    let mut image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    let other = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
    Arc::get_mut(&mut image).unwrap().data_rom =
        [2u32, 1, 0, 8, 2, 8, 4, 2, 99, 17].into_iter().flat_map(u32::to_le_bytes).collect();
    let source = image.rom_asset(1).unwrap();
    let target = image.rom_asset(2).unwrap();
    assert_eq!(image.read_rom_ref(source, 0), Some(target));
    assert_eq!(image.read_rom_i32(target, 0), Some(17));
    assert_eq!(image.read_rom_ref(source, 4), None);
    assert_eq!(image.read_rom_ref(source, 6), None);
    assert_eq!(image.read_rom_ref(source, u32::MAX), None);
    assert_eq!(other.read_rom_ref(source, 0), None);
}

#[test]
fn admission_rejects_wrong_operand_and_truncated_rom_reference_read() {
    use prometeu_bytecode::isa::core::CoreOpCode as OpCode;
    let mut code = Vec::new();
    code.extend_from_slice(&(OpCode::PushI32 as u16).to_le_bytes());
    code.extend_from_slice(&1i32.to_le_bytes());
    code.extend_from_slice(&(OpCode::RomReadRef as u16).to_le_bytes());
    let truncated = fixture(&code, 1, &[], None, &[]);
    assert!(ValidatedProgramImage::load(&truncated, &mut budget(), caps::NONE).is_err());
    code.extend_from_slice(&0u32.to_le_bytes());
    code.extend_from_slice(&(OpCode::Pop as u16).to_le_bytes());
    code.extend_from_slice(&(OpCode::Halt as u16).to_le_bytes());
    let wrong_type = fixture(&code, 1, &[], None, &[]);
    assert!(ValidatedProgramImage::load(&wrong_type, &mut budget(), caps::NONE).is_err());
}

#[test]
fn admission_distinguishes_rom_array_element_carriers() {
    use prometeu_bytecode::isa::core::CoreOpCode as Op;
    for (view, get, valid) in [
        (Op::RomArrayRef, Op::RomArrayGetRef, true),
        (Op::RomArrayI32, Op::RomArrayGetI32, true),
        (Op::RomArrayRef, Op::RomArrayGetI32, false),
        (Op::RomArrayI32, Op::RomArrayGetRef, false),
    ] {
        let mut code = Vec::new();
        for (op, imm) in [(Op::RomAsset, 1u32), (view, 0)] {
            code.extend_from_slice(&(op as u16).to_le_bytes());
            code.extend_from_slice(&imm.to_le_bytes());
        }
        code.extend_from_slice(&(Op::PushI64 as u16).to_le_bytes());
        code.extend_from_slice(&0i64.to_le_bytes());
        for op in [get, Op::Pop, Op::Halt] {
            code.extend_from_slice(&(op as u16).to_le_bytes());
        }
        let bytes = fixture(&code, 2, &[], None, &[]);
        assert_eq!(
            ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).is_ok(),
            valid,
            "{view:?} with {get:?}"
        );
    }
}

#[test]
fn admission_distinguishes_rom_map_values_and_lookup_results() {
    use prometeu_bytecode::isa::core::CoreOpCode as Op;
    for (view, lookup, read_hp, valid) in [
        (Op::RomMapStrRef, Op::RomMapFindRef, true, true),
        (Op::RomMapStrI32, Op::RomMapFindI32, false, true),
        (Op::RomMapStrRef, Op::RomMapFindI32, false, false),
        (Op::RomMapStrI32, Op::RomMapFindRef, true, false),
        (Op::RomMapStrI32, Op::RomMapFindI32, true, false),
    ] {
        let mut code = Vec::new();
        for (op, imm) in [(Op::RomAsset, 1u32), (view, 0), (Op::PushConst, 0)] {
            code.extend_from_slice(&(op as u16).to_le_bytes());
            code.extend_from_slice(&imm.to_le_bytes());
        }
        for op in [lookup, Op::Pop] {
            code.extend_from_slice(&(op as u16).to_le_bytes());
        }
        if read_hp {
            code.extend_from_slice(&(Op::RomReadI32 as u16).to_le_bytes());
            code.extend_from_slice(&0u32.to_le_bytes());
        }
        for op in [Op::Pop, Op::Halt] {
            code.extend_from_slice(&(op as u16).to_le_bytes());
        }
        let bytes = fixture(&code, 2, &[K::String("backup".into())], None, &[]);
        assert_eq!(
            ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).is_ok(),
            valid,
            "{view:?}, {lookup:?}, read_hp={read_hp}"
        );
    }
}

#[test]
fn rom_map_lookup_executes_with_distinct_hit_miss_and_invalid_target_results() {
    use crate::LogicalFrameEndingReason;
    use prometeu_bytecode::{TRAP_OOB, TRAP_TYPE, assemble};

    let code =
        assemble("ROM_ASSET 1\nROM_MAP_STR_REF 0\nPUSH_CONST 1\nROM_MAP_FIND_REF\nPOP\nPOP\nHALT")
            .unwrap();
    for (query, key_index, target_id, expected_trap) in [
        ("sentry", 0, 2, None),
        ("missing", 0, 2, None),
        ("sentry", 0, 99, Some(TRAP_OOB)),
        ("sentry", 2, 2, Some(TRAP_TYPE)),
        ("sentry", 3, 2, Some(TRAP_OOB)),
    ] {
        let constants = [K::String("sentry".into()), K::String(query.into()), K::Int32(0)];
        let bytes = fixture(&code, 2, &constants, None, &[]);
        let mut image = ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).unwrap();
        // Encounter 1 contains one key/target pair. Enemy 2 holds 17 HP.
        Arc::get_mut(&mut image).unwrap().data_rom =
            [2u32, 1, 0, 16, 2, 16, 4, 8, 1, key_index, target_id, 17]
                .into_iter()
                .flat_map(u32::to_le_bytes)
                .collect();
        let mut vm = VirtualMachine::from_image(image.clone(), Default::default());
        vm.prepare_boot_call().unwrap();
        let mut host = HostContext::new(None);
        for _ in 0..3 {
            vm.step(&mut Native, &mut host).unwrap();
        }
        let result = vm.step(&mut Native, &mut host);
        if let Some(code) = expected_trap {
            let LogicalFrameEndingReason::Trap(info) = result.unwrap_err() else { panic!() };
            assert_eq!((info.opcode, info.code), (Op::RomMapFindRef as u16, code));
        } else {
            result.unwrap();
            let present = query == "sentry";
            let target = if present { image.rom_asset(2).unwrap() } else { Default::default() };
            assert_eq!(
                vm.operand_stack_top(2),
                vec![Value::Boolean(present), Value::RomRef(target)]
            );
        }
    }
}

#[test]
fn renderer_emit_isolated_pbx_requires_both_capabilities() {
    let mut code = Vec::new();
    for _ in 0..6 {
        code.extend_from_slice(&(Op::PushI64 as u16).to_le_bytes());
        code.extend_from_slice(&0i64.to_le_bytes());
    }
    code.extend_from_slice(&(Op::Hostcall as u16).to_le_bytes());
    code.extend_from_slice(&0u32.to_le_bytes());
    for _ in 0..1 {
        code.extend_from_slice(&(Op::Pop as u16).to_le_bytes());
    }
    code.extend_from_slice(&(Op::Halt as u16).to_le_bytes());
    let m = meta_for(Syscall::SceneRendererEmit);
    let decl = SyscallDecl {
        module: m.module.into(),
        name: m.name.into(),
        version: m.version,
        arg_slots: m.arg_slots as u16,
        ret_slots: m.ret_slots,
    };
    let bytes = fixture(&code, 6, &[], None, &[decl]);
    for only in [caps::SCENE, caps::COMPOSER] {
        assert!(matches!(
            ValidatedProgramImage::load(&bytes, &mut budget(), only),
            Err(VmInitError::LoaderPatchFailed(LoaderPatchError::ResolveFailed(
                DeclaredLoadError::MissingCapability { .. }
            )))
        ));
    }
    assert!(
        ValidatedProgramImage::load(&bytes, &mut budget(), caps::SCENE | caps::COMPOSER).is_ok()
    );
}

#[test]
fn renderer_emit_isolated_pgc_enforces_manifest_capabilities() {
    let mut code = Vec::new();
    for _ in 0..6 {
        code.extend_from_slice(&(Op::PushI64 as u16).to_le_bytes());
        code.extend_from_slice(&0i64.to_le_bytes());
    }
    code.extend_from_slice(&(Op::Hostcall as u16).to_le_bytes());
    code.extend_from_slice(&0u32.to_le_bytes());
    for _ in 0..1 {
        code.extend_from_slice(&(Op::Pop as u16).to_le_bytes());
    }
    code.extend_from_slice(&(Op::Halt as u16).to_le_bytes());
    let m = meta_for(Syscall::SceneRendererEmit);
    let decl = SyscallDecl {
        module: m.module.into(),
        name: m.name.into(),
        version: m.version,
        arg_slots: m.arg_slots as u16,
        ret_slots: m.ret_slots,
    };
    let pbx = fixture(&code, 6, &[], None, &[decl]);
    let root = std::env::temp_dir().join(format!("prometeu-render-cap-{}", std::process::id()));
    std::fs::create_dir(&root).unwrap();
    for (name, caps_json, expected, success) in [
        ("scene", "\"scene\"", caps::SCENE, false),
        ("composer", "\"composer\"", caps::COMPOSER, false),
        ("both", "\"scene\",\"composer\"", caps::SCENE | caps::COMPOSER, true),
    ] {
        let manifest = format!(
            "{{\"magic\":\"PMTU\",\"cartridge_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000000003e9\",\"identity_sha256\":\"{}\",\"title\":\"Block\",\"app_version\":\"1.0.0\",\"app_mode\":\"Game\",\"capabilities\":[{}]}}",
            "0".repeat(64),
            caps_json
        );
        std::fs::write(root.join("manifest.json"), manifest).unwrap();
        std::fs::write(root.join("program.pbx"), &pbx).unwrap();
        let pgc = root.join(format!("{name}.pgc"));
        prometeu_hal::pgc_writer::publish(&root, &pgc, 1, None).unwrap();
        let cart =
            prometeu_hal::cartridge_loader::PackedCartridgeLoader::load_pgc(&pgc, 1, true).unwrap();
        assert_eq!(cart.capabilities, expected);
        let result = ValidatedProgramImage::load(&cart.program, &mut budget(), cart.capabilities);
        if success {
            assert!(result.is_ok());
        } else {
            assert!(matches!(
                result,
                Err(VmInitError::LoaderPatchFailed(LoaderPatchError::ResolveFailed(
                    DeclaredLoadError::MissingCapability { .. }
                )))
            ))
        }
    }
    std::fs::remove_dir_all(root).unwrap();
}

#[test]
fn trap_cause_preload_checks_complete_nonzero_immediate() {
    for code in [&[6, 0, 1, 0][..], &[6, 0, 255, 255][..]] {
        let bytes = fixture(code, 0, &[], None, &[]);
        assert!(ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).is_ok());
    }
    for code in [&[6, 0, 0, 0][..], &[6, 0, 1][..]] {
        let bytes = fixture(code, 0, &[], None, &[]);
        assert!(ValidatedProgramImage::load(&bytes, &mut budget(), caps::NONE).is_err());
    }
}
