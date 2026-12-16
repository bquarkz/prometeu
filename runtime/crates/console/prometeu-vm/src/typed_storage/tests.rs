use super::*;
use crate::heap::{Heap, StoredObject};
use crate::resource_budget::{ResourceReason, RuntimeLimits};
use crate::value_contract::{self, ValueError as E};
use prometeu_bytecode::load_limits::LoadBudget;
use prometeu_bytecode::registry::{ImplementationDecl, NamedType, RegistryDeclarations, TypeDecl};
use std::sync::atomic::Ordering;

const I32: TypeId = TypeId(0);
const I64: TypeId = TypeId(1);
const FLOAT: TypeId = TypeId(2);
const BOOL: TypeId = TypeId(3);
const COLOR: TypeId = TypeId(4);
const VEC: TypeId = TypeId(5);
const PIXEL: TypeId = TypeId(6);
const STRING: TypeId = TypeId(7);
const DYNAMIC: TypeId = TypeId(8);
const ENEMY: TypeId = TypeId(9);
const OTHER: TypeId = TypeId(10);
const MIXED: TypeId = TypeId(11);
const TRAIT: TypeId = TypeId(12);
const INTS: TypeId = TypeId(13);
const VECS: TypeId = TypeId(14);
const REFS: TypeId = TypeId(15);
const STRINGS: TypeId = TypeId(16);
const TRAITS: TypeId = TypeId(17);
const DYNAMICS: TypeId = TypeId(18);
const BOOLS: TypeId = TypeId(19);
const PIXELS: TypeId = TypeId(20);
const FLOATS: TypeId = TypeId(21);
const LONGS: TypeId = TypeId(22);
const COLORS: TypeId = TypeId(23);
const ARRAYS: TypeId = TypeId(24);

#[test]
fn native_reference_typed_array_roundtrips_without_numeric_coercion() {
    let registry = Arc::new(
        Registry::resolve(
            RegistryDeclarations {
                types: vec![
                    TypeDecl { kind: TypeKind::Builtin(B::NATIVE_REF), name: None },
                    TypeDecl { kind: TypeKind::Array(TypeId(0)), name: None },
                ],
                functions: vec![],
                implementations: vec![],
            },
            0,
            &mut LoadBudget::new(Default::default()),
        )
        .unwrap(),
    );
    let mut heap = Heap::with_budget(&RuntimeBudget::default());
    let array = heap.allocate_typed_array(registry.clone(), TypeId(1), 1).unwrap();
    assert_eq!(values(&heap, &registry, array, 0), vec![Value::Null]);
    let reference = prometeu_bytecode::NativeRef::issue(123, 456).unwrap();
    heap.store_typed(&registry, array, 0, &[Value::NativeRef(reference)]).unwrap();
    assert_eq!(values(&heap, &registry, array, 0), vec![Value::NativeRef(reference)]);
    assert_eq!(heap.store_typed(&registry, array, 0, &[Value::Int64(456)]), Err(E::Type));
    assert_eq!(values(&heap, &registry, array, 0), vec![Value::NativeRef(reference)]);
    heap.store_typed(&registry, array, 0, &[Value::Null]).unwrap();
    assert_eq!(values(&heap, &registry, array, 0), vec![Value::Null]);
    let packed =
        value_contract::pack_dynamic(&registry, &mut heap, TypeId(0), &[Value::Null]).unwrap();
    assert!(
        value_contract::can_unpack_dynamic(&registry, &heap, TypeId(0), packed.as_slice()).unwrap()
    );
    assert_eq!(
        value_contract::unpack_dynamic(&registry, &heap, TypeId(0), packed.as_slice())
            .unwrap()
            .as_slice(),
        &[Value::Null]
    );
    assert!(
        value_contract::can_unpack_dynamic(
            &registry,
            &heap,
            TypeId(0),
            &[Value::Null, Value::Null]
        )
        .unwrap()
    );
}

