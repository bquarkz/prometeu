mod abi;
pub mod assembler;
pub mod data_rom;
mod decoder;
mod disassembler;
pub mod isa; // canonical ISA boundary (core and future profiles)
pub mod model;
mod opcode;
mod opcode_spec;
mod program_image;
mod resource_failure;
mod value;

pub use abi::{
    SourceSpan, TrapInfo, COLLECTION_MODIFIED_DURING_ITERATE, TRAP_BAD_RET_SLOTS, TRAP_DIV_ZERO,
    TRAP_EXPLICIT, TRAP_ILLEGAL_INSTRUCTION, TRAP_INVALID_FUNC, TRAP_INVALID_HANDLE,
    TRAP_INVALID_INTRINSIC, TRAP_INVALID_LOCAL, TRAP_INVALID_SYSCALL, TRAP_NON_FINITE,
    TRAP_NULL_REFERENCE, TRAP_NUMERIC_DOMAIN, TRAP_NUMERIC_RANGE, TRAP_OOB,
    TRAP_RANDOM_REJECTION_LIMIT, TRAP_RESOURCE_LIMIT, TRAP_STACK_UNDERFLOW, TRAP_TYPE,
    TRAP_UNAVAILABLE,
};
pub use assembler::{assemble, AsmError};
pub use decoder::{decode_next, DecodeError, DecodedInstr};
pub use disassembler::disassemble;
pub use model::{LoadError, SyscallDecl, PBX_MAGIC};
pub use program_image::ExecutionFunction;
pub use program_image::ProgramImage;
pub use resource_failure::{ResourceFailure, ResourceReason, RuntimeResource};
pub use value::{
    string_materialization_count, HeapRef, NativeRef, RomArray, RomCollection, RomRef, Value,
};

pub mod load_limits;
pub mod registry;
pub mod registry_codec;

mod registry_instruction;
pub use registry_instruction::RegistryStackEffect;
