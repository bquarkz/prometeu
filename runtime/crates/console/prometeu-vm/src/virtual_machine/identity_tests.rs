use super::*;
#[path = "../../tests/support/identity.rs"]
mod support;
use crate::{
    IntrinsicExecutionError, IntrinsicImplementation, IntrinsicMeta, IntrinsicResults,
    hash_intrinsics::HASH_INTRINSICS,
};
use prometeu_bytecode::{HeapRef, RuntimeResource as Q, registry::TypeId};
use std::sync::Arc;
use support::*;

fn empty() -> VirtualMachine {
    vm(&[("RET", sig(&[], &[]))], &[])
}
fn push(v: &mut VirtualMachine, values: &[Value]) {
    for value in values {
        v.operand_stack.push(value.clone()).unwrap();
    }
}
fn usage(v: &VirtualMachine) -> Vec<u64> {
    [
        Q::GuestBytes,
        Q::HandleSlots,
        Q::AuxiliaryBytes,
        Q::TemporaryBytes,
        Q::StringBytes,
        Q::StringAllocations,
    ]
    .map(|q| v.budget.used(q))
    .to_vec()
}
fn fault(result: Result<(), LogicalFrameEndingReason>, expected: u32) {
    assert!(
        matches!(result,Err(LogicalFrameEndingReason::Trap(ref t)) if t.code==expected),
        "{result:?}"
    );
}
fn hash(v: &mut VirtualMachine, ty: u32, values: &[Value]) -> i64 {
    push(v, values);
    v.execute_identity(OpCode::RefIdentityHash, ty, None, 0).unwrap();
    let Value::Int64(value) = v.operand_stack.pop().unwrap() else { panic!() };
    value
}

#[test]
fn identity_faults_preserve_complete_groups_and_charge_once_in_left_to_right_order() {
    let mut v = empty();
    let registry = v.validated_image.as_ref().unwrap().registry().clone();
    let live = v.heap.allocate_typed_struct(registry.clone(), TypeId(5)).unwrap();
    let wrong = v.heap.allocate_typed_struct(registry, TypeId(11)).unwrap();
    let stale = HeapRef { index: 999999, generation: 1 };
    for (left, right, values, code) in [
        (5, None, vec![Value::HeapRef(stale)], TRAP_INVALID_HANDLE),
        (5, None, vec![Value::HeapRef(wrong)], TRAP_TYPE),
        (5, None, vec![Value::HeapRef(HeapRef::NULL)], TRAP_TYPE),
        (6, None, vec![Value::HeapRef(live)], TRAP_TYPE),
        (9, None, vec![Value::HeapRef(HeapRef::NULL)], TRAP_TYPE),
        (10, None, vec![Value::HeapRef(HeapRef::NULL)], TRAP_INVALID_HANDLE),
        (7, None, vec![Value::Null, Value::Int64(0)], TRAP_TYPE),
        (7, None, vec![Value::HeapRef(live), Value::Null], TRAP_TYPE),
        (7, None, vec![Value::HeapRef(live), Value::Int64(1)], TRAP_TYPE),
        (7, None, vec![Value::HeapRef(live), Value::Int64(-1)], TRAP_TYPE),
        (7, None, vec![Value::HeapRef(live), Value::Int64(999)], TRAP_TYPE),
        (7, None, vec![Value::HeapRef(stale), Value::Int64(0)], TRAP_INVALID_HANDLE),
        // A null left side still validates the complete right group.
        (5, Some(7), vec![Value::Null, Value::HeapRef(live), Value::Int64(1)], TRAP_TYPE),
        (5, Some(11), vec![Value::Null, Value::HeapRef(stale)], TRAP_INVALID_HANDLE),
        // Both invalid: left TYPE takes precedence over right INVALID_HANDLE.
        (5, Some(5), vec![Value::HeapRef(wrong), Value::HeapRef(stale)], TRAP_TYPE),
    ] {
        v.operand_stack.truncate(8); // Entry's eight reserved local slots.
        push(&mut v, &values);
        let operands = v.operand_stack.as_slice().to_vec();
        let before = usage(&v);
        let cycles = v.cycles;
        let op = if right.is_some() { OpCode::RefIdentityEq } else { OpCode::RefIdentityHash };
        let width = if left == 7 { 2 } else { 1 } + right.map_or(0, |r| if r == 7 { 2 } else { 1 });
        fault(v.execute_identity(op, left, right, 0), code);
        assert_eq!(v.operand_stack.as_slice(), operands);
        assert_eq!(usage(&v), before);
        assert_eq!(v.cycles - cycles, op.cycles() + width);
    }
    v.operand_stack.truncate(8);
    let before = v.cycles;
    fault(v.execute_identity(OpCode::RefIdentityEq, 7, Some(7), 0), TRAP_STACK_UNDERFLOW);
    assert_eq!(v.cycles - before, 8);
}