pub(crate) fn fixture_registry() -> Arc<Registry> {
    let mut types: Vec<_> =
        [B::INT32, B::INT64, B::FLOAT, B::BOOL, B::COLOR, B::VEC2, B::PIXEL, B::STRING, B::DYNAMIC]
            .into_iter()
            .map(TypeKind::Builtin)
            .collect();
    types.extend([
        TypeKind::Struct(vec![]),
        TypeKind::Struct(vec![]),
        TypeKind::Struct(
            [BOOL, I32, BOOL, STRING, DYNAMIC, TRAIT, ENEMY, VEC, PIXEL, INTS]
                .into_iter()
                .map(|type_id| NamedType { type_id, name: None })
                .collect(),
        ),
        TypeKind::Trait(vec![]),
    ]);
    types.extend(
        [I32, VEC, ENEMY, STRING, TRAIT, DYNAMIC, BOOL, PIXEL, FLOAT, I64, COLOR, INTS]
            .into_iter()
            .map(TypeKind::Array),
    );
    Arc::new(
        Registry::resolve(
            RegistryDeclarations {
                types: types.into_iter().map(|kind| TypeDecl { kind, name: None }).collect(),
                functions: vec![],
                implementations: vec![
                    ImplementationDecl { owner: ENEMY, trait_id: TRAIT, methods: vec![] },
                    ImplementationDecl { owner: OTHER, trait_id: TRAIT, methods: vec![] },
                ],
            },
            0,
            &mut LoadBudget::new(Default::default()),
        )
        .unwrap(),
    )
}
fn values(heap: &Heap, registry: &Registry, r: HeapRef, i: usize) -> Vec<Value> {
    heap.load_typed(registry, r, i).unwrap().as_slice().to_vec()
}

#[test]
fn defaults_are_typed_compact_and_construct_no_referenced_objects() {
    let registry = fixture_registry();
    let budget = RuntimeBudget::default();
    let mut heap = Heap::with_budget(&budget);
    for array in
        [INTS, VECS, REFS, STRINGS, TRAITS, DYNAMICS, BOOLS, PIXELS, FLOATS, LONGS, COLORS, ARRAYS]
    {
        let before = budget.used(Q::GuestBytes);
        let r = heap.allocate_typed_array(registry.clone(), array, 3).unwrap();
        let layout = registry.type_layout(array).unwrap().array.unwrap();
        assert_eq!(
            budget.used(Q::GuestBytes) - before,
            (size_of::<StoredObject>() + 3 * layout.stride) as u64
        );
        let default =
            registry.type_layout(layout.element_type_id).unwrap().storage.default_values();
        for i in 0..3 {
            assert_eq!(values(&heap, &registry, r, i), default);
        }
    }
    assert_eq!(heap.len(), 12); // No children, subarrays, boxes or wrappers.
    let mixed = heap.allocate_typed_struct(registry.clone(), MIXED).unwrap();
    let fields = &registry.type_layout(MIXED).unwrap().instance.as_ref().unwrap().fields;
    for (i, field) in fields.iter().enumerate() {
        assert_eq!(
            values(&heap, &registry, mixed, i),
            registry.type_layout(field.type_id).unwrap().storage.default_values()
        );
    }
    let empty = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    assert!(heap.is_valid(empty));
    assert_eq!(heap.load_typed(&registry, empty, 0).unwrap_err(), E::Bounds);
    assert_eq!(heap.used_bytes.load(Ordering::Relaxed) as u64, budget.used(Q::GuestBytes));
}

#[test]
fn exact_scalar_roundtrips_preserve_float_bits_pixel_width_and_color_range() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    for (ty, input) in [
        (INTS, vec![Value::Int32(i32::MIN)]),
        (LONGS, vec![Value::Int64(i64::MAX)]),
        (BOOLS, vec![Value::Boolean(true)]),
        (COLORS, vec![Value::Int64(u32::MAX.into())]),
        (VECS, vec![Value::Float(-0.0), Value::Float(f64::INFINITY)]),
        (PIXELS, vec![Value::Int64(i64::MIN), Value::Int64(i64::MAX), Value::Int64(0x11223344)]),
    ] {
        let r = heap.allocate_typed_array(registry.clone(), ty, 1).unwrap();
        heap.store_typed(&registry, r, 0, &input).unwrap();
        assert_eq!(values(&heap, &registry, r, 0), input);
    }
    let r = heap.allocate_typed_array(registry.clone(), FLOATS, 1).unwrap();
    for bits in [0_u64, (-0.0_f64).to_bits(), 0x7ff8000000000123] {
        heap.store_typed(&registry, r, 0, &[Value::Float(f64::from_bits(bits))]).unwrap();
        let output = values(&heap, &registry, r, 0);
        let Value::Float(v) = output[0] else { panic!("exact Float carrier") };
        assert_eq!(v.to_bits(), bits);
    }
    let r = heap.allocate_typed_array(registry.clone(), COLORS, 1).unwrap();
    for value in [
        Value::Int64(-1),
        Value::Int64(u32::MAX as i64 + 1),
        Value::Int32(0),
        Value::Float(0.0),
        Value::Null,
    ] {
        assert_eq!(heap.store_typed(&registry, r, 0, &[value]).unwrap_err(), E::Type);
    }
    assert_eq!(values(&heap, &registry, r, 0), [Value::Int64(0)]);
}

