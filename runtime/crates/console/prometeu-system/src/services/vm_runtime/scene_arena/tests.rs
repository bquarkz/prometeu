use super::*;
use crate::services::vm_runtime::VirtualMachineRuntime;
use prometeu_hal::cartridge::{AssetsPayloadSource, Cartridge};
use prometeu_hal::log::LogService;
use prometeu_vm::VirtualMachine;

fn limits(arenas: usize, per_arena: usize, total: usize) -> Limits {
    Limits {
        arenas,
        entities_per_arena: per_arena,
        entity_slots_total: total,
        results_per_arena: 2,
    }
}

fn sprite() -> Sprite {
    Sprite {
        glyph: 4,
        palette: 2,
        bank: 1,
        layer: 3,
        priority: 7,
        pivot: [1.5, -2.0],
        offset: [3.0, 4.0],
        flip_x: true,
        flip_y: false,
    }
}

fn renderer_for(store: &mut SceneArenaStore, entity: &EntityHandle) -> RendererHandle {
    let serial = store.available_serial().unwrap();
    let reference =
        store.make_reference(2, entity.arena.key.index, entity.key.index, serial).unwrap();
    store.arena_mut(&entity.arena).unwrap().entities[entity.key.index].serial = serial;
    store.next_ticket += 1;
    let renderer = store.create_renderer_native(reference, sprite().renderer_state()).unwrap();
    store.renderer_handle(renderer).unwrap()
}

fn native_renderer(store: &mut SceneArenaStore, entity: NativeRef) -> NativeRef {
    store.create_renderer_native(entity, sprite().renderer_state()).unwrap()
}

#[test]
fn native_entity_release_requires_leaf_and_rejects_reused_handle() {
    let mut store = SceneArenaStore::new(limits(2, 4, 8));
    let arena = store.open_native().unwrap();
    let parent = store.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
    let child = store.create_entity_native(arena, 1, Some(parent), [1.0, 2.0]).unwrap();
    let component = native_renderer(&mut store, child);
    assert_eq!(store.release_entity_native(parent), Err(Error::HasChildren));
    let old_key = store.native_entity(child).unwrap().key;
    store.release_entity_native(child).unwrap();
    assert!(store.renderer_handle(component).is_err());
    let replacement = store.create_entity_native(arena, 1, Some(parent), [3.0, 4.0]).unwrap();
    let new_key = store.native_entity(replacement).unwrap().key;
    assert_eq!(old_key.index, new_key.index);
    assert_ne!(old_key.generation, new_key.generation);
    assert_ne!(child, replacement);
    assert!(store.release_entity_native(child).is_err());
    assert!(store.native_entity(replacement).is_ok());
    store.release_entity_native(replacement).unwrap();
    store.release_entity_native(parent).unwrap();
}

#[test]
fn renderer_components_are_independent_and_session_scoped() {
    let mut store = SceneArenaStore::new(limits(2, 4, 8));
    let mut other = SceneArenaStore::new(limits(2, 4, 8));
    let arena = store.open_native().unwrap();
    let owner = store.create_entity_native(arena, 0, None, [0.0, 0.0]).unwrap();
    let state = RendererState { pivot: [1.0, 2.0], offset: [3.0, 4.0], layer: 1, priority: 2 };
    let first = store.create_renderer_native(owner, state).unwrap();
    let second = store.create_renderer_native(owner, state).unwrap();
    let selection = store.query_native(arena).unwrap();
    let owner_handle = store.native_entity(owner).unwrap();
    assert_eq!(store.remove_entity(&owner_handle), Err(Error::HasComponents));
    assert_ne!(first, second);
    store.update_renderer_native(first, |value| value.pivot = [5.0, 6.0]).unwrap();
    assert_eq!(store.count_sprites_native(selection, 0).unwrap(), 0);
    assert_eq!(store.renderer_state_native(first).unwrap().pivot, [5.0, 6.0]);
    assert_eq!(store.renderer_state_native(second).unwrap(), state);
    store.update_renderer_native(second, |value| value.offset = [f64::NAN, -0.0]).unwrap();
    let raw = store.renderer_state_native(second).unwrap();
    assert!(raw.offset[0].is_nan());
    assert_eq!(raw.offset[1].to_bits(), (-0.0_f64).to_bits());
    let other_arena = other.open_native().unwrap();
    let other_owner = other.create_entity_native(other_arena, 0, None, [0.0; 2]).unwrap();
    let other_component = other.create_renderer_native(other_owner, state).unwrap();
    assert!(other.renderer_state_native(first).is_err());
    assert_eq!(other.renderer_state_native(other_component).unwrap(), state);
    store.release_renderer_native(first).unwrap();
    let replacement = store.create_renderer_native(owner, state).unwrap();
    assert_ne!(first, replacement);
    assert!(store.renderer_state_native(first).is_err());
    store.release_renderer_native(second).unwrap();
    store.release_renderer_native(replacement).unwrap();
    store.remove_entity(&owner_handle).unwrap();
    let new_owner = store.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
    assert_ne!(owner, new_owner);
    assert!(store.renderer_state_native(replacement).is_err());
    let last = store.create_renderer_native(new_owner, state).unwrap();
    store.close_native(arena).unwrap();
    assert!(store.renderer_state_native(last).is_err());
    assert_eq!(store.renderer_slots, 0);
}

#[test]
fn renderer_first_and_last_slots_are_bounded_and_invalidated_on_clear() {
    let mut store = SceneArenaStore::new(limits(1, 1, 4096));
    let arena = store.open_native().unwrap();
    let owner = store.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
    let state = RendererState { pivot: [0.0; 2], offset: [0.0; 2], layer: 0, priority: 0 };
    let first = store.create_renderer_native(owner, state).unwrap();
    let mut last = first;
    for _ in 1..4096 {
        last = store.create_renderer_native(owner, state).unwrap();
    }
    assert_ne!(first, last);
    assert_eq!(store.renderer_state_native(first).unwrap(), state);
    assert_eq!(store.renderer_state_native(last).unwrap(), state);
    assert_eq!(store.create_renderer_native(owner, state), Err(Error::Capacity));
    store.clear();
    assert!(store.renderer_state_native(first).is_err());
    assert!(store.renderer_state_native(last).is_err());
    assert_eq!(store.renderer_slots, 0);
}

#[test]
fn abort_only_removes_unpublished_managed_arenas() {
    let mut store = SceneArenaStore::new(limits(4, 4, 16));
    let published = store.begin_managed_native().unwrap();
    let stable = store.create_entity_native(published, 0, None, [1.0, 2.0]).unwrap();
    store.publish_managed_native(published).unwrap();
    let direct = store.open_native().unwrap();
    let pending = store.begin_managed_native().unwrap();
    let stale = store.create_entity_native(pending, 0, None, [3.0, 4.0]).unwrap();
    let nested = store.begin_managed_native().unwrap();
    store.abort_provisional();
    assert_eq!(store.read_position_native(stable).unwrap(), [1.0, 2.0]);
    assert!(store.read_position_native(stale).is_err());
    assert!(store.close_native(pending).is_err());
    assert!(store.close_native(nested).is_err());
    assert!(store.close_native(direct).is_ok());
    assert_eq!(store.entity_slots, 1);
    let replacement = store.begin_managed_native().unwrap();
    assert!(store.publish_managed_native(replacement).is_ok());
    assert!(store.publish_managed_native(replacement).is_err());
}

