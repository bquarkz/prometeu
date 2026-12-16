use super::*;
use crate::value_contract;
use prometeu_bytecode::registry::TypeId;

impl VirtualMachine {
    pub(super) fn execute_identity(
        &mut self,
        opcode: OpCode,
        left: u32,
        right: Option<u32>,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        let image = self.validated_image.clone().ok_or_else(|| {
            self.trap(
                prometeu_bytecode::TRAP_ILLEGAL_INSTRUCTION,
                opcode as u16,
                "Identity instruction requires a validated Registry".into(),
                pc,
            )
        })?;
        let registry = image.registry();
        let left = TypeId(left);
        let right = right.map(TypeId);
        let lw = registry.type_layout(left).unwrap().storage.slots as usize;
        let rw = right.map_or(0, |ty| registry.type_layout(ty).unwrap().storage.slots as usize);
        self.cycles += opcode.cycles() + (lw + rw) as u64;
        if self.temporary_slots() < lw + rw {
            return Err(self.trap(
                TRAP_STACK_UNDERFLOW,
                opcode as u16,
                "Incomplete identity operands".into(),
                pc,
            ));
        }
        let base = self.operand_stack.len() - lw - rw;
        let first = value_contract::identity_reference(
            registry,
            &self.heap,
            left,
            &self.operand_stack[base..base + lw],
        )
        .map_err(|e| self.value_trap(e, opcode, pc))?;
        let result = if let Some(ty) = right {
            let second = value_contract::identity_reference(
                registry,
                &self.heap,
                ty,
                &self.operand_stack[base + lw..],
            )
            .map_err(|e| self.value_trap(e, opcode, pc))?;
            Value::Boolean(first == second)
        } else {
            Value::Int64(crate::hashing::reference(first))
        };
        self.operand_stack.truncate(base);
        self.operand_stack.push(result).expect("identity result replaces existing inputs");
        Ok(())
    }
}
