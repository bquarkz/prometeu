//! Diagnostic-only comparison using the runtime's authoritative PBX parser.
use prometeu_bytecode::{
    load_limits::{LoadBudget, LoadLimits},
    model::ConstantPoolEntry,
    registry_codec::OwnedPbx,
};
use serde_json::json;

fn constants_equal(a: &[ConstantPoolEntry], b: &[ConstantPoolEntry]) -> bool {
    a.len() == b.len()
        && a.iter().zip(b).all(|(a, b)| match (a, b) {
            (ConstantPoolEntry::Float64(x), ConstantPoolEntry::Float64(y)) => {
                x.to_bits() == y.to_bits()
            }
            _ => a == b,
        })
}
fn parse(path: &str) -> Result<(Vec<u8>, OwnedPbx), String> {
    let bytes = std::fs::read(path).map_err(|e| e.to_string())?;
    let image = OwnedPbx::parse(&bytes, &mut LoadBudget::new(LoadLimits::default()))
        .map_err(|e| format!("{e:?}"))?;
    Ok((bytes, image))
}
fn main() -> Result<(), String> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 3 {
        return Err("usage: pbx_compare <java.pbx> <rust.pbx>".into());
    }
    let (left_bytes, left) = parse(&args[1])?;
    let (right_bytes, right) = parse(&args[2])?;
    let fields = json!({
        "constants": constants_equal(&left.constants, &right.constants),
        "registry": left.registry.declarations() == right.registry.declarations(),
        "code": left.code == right.code,
        "dataRom": left.data_rom == right.data_rom,
        "debug": left.debug == right.debug,
        "exports": left.exports == right.exports,
        "syscalls": left.syscalls == right.syscalls,
    });
    let structural = fields.as_object().unwrap().values().all(|v| v == true);
    println!(
        "{}",
        json!({"byteEqual": left_bytes == right_bytes, "structuralEqual": structural, "fields": fields})
    );
    Ok(())
}