#[test]
fn handles_isolate_stores_arenas_reuse_and_clear() {
    let mut a = SceneArenaStore::new(limits(2, 2, 4));
    let mut b = SceneArenaStore::new(limits(2, 2, 4));
    let aa = a.create_arena().unwrap();
    let ba = b.create_arena().unwrap();
    let ae = a.create_entity(&aa, 10, None, [1.0, 2.0]).unwrap();
    let be = b.create_entity(&ba, 11, None, [3.0, 4.0]).unwrap();
    assert_eq!(aa.key, ba.key);
    assert_eq!(ae.key, be.key);
    assert_eq!(a.entity(&be), Err(Error::InvalidArena));
    assert_eq!(b.entity(&ae), Err(Error::InvalidArena));
    let other = a.create_arena().unwrap();
    assert!(matches!(a.create_entity(&other, 0, Some(&ae), [0.0; 2]), Err(Error::InvalidEntity)));
    a.remove_entity(&ae).unwrap();
    let replacement = a.create_entity(&aa, 12, None, [0.0; 2]).unwrap();
    assert_eq!(replacement.key.index, ae.key.index);
    assert_ne!(replacement.key.generation, ae.key.generation);
    assert_eq!(a.entity(&ae), Err(Error::InvalidEntity));
    a.remove_arena(&aa).unwrap();
    let new_arena = a.create_arena().unwrap();
    assert_eq!(new_arena.key.index, aa.key.index);
    assert_eq!(a.entity(&replacement), Err(Error::InvalidArena));
    a.clear();
    let fresh = a.create_arena().unwrap();
    assert_eq!(fresh.key.index, aa.key.index);
    assert!(matches!(a.arena(&new_arena), Err(Error::InvalidArena)));
    assert_eq!(b.entity(&be).unwrap().ordinal, 11);
}

#[test]
fn native_reference_value_cannot_be_serialized() {
    let value =
        prometeu_bytecode::Value::NativeRef(prometeu_bytecode::NativeRef::issue(1, 2).unwrap());
    assert!(serde_json::to_string(&value).is_err());
}

#[test]
fn native_tickets_are_session_scoped_and_kind_checked() {
    let mut first = SceneArenaStore::new(limits(1, 2, 2));
    let mut second = SceneArenaStore::new(limits(1, 2, 2));
    let a = first.open_native().unwrap();
    let b = second.open_native().unwrap();
    assert_eq!(a.token(), b.token());
    assert!(matches!(first.native_object(b), Err(Error::InvalidArena)));
    let entity = first.create_entity_native(a, 1, None, [1.0, 2.0]).unwrap();
    first.set_position_native(entity, [3.0, 4.0]).unwrap();
    assert_eq!(first.read_position_native(entity), Ok([3.0, 4.0]));
    let renderer = native_renderer(&mut first, entity);
    first.set_sprite_native(renderer, Some(sprite())).unwrap();
    let result = first.query_native(a).unwrap();
    assert_eq!(first.count_sprites_native(result, 1), Ok(1));
    first.set_position_native(entity, [5.0, 6.0]).unwrap();
    assert_eq!(first.count_sprites_native(result, 1), Err(Error::StaleResult));
    first.release_result_native(result).unwrap();
    assert!(first.count_sprites_native(result, 1).is_err());
    assert!(matches!(
        first.create_entity_native(entity, 2, None, [0.0; 2]),
        Err(Error::InvalidArena)
    ));
    assert!(matches!(
        first.create_entity_native(a, 2, Some(b), [0.0; 2]),
        Err(Error::InvalidArena)
    ));
    let forged = NativeRef::issue(123456, a.token()).unwrap();
    assert!(first.native_object(forged).is_err());
    first.close_native(a).unwrap();
    assert!(first.native_object(a).is_err());
    assert!(first.read_position_native(entity).is_err());
    let another = first.open_native().unwrap();
    assert_ne!(another.token(), a.token());
    first.clear();
    assert!(first.native_object(a).is_err());
    assert!(matches!(second.native_object(b), Ok(NativeObject::Arena(_))));
}

#[test]
fn native_serial_exhaustion_and_reuse_never_revive_a_reference() {
    let mut store = SceneArenaStore::new(limits(1, 2, 2));
    let arena = store.open_native().unwrap();
    let first = store.create_entity_native(arena, 1, None, [0.0; 2]).unwrap();
    store.close_native(arena).unwrap();
    let replacement = store.open_native().unwrap();
    let next = store.create_entity_native(replacement, 1, None, [0.0; 2]).unwrap();
    assert_ne!(first, next);
    assert!(store.read_position_native(first).is_err());
    store.next_ticket = (1_u64 << 44) - 1;
    assert!(store.create_entity_native(replacement, 2, None, [0.0; 2]).is_ok());
    assert!(matches!(store.query_native(replacement), Err(Error::Capacity)));
    assert_eq!(store.read_position_native(next), Ok([0.0; 2]));
}

#[test]
fn generation_exhaustion_retires_slots_without_revival() {
    let mut store = SceneArenaStore::new(limits(2, 2, 2));
    let mut arena = store.create_arena().unwrap();
    store.arenas[arena.key.index].generation = u64::MAX;
    arena.key.generation = u64::MAX;
    let mut entity = store.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
    store.arenas[arena.key.index].value.as_mut().unwrap().entities[entity.key.index].generation =
        u64::MAX;
    entity.key.generation = u64::MAX;
    store.remove_entity(&entity).unwrap();
    let another = store.create_entity(&arena, 2, None, [0.0; 2]).unwrap();
    assert_ne!(another.key.index, entity.key.index);
    assert_eq!(store.entity(&entity), Err(Error::InvalidEntity));
    store.remove_arena(&arena).unwrap();
    let next = store.create_arena().unwrap();
    assert_ne!(next.key.index, arena.key.index);
    assert!(matches!(store.arena(&arena), Err(Error::InvalidArena)));
}

#[test]
fn quotas_are_bounded_and_failures_leave_state_unchanged() {
    let mut zero = SceneArenaStore::new(limits(0, 0, 0));
    assert!(matches!(zero.create_arena(), Err(Error::Capacity)));
    let mut store = SceneArenaStore::new(limits(2, 2, 2));
    let a = store.create_arena().unwrap();
    let b = store.create_arena().unwrap();
    assert!(matches!(store.create_arena(), Err(Error::Capacity)));
    let first = store.create_entity(&a, 1, None, [1.0, 2.0]).unwrap();
    let second = store.create_entity(&a, 2, Some(&first), [3.0, 4.0]).unwrap();
    let snapshot = store.entity(&second).unwrap().clone();
    assert!(matches!(store.create_entity(&b, 3, None, [0.0; 2]), Err(Error::Capacity)));
    assert!(matches!(store.create_entity(&a, 3, None, [0.0; 2]), Err(Error::Capacity)));
    assert_eq!(store.remove_entity(&first), Err(Error::HasChildren));
    assert_eq!(store.entity(&second).unwrap(), &snapshot);
    store.remove_entity(&second).unwrap();
    // Reusing an allocated slot is permitted even at the total slot limit.
    let again = store.create_entity(&a, 4, None, [5.0, 6.0]).unwrap();
    assert_eq!(again.key.index, second.key.index);
    assert!(matches!(store.create_entity(&b, 5, None, [0.0; 2]), Err(Error::Capacity)));
    store.remove_arena(&a).unwrap();
    assert!(store.create_entity(&b, 5, None, [0.0; 2]).is_ok());
    let mut no_entities = SceneArenaStore::new(limits(1, 0, 0));
    let a = no_entities.create_arena().unwrap();
    assert!(matches!(no_entities.create_entity(&a, 1, None, [0.0; 2]), Err(Error::Capacity)));
}

#[test]
fn vm_memory_ledger_charges_capacity_and_refunds_on_clear() {
    use prometeu_vm::resource_budget::{RuntimeLimits, RuntimeResource};
    let quota = (std::mem::size_of::<Slot<Arena>>() + std::mem::size_of::<(u32, Key)>()) as u64;
    let configured =
        RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, quota).unwrap();
    let budget = RuntimeBudget::new(configured);
    let mut store = SceneArenaStore::with_budget(limits(1, 2, 2), budget.clone());
    let arena = store.create_arena().unwrap();
    assert!(matches!(
        store.create_entity(&arena, 1, None, [0.0; 2]),
        Err(Error::Resource(ResourceFailure {
            reason: prometeu_vm::resource_budget::ResourceReason::Limit,
            ..
        }))
    ));
    assert_eq!(store.arena(&arena).unwrap().live_entities, 0);
    assert!(store.arena(&arena).unwrap().ordinals.is_empty());
    assert!(budget.used(RuntimeResource::AuxiliaryBytes) <= quota);
    assert!(budget.used(RuntimeResource::AuxiliaryBytes) > 0);
    store.clear();
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), 0);
}

