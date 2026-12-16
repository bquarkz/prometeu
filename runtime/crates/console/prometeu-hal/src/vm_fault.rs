#[derive(Debug, PartialEq, Clone)]
pub enum VmFault {
    Trap(u32, String),
    ResourceLimit(prometeu_bytecode::ResourceFailure),
    Panic(String),
    Unavailable,
}