#[test]
fn string_reads_share_identity_and_failed_overwrite_keeps_the_old_owner() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let r = heap.allocate_typed_array(registry.clone(), STRINGS, 2).unwrap();
    let text: Arc<str> = Arc::from("hello");
    let input = [Value::String(text.clone())];
    heap.store_typed(&registry, r, 0, &input).unwrap();
    assert_eq!(Arc::strong_count(&text), 3);
    assert_eq!(heap.store_typed(&registry, r, 0, &[Value::Int64(1)]).unwrap_err(), E::Type);
    assert_eq!(Arc::strong_count(&text), 3);
    let copy = heap.load_typed(&registry, r, 0).unwrap();
    let [Value::String(alias)] = copy.as_slice() else { panic!("String carrier") };
    assert!(Arc::ptr_eq(alias, &text));
    assert_eq!(Arc::strong_count(&text), 4);
    heap.store_typed(&registry, r, 0, &[Value::Null]).unwrap();
    assert_eq!(Arc::strong_count(&text), 3);
    heap.store_typed(&registry, r, 1, &[Value::String(Arc::from(""))]).unwrap();
    assert!(
        matches!(values(&heap, &registry, r, 1).as_slice(), [Value::String(s)] if s.is_empty())
    );
    drop(copy);
    drop(input);
    assert_eq!(Arc::strong_count(&text), 1);
    heap.sweep();
}

#[test]
fn complete_trait_pairs_accept_implementation_zero_and_preserve_receiver_aliases() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let enemy = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    let r = heap.allocate_typed_array(registry.clone(), TRAITS, 2).unwrap();
    let pair = [Value::HeapRef(enemy), Value::Int64(0)];
    heap.store_typed(&registry, r, 0, &pair).unwrap();
    assert_eq!(values(&heap, &registry, r, 0), pair);
    for bad in [
        vec![Value::HeapRef(enemy), Value::Int64(1)],
        vec![Value::HeapRef(enemy), Value::Null],
        vec![Value::Null, Value::Int64(0)],
        vec![Value::HeapRef(HeapRef::NULL), Value::Int64(0)],
        vec![Value::HeapRef(enemy), Value::Int32(0)],
        vec![Value::HeapRef(enemy), Value::Int64(-1)],
        vec![Value::HeapRef(enemy)],
    ] {
        assert_eq!(heap.store_typed(&registry, r, 0, &bad).unwrap_err(), E::Type);
    }
    assert_eq!(values(&heap, &registry, r, 0), pair);
    heap.mark_from_roots([r]).unwrap();
    heap.sweep();
    assert!(heap.is_valid(enemy));
    heap.store_typed(&registry, r, 0, &[Value::Null, Value::Null]).unwrap();
    heap.mark_from_roots([r]).unwrap();
    heap.sweep();
    assert!(!heap.is_valid(enemy));
}