#[test]
fn runtime_reset_refunds_old_vm_ledger() {
    use prometeu_vm::resource_budget::RuntimeResource;
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut vm = VirtualMachine::default();
    runtime.reset(&mut vm);
    let ledger = vm.session_resource_budget();
    let arena = runtime.scene_arena.create_arena().unwrap();
    let entity = runtime.scene_arena.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
    let entity_renderer = renderer_for(&mut runtime.scene_arena, &entity);
    runtime.scene_arena.set_sprite(&entity_renderer, Some(sprite())).unwrap();
    let query = runtime.scene_arena.query_with_sprite(&arena).unwrap();
    assert_eq!(runtime.scene_arena.count_sprites_in_bank(&query, 1), Ok(1));
    assert!(ledger.used(RuntimeResource::AuxiliaryBytes) > 0);
    runtime.reset(&mut vm);
    assert_eq!(ledger.used(RuntimeResource::AuxiliaryBytes), 0);
    assert_eq!(runtime.scene_arena.count_sprites_in_bank(&query, 1), Err(Error::InvalidArena));
}

#[test]
fn query_allocation_failure_keeps_previous_result_and_accounting() {
    use prometeu_vm::resource_budget::{RuntimeLimits, RuntimeResource};
    fn setup(budget: RuntimeBudget) -> (SceneArenaStore, ArenaHandle, EntityHandle, ResultHandle) {
        let mut store = SceneArenaStore::with_budget(limits(1, 2, 2), budget);
        let arena = store.create_arena().unwrap();
        let entity = store.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
        let entity_renderer = renderer_for(&mut store, &entity);
        store.set_sprite(&entity_renderer, Some(sprite())).unwrap();
        let result = store.query_with_sprite(&arena).unwrap();
        (store, arena, entity, result)
    }
    let measure = RuntimeBudget::default();
    let (measured_store, _, _, _) = setup(measure.clone());
    let initial = measure.used(RuntimeResource::AuxiliaryBytes);
    drop(measured_store);
    let limit = initial;
    let configured =
        RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, limit).unwrap();
    let budget = RuntimeBudget::new(configured);
    let (mut store, arena, _, result) = setup(budget.clone());
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), initial);
    assert!(matches!(store.query_with_sprite(&arena), Err(Error::Resource(_))));
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), initial);
    assert_eq!(store.count_sprites_in_bank(&result, 1), Ok(1));
    store.release_result(&result).unwrap();
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), initial);
    store.clear();
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), 0);
}

#[test]
fn hierarchy_and_components_update_atomically() {
    let mut store = SceneArenaStore::new(limits(2, 4, 8));
    let a = store.create_arena().unwrap();
    let b = store.create_arena().unwrap();
    let root = store.create_entity(&a, 4, None, [1.0, -0.0]).unwrap();
    let child = store.create_entity(&a, 5, Some(&root), [2.0, 3.0]).unwrap();
    let leaf = store.create_entity(&a, 6, Some(&child), [4.0, 5.0]).unwrap();
    let outsider = store.create_entity(&b, 7, None, [0.0; 2]).unwrap();
    assert_eq!(store.set_parent(&root, Some(&leaf)), Err(Error::Cycle));
    assert_eq!(store.set_parent(&root, Some(&root)), Err(Error::Cycle));
    assert_eq!(store.set_parent(&child, Some(&outsider)), Err(Error::InvalidEntity));
    assert_eq!(store.entity(&child).unwrap().parent, Some(root.key));
    store.set_position(&child, [-3.5, 6.25]).unwrap();
    let child_renderer = renderer_for(&mut store, &child);
    store.set_sprite(&child_renderer, Some(sprite())).unwrap();
    let alias = child.clone();
    assert_eq!(store.entity(&alias).unwrap().transform.local_position, [-3.5, 6.25]);
    assert_eq!(
        SceneArenaStore::sprite_in(store.arena(&a).unwrap(), child_renderer.key).unwrap(),
        Some(sprite())
    );
    store.set_sprite(&child_renderer, None).unwrap();
    assert_eq!(
        SceneArenaStore::sprite_in(store.arena(&a).unwrap(), child_renderer.key).unwrap(),
        None
    );
    store.set_parent(&child, None).unwrap();
    store.remove_entity(&root).unwrap();
    assert_eq!(store.set_position(&root, [9.0; 2]), Err(Error::InvalidEntity));
    assert_eq!(store.entity(&leaf).unwrap().parent, Some(child.key));
}

#[test]
fn authored_ordinals_are_unique_per_arena_and_reusable_after_removal() {
    let mut store = SceneArenaStore::new(limits(2, 4, 8));
    let a = store.create_arena().unwrap();
    let b = store.create_arena().unwrap();
    let original = store.create_entity(&a, 42, None, [1.0, 2.0]).unwrap();
    assert!(matches!(store.create_entity(&a, 42, None, [9.0; 2]), Err(Error::DuplicateOrdinal)));
    assert_eq!(store.entity(&original).unwrap().transform.local_position, [1.0, 2.0]);
    assert_eq!(store.arena(&a).unwrap().live_entities, 1);
    assert!(store.create_entity(&b, 42, None, [0.0; 2]).is_ok());
    store.remove_entity(&original).unwrap();
    let replacement = store.create_entity(&a, 42, None, [3.0, 4.0]).unwrap();
    assert_eq!(replacement.key.index, original.key.index);
    assert_ne!(replacement.key.generation, original.key.generation);
}

#[test]
fn dense_authored_load_reaches_configured_capacity() {
    let mut store = SceneArenaStore::new(limits(1, 4096, 4096));
    let arena = store.create_arena().unwrap();
    for ordinal in 0..4096 {
        store.create_entity(&arena, ordinal, None, [ordinal as f64, 0.0]).unwrap();
    }
    assert_eq!(store.arena(&arena).unwrap().live_entities, 4096);
    assert!(matches!(store.create_entity(&arena, 4096, None, [0.0; 2]), Err(Error::Capacity)));
}

#[test]
fn resident_query_is_ordered_bounded_and_invalidated_before_consumption() {
    let mut store = SceneArenaStore::new(limits(2, 4, 8));
    let arena = store.create_arena().unwrap();
    let late = store.create_entity(&arena, 9, None, [0.0; 2]).unwrap();
    let early = store.create_entity(&arena, 2, None, [0.0; 2]).unwrap();
    let ignored = store.create_entity(&arena, 5, None, [0.0; 2]).unwrap();
    let late_renderer = renderer_for(&mut store, &late);
    store.set_sprite(&late_renderer, Some(sprite())).unwrap();
    let early_renderer = renderer_for(&mut store, &early);
    store.set_sprite(&early_renderer, Some(sprite())).unwrap();
    let query = store.query_with_sprite(&arena).unwrap();
    assert_eq!(
        store.arena(&arena).unwrap().ordinals.as_slice(),
        &[(2, early.key), (5, ignored.key), (9, late.key)]
    );
    assert_eq!(store.count_sprites_in_bank(&query, 1), Ok(2));
    assert_eq!(store.count_sprites_in_bank(&query, 99), Ok(0));
    let second = store.query_with_sprite(&arena).unwrap();
    assert!(matches!(store.query_with_sprite(&arena), Err(Error::Capacity)));
    store.set_position(&ignored, [1.0, 0.0]).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query, 1), Err(Error::StaleResult));
    assert_eq!(store.count_sprites_in_bank(&second, 1), Err(Error::StaleResult));
    store.release_result(&query).unwrap();
    let fresh = store.query_with_sprite(&arena).unwrap();
    assert_eq!(fresh.key.index, query.key.index);
    assert_ne!(fresh.key.generation, query.key.generation);
    assert_eq!(store.count_sprites_in_bank(&query, 1), Err(Error::InvalidResult));
    store.remove_arena(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&fresh, 1), Err(Error::InvalidArena));
}

