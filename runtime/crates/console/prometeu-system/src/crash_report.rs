use prometeu_bytecode::TrapInfo;
use prometeu_vm::VmInitError;
use std::fmt;
mod init_diagnostic;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CrashReport {
    VmTrap { trap: TrapInfo },
    VmPanic { message: String, pc: Option<u32> },
    VmInit { error: VmInitError },
}

impl CrashReport {
    /// Canonical machine facts; presentation and transport envelopes remain host-owned.
    pub fn diagnostic(&self) -> serde_json::Value {
        use serde_json::json;
        let mut result = json!({"kind":self.kind(),"pc":self.pc(),"summary":self.summary()});
        match self {
            Self::VmTrap { trap } => {
                result["trap"] = json!({"code":trap.code,"opcode":trap.opcode,
                "message":trap.message,"pc":trap.pc,"span":trap.span,"resource":trap.resource});
                if let Some(cause) = trap.cause_code {
                    result["trap"]["causeCode"] = json!(cause);
                }
            }
            Self::VmPanic { message, .. } => result["message"] = json!(message),
            Self::VmInit { .. } => {
                result["initError"] = self.init_diagnostic().expect("initialization report")
            }
        }
        result
    }
    /// The same machine fields serve headless and desktop transports.
    pub fn init_diagnostic(&self) -> Option<serde_json::Value> {
        match self {
            Self::VmInit { error } => Some(init_diagnostic::serialize(error)),
            _ => None,
        }
    }
    pub fn resource_failure(&self) -> Option<prometeu_bytecode::ResourceFailure> {
        match self {
            Self::VmTrap { trap } => trap.resource,
            Self::VmInit { error: VmInitError::RuntimeResourceLimit(resource) } => Some(*resource),
            _ => None,
        }
    }
    pub fn kind(&self) -> &'static str {
        match self {
            Self::VmTrap { .. } => "vm_trap",
            Self::VmPanic { .. } => "vm_panic",
            Self::VmInit { .. } => "vm_init",
        }
    }

    pub fn pc(&self) -> Option<u32> {
        match self {
            Self::VmTrap { trap } => Some(trap.pc),
            Self::VmPanic { pc, .. } => *pc,
            Self::VmInit { .. } => None,
        }
    }

    pub fn summary(&self) -> String {
        match self {
            Self::VmTrap { trap } => format!(
                "PVM Trap 0x{:08X} at PC 0x{:X} (opcode 0x{:04X}): {}",
                trap.code, trap.pc, trap.opcode, trap.message
            ),
            Self::VmPanic { message, pc: Some(pc) } => {
                format!("PVM Panic at PC 0x{:X}: {}", pc, message)
            }
            Self::VmPanic { message, pc: None } => format!("PVM Panic: {}", message),
            Self::VmInit { error } => format!("PVM Init Error: {:?}", error),
        }
    }

    pub fn log_body(
        &self,
        name: &str,
        category: &str,
        template: &str,
    ) -> Option<prometeu_hal::log::LogBody> {
        use prometeu_hal::log::{LogBody, LogValue};
        let mut fields = vec![
            ("kind", LogValue::String(self.kind().into())),
            ("summary", LogValue::String(self.summary())),
        ];
        if let Some(pc) = self.pc() {
            fields.push(("pc", LogValue::Uint64(u64::from(pc))));
        }
        if let Self::VmTrap { trap } = self {
            fields.push(("code", LogValue::Uint64(u64::from(trap.code))));
            fields.push(("opcode", LogValue::Int32(i32::from(trap.opcode))));
        }
        LogBody::native(name, category, template, fields, self.log_tag())
    }

    pub fn log_tag(&self) -> u16 {
        match self {
            Self::VmTrap { trap } => trap.code as u16,
            Self::VmPanic { .. } | Self::VmInit { .. } => 0,
        }
    }
}

impl fmt::Display for CrashReport {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.summary())
    }
}