#[test]
fn dynamic_checks_semantic_ids_and_direct_or_typed_null_payloads() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let r = heap.allocate_typed_array(registry.clone(), DYNAMICS, 1).unwrap();
    let text: Arc<str> = Arc::from("shared");
    for input in [
        vec![Value::Int64(I32.0.into()), Value::Int32(17)],
        vec![Value::Int64(COLOR.0.into()), Value::Int64(0x11223344)],
        vec![Value::Int64(STRING.0.into()), Value::String(text.clone())],
        vec![Value::Int64(STRING.0.into()), Value::Null],
        vec![Value::Int64(TRAIT.0.into()), Value::Null],
        vec![Value::Int64(ENEMY.0.into()), Value::Null],
        vec![Value::Null, Value::Null],
    ] {
        heap.store_typed(&registry, r, 0, &input).unwrap();
        assert_eq!(values(&heap, &registry, r, 0), input);
    }
    for bad in [
        vec![Value::Null, Value::Int32(0)],
        vec![Value::Int64(I32.0.into()), Value::Int64(0)],
        vec![Value::Int64(I32.0.into()), Value::Null],
        vec![Value::Int64(DYNAMIC.0.into()), Value::Null],
        vec![Value::Int64(999), Value::Null],
        vec![Value::Int64(-1), Value::Null],
        vec![Value::Int32(0), Value::Int32(0)],
        vec![Value::Int64(VEC.0.into()), Value::Float(0.0)],
    ] {
        assert_eq!(heap.store_typed(&registry, r, 0, &bad).unwrap_err(), E::Type);
    }
    assert_eq!(heap.len(), 1); // No box for typed null, no direct-value boxing.
    assert_eq!(Arc::strong_count(&text), 1);
}

#[test]
fn compact_reference_arrays_require_exact_type_live_generation_and_registry() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let refs = heap.allocate_typed_array(registry.clone(), REFS, 1).unwrap();
    let enemy = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    let other = heap.allocate_typed_struct(registry.clone(), OTHER).unwrap();
    heap.store_typed(&registry, refs, 0, &[Value::HeapRef(enemy)]).unwrap();
    assert_eq!(
        heap.store_typed(&registry, refs, 0, &[Value::HeapRef(other)]).unwrap_err(),
        E::Type
    );
    assert_eq!(
        heap.store_typed(
            &registry,
            refs,
            0,
            &[Value::HeapRef(HeapRef { index: enemy.index, generation: enemy.generation + 1 })]
        )
        .unwrap_err(),
        E::InvalidHandle
    );
    heap.mark_from_roots([refs]).unwrap();
    heap.sweep();
    assert!(heap.is_valid(enemy));
    assert!(!heap.is_valid(other));
    let next = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    assert_eq!(next.index, other.index);
    assert_eq!(
        heap.store_typed(&registry, refs, 0, &[Value::HeapRef(other)]).unwrap_err(),
        E::InvalidHandle
    );
    let foreign = fixture_registry();
    assert_eq!(heap.load_typed(&foreign, refs, 0).unwrap_err(), E::Type);
    let foreign_enemy = heap.allocate_typed_struct(foreign, ENEMY).unwrap();
    assert_eq!(
        heap.store_typed(&registry, refs, 0, &[Value::HeapRef(foreign_enemy)]).unwrap_err(),
        E::Type
    );
    assert_eq!(values(&heap, &registry, refs, 0), [Value::HeapRef(enemy)]);
}

#[test]
fn mixed_struct_gc_uses_reference_maps_and_drops_native_dynamic_strings() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let holder = heap.allocate_typed_struct(registry.clone(), MIXED).unwrap();
    let child = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    let dead = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
    let text: Arc<str> = Arc::from("owner");
    heap.store_typed(&registry, holder, 3, &[Value::String(text.clone())]).unwrap();
    heap.store_typed(
        &registry,
        holder,
        4,
        &[Value::Int64(STRING.0.into()), Value::String(text.clone())],
    )
    .unwrap();
    heap.store_typed(&registry, holder, 6, &[Value::HeapRef(child)]).unwrap();
    // Scalar bits resembling a handle must never retain the unrelated object.
    heap.store_typed(
        &registry,
        holder,
        8,
        &[
            Value::Int64(((dead.generation as u64) << 32 | dead.index as u64) as i64),
            Value::Int64(0),
            Value::Int64(0),
        ],
    )
    .unwrap();
    assert_eq!(Arc::strong_count(&text), 3);
    heap.mark_from_roots([holder]).unwrap();
    heap.sweep();
    assert!(heap.is_valid(child));
    assert!(!heap.is_valid(dead));
    heap.sweep();
    assert_eq!(Arc::strong_count(&text), 1);
}

