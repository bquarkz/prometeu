//! Compact native field/element storage backed by resolved Registry layouts.
//! No collection opcodes: consumers use indices and the shared value contract.
mod allocation;
use crate::resource_budget::{ResourceReason, RuntimeBudget, RuntimeResource as Q};
use crate::value_contract::{ValueError, ValueGroup, u32_carrier};
use allocation::Allocation;
use prometeu_bytecode::registry::{
    BuiltinId as B, DynamicSlot, Ownership, Registry, StringSlot, TypeId, TypeKind,
};
use prometeu_bytecode::{HeapRef, Value};
use std::sync::Arc;

#[repr(C)]
#[derive(Debug, Clone, Copy)]
struct TraitSlot {
    receiver: HeapRef,
    implementation: u32,
    padding: u32,
}
#[repr(C)]
#[derive(Debug, Clone, Copy)]
struct PixelSlot {
    x: i64,
    y: i64,
    color: u32,
    padding: u32,
}
#[derive(Debug)]
pub(crate) struct TypedStorage {
    registry: Arc<Registry>,
    type_id: TypeId,
    // None for a Struct instance, Some(count) for an Array instance.
    count: Option<usize>,
    initialized: usize,
    data: Allocation,
}
impl TypedStorage {
    pub fn new_struct(
        registry: Arc<Registry>,
        type_id: TypeId,
        budget: &RuntimeBudget,
    ) -> Result<Self, ValueError> {
        let layout = registry
            .type_layout(type_id)
            .and_then(|l| l.instance.as_ref())
            .ok_or(ValueError::Type)?;
        let data = Allocation::new(layout.size, layout.alignment, budget)?;
        let mut storage = Self { registry, type_id, count: None, initialized: 0, data };
        storage.initialize();
        Ok(storage)
    }
    pub fn new_array(
        registry: Arc<Registry>,
        type_id: TypeId,
        count: u32,
        budget: &RuntimeBudget,
    ) -> Result<Self, ValueError> {
        let layout = registry.type_layout(type_id).and_then(|l| l.array).ok_or(ValueError::Type)?;
        let size = layout
            .stride
            .checked_mul(count as usize)
            .ok_or_else(|| budget.failure(Q::GuestBytes, ResourceReason::SizeOverflow, u64::MAX))?;
        let data = Allocation::new(size, layout.element_alignment, budget)?;
        let mut storage =
            Self { registry, type_id, count: Some(count as usize), initialized: 0, data };
        storage.initialize();
        Ok(storage)
    }
    pub fn registry(&self) -> &Registry {
        &self.registry
    }
    pub fn type_id(&self) -> TypeId {
        self.type_id
    }
    pub fn bytes(&self) -> u64 {
        self.data.bytes()
    }
    pub fn len(&self) -> usize {
        self.count.unwrap_or_else(|| {
            self.registry.type_layout(self.type_id).unwrap().instance.as_ref().unwrap().fields.len()
        })
    }
    fn slot(&self, index: usize) -> Result<(TypeId, usize), ValueError> {
        if index >= self.len() {
            return Err(ValueError::Bounds);
        }
        let layout = self.registry.type_layout(self.type_id).unwrap();
        if let Some(array) = layout.array {
            Ok((array.element_type_id, array.stride * index))
        } else {
            let field = layout.instance.as_ref().unwrap().fields[index];
            Ok((field.type_id, field.offset))
        }
    }
    pub fn slot_type(&self, index: usize) -> Result<TypeId, ValueError> {
        self.slot(index).map(|s| s.0)
    }