#[test]
fn empty_query_allocates_no_key_storage_and_exhausted_result_slot_is_retired() {
    let mut store = SceneArenaStore::new(limits(1, 4, 4));
    let arena = store.create_arena().unwrap();
    store.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
    let mut empty = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&empty, 1), Ok(0));
    store.arenas[arena.key.index].value.as_mut().unwrap().results[empty.key.index].generation =
        u64::MAX;
    empty.key.generation = u64::MAX;
    store.release_result(&empty).unwrap();
    let next = store.query_with_sprite(&arena).unwrap();
    assert_ne!(next.key.index, empty.key.index);
    assert_eq!(store.count_sprites_in_bank(&empty, 1), Err(Error::InvalidResult));
}

#[test]
fn runtime_reset_invalidates_handles_and_keeps_other_runtime_isolated() {
    let mut first = VirtualMachineRuntime::new(None);
    let mut second = VirtualMachineRuntime::new(None);
    let a = first.scene_arena.create_arena().unwrap();
    let b = second.scene_arena.create_arena().unwrap();
    let entity = first.scene_arena.create_entity(&a, 1, None, [2.0; 2]).unwrap();
    let other = second.scene_arena.create_entity(&b, 2, None, [3.0; 2]).unwrap();
    first.paused = true;
    first.logical_frame_index = 100;
    assert_eq!(first.scene_arena.entity(&entity).unwrap().ordinal, 1);
    first.reset(&mut VirtualMachine::default());
    assert!(matches!(first.scene_arena.entity(&entity), Err(Error::InvalidArena)));
    assert_eq!(second.scene_arena.entity(&other).unwrap().ordinal, 2);
    let new_a = first.scene_arena.create_arena().unwrap();
    assert_eq!(new_a.key.index, a.key.index);
    assert!(matches!(first.scene_arena.arena(&a), Err(Error::InvalidArena)));
}

#[test]
fn failed_initialization_invalidates_previous_session() {
    let mut runtime = VirtualMachineRuntime::new(None);
    let arena = runtime.scene_arena.create_arena().unwrap();
    let entity = runtime.scene_arena.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
    let cartridge = Cartridge {
        identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
            .parse()
            .unwrap(),
        memcard_slots: None,
        app_id: "00000000-0000-4000-8000-00000000002a".parse().unwrap(),
        title: "invalid".into(),
        app_version: "1".into(),
        app_mode: prometeu_hal::app_mode::AppMode::Game,
        capabilities: 0,
        program: vec![0],
        assets: AssetsPayloadSource::empty(),
        asset_table: vec![],
        preload: vec![],
    };
    assert!(
        runtime
            .initialize_vm(&mut LogService::new(4096), &mut VirtualMachine::default(), &cartridge)
            .is_err()
    );
    assert!(matches!(runtime.scene_arena.entity(&entity), Err(Error::InvalidArena)));
    assert!(runtime.scene_arena.create_arena().is_ok());
}

#[test]
fn paused_tick_and_completed_frame_keep_session_state() {
    use crate::fs::{FsState, VirtualFS};
    use crate::services::memcard::MemcardService;
    use prometeu_bytecode::assembler::assemble;
    use prometeu_bytecode::registry::FunctionDecl;
    use prometeu_drivers::TestPlatform;
    use prometeu_hal::InputSignals;
    use prometeu_test_support::program::{TestProgram, int64_signature};
    use std::collections::HashMap;

    let code = assemble("FRAME_SYNC\nHALT").unwrap();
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
        syscalls: vec![],
    }
    .serialize();
    let cartridge = Cartridge {
        identity_sha256: "0000000000000000000000000000000000000000000000000000000000000000"
            .parse()
            .unwrap(),
        memcard_slots: None,
        app_id: "00000000-0000-4000-8000-00000000002a".parse().unwrap(),
        title: "frame".into(),
        app_version: "1".into(),
        app_mode: prometeu_hal::app_mode::AppMode::Game,
        capabilities: 0,
        program,
        assets: AssetsPayloadSource::empty(),
        asset_table: vec![],
        preload: vec![],
    };
    let mut runtime = VirtualMachineRuntime::new(None);
    let mut vm = VirtualMachine::default();
    let mut log = LogService::new(4096);
    runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
    let arena = runtime.scene_arena.create_arena().unwrap();
    let entity = runtime.scene_arena.create_entity(&arena, 1, None, [7.0, 8.0]).unwrap();
    let pending = runtime.scene_arena.begin_managed_native().unwrap();
    let pending_entity =
        runtime.scene_arena.create_entity_native(pending, 0, None, [3.0, 4.0]).unwrap();
    let mut fs = VirtualFS::new();
    let mut fs_state = FsState::Unmounted;
    let mut memcard = MemcardService::new();
    let mut open_files = HashMap::new();
    let mut next_handle = 1;
    let mut platform = TestPlatform::new();
    let signals = InputSignals::default();
    vm.insert_breakpoint(0);
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut open_files,
                &mut next_handle,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    assert!(runtime.paused);
    assert_eq!(runtime.scene_arena.read_position_native(pending_entity).unwrap(), [3.0, 4.0]);
    vm.remove_breakpoint(0);
    runtime.scene_arena.frame_work = 7;
    runtime.paused = true;
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut open_files,
                &mut next_handle,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    assert_eq!(runtime.scene_arena.entity(&entity).unwrap().transform.local_position, [7.0, 8.0]);
    assert_eq!(runtime.scene_arena.read_position_native(pending_entity).unwrap(), [3.0, 4.0]);
    assert_eq!(runtime.scene_arena.frame_work, 7);
    runtime.paused = false;
    assert!(
        runtime
            .tick(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut open_files,
                &mut next_handle,
                &mut vm,
                &signals,
                &mut platform
            )
            .is_none()
    );
    assert_eq!(runtime.atomic_telemetry.snapshot().completed_logical_frames, 1);
    assert_eq!(runtime.atomic_telemetry.snapshot().scene_structural_ops, 7);
    assert!(runtime.atomic_telemetry.snapshot().scene_resident_capacity_bytes > 0);
    assert_eq!(runtime.scene_arena.frame_work, 0);
    assert_eq!(runtime.scene_arena.entity(&entity).unwrap().transform.local_position, [7.0, 8.0]);
    assert_eq!(runtime.scene_arena.read_position_native(pending_entity).unwrap(), [3.0, 4.0]);

    runtime.initialize_vm(&mut log, &mut vm, &cartridge).unwrap();
    runtime.scene_arena.frame_work = 3;
    assert!(
        runtime
            .debug_step_instruction(
                &mut log,
                &mut fs,
                &mut fs_state,
                &mut memcard,
                &mut open_files,
                &mut next_handle,
                &mut vm,
                &mut platform,
            )
            .is_none()
    );
    assert_eq!(runtime.scene_arena.frame_work, 0);
    assert!(!runtime.logical_frame_active);
}
#[test]
fn native_work_counters_are_independent_between_periods() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    store.frame_work = 0;
    assert!(store.create_entity_native(arena, 1, None, [0.0, 0.0]).is_ok());
    assert_eq!(store.frame_work, 1);
    store.select_lifecycle_work(true);
    let entity = store.create_entity_native(arena, 0, None, [1.0, 2.0]).unwrap();
    assert_eq!(store.read_position_native(entity).unwrap(), [1.0, 2.0]);
    let renderer = native_renderer(&mut store, entity);
    store.set_sprite_native(renderer, Some(sprite())).unwrap();
    let result = store.query_native(arena).unwrap();
    assert_eq!(store.count_sprites_native(result, 1), Ok(1));
    assert_eq!(store.count_sprites_native(result, 1), Ok(1));
    assert_eq!(store.lifecycle_visits, 2);
    store.set_position_native(entity, [5.0, 6.0]).unwrap();
    assert_eq!(store.read_position_native(entity), Ok([5.0, 6.0]));
    store.select_lifecycle_work(false);
    assert_eq!(store.frame_work, 1);
    store.finish_frame_work();
    assert!(store.create_entity_native(arena, 2, None, [3.0, 4.0]).is_ok());
    store.finish_lifecycle_work();
    assert_eq!(store.lifecycle_work, 0);
}

