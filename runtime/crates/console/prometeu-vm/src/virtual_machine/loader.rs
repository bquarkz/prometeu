use super::*;

impl VirtualMachine {
    /// Load only the bounded sealed-v1 image; failure leaves an empty halted session.
    pub fn initialize(&mut self, program_bytes: Vec<u8>) -> Result<(), VmInitError> {
        let caps = self.capabilities;
        let limits = self.budget.limits().clone();
        *self = Self::empty(limits.clone());
        self.capabilities = caps;
        let mut load = prometeu_bytecode::load_limits::LoadBudget::new(Default::default());
        let image = crate::ValidatedProgramImage::load(&program_bytes, &mut load, caps)?;
        *self = Self::from_image(image, limits);
        Ok(())
    }

    pub fn set_capabilities(&mut self, caps: prometeu_hal::syscalls::CapFlags) {
        self.capabilities = caps;
    }

    pub fn prepare_boot_call(&mut self) -> Result<(), VmInitError> {
        self.prepare_call_by_index(0, &[])
    }

    pub fn prepare_call(&mut self, entrypoint: &str) -> Result<(), VmInitError> {
        self.prepare_call_with_args(entrypoint, &[])
    }

    pub fn prepare_call_with_args(
        &mut self,
        entrypoint: &str,
        arguments: &[Value],
    ) -> Result<(), VmInitError> {
        let func_idx = if let Ok(idx) = entrypoint.parse::<usize>() {
            idx
        } else if let Some(image) = &self.validated_image {
            image
                .exports()
                .iter()
                .rfind(|export| export.symbol == entrypoint)
                .map(|export| export.func_idx as usize)
                .ok_or(VmInitError::EntrypointNotFound)?
        } else {
            self.program
                .exports
                .get(entrypoint)
                .map(|&idx| idx as usize)
                .ok_or(VmInitError::EntrypointNotFound)?
        };

        self.prepare_call_by_index(func_idx, arguments)
    }

    fn prepare_call_by_index(
        &mut self,
        func_idx: usize,
        arguments: &[Value],
    ) -> Result<(), VmInitError> {
        if self.lifecycle.is_some() || self.lifecycle_failure.is_some() {
            return Err(VmInitError::EntrypointNotFound);
        }
        #[cfg(not(test))]
        if self.validated_image.is_none() {
            return Err(VmInitError::EntrypointNotFound);
        }
        if let Some(image) = &self.validated_image {
            if image
                .registry()
                .declarations()
                .functions
                .get(func_idx)
                .is_some_and(|f| !f.captures.is_empty())
            {
                return Err(prometeu_bytecode::load_limits::LoadFailure::new(
                    prometeu_bytecode::load_limits::LoadCode::InvalidEntrypoint,
                    prometeu_bytecode::load_limits::LoadReason::CapturedDirectCall,
                )
                .in_function(func_idx as u32, None)
                .into());
            }
            self.check_signature_group(func_idx, false, arguments).map_err(|(slot, error)| {
                if self.program.functions.get(func_idx).is_none() {
                    VmInitError::EntrypointNotFound
                } else {
                    VmInitError::EntrypointArgumentsInvalid {
                        function: func_idx as u32,
                        slot: slot as u32,
                        trap_code: Self::value_error_code(error),
                    }
                }
            })?;
        }
        self.budget.check(RuntimeResource::CallDepth, 1)?;
        let mut imported = BudgetVec::new(&self.budget, RuntimeResource::TemporaryBytes);
        if self.validated_image.is_some() {
            imported.reserve(arguments.len())?;
            for value in arguments {
                imported.push(self.import_string_value(value)?)?;
            }
        }
        let callee = self.program.functions.get(func_idx).cloned().unwrap_or_default();
        let total_slots = callee.param_slots as usize + callee.local_slots as usize;
        let stack_growth = self
            .operand_stack
            .prepare_growth(total_slots.saturating_sub(self.operand_stack.len()))?;
        let frame_growth =
            self.call_stack.prepare_growth(1usize.saturating_sub(self.call_stack.len()))?;
        self.operand_stack.commit_growth(stack_growth);
        self.call_stack.commit_growth(frame_growth);
        self.pc = callee.code_offset as usize;
        self.halted = false;

        self.operand_stack.clear();
        self.call_stack.clear();

        if let Some(func) = self.program.functions.get(func_idx) {
            let typed = self.validated_image.is_some();
            if typed {
                self.operand_stack.extend_from_slice(&imported)?;
            }
            let null_slots =
                func.local_slots as usize + if typed { 0 } else { func.param_slots as usize };
            for _ in 0..null_slots {
                self.operand_stack.push(Value::Null)?;
            }
        }

        self.call_stack.push(CallFrame {
            return_pc: self.program.rom.len() as u32,
            stack_base: 0,
            func_idx,
            closure: None,
        })?;

        Ok(())
    }
}
