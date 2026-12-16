//! Native PBX emission from admitted and lowered compiler IR.
use crate::{
    fail,
    lower_registry::RegistryLayout,
    lowering::{Constant, ImageSignature, ImageTypeBody, LoweredProgram},
    AdmissionError,
};
use prometeu_bytecode::{
    load_limits::{LoadBudget, LoadCode, LoadFailure, LoadLimits},
    model::{ConstantPoolEntry, DebugInfo, SyscallDecl},
    registry::*,
    registry_codec::PbxModule,
    SourceSpan,
};
use std::collections::BTreeMap;

fn err(message: impl Into<String>) -> AdmissionError {
    fail("emit", "pbx", message)
}
fn load_error(stage: &str, failure: LoadFailure) -> AdmissionError {
    if failure.code == LoadCode::ResourceLimit
        && failure.resource.is_some()
        && failure.requested.is_some()
        && failure.limit.is_some()
    {
        let mut error = fail("resource_limit", "pbx", format!("{stage}: {failure}"));
        error.resource = Some(Box::new(failure));
        error
    } else {
        err(format!("{stage}: {failure:?}"))
    }
}
fn sig(s: &ImageSignature) -> Signature {
    Signature {
        parameters: s
            .parameters
            .iter()
            .map(|p| NamedType { type_id: TypeId(p.type_id), name: p.name.clone() })
            .collect(),
        results: s.results.iter().copied().map(TypeId).collect(),
    }
}
fn named(p: &crate::lowering::ImageNamedType) -> NamedType {
    NamedType { type_id: TypeId(p.type_id), name: p.name.clone() }
}

