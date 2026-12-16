use super::*;

impl VirtualMachine {
    pub fn run_budget(
        &mut self,
        budget: u64,
        native: &mut dyn NativeInterface,
        ctx: &mut HostContext,
    ) -> Result<BudgetReport, String> {
        if let Some(reason) = &self.lifecycle_failure {
            return Ok(BudgetReport { cycles_used: 0, steps_executed: 0, reason: reason.clone() });
        }
        let budget =
            if self.lifecycle.is_some() { budget.min(Self::LIFECYCLE_SLICE) } else { budget };
        let start_cycles = self.cycles;
        let mut steps_executed = 0;
        let mut ending_reason: Option<LogicalFrameEndingReason> = None;

        while (self.cycles - start_cycles) < budget
            && !self.halted
            && self.pc < self.program.rom.len()
        {
            let already_reported =
                self.lifecycle.as_ref().map_or(self.breakpoint_resume == Some(self.pc), |call| {
                    call.breakpoint == Some(self.pc)
                });
            if self.breakpoints.contains(&self.pc) && !already_reported {
                if let Some(call) = &mut self.lifecycle {
                    call.breakpoint = Some(self.pc);
                } else {
                    self.breakpoint_resume = Some(self.pc);
                }
                ending_reason = Some(LogicalFrameEndingReason::Breakpoint);
                break;
            }

            let pc_before = self.pc;
            let cycles_before = self.cycles;

            if let Err(reason) = self.step(native, ctx) {
                ending_reason = Some(reason);
                break;
            }
            steps_executed += 1;

            if self.pc == pc_before && self.cycles == cycles_before && !self.halted {
                ending_reason = Some(LogicalFrameEndingReason::Panic(format!(
                    "VM stuck at PC 0x{:08X}",
                    self.pc
                )));
                break;
            }
        }

        if ending_reason.is_none() {
            ending_reason = Some(if self.halted {
                LogicalFrameEndingReason::Halted
            } else if self.pc >= self.program.rom.len() {
                LogicalFrameEndingReason::EndOfRom
            } else {
                LogicalFrameEndingReason::BudgetExhausted
            });
        }

        Ok(BudgetReport {
            cycles_used: self.cycles - start_cycles,
            steps_executed,
            reason: ending_reason.unwrap(),
        })
    }

    pub fn run_frames(
        &mut self,
        frames: u64,
        budget_per_slice: u64,
        native: &mut dyn NativeInterface,
        ctx: &mut HostContext,
    ) -> Result<Vec<BudgetReport>, String> {
        assert!(budget_per_slice > 0, "budget_per_slice must be > 0");

        let mut out = Vec::new();
        let mut frames_done = 0u64;
        while frames_done < frames {
            let rep = self.run_budget(budget_per_slice, native, ctx)?;
            let terminal = matches!(
                rep.reason,
                LogicalFrameEndingReason::LifecycleComplete
                    | LogicalFrameEndingReason::Halted
                    | LogicalFrameEndingReason::EndOfRom
                    | LogicalFrameEndingReason::Panic(_)
                    | LogicalFrameEndingReason::Trap(_)
                    | LogicalFrameEndingReason::Breakpoint
            );

            let is_frame_end = matches!(rep.reason, LogicalFrameEndingReason::FrameSync);
            out.push(rep);

            if terminal {
                break;
            }
            if is_frame_end {
                frames_done += 1;
            }
        }
        Ok(out)
    }

    pub fn run_ticks(
        &mut self,
        ticks: u64,
        budget_per_slice: u64,
        native: &mut dyn NativeInterface,
        ctx: &mut HostContext,
    ) -> Result<Vec<BudgetReport>, String> {
        self.run_frames(ticks, budget_per_slice, native, ctx)
    }

    pub fn run_until_halt(
        &mut self,
        budget_per_slice: u64,
        native: &mut dyn NativeInterface,
        ctx: &mut HostContext,
    ) -> Result<Vec<BudgetReport>, String> {
        assert!(budget_per_slice > 0, "budget_per_slice must be > 0");

        let mut out = Vec::new();
        loop {
            let rep = self.run_budget(budget_per_slice, native, ctx)?;
            let terminal = matches!(
                rep.reason,
                LogicalFrameEndingReason::LifecycleComplete
                    | LogicalFrameEndingReason::Halted
                    | LogicalFrameEndingReason::EndOfRom
                    | LogicalFrameEndingReason::Panic(_)
                    | LogicalFrameEndingReason::Trap(_)
                    | LogicalFrameEndingReason::Breakpoint
            );
            out.push(rep);
            if terminal {
                break;
            }
        }
        Ok(out)
    }
}