#[test]
fn gc_preserves_live_aliases_but_hashes_do_not_root_collected_handles() {
    let mut v = empty();
    let registry = v.validated_image.as_ref().unwrap().registry().clone();
    let live = v.heap.allocate_typed_struct(registry.clone(), TypeId(5)).unwrap();
    let dead = v.heap.allocate_typed_struct(registry.clone(), TypeId(5)).unwrap();
    let live_hash = hash(&mut v, 5, &[Value::HeapRef(live)]);
    let dead_hash = hash(&mut v, 5, &[Value::HeapRef(dead)]);
    v.globals.push(Value::HeapRef(live)).unwrap();
    v.globals.push(Value::Int64(dead_hash)).unwrap();
    v.gc_alloc_threshold = 1;
    v.handle_safepoint().unwrap();
    assert!(v.heap.is_valid(live));
    assert!(!v.heap.is_valid(dead));
    assert_eq!(hash(&mut v, 7, &[Value::HeapRef(live), Value::Int64(0)]), live_hash);
    let replacement = v.heap.allocate_typed_struct(registry, TypeId(5)).unwrap();
    assert_eq!(replacement.index, dead.index);
    assert_ne!(replacement.generation, dead.generation);
    push(&mut v, &[Value::HeapRef(dead), Value::HeapRef(replacement)]);
    fault(v.execute_identity(OpCode::RefIdentityEq, 5, Some(5), 0), TRAP_INVALID_HANDLE);
}

#[test]
fn new_queries_ignore_exhausted_guest_and_scratch_quotas_and_do_not_collect() {
    let mut v = empty();
    let registry = v.validated_image.as_ref().unwrap().registry().clone();
    let live = v.heap.allocate_typed_struct(registry, TypeId(5)).unwrap();
    push(&mut v, &[Value::HeapRef(live)]);
    for q in [
        Q::GuestBytes,
        Q::HandleSlots,
        Q::AuxiliaryBytes,
        Q::TemporaryBytes,
        Q::StringBytes,
        Q::StringAllocations,
    ] {
        v.budget.test_lower_limit(q, v.budget.used(q));
    }
    let before = usage(&v);
    let allocations = v.heap.allocation_count();
    v.gc_alloc_threshold = 1;
    v.execute_identity(OpCode::RefIdentityHash, 5, None, 0).unwrap();
    v.execute_inline_intrinsic(&HASH_INTRINSICS[0], 0).unwrap();
    assert_eq!(v.heap.allocation_count(), allocations);
    assert!(v.heap.is_valid(live)); // No root remains, but neither operation is a safepoint.
    assert_eq!(usage(&v), before);
}