#[test]
fn dynamic_reference_roots_and_array_references_preserve_identity() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let outer = heap.allocate_typed_array(registry.clone(), ARRAYS, 1).unwrap();
    let child = heap.allocate_typed_array(registry.clone(), INTS, 1).unwrap();
    let root = heap.allocate_typed_array(registry.clone(), DYNAMICS, 1).unwrap();
    heap.store_typed(&registry, outer, 0, &[Value::HeapRef(child)]).unwrap();
    heap.store_typed(&registry, root, 0, &[Value::Int64(ARRAYS.0.into()), Value::HeapRef(outer)])
        .unwrap();
    heap.mark_from_roots([root]).unwrap();
    heap.sweep();
    assert_eq!(heap.len(), 3);
    heap.store_typed(&registry, child, 0, &[Value::Int32(42)]).unwrap();
    let [Value::HeapRef(alias)] = values(&heap, &registry, outer, 0)[..] else {
        panic!("reference")
    };
    assert_eq!(values(&heap, &registry, alias, 0), [Value::Int32(42)]);
}

#[test]
fn empty_bounds_null_and_wrong_category_are_distinct() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let empty = heap.allocate_typed_array(registry.clone(), STRINGS, 0).unwrap();
    assert_eq!(heap.load_typed(&registry, empty, 0).unwrap_err(), E::Bounds);
    assert_eq!(
        heap.store_typed(&registry, empty, usize::MAX, &[Value::Null]).unwrap_err(),
        E::Bounds
    );
    assert_eq!(heap.load_typed(&registry, HeapRef::NULL, 0).unwrap_err(), E::NullReference);
    let closure = heap.alloc_closure(0, &[]).unwrap();
    assert_eq!(
        value_contract::validate(&registry, &heap, ENEMY, &[Value::HeapRef(closure)]).unwrap_err(),
        E::Type
    );
    assert!(matches!(heap.allocate_typed_struct(registry.clone(), STRING), Err(E::Type)));
    assert!(matches!(heap.allocate_typed_array(registry, TRAIT, 1), Err(E::Type)));
}

#[test]
fn native_slots_are_aligned_and_corrupt_compact_pairs_are_rejected() {
    let registry = fixture_registry();
    let mut mixed =
        TypedStorage::new_struct(registry.clone(), MIXED, &RuntimeBudget::default()).unwrap();
    let offset = mixed.slot(3).unwrap().1;
    // SAFETY: exact initialized StringSlot, as established by the immutable layout.
    let addr = unsafe { mixed.data.get::<StringSlot>(offset) } as *const _ as usize;
    assert_eq!(addr % align_of::<StringSlot>(), 0);
    let offset = mixed.slot(4).unwrap().1;
    let addr = unsafe { mixed.data.get::<DynamicSlot>(offset) } as *const _ as usize;
    assert_eq!(addr % align_of::<DynamicSlot>(), 0);
    let offset = mixed.slot(5).unwrap().1;
    unsafe {
        mixed
            .data
            .replace(offset, TraitSlot { receiver: HeapRef::NULL, implementation: 1, padding: 0 });
    }
    assert_eq!(mixed.read(5).unwrap_err(), E::Type);
    let offset = mixed.slot(0).unwrap().1;
    unsafe {
        mixed.data.replace(offset, 2_u8);
    }
    assert_eq!(mixed.read(0).unwrap_err(), E::Type);
    assert_eq!(size_of::<TraitSlot>(), 16);
    assert_eq!(size_of::<PixelSlot>(), 24);
}

#[test]
fn unpublished_native_prefix_cleanup_drops_only_initialized_slots() {
    let registry = fixture_registry();
    let budget = RuntimeBudget::default();
    let text: Arc<str> = Arc::from("prefix");
    let layout = registry.type_layout(STRINGS).unwrap().array.unwrap();
    let data = Allocation::new(layout.stride * 3, layout.element_alignment, &budget).unwrap();
    let mut storage =
        TypedStorage { registry, type_id: STRINGS, count: Some(3), initialized: 0, data };
    // Simulate cancellation during initialization. Remaining native slots were
    // never constructed; cleanup must not interpret their zero backing bytes.
    unsafe {
        storage.data.init::<StringSlot>(0, Some(text.clone()));
    }
    storage.initialized = 1;
    assert_eq!(Arc::strong_count(&text), 2);
    drop(storage);
    assert_eq!(Arc::strong_count(&text), 1);
    assert_eq!(budget.used(Q::GuestBytes), 0);
}

