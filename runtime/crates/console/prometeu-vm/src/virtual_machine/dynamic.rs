use super::*;
use crate::value_contract::{self, ValueGroup};
use prometeu_bytecode::registry::TypeId;

impl VirtualMachine {
    pub(super) fn execute_dynamic(
        &mut self,
        opcode: OpCode,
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
        let target = TypeId(target);
        let width =
            registry.type_layout(target).expect("validated instruction TypeId").storage.slots
                as usize;
        let consumed = if opcode == OpCode::DynPack { width } else { 2 };
        let produced = match opcode {
            OpCode::DynPack => 2,
            OpCode::DynUnpack => width,
            OpCode::DynCanUnpack => 1,
            _ => unreachable!(),
        };
        if self.temporary_slots() < consumed {
            return Err(self.trap(
                TRAP_STACK_UNDERFLOW,
                opcode as u16,
                "Incomplete Dynamic source group".into(),
                pc,
            ));
        }
        // Keep source roots and provisional capacity until a complete result is
        // available. A refused box allocation cannot consume the source group.
        let growth = self
            .operand_stack
            .prepare_growth(produced.saturating_sub(consumed))
            .map_err(|e| self.resource_trap(e, opcode, pc))?;
        let base = self.operand_stack.len() - consumed;
        let values = &self.operand_stack[base..];
        let result = match opcode {
            OpCode::DynPack => {
                value_contract::pack_dynamic(registry, &mut self.heap, target, values)
            }
            OpCode::DynUnpack => {
                value_contract::unpack_dynamic(registry, &self.heap, target, values)
            }
            OpCode::DynCanUnpack => {
                value_contract::can_unpack_dynamic(registry, &self.heap, target, values)
                    .map(|yes| ValueGroup::new(&[Value::Boolean(yes)]))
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