    fn initialize(&mut self) {
        for index in 0..self.len() {
            let (ty, offset) = self.slot(index).unwrap();
            // SAFETY: fresh resolved nonoverlapping field/element, no publication
            // until every native value is constructed. Count advances only after init.
            unsafe {
                match self.registry.declarations().types[ty.0 as usize].kind {
                    TypeKind::Struct(_)
                    | TypeKind::Array(_)
                    | TypeKind::Fn(_)
                    | TypeKind::Builtin(B::RANDOM) => self.data.init(offset, HeapRef::NULL),
                    TypeKind::Trait(_) => self.data.init(
                        offset,
                        TraitSlot { receiver: HeapRef::NULL, implementation: 0, padding: 0 },
                    ),
                    TypeKind::Builtin(id) => match id {
                        B::INT32 => self.data.init(offset, 0_i32),
                        B::NATIVE_REF => self.data.init(offset, prometeu_bytecode::NativeRef::NULL),
                        B::ROM_REF => self.data.init(offset, prometeu_bytecode::RomRef::default()),
                        B::ROM_MAP_STR_I32 | B::ROM_MAP_STR_REF | B::ROM_ARRAY_REF => {
                            self.data.init(offset, prometeu_bytecode::RomCollection::default())
                        }
                        B::ROM_ARRAY_I32 => {
                            self.data.init(offset, prometeu_bytecode::RomArray::default())
                        }
                        B::INT64 => self.data.init(offset, 0_i64),
                        B::FLOAT => self.data.init(offset, 0_f64),
                        B::BOOL => self.data.init(offset, 0_u8),
                        B::COLOR => self.data.init(offset, 0_u32),
                        B::VEC2 => self.data.init(offset, [0_f64; 2]),
                        B::PIXEL => {
                            self.data.init(offset, PixelSlot { x: 0, y: 0, color: 0, padding: 0 })
                        }
                        B::STRING => self.data.init::<StringSlot>(offset, None),
                        B::DYNAMIC => self.data.init(offset, DynamicSlot::default()),
                        _ => unreachable!("resolved builtin"),
                    },
                }
            }
            self.initialized += 1;
        }
    }
    pub fn read(&self, index: usize) -> Result<ValueGroup, ValueError> {
        let (ty, offset) = self.slot(index)?;
        // SAFETY: private backing storage was initialized according to this exact
        // immutable Registry. Only matching typed writes can change its contents.
        let result = unsafe {
            match self.registry.declarations().types[ty.0 as usize].kind {
                TypeKind::Struct(_)
                | TypeKind::Array(_)
                | TypeKind::Fn(_)
                | TypeKind::Builtin(B::RANDOM) => {
                    let r = *self.data.get::<HeapRef>(offset);
                    ValueGroup::new(&[if r.is_null() { Value::Null } else { Value::HeapRef(r) }])
                }
                TypeKind::Trait(_) => {
                    let t = self.data.get::<TraitSlot>(offset);
                    if t.receiver.is_null() {
                        if t.implementation != 0 {
                            return Err(ValueError::Type);
                        }
                        ValueGroup::new(&[Value::Null, Value::Null])
                    } else {
                        ValueGroup::new(&[
                            Value::HeapRef(t.receiver),
                            Value::Int64(t.implementation.into()),
                        ])
                    }
                }
                TypeKind::Builtin(id) => match id {
                    B::INT32 => ValueGroup::new(&[Value::Int32(*self.data.get(offset))]),
                    B::NATIVE_REF => {
                        let r = *self.data.get::<prometeu_bytecode::NativeRef>(offset);
                        ValueGroup::new(&[if r.is_null() {
                            Value::Null
                        } else {
                            Value::NativeRef(r)
                        }])
                    }
                    B::ROM_REF => ValueGroup::new(&[Value::RomRef(*self.data.get(offset))]),
                    B::ROM_ARRAY_I32 => ValueGroup::new(&[Value::RomArray(*self.data.get(offset))]),
                    B::ROM_MAP_STR_I32 => ValueGroup::new(&[Value::RomMap(*self.data.get(offset))]),
                    B::ROM_MAP_STR_REF => {
                        ValueGroup::new(&[Value::RomRefMap(*self.data.get(offset))])
                    }
                    B::ROM_ARRAY_REF => {
                        ValueGroup::new(&[Value::RomRefArray(*self.data.get(offset))])
                    }
                    B::INT64 => ValueGroup::new(&[Value::Int64(*self.data.get(offset))]),
                    B::FLOAT => ValueGroup::new(&[Value::Float(*self.data.get(offset))]),
                    B::BOOL => match *self.data.get::<u8>(offset) {
                        0 => ValueGroup::new(&[Value::Boolean(false)]),
                        1 => ValueGroup::new(&[Value::Boolean(true)]),
                        _ => return Err(ValueError::Type),
                    },
                    B::COLOR => {
                        ValueGroup::new(&[Value::Int64((*self.data.get::<u32>(offset)).into())])
                    }
                    B::VEC2 => {
                        let [x, y] = *self.data.get::<[f64; 2]>(offset);
                        ValueGroup::new(&[Value::Float(x), Value::Float(y)])
                    }
                    B::PIXEL => {
                        let p = self.data.get::<PixelSlot>(offset);
                        ValueGroup::new(&[
                            Value::Int64(p.x),
                            Value::Int64(p.y),
                            Value::Int64(p.color.into()),
                        ])
                    }
                    B::STRING => ValueGroup::new(&[self
                        .data
                        .get::<StringSlot>(offset)
                        .as_ref()
                        .map_or(Value::Null, |s| Value::String(s.clone()))]),
                    B::DYNAMIC => {
                        let d = self.data.get::<DynamicSlot>(offset);
                        ValueGroup::new(&[
                            d.type_id.map_or(Value::Null, |t| Value::Int64(t.0.into())),
                            d.payload.clone(),
                        ])
                    }
                    _ => unreachable!("resolved builtin"),
                },
            }
        };
        Ok(result)
    }

