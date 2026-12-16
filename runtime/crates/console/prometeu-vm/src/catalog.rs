//! Exported handoff artifacts are generated from runtime metadata.
use crate::{AbiType, BuiltinScalarType, builtin_constant_catalog, intrinsic_catalog};
use prometeu_bytecode::Value;
use std::fmt::Write;
fn atom(t: AbiType) -> String {
    match t {
        AbiType::Scalar(BuiltinScalarType::Int32) => "Int32".into(),
        AbiType::Scalar(BuiltinScalarType::Int64) => "Int64".into(),
        AbiType::Scalar(BuiltinScalarType::Float) => "Float".into(),
        AbiType::Scalar(BuiltinScalarType::Bool) => "Bool".into(),
        AbiType::Scalar(BuiltinScalarType::String) => "String".into(),
        AbiType::Builtin(k) => format!("builtin:{}", k.name),
        AbiType::DynamicTag => "DynamicTag".into(),
        AbiType::DynamicPayload => "DynamicPayload".into(),
    }
}
pub fn intrinsic_catalog_csv() -> String {
    let mut out = String::from(
        "final_id_hex,final_id_dec,canonical_name,canonical_version,owner,name,arg_slots,ret_slots,arg_layout,ret_layout,deterministic,may_allocate,parameter_names,cost_cycles,mutates_guest_state,cost_model,attempt_cost_cycles,max_attempts,schema_version,arg_nullable,invocation_model,scratch_model,context_access,cost_arg_index,cost_per_byte\n",
    );
    let mut entries: Vec<_> = intrinsic_catalog().collect();
    entries.sort_by_key(|m| m.id);
    for m in entries {
        m.validate_descriptor().expect("valid canonical intrinsic descriptor");
        writeln!(
            &mut out,
            "0x{:04X},{},{}.{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},2,{},{},{},{},{},{}",
            m.id,
            m.id,
            m.owner,
            m.name,
            m.version,
            m.owner,
            m.name,
            m.arg_slots(),
            m.ret_slots(),
            m.arg_layout.iter().copied().map(atom).collect::<Vec<_>>().join("|"),
            m.ret_layout.iter().copied().map(atom).collect::<Vec<_>>().join("|"),
            m.deterministic,
            m.may_allocate,
            m.parameter_names.join("|"),
            m.cost_cycles,
            m.mutates_guest_state,
            m.cost_model.name(),
            m.attempt_cost_cycles,
            m.max_attempts,
            m.arg_nullable.iter().map(bool::to_string).collect::<Vec<_>>().join("|"),
            m.invocation_model(),
            m.scratch_model(),
            m.context_access(),
            m.cost_arg_index.map_or_else(String::new, |i| i.to_string()),
            m.cost_per_byte
        )
        .unwrap();
    }
    out
}
pub fn builtin_constant_catalog_csv() -> String {
    let mut out = String::from("target,name,version,slot,carrier,bits_or_value\n");
    let mut entries: Vec<_> = builtin_constant_catalog().collect();
    entries.sort_by_key(|m| m.key.key());
    for m in entries {
        for (slot, v) in m.materialize().expect("canonical constant").iter().enumerate() {
            let (carrier, value) = match v {
                Value::Float(v) => ("Float", format!("0x{:016X}", v.to_bits())),
                Value::Int32(v) => ("Int32", v.to_string()),
                Value::Int64(v) => ("Int64", v.to_string()),
                Value::Boolean(v) => ("Bool", v.to_string()),
                _ => unreachable!("canonical constant carrier"),
            };
            writeln!(
                &mut out,
                "{},{},{},{},{},{}",
                m.key.target, m.key.name, m.key.version, slot, carrier, value
            )
            .unwrap();
        }
    }
    out
}
