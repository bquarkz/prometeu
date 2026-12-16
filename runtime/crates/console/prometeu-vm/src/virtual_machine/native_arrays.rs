//! Narrow native access to typed arrays; no borrowed guest storage reaches IO workers.
use crate::heap::Heap;
use crate::value_contract::ValueError;
use prometeu_bytecode::registry::{BuiltinId, Registry, TypeKind};
use prometeu_bytecode::{HeapRef, Value};
use prometeu_hal::host_return::GuestByteArrays;
use prometeu_hal::vm_fault::VmFault;
use std::sync::Arc;

pub(super) struct SessionArrays<'a> {
    pub heap: &'a mut Heap,
    pub registry: Option<&'a Registry>,
    pub work: u64,
}
fn fault(error: ValueError) -> VmFault {
    match error {
        ValueError::Resource(r) => VmFault::ResourceLimit(r),
        other => VmFault::Trap(
            super::VirtualMachine::value_error_code(other),
            "Invalid native byte-array range/type/value".into(),
        ),
    }
}

impl GuestByteArrays for SessionArrays<'_> {
    fn charge_work(&mut self, work: u64) {
        self.work = self.work.saturating_add(work);
    }

    fn read_log_fields(&mut self, handle: HeapRef, max_bytes: usize) -> Option<Vec<Arc<str>>> {
        self.charge_work(1);
        let registry = self.registry?;
        let ty = self.heap.concrete_type(handle, registry).ok()?;
        let array = registry.type_layout(ty)?.array?;
        let element = &registry.declarations().types[array.element_type_id.0 as usize].kind;
        if !matches!(element, TypeKind::Builtin(BuiltinId::STRING | BuiltinId::DYNAMIC)) {
            return None;
        }
        let count = self.heap.typed_array_len(handle, registry).ok()?;
        if count > 16 {
            return None;
        }
        let mut remaining = max_bytes;
        let mut fields = Vec::with_capacity(count);
        for index in 0..count {
            self.charge_work(1);
            let value = self.heap.load_typed(registry, handle, index).ok()?;
            // PBS arrays store optional elements as validated Dynamic groups.
            let field = match value.as_slice() {
                [Value::String(field)] | [Value::Int64(_), Value::String(field)] => field,
                _ => return None,
            };
            remaining = remaining.checked_sub(field.len())?;
            fields.push(Arc::clone(field));
        }
        Some(fields)
    }

    fn validate(&mut self, handle: HeapRef, offset: usize, count: usize) -> Result<(), VmFault> {
        self.work += count.min(4096) as u64;
        let registry = self.registry.ok_or_else(|| fault(ValueError::Type))?;
        let ty = self.heap.concrete_type(handle, registry).map_err(fault)?;
        let array = registry
            .type_layout(ty)
            .and_then(|t| t.array)
            .ok_or_else(|| fault(ValueError::Type))?;
        if registry.declarations().types[array.element_type_id.0 as usize].kind
            != TypeKind::Builtin(BuiltinId::INT32)
        {
            return Err(fault(ValueError::Type));
        }
        let len = self.heap.typed_array_len(handle, registry).map_err(fault)?;
        if count > 4096 || offset.checked_add(count).is_none_or(|end| end > len) {
            return Err(fault(ValueError::Bounds));
        }
        Ok(())
    }
    fn read(&mut self, handle: HeapRef, offset: usize, target: &mut [u8]) -> Result<(), VmFault> {
        self.validate(handle, offset, target.len())?;
        let registry = self.registry.unwrap();
        for index in offset..offset + target.len() {
            if !matches!(
                self.heap.load_typed(registry, handle, index).map_err(fault)?.as_slice(),
                [Value::Int32(0..=255)]
            ) {
                return Err(fault(ValueError::Type));
            }
        }
        self.work += target.len() as u64;
        for (i, byte) in target.iter_mut().enumerate() {
            let value = self.heap.load_typed(registry, handle, offset + i).map_err(fault)?;
            let [Value::Int32(n)] = value.as_slice() else { unreachable!() };
            *byte = *n as u8;
        }
        Ok(())
    }
    fn write(&mut self, handle: HeapRef, offset: usize, bytes: &[u8]) -> Result<(), VmFault> {
        self.validate(handle, offset, bytes.len())?;
        let registry = self.registry.unwrap();
        for (i, &byte) in bytes.iter().enumerate() {
            self.heap
                .store_typed(registry, handle, offset + i, &[Value::Int32(byte as i32)])
                .map_err(fault)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::virtual_machine::{VirtualMachine, collection_test_support};
    use prometeu_bytecode::{assemble, registry::TypeId};

    #[test]
    fn log_fields_accept_present_pbs_strings_and_enforce_bounds() {
        let image = collection_test_support::load(&assemble("HALT").unwrap()).unwrap();
        let registry = image.registry();
        let mut vm = VirtualMachine::default();
        let direct = vm.heap.allocate_typed_array(registry.clone(), TypeId(14), 1).unwrap();
        let dynamic = vm.heap.allocate_typed_array(registry.clone(), TypeId(15), 2).unwrap();
        let oversized = vm.heap.allocate_typed_array(registry.clone(), TypeId(15), 17).unwrap();
        let wrong_type = vm.heap.allocate_typed_array(registry.clone(), TypeId(11), 0).unwrap();
        let field = Value::string("é");
        vm.heap.store_typed(registry, direct, 0, std::slice::from_ref(&field)).unwrap();
        vm.heap.store_typed(registry, dynamic, 0, &[Value::Int64(4), field.clone()]).unwrap();
        let mut access = SessionArrays { heap: &mut vm.heap, registry: Some(registry), work: 0 };
        assert_eq!(access.read_log_fields(direct, 2).unwrap(), [Arc::<str>::from("é")]);
        assert!(access.read_log_fields(dynamic, 4).is_none());
        assert!(access.read_log_fields(oversized, 4).is_none());
        assert!(access.read_log_fields(wrong_type, 4).is_none());

        // Dynamic is an implementation carrier. Only string payloads may cross.
        access.heap.store_typed(registry, dynamic, 1, &[Value::Int64(0), Value::Int32(1)]).unwrap();
        assert!(access.read_log_fields(dynamic, 4).is_none());
        access.heap.store_typed(registry, dynamic, 1, &[Value::Int64(4), field]).unwrap();
        assert!(access.read_log_fields(dynamic, 3).is_none());
        assert_eq!(
            access.read_log_fields(dynamic, 4).unwrap(),
            [Arc::<str>::from("é"), Arc::<str>::from("é")]
        );
        assert!(access.work >= 7);
    }
}