    /// Heap validates the complete group and provenance before calling this.
    /// All matching checks/conversions happen before replacement, so an error
    /// preserves both the old value and its native owners.
    pub fn write_validated(&mut self, index: usize, values: &[Value]) -> Result<(), ValueError> {
        let (ty, offset) = self.slot(index)?;
        // SAFETY: each arm uses the same resident type as initialize/read/drop;
        // &mut self gives exclusive access. Native assignment drops exactly once.
        unsafe {
            match (&self.registry.declarations().types[ty.0 as usize].kind, values) {
                (
                    TypeKind::Struct(_)
                    | TypeKind::Array(_)
                    | TypeKind::Fn(_)
                    | TypeKind::Builtin(B::RANDOM),
                    [Value::Null],
                ) => self.data.replace(offset, HeapRef::NULL),
                (
                    TypeKind::Struct(_)
                    | TypeKind::Array(_)
                    | TypeKind::Fn(_)
                    | TypeKind::Builtin(B::RANDOM),
                    [Value::HeapRef(r)],
                ) => self.data.replace(offset, *r),
                (TypeKind::Trait(_), [Value::Null, Value::Null]) => self.data.replace(
                    offset,
                    TraitSlot { receiver: HeapRef::NULL, implementation: 0, padding: 0 },
                ),
                (TypeKind::Trait(_), [Value::HeapRef(r), id]) => self.data.replace(
                    offset,
                    TraitSlot { receiver: *r, implementation: u32_carrier(id)?, padding: 0 },
                ),
                (TypeKind::Builtin(B::INT32), [Value::Int32(v)]) => self.data.replace(offset, *v),
                (TypeKind::Builtin(B::NATIVE_REF), [Value::Null]) => {
                    self.data.replace(offset, prometeu_bytecode::NativeRef::NULL)
                }
                (TypeKind::Builtin(B::NATIVE_REF), [Value::NativeRef(v)]) => {
                    self.data.replace(offset, *v)
                }
                (TypeKind::Builtin(B::ROM_MAP_STR_I32), [Value::RomMap(view)])
                | (TypeKind::Builtin(B::ROM_MAP_STR_REF), [Value::RomRefMap(view)])
                | (TypeKind::Builtin(B::ROM_ARRAY_REF), [Value::RomRefArray(view)]) => {
                    self.data.replace(offset, *view)
                }
                (TypeKind::Builtin(B::ROM_ARRAY_I32), [Value::RomArray(r)]) => {
                    self.data.replace(offset, *r)
                }
                (TypeKind::Builtin(B::ROM_REF), [Value::RomRef(r)]) => {
                    self.data.replace(offset, *r)
                }
                (TypeKind::Builtin(B::INT64), [Value::Int64(v)]) => self.data.replace(offset, *v),
                (TypeKind::Builtin(B::FLOAT), [Value::Float(v)]) => self.data.replace(offset, *v),
                (TypeKind::Builtin(B::BOOL), [Value::Boolean(v)]) => {
                    self.data.replace(offset, u8::from(*v))
                }
                (TypeKind::Builtin(B::COLOR), [v]) => self.data.replace(offset, u32_carrier(v)?),
                (TypeKind::Builtin(B::VEC2), [Value::Float(x), Value::Float(y)]) => {
                    self.data.replace(offset, [*x, *y])
                }
                (TypeKind::Builtin(B::PIXEL), [Value::Int64(x), Value::Int64(y), color]) => {
                    self.data.replace(
                        offset,
                        PixelSlot { x: *x, y: *y, color: u32_carrier(color)?, padding: 0 },
                    )
                }
                (TypeKind::Builtin(B::STRING), [Value::Null]) => {
                    self.data.replace::<StringSlot>(offset, None)
                }
                (TypeKind::Builtin(B::STRING), [Value::String(s)]) => {
                    self.data.replace::<StringSlot>(offset, Some(s.clone()))
                }
                (TypeKind::Builtin(B::DYNAMIC), [tag, payload]) => {
                    let type_id = if matches!(tag, Value::Null) {
                        None
                    } else {
                        Some(TypeId(u32_carrier(tag)?))
                    };
                    self.data.replace(offset, DynamicSlot { type_id, payload: payload.clone() });
                }
                _ => return Err(ValueError::Type),
            }
        }
        Ok(())
    }

