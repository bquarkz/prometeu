use crate::abi::SourceSpan;
use serde::{Deserialize, Serialize};

/// An entry in the Constant Pool.
///
/// The Constant Pool is a table of unique values used by the program.
/// Instead of embedding large data (like strings) directly in the instruction stream,
/// the bytecode uses `PushConst <index>` to load these values onto the stack.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum ConstantPoolEntry {
    /// Reserved index (0). Represents a null/undefined value.
    Null,
    /// A 64-bit integer constant.
    Int64(i64),
    /// A 64-bit floating point constant.
    Float64(f64),
    /// A boolean constant.
    Boolean(bool),
    /// A UTF-8 string constant.
    String(String),
    /// A 32-bit integer constant.
    Int32(i32),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LoadError {
    InvalidMagic,
    InvalidVersion,
    InvalidEndianness,
    OverlappingSections,
    SectionOutOfBounds,
    InvalidOpcode,
    InvalidConstIndex,
    InvalidFunctionIndex,
    MalformedHeader,
    MalformedSection,
    MissingSyscallSection,
    DuplicateSyscallIdentity,
    InvalidUtf8,
    UnexpectedEof,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DebugInfo {
    pub pc_to_span: Vec<(u32, SourceSpan)>, // Sorted by PC
    pub function_names: Vec<(u32, String)>, // (func_idx, name)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Export {
    pub symbol: String,
    pub func_idx: u32,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyscallDecl {
    pub module: String,
    pub name: String,
    pub version: u16,
    pub arg_slots: u16,
    pub ret_slots: u16,
}

pub const PBX_MAGIC: [u8; 4] = *b"PBX\0";