#[test]
fn allocation_failure_after_native_initialization_refunds_every_domain() {
    let registry = fixture_registry();
    let budget =
        RuntimeBudget::new(RuntimeLimits::default().lowered(Q::AuxiliaryBytes, 0).unwrap());
    let mut heap = Heap::with_budget(&budget);
    assert!(
        matches!(heap.allocate_typed_struct(registry, MIXED), Err(E::Resource(e)) if e.resource == Q::AuxiliaryBytes)
    );
    assert_eq!(heap.len(), 0);
    assert_eq!(heap.allocation_count(), 0);
    for q in [Q::GuestBytes, Q::HandleSlots, Q::AuxiliaryBytes, Q::TemporaryBytes] {
        assert_eq!(budget.used(q), 0);
    }
}

#[test]
fn huge_array_fails_before_initialization_and_reused_storage_gets_defaults() {
    let registry = fixture_registry();
    let budget = RuntimeBudget::default();
    let mut heap = Heap::with_budget(&budget);
    assert!(
        matches!(heap.allocate_typed_array(registry.clone(), PIXELS, u32::MAX), Err(E::Resource(e)) if matches!(e.reason, ResourceReason::Limit | ResourceReason::SizeOverflow))
    );
    assert_eq!(budget.used(Q::GuestBytes), 0);
    let first = heap.allocate_typed_array(registry.clone(), VECS, 1).unwrap();
    heap.store_typed(&registry, first, 0, &[Value::Float(1.0), Value::Float(2.0)]).unwrap();
    heap.sweep();
    let reused = heap.allocate_typed_array(registry.clone(), VECS, 1).unwrap();
    assert_eq!(first.index, reused.index);
    assert_ne!(first.generation, reused.generation);
    assert_eq!(values(&heap, &registry, reused, 0), [Value::Float(0.0), Value::Float(0.0)]);
}

#[test]
fn failed_multislot_writes_are_atomic_and_do_not_drop_native_owners() {
    let registry = fixture_registry();
    let mut heap = Heap::new();
    let r = heap.allocate_typed_array(registry.clone(), DYNAMICS, 1).unwrap();
    let text: Arc<str> = Arc::from("keep");
    heap.store_typed(
        &registry,
        r,
        0,
        &[Value::Int64(STRING.0.into()), Value::String(text.clone())],
    )
    .unwrap();
    let dead = HeapRef { index: 999, generation: 1 };
    for (bad, error) in [
        (vec![Value::Int64(STRING.0.into())], E::Type),
        (vec![Value::Null, Value::String(text.clone())], E::Type),
        (vec![Value::Int64(ENEMY.0.into()), Value::HeapRef(dead)], E::InvalidHandle),
        (vec![Value::Int64(VEC.0.into()), Value::HeapRef(dead)], E::InvalidHandle),
        (vec![Value::Int64(VEC.0.into()), Value::HeapRef(r)], E::Type),
        (vec![Value::Int64(TRAIT.0.into()), Value::HeapRef(r)], E::Type),
    ] {
        let before = Arc::strong_count(&text);
        assert_eq!(heap.store_typed(&registry, r, 0, &bad).unwrap_err(), error);
        assert_eq!(Arc::strong_count(&text), before);
        let output = heap.load_typed(&registry, r, 0).unwrap();
        let [Value::Int64(tag), Value::String(alias)] = output.as_slice() else {
            panic!("original group")
        };
        assert_eq!(*tag, STRING.0 as i64);
        assert!(Arc::ptr_eq(alias, &text));
    }
    assert_eq!(Arc::strong_count(&text), 2);
    heap.sweep();
    assert_eq!(Arc::strong_count(&text), 1);
}