/// Encode a lowered program as a deterministic, checked PBX module.
pub fn emit(program: &LoweredProgram) -> Result<Vec<u8>, AdmissionError> {
    let layout = RegistryLayout::new(&program.source)?;
    let id = |s: &str| {
        layout.ids.get(s).copied().map(TypeId).ok_or_else(|| err(format!("unknown type {s}")))
    };
    let types = program
        .registry
        .types
        .iter()
        .map(|t| TypeDecl {
            name: t.name.clone(),
            kind: match &t.body {
                ImageTypeBody::Builtin(n) => TypeKind::Builtin(BuiltinId(*n)),
                ImageTypeBody::Struct(v) => TypeKind::Struct(v.iter().map(named).collect()),
                ImageTypeBody::Array(n) => TypeKind::Array(TypeId(*n)),
                ImageTypeBody::Trait(v) => TypeKind::Trait(
                    v.iter()
                        .map(|m| MethodDecl { name: m.name.clone(), signature: sig(&m.signature) })
                        .collect(),
                ),
                ImageTypeBody::Function(s) => TypeKind::Fn(sig(s)),
            },
        })
        .collect();
    let implementations = program
        .registry
        .implementations
        .iter()
        .map(|i| ImplementationDecl {
            owner: TypeId(i.owner),
            trait_id: TypeId(i.trait_id),
            methods: i.methods.iter().copied().map(FunctionId).collect(),
        })
        .collect();
    let mut code = Vec::new();
    let mut functions = Vec::new();
    let mut debug = DebugInfo::default();
    let mut syscalls = Vec::<SyscallDecl>::new();
    let mut host_ids = BTreeMap::new();
    for (index, f) in program.functions.iter().enumerate() {
        let offset = u32::try_from(code.len()).map_err(|_| err("code too large"))?;
        let signature =
            f.metadata.signature.as_ref().ok_or_else(|| err("missing function signature"))?;
        let signature = Signature {
            parameters: signature
                .parameters
                .iter()
                .map(|p| Ok(NamedType { type_id: id(&p.type_)?, name: p.name.clone() }))
                .collect::<Result<_, AdmissionError>>()?,
            results: signature.results.iter().map(|x| id(x)).collect::<Result<_, _>>()?,
        };
        let role = match f.metadata.role.as_str() {
            "" | "NONE" => LifecycleRole::None,
            "BEFORE_PAUSE" => LifecycleRole::BeforePause,
            "BEFORE_RESUME" => LifecycleRole::BeforeResume,
            "MEMCARD_BOOT" => LifecycleRole::MemcardBoot,
            x => return Err(err(format!("unknown lifecycle role {x}"))),
        };
        for o in &f.operations {
            let pc = u32::try_from(code.len()).map_err(|_| err("code too large"))?;
            let span = o
                .span
                .as_ref()
                .and_then(|s| {
                    Some(SourceSpan {
                        file_id: u32::try_from(s.file_id?).ok()?,
                        start: u32::try_from(s.start?).ok()?,
                        end: u32::try_from(s.end?).ok()?,
                    })
                })
                .unwrap_or(SourceSpan { file_id: u32::MAX, start: 0, end: 0 });
            debug.pc_to_span.push((pc, span));
            code.extend_from_slice(&(o.opcode as u16).to_le_bytes());
            let immediate = if let Some(h) = &o.host {
                let decl = SyscallDecl {
                    module: h.module.clone(),
                    name: h.name.clone(),
                    version: u16::try_from(h.version.ok_or_else(|| err("missing host version"))?)
                        .map_err(|_| err("host version overflow"))?,
                    arg_slots: u16::try_from(
                        h.arg_slots.ok_or_else(|| err("missing host arguments"))?,
                    )
                    .map_err(|_| err("host arguments overflow"))?,
                    ret_slots: u16::try_from(
                        h.ret_slots.ok_or_else(|| err("missing host results"))?,
                    )
                    .map_err(|_| err("host results overflow"))?,
                };
                let key = (decl.module.clone(), decl.name.clone(), decl.version);
                if let Some(&i) = host_ids.get(&key) {
                    if syscalls[i as usize] != decl {
                        return Err(err("conflicting host ABI"));
                    }
                    i
                } else {
                    let i = u32::try_from(syscalls.len()).map_err(|_| err("too many hosts"))?;
                    host_ids.insert(key, i);
                    syscalls.push(decl);
                    i
                }
            } else {
                o.immediate.unwrap_or(0)
            };
            match o.immediate_size {
                0 => (),
                1 => code.push(u8::try_from(immediate).map_err(|_| err("operand overflow"))?),
                2 => code.extend_from_slice(
                    &u16::try_from(immediate).map_err(|_| err("operand overflow"))?.to_le_bytes(),
                ),
                4 | 8 => {
                    code.extend_from_slice(&immediate.to_le_bytes());
                    if o.immediate_size == 8 {
                        code.extend_from_slice(
                            &o.second_immediate
                                .ok_or_else(|| err("missing second operand"))?
                                .to_le_bytes(),
                        );
                    }
                }
                _ => return Err(err("invalid operand width")),
            }
        }
        let len = u32::try_from(code.len()).map_err(|_| err("code too large"))? - offset;
        functions.push(FunctionDecl {
            lifecycle_role: role,
            name: f.metadata.name.clone(),
            signature,
            code_offset: offset,
            code_len: len,
            local_slots: f.local_slots,
            max_stack_slots: f.max_stack_slots,
            captures: f.metadata.captures.iter().map(|s| id(s)).collect::<Result<_, _>>()?,
        });
        debug.function_names.push((index as u32, f.name.clone()));
    }
    let mut constants: Vec<_> = program
        .constants
        .iter()
        .map(|c| match c {
            Constant::Null => ConstantPoolEntry::Null,
            Constant::Int64(x) => ConstantPoolEntry::Int64(*x),
            Constant::Float64(x) => ConstantPoolEntry::Float64(f64::from_bits(*x)),
            Constant::String(x) => ConstantPoolEntry::String(x.clone()),
        })
        .collect();
    let rom = crate::emit_rom::link_rom(&program.source, &mut constants)?;
    let mut budget = LoadBudget::new(LoadLimits::default());
    let registry = Registry::resolve(
        RegistryDeclarations { types, functions, implementations },
        code.len(),
        &mut budget,
    )
    .map_err(|e| load_error("registry", e))?;
    let exports = [];
    let bytes = PbxModule {
        registry: &registry,
        constants: &constants,
        code: &code,
        debug: Some(&debug),
        exports: &exports,
        syscalls: &syscalls,
    }
    .serialize(&mut budget)
    .map_err(|e| load_error("serialization", e))?;
    crate::emit_rom::append(bytes, rom)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lowering::{ImageRegistry, LoweredFunction, Operation};
    use crate::wire::irbackend as w;
    use prometeu_bytecode::{isa::core::CoreOpCode, registry_codec::OwnedPbx};

    fn operation(
        name: &'static str,
        opcode: CoreOpCode,
        immediate: Option<u32>,
        size: u8,
    ) -> Operation {
        Operation {
            name,
            opcode,
            immediate,
            second_immediate: None,
            immediate_size: size,
            pops: 0,
            pushes: 0,
            pc: 0,
            span: None,
            generated_anchor: None,
            host: None,
        }
    }
    fn program(ops: Vec<Operation>) -> LoweredProgram {
        let mut source = w::Backend::new();
        source.registry = protobuf::MessageField::some(w::Registry::new());
        let mut metadata = w::FunctionMetadata::new();
        metadata.signature = protobuf::MessageField::some(w::Signature::new());
        metadata.name = Some("boot".into());
        LoweredProgram {
            profile: "core-v1".into(),
            source,
            constants: vec![],
            registry: ImageRegistry { types: vec![], implementations: vec![] },
            functions: vec![LoweredFunction {
                callable_id: 0,
                module_id: 0,
                name: "boot".into(),
                param_slots: 0,
                local_slots: 0,
                return_slots: 0,
                max_stack_slots: 1,
                span: None,
                generated_anchor: None,
                metadata,
                semantic_facts: w::ValueObject::new(),
                operations: ops,
            }],
        }
    }
    fn parse(bytes: &[u8]) -> OwnedPbx {
        OwnedPbx::parse(bytes, &mut LoadBudget::new(LoadLimits::default())).unwrap()
    }
    #[test]
    fn encodes_code_constants_debug_and_empty_registry_deterministically() {
        let mut push = operation("PUSH_CONST", CoreOpCode::PushConst, Some(0), 4);
        let mut span = w::Span::new();
        span.file_id = Some(2);
        span.start = Some(3);
        span.end = Some(7);
        push.span = Some(span);
        let mut p = program(vec![push, operation("HALT", CoreOpCode::Halt, None, 0)]);
        p.constants = vec![
            Constant::Int64(-42),
            Constant::Float64((-0.0f64).to_bits()),
            Constant::String("text".into()),
            Constant::Null,
        ];
        let bytes = emit(&p).unwrap();
        assert_eq!(bytes, emit(&p).unwrap());
        let image = parse(&bytes);
        assert_eq!(
            image.constants,
            vec![
                ConstantPoolEntry::Int64(-42),
                ConstantPoolEntry::Float64(-0.0),
                ConstantPoolEntry::String("text".into()),
                ConstantPoolEntry::Null
            ]
        );
        assert_eq!(&image.code[..2], &(CoreOpCode::PushConst as u16).to_le_bytes());
        assert_eq!(&image.code[2..6], &0u32.to_le_bytes());
        assert_eq!(image.registry.declarations().functions[0].code_len, 8);
        let debug = image.debug.unwrap();
        assert_eq!(debug.pc_to_span[0].1, SourceSpan { file_id: 2, start: 3, end: 7 });
        assert_eq!(debug.pc_to_span[1].1.file_id, u32::MAX);
        assert_eq!(debug.function_names[0], (0, "boot".into()));
    }
    fn host(arg_slots: u32) -> Operation {
        let mut h = w::HostCall::new();
        h.module = "test".into();
        h.name = "call".into();
        h.version = Some(1);
        h.arg_slots = Some(arg_slots);
        h.ret_slots = Some(0);
        let mut o = operation("HOSTCALL", CoreOpCode::Hostcall, Some(0), 4);
        o.host = Some(h);
        o
    }
    #[test]
    fn host_calls_share_first_use_index_and_conflicting_abi_fails() {
        let p = program(vec![host(0), host(0), operation("HALT", CoreOpCode::Halt, None, 0)]);
        let image = parse(&emit(&p).unwrap());
        assert_eq!(image.syscalls.len(), 1);
        assert_eq!(&image.code[2..6], &0u32.to_le_bytes());
        assert_eq!(&image.code[8..12], &0u32.to_le_bytes());
        let p = program(vec![host(0), host(1)]);
        assert!(emit(&p).unwrap_err().message.contains("conflicting host ABI"));
    }
    #[test]
    fn rejects_invalid_operand_width_and_overflow() {
        let p = program(vec![operation("PUSH_BOOL", CoreOpCode::PushBool, Some(256), 1)]);
        assert!(emit(&p).unwrap_err().message.contains("operand overflow"));
        let p = program(vec![operation("PUSH_BOOL", CoreOpCode::PushBool, Some(0), 3)]);
        assert!(emit(&p).unwrap_err().message.contains("invalid operand width"));
    }
    #[test]
    fn emits_typed_registry_and_relocated_rom() {
        let mut p = program(vec![operation("HALT", CoreOpCode::Halt, None, 0)]);
        let mut ty = w::TypeDeclaration::new();
        ty.identity = "int".into();
        ty.body = Some(w::type_declaration::Body::Builtin(BuiltinId::INT32.0));
        p.source.registry.as_mut().unwrap().types.push(ty);
        p.registry.types.push(crate::lowering::ImageType {
            name: None,
            body: ImageTypeBody::Builtin(BuiltinId::INT32.0),
        });
        let mut asset = w::RomAsset::new();
        asset.id = Some(1);
        asset.payload = Some(vec![0; 4]);
        let mut relocation = w::Relocation::new();
        relocation.offset = Some(0);
        relocation.text = "asset".into();
        asset.relocations.push(relocation);
        p.source.rom_assets.push(asset);
        let image = parse(&emit(&p).unwrap());
        assert_eq!(
            image.registry.declarations().types[0].kind,
            TypeKind::Builtin(BuiltinId::INT32)
        );
        assert_eq!(image.constants, vec![ConstantPoolEntry::String("asset".into())]);
        assert_eq!(
            image.data_rom,
            [1u32, 1, 0, 4, 0].into_iter().flat_map(u32::to_le_bytes).collect::<Vec<_>>()
        );
    }
    #[test]
    fn distinct_host_imports_keep_first_occurrence_order() {
        let first = host(0);
        let mut second = host(0);
        second.host.as_mut().unwrap().name = "other".into();
        let mut third = host(0);
        third.host.as_mut().unwrap().version = Some(2);
        let image = parse(
            &emit(&program(vec![
                second.clone(),
                first.clone(),
                third,
                second,
                first,
                operation("HALT", CoreOpCode::Halt, None, 0),
            ]))
            .unwrap(),
        );
        assert_eq!(
            image.syscalls.iter().map(|d| (d.name.as_str(), d.version)).collect::<Vec<_>>(),
            [("other", 1), ("call", 1), ("call", 2)]
        );
        for (index, expected) in [0u32, 1, 2, 0, 1].into_iter().enumerate() {
            let start = index * 6 + 2;
            assert_eq!(
                u32::from_le_bytes(image.code[start..start + 4].try_into().unwrap()),
                expected
            );
        }
    }

    #[test]
    fn overlong_host_name_is_rejected_without_truncation() {
        let mut call = host(0);
        call.host.as_mut().unwrap().module = "x".repeat(65536);
        let error = emit(&program(vec![call])).unwrap_err();
        assert_eq!(error.code, "resource_limit");
        let resource = error.resource.unwrap();
        assert!(resource.resource.is_some());
        assert!(resource.requested.unwrap() > resource.limit.unwrap());
    }
}