#[test]
fn native_insertion_accepts_384_and_512_in_both_orders() {
    for count in [384_u32, 512] {
        for descending in [false, true] {
            let mut store = SceneArenaStore::default();
            let arena = store.open_native().unwrap();
            let start = std::time::Instant::now();
            for index in 0..count {
                let ordinal = if descending { count - index - 1 } else { index };
                store.create_entity_native(arena, ordinal, None, [0.0, 0.0]).unwrap();
            }
            eprintln!(
                "count={count} descending={descending} elapsed_us={} operations={}",
                start.elapsed().as_micros(),
                store.frame_work
            );
        }
    }
}

#[test]
fn reverse_insertions_into_near_full_arena_are_observable() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    let handle = match store.native_object(arena).unwrap() {
        NativeObject::Arena(handle) => handle,
        _ => unreachable!(),
    };
    for ordinal in 1024..4096 {
        store.create_entity(&handle, ordinal, None, [0.0, 0.0]).unwrap();
    }
    store.finish_frame_work();
    let start = std::time::Instant::now();
    for ordinal in (0..1024).rev() {
        store.create_entity_native(arena, ordinal, None, [0.0, 0.0]).unwrap();
    }
    eprintln!("1024 reverse inserts into 3072 entities: {} us", start.elapsed().as_micros());
    assert_eq!(store.frame_work, 1024);
    assert!(store.close_native(arena).is_ok());
}

#[test]
fn repeated_native_query_work_is_observable_for_capacity_cases() {
    for count in [384_u32, 512, 4096] {
        let mut store = SceneArenaStore::default();
        let arena = store.open_native().unwrap();
        for ordinal in 0..count {
            let entity = store.create_entity_native(arena, ordinal, None, [0.0, 0.0]).unwrap();
            let renderer = native_renderer(&mut store, entity);
            store.set_sprite_native(renderer, Some(sprite())).unwrap();
        }
        let result = store.query_native(arena).unwrap();
        store.finish_frame_work();
        let start = std::time::Instant::now();
        for _ in 0..128 {
            assert_eq!(store.count_sprites_native(result, 1), Ok(count as usize));
        }
        eprintln!(
            "128 native scans, entities={count}, elapsed_us={}, visits={}",
            start.elapsed().as_micros(),
            store.frame_visits
        );
        assert_eq!(store.frame_visits, 128);
    }
}

#[test]
fn sprite_bank_index_tracks_replace_remove_and_stale_query() {
    fn check(store: &SceneArenaStore, arena: &ArenaHandle, query: &ResultHandle) {
        for bank in [-4, 1, 7] {
            let expected = store
                .arena(arena)
                .unwrap()
                .renderers
                .iter()
                .filter(|slot| {
                    slot.value
                        .as_ref()
                        .and_then(|renderer| renderer.sprite.as_ref())
                        .is_some_and(|sprite| sprite.bank == bank)
                })
                .count();
            assert_eq!(store.count_sprites_in_bank(query, bank), Ok(expected));
        }
    }
    let mut store = SceneArenaStore::default();
    let arena = store.create_arena().unwrap();
    let a = store.create_entity(&arena, 0, None, [0.0; 2]).unwrap();
    let b = store.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
    let first = sprite();
    let mut second = first.clone();
    second.bank = -4;
    let a_renderer = renderer_for(&mut store, &a);
    store.set_sprite(&a_renderer, Some(first.clone())).unwrap();
    let b_renderer = renderer_for(&mut store, &b);
    store.set_sprite(&b_renderer, Some(second.clone())).unwrap();
    let query = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query, 1), Ok(1));
    assert_eq!(store.count_sprites_in_bank(&query, -4), Ok(1));
    check(&store, &arena, &query);
    store.set_sprite(&a_renderer, Some(second)).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query, 1), Err(Error::StaleResult));
    let query2 = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query2, 1), Ok(0));
    assert_eq!(store.count_sprites_in_bank(&query2, -4), Ok(2));
    check(&store, &arena, &query2);
    store
        .release_renderer_native(
            store
                .make_reference(
                    0,
                    b_renderer.arena.key.index,
                    b_renderer.key.index,
                    store.arena(&b_renderer.arena).unwrap().renderers[b_renderer.key.index].serial,
                )
                .unwrap(),
        )
        .unwrap();
    store.remove_entity(&b).unwrap();
    let query3 = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query3, -4), Ok(1));
    check(&store, &arena, &query3);
    store.set_sprite(&a_renderer, None).unwrap();
    let query4 = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&query4, -4), Ok(0));
    check(&store, &arena, &query4);
}

#[test]
fn sprite_bank_allocation_failure_keeps_entity_and_query_unchanged() {
    use prometeu_vm::resource_budget::{RuntimeLimits, RuntimeResource};
    fn setup(budget: RuntimeBudget) -> (SceneArenaStore, RendererHandle, ResultHandle) {
        let mut store = SceneArenaStore::with_budget(limits(1, 2, 2), budget);
        let arena = store.create_arena().unwrap();
        let entity = store.create_entity(&arena, 0, None, [0.0; 2]).unwrap();
        let entity_renderer = renderer_for(&mut store, &entity);
        let result = store.query_with_sprite(&arena).unwrap();
        (store, entity_renderer, result)
    }
    let measured = RuntimeBudget::default();
    let (store, _, _) = setup(measured.clone());
    let used = measured.used(RuntimeResource::AuxiliaryBytes);
    drop(store);
    let budget = RuntimeBudget::new(
        RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, used).unwrap(),
    );
    let (mut store, entity_renderer, query) = setup(budget.clone());
    assert!(matches!(store.set_sprite(&entity_renderer, Some(sprite())), Err(Error::Resource(_))));
    assert_eq!(
        SceneArenaStore::sprite_in(
            store.arena(&entity_renderer.arena).unwrap(),
            entity_renderer.key
        )
        .unwrap(),
        None
    );
    assert_eq!(store.count_sprites_in_bank(&query, 1), Ok(0));
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), used);
}

#[test]
fn singleton_bank_replacement_needs_no_growth_in_either_direction() {
    use prometeu_vm::resource_budget::{RuntimeLimits, RuntimeResource};
    fn setup(
        budget: RuntimeBudget,
    ) -> (SceneArenaStore, ArenaHandle, RendererHandle, ResultHandle) {
        let mut store = SceneArenaStore::with_budget(limits(1, 2, 2), budget);
        let arena = store.create_arena().unwrap();
        let a = store.create_entity(&arena, 0, None, [0.0; 2]).unwrap();
        let b = store.create_entity(&arena, 1, None, [0.0; 2]).unwrap();
        let mut first = sprite();
        first.bank = 1;
        let mut second = sprite();
        second.bank = 3;
        let a_renderer = renderer_for(&mut store, &a);
        store.set_sprite(&a_renderer, Some(first)).unwrap();
        let b_renderer = renderer_for(&mut store, &b);
        store.set_sprite(&b_renderer, Some(second)).unwrap();
        let query = store.query_with_sprite(&arena).unwrap();
        (store, arena, a_renderer, query)
    }
    let measured = RuntimeBudget::default();
    let (store, _, _, _) = setup(measured.clone());
    let used = measured.used(RuntimeResource::AuxiliaryBytes);
    drop(store);
    let limits = RuntimeLimits::default()
        .lowered(RuntimeResource::AuxiliaryBytes, used)
        .unwrap()
        .lowered(RuntimeResource::TemporaryBytes, 1024)
        .unwrap();
    let budget = RuntimeBudget::new(limits);
    let (mut store, arena, a_renderer, old_query) = setup(budget.clone());
    let _all_temporary = budget.reserve(RuntimeResource::TemporaryBytes, 1024).unwrap();
    let mut visual = sprite();
    visual.bank = 5;
    store.set_sprite(&a_renderer, Some(visual.clone())).unwrap();
    assert_eq!(store.count_sprites_in_bank(&old_query, 1), Err(Error::StaleResult));
    visual.bank = -5;
    store.set_sprite(&a_renderer, Some(visual.clone())).unwrap();
    store.set_sprite(&a_renderer, Some(visual)).unwrap();
    assert_eq!(&store.arena(&arena).unwrap().sprite_banks[..], &[(-5, 1), (3, 1)]);
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), used);
}

