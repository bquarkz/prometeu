use super::*;
use prometeu_bytecode::load_limits::LoadLimits;
use prometeu_bytecode::registry::{
    FunctionDecl, NamedType, RegistryDeclarations, Signature, TypeDecl,
};

fn op(code: &mut Vec<u8>, opcode: Op) {
    code.extend_from_slice(&(opcode as u16).to_le_bytes());
}
fn arg(code: &mut Vec<u8>, opcode: Op, value: u32) {
    op(code, opcode);
    code.extend_from_slice(&value.to_le_bytes());
}
fn boolean(code: &mut Vec<u8>, value: bool) {
    op(code, Op::PushBool);
    code.push(u8::from(value));
}
fn int64(code: &mut Vec<u8>, value: i64) {
    op(code, Op::PushI64);
    code.extend_from_slice(&value.to_le_bytes());
}
fn float(code: &mut Vec<u8>, value: f64) {
    op(code, Op::PushF64);
    code.extend_from_slice(&value.to_le_bytes());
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
        code_offset: offset as u32,
        code_len: len as u32,
        local_slots: locals,
        max_stack_slots: max,
        signature: Signature {
            parameters: parameters
                .iter()
                .map(|&id| NamedType { name: None, type_id: TypeId(id) })
                .collect(),
            results: results.iter().copied().map(TypeId).collect(),
        },
        name: None,
    }
}
fn registry(code: &[u8], functions: Vec<FunctionDecl>) -> Registry {
    let kind = |kind| TypeDecl { name: None, kind };
    Registry::resolve(
        RegistryDeclarations {
            types: vec![
                kind(TypeKind::Builtin(B::INT32)),
                kind(TypeKind::Builtin(B::INT64)),
                kind(TypeKind::Builtin(B::FLOAT)),
                kind(TypeKind::Builtin(B::BOOL)),
                kind(TypeKind::Builtin(B::STRING)),
                kind(TypeKind::Builtin(B::VEC2)),
                kind(TypeKind::Builtin(B::COLOR)),
                kind(TypeKind::Builtin(B::PIXEL)),
                kind(TypeKind::Builtin(B::DYNAMIC)),
                kind(TypeKind::Struct(vec![])),
                kind(TypeKind::Struct(vec![])),
                kind(TypeKind::Trait(vec![])),
            ],
            functions,
            implementations: vec![],
        },
        code.len(),
        &mut LoadBudget::new(Default::default()),
    )
    .unwrap()
}
fn check(code: &[u8], r: &Registry, constants: &[Constant]) -> Result<(), E> {
    validate_registry_types(code, r, constants, &mut LoadBudget::new(Default::default()))
}

#[test]
fn equal_height_mixed_type_joins_are_order_independent_and_require_runtime_checks() {
    for reverse in [false, true] {
        let mut code = vec![];
        arg(&mut code, Op::GetLocal, 0);
        let branch = code.len();
        arg(&mut code, Op::JmpIfTrue, 0);
        if reverse {
            boolean(&mut code, true);
        } else {
            arg(&mut code, Op::PushI32, 1);
        }
        let jump = code.len();
        arg(&mut code, Op::Jmp, 0);
        let right = code.len();
        if reverse {
            arg(&mut code, Op::PushI32, 1);
        } else {
            boolean(&mut code, true);
        }
        let join = code.len();
        arg(&mut code, Op::Call, 1);
        op(&mut code, Op::Halt);
        let main_end = code.len();
        op(&mut code, Op::Ret);
        code[branch + 2..branch + 6].copy_from_slice(&(right as u32).to_le_bytes());
        code[jump + 2..jump + 6].copy_from_slice(&(join as u32).to_le_bytes());
        let r = registry(
            &code,
            vec![function(0, main_end, &[3], &[], 0, 1), function(main_end, 2, &[0], &[], 0, 0)],
        );
        assert!(check(&code, &r, &[]).is_ok());
    }
}

