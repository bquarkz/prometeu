use super::*;

impl VirtualMachine {
    pub(super) fn check_call_depth(&self) -> Result<(), ResourceFailure> {
        let depth = self.call_stack.len().checked_add(1).ok_or_else(|| {
            self.budget.failure(
                RuntimeResource::CallDepth,
                crate::resource_budget::ResourceReason::SizeOverflow,
                u64::MAX,
            )
        })?;
        self.budget.check(RuntimeResource::CallDepth, depth as u64)
    }

    pub(super) fn resource_trap(
        &self,
        error: ResourceFailure,
        opcode: OpCode,
        pc: u32,
    ) -> LogicalFrameEndingReason {
        let mut trap =
            self.program.create_trap(TRAP_RESOURCE_LIMIT, opcode as u16, error.to_string(), pc);
        trap.resource = Some(error);
        LogicalFrameEndingReason::Trap(trap)
    }

    pub fn trap(
        &self,
        code: u32,
        opcode: u16,
        message: String,
        pc: u32,
    ) -> LogicalFrameEndingReason {
        LogicalFrameEndingReason::Trap(self.program.create_trap(code, opcode, message, pc))
    }

    pub fn push(&mut self, val: Value) -> Result<(), VmFault> {
        if matches!(&val,Value::Float(x) if !crate::numeric::finite(*x)) {
            return Err(VmFault::Trap(
                prometeu_bytecode::TRAP_NON_FINITE,
                "Native stack import contains a non-finite Float".into(),
            ));
        }
        let growth = self.operand_stack.prepare_growth(1).map_err(VmFault::ResourceLimit)?;
        let val = self.import_string_value(&val).map_err(VmFault::ResourceLimit)?;
        self.operand_stack.commit_growth(growth);
        self.operand_stack.push(val).map_err(VmFault::ResourceLimit)
    }

    pub(super) fn push_trap(
        &mut self,
        val: Value,
        opcode: OpCode,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        // Interpreter copies already belong to the current image/session;
        // native imports use the public push boundary instead.
        self.operand_stack.push(val).map_err(|e| self.resource_trap(e, opcode, pc))
    }

    pub(crate) fn pop(&mut self) -> Result<Value, String> {
        if self.temporary_slots() == 0 {
            return Err("Stack underflow".into());
        }
        self.operand_stack.pop().ok_or_else(|| "Stack underflow".into())
    }

    pub fn pop_number(&mut self) -> Result<f64, String> {
        let val = self.pop()?;
        val.as_float().ok_or_else(|| "Expected number".into())
    }

    pub fn pop_integer(&mut self) -> Result<i64, String> {
        let val = self.pop()?;
        if let Value::Boolean(b) = val {
            return Ok(if b { 1 } else { 0 });
        }
        val.as_integer().ok_or_else(|| "Expected integer".into())
    }

    pub(crate) fn peek(&self) -> Result<&Value, String> {
        if self.temporary_slots() == 0 {
            return Err("Stack underflow".into());
        }
        self.operand_stack.last().ok_or_else(|| "Stack underflow".into())
    }

    pub(super) fn pop_trap<S: Into<String>>(
        &mut self,
        opcode: OpCode,
        pc: u32,
        message: S,
    ) -> Result<Value, LogicalFrameEndingReason> {
        self.pop().map_err(|_| self.trap(TRAP_STACK_UNDERFLOW, opcode as u16, message.into(), pc))
    }

    pub(super) fn peek_trap<S: Into<String>>(
        &self,
        opcode: OpCode,
        pc: u32,
        message: S,
    ) -> Result<&Value, LogicalFrameEndingReason> {
        self.peek().map_err(|_| self.trap(TRAP_STACK_UNDERFLOW, opcode as u16, message.into(), pc))
    }

    pub(super) fn binary_op<F>(
        &mut self,
        opcode: OpCode,
        start_pc: u32,
        f: F,
    ) -> Result<(), LogicalFrameEndingReason>
    where
        F: FnOnce(Value, Value) -> Result<Value, OpError>,
    {
        let b = self.pop().map_err(|_| {
            self.trap(
                TRAP_STACK_UNDERFLOW,
                opcode as u16,
                format!("{:?} requires two operands", opcode),
                start_pc,
            )
        })?;
        let a = self.pop().map_err(|_| {
            self.trap(
                TRAP_STACK_UNDERFLOW,
                opcode as u16,
                format!("{:?} requires two operands", opcode),
                start_pc,
            )
        })?;
        match f(a, b) {
            Ok(res) => {
                self.push_trap(res, opcode, start_pc)?;
                Ok(())
            }
            Err(OpError::Trap(code, msg)) => Err(self.trap(code, opcode as u16, msg, start_pc)),
        }
    }
}