#[test]
fn inline_faults_preserve_float_bits_owners_and_attempted_cost() {
    let mut v = empty();
    for bits in [f64::INFINITY.to_bits(), f64::NEG_INFINITY.to_bits(), 0x7ff8000000001234] {
        push(&mut v, &[Value::Float(f64::from_bits(bits))]);
        let before = usage(&v);
        let cycles = v.cycles;
        fault(
            v.execute_inline_intrinsic(&HASH_INTRINSICS[1], 0),
            prometeu_bytecode::TRAP_NON_FINITE,
        );
        assert!(matches!(v.operand_stack.last(),Some(Value::Float(f)) if f.to_bits()==bits));
        assert_eq!(usage(&v), before);
        assert_eq!(v.cycles - cycles, 8);
        v.operand_stack.pop();
    }
    let foreign: Arc<str> = Arc::from("owner outside image and session");
    push(&mut v, &[Value::String(foreign.clone())]);
    let refs = Arc::strong_count(&foreign);
    let before = usage(&v);
    let cycles = v.cycles;
    fault(v.execute_inline_intrinsic(&HASH_INTRINSICS[2], 0), TRAP_TYPE);
    assert_eq!(Arc::strong_count(&foreign), refs);
    assert_eq!(usage(&v), before);
    assert_eq!(v.cycles - cycles, 8 + foreign.len() as u64);
    let mut overflow = HASH_INTRINSICS[2];
    overflow.cost_per_byte = u64::MAX;
    let cycles = v.cycles;
    fault(v.execute_inline_intrinsic(&overflow, 0), TRAP_RESOURCE_LIMIT);
    assert_eq!(v.cycles - cycles, 8);
    assert_eq!(Arc::strong_count(&foreign), refs);
    v.operand_stack.pop();
    let cycles = v.cycles;
    fault(v.execute_inline_intrinsic(&HASH_INTRINSICS[2], 0), TRAP_STACK_UNDERFLOW);
    assert_eq!(v.cycles - cycles, 8);
    push(&mut v, &[Value::Int64(7)]);
    let cycles = v.cycles;
    fault(v.execute_inline_intrinsic(&HASH_INTRINSICS[2], 0), TRAP_TYPE);
    assert_eq!(v.cycles - cycles, 8);
    assert_eq!(v.operand_stack.last(), Some(&Value::Int64(7)));
}

#[test]
fn equal_string_content_hashes_across_image_session_and_import_owners() {
    use prometeu_bytecode::model::ConstantPoolEntry as K;
    let mut v = vm(
        &[("PUSH_CONST 0\nINTRINSIC 0x4102\nRET", sig(&[], &[0]))],
        &[K::String("same\0π".into())],
    );
    step(&mut v).unwrap();
    let Value::String(image_owner) = v.operand_stack.last().unwrap().clone() else { panic!() };
    v.strings = Some(crate::string_ledger::StringLedger::new(v.budget.clone()).unwrap());
    let session = v.strings.as_ref().unwrap().concat("same", "\0π").unwrap();
    let imported = v.strings.as_ref().unwrap().import("same\0π").unwrap();
    assert!(!Arc::ptr_eq(&session, &imported));
    let mut hashes = vec![];
    v.operand_stack.pop();
    for owner in [&image_owner, &session, &imported] {
        push(&mut v, &[Value::String(owner.clone())]);
        let before = usage(&v);
        let count = Arc::strong_count(owner);
        v.execute_inline_intrinsic(&HASH_INTRINSICS[2], 0).unwrap();
        assert_eq!(usage(&v), before);
        assert_eq!(Arc::strong_count(owner), count - 1);
        hashes.push(v.operand_stack.pop().unwrap());
    }
    assert!(hashes.windows(2).all(|pair| pair[0] == pair[1]));
}

fn missing(_: &[Value], _: &mut IntrinsicResults) -> Result<(), IntrinsicExecutionError> {
    Ok(())
}
fn wrong(_: &[Value], out: &mut IntrinsicResults) -> Result<(), IntrinsicExecutionError> {
    out.push(Value::Boolean(true))
}
fn excess(_: &[Value], out: &mut IntrinsicResults) -> Result<(), IntrinsicExecutionError> {
    out.push(Value::Int64(1))?;
    let _ = out.push(Value::Int64(2)); // Ignoring the error cannot publish a partial result.
    Ok(())
}
#[test]
fn shared_invocation_rejects_bad_outputs_without_consuming_original_string_owner() {
    let mut v = empty();
    let Value::String(content) = v.import_string_value(&Value::String(Arc::from("kept"))).unwrap()
    else {
        panic!()
    };
    push(&mut v, &[Value::String(content.clone())]);
    let count = Arc::strong_count(&content);
    let before = usage(&v);
    for handler in [missing, wrong, excess] {
        let mut meta: IntrinsicMeta = HASH_INTRINSICS[2];
        meta.owner = "test"; // The shared executor is independent of the hash namespace.
        meta.implementation = IntrinsicImplementation::BorrowedInline(handler);
        fault(v.execute_inline_intrinsic(&meta, 0), TRAP_INVALID_INTRINSIC);
        assert_eq!(Arc::strong_count(&content), count);
        assert_eq!(usage(&v), before);
        assert!(matches!(v.operand_stack.last(),Some(Value::String(s)) if Arc::ptr_eq(s,&content)));
    }
}
