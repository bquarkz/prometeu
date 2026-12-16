//! Legacy diagnostic payload retained for existing report serialization.
//! Executable images use the bounded typed Registry verifier and LoadFailure.
//! This module contains no verifier algorithm or executable factory.
use prometeu_bytecode::isa::core::CoreOpCode as OpCode;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VerifierError {
    InvalidLocalSlot {
        pc: usize,
        slot: u32,
        slots: u32,
    },
    InvalidBoolImmediate {
        pc: usize,
    },
    RegistryRequired {
        pc: usize,
        opcode: OpCode,
    },
    UnknownOpcode {
        pc: usize,
        opcode: u16,
    },
    TruncatedOpcode {
        pc: usize,
    },
    TruncatedImmediate {
        pc: usize,
        opcode: OpCode,
        need: usize,
        have: usize,
    },
    InvalidJumpTarget {
        pc: usize,
        target: usize,
    },
    JumpToMidInstruction {
        pc: usize,
        target: usize,
    },
    StackUnderflow {
        pc: usize,
        opcode: OpCode,
    },
    StackOverflow {
        pc: usize,
        height: u32,
        limit: u32,
    },
    StackMismatchJoin {
        pc: usize,
        target: usize,
        height_in: u32,
        height_target: u32,
    },
    BadRetStackHeight {
        pc: usize,
        height: u32,
        expected: u32,
    },
    FunctionOutOfBounds {
        func_idx: usize,
        start: usize,
        end: usize,
        code_len: usize,
    },
    InvalidSyscallId {
        pc: usize,
        id: u32,
    },
    InvalidIntrinsicId {
        pc: usize,
        id: u32,
    },
    TrailingBytes {
        func_idx: usize,
        at_pc: usize,
    },
    InvalidFuncId {
        pc: usize,
        id: u32,
    },
    HostcallNotPatched {
        pc: usize,
        sysc_index: u32,
    },
    /// Execution can fall through past the end of the function without a valid terminator
    /// (e.g., RET, JMP to end, HALT/TRAP). Verifier requires every reachable path to end
    /// in a terminator.
    UnterminatedPath {
        func_idx: usize,
        at_pc: usize,
    },
    // --- Closure-specific errors ---
    /// Top of stack is not a closure value on CALL_CLOSURE
    NotAClosureOnCallClosure {
        pc: usize,
    },
    /// CALL_CLOSURE used with a closure whose callee function is not known at verify time
    UnknownClosureCallee {
        pc: usize,
    },
    /// User-provided arg_count for CALL_CLOSURE does not match callee signature
    BadClosureArgCount {
        pc: usize,
        expected: u32,
        got: u32,
    },
    /// YIELD executed in an invalid context (minimal safety rule violation)
    InvalidYieldContext {
        pc: usize,
        height: u32,
    },
    /// SPAWN arg_count does not match callee param_slots
    BadSpawnArgCount {
        pc: usize,
        expected: u32,
        got: u32,
    },
}
