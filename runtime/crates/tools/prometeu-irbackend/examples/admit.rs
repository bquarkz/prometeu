//! Admit each supplied Java-produced protobuf envelope.
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let paths: Vec<_> = std::env::args_os().skip(1).collect();
    if paths.is_empty() {
        return Err("provide at least one envelope path".into());
    }
    let mut instructions = std::collections::BTreeSet::new();
    let mut registry_ops = std::collections::BTreeSet::new();
    for path in &paths {
        let mut bytes = Vec::new();
        std::io::Read::read_to_end(
            &mut std::io::Read::take(std::fs::File::open(path)?, 64 * 1024 * 1024 + 1),
            &mut bytes,
        )?;
        let graph = prometeu_irbackend::admit(&bytes, "core-v1")?;
        use prometeu_irbackend::wire::irbackend::instruction::Operation;
        for instruction in graph.backend().functions.iter().flat_map(|f| &f.instructions) {
            let name = match instruction.operation.as_ref().expect("admitted operation") {
                Operation::Simple(x) => format!("{:?}", x.operation.enum_value().unwrap()),
                Operation::Indexed(x) => format!("{:?}", x.operation.enum_value().unwrap()),
                Operation::Branch(x) => format!("{:?}", x.operation.enum_value().unwrap()),
                Operation::Registry(x) => {
                    registry_ops.insert(format!("{:?}", x.operation.enum_value().unwrap()));
                    "REGISTRY".into()
                }
                Operation::PushI32(_) => "PUSH_I32".into(),
                Operation::PushI64(_) => "PUSH_I64".into(),
                Operation::PushF64(_) => "PUSH_F64".into(),
                Operation::PushBool(_) => "PUSH_BOOL".into(),
                Operation::PushConst(_) => "PUSH_CONST".into(),
                Operation::BuiltinConst(_) => "BUILTIN_CONST".into(),
                Operation::CallFunction(_) => "CALL_FUNCTION".into(),
                Operation::CallHost(_) => "CALL_HOST".into(),
                Operation::CallIntrinsic(_) => "CALL_INTRINSIC".into(),
                _ => return Err("unrecognized admitted instruction".into()),
            };
            instructions.insert(name);
        }
        println!(
            "PASS {} functions={}",
            std::path::Path::new(path).display(),
            graph.backend().functions.len()
        );
    }
    println!("admitted={}", paths.len());
    println!(
        "instruction_variants={}: {}",
        instructions.len(),
        instructions.into_iter().collect::<Vec<_>>().join(", ")
    );
    println!(
        "registry_operations={}: {}",
        registry_ops.len(),
        registry_ops.into_iter().collect::<Vec<_>>().join(", ")
    );
    Ok(())
}