#[test]
fn typed_boundaries_never_use_cross_numeric_value_equality_or_partial_groups() {
    let registry = fixture_registry();
    let heap = Heap::new();
    for (ty, bad) in [
        (I32, vec![Value::Int64(0)]),
        (I64, vec![Value::Int32(0)]),
        (FLOAT, vec![Value::Int64(0)]),
        (BOOL, vec![Value::Int32(0)]),
        (VEC, vec![Value::Float(1.0)]),
        (VEC, vec![Value::Int64(1), Value::Float(1.0)]),
        (PIXEL, vec![Value::Int32(0), Value::Int64(0), Value::Int64(0)]),
        (PIXEL, vec![Value::Int64(0), Value::Int64(0), Value::Int64(u32::MAX as i64 + 1)]),
        (ENEMY, vec![Value::HeapRef(HeapRef::NULL)]),
        (TypeId(u32::MAX), vec![Value::Null]),
    ] {
        assert_eq!(value_contract::validate(&registry, &heap, ty, &bad).unwrap_err(), E::Type);
    }
    assert_eq!(
        value_contract::validate(
            &registry,
            &heap,
            ENEMY,
            &[Value::HeapRef(HeapRef { index: 1, generation: 0 })]
        )
        .unwrap_err(),
        E::InvalidHandle
    );
}

#[test]
fn typed_dynamic_self_cycle_uses_one_mark_worklist_entry() {
    let registry = fixture_registry();
    let budget = RuntimeBudget::new(
        RuntimeLimits::default().lowered(Q::TemporaryBytes, size_of::<HeapRef>() as u64).unwrap(),
    );
    let mut heap = Heap::with_budget(&budget);
    let r = heap.allocate_typed_array(registry.clone(), DYNAMICS, 128).unwrap();
    for i in 0..128 {
        heap.store_typed(&registry, r, i, &[Value::Int64(DYNAMICS.0.into()), Value::HeapRef(r)])
            .unwrap();
    }
    heap.mark_from_roots(std::iter::repeat_n(r, 128)).unwrap();
    heap.sweep();
    assert!(heap.is_valid(r));
    assert_eq!(budget.used(Q::TemporaryBytes), 0);
    heap.sweep();
    assert_eq!(budget.used(Q::GuestBytes), 0);
}

