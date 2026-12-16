use super::*;
use crate::value_contract::{self, ValueGroup};
use prometeu_bytecode::registry::TypeId;

impl VirtualMachine {
    pub(super) fn execute_reference(
        &mut self,
        opcode: OpCode,
        source: u32,
        target: u32,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        let image = self.validated_image.clone().ok_or_else(|| {
            self.trap(
                prometeu_bytecode::TRAP_ILLEGAL_INSTRUCTION,
                opcode as u16,
                "Instruction requires a validated Program Registry".into(),
                pc,
            )
        })?;
        let registry = image.registry();
        let source = TypeId(source);
        let target = TypeId(target);
        let consumed =
            registry.type_layout(source).expect("validated source TypeId").storage.slots as usize;
        let produced: usize = if opcode == OpCode::RefToTrait { 2 } else { 1 };
        if self.temporary_slots() < consumed {
            return Err(self.trap(
                TRAP_STACK_UNDERFLOW,
                opcode as u16,
                "Incomplete reference source group".into(),
                pc,
            ));
        }
        let growth = self
            .operand_stack
            .prepare_growth(produced.saturating_sub(consumed))
            .map_err(|e| self.resource_trap(e, opcode, pc))?;
        let base = self.operand_stack.len() - consumed;
        let values = &self.operand_stack[base..];
        let result = match opcode {
            OpCode::RefIsExact => {
                value_contract::ref_is_exact(registry, &self.heap, source, target, values)
                    .map(|yes| ValueGroup::new(&[Value::Boolean(yes)]))
            }
            OpCode::RefImplements => {
                value_contract::ref_implements(registry, &self.heap, source, target, values)
                    .map(|yes| ValueGroup::new(&[Value::Boolean(yes)]))
            }
            OpCode::RefToTrait => {
                value_contract::ref_to_trait(registry, &self.heap, source, target, values)
            }
            OpCode::RefCast => {
                value_contract::ref_cast(registry, &self.heap, source, target, values)
            }
            _ => unreachable!(),
        }
        .map_err(|e| self.value_trap(e, opcode, pc))?;
        self.operand_stack.commit_growth(growth);
        self.operand_stack.truncate(base);
        self.operand_stack
            .extend_from_slice(result.as_slice())
            .expect("result capacity reserved before evaluation");
        Ok(())
    }
}