#[test]
fn distinct_bank_churn_is_observable_at_full_capacity() {
    let mut store = SceneArenaStore::default();
    let arena = store.create_arena().unwrap();
    let mut handles = Vec::new();
    for ordinal in 0..4096 {
        let entity = store.create_entity(&arena, ordinal, None, [0.0; 2]).unwrap();
        let mut visual = sprite();
        visual.bank = ordinal as i32;
        let entity_renderer = renderer_for(&mut store, &entity);
        store.set_sprite(&entity_renderer, Some(visual)).unwrap();
        handles.push(entity_renderer);
    }
    let start = std::time::Instant::now();
    for (index, entity) in handles.iter().take(512).enumerate() {
        let mut visual = sprite();
        visual.bank = -(index as i32) - 1;
        store.set_sprite(entity, Some(visual)).unwrap();
    }
    eprintln!("512 distinct-bank changes at 4096 entities: {} us", start.elapsed().as_micros());
    let result = store.query_with_sprite(&arena).unwrap();
    assert_eq!(store.count_sprites_in_bank(&result, -512), Ok(1));
    assert_eq!(store.count_sprites_in_bank(&result, 511), Ok(0));
    assert_eq!(store.count_sprites_in_bank(&result, 512), Ok(1));
}

#[test]
fn repeated_extreme_bank_mutation_at_full_capacity() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    let mut first = None;
    for ordinal in 0..4096 {
        let entity = store.create_entity_native(arena, ordinal, None, [0.0; 2]).unwrap();
        let mut visual = sprite();
        visual.bank = ordinal as i32;
        let renderer = native_renderer(&mut store, entity);
        store.set_sprite_native(renderer, Some(visual)).unwrap();
        if first.is_none() {
            first = Some(renderer);
        }
    }
    let entity = first.unwrap();
    let start = std::time::Instant::now();
    for index in 0..4096 {
        let mut visual = sprite();
        visual.bank = if index % 2 == 0 { -1 } else { 4096 };
        store.set_sprite_native(entity, Some(visual)).unwrap();
    }
    eprintln!("4096 extreme bank changes among 4096 banks: {} us", start.elapsed().as_micros());
    let result = store.query_native(arena).unwrap();
    assert_eq!(store.count_sprites_native(result, 4096), Ok(1));
    assert_eq!(store.count_sprites_native(result, 0), Ok(0));
}

#[test]
fn loading_epoch_only_advances_at_frame_boundary() {
    let mut store = SceneArenaStore::default();
    assert_eq!(store.loading_epoch(), 0);
    store.select_lifecycle_work(true);
    assert_eq!(store.loading_epoch(), -1);
    store.finish_lifecycle_work();
    store.select_lifecycle_work(false);
    assert_eq!(store.loading_epoch(), 0);
    store.finish_frame_work();
    assert_eq!(store.loading_epoch(), 1);
    store.clear();
    assert_eq!(store.loading_epoch(), 0);
}