#[test]
#[ignore = "explicit release measurement; not a timing assertion"]
fn storage_and_gc_probe() {
    use crate::value_contract::{pack_dynamic, unpack_dynamic};
    use std::hint::black_box;
    use std::time::Instant;
    println!(
        "native arch={} Value={}/{} HeapRef={}/{} StringSlot={}/{} DynamicSlot={}/{} TraitSlot={}/{} StoredObject={}/{}",
        std::env::consts::ARCH,
        size_of::<Value>(),
        align_of::<Value>(),
        size_of::<HeapRef>(),
        align_of::<HeapRef>(),
        size_of::<StringSlot>(),
        align_of::<StringSlot>(),
        size_of::<DynamicSlot>(),
        align_of::<DynamicSlot>(),
        size_of::<TraitSlot>(),
        align_of::<TraitSlot>(),
        size_of::<StoredObject>(),
        align_of::<StoredObject>()
    );
    let registry = fixture_registry();
    for array in [INTS, BOOLS, VECS, PIXELS, REFS, STRINGS, TRAITS, DYNAMICS] {
        let budget = RuntimeBudget::default();
        let mut heap = Heap::with_budget(&budget);
        let layout = registry.type_layout(array).unwrap().array.unwrap();
        let count = 4096;
        let start = Instant::now();
        let reference = heap.allocate_typed_array(registry.clone(), array, count).unwrap();
        let allocation_ns = start.elapsed().as_nanos();
        let default =
            registry.type_layout(layout.element_type_id).unwrap().storage.default_values();
        assert_eq!(heap.load_typed(&registry, reference, 4095).unwrap().as_slice(), default);
        let start = Instant::now();
        for index in 0..100_000 {
            black_box(
                heap.load_typed(black_box(&registry), reference, index % count as usize).unwrap(),
            );
        }
        let access_ns = start.elapsed().as_nanos();
        println!(
            "array type={} count={} stride={} align={} guest={} aux={} handles={} allocation_ns={} reads=100000 access_ns={}",
            array.0,
            count,
            layout.stride,
            layout.element_alignment,
            budget.used(Q::GuestBytes),
            budget.used(Q::AuxiliaryBytes),
            budget.used(Q::HandleSlots),
            allocation_ns,
            access_ns
        );
        heap.mark_from_roots([reference]).unwrap();
        heap.sweep();
        assert_eq!(heap.len(), 1);
        heap.sweep();
        assert_eq!(budget.used(Q::GuestBytes), 0);
        drop(heap);
        assert_eq!(budget.used(Q::AuxiliaryBytes), 0);
    }
    for period in [1, 16, 256] {
        let mut declarations = registry.declarations().clone();
        let ty = TypeId(declarations.types.len() as u32);
        declarations.types.push(TypeDecl {
            name: None,
            kind: TypeKind::Struct(
                (0..4096)
                    .map(|index| NamedType {
                        name: None,
                        type_id: if index % period == 0 { ENEMY } else { I64 },
                    })
                    .collect(),
            ),
        });
        let mut load = LoadBudget::new(Default::default());
        let registry = Arc::new(Registry::resolve(declarations, 0, &mut load).unwrap());
        let budget = RuntimeBudget::default();
        let mut heap = Heap::with_budget(&budget);
        let holder = heap.allocate_typed_struct(registry.clone(), ty).unwrap();
        let child = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
        let dead = heap.allocate_typed_struct(registry.clone(), ENEMY).unwrap();
        for index in (0..4096).step_by(period) {
            heap.store_typed(&registry, holder, index, &[Value::HeapRef(child)]).unwrap();
        }
        let start = Instant::now();
        for _ in 0..1000 {
            heap.mark_from_roots([holder]).unwrap();
            heap.sweep();
        }
        let gc_ns = start.elapsed().as_nanos();
        assert_eq!(heap.len(), 2);
        assert!(heap.is_valid(child));
        assert!(!heap.is_valid(dead));
        assert_eq!(budget.used(Q::TemporaryBytes), 0);
        println!(
            "gc period={} fields=4096 roots={} live={} guest={} aux={} work={} load_peak_scratch={} rounds=1000 gc_ns={}",
            period,
            4096 / period,
            heap.len(),
            budget.used(Q::GuestBytes),
            budget.used(Q::AuxiliaryBytes),
            load.used(prometeu_bytecode::load_limits::LoadResource::Work),
            load.peak_usage(prometeu_bytecode::load_limits::LoadResource::TemporaryBytes),
            gc_ns
        );
    }
    let budget = RuntimeBudget::default();
    let mut heap = Heap::with_budget(&budget);
    let start = Instant::now();
    let dynamic =
        pack_dynamic(&registry, &mut heap, VEC, &[Value::Float(3.0), Value::Float(4.0)]).unwrap();
    let pack_ns = start.elapsed().as_nanos();
    let start = Instant::now();
    for _ in 0..100_000 {
        black_box(unpack_dynamic(&registry, &heap, VEC, black_box(dynamic.as_slice())).unwrap());
    }
    println!(
        "dynamic vec2_boxes={} guest={} pack_ns={} unpacks=100000 unpack_ns={}",
        heap.len(),
        budget.used(Q::GuestBytes),
        pack_ns,
        start.elapsed().as_nanos()
    );
    let holder = heap.allocate_typed_array(registry.clone(), DYNAMICS, 1).unwrap();
    heap.store_typed(&registry, holder, 0, dynamic.as_slice()).unwrap();
    heap.mark_from_roots([holder]).unwrap();
    heap.sweep();
    assert_eq!(heap.len(), 2);
    heap.sweep();
    assert_eq!(budget.used(Q::GuestBytes), 0);
    let strings = crate::string_ledger::StringLedger::new(budget.clone()).unwrap();
    let text = strings.import("shared-native").unwrap();
    let weak = Arc::downgrade(&text);
    let root = heap.allocate_typed_struct(registry.clone(), MIXED).unwrap();
    heap.store_typed(&registry, root, 3, &[Value::String(text.clone())]).unwrap();
    heap.store_typed(&registry, root, 4, &[Value::Int64(STRING.0.into()), Value::String(text)])
        .unwrap();
    assert_eq!(budget.used(Q::StringBytes), 13);
    heap.mark_from_roots([root]).unwrap();
    heap.sweep();
    strings.reconcile();
    assert!(weak.upgrade().is_some());
    assert_eq!(budget.used(Q::StringBytes), 13);
    heap.sweep();
    strings.reconcile();
    assert!(weak.upgrade().is_none());
    assert_eq!(budget.used(Q::StringBytes), 0);
    println!(
        "native_string content=13 storage_owners=2 allocations=1 rooted_gc=retained unrooted_gc=released"
    );
}