#[test]
fn loop_widening_happens_before_type_error_decisions() {
    let mut code = vec![];
    boolean(&mut code, false);
    arg(&mut code, Op::SetLocal, 0);
    let jump = code.len();
    arg(&mut code, Op::Jmp, 0);
    let header = code.len();
    arg(&mut code, Op::GetLocal, 0);
    arg(&mut code, Op::Call, 1);
    arg(&mut code, Op::PushI32, 1);
    arg(&mut code, Op::SetLocal, 0);
    boolean(&mut code, true);
    arg(&mut code, Op::JmpIfTrue, header as u32);
    op(&mut code, Op::Halt);
    let end = code.len();
    op(&mut code, Op::Ret);
    code[jump + 2..jump + 6].copy_from_slice(&(header as u32).to_le_bytes());
    let r =
        registry(&code, vec![function(0, end, &[], &[], 1, 1), function(end, 2, &[0], &[], 0, 0)]);
    // No branch-condition inference: the stabilized call input is Unknown,
    // so the runtime still discriminates the actual argument at consumption.
    assert!(check(&code, &r, &[]).is_ok());
}

#[test]
fn proved_call_and_return_mismatches_preserve_exact_type_and_pc() {
    let mut code = vec![];
    boolean(&mut code, true);
    let pc = code.len();
    arg(&mut code, Op::Call, 1);
    op(&mut code, Op::Halt);
    let end = code.len();
    op(&mut code, Op::Ret);
    let r =
        registry(&code, vec![function(0, end, &[], &[], 0, 1), function(end, 2, &[0], &[], 0, 0)]);
    let e = check(&code, &r, &[]).unwrap_err();
    assert_eq!(
        (e.code, e.reason, e.function, e.pc, e.referenced_id),
        (C::InvalidCode, R::TypeMismatch, Some(0), Some(pc as u32), Some(0))
    );
    let mut code = vec![];
    boolean(&mut code, true);
    op(&mut code, Op::Ret);
    let r = registry(&code, vec![function(0, code.len(), &[], &[0], 0, 1)]);
    assert_eq!(check(&code, &r, &[]).unwrap_err().pc, Some(3));
}

#[test]
fn generic_null_locals_are_nullable_but_never_numeric_defaults() {
    for (result, accepted) in [(0, false), (4, true), (9, true)] {
        let mut code = vec![];
        arg(&mut code, Op::GetLocal, 0);
        op(&mut code, Op::Ret);
        let r = registry(&code, vec![function(0, code.len(), &[], &[result], 1, 1)]);
        assert_eq!(check(&code, &r, &[]).is_ok(), accepted);
    }
}

#[test]
fn exact_nominal_groups_need_an_explicit_reference_cast() {
    for explicit in [false, true] {
        let mut code = vec![];
        arg(&mut code, Op::GetLocal, 0);
        if explicit {
            arg(&mut code, Op::RefCast, 9);
            code.extend_from_slice(&10u32.to_le_bytes());
        }
        arg(&mut code, Op::Call, 1);
        op(&mut code, Op::Halt);
        let end = code.len();
        op(&mut code, Op::Ret);
        let r = registry(
            &code,
            vec![function(0, end, &[9], &[], 0, 1), function(end, 2, &[10], &[], 0, 0)],
        );
        assert_eq!(check(&code, &r, &[]).is_ok(), explicit);
    }
}

#[test]
fn partial_multislot_writes_keep_carriers_but_drop_the_relational_proof() {
    let mut code = vec![];
    float(&mut code, 3.0);
    arg(&mut code, Op::SetLocal, 1);
    arg(&mut code, Op::GetLocal, 0);
    arg(&mut code, Op::GetLocal, 1);
    arg(&mut code, Op::Call, 1);
    op(&mut code, Op::Halt);
    let end = code.len();
    op(&mut code, Op::Ret);
    let r =
        registry(&code, vec![function(0, end, &[5], &[], 0, 2), function(end, 2, &[5], &[], 0, 0)]);
    assert!(check(&code, &r, &[]).is_ok());
    // Reusing a scalar local does not impose its original parameter type.
    let mut code = vec![];
    boolean(&mut code, true);
    arg(&mut code, Op::SetLocal, 0);
    arg(&mut code, Op::GetLocal, 0);
    op(&mut code, Op::Ret);
    let r = registry(&code, vec![function(0, code.len(), &[0], &[3], 0, 1)]);
    assert!(check(&code, &r, &[]).is_ok());
}

