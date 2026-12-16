use super::*;
use crate::value_contract::{self, ValueError};

impl VirtualMachine {
    pub(super) fn temporary_slots(&self) -> usize {
        if self.validated_image.is_none() {
            return self.operand_stack.len();
        }
        let floor = self
            .call_stack
            .last()
            .map(|frame| {
                let function = &self.program.functions[frame.func_idx];
                frame.stack_base + function.param_slots as usize + function.local_slots as usize
            })
            .unwrap_or(0);
        self.operand_stack.len().saturating_sub(floor)
    }

    pub(super) fn value_error_code(error: ValueError) -> u32 {
        match error {
            ValueError::Type => TRAP_TYPE,
            ValueError::NonFinite => prometeu_bytecode::TRAP_NON_FINITE,
            ValueError::InvalidHandle => TRAP_INVALID_HANDLE,
            ValueError::NullReference => TRAP_NULL_REFERENCE,
            ValueError::Bounds => TRAP_OOB,
            ValueError::Resource(_) => TRAP_RESOURCE_LIMIT,
        }
    }

    pub(super) fn value_trap(
        &self,
        error: ValueError,
        opcode: OpCode,
        pc: u32,
    ) -> LogicalFrameEndingReason {
        if let ValueError::Resource(resource) = error {
            return self.resource_trap(resource, opcode, pc);
        }
        self.trap(
            Self::value_error_code(error),
            opcode as u16,
            format!("Invalid typed value: {error:?}"),
            pc,
        )
    }

    pub(super) fn check_signature_group(
        &self,
        function: usize,
        results: bool,
        values: &[Value],
    ) -> Result<(), (usize, ValueError)> {
        let Some(image) = &self.validated_image else {
            return Ok(());
        };
        let declaration =
            image.registry().declarations().functions.get(function).ok_or((0, ValueError::Type))?;
        let signature = &declaration.signature;
        let count = if results { signature.results.len() } else { signature.parameters.len() };
        let mut slot = 0;
        for index in 0..count {
            let ty = if results {
                signature.results[index]
            } else {
                signature.parameters[index].type_id
            };
            let width = image.registry().type_layout(ty).unwrap().storage.slots as usize;
            let end = slot + width;
            let values = values.get(slot..end).ok_or((slot, ValueError::Type))?;
            value_contract::validate(image.registry(), &self.heap, ty, values)
                .map_err(|e| (slot, e))?;
            slot = end;
        }
        if values.len() != slot {
            return Err((slot, ValueError::Type));
        }
        // Validate the complete signature before classifying numeric content.
        if let Some(slot) =
            values.iter().position(|v| matches!(v,Value::Float(x) if !crate::numeric::finite(*x)))
        {
            return Err((slot, ValueError::NonFinite));
        }
        Ok(())
    }
}
