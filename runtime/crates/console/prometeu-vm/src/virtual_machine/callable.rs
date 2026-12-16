//! Typed callable boundaries: validate and reserve before consuming any owner.
use super::*;
use crate::value_contract::{self, ValueError};
use prometeu_bytecode::registry::{FunctionId, Signature, TypeId, TypeKind};

impl VirtualMachine {
    pub(super) fn execute_callable(
        &mut self,
        op: OpCode,
        a: u32,
        b: u32,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        let image = self
            .validated_image
            .clone()
            .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
        let registry = image.registry();
        let width = match op {
            OpCode::MakeClosure => {
                registry.function_layout(FunctionId(a)).map_or(0, |f| u64::from(f.capture_slots))
            }
            OpCode::GetCapture => self
                .call_stack
                .last()
                .and_then(|f| registry.function_layout(FunctionId(f.func_idx as u32)))
                .and_then(|f| f.captures.get(a as usize))
                .map_or(0, |c| u64::from(c.slots)),
            _ => 0,
        };
        let cost = op.cycles().checked_add(width).ok_or_else(|| {
            self.resource_trap(
                self.budget.failure(
                    RuntimeResource::TemporaryBytes,
                    crate::resource_budget::ResourceReason::SizeOverflow,
                    u64::MAX,
                ),
                op,
                pc,
            )
        })?;
        self.cycles += cost;
        let end = self.operand_stack.len();
        match op {
            OpCode::MakeClosure => {
                let target = registry
                    .declarations()
                    .functions
                    .get(a as usize)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let TypeKind::Fn(signature) = &registry
                    .declarations()
                    .types
                    .get(b as usize)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?
                    .kind
                else {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                };
                if !signature.same_types(&target.signature) {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                }
                let layout = registry.function_layout(FunctionId(a)).unwrap();
                let count = layout.capture_slots as usize;
                self.callable_stack_check(count, op, pc)?;
                let base = end - count;
                for capture in &layout.captures {
                    let start = base + capture.slot_offset as usize;
                    value_contract::validate(
                        registry,
                        &self.heap,
                        capture.type_id,
                        &self.operand_stack[start..start + capture.slots as usize],
                    )
                    .map_err(|e| self.value_trap(e, op, pc))?;
                }
                let growth = self
                    .operand_stack
                    .prepare_growth(usize::from(count == 0))
                    .map_err(|e| self.resource_trap(e, op, pc))?;
                let instance = self
                    .heap
                    .alloc_typed_closure(a, TypeId(b), &self.operand_stack[base..])
                    .map_err(|e| self.resource_trap(e, op, pc))?;
                self.operand_stack.commit_growth(growth);
                self.operand_stack.truncate(base);
                self.operand_stack
                    .push(Value::HeapRef(instance))
                    .expect("reserved callable result");
            }
            OpCode::GetCapture => {
                let frame = self
                    .call_stack
                    .last()
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let owner =
                    frame.closure.ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let capture = registry
                    .function_layout(FunctionId(frame.func_idx as u32))
                    .and_then(|f| f.captures.get(a as usize))
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let range =
                    capture.slot_offset as usize..(capture.slot_offset + capture.slots) as usize;
                let values = self
                    .heap
                    .closure_env_slice(owner)
                    .and_then(|env| env.get(range))
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                value_contract::validate(registry, &self.heap, capture.type_id, values)
                    .map_err(|e| self.value_trap(e, op, pc))?;
                // Every logical stored group has at most three slots; clone owners before growth.
                let values = crate::value_contract::ValueGroup::new(values);
                let growth = self
                    .operand_stack
                    .prepare_growth(capture.slots as usize)
                    .map_err(|e| self.resource_trap(e, op, pc))?;
                self.operand_stack.commit_growth(growth);
                self.operand_stack
                    .extend_from_slice(values.as_slice())
                    .expect("reserved capture group");
            }
            OpCode::CallClosure => {
                let ty = TypeId(a);
                let decl = registry
                    .declarations()
                    .types
                    .get(a as usize)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let TypeKind::Fn(signature) = &decl.kind else {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                };
                let p = registry.type_layout(ty).unwrap().callable.as_ref().unwrap().parameter_slots
                    as usize;
                self.callable_stack_check(p + 1, op, pc)?;
                let closure = match self.operand_stack[end - 1] {
                    Value::Null => return Err(self.value_trap(ValueError::NullReference, op, pc)),
                    Value::HeapRef(r) => r,
                    _ => return Err(self.value_trap(ValueError::Type, op, pc)),
                };
                value_contract::validate(registry, &self.heap, ty, &self.operand_stack[end - 1..])
                    .map_err(|e| self.value_trap(e, op, pc))?;
                let target = self
                    .heap
                    .closure_fn_id(closure)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?
                    as usize;
                let declaration = registry
                    .declarations()
                    .functions
                    .get(target)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                if !signature.same_types(&declaration.signature) {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                }
                let layout = registry.function_layout(FunctionId(target as u32)).unwrap();
                if self.heap.closure_env_slice(closure).map(|v| v.len())
                    != Some(layout.capture_slots as usize)
                {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                }
                let base = end - p - 1;
                self.check_signature_group(target, false, &self.operand_stack[base..end - 1])
                    .map_err(|(_, e)| self.value_trap(e, op, pc))?;
                self.install_callable_frame(target, base, Some(closure), false, op, pc)?;
            }
            OpCode::CallTrait => {
                let TypeKind::Trait(methods) = &registry
                    .declarations()
                    .types
                    .get(a as usize)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?
                    .kind
                else {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                };
                let method = methods
                    .get(b as usize)
                    .ok_or_else(|| self.value_trap(ValueError::Type, op, pc))?;
                let p = registry.type_layout(TypeId(a)).unwrap().methods[b as usize].parameter_slots
                    as usize;
                self.callable_stack_check(p + 2, op, pc)?;
                let view = &self.operand_stack[end - 2..];
                value_contract::validate(registry, &self.heap, TypeId(a), view)
                    .map_err(|e| self.value_trap(e, op, pc))?;
                if matches!(view, [Value::Null, Value::Null]) {
                    return Err(self.value_trap(ValueError::NullReference, op, pc));
                }
                let implementation = value_contract::u32_carrier(&view[1])
                    .map_err(|e| self.value_trap(e, op, pc))?;
                let target = registry.declarations().implementations[implementation as usize]
                    .methods[b as usize]
                    .0 as usize;
                if !registry.declarations().functions[target].captures.is_empty() {
                    return Err(self.value_trap(ValueError::Type, op, pc));
                }
                let base = end - p - 2;
                self.check_callable_parameters(
                    &method.signature,
                    &self.operand_stack[base..end - 2],
                    op,
                    pc,
                )?;
                self.install_callable_frame(target, base, None, true, op, pc)?;
            }
            _ => unreachable!(),
        }
        Ok(())
    }