#[test]
fn invalid_trait_dynamic_pairs_and_color_ranges_are_proved_mismatches() {
    for parameter in [8, 11] {
        let mut code = vec![];
        arg(&mut code, Op::PushConst, 0);
        int64(&mut code, 0);
        arg(&mut code, Op::Call, 1);
        op(&mut code, Op::Halt);
        let end = code.len();
        op(&mut code, Op::Ret);
        let r = registry(
            &code,
            vec![function(0, end, &[], &[], 0, 2), function(end, 2, &[parameter], &[], 0, 0)],
        );
        assert_eq!(check(&code, &r, &[Constant::Null]).unwrap_err().reason, R::TypeMismatch);
    }
    let mut code = vec![];
    int64(&mut code, i64::from(u32::MAX) + 1);
    arg(&mut code, Op::DynPack, 6);
    op(&mut code, Op::Halt);
    let r = registry(&code, vec![function(0, code.len(), &[], &[], 0, 2)]);
    assert_eq!(check(&code, &r, &[]).unwrap_err().referenced_id, Some(6));
}

#[test]
fn arithmetic_promotions_do_not_promote_typed_boundaries() {
    for (result, accepted) in [(0, false), (1, true)] {
        let mut code = vec![];
        arg(&mut code, Op::PushI32, 1);
        int64(&mut code, 2);
        op(&mut code, Op::Add);
        op(&mut code, Op::Ret);
        let r = registry(&code, vec![function(0, code.len(), &[], &[result], 0, 2)]);
        assert_eq!(check(&code, &r, &[]).is_ok(), accepted);
    }
}

#[test]
fn intrinsic_and_reference_operands_are_checked_after_convergence() {
    let mut code = vec![];
    for _ in 0..4 {
        boolean(&mut code, true);
    }
    arg(&mut code, Op::Intrinsic, 0x1000);
    op(&mut code, Op::Halt);
    let r = registry(&code, vec![function(0, code.len(), &[], &[], 0, 4)]);
    assert_eq!(check(&code, &r, &[]).unwrap_err().reason, R::TypeMismatch);
    let mut code = vec![];
    boolean(&mut code, true);
    arg(&mut code, Op::RefIsExact, 9);
    code.extend_from_slice(&9u32.to_le_bytes());
    op(&mut code, Op::Halt);
    let r = registry(&code, vec![function(0, code.len(), &[], &[], 0, 1)]);
    assert_eq!(check(&code, &r, &[]).unwrap_err().reason, R::TypeMismatch);
}

#[test]
fn known_closure_receivers_are_not_faked_as_user_struct_types() {
    let mut code = vec![];
    arg(&mut code, Op::MakeClosure, 1);
    code.extend_from_slice(&0u32.to_le_bytes());
    arg(&mut code, Op::CallClosure, 0);
    op(&mut code, Op::Halt);
    let end = code.len();
    op(&mut code, Op::Ret);
    let r =
        registry(&code, vec![function(0, end, &[], &[], 0, 1), function(end, 2, &[9], &[], 0, 0)]);
    // No provisional callable descriptor: a Closure is never a guest Struct.
    assert_eq!(check(&code, &r, &[]).unwrap_err().reason, R::Category);
}

#[test]
fn type_analysis_is_metered_and_releases_scratch_on_success_and_failure() {
    let mut code = vec![];
    arg(&mut code, Op::PushI32, 0);
    op(&mut code, Op::Ret);
    let r = registry(&code, vec![function(0, code.len(), &[], &[0], 0, 1)]);
    let mut full = LoadBudget::new(Default::default());
    validate_registry_types(&code, &r, &[], &mut full).unwrap();
    assert_eq!(full.used(Q::TemporaryBytes), 0);
    let limits = LoadLimits { work: full.used(Q::Work) - 1, ..Default::default() };
    let mut limited = LoadBudget::new(limits);
    limited.charge(Q::TemporaryBytes, 7).unwrap();
    let e = validate_registry_types(&code, &r, &[], &mut limited).unwrap_err();
    assert_eq!(
        (e.code, e.resource, e.function, e.pc),
        (C::ResourceLimit, Some(Q::Work), Some(0), Some(6))
    );
    assert_eq!(limited.used(Q::TemporaryBytes), 7);
    assert!(limited.used(Q::Work) <= limits.work);
}

#[test]
fn color_parameter_cannot_be_returned_as_integer_despite_equal_slot_width() {
    let mut code = vec![];
    arg(&mut code, Op::GetLocal, 0);
    op(&mut code, Op::Ret);
    let r = registry(&code, vec![function(0, code.len(), &[6], &[1], 0, 1)]);
    assert_eq!(check(&code, &r, &[]).unwrap_err().reason, R::TypeMismatch);
}
