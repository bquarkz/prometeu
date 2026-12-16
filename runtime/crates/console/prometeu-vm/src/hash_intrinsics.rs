use crate::{
    AbiType, BuiltinScalarType as S, IntrinsicCostModel as C, IntrinsicExecutionError as E,
    IntrinsicImplementation as I, IntrinsicMeta, IntrinsicResults,
};
use prometeu_bytecode::Value;

const fn entry(
    id: u32,
    name: &'static str,
    abi: AbiType,
    nullable: bool,
    handler: crate::IntrinsicInlineImplementation,
) -> IntrinsicMeta {
    IntrinsicMeta {
        id,
        owner: "hash",
        name,
        version: 1,
        arg_layout: match abi {
            AbiType::Scalar(S::Int64) => &[AbiType::Scalar(S::Int64)],
            AbiType::Scalar(S::Float) => &[AbiType::Scalar(S::Float)],
            AbiType::Scalar(S::String) => &[AbiType::Scalar(S::String)],
            _ => panic!("unsupported hash input ABI"),
        },
        ret_layout: &[AbiType::Scalar(S::Int64)],
        arg_nullable: if nullable { &[true] } else { &[false] },
        parameter_names: &["value"],
        cost_cycles: 8,
        cost_model: if matches!(abi, AbiType::Scalar(S::String)) {
            C::ArgumentUtf8BytesV1
        } else {
            C::Fixed
        },
        cost_arg_index: if matches!(abi, AbiType::Scalar(S::String)) { Some(0) } else { None },
        cost_per_byte: if matches!(abi, AbiType::Scalar(S::String)) { 1 } else { 0 },
        attempt_cost_cycles: 0,
        max_attempts: 0,
        mutates_guest_state: false,
        deterministic: true,
        may_allocate: false,
        implementation: I::BorrowedInline(handler),
    }
}
pub(crate) const HASH_INTRINSICS: [IntrinsicMeta; 3] = [
    entry(0x4100, "i64", AbiType::Scalar(S::Int64), false, hash_i64),
    entry(0x4101, "float", AbiType::Scalar(S::Float), false, hash_float),
    entry(0x4102, "string", AbiType::Scalar(S::String), true, hash_string),
];
fn hash_i64(args: &[Value], out: &mut IntrinsicResults) -> Result<(), E> {
    let Value::Int64(value) = args[0] else { unreachable!("exact validated Int64") };
    out.push(Value::Int64(crate::hashing::xxh64(&value.to_le_bytes()) as i64))
}
fn hash_float(args: &[Value], out: &mut IntrinsicResults) -> Result<(), E> {
    let Value::Float(value) = args[0] else { unreachable!("exact validated Float") };
    crate::numeric::check_inputs(&[value])?;
    let bits = if value == 0.0 { 0 } else { value.to_bits() };
    out.push(Value::Int64(crate::hashing::xxh64(&bits.to_le_bytes()) as i64))
}
fn hash_string(args: &[Value], out: &mut IntrinsicResults) -> Result<(), E> {
    let hash = match &args[0] {
        Value::Null => 0,
        Value::String(s) => crate::hashing::xxh64(s.as_bytes()) as i64,
        _ => unreachable!("exact validated nullable String"),
    };
    out.push(Value::Int64(hash))
}