#[test]
fn resident_world_position_folds_child_to_root_with_vm_numeric_semantics() {
    let mut store = SceneArenaStore::new(limits(1, 8, 8));
    let arena = store.open_native().unwrap();
    let root = store.create_entity_native(arena, 0, None, [-9007199254740992.0, 10.0]).unwrap();
    let parent =
        store.create_entity_native(arena, 1, Some(root), [9007199254740992.0, 20.0]).unwrap();
    let child = store.create_entity_native(arena, 2, Some(parent), [1.0, 3.0]).unwrap();
    let renderer = native_renderer(&mut store, child);
    store.initialize_sprite_renderer(child, renderer, 0, 0, 0).unwrap();
    store.entity_set_active(child, true).unwrap();
    let mut position = None;
    store
        .resident_visit(arena, |p, _| {
            position = Some(p);
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    assert_eq!(position, Some([0.0, 33.0]));
    assert_eq!(store.world_position_native(root).unwrap(), [-9007199254740992.0, 10.0]);
    assert_eq!(store.world_position_native(child).unwrap(), position.unwrap());
    store.set_position_native(parent, [5.0, 7.0]).unwrap();
    assert_eq!(store.read_position_native(child).unwrap(), [1.0, 3.0]);
    let changed = store.world_position_native(child).unwrap();
    assert_eq!(changed, [-9007199254740986.0, 20.0]);
    store
        .resident_visit(arena, |p, _| {
            assert_eq!(p, changed);
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    store.set_position_native(parent, [f64::MAX, 0.0]).unwrap();
    store.set_position_native(child, [f64::MAX, 0.0]).unwrap();
    assert!(
        matches!(store.world_position_native(child), Err(Error::Numeric(error)) if error.code == prometeu_bytecode::TRAP_NUMERIC_RANGE)
    );
    assert!(
        matches!(store.resident_visit(arena, |_, _| Ok::<_, ()>(())), Err(Error::Numeric(error)) if error.code == prometeu_bytecode::TRAP_NUMERIC_RANGE)
    );
    store.close_native(arena).unwrap();
    assert!(store.world_position_native(child).is_err());
}

#[test]
fn native_residency_tracks_order_snapshot_and_generation() {
    let mut store = SceneArenaStore::new(limits(2, 8, 16));
    let arena = store.open_native().unwrap();
    let first = store.create_entity_native(arena, 0, None, [1.0, 2.0]).unwrap();
    let second = store.create_entity_native(arena, 1, None, [3.0, 4.0]).unwrap();
    let first_renderer = native_renderer(&mut store, first);
    let second_renderer = native_renderer(&mut store, second);
    for (owner, renderer) in [(first, first_renderer), (second, second_renderer)] {
        store.initialize_sprite_renderer(owner, renderer, 0, 0, 0).unwrap();
        store.entity_set_active(owner, true).unwrap();
    }
    let visit = |store: &SceneArenaStore| {
        let mut positions = Vec::new();
        store
            .resident_visit(arena, |position, _| {
                positions.push(position);
                Ok::<_, ()>(())
            })
            .unwrap()
            .unwrap();
        positions
    };
    assert_eq!(visit(&store), vec![[1.0, 2.0], [3.0, 4.0]]);
    let parent = store.create_entity_native(arena, 2, None, [0.0, 0.0]).unwrap();
    let first_handle = store.native_entity(first).unwrap();
    let parent_handle = store.native_entity(parent).unwrap();
    assert_eq!(store.set_parent(&first_handle, Some(&parent_handle)), Ok(()));
    store.renderer_resident_snapshot(first_renderer, false).unwrap();
    assert_eq!(visit(&store), vec![[3.0, 4.0]]);
    store.renderer_resident_remove(second_renderer).unwrap();
    store.renderer_resident_snapshot(first_renderer, true).unwrap();
    store.release_renderer_native(second_renderer).unwrap();
    let second_renderer = native_renderer(&mut store, second);
    store.initialize_sprite_renderer(second, second_renderer, 0, 0, 0).unwrap();
    store.set_position_native(second, [8.0, 9.0]).unwrap();
    assert_eq!(visit(&store), vec![[1.0, 2.0], [8.0, 9.0]]);
    store.release_renderer_native(first_renderer).unwrap();
    let handle = store.native_entity(first).unwrap();
    store.remove_entity(&handle).unwrap();
    let replacement = store.create_entity_native(arena, 0, None, [5.0, 6.0]).unwrap();
    let replacement_renderer = native_renderer(&mut store, replacement);
    store.initialize_sprite_renderer(replacement, replacement_renderer, 0, 0, 0).unwrap();
    store.entity_set_active(replacement, true).unwrap();
    assert_ne!(first, replacement);
    assert!(store.world_position_native(first).is_err());
    assert_eq!(store.world_position_native(replacement).unwrap(), [5.0, 6.0]);
    assert!(store.renderer_resident_snapshot(first_renderer, false).is_err());
    assert_eq!(visit(&store), vec![[8.0, 9.0], [5.0, 6.0]]);
    store.close_native(arena).unwrap();
    assert!(store.resident_visit(arena, |_, _| Ok::<_, ()>(())).is_err());
}

#[test]
fn release_resident_renderer_removes_sprite_and_stale_handle_cannot_touch_reused_slot() {
    let mut store = SceneArenaStore::new(limits(1, 8, 8));
    let arena = store.open_native().unwrap();
    let owner = store.create_entity_native(arena, 0, None, [1.0, 2.0]).unwrap();
    let other = store.create_entity_native(arena, 1, None, [3.0, 4.0]).unwrap();
    let original = sprite();
    let renderer = store.create_renderer_native(owner, original.renderer_state()).unwrap();
    let other_renderer = store.create_renderer_native(other, original.renderer_state()).unwrap();
    store
        .initialize_sprite_renderer(
            owner,
            renderer,
            original.glyph,
            original.palette,
            original.bank,
        )
        .unwrap();
    store
        .initialize_sprite_renderer(
            other,
            other_renderer,
            original.glyph,
            original.palette,
            original.bank,
        )
        .unwrap();
    store.entity_set_active(owner, true).unwrap();
    store.entity_set_active(other, true).unwrap();
    let old_key = store.renderer_handle(renderer).unwrap().key;
    store.release_renderer_native(renderer).unwrap();
    assert!(store.read_sprite_native(renderer).is_err());
    let mut positions = Vec::new();
    store
        .resident_visit(arena, |position, _| {
            positions.push(position);
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    assert_eq!(positions, vec![[3.0, 4.0]]);
    let replacement = store.create_renderer_native(owner, original.renderer_state()).unwrap();
    let new_key = store.renderer_handle(replacement).unwrap().key;
    assert_eq!(old_key.index, new_key.index);
    assert_ne!(old_key.generation, new_key.generation);
    assert_ne!(renderer, replacement);
    store.initialize_sprite_renderer(owner, replacement, 7, 3, 2).unwrap();
    assert!(store.update_renderer_native(renderer, |state| state.priority = 99).is_err());
    assert!(store.release_renderer_native(renderer).is_err());
    let mut sprites = Vec::new();
    store
        .resident_visit(arena, |_, sprite| {
            sprites.push((sprite.glyph, sprite.palette, sprite.bank));
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    assert_eq!(sprites.last(), Some(&(7, 3, 2)));
    assert_eq!(store.renderer_state_native(other_renderer).unwrap(), original.renderer_state());
}

#[test]
fn resident_renderers_share_owner_but_have_independent_image_activation_and_release() {
    let mut store = SceneArenaStore::new(limits(1, 8, 8));
    let arena = store.open_native().unwrap();
    let parent = store.create_entity_native(arena, 0, None, [10.0, 20.0]).unwrap();
    let owner = store.create_entity_native(arena, 1, Some(parent), [1.0, 2.0]).unwrap();
    let state = sprite().renderer_state();
    let first = store.create_renderer_native(owner, state).unwrap();
    let second = store.create_renderer_native(owner, state).unwrap();
    store.initialize_sprite_renderer(owner, first, 3, 0, 0).unwrap();
    store.initialize_sprite_renderer(owner, second, 4, 1, 0).unwrap();
    store.entity_set_active(owner, true).unwrap();
    let collect = |store: &SceneArenaStore| {
        let mut values = Vec::new();
        store
            .resident_visit(arena, |position, sprite| {
                values.push((position, sprite.glyph, sprite.palette));
                Ok::<_, ()>(())
            })
            .unwrap()
            .unwrap();
        values
    };
    assert_eq!(collect(&store), vec![([11.0, 22.0], 3, 0), ([11.0, 22.0], 4, 1)]);
    store.set_position_native(parent, [20.0, 30.0]).unwrap();
    store.renderer_set_image(first, 9, 2, 0).unwrap();
    assert_eq!(collect(&store), vec![([21.0, 32.0], 9, 2), ([21.0, 32.0], 4, 1)]);
    store.entity_set_active(owner, false).unwrap();
    assert!(collect(&store).is_empty());
    store.entity_set_active(owner, true).unwrap();
    store.renderer_resident_snapshot(first, false).unwrap();
    assert_eq!(collect(&store), vec![([21.0, 32.0], 4, 1)]);
    store.renderer_resident_remove(first).unwrap();
    store.renderer_resident_snapshot(first, true).unwrap();
    assert_eq!(collect(&store), vec![([21.0, 32.0], 4, 1)]);
    store.release_renderer_native(first).unwrap();
    assert_eq!(collect(&store), vec![([21.0, 32.0], 4, 1)]);
    assert!(store.renderer_set_image(first, 1, 1, 0).is_err());
    store.resident_retire(owner).unwrap();
    assert!(collect(&store).is_empty());
}

#[test]
fn sprites_belong_to_independent_renderers() {
    let mut store = SceneArenaStore::new(limits(1, 8, 8));
    let arena = store.open_native().unwrap();
    let owner = store.create_entity_native(arena, 0, None, [1.0, 2.0]).unwrap();
    let first = native_renderer(&mut store, owner);
    let second = native_renderer(&mut store, owner);
    let original = sprite();
    store.set_sprite_native(first, Some(original.clone())).unwrap();
    store.set_sprite_native(second, Some(original.clone())).unwrap();
    let query = store.query_native(arena).unwrap();
    assert_eq!(store.count_sprites_native(query, original.bank), Ok(2));
    store.update_renderer_native(first, |state| state.pivot = [5.0, 6.0]).unwrap();
    assert_eq!(store.count_sprites_native(query, original.bank), Err(Error::StaleResult));
    assert_eq!(store.read_sprite_native(first).unwrap().unwrap().pivot, [5.0, 6.0]);
    assert_eq!(store.read_sprite_native(second).unwrap(), Some(original.clone()));
    let mut replacement = original.clone();
    replacement.bank = 7;
    replacement.offset = [9.0, -0.0];
    store.set_sprite_native(first, Some(replacement.clone())).unwrap();
    assert_eq!(store.renderer_state_native(first).unwrap(), replacement.renderer_state());
    store.release_renderer_native(first).unwrap();
    assert!(store.read_sprite_native(first).is_err());
    assert_eq!(store.read_sprite_native(second).unwrap(), Some(original));
    let result = store.query_native(arena).unwrap();
    assert_eq!(store.count_sprites_native(result, 7), Ok(0));
    assert_eq!(store.count_sprites_native(result, 1), Ok(1));
}

#[test]
fn native_renderer_lifetime_tracks_owner_and_independent_activation() {
    let mut store = SceneArenaStore::new(limits(1, 8, 8));
    let arena = store.open_native().unwrap();
    let parent = store.create_entity_native(arena, 0, None, [10.0, 20.0]).unwrap();
    let owner = store.create_entity_native(arena, 1, Some(parent), [1.0, 2.0]).unwrap();
    let state = sprite().renderer_state();
    let first = store.create_sprite_renderer_native(owner, state, 3, 0, 0).unwrap();
    let second = store.create_sprite_renderer_native(owner, state, 4, 1, 0).unwrap();
    let collect = |store: &SceneArenaStore| {
        let mut values = Vec::new();
        store
            .resident_visit(arena, |position, sprite| {
                values.push((position, sprite.glyph));
                Ok::<_, ()>(())
            })
            .unwrap()
            .unwrap();
        values
    };
    assert!(collect(&store).is_empty());
    store.entity_set_active(owner, true).unwrap();
    assert_eq!(collect(&store), vec![([11.0, 22.0], 3), ([11.0, 22.0], 4)]);
    store.renderer_resident_snapshot(first, false).unwrap();
    store.renderer_set_enabled(first, true).unwrap();
    assert!(!store.renderer_active(first).unwrap());
    assert_eq!(collect(&store), vec![([11.0, 22.0], 4)]);
    store.set_position_native(parent, [5.0, 7.0]).unwrap();
    store.renderer_set_image(second, 9, 2, 1).unwrap();
    assert_eq!(collect(&store), vec![([6.0, 9.0], 9)]);
    assert_eq!(store.release_entity_native(parent), Err(Error::HasChildren));
    store.resident_retire(owner).unwrap();
    assert!(collect(&store).is_empty());
    assert!(store.entity_set_active(owner, true).is_err());
    // Cleanup may wait across ticks; retiring must not invalidate component access.
    store.abort_provisional();
    assert_eq!(store.read_sprite_native(second).unwrap().unwrap().glyph, 9);
    store.release_entity_native(owner).unwrap();
    assert!(store.renderer_active(first).is_err());
    assert!(store.renderer_set_image(second, 5, 0, 0).is_err());
    let replacement = store.create_entity_native(arena, 1, Some(parent), [0.0, 0.0]).unwrap();
    let fresh = store.create_sprite_renderer_native(replacement, state, 8, 0, 0).unwrap();
    assert_ne!(first, fresh);
    assert!(store.renderer_resident_snapshot(first, true).is_err());
    store.entity_set_active(replacement, true).unwrap();
    assert_eq!(collect(&store), vec![([5.0, 7.0], 8)]);
}

#[test]
fn native_renderer_creation_failure_rolls_back_slot_and_order() {
    use prometeu_vm::resource_budget::{RuntimeLimits, RuntimeResource};
    fn setup(budget: RuntimeBudget) -> (SceneArenaStore, NativeRef, NativeRef) {
        let mut store = SceneArenaStore::with_budget(limits(1, 2, 2), budget);
        let arena = store.open_native().unwrap();
        let owner = store.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
        // Preallocate only the renderer slot and resident order; image bank allocation must fail.
        let temp = store.create_renderer_native(owner, sprite().renderer_state()).unwrap();
        let handle = store.renderer_handle(temp).unwrap();
        store.arena_mut(&handle.arena).unwrap().resident_order.reserve(1).unwrap();
        store.release_renderer_native(temp).unwrap();
        (store, arena, owner)
    }
    let measured = RuntimeBudget::default();
    let (store, _, _) = setup(measured.clone());
    let used = measured.used(RuntimeResource::AuxiliaryBytes);
    drop(store);
    let limits = RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, used).unwrap();
    let budget = RuntimeBudget::new(limits);
    let (mut store, arena, owner) = setup(budget.clone());
    assert!(matches!(
        store.create_sprite_renderer_native(owner, sprite().renderer_state(), 1, 0, 0),
        Err(Error::Resource(_))
    ));
    let handle = match store.native_object(arena).unwrap() {
        NativeObject::Arena(a) => a,
        _ => unreachable!(),
    };
    let arena = store.arena(&handle).unwrap();
    assert_eq!(arena.live_renderers, 0);
    assert!(arena.resident_order.is_empty());
    assert!(arena.sprite_banks.is_empty());
    assert_eq!(budget.used(RuntimeResource::AuxiliaryBytes), used);
    store.release_entity_native(owner).unwrap();
}

#[test]
fn activation_admission_is_isolated_and_publication_propagates() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    let root = store.create_entity_native(arena, 1, None, [0.0, 0.0]).unwrap();
    let child = store.create_entity_native(arena, 2, Some(root), [0.0, 0.0]).unwrap();
    let other = store.create_entity_native(arena, 3, None, [0.0, 0.0]).unwrap();
    store.entity_request_active(root, false).unwrap();
    store.entity_request_active(other, false).unwrap();
    store.entity_active_admit(other).unwrap();
    assert!(!store.entity_local_active(other).unwrap());
    assert!(store.entity_local_active(root).unwrap());
    assert!(store.entity_effective_active(child).unwrap());
    store.publish_activation(arena).unwrap();
    assert!(!store.entity_effective_active(child).unwrap());
    store.entity_request_active(child, false).unwrap();
    store.entity_request_active(root, true).unwrap();
    store.publish_activation(arena).unwrap();
    assert!(store.entity_effective_active(root).unwrap());
    assert!(!store.entity_effective_active(child).unwrap());
    assert!(store.entity_belongs(arena, child).unwrap());
}

#[test]
fn activation_arenas_reparent_and_reused_slots_are_isolated() {
    let mut store = SceneArenaStore::default();
    let a = store.open_native().unwrap();
    let b = store.open_native().unwrap();
    let root = store.create_entity_native(a, 1, None, [0.0; 2]).unwrap();
    let child = store.create_entity_native(a, 2, Some(root), [0.0; 2]).unwrap();
    let other = store.create_entity_native(b, 1, None, [0.0; 2]).unwrap();
    store.entity_request_active(root, false).unwrap();
    store.entity_request_active(other, false).unwrap();
    assert_eq!(store.publish_activation(a).unwrap(), 2); // root and child
    assert!(!store.entity_effective_active(child).unwrap());
    assert!(store.entity_local_active(other).unwrap());
    assert_eq!(store.publish_activation(a).unwrap(), 0);
    let child_handle = store.native_entity(child).unwrap();
    store.set_parent(&child_handle, None).unwrap();
    store.publish_activation(a).unwrap();
    assert!(store.entity_effective_active(child).unwrap());
    store.entity_request_active(child, false).unwrap();
    store.release_entity_native(child).unwrap();
    let replacement = store.create_entity_native(a, 2, Some(root), [0.0; 2]).unwrap();
    assert_eq!(store.publish_activation(a).unwrap(), 0);
    assert!(!store.entity_effective_active(replacement).unwrap());
    assert!(!store.entity_belongs(a, other).unwrap());
    store.publish_activation(b).unwrap();
    assert!(!store.entity_effective_active(other).unwrap());
}

#[test]
fn retirement_suppresses_subtree_without_clearing_renderer_state() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    let root = store.create_entity_native(arena, 1, None, [0.0; 2]).unwrap();
    let child = store.create_entity_native(arena, 2, Some(root), [0.0; 2]).unwrap();
    let renderer = store.create_renderer_native(child, sprite().renderer_state()).unwrap();
    store.initialize_sprite_renderer(child, renderer, 1, 0, 0).unwrap();
    store.entity_set_active(child, true).unwrap();
    store.entity_request_active(root, false).unwrap();
    store.resident_retire(root).unwrap();
    assert!(store.entity_retired(root).unwrap());
    assert!(!store.entity_effective_active(child).unwrap());
    assert!(store.renderer_active(renderer).unwrap());
    assert_eq!(store.publish_activation(arena).unwrap(), 0);
    let mut painted = 0;
    store
        .resident_visit(arena, |_, _| {
            painted += 1;
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    assert_eq!(painted, 0);
}

#[test]
fn managed_and_admitted_entities_render_without_legacy_activation() {
    let mut store = SceneArenaStore::default();
    let arena = store.begin_managed_native().unwrap();
    let owner = store.create_entity_native(arena, 1, None, [0.0; 2]).unwrap();
    let renderer = store.create_renderer_native(owner, sprite().renderer_state()).unwrap();
    store.initialize_sprite_renderer(owner, renderer, 1, 0, 0).unwrap();
    store.publish_managed_native(arena).unwrap();
    let dynamic = store.create_entity_native(arena, 2, None, [0.0; 2]).unwrap();
    let dynamic_renderer =
        store.create_renderer_native(dynamic, sprite().renderer_state()).unwrap();
    store.initialize_sprite_renderer(dynamic, dynamic_renderer, 1, 0, 0).unwrap();
    store.entity_active_admit(dynamic).unwrap();
    let mut painted = 0;
    store
        .resident_visit(arena, |_, _| {
            painted += 1;
            Ok::<_, ()>(())
        })
        .unwrap()
        .unwrap();
    assert_eq!(painted, 2);
}

#[test]
fn activation_deep_subtree_visits_each_entity_once() {
    let mut store = SceneArenaStore::default();
    let arena = store.open_native().unwrap();
    let root = store.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
    let mut parent = root;
    for ordinal in 1..100 {
        parent = store.create_entity_native(arena, ordinal, Some(parent), [0.0; 2]).unwrap();
    }
    store.entity_request_active(root, false).unwrap();
    assert_eq!(store.publish_activation(arena).unwrap(), 100);
    assert!(!store.entity_effective_active(parent).unwrap());
}
