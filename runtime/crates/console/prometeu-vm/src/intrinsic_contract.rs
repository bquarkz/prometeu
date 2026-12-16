//! The native handler variant and descriptor jointly define the invocation contract.
use crate::{
    AbiType, BuiltinScalarType, IntrinsicCostModel, IntrinsicExecutionError as E,
    IntrinsicImplementation as I, IntrinsicMeta,
};
use prometeu_bytecode::Value;

pub type IntrinsicInlineImplementation = fn(&[Value], &mut IntrinsicResults) -> Result<(), E>;
const INLINE_SLOTS: usize = 3;

/// Fixed native staging only; no heap buffer or mutable execution context.
#[derive(Debug)]
pub struct IntrinsicResults {
    values: [Value; INLINE_SLOTS],
    len: usize,
    limit: usize,
    overflowed: bool,
}
impl IntrinsicResults {
    pub(crate) fn new(limit: usize) -> Self {
        assert!(limit <= INLINE_SLOTS);
        Self { values: [const { Value::Null }; INLINE_SLOTS], len: 0, limit, overflowed: false }
    }
    pub fn push(&mut self, value: Value) -> Result<(), E> {
        if self.len >= self.limit {
            self.overflowed = true;
            return Err(E::ArityMismatch { expected: self.limit, got: self.len + 1 });
        }
        self.values[self.len] = value;
        self.len += 1;
        Ok(())
    }
    pub(crate) fn validate(&self, meta: &IntrinsicMeta) -> Result<(), E> {
        if self.overflowed {
            return Err(E::ArityMismatch { expected: self.limit, got: self.limit + 1 });
        }
        meta.validate_result_values(&self.values[..self.len])
    }
    pub(crate) fn as_slice(&self) -> &[Value] {
        &self.values[..self.len]
    }
    pub(crate) fn into_values(self) -> impl Iterator<Item = Value> {
        self.values.into_iter().take(self.len)
    }
}

impl IntrinsicMeta {
    pub fn invocation_model(&self) -> &'static str {
        match self.implementation {
            I::Host(_) => "host_buffered_v1",
            I::VmOwned => "vm_owned_v1",
            I::BorrowedInline(_) => "borrowed_inline_v1",
        }
    }
    pub fn scratch_model(&self) -> &'static str {
        match self.implementation {
            I::BorrowedInline(_) => "none",
            _ => "existing_contract_v1",
        }
    }
    pub fn context_access(&self) -> &'static str {
        match self.implementation {
            I::Host(_) => "host",
            I::VmOwned => "vm_state",
            I::BorrowedInline(_) => "none",
        }
    }
    /// Derivation from the handler variant makes incompatible profile claims unrepresentable.
    pub fn validate_descriptor(&self) -> Result<(), &'static str> {
        if self.arg_nullable.len() != self.arg_slots()
            || self.parameter_names.len() != self.arg_slots()
        {
            return Err("argument metadata widths disagree");
        }
        for abi in self.arg_layout.iter().chain(self.ret_layout) {
            if !matches!(abi, AbiType::Scalar(_))
                && !matches!(abi, AbiType::Builtin(key) if (key.name == "Random" || key.name == "color") && key.version == 1)
            {
                return Err("unsupported intrinsic ABI layout");
            }
        }
        for (abi, nullable) in self.arg_layout.iter().zip(self.arg_nullable) {
            let permits_null = matches!(abi, AbiType::Scalar(BuiltinScalarType::String))
                || matches!(abi, AbiType::Builtin(key) if key.name == "Random" && key.version == 1);
            if *nullable && !permits_null {
                return Err("non-nullable ABI carrier declared nullable");
            }
        }
        match self.cost_model {
            IntrinsicCostModel::Fixed => {
                if self.cost_arg_index.is_some()
                    || self.cost_per_byte != 0
                    || self.attempt_cost_cycles != 0
                    || self.max_attempts != 0
                {
                    return Err("fixed cost has variable parameters");
                }
            }
            IntrinsicCostModel::RandomRejectionV1 => {
                if !matches!(self.implementation, I::VmOwned)
                    || self.cost_arg_index.is_some()
                    || self.cost_per_byte != 0
                    || self.attempt_cost_cycles == 0
                    || self.max_attempts == 0
                {
                    return Err("invalid random rejection cost parameters");
                }
            }
            IntrinsicCostModel::ArgumentUtf8BytesV1 => {
                if !matches!(self.implementation, I::BorrowedInline(_))
                    || self.cost_arg_index.and_then(|i| self.arg_layout.get(i))
                        != Some(&AbiType::Scalar(BuiltinScalarType::String))
                    || self.cost_per_byte == 0
                    || self.attempt_cost_cycles != 0
                    || self.max_attempts != 0
                {
                    return Err("invalid String byte-cost parameters");
                }
            }
        }
        if matches!(self.implementation, I::BorrowedInline(_))
            && (self.ret_slots() > INLINE_SLOTS
                || self.ret_slots() > self.arg_slots()
                || self.may_allocate
                || self.mutates_guest_state
                || !self.deterministic)
        {
            return Err("handler violates bounded invocation capabilities");
        }
        Ok(())
    }
    /// None is checked cost overflow. Wrong/missing carriers have no inferred length.
    pub(crate) fn attempted_cost(&self, args: &[Value]) -> Option<u64> {
        if self.cost_model != IntrinsicCostModel::ArgumentUtf8BytesV1 {
            return Some(self.cost_cycles);
        }
        let bytes = match self.cost_arg_index.and_then(|i| args.get(i)) {
            Some(Value::String(value)) => value.len() as u64,
            _ => 0,
        };
        bytes.checked_mul(self.cost_per_byte)?.checked_add(self.cost_cycles)
    }
}
