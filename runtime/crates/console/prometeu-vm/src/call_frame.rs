#[derive(Debug, Clone)]
pub struct CallFrame {
    pub return_pc: u32,
    pub stack_base: usize,
    pub func_idx: usize,
    /// Active Fn owner; keeps the immutable environment alive until return.
    pub closure: Option<prometeu_bytecode::HeapRef>,
}