    fn callable_stack_check(
        &self,
        count: usize,
        op: OpCode,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        if self.temporary_slots() < count {
            Err(self.trap(
                TRAP_STACK_UNDERFLOW,
                op as u16,
                "Callable argument underflow".into(),
                pc,
            ))
        } else {
            Ok(())
        }
    }

    fn check_callable_parameters(
        &self,
        signature: &Signature,
        values: &[Value],
        op: OpCode,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        let registry = self.validated_image.as_ref().unwrap().registry();
        let mut at = 0;
        for parameter in &signature.parameters {
            let width = registry.type_layout(parameter.type_id).unwrap().storage.slots as usize;
            value_contract::validate(
                registry,
                &self.heap,
                parameter.type_id,
                &values[at..at + width],
            )
            .map_err(|e| self.value_trap(e, op, pc))?;
            at += width;
        }
        Ok(())
    }

    fn install_callable_frame(
        &mut self,
        target: usize,
        base: usize,
        closure: Option<HeapRef>,
        receiver_last: bool,
        op: OpCode,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        self.check_call_depth().map_err(|e| self.resource_trap(e, op, pc))?;
        let function = &self.program.functions[target];
        let locals = function.local_slots as usize;
        let code = function.code_offset as usize;
        let stack_growth = self
            .operand_stack
            .prepare_growth(locals.saturating_sub(1))
            .map_err(|e| self.resource_trap(e, op, pc))?;
        let frame_growth =
            self.call_stack.prepare_growth(1).map_err(|e| self.resource_trap(e, op, pc))?;
        self.operand_stack.commit_growth(stack_growth);
        self.call_stack.commit_growth(frame_growth);
        // Both call forms discard one carrier: Fn or ImplementationId.
        self.operand_stack.truncate(self.operand_stack.len() - 1);
        if receiver_last {
            self.operand_stack[base..].rotate_right(1);
        }
        for _ in 0..locals {
            self.operand_stack.push(Value::Null).expect("reserved locals");
        }
        self.call_stack
            .push(CallFrame {
                return_pc: self.pc as u32,
                stack_base: base,
                func_idx: target,
                closure,
            })
            .expect("reserved call frame");
        self.pc = code;
        Ok(())
    }
}
