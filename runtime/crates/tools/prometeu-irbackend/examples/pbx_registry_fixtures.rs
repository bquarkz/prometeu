//! Synthetic typed PBX fixtures for runtime conformance, including invalid code.
use prometeu_bytecode::{
    load_limits::{LoadBudget, LoadLimits},
    model::{ConstantPoolEntry as K, SyscallDecl},
    registry::*,
    registry_codec::PbxModule,
};
use std::path::Path;
fn code(ops: &[(u16, &[u32])]) -> Vec<u8> {
    let mut b = Vec::new();
    for (op, args) in ops {
        b.extend(op.to_le_bytes());
        for x in *args {
            b.extend(x.to_le_bytes());
        }
    }
    b
}
fn ty(id: BuiltinId) -> TypeDecl {
    TypeDecl { name: None, kind: TypeKind::Builtin(id) }
}
fn nt(id: u32) -> NamedType {
    NamedType { type_id: TypeId(id), name: None }
}
fn f(offset: usize, len: usize, max: u32) -> FunctionDecl {
    FunctionDecl {
        code_offset: offset as u32,
        code_len: len as u32,
        max_stack_slots: max,
        ..Default::default()
    }
}
fn output(
    dir: &Path,
    name: &str,
    types: Vec<TypeDecl>,
    functions: Vec<FunctionDecl>,
    implementations: Vec<ImplementationDecl>,
    code: &[u8],
    tables: (&[K], &[SyscallDecl]),
) {
    let (constants, syscalls) = tables;
    let mut budget = LoadBudget::new(LoadLimits::default());
    let registry = Registry::resolve(
        RegistryDeclarations { types, functions, implementations },
        code.len(),
        &mut budget,
    )
    .unwrap();
    let bytes =
        PbxModule { registry: &registry, constants, code, debug: None, exports: &[], syscalls }
            .serialize(&mut budget)
            .unwrap();
    std::fs::write(dir.join(format!("{name}.pbx")), bytes).unwrap();
}
fn simple(dir: &Path, name: &str, c: Vec<u8>, max: u32) {
    output(dir, name, vec![ty(BuiltinId::BOOL)], vec![f(0, c.len(), max)], vec![], &c, (&[], &[]));
}
fn main() {
    let dir = std::env::args_os().nth(1).expect("output directory");
    let dir = Path::new(&dir);
    std::fs::create_dir_all(dir).unwrap();
    simple(dir, "minimal", code(&[(1, &[])]), 0);
    simple(dir, "jump-end", code(&[(2, &[8]), (0, &[])]), 0);
    for op in [0xa7u16, 0xa8, 0xaa, 0xab] {
        simple(dir, &format!("retired-storage-{op:x}"), code(&[(1, &[]), (op, &[0, 0, 0, 0])]), 0);
        simple(
            dir,
            &format!("storage-immediate-{op:x}"),
            code(&[(0x17, &[op as u32]), (0x11, &[]), (1, &[])]),
            1,
        );
    }
    let c = code(&[(0x42, &[0]), (0x42, &[1]), (0x51, &[])]);
    let mut fun = f(0, c.len(), 2);
    fun.signature = Signature { parameters: vec![nt(0)], results: vec![TypeId(0)] };
    output(dir, "vec2-signature", vec![ty(BuiltinId::VEC2)], vec![fun], vec![], &c, (&[], &[]));
    let result = Signature { parameters: vec![], results: vec![TypeId(0)] };
    let boot = code(&[(0x17, &[42]), (0x52, &[1, 1]), (0x53, &[1]), (1, &[])]);
    let body = code(&[(0x57, &[0]), (0x51, &[])]);
    let mut both = boot.clone();
    both.extend(&body);
    let mut bodyf = f(boot.len(), body.len(), 1);
    bodyf.signature = result.clone();
    bodyf.captures = vec![TypeId(0)];
    output(
        dir,
        "closure-capture",
        vec![ty(BuiltinId::INT32), TypeDecl { name: None, kind: TypeKind::Fn(result.clone()) }],
        vec![f(0, boot.len(), 1), bodyf],
        vec![],
        &both,
        (&[], &[]),
    );
    let boot = code(&[(0xa0, &[1]), (0x95, &[1, 2]), (0x58, &[2, 0]), (1, &[])]);
    let body = code(&[(0x17, &[42]), (0x51, &[])]);
    let mut both = boot.clone();
    both.extend(&body);
    let mut method = f(boot.len(), body.len(), 1);
    method.signature = Signature { parameters: vec![nt(1)], results: vec![TypeId(0)] };
    output(
        dir,
        "trait-call",
        vec![
            ty(BuiltinId::INT32),
            TypeDecl { name: None, kind: TypeKind::Struct(vec![]) },
            TypeDecl {
                name: None,
                kind: TypeKind::Trait(vec![MethodDecl {
                    name: Some("answer".into()),
                    signature: result,
                }]),
            },
        ],
        vec![f(0, boot.len(), 2), method],
        vec![ImplementationDecl {
            owner: TypeId(1),
            trait_id: TypeId(2),
            methods: vec![FunctionId(1)],
        }],
        &both,
        (&[], &[]),
    );
    let c = code(&[
        (0x14, &[1, 0]),
        (0xa3, &[1]),
        (0x14, &[0, 0]),
        (0xa5, &[1]),
        (0x90, &[0]),
        (0x91, &[0]),
        (1, &[]),
    ]);
    output(
        dir,
        "array-dynamic",
        vec![ty(BuiltinId::INT32), TypeDecl { name: None, kind: TypeKind::Array(TypeId(0)) }],
        vec![f(0, c.len(), 2)],
        vec![],
        &c,
        (&[], &[]),
    );
    for name in ["native", "unknown-native", "native-abi", "unused-native", "retired-native"] {
        let c = if name == "unused-native" {
            code(&[(1, &[])])
        } else {
            code(&[(0x71, &[0]), (0x11, &[]), (1, &[])])
        };
        let syscall = SyscallDecl {
            module: "system".into(),
            name: if name == "unknown-native" {
                "missing"
            } else if name == "retired-native" {
                "has_cart"
            } else {
                "play_register"
            }
            .into(),
            version: 1,
            arg_slots: if name == "native-abi" { 1 } else { 0 },
            ret_slots: 1,
        };
        output(
            dir,
            name,
            vec![ty(BuiltinId::BOOL)],
            vec![f(0, c.len(), 1)],
            vec![],
            &c,
            (&[], &[syscall]),
        );
    }
    let c = code(&[(1, &[]), (0x51, &[]), (0x51, &[])]);
    let mut pause = f(2, 2, 0);
    pause.lifecycle_role = LifecycleRole::BeforePause;
    let mut resume = f(4, 2, 0);
    resume.lifecycle_role = LifecycleRole::BeforeResume;
    output(dir, "roles", vec![], vec![f(0, 2, 0), pause, resume], vec![], &c, (&[], &[]));
    let c = code(&[
        (0x10, &[0]),
        (3, &[24]),
        (0x17, &[1]),
        (2, &[30]),
        (0x10, &[1]),
        (0x11, &[]),
        (1, &[]),
    ]);
    output(
        dir,
        "join",
        vec![ty(BuiltinId::BOOL)],
        vec![f(0, c.len(), 1)],
        vec![],
        &c,
        (&[K::Boolean(false), K::String("alternate".into())], &[]),
    );
    let c = code(&[(1, &[]), (0x17, &[0]), (0x51, &[])]);
    let mut boot = f(2, 8, 1);
    boot.lifecycle_role = LifecycleRole::MemcardBoot;
    boot.signature = Signature { parameters: vec![nt(0)], results: vec![TypeId(1)] };
    output(
        dir,
        "memcard-role",
        vec![ty(BuiltinId::INT64), ty(BuiltinId::INT32)],
        vec![f(0, 2, 0), boot],
        vec![],
        &c,
        (&[], &[]),
    );
    let c = code(&[
        (0x15, &[0, 0x3ff00000]),
        (0x15, &[0, 0x40000000]),
        (0x15, &[0, 0x40080000]),
        (0x15, &[0, 0x40100000]),
        (0x72, &[0x1000]),
        (1, &[]),
    ]);
    simple(dir, "intrinsic-dot", c, 4);
}
