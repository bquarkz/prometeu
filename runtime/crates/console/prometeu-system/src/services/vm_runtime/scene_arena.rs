//! Session-owned storage behind the experimental typed scene syscall boundary.
//!
//! Logical limits count vacant slots retained for reuse. Guest-controlled vector
//! capacity is charged to the VM resource ledger; the fixed per-session owner
//! token is supervisor-owned. Rendering integration is not implemented. Failed operations leave logical contents
//! unchanged, though a prior successful reservation may retain charged capacity.
use prometeu_bytecode::NativeRef;
use prometeu_vm::resource_budget::{BudgetVec, ResourceFailure, RuntimeBudget, RuntimeResource};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Weak};

static NEXT_ORIGIN: AtomicU64 = AtomicU64::new(1);

#[cfg(test)]
mod tests;

#[derive(Clone, Copy, Debug)]
struct Limits {
    arenas: usize,
    entities_per_arena: usize,
    entity_slots_total: usize,
    results_per_arena: usize,
}

impl Default for Limits {
    fn default() -> Self {
        // Internal safeguards: exhaustion is observable, but guests cannot raise them.
        Self {
            arenas: 64,
            entities_per_arena: 4096,
            entity_slots_total: 16384,
            results_per_arena: 16,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Error {
    InvalidArena,
    InvalidEntity,
    Capacity,
    Resource(ResourceFailure),
    DuplicateOrdinal,
    HasChildren,
    HasComponents,
    Cycle,
    InvalidResult,
    StaleResult,
    Numeric(prometeu_vm::NumericError),
}

impl Error {
    pub(super) fn status(self) -> i32 {
        match self {
            Self::InvalidArena | Self::InvalidEntity | Self::InvalidResult => 1,
            Self::DuplicateOrdinal | Self::HasChildren | Self::HasComponents | Self::Cycle => 2,
            Self::Capacity => 3,
            Self::Resource(_) => 4,
            Self::StaleResult => 6,
            Self::Numeric(_) => 2,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Key {
    index: usize,
    generation: u64,
}

#[derive(Clone, Debug)]
struct ArenaHandle {
    owner: Weak<()>,
    key: Key,
}

#[derive(Clone, Debug)]
struct EntityHandle {
    arena: ArenaHandle,
    key: Key,
}

#[derive(Clone, Debug)]
struct ResultHandle {
    arena: ArenaHandle,
    key: Key,
}

#[derive(Clone, Debug)]
struct RendererHandle {
    arena: ArenaHandle,
    key: Key,
}

#[derive(Clone, Debug)]
enum NativeObject {
    Arena(ArenaHandle),
    Entity(EntityHandle),
    Result(ResultHandle),
    Renderer(RendererHandle),
}

/// Mutable component state; it is independent of the optional phase-2 sprite.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct RendererState {
    pub(super) pivot: [f64; 2],
    pub(super) offset: [f64; 2],
    pub(super) layer: i32,
    pub(super) priority: i32,
}

#[derive(Debug)]
struct Renderer {
    owner: Key,
    state: RendererState,
    sprite: Option<SpriteImage>,
    resident: Option<ResidentRenderer>,
}

#[derive(Clone, Debug, PartialEq)]
pub(super) struct Sprite {
    pub(super) glyph: i32,
    pub(super) palette: i32,
    pub(super) bank: i32,
    pub(super) layer: i32,
    pub(super) priority: i32,
    pub(super) pivot: [f64; 2],
    pub(super) offset: [f64; 2],
    pub(super) flip_x: bool,
    pub(super) flip_y: bool,
}

#[derive(Clone, Debug, PartialEq)]
struct SpriteImage {
    glyph: i32,
    palette: i32,
    bank: i32,
    flip_x: bool,
    flip_y: bool,
}

impl Sprite {
    fn renderer_state(&self) -> RendererState {
        RendererState {
            pivot: self.pivot,
            offset: self.offset,
            layer: self.layer,
            priority: self.priority,
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
struct Transform2D {
    local_position: [f64; 2],
}

#[derive(Clone, Debug, PartialEq)]
struct Entity {
    ordinal: u32,
    parent: Option<Key>,
    transform: Transform2D,
    resident_owner_active: bool,
    requested_active: bool,
    local_active: bool,
    effective_active: bool,
    pending_active: bool,
    first_child: Option<Key>,
    next_sibling: Option<Key>,
    retired: bool,
}

#[derive(Clone, Copy, Debug)]
struct ResidentRenderer {
    active: bool,
    enabled: bool,
}

#[derive(Debug)]
struct Slot<T> {
    generation: u64,
    value: Option<T>,
    retired: bool,
    serial: u64,
}

impl<T> Slot<T> {
    fn occupied(value: T) -> Self {
        Self { generation: 0, value: Some(value), retired: false, serial: 0 }
    }

    fn take(&mut self) -> Option<T> {
        let value = self.value.take()?;
        self.serial = 0;
        match self.generation.checked_add(1) {
            Some(next) => self.generation = next,
            None => self.retired = true,
        }
        Some(value)
    }
}

#[derive(Debug)]
struct Arena {
    provisional: bool,
    entities: BudgetVec<Slot<Entity>>,
    live_entities: usize,
    // Sorted authored order also makes duplicate checks deterministic.
    ordinals: BudgetVec<(u32, Key)>,
    sprite_banks: BudgetVec<(i32, usize)>,
    revision: u64,
    results: BudgetVec<Slot<QueryResult>>,
    renderers: BudgetVec<Slot<Renderer>>,
    live_renderers: usize,
    renderer_free_hint: Option<usize>,
    resident_order: BudgetVec<Key>,
    pending_activation: BudgetVec<Key>,
}

impl Arena {
    fn new(budget: &RuntimeBudget) -> Self {
        Self {
            provisional: false,
            entities: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            live_entities: 0,
            ordinals: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            sprite_banks: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            revision: 0,
            results: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            renderers: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            live_renderers: 0,
            renderer_free_hint: None,
            resident_order: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            pending_activation: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
        }
    }

    fn remove_sprite_bank(&mut self, bank: i32) {
        let index = self
            .sprite_banks
            .binary_search_by_key(&bank, |entry| entry.0)
            .expect("sprite bank index invariant");
        self.sprite_banks[index].1 -= 1;
        if self.sprite_banks[index].1 == 0 {
            self.sprite_banks[index..].rotate_left(1);
            self.sprite_banks.pop();
        }
    }

    fn count_bank(&self, bank: i32) -> (usize, usize) {
        let (mut low, mut high, mut visits) = (0, self.sprite_banks.len(), 0);
        while low < high {
            let mid = low + (high - low) / 2;
            visits += 1;
            match self.sprite_banks[mid].0.cmp(&bank) {
                std::cmp::Ordering::Less => low = mid + 1,
                std::cmp::Ordering::Greater => high = mid,
                std::cmp::Ordering::Equal => return (self.sprite_banks[mid].1, visits),
            }
        }
        (0, visits)
    }
}

#[derive(Debug)]
struct QueryResult {
    revision: u64,
}

#[derive(Debug)]
pub(super) struct SceneArenaStore {
    owner: Arc<()>,
    arenas: BudgetVec<Slot<Arena>>,
    entity_slots: usize,
    renderer_slots: usize,
    limits: Limits,
    budget: RuntimeBudget,
    origin: Option<u64>,
    next_ticket: u64,
    frame_work: usize,
    lifecycle_work: usize,
    frame_visits: usize,
    lifecycle_visits: usize,
    frame_bank_changes: usize,
    lifecycle_bank_changes: usize,
    in_lifecycle: bool,
    loading_epoch: i64,
}

impl Default for SceneArenaStore {
    fn default() -> Self {
        Self::new(Limits::default())
    }
}

impl SceneArenaStore {
    fn new(limits: Limits) -> Self {
        Self::with_budget(limits, RuntimeBudget::default())
    }

    fn with_budget(limits: Limits, budget: RuntimeBudget) -> Self {
        Self {
            owner: Arc::new(()),
            arenas: BudgetVec::new(&budget, RuntimeResource::AuxiliaryBytes),
            entity_slots: 0,
            renderer_slots: 0,
            limits,
            origin: NEXT_ORIGIN
                .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |v| v.checked_add(1))
                .ok(),
            next_ticket: 1,
            frame_work: 0,
            lifecycle_work: 0,
            frame_visits: 0,
            lifecycle_visits: 0,
            frame_bank_changes: 0,
            lifecycle_bank_changes: 0,
            in_lifecycle: false,
            loading_epoch: 0,
            budget,
        }
    }

    pub(super) fn clear(&mut self) {
        *self = Self::with_budget(self.limits, self.budget.clone());
    }

    pub(super) fn bind_budget(&mut self, budget: RuntimeBudget) {
        *self = Self::with_budget(self.limits, budget);
    }

    // Work units count native operations and result visits, not PVM cycles or
    // host time. Cardinality also bounds each structural operation.
    pub(super) fn select_lifecycle_work(&mut self, lifecycle: bool) {
        self.in_lifecycle = lifecycle;
    }

    /// Vector payload capacities currently charged to the session, not RSS.
    pub(super) fn frame_telemetry(&self) -> (u32, u32, u32, usize, u32) {
        let mut bytes = self.arenas.capacity().saturating_mul(std::mem::size_of::<Slot<Arena>>());
        let mut renderers = 0u32;
        for slot in self.arenas.iter() {
            if let Some(arena) = &slot.value {
                renderers = renderers.saturating_add(arena.live_renderers as u32);
                bytes = bytes.saturating_add(
                    arena.entities.capacity().saturating_mul(std::mem::size_of::<Slot<Entity>>()),
                );
                bytes = bytes.saturating_add(
                    arena.ordinals.capacity().saturating_mul(std::mem::size_of::<(u32, Key)>()),
                );
                bytes = bytes.saturating_add(
                    arena
                        .sprite_banks
                        .capacity()
                        .saturating_mul(std::mem::size_of::<(i32, usize)>()),
                );
                bytes = bytes.saturating_add(
                    arena
                        .results
                        .capacity()
                        .saturating_mul(std::mem::size_of::<Slot<QueryResult>>()),
                );
                bytes = bytes.saturating_add(
                    arena
                        .renderers
                        .capacity()
                        .saturating_mul(std::mem::size_of::<Slot<Renderer>>()),
                );
                bytes = bytes.saturating_add(
                    arena.pending_activation.capacity().saturating_mul(std::mem::size_of::<Key>()),
                );
                {
                    bytes = bytes.saturating_add(
                        arena.resident_order.capacity().saturating_mul(std::mem::size_of::<Key>()),
                    );
                }
            }
        }
        (
            self.frame_work.min(u32::MAX as usize) as u32,
            self.frame_visits.min(u32::MAX as usize) as u32,
            self.frame_bank_changes.min(u32::MAX as usize) as u32,
            bytes,
            renderers,
        )
    }

    pub(super) fn loading_epoch(&self) -> i64 {
        if self.in_lifecycle { -1 } else { self.loading_epoch }
    }

    pub(super) fn finish_frame_work(&mut self) {
        self.loading_epoch = self.loading_epoch.saturating_add(1);
        self.frame_work = 0;
        self.frame_visits = 0;
        self.frame_bank_changes = 0;
    }
    pub(super) fn finish_lifecycle_work(&mut self) {
        self.lifecycle_work = 0;
        self.lifecycle_visits = 0;
        self.lifecycle_bank_changes = 0;
    }

    fn charge_work(&mut self, work: usize) {
        let count = if self.in_lifecycle { &mut self.lifecycle_work } else { &mut self.frame_work };
        *count = count.saturating_add(work);
    }

    fn charge_visits(&mut self, count: usize) {
        let visits =
            if self.in_lifecycle { &mut self.lifecycle_visits } else { &mut self.frame_visits };
        *visits = visits.saturating_add(count);
    }

    // Internal encoding is never exposed to PBS. A per-session serial is never
    // reused, even if an arena or slot is recycled. Exhaustion fails closed.
    fn available_serial(&self) -> Result<u64, Error> {
        if self.origin.is_none() || self.next_ticket == 0 || self.next_ticket >= (1_u64 << 44) {
            return Err(Error::Capacity);
        }
        Ok(self.next_ticket)
    }

    fn make_reference(
        &self,
        kind: u64,
        arena: usize,
        slot: usize,
        serial: u64,
    ) -> Result<NativeRef, Error> {
        if arena >= 64 || slot >= 4096 || kind > 3 {
            return Err(Error::Capacity);
        }
        let token = (serial << 20) | ((arena as u64) << 14) | ((slot as u64) << 2) | kind;
        NativeRef::issue(self.origin.ok_or(Error::Capacity)?, token).ok_or(Error::Capacity)
    }

    fn native_object(&self, reference: NativeRef) -> Result<NativeObject, Error> {
        if !reference.belongs_to(self.origin.ok_or(Error::InvalidArena)?) {
            return Err(Error::InvalidArena);
        }
        let raw = reference.token();
        let kind = raw & 3;
        let slot_index = ((raw >> 2) & 4095) as usize;
        let arena_index = ((raw >> 14) & 63) as usize;
        let serial = raw >> 20;
        if serial == 0 {
            return Err(Error::InvalidEntity);
        }
        let arena_slot = self.arenas.get(arena_index).ok_or(Error::InvalidArena)?;
        let arena = arena_slot.value.as_ref().ok_or(Error::InvalidArena)?;
        let arena_handle = ArenaHandle {
            owner: Arc::downgrade(&self.owner),
            key: Key { index: arena_index, generation: arena_slot.generation },
        };
        match kind {
            0 => {
                let slot = arena.renderers.get(slot_index).ok_or(Error::InvalidEntity)?;
                if slot.value.is_none() || slot.serial != serial {
                    return Err(Error::InvalidEntity);
                }
                Ok(NativeObject::Renderer(RendererHandle {
                    arena: arena_handle,
                    key: Key { index: slot_index, generation: slot.generation },
                }))
            }
            1 if slot_index == 0 && arena_slot.serial == serial => {
                Ok(NativeObject::Arena(arena_handle))
            }
            2 => {
                let slot = arena.entities.get(slot_index).ok_or(Error::InvalidEntity)?;
                if slot.value.is_none() || slot.serial != serial {
                    return Err(Error::InvalidEntity);
                }
                Ok(NativeObject::Entity(EntityHandle {
                    arena: arena_handle,
                    key: Key { index: slot_index, generation: slot.generation },
                }))
            }
            3 => {
                let slot = arena.results.get(slot_index).ok_or(Error::InvalidResult)?;
                if slot.value.is_none() || slot.serial != serial {
                    return Err(Error::InvalidResult);
                }
                Ok(NativeObject::Result(ResultHandle {
                    arena: arena_handle,
                    key: Key { index: slot_index, generation: slot.generation },
                }))
            }
            _ => Err(Error::InvalidEntity),
        }
    }

    pub(super) fn open_native(&mut self) -> Result<NativeRef, Error> {
        let serial = self.available_serial()?;
        self.charge_work(1);
        let arena = self.create_arena()?;
        let reference = self.make_reference(1, arena.key.index, 0, serial)?;
        self.arenas[arena.key.index].serial = serial;
        self.next_ticket += 1;
        Ok(reference)
    }

    pub(super) fn begin_managed_native(&mut self) -> Result<NativeRef, Error> {
        let reference = self.open_native()?;
        let NativeObject::Arena(handle) = self.native_object(reference)? else {
            return Err(Error::InvalidArena);
        };
        self.arena_mut(&handle)?.provisional = true;
        Ok(reference)
    }

    pub(super) fn publish_managed_native(&mut self, reference: NativeRef) -> Result<(), Error> {
        match self.native_object(reference)? {
            NativeObject::Arena(handle) => {
                let arena = self.arena_mut(&handle)?;
                if !arena.provisional {
                    return Err(Error::InvalidArena);
                }
                arena.provisional = false;
            }
            _ => return Err(Error::InvalidArena),
        }
        Ok(())
    }

    pub(super) fn abort_provisional(&mut self) {
        for slot in self.arenas.iter_mut() {
            if slot.value.as_ref().is_some_and(|arena| arena.provisional) {
                self.entity_slots -= slot.value.as_ref().unwrap().entities.len();
                self.renderer_slots -= slot.value.as_ref().unwrap().renderers.len();
                slot.take();
            }
        }
    }

    pub(super) fn create_entity_native(
        &mut self,
        arena: NativeRef,
        ordinal: u32,
        parent: Option<NativeRef>,
        position: [f64; 2],
    ) -> Result<NativeRef, Error> {
        let arena = match self.native_object(arena)? {
            NativeObject::Arena(value) => value,
            _ => return Err(Error::InvalidArena),
        };
        let parent = match parent {
            Some(value) => match self.native_object(value)? {
                NativeObject::Entity(value) => Some(value),
                _ => return Err(Error::InvalidEntity),
            },
            None => None,
        };
        let serial = self.available_serial()?;
        self.charge_work(1);
        let entity = self.create_entity(&arena, ordinal, parent.as_ref(), position)?;
        let reference = self.make_reference(2, arena.key.index, entity.key.index, serial)?;
        self.arena_mut(&arena)?.entities[entity.key.index].serial = serial;
        self.next_ticket += 1;
        Ok(reference)
    }

    fn native_entity(&self, reference: NativeRef) -> Result<EntityHandle, Error> {
        match self.native_object(reference)? {
            NativeObject::Entity(handle) => {
                self.entity(&handle)?;
                Ok(handle)
            }
            _ => Err(Error::InvalidEntity),
        }
    }

    pub(super) fn release_entity_native(&mut self, reference: NativeRef) -> Result<(), Error> {
        let entity = self.native_entity(reference)?;
        self.charge_work(1);
        let arena = self.arena(&entity.arena)?;
        if arena
            .entities
            .iter()
            .any(|slot| slot.value.as_ref().is_some_and(|child| child.parent == Some(entity.key)))
        {
            return Err(Error::HasChildren);
        }
        // Preflight revision arithmetic before releasing any dependent renderer.
        let count = arena
            .renderers
            .iter()
            .filter(|slot| {
                slot.value.as_ref().is_some_and(|r| r.owner == entity.key && r.sprite.is_some())
            })
            .count() as u64;
        arena.revision.checked_add(count).and_then(|v| v.checked_add(1)).ok_or(Error::Capacity)?;
        loop {
            let arena = self.arena(&entity.arena)?;
            let next = arena.renderers.iter().enumerate().find_map(|(index, slot)| {
                slot.value.as_ref().filter(|r| r.owner == entity.key).map(|_| (index, slot.serial))
            });
            let Some((index, serial)) = next else { break };
            let reference = self.make_reference(0, entity.arena.key.index, index, serial)?;
            self.release_renderer_native(reference)?;
        }
        self.remove_entity(&entity)
    }

    #[cfg(test)]
    pub(super) fn renderer_resident_owned(&self, reference: NativeRef) -> Result<bool, Error> {
        let renderer = self.renderer_handle(reference)?;
        Ok(self.arena(&renderer.arena)?.renderers[renderer.key.index]
            .value
            .as_ref()
            .unwrap()
            .resident
            .is_some())
    }

    #[cfg(test)]
    pub(super) fn renderer_resident_remove(&mut self, reference: NativeRef) -> Result<(), Error> {
        let renderer = self.renderer_handle(reference)?;
        let arena = self.arena_mut(&renderer.arena)?;
        let index = arena
            .resident_order
            .iter()
            .position(|key| *key == renderer.key)
            .ok_or(Error::InvalidEntity)?;
        arena.resident_order[index..].rotate_left(1);
        arena.resident_order.pop();
        let state = arena.renderers[renderer.key.index]
            .value
            .as_mut()
            .unwrap()
            .resident
            .as_mut()
            .ok_or(Error::InvalidEntity)?;
        state.active = false;
        Ok(())
    }

    pub(super) fn renderer_resident_snapshot(
        &mut self,
        reference: NativeRef,
        active: bool,
    ) -> Result<(), Error> {
        let renderer = self.renderer_handle(reference)?;
        let arena = self.arena_mut(&renderer.arena)?;
        let state = arena.renderers[renderer.key.index]
            .value
            .as_mut()
            .unwrap()
            .resident
            .as_mut()
            .ok_or(Error::InvalidEntity)?;
        state.active = active;
        Ok(())
    }

    pub(super) fn renderer_active(&self, reference: NativeRef) -> Result<bool, Error> {
        let renderer = self.renderer_handle(reference)?;
        Ok(self.arena(&renderer.arena)?.renderers[renderer.key.index]
            .value
            .as_ref()
            .unwrap()
            .resident
            .as_ref()
            .ok_or(Error::InvalidEntity)?
            .active)
    }

    pub(super) fn renderer_set_enabled(
        &mut self,
        reference: NativeRef,
        enabled: bool,
    ) -> Result<(), Error> {
        let renderer = self.renderer_handle(reference)?;
        let arena = self.arena_mut(&renderer.arena)?;
        let component = arena.renderers[renderer.key.index].value.as_mut().unwrap();
        if arena.entities[component.owner.index].value.as_ref().ok_or(Error::InvalidEntity)?.retired
        {
            return Err(Error::InvalidEntity);
        }
        component.resident.as_mut().ok_or(Error::InvalidEntity)?.enabled = enabled;
        Ok(())
    }

    pub(super) fn renderer_set_image(
        &mut self,
        reference: NativeRef,
        glyph: i32,
        palette: i32,
        bank: i32,
    ) -> Result<(), Error> {
        let mut sprite = self.read_sprite_native(reference)?.ok_or(Error::InvalidEntity)?;
        sprite.glyph = glyph;
        sprite.palette = palette;
        sprite.bank = bank;
        self.set_sprite_native(reference, Some(sprite))
    }

    pub(super) fn initialize_sprite_renderer(
        &mut self,
        entity: NativeRef,
        renderer: NativeRef,
        glyph: i32,
        palette: i32,
        bank: i32,
    ) -> Result<(), Error> {
        let owner = self.native_entity(entity)?;
        let renderer_handle = self.renderer_handle(renderer)?;
        let arena = self.arena(&owner.arena)?;
        let component = arena
            .renderers
            .get(renderer_handle.key.index)
            .filter(|_| renderer_handle.arena.key == owner.arena.key)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidEntity)?;
        if component.owner != owner.key || component.resident.is_some() {
            return Err(Error::HasComponents);
        }
        let state = component.state;
        self.arena_mut(&owner.arena)?.resident_order.reserve(1).map_err(Error::Resource)?;
        self.set_sprite_native(
            renderer,
            Some(Sprite {
                glyph,
                palette,
                bank,
                layer: state.layer,
                priority: state.priority,
                pivot: state.pivot,
                offset: state.offset,
                flip_x: false,
                flip_y: false,
            }),
        )?;
        let arena = self.arena_mut(&owner.arena)?;
        arena.resident_order.push(renderer_handle.key).map_err(Error::Resource)?;
        let component = arena.renderers[renderer_handle.key.index].value.as_mut().unwrap();
        component.resident = Some(ResidentRenderer { active: true, enabled: true });
        Ok(())
    }

    fn unlink_child(arena: &mut Arena, key: Key) {
        let entity = arena.entities[key.index].value.as_ref().unwrap();
        let (parent, next) = (entity.parent, entity.next_sibling);
        if let Some(parent) = parent {
            let mut cursor = arena.entities[parent.index].value.as_ref().unwrap().first_child;
            let mut previous: Option<Key> = None;
            while let Some(current) = cursor {
                if current == key {
                    if let Some(previous) = previous {
                        arena.entities[previous.index].value.as_mut().unwrap().next_sibling = next;
                    } else {
                        arena.entities[parent.index].value.as_mut().unwrap().first_child = next;
                    }
                    break;
                }
                previous = cursor;
                cursor = arena.entities[current.index].value.as_ref().unwrap().next_sibling;
            }
        }
        arena.entities[key.index].value.as_mut().unwrap().next_sibling = None;
    }

    fn remove_pending(arena: &mut Arena, key: Key) {
        if let Some(index) = arena.pending_activation.iter().position(|entry| *entry == key) {
            arena.pending_activation[index..].rotate_left(1);
            arena.pending_activation.pop();
        }
        if let Some(entity) = arena
            .entities
            .get_mut(key.index)
            .filter(|slot| slot.generation == key.generation)
            .and_then(|slot| slot.value.as_mut())
        {
            entity.pending_active = false;
        }
    }

    fn queue_activation(arena: &mut Arena, key: Key) -> Result<(), Error> {
        if !Self::entity_in(arena, key)?.pending_active {
            arena.pending_activation.reserve(1).map_err(Error::Resource)?;
            arena.pending_activation.push(key).map_err(Error::Resource)?;
            arena.entities[key.index].value.as_mut().unwrap().pending_active = true;
        }
        Ok(())
    }

    pub(super) fn entity_request_active(
        &mut self,
        reference: NativeRef,
        active: bool,
    ) -> Result<(), Error> {
        let handle = self.native_entity(reference)?;
        let arena = self.arena_mut(&handle.arena)?;
        if Self::entity_in(arena, handle.key)?.retired {
            return Err(Error::InvalidEntity);
        }
        Self::queue_activation(arena, handle.key)?;
        arena.entities[handle.key.index].value.as_mut().unwrap().requested_active = active;
        Ok(())
    }

    pub(super) fn entity_local_active(&self, reference: NativeRef) -> Result<bool, Error> {
        Ok(self.entity(&self.native_entity(reference)?)?.local_active)
    }

    pub(super) fn entity_effective_active(&self, reference: NativeRef) -> Result<bool, Error> {
        Ok(self.entity(&self.native_entity(reference)?)?.effective_active)
    }

    pub(super) fn entity_retired(&self, reference: NativeRef) -> Result<bool, Error> {
        Ok(self.entity(&self.native_entity(reference)?)?.retired)
    }

    pub(super) fn entity_belongs(
        &self,
        arena: NativeRef,
        entity: NativeRef,
    ) -> Result<bool, Error> {
        let NativeObject::Arena(arena) = self.native_object(arena)? else {
            return Err(Error::InvalidArena);
        };
        Ok(self.native_entity(entity)?.arena.key == arena.key)
    }

    pub(super) fn entity_active_admit(&mut self, reference: NativeRef) -> Result<(), Error> {
        let handle = self.native_entity(reference)?;
        let arena = self.arena_mut(&handle.arena)?;
        let entity = Self::entity_in(arena, handle.key)?;
        if entity.retired {
            return Err(Error::InvalidEntity);
        }
        let parent_active = match entity.parent {
            Some(parent) => Self::entity_in(arena, parent)?.effective_active,
            None => true,
        };
        Self::remove_pending(arena, handle.key);
        let entity = arena.entities[handle.key.index].value.as_mut().unwrap();
        entity.local_active = entity.requested_active;
        entity.resident_owner_active = true;
        entity.effective_active = entity.local_active && parent_active;
        entity.pending_active = false;
        Ok(())
    }

    pub(super) fn publish_activation(&mut self, reference: NativeRef) -> Result<usize, Error> {
        let NativeObject::Arena(handle) = self.native_object(reference)? else {
            return Err(Error::InvalidArena);
        };
        let arena = self.arena_mut(&handle)?;
        // Commit all local values first, so independently queued descendants see the same boundary.
        for i in 0..arena.pending_activation.len() {
            let key = arena.pending_activation[i];
            if Self::entity_in(arena, key).is_ok() {
                let entity = arena.entities[key.index].value.as_mut().unwrap();
                entity.local_active = entity.requested_active;
            }
        }
        let mut visits = 0usize;
        // Resolve each queued node against its ancestors. Each changed subtree is walked
        // without allocating a guest-controlled traversal stack.
        while let Some(root) = arena.pending_activation.pop() {
            if Self::entity_in(arena, root).is_err() {
                continue;
            }
            arena.entities[root.index].value.as_mut().unwrap().pending_active = false;
            let mut cursor = Some(root);
            while let Some(key) = cursor {
                visits = visits.saturating_add(1);
                let entity = Self::entity_in(arena, key)?;
                let mut active = entity.local_active && !entity.retired;
                if key == root {
                    // A queued ancestor may not have been visited yet. Resolve the
                    // root from committed locals, then use cached effective values
                    // for the parent-before-child walk below.
                    let mut ancestor = entity.parent;
                    while let Some(parent) = ancestor {
                        let value = Self::entity_in(arena, parent)?;
                        active &= value.local_active && !value.retired;
                        ancestor = value.parent;
                        visits = visits.saturating_add(1);
                    }
                } else if let Some(parent) = entity.parent {
                    active &= Self::entity_in(arena, parent)?.effective_active;
                }
                let changed = entity.effective_active != active;
                let child = entity.first_child;
                arena.entities[key.index].value.as_mut().unwrap().effective_active = active;
                if changed && child.is_some() {
                    cursor = child;
                    continue;
                }
                let mut current = key;
                loop {
                    if current == root {
                        cursor = None;
                        break;
                    }
                    let value = Self::entity_in(arena, current)?;
                    if let Some(next) = value.next_sibling {
                        cursor = Some(next);
                        break;
                    }
                    current = value.parent.ok_or(Error::InvalidEntity)?;
                }
            }
        }
        self.charge_visits(visits);
        Ok(visits)
    }

    pub(super) fn entity_set_active(
        &mut self,
        reference: NativeRef,
        active: bool,
    ) -> Result<(), Error> {
        let entity = self.native_entity(reference)?;
        let owner =
            self.arena_mut(&entity.arena)?.entities[entity.key.index].value.as_mut().unwrap();
        if owner.retired {
            return Err(Error::InvalidEntity);
        }
        owner.resident_owner_active = active;
        Ok(())
    }

    pub(super) fn resident_retire(&mut self, reference: NativeRef) -> Result<(), Error> {
        let entity = self.native_entity(reference)?;
        let arena = self.arena_mut(&entity.arena)?;
        Self::remove_pending(arena, entity.key);
        let owner = arena.entities[entity.key.index].value.as_mut().unwrap();
        owner.resident_owner_active = false;
        owner.requested_active = false;
        owner.local_active = false;
        owner.retired = true;
        // Retirement suppresses the entire subtree immediately without modifying
        // component flags or allocating a traversal stack.
        let mut cursor = Some(entity.key);
        while let Some(key) = cursor {
            let value = arena.entities[key.index].value.as_mut().unwrap();
            value.effective_active = false;
            if let Some(child) = value.first_child {
                cursor = Some(child);
                continue;
            }
            let mut current = key;
            loop {
                if current == entity.key {
                    cursor = None;
                    break;
                }
                let value = arena.entities[current.index].value.as_ref().unwrap();
                if let Some(next) = value.next_sibling {
                    cursor = Some(next);
                    break;
                }
                current = value.parent.unwrap();
            }
        }
        Ok(())
    }

    pub(super) fn resident_visit<E>(
        &self,
        reference: NativeRef,
        mut paint: impl FnMut([f64; 2], &Sprite) -> Result<(), E>,
    ) -> Result<Result<(), E>, Error> {
        let NativeObject::Arena(handle) = self.native_object(reference)? else {
            return Err(Error::InvalidArena);
        };
        let arena = self.arena(&handle)?;
        for key in arena.resident_order.iter() {
            let renderer = arena
                .renderers
                .get(key.index)
                .filter(|slot| slot.generation == key.generation)
                .and_then(|slot| slot.value.as_ref())
                .ok_or(Error::InvalidEntity)?;
            let entity = Self::entity_in(arena, renderer.owner)?;
            let sprite = if renderer.resident.as_ref().is_some_and(|state| {
                state.active
                    && state.enabled
                    && entity.resident_owner_active
                    && entity.effective_active
            }) {
                Self::sprite_in(arena, *key)?
            } else {
                None
            };
            if let Some(sprite) = sprite {
                let position = Self::world_position_in(arena, entity)?;
                if let Err(failure) = paint(position, &sprite) {
                    return Ok(Err(failure));
                }
            }
        }
        Ok(Ok(()))
    }

    pub(super) fn create_renderer_native(
        &mut self,
        owner: NativeRef,
        state: RendererState,
    ) -> Result<NativeRef, Error> {
        let owner = self.native_entity(owner)?;
        let serial = self.available_serial()?;
        let arena = self.arena(&owner.arena)?;
        let vacant =
            arena.renderer_free_hint.and_then(|start| {
                arena.renderers.iter().enumerate().skip(start).find_map(|(index, slot)| {
                    (slot.value.is_none() && !slot.retired).then_some(index)
                })
            });
        if vacant.is_none()
            && (arena.renderers.len() >= 4096
                || self.renderer_slots >= self.limits.entity_slots_total)
        {
            return Err(Error::Capacity);
        }
        let renderer = Renderer { owner: owner.key, state, sprite: None, resident: None };
        let index = if let Some(index) = vacant {
            let arena = self.arena_mut(&owner.arena)?;
            arena.renderers[index].value = Some(renderer);
            arena.renderer_free_hint = Some(index + 1);
            index
        } else {
            let arena = self.arena_mut(&owner.arena)?;
            arena.renderer_free_hint = None;
            arena.renderers.reserve(1).map_err(Error::Resource)?;
            arena.renderers.push(Slot::occupied(renderer)).map_err(Error::Resource)?;
            self.renderer_slots += 1;
            self.arena(&owner.arena)?.renderers.len() - 1
        };
        let reference = self.make_reference(0, owner.arena.key.index, index, serial)?;
        let arena = self.arena_mut(&owner.arena)?;
        arena.renderers[index].serial = serial;
        arena.live_renderers += 1;
        self.next_ticket += 1;
        Ok(reference)
    }

    pub(super) fn create_sprite_renderer_native(
        &mut self,
        owner: NativeRef,
        state: RendererState,
        glyph: i32,
        palette: i32,
        bank: i32,
    ) -> Result<NativeRef, Error> {
        let reference = self.create_renderer_native(owner, state)?;
        if let Err(error) = self.initialize_sprite_renderer(owner, reference, glyph, palette, bank)
        {
            self.release_renderer_native(reference)?;
            return Err(error);
        }
        Ok(reference)
    }

    fn renderer_handle(&self, reference: NativeRef) -> Result<RendererHandle, Error> {
        let NativeObject::Renderer(handle) = self.native_object(reference)? else {
            return Err(Error::InvalidEntity);
        };
        let arena = self.arena(&handle.arena)?;
        let slot = arena
            .renderers
            .get(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .ok_or(Error::InvalidEntity)?;
        let renderer = slot.value.as_ref().ok_or(Error::InvalidEntity)?;
        Self::entity_in(arena, renderer.owner)?;
        Ok(handle)
    }

    pub(super) fn renderer_state_native(
        &self,
        reference: NativeRef,
    ) -> Result<RendererState, Error> {
        let handle = self.renderer_handle(reference)?;
        Ok(self.arena(&handle.arena)?.renderers[handle.key.index].value.as_ref().unwrap().state)
    }

    pub(super) fn renderer_belongs_to_native(
        &self,
        renderer: NativeRef,
        owner: NativeRef,
    ) -> Result<bool, Error> {
        let renderer = self.renderer_handle(renderer)?;
        let owner = self.native_entity(owner)?;
        let arena = self.arena(&renderer.arena)?;
        Ok(renderer.arena.key == owner.arena.key
            && arena.renderers[renderer.key.index].value.as_ref().unwrap().owner == owner.key)
    }

    pub(super) fn update_renderer_native(
        &mut self,
        reference: NativeRef,
        update: impl FnOnce(&mut RendererState),
    ) -> Result<(), Error> {
        let handle = self.renderer_handle(reference)?;
        let arena = self.arena(&handle.arena)?;
        let renderer = arena.renderers[handle.key.index].value.as_ref().unwrap();
        let linked = renderer.sprite.is_some();
        let revision =
            if linked { Some(arena.revision.checked_add(1).ok_or(Error::Capacity)?) } else { None };
        let mut next = renderer.state;
        update(&mut next);
        let arena = self.arena_mut(&handle.arena)?;
        arena.renderers[handle.key.index].value.as_mut().unwrap().state = next;
        if let Some(revision) = revision {
            arena.revision = revision;
        }
        Ok(())
    }

    pub(super) fn release_renderer_native(&mut self, reference: NativeRef) -> Result<(), Error> {
        let handle = self.renderer_handle(reference)?;
        let arena = self.arena(&handle.arena)?;
        let component = arena.renderers[handle.key.index].value.as_ref().unwrap();
        let bank = component.sprite.as_ref().map(|sprite| sprite.bank);
        let revision = if bank.is_some() {
            Some(arena.revision.checked_add(1).ok_or(Error::Capacity)?)
        } else {
            None
        };
        let arena = self.arena_mut(&handle.arena)?;
        if let Some(index) = arena.resident_order.iter().position(|key| *key == handle.key) {
            arena.resident_order[index..].rotate_left(1);
            arena.resident_order.pop();
        }
        if let Some(bank) = bank {
            arena.remove_sprite_bank(bank);
        }
        if let Some(revision) = revision {
            arena.revision = revision;
        }
        arena.renderers[handle.key.index].take().ok_or(Error::InvalidEntity)?;
        if !arena.renderers[handle.key.index].retired {
            arena.renderer_free_hint = Some(
                arena
                    .renderer_free_hint
                    .map_or(handle.key.index, |hint| hint.min(handle.key.index)),
            );
        }
        arena.live_renderers -= 1;
        if bank.is_some() {
            let count = if self.in_lifecycle {
                &mut self.lifecycle_bank_changes
            } else {
                &mut self.frame_bank_changes
            };
            *count = count.saturating_add(1);
        }
        Ok(())
    }

    fn world_position_in(arena: &Arena, entity: &Entity) -> Result<[f64; 2], Error> {
        let mut position = entity.transform.local_position;
        let mut parent = entity.parent;
        while let Some(key) = parent {
            let ancestor = Self::entity_in(arena, key)?;
            position = [
                prometeu_vm::numeric::add(position[0], ancestor.transform.local_position[0])
                    .map_err(Error::Numeric)?,
                prometeu_vm::numeric::add(position[1], ancestor.transform.local_position[1])
                    .map_err(Error::Numeric)?,
            ];
            parent = ancestor.parent;
        }
        Ok(position)
    }

    pub(super) fn world_position_native(&self, reference: NativeRef) -> Result<[f64; 2], Error> {
        let handle = self.native_entity(reference)?;
        let arena = self.arena(&handle.arena)?;
        Self::world_position_in(arena, Self::entity_in(arena, handle.key)?)
    }

    pub(super) fn read_position_native(&self, reference: NativeRef) -> Result<[f64; 2], Error> {
        let entity = self.native_entity(reference)?;
        Ok(self.entity(&entity)?.transform.local_position)
    }

    pub(super) fn set_position_native(
        &mut self,
        reference: NativeRef,
        position: [f64; 2],
    ) -> Result<(), Error> {
        let entity = self.native_entity(reference)?;
        self.set_position(&entity, position)
    }

    pub(super) fn set_sprite_native(
        &mut self,
        reference: NativeRef,
        sprite: Option<Sprite>,
    ) -> Result<(), Error> {
        let renderer = self.renderer_handle(reference)?;
        let changed = self.arena(&renderer.arena)?.renderers[renderer.key.index]
            .value
            .as_ref()
            .unwrap()
            .sprite
            .as_ref()
            .map(|s| s.bank)
            != sprite.as_ref().map(|s| s.bank);
        self.set_sprite(&renderer, sprite)?;
        if changed {
            let count = if self.in_lifecycle {
                &mut self.lifecycle_bank_changes
            } else {
                &mut self.frame_bank_changes
            };
            *count = count.saturating_add(1);
        }
        Ok(())
    }

    pub(super) fn read_sprite_native(&self, reference: NativeRef) -> Result<Option<Sprite>, Error> {
        let renderer = self.renderer_handle(reference)?;
        Self::sprite_in(self.arena(&renderer.arena)?, renderer.key)
    }

    pub(super) fn query_native(&mut self, reference: NativeRef) -> Result<NativeRef, Error> {
        let arena = match self.native_object(reference)? {
            NativeObject::Arena(handle) => handle,
            _ => return Err(Error::InvalidArena),
        };
        let serial = self.available_serial()?;
        self.charge_work(1);
        let result = self.query_with_sprite(&arena)?;
        let reference = self.make_reference(3, arena.key.index, result.key.index, serial)?;
        self.arena_mut(&arena)?.results[result.key.index].serial = serial;
        self.next_ticket += 1;
        Ok(reference)
    }

    pub(super) fn count_sprites_native(
        &mut self,
        reference: NativeRef,
        bank: i32,
    ) -> Result<usize, Error> {
        let handle = match self.native_object(reference)? {
            NativeObject::Result(handle) => handle,
            _ => return Err(Error::InvalidResult),
        };
        let (count, visits) = self.result(&handle)?.0.count_bank(bank);
        self.charge_visits(visits);
        Ok(count)
    }

    pub(super) fn release_result_native(&mut self, reference: NativeRef) -> Result<(), Error> {
        let result = match self.native_object(reference)? {
            NativeObject::Result(handle) => handle,
            _ => return Err(Error::InvalidResult),
        };
        self.release_result(&result)?;
        Ok(())
    }

    pub(super) fn close_native(&mut self, reference: NativeRef) -> Result<(), Error> {
        let arena = match self.native_object(reference)? {
            NativeObject::Arena(handle) => handle,
            _ => return Err(Error::InvalidArena),
        };
        self.remove_arena(&arena)?;
        Ok(())
    }

    fn arena(&self, handle: &ArenaHandle) -> Result<&Arena, Error> {
        if !Weak::ptr_eq(&handle.owner, &Arc::downgrade(&self.owner)) {
            return Err(Error::InvalidArena);
        }
        self.arenas
            .get(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidArena)
    }

    fn arena_mut(&mut self, handle: &ArenaHandle) -> Result<&mut Arena, Error> {
        if !Weak::ptr_eq(&handle.owner, &Arc::downgrade(&self.owner)) {
            return Err(Error::InvalidArena);
        }
        self.arenas
            .get_mut(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .and_then(|slot| slot.value.as_mut())
            .ok_or(Error::InvalidArena)
    }

    fn entity_in(arena: &Arena, key: Key) -> Result<&Entity, Error> {
        arena
            .entities
            .get(key.index)
            .filter(|slot| slot.generation == key.generation)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidEntity)
    }

    fn sprite_in(arena: &Arena, key: Key) -> Result<Option<Sprite>, Error> {
        let renderer = arena
            .renderers
            .get(key.index)
            .filter(|slot| slot.generation == key.generation)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidEntity)?;
        Self::entity_in(arena, renderer.owner)?;
        Ok(renderer.sprite.as_ref().map(|image| Sprite {
            glyph: image.glyph,
            palette: image.palette,
            bank: image.bank,
            layer: renderer.state.layer,
            priority: renderer.state.priority,
            pivot: renderer.state.pivot,
            offset: renderer.state.offset,
            flip_x: image.flip_x,
            flip_y: image.flip_y,
        }))
    }

    fn entity(&self, handle: &EntityHandle) -> Result<&Entity, Error> {
        Self::entity_in(self.arena(&handle.arena)?, handle.key)
    }

    fn create_arena(&mut self) -> Result<ArenaHandle, Error> {
        let index = if let Some(index) =
            self.arenas.iter().position(|s| s.value.is_none() && !s.retired)
        {
            self.arenas[index].value = Some(Arena::new(&self.budget));
            index
        } else {
            if self.arenas.len() >= self.limits.arenas.min(64) {
                return Err(Error::Capacity);
            }
            self.arenas.reserve(1).map_err(Error::Resource)?;
            self.arenas.push(Slot::occupied(Arena::new(&self.budget))).map_err(Error::Resource)?;
            self.arenas.len() - 1
        };
        Ok(ArenaHandle {
            owner: Arc::downgrade(&self.owner),
            key: Key { index, generation: self.arenas[index].generation },
        })
    }

    fn remove_arena(&mut self, handle: &ArenaHandle) -> Result<(), Error> {
        let slots = self.arena(handle)?.entities.len();
        let renderers = self.arena(handle)?.renderers.len();
        self.arenas[handle.key.index].take();
        self.entity_slots -= slots;
        self.renderer_slots -= renderers;
        Ok(())
    }

    fn create_entity(
        &mut self,
        handle: &ArenaHandle,
        ordinal: u32,
        parent: Option<&EntityHandle>,
        local_position: [f64; 2],
    ) -> Result<EntityHandle, Error> {
        let arena = self.arena(handle)?;
        let revision = arena.revision.checked_add(1).ok_or(Error::Capacity)?;
        let parent_key = if let Some(parent) = parent {
            if !Weak::ptr_eq(&parent.arena.owner, &handle.owner) || parent.arena.key != handle.key {
                return Err(Error::InvalidEntity);
            }
            Self::entity_in(arena, parent.key)?;
            Some(parent.key)
        } else {
            None
        };
        let ordinal_index = match arena.ordinals.binary_search_by_key(&ordinal, |entry| entry.0) {
            Ok(_) => return Err(Error::DuplicateOrdinal),
            Err(index) => index,
        };
        if arena.live_entities >= self.limits.entities_per_arena.min(4096) {
            return Err(Error::Capacity);
        }
        // Dense authored loads append directly; only arenas with holes need a scan.
        let free = if arena.live_entities == arena.entities.len() {
            None
        } else {
            arena.entities.iter().position(|s| s.value.is_none() && !s.retired)
        };
        if free.is_none()
            && (arena.entities.len() >= self.limits.entities_per_arena.min(4096)
                || self.entity_slots >= self.limits.entity_slots_total)
        {
            return Err(Error::Capacity);
        }
        let effective_active =
            parent_key.is_none_or(|key| Self::entity_in(arena, key).unwrap().effective_active);
        let next_sibling =
            parent_key.and_then(|key| Self::entity_in(arena, key).unwrap().first_child);
        let entity = Entity {
            ordinal,
            parent: parent_key,
            transform: Transform2D { local_position },
            resident_owner_active: arena.provisional,
            requested_active: true,
            local_active: true,
            effective_active,
            pending_active: false,
            first_child: None,
            next_sibling,
            retired: false,
        };
        let arena = self.arena_mut(handle)?;
        arena.ordinals.reserve(1).map_err(Error::Resource)?;
        if free.is_none() {
            arena.entities.reserve(1).map_err(Error::Resource)?;
        }
        let index = if let Some(index) = free {
            arena.entities[index].value = Some(entity);
            index
        } else {
            arena.entities.push(Slot::occupied(entity)).map_err(Error::Resource)?;
            arena.entities.len() - 1
        };
        arena.live_entities += 1;
        let key = Key { index, generation: arena.entities[index].generation };
        if let Some(parent) = parent_key {
            arena.entities[parent.index].value.as_mut().unwrap().first_child = Some(key);
        }
        arena.ordinals.push((ordinal, key)).map_err(Error::Resource)?;
        arena.ordinals[ordinal_index..].rotate_right(1);
        arena.revision = revision;
        if free.is_none() {
            self.entity_slots += 1;
        }
        Ok(EntityHandle { arena: handle.clone(), key })
    }

    fn remove_entity(&mut self, handle: &EntityHandle) -> Result<(), Error> {
        let arena = self.arena(&handle.arena)?;
        let revision = arena.revision.checked_add(1).ok_or(Error::Capacity)?;
        let entity = Self::entity_in(arena, handle.key)?;
        let ordinal = entity.ordinal;
        if arena
            .entities
            .iter()
            .any(|slot| slot.value.as_ref().is_some_and(|entity| entity.parent == Some(handle.key)))
        {
            return Err(Error::HasChildren);
        }
        if arena
            .renderers
            .iter()
            .any(|slot| slot.value.as_ref().is_some_and(|renderer| renderer.owner == handle.key))
        {
            return Err(Error::HasComponents);
        }
        let ordinal_index = arena
            .ordinals
            .binary_search_by_key(&ordinal, |entry| entry.0)
            .map_err(|_| Error::InvalidEntity)?;
        let arena = self.arena_mut(&handle.arena)?;
        Self::unlink_child(arena, handle.key);
        Self::remove_pending(arena, handle.key);
        arena.entities[handle.key.index].take();
        arena.ordinals[ordinal_index..].rotate_left(1);
        arena.ordinals.pop();
        arena.live_entities -= 1;
        arena.revision = revision;
        Ok(())
    }

    fn set_parent(
        &mut self,
        handle: &EntityHandle,
        parent: Option<&EntityHandle>,
    ) -> Result<(), Error> {
        let arena = self.arena(&handle.arena)?;
        let revision = arena.revision.checked_add(1).ok_or(Error::Capacity)?;
        Self::entity_in(arena, handle.key)?;
        let mut next = if let Some(parent) = parent {
            if !Weak::ptr_eq(&parent.arena.owner, &handle.arena.owner)
                || parent.arena.key != handle.arena.key
            {
                return Err(Error::InvalidEntity);
            }
            Self::entity_in(arena, parent.key)?;
            Some(parent.key)
        } else {
            None
        };
        let requested = next;
        while let Some(key) = next {
            if key == handle.key {
                return Err(Error::Cycle);
            }
            next = Self::entity_in(arena, key)?.parent;
        }
        let arena = self.arena_mut(&handle.arena)?;
        if arena.entities[handle.key.index].value.as_ref().unwrap().parent != requested {
            Self::queue_activation(arena, handle.key)?;
            Self::unlink_child(arena, handle.key);
            let next_sibling = requested
                .and_then(|key| arena.entities[key.index].value.as_ref().unwrap().first_child);
            let entity = arena.entities[handle.key.index].value.as_mut().unwrap();
            entity.parent = requested;
            entity.next_sibling = next_sibling;
            if let Some(parent) = requested {
                arena.entities[parent.index].value.as_mut().unwrap().first_child = Some(handle.key);
            }
        }
        arena.revision = revision;
        Ok(())
    }

    fn set_position(&mut self, handle: &EntityHandle, position: [f64; 2]) -> Result<(), Error> {
        self.entity(handle)?;
        let arena = self.arena_mut(&handle.arena)?;
        let revision = arena.revision.checked_add(1).ok_or(Error::Capacity)?;
        arena.entities[handle.key.index]
            .value
            .as_mut()
            .ok_or(Error::InvalidEntity)?
            .transform
            .local_position = position;
        arena.revision = revision;
        Ok(())
    }

    fn set_sprite(&mut self, handle: &RendererHandle, sprite: Option<Sprite>) -> Result<(), Error> {
        let arena = self.arena(&handle.arena)?;
        let component = arena
            .renderers
            .get(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidEntity)?;
        Self::entity_in(arena, component.owner)?;
        let old_bank = component.sprite.as_ref().map(|sprite| sprite.bank);
        let new_bank = sprite.as_ref().map(|sprite| sprite.bank);
        let arena = self.arena_mut(&handle.arena)?;
        let revision = arena.revision.checked_add(1).ok_or(Error::Capacity)?;
        if old_bank != new_bank {
            let reusable = match (old_bank, new_bank) {
                (Some(old), Some(new)) => {
                    let old_index = arena
                        .sprite_banks
                        .binary_search_by_key(&old, |entry| entry.0)
                        .expect("sprite bank index invariant");
                    match arena.sprite_banks.binary_search_by_key(&new, |entry| entry.0) {
                        Err(target) if arena.sprite_banks[old_index].1 == 1 => {
                            Some((old_index, target, new))
                        }
                        _ => None,
                    }
                }
                _ => None,
            };
            if let Some((old, target, bank)) = reusable {
                arena.sprite_banks[old].0 = bank;
                if target <= old {
                    arena.sprite_banks[target..=old].rotate_right(1);
                } else {
                    arena.sprite_banks[old..target].rotate_left(1);
                }
            } else {
                if let Some(bank) = new_bank {
                    match arena.sprite_banks.binary_search_by_key(&bank, |entry| entry.0) {
                        Ok(index) => arena.sprite_banks[index].1 += 1,
                        Err(index) => {
                            arena.sprite_banks.reserve(1).map_err(Error::Resource)?;
                            arena.sprite_banks.push((bank, 1)).map_err(Error::Resource)?;
                            arena.sprite_banks[index..].rotate_right(1);
                        }
                    }
                }
                if let Some(bank) = old_bank {
                    arena.remove_sprite_bank(bank);
                }
            }
        }
        let component = arena.renderers[handle.key.index].value.as_mut().unwrap();
        component.sprite = sprite.map(|sprite| {
            component.state = sprite.renderer_state();
            SpriteImage {
                glyph: sprite.glyph,
                palette: sprite.palette,
                bank: sprite.bank,
                flip_x: sprite.flip_x,
                flip_y: sprite.flip_y,
            }
        });
        arena.revision = revision;
        Ok(())
    }

    // The descriptor is valid only while its arena revision matches. It owns no
    // VM values, key list or component copy.
    fn query_with_sprite(&mut self, handle: &ArenaHandle) -> Result<ResultHandle, Error> {
        let arena = self.arena(handle)?;
        let reusable = arena.results.iter().position(|s| s.value.is_none() && !s.retired);
        if reusable.is_none() && arena.results.len() >= self.limits.results_per_arena.min(4096) {
            return Err(Error::Capacity);
        }
        let snapshot = QueryResult { revision: arena.revision };
        let arena = self.arena_mut(handle)?;
        let index = if let Some(index) = reusable {
            arena.results[index].value = Some(snapshot);
            index
        } else {
            arena.results.reserve(1).map_err(Error::Resource)?;
            arena.results.push(Slot::occupied(snapshot)).map_err(Error::Resource)?;
            arena.results.len() - 1
        };
        Ok(ResultHandle {
            arena: handle.clone(),
            key: Key { index, generation: arena.results[index].generation },
        })
    }

    fn result<'a>(&'a self, handle: &ResultHandle) -> Result<(&'a Arena, &'a QueryResult), Error> {
        let arena = self.arena(&handle.arena)?;
        let result = arena
            .results
            .get(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .and_then(|slot| slot.value.as_ref())
            .ok_or(Error::InvalidResult)?;
        if result.revision != arena.revision {
            return Err(Error::StaleResult);
        }
        Ok((arena, result))
    }

    fn count_sprites_in_bank(&self, handle: &ResultHandle, bank: i32) -> Result<usize, Error> {
        let (arena, _) = self.result(handle)?;
        Ok(arena.count_bank(bank).0)
    }

    // Stale results may always be released.
    fn release_result(&mut self, handle: &ResultHandle) -> Result<(), Error> {
        let arena = self.arena_mut(&handle.arena)?;
        let slot = arena
            .results
            .get_mut(handle.key.index)
            .filter(|slot| slot.generation == handle.key.generation)
            .ok_or(Error::InvalidResult)?;
        slot.take().ok_or(Error::InvalidResult)?;
        Ok(())
    }
}
