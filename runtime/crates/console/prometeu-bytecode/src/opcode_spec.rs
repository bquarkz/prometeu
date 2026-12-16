use crate::opcode::OpCode;

/// Specification for a single OpCode.
/// All JMP/JMP_IF_* immediate are u32 absolute offsets from function start.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OpcodeSpec {
    pub name: &'static str,
    pub imm_bytes: u8, // immediate payload size (decode)
    /// None requires Registry resolution; it never means zero slots.
    pub pops: Option<u16>, // slots popped
    /// None requires Registry resolution; it never means zero slots.
    pub pushes: Option<u16>, // slots pushed
    pub is_branch: bool, // has a control-flow target
    pub is_terminator: bool, // ends basic block: JMP/RET/TRAP/HALT
    pub may_trap: bool, // runtime trap possible
    /// Marks this opcode as a VM safepoint. Used by GC policies. Last-root RET is also a contextual GC opportunity.
    pub is_safepoint: bool,
}

pub trait OpCodeSpecExt {
    fn spec(&self) -> OpcodeSpec;
    /// These instructions cannot be verified from slot-only ExecutionFunction.
    fn requires_registry(&self) -> bool {
        self.spec().pops.is_none() || self.spec().pushes.is_none()
    }
}

impl OpCodeSpecExt for OpCode {
    fn spec(&self) -> OpcodeSpec {
        match self {
            OpCode::Nop => OpcodeSpec {
                name: "NOP",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Halt => OpcodeSpec {
                name: "HALT",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: true,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Jmp => OpcodeSpec {
                name: "JMP",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: true,
                is_terminator: true,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::JmpIfFalse => OpcodeSpec {
                name: "JMP_IF_FALSE",
                imm_bytes: 4,
                pops: Some(1),
                pushes: Some(0),
                is_branch: true,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::JmpIfTrue => OpcodeSpec {
                name: "JMP_IF_TRUE",
                imm_bytes: 4,
                pops: Some(1),
                pushes: Some(0),
                is_branch: true,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Trap => OpcodeSpec {
                name: "TRAP",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: true,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::TrapCause => OpcodeSpec {
                name: "TRAP_CAUSE",
                imm_bytes: 2,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: true,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::PushConst => OpcodeSpec {
                name: "PUSH_CONST",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Pop => OpcodeSpec {
                name: "POP",
                imm_bytes: 0,
                pops: Some(1),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::PopN => OpcodeSpec {
                name: "POP_N",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Dup => OpcodeSpec {
                name: "DUP",
                imm_bytes: 0,
                pops: Some(1),
                pushes: Some(2),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Swap => OpcodeSpec {
                name: "SWAP",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(2),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::PushI64 => OpcodeSpec {
                name: "PUSH_I64",
                imm_bytes: 8,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::PushF64 => OpcodeSpec {
                name: "PUSH_F64",
                imm_bytes: 8,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::PushBool => OpcodeSpec {
                name: "PUSH_BOOL",
                imm_bytes: 1,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::RomAsset
            | OpCode::RomReadI32
            | OpCode::RomReadRef
            | OpCode::RomReadStr
            | OpCode::RomArrayI32
            | OpCode::RomArrayRef
            | OpCode::RomArrayLen
            | OpCode::RomArrayGetI32
            | OpCode::RomArrayGetRef
            | OpCode::RomMapStrRef
            | OpCode::RomMapFindRef
            | OpCode::RomMapStrI32
            | OpCode::RomMapFindI32 => OpcodeSpec {
                name: match self {
                    OpCode::RomAsset => "ROM_ASSET",
                    OpCode::RomReadRef => "ROM_READ_REF",
                    OpCode::RomReadStr => "ROM_READ_STR",
                    OpCode::RomArrayI32 => "ROM_ARRAY_I32",
                    OpCode::RomArrayRef => "ROM_ARRAY_REF",
                    OpCode::RomMapStrI32 => "ROM_MAP_STR_I32",
                    OpCode::RomMapStrRef => "ROM_MAP_STR_REF",
                    OpCode::RomMapFindI32 => "ROM_MAP_FIND_I32",
                    OpCode::RomMapFindRef => "ROM_MAP_FIND_REF",
                    OpCode::RomArrayLen => "ROM_ARRAY_LEN",
                    OpCode::RomArrayGetI32 => "ROM_ARRAY_GET_I32",
                    OpCode::RomArrayGetRef => "ROM_ARRAY_GET_REF",
                    _ => "ROM_READ_I32",
                },
                imm_bytes: if matches!(
                    self,
                    OpCode::RomArrayLen
                        | OpCode::RomArrayGetI32
                        | OpCode::RomArrayGetRef
                        | OpCode::RomMapFindI32
                        | OpCode::RomMapFindRef
                ) {
                    0
                } else {
                    4
                },
                pops: Some(match self {
                    OpCode::RomAsset => 0,
                    OpCode::RomArrayGetI32
                    | OpCode::RomArrayGetRef
                    | OpCode::RomMapFindI32
                    | OpCode::RomMapFindRef => 2,
                    _ => 1,
                }),
                pushes: Some(if matches!(self, OpCode::RomMapFindI32 | OpCode::RomMapFindRef) {
                    2
                } else {
                    1
                }),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::PushI32 => OpcodeSpec {
                name: "PUSH_I32",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Add => OpcodeSpec {
                name: "ADD",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Sub => OpcodeSpec {
                name: "SUB",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Mul => OpcodeSpec {
                name: "MUL",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Div => OpcodeSpec {
                name: "DIV",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Mod => OpcodeSpec {
                name: "MOD",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Eq => OpcodeSpec {
                name: "EQ",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Neq => OpcodeSpec {
                name: "NEQ",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Lt => OpcodeSpec {
                name: "LT",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Gt => OpcodeSpec {
                name: "GT",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::And => OpcodeSpec {
                name: "AND",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Or => OpcodeSpec {
                name: "OR",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Not => OpcodeSpec {
                name: "NOT",
                imm_bytes: 0,
                pops: Some(1),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::BitAnd => OpcodeSpec {
                name: "BIT_AND",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::BitOr => OpcodeSpec {
                name: "BIT_OR",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::BitXor => OpcodeSpec {
                name: "BIT_XOR",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Shl => OpcodeSpec {
                name: "SHL",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Shr => OpcodeSpec {
                name: "SHR",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Lte => OpcodeSpec {
                name: "LTE",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Gte => OpcodeSpec {
                name: "GTE",
                imm_bytes: 0,
                pops: Some(2),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Neg => OpcodeSpec {
                name: "NEG",
                imm_bytes: 0,
                pops: Some(1),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::GetGlobal => OpcodeSpec {
                name: "GET_GLOBAL",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::SetGlobal => OpcodeSpec {
                name: "SET_GLOBAL",
                imm_bytes: 4,
                pops: Some(1),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::GetLocal => OpcodeSpec {
                name: "GET_LOCAL",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(1),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::SetLocal => OpcodeSpec {
                name: "SET_LOCAL",
                imm_bytes: 4,
                pops: Some(1),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Call => OpcodeSpec {
                name: "CALL",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Ret => OpcodeSpec {
                name: "RET",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: true,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::MakeClosure | OpCode::CallClosure | OpCode::GetCapture | OpCode::CallTrait => {
                OpcodeSpec {
                    name: match self {
                        OpCode::MakeClosure => "MAKE_CLOSURE",
                        OpCode::CallClosure => "CALL_CLOSURE",
                        OpCode::GetCapture => "GET_CAPTURE",
                        _ => "CALL_TRAIT",
                    },
                    imm_bytes: if matches!(self, OpCode::MakeClosure | OpCode::CallTrait) {
                        8
                    } else {
                        4
                    },
                    pops: None,
                    pushes: None,
                    is_branch: false,
                    is_terminator: false,
                    may_trap: true,
                    is_safepoint: false,
                }
            }
            OpCode::Spawn => OpcodeSpec {
                name: "SPAWN",
                // Two u32 immediates: fn_id and arg_count
                imm_bytes: 8,
                // Dynamic pops depends on arg_count; keep 0 here in spec layer
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Yield => OpcodeSpec {
                name: "YIELD",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                // Retired encoding: retained for diagnostic decoding only.
                is_terminator: false,
                may_trap: false,
                // Loading rejects this opcode, including unreachable occurrences.
                is_safepoint: false,
            },
            OpCode::Sleep => OpcodeSpec {
                name: "SLEEP",
                // One u32 immediate: duration_ticks
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                // Retired encoding: retained for diagnostic decoding only.
                is_terminator: false,
                may_trap: false,
                // Loading rejects this opcode, including unreachable occurrences.
                is_safepoint: false,
            },
            OpCode::Hostcall => OpcodeSpec {
                name: "HOSTCALL",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: false,
            },
            OpCode::Syscall => OpcodeSpec {
                name: "SYSCALL",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::Intrinsic => OpcodeSpec {
                name: "INTRINSIC",
                imm_bytes: 4,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::DynPack => OpcodeSpec {
                name: "DYN_PACK",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::DynUnpack => OpcodeSpec {
                name: "DYN_UNPACK",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::DynCanUnpack => OpcodeSpec {
                name: "DYN_CAN_UNPACK",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefIsExact => OpcodeSpec {
                name: "REF_IS_EXACT",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefImplements => OpcodeSpec {
                name: "REF_IMPLEMENTS",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefToTrait => OpcodeSpec {
                name: "REF_TO_TRAIT",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefCast => OpcodeSpec {
                name: "REF_CAST",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefIdentityHash => OpcodeSpec {
                name: "REF_IDENTITY_HASH",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::RefIdentityEq => OpcodeSpec {
                name: "REF_IDENTITY_EQ",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::StructNew => OpcodeSpec {
                name: "STRUCT_NEW",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::StructGet => OpcodeSpec {
                name: "STRUCT_GET",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::StructSet => OpcodeSpec {
                name: "STRUCT_SET",
                imm_bytes: 8,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::ArrayNew => OpcodeSpec {
                name: "ARRAY_NEW",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::ArrayLen => OpcodeSpec {
                name: "ARRAY_LEN",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::ArrayGet => OpcodeSpec {
                name: "ARRAY_GET",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::ArraySet => OpcodeSpec {
                name: "ARRAY_SET",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::ArrayCopy => OpcodeSpec {
                name: "ARRAY_COPY",
                imm_bytes: 4,
                pops: None,
                pushes: None,
                is_branch: false,
                is_terminator: false,
                may_trap: true,
                is_safepoint: false,
            },
            OpCode::FrameSync => OpcodeSpec {
                name: "FRAME_SYNC",
                imm_bytes: 0,
                pops: Some(0),
                pushes: Some(0),
                is_branch: false,
                is_terminator: false,
                may_trap: false,
                is_safepoint: true,
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Infer the numeric range from the TryFrom<u16> mapping used in opcode.rs tests
    // by scanning a plausible range (0..1024) and keeping all successful decodes.
    #[test]
    fn every_opcode_has_spec_and_imm_defined() {
        let mut count = 0usize;
        for val in 0u16..=1023u16 {
            if let Ok(op) = OpCode::try_from(val) {
                let spec = op.spec();
                // Access all fields to ensure they are present and not optimized away
                let _ = (
                    spec.name,
                    spec.imm_bytes,
                    spec.pops,
                    spec.pushes,
                    spec.is_branch,
                    spec.is_terminator,
                    spec.may_trap,
                );
                count += 1;
            }
        }
        assert!(count > 0, "No opcodes were found via OpCode::try_from");
    }
}