    /// Iterates only resolved ownership-map entries; padding/scalar fields are
    /// never interpreted as references. No temporary root buffer is allocated.
    pub fn root_count(&self) -> usize {
        let layout = self.registry.type_layout(self.type_id).unwrap();
        if let Some(array) = layout.array {
            let owner = self.registry.type_layout(array.element_type_id).unwrap().storage.ownership;
            if matches!(
                owner,
                Ownership::GuestReference | Ownership::TraitReceiver | Ownership::Dynamic
            ) {
                self.len()
            } else {
                0
            }
        } else {
            layout.instance.as_ref().unwrap().owned_fields.len()
        }
    }
    pub fn root_at(&self, index: usize) -> Option<HeapRef> {
        assert!(index < self.root_count());
        let layout = self.registry.type_layout(self.type_id).unwrap();
        let (offset, ownership) = if let Some(array) = layout.array {
            (
                index * array.stride,
                self.registry.type_layout(array.element_type_id).unwrap().storage.ownership,
            )
        } else {
            let field = layout.instance.as_ref().unwrap().owned_fields[index];
            (field.offset, field.ownership)
        };
        // SAFETY: private caller indexes the resolved map within root_count();
        // resident native values were all constructed before heap publication.
        let reference = unsafe {
            match ownership {
                Ownership::GuestReference => Some(*self.data.get::<HeapRef>(offset)),
                Ownership::TraitReceiver => Some(self.data.get::<TraitSlot>(offset).receiver),
                Ownership::Dynamic => {
                    crate::roots::value_heap_ref(&self.data.get::<DynamicSlot>(offset).payload)
                }
                _ => None,
            }
        };
        reference.filter(|r| !r.is_null())
    }
}
impl Drop for TypedStorage {
    fn drop(&mut self) {
        let layout = self.registry.type_layout(self.type_id).unwrap();
        if let Some(array) = layout.array {
            let ownership =
                self.registry.type_layout(array.element_type_id).unwrap().storage.ownership;
            if !matches!(ownership, Ownership::NativeString | Ownership::Dynamic) {
                return;
            }
            for index in 0..self.initialized {
                drop_native(&mut self.data, index * array.stride, ownership);
            }
        } else {
            let instance = layout.instance.as_ref().unwrap();
            // An interrupted constructor owns only the prefix before this offset.
            let end = instance.fields.get(self.initialized).map_or(instance.size, |f| f.offset);
            for field in &instance.owned_fields {
                if field.offset >= end {
                    break;
                }
                drop_native(&mut self.data, field.offset, field.ownership);
            }
        }
    }
}
fn drop_native(data: &mut Allocation, offset: usize, ownership: Ownership) {
    // SAFETY: caller visits each initialized native ownership-map entry once.
    // Allocation::drop deallocates the backing memory only after this traversal.
    unsafe {
        match ownership {
            Ownership::NativeString => data.drop_at::<StringSlot>(offset),
            Ownership::Dynamic => data.drop_at::<DynamicSlot>(offset),
            _ => {}
        }
    }
}

#[cfg(test)]
pub(crate) mod tests;

#[cfg(test)]
mod ownership_tests;

#[cfg(test)]
pub(crate) use allocation::refuse_next_allocation;
