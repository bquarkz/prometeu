//! Synthetic PBX catalog fixtures, used only by native conformance tests.
use prometeu_bytecode::{
    assemble,
    load_limits::{LoadBudget, LoadLimits},
    model::ConstantPoolEntry as K,
    registry::*,
    registry_codec::PbxModule,
};
use std::path::Path;

fn fixture(dir: &Path, name: &str, source: &str, constants: &[K], results: Vec<TypeId>) {
    let code = assemble(source).unwrap();
    let kinds = [
        BuiltinId::INT32,
        BuiltinId::INT64,
        BuiltinId::FLOAT,
        BuiltinId::STRING,
        BuiltinId::RANDOM,
        BuiltinId::VEC2,
        BuiltinId::COLOR,
    ];
    let types =
        kinds.into_iter().map(|id| TypeDecl { name: None, kind: TypeKind::Builtin(id) }).collect();
    let declarations = RegistryDeclarations {
        types,
        functions: vec![FunctionDecl {
            signature: Signature { parameters: vec![], results },
            code_len: code.len() as u32,
            local_slots: 2,
            max_stack_slots: 32,
            ..Default::default()
        }],
        ..Default::default()
    };
    let mut budget = LoadBudget::new(LoadLimits::default());
    let registry = Registry::resolve(declarations, code.len(), &mut budget).unwrap();
    let bytes = PbxModule {
        registry: &registry,
        constants,
        code: &code,
        debug: None,
        exports: &[],
        syscalls: &[],
    }
    .serialize(&mut budget)
    .unwrap();
    std::fs::write(dir.join(format!("{name}.pbx")), bytes).unwrap();
}
fn identity_fixture(dir: &Path, name: &str) {
    let mut code = Vec::new();
    let mut word = |n: u16| code.extend_from_slice(&n.to_le_bytes());
    if name == "truncated" {
        word(0x97);
    } else {
        fn instruction(code: &mut Vec<u8>, op: u16, value: u32) {
            code.extend_from_slice(&op.to_le_bytes());
            code.extend_from_slice(&value.to_le_bytes());
        }
        if name == "right-after-distinct" {
            instruction(&mut code, 0xa0, 2);
        } else {
            instruction(&mut code, 0x10, 0);
        }
        if name.starts_with("right") {
            instruction(&mut code, 0x40, 0);
            instruction(&mut code, 0x40, 1);
        } else {
            instruction(&mut code, 0x10, 0);
            if name != "partial" {
                instruction(&mut code, 0x10, 0);
            }
        }
        instruction(&mut code, 0x98, 2);
        code.extend_from_slice(&3u32.to_le_bytes());
        code.extend_from_slice(&0x51u16.to_le_bytes());
    }
    let types = vec![
        TypeDecl { name: None, kind: TypeKind::Builtin(BuiltinId::INT64) },
        TypeDecl { name: None, kind: TypeKind::Builtin(BuiltinId::BOOL) },
        TypeDecl { name: Some("Object".into()), kind: TypeKind::Struct(vec![]) },
        TypeDecl { name: Some("View".into()), kind: TypeKind::Trait(vec![]) },
    ];
    let function = FunctionDecl {
        signature: Signature { parameters: vec![], results: vec![TypeId(1)] },
        code_len: code.len() as u32,
        max_stack_slots: 3,
        ..Default::default()
    };
    let mut budget = LoadBudget::new(LoadLimits::default());
    let registry = Registry::resolve(
        RegistryDeclarations { types, functions: vec![function], ..Default::default() },
        code.len(),
        &mut budget,
    )
    .unwrap();
    let bytes = PbxModule {
        registry: &registry,
        constants: &[K::Null],
        code: &code,
        debug: None,
        exports: &[],
        syscalls: &[],
    }
    .serialize(&mut budget)
    .unwrap();
    std::fs::write(dir.join(format!("common-identity-{name}.pbx")), bytes).unwrap();
}
fn main() {
    let dir = std::env::args_os().nth(1).expect("output directory");
    let dir = Path::new(&dir);
    std::fs::create_dir_all(dir).unwrap();
    for name in ["null-views", "right-after-null", "right-after-distinct", "partial", "truncated"] {
        identity_fixture(dir, name);
    }
    let values = [
        255, 65535, 16777215, 2155905279, 16711935, 1258324735, 4278255615, 4286578943, 4278190335,
        0, 4294967295, 4294902015,
    ];
    let mut constants: Vec<K> = values.into_iter().map(K::Int64).collect();
    constants.extend([
        K::Float64(f64::from_bits(0x400921fb54442d18)),
        K::Float64(f64::from_bits(0x401921fb54442d18)),
        K::Float64(0.0),
    ]);
    let ops =
        (0..15).chain(std::iter::once(14)).map(|i| format!("PUSH_CONST {i}\n")).collect::<String>()
            + "HALT";
    fixture(dir, "catalog-constants", &ops, &constants, vec![]);
    fixture(
        dir,
        "catalog-vec2-zero",
        "PUSH_CONST 0\nPUSH_CONST 0\nRET",
        &[K::Float64(0.0)],
        vec![TypeId(5)],
    );
    fixture(
        dir,
        "catalog-string",
        "PUSH_CONST 0\nINTRINSIC 0x1103\nHALT",
        &[K::String("#AABBCCDD".into())],
        vec![],
    );
    fixture(dir, "catalog-null-string", "PUSH_CONST 0\nINTRINSIC 0x1103\nHALT", &[K::Null], vec![]);
    fixture(dir, "catalog-null-hash", "PUSH_CONST 0\nINTRINSIC 0x4102\nHALT", &[K::Null], vec![]);
    fixture(dir, "catalog-input", "INTRINSIC 0x2134\nHALT", &[], vec![]);
    fixture(dir, "catalog-removed", "HALT\nINTRINSIC 0x2000", &[], vec![]);
    fixture(
        dir,
        "catalog-vec2-truncated",
        "PUSH_CONST 0\nRET",
        &[K::Float64(0.0)],
        vec![TypeId(5)],
    );
    fixture(dir, "catalog-wrong-argument", "PUSH_I32 42\nINTRINSIC 0x3007\nHALT", &[], vec![]);
    fixture(
        dir,
        "catalog-wrong-result",
        "PUSH_I32 42\nINTRINSIC 0x3014\nINTRINSIC 0x3003\nHALT",
        &[],
        vec![],
    );
    fixture(dir, "catalog-wrong-color", "PUSH_I32 255\nINTRINSIC 0x1100\nHALT", &[], vec![]);
    fixture(dir, "catalog-wrong-reference", "PUSH_I64 42\nINTRINSIC 0x4001\nHALT", &[], vec![]);
}
