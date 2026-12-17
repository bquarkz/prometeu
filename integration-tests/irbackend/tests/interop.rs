use prometeu_irbackend::wire::irbackend::Envelope;
use prometeu_irbackend::{
    admit,
    wire::irbackend::{instruction, value},
};
use protobuf::Message;
use serde_json::Value;
use std::{env, fs, path::PathBuf};

#[path = "support/legacy_validation.rs"]
mod legacy_validation;

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn admitted_graph_with_stack_underflow_is_rejected_by_lowering() {
    use prometeu_irbackend::wire::irbackend::{self as w, instruction::Operation as W};
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let mut envelope =
        Envelope::parse_from_bytes(&fs::read(dir.join("assembled.pb")).unwrap()).unwrap();
    let function = &mut envelope.backend.as_mut().unwrap().functions[0];
    let span = function.instructions[0].span.clone();
    let mut pop = w::SimpleOp::new();
    pop.operation = w::Operation::POP.into();
    let mut ret = w::SimpleOp::new();
    ret.operation = w::Operation::RET.into();
    let instruction = |operation| {
        let mut i = w::Instruction::new();
        i.span = span.clone();
        i.operation = Some(W::Simple(operation));
        i
    };
    function.instructions = vec![instruction(pop), instruction(ret)];
    let graph =
        admit(&envelope.write_to_bytes().unwrap(), "core-v1").expect("structurally admitted");
    let error = prometeu_irbackend::lowering::lower(&graph).unwrap_err();
    assert_eq!(error.code, "MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW");
    assert!(error.message.contains("underflow"));
    assert!(error.path.contains("functions[0]"));
    let diagnostic = error.diagnostic.expect("source-attributed lowering failure");
    assert_eq!(diagnostic.attribution, prometeu_irbackend::AttributionKind::Generated);
    let span = diagnostic.span.expect("generated source anchor");
    assert_eq!((span.file_id, span.start, span.end), (0, 2, 4));
    assert_eq!(diagnostic.pc, Some(0));
    assert!(diagnostic.semantic_facts.entries.iter().any(|e| e.key.as_deref() == Some("missing")));
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE")
            .expect("IRBACKEND_JAVA_FIXTURE must name the exported Java fixture directory"),
    );
    let bytes = fs::read(dir.join("assembled.pb")).expect("read assembled.pb");
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("assembled.oracle.json")).expect("read assembled.oracle.json"),
    )
    .expect("parse oracle");
    let profile = oracle["profile"].as_str().unwrap();
    let graph = admit(&bytes, profile).expect("Java graph must be admitted by Rust");
    let b = graph.backend();
    assert_eq!(b.entry_module_id.unwrap() as i64, oracle["entry_module"].as_i64().unwrap());
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    assert_eq!(
        b.functions.iter().map(|f| f.callable_id.unwrap() as i64).collect::<Vec<_>>(),
        oracle["function_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_i64().unwrap())
            .collect::<Vec<_>>()
    );
    let f = &b.functions[0];
    let kinds: Vec<&str> = f
        .instructions
        .iter()
        .map(|i| match i.operation.as_ref().unwrap() {
            instruction::Operation::PushF64(_) => "PUSH_F64",
            instruction::Operation::PushI32(_) => "PUSH_I32",
            instruction::Operation::PushI64(_) => "PUSH_I64",
            instruction::Operation::PushBool(_) => "PUSH_BOOL",
            instruction::Operation::PushConst(_) => "PUSH_CONST",
            instruction::Operation::Simple(op) => match op.operation.value() {
                19 => "POP",
                20 => "ADD",
                38 => "RET",
                _ => panic!("unexpected simple operation"),
            },
            _ => panic!("unexpected fixture instruction"),
        })
        .collect();
    assert_eq!(
        kinds,
        oracle["instruction_kinds"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect::<Vec<_>>()
    );
    assert_eq!(kinds[0], oracle["first_instruction"].as_str().unwrap());
    if let instruction::Operation::PushF64(x) = f.instructions[0].operation.as_ref().unwrap() {
        assert_eq!(format!("{:016x}", x.bits.unwrap()), oracle["f64_bits_hex"].as_str().unwrap());
    } else {
        panic!("expected float");
    }
    if let instruction::Operation::PushI32(x) = f.instructions[2].operation.as_ref().unwrap() {
        assert_eq!(x.value.unwrap() as i64, oracle["i32_min"].as_i64().unwrap());
    } else {
        panic!("expected i32");
    }
    if let instruction::Operation::PushI64(x) = f.instructions[4].operation.as_ref().unwrap() {
        assert_eq!(x.value.unwrap().to_string(), oracle["i64_max_decimal"].as_str().unwrap());
    } else {
        panic!("expected i64");
    }
    if let instruction::Operation::PushConst(x) = f.instructions[6].operation.as_ref().unwrap() {
        assert_eq!(x.value.as_deref(), Some(""));
        assert_eq!(oracle["empty_string_present"], true);
    } else {
        panic!("expected text");
    }
    let span = f.instructions[0].span.as_ref().unwrap();
    assert_eq!(span.file_id.unwrap() as i64, oracle["span"]["file"].as_i64().unwrap());
    assert_eq!(span.start.unwrap(), oracle["span"]["start"].as_i64().unwrap());
    assert_eq!(span.end.unwrap(), oracle["span"]["end"].as_i64().unwrap());
    let registry = b.registry.as_ref().unwrap();
    assert_eq!(
        registry.types.iter().map(|t| t.identity.as_str()).collect::<Vec<_>>(),
        oracle["registry_type_keys"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect::<Vec<_>>()
    );
    let life = b.lifecycle.as_ref().unwrap();
    assert_eq!(
        life.frame_root.as_ref().unwrap().callable_id.unwrap() as i64,
        oracle["frame_id"].as_i64().unwrap()
    );
    assert_eq!(
        life.modules[0]
            .file_initializers
            .iter()
            .map(|x| x.callable_id.unwrap() as i64)
            .collect::<Vec<_>>(),
        oracle["file_initializer_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|x| x.as_i64().unwrap())
            .collect::<Vec<_>>()
    );
    assert_eq!(b.synthetic_functions[0].anchor, oracle["synthetic_origin"].as_str().unwrap());
    let rom = &b.rom_assets[0];
    assert_eq!(rom.id.unwrap() as u64, oracle["rom"]["id"].as_u64().unwrap());
    assert_eq!(
        rom.payload.as_ref().unwrap().iter().map(|x| format!("{x:02x}")).collect::<String>(),
        oracle["rom"]["bytes_hex"].as_str().unwrap()
    );
    assert_eq!(
        rom.relocations[0].offset.unwrap() as u64,
        oracle["rom"]["relocations"][0]["offset"].as_u64().unwrap()
    );
    assert_eq!(rom.relocations[0].text, oracle["rom"]["relocations"][0]["text"].as_str().unwrap());
    let facts = f.semantic_facts.as_ref().unwrap();
    let missing = facts.entries.iter().find(|e| e.key.as_deref() == Some("missing")).unwrap();
    assert!(matches!(missing.value.as_ref().unwrap().kind, Some(value::Kind::NullValue(true))));
    assert!(oracle["facts"]["missing"].is_null());
    let locals = facts.entries.iter().find(|e| e.key.as_deref() == Some("debugLocals")).unwrap();
    if let Some(value::Kind::List(list)) = &locals.value.as_ref().unwrap().kind {
        if let Some(value::Kind::Object(obj)) = &list.values[0].kind {
            let name = obj.entries.iter().find(|e| e.key.as_deref() == Some("name")).unwrap();
            let slot = obj.entries.iter().find(|e| e.key.as_deref() == Some("slot")).unwrap();
            assert!(
                matches!(&name.value.as_ref().unwrap().kind, Some(value::Kind::StringValue(s)) if s == oracle["facts"]["debugLocals"][0]["name"].as_str().unwrap())
            );
            assert!(
                matches!(slot.value.as_ref().unwrap().kind, Some(value::Kind::IntValue(n)) if n as i64 == oracle["facts"]["debugLocals"][0]["slot"].as_i64().unwrap())
            );
        } else {
            panic!("expected local object")
        }
    } else {
        panic!("expected locals list")
    }
    let original = Envelope::parse_from_bytes(&bytes).unwrap();
    let mut experimental = original.clone();
    experimental.compatibility.as_mut().unwrap().vm_profile = Some("experimental-v1".into());
    let experimental_bytes = experimental.write_to_bytes().unwrap();
    assert!(admit(&experimental_bytes, "experimental-v1").is_ok());
    assert_eq!(admit(&experimental_bytes, "core-v1").err().unwrap().code, "compatibility");
    let mut unsupported = original.clone();
    unsupported.compatibility.as_mut().unwrap().vm_profile = Some("future-profile".into());
    assert_eq!(
        admit(&unsupported.write_to_bytes().unwrap(), "future-profile").err().unwrap().code,
        "profile"
    );
    let mut invalid = original.clone();
    invalid.backend.as_mut().unwrap().functions[0].instructions[0]
        .special_fields
        .mut_unknown_fields()
        .add_varint(99, 1);
    let error = admit(&invalid.write_to_bytes().unwrap(), profile).err().unwrap();
    assert_eq!(error.code, "unknown_field");
    assert!(error.path.contains("instructions[0]"));
    let mut invalid = original.clone();
    invalid.compatibility.as_mut().unwrap().pbx_version = None;
    assert_eq!(
        admit(&invalid.write_to_bytes().unwrap(), profile).err().unwrap().code,
        "compatibility"
    );
    let mut invalid = original.clone();
    if let Some(instruction::Operation::PushF64(x)) =
        &mut invalid.backend.as_mut().unwrap().functions[0].instructions[0].operation
    {
        x.bits = Some(f64::NAN.to_bits());
    }
    assert!(admit(&invalid.write_to_bytes().unwrap(), profile).is_err());
    let mut invalid = original.clone();
    invalid.backend.as_mut().unwrap().functions[0].instructions[0].operation = None;
    assert!(admit(&invalid.write_to_bytes().unwrap(), profile).is_err());
    let mut invalid = original.clone();
    invalid.compatibility.as_mut().unwrap().intrinsics_sha256[0] ^= 1;
    assert_eq!(admit(&invalid.write_to_bytes().unwrap(), profile).err().unwrap().code, "catalog");
    let mut invalid = original.clone();
    invalid
        .backend
        .as_mut()
        .unwrap()
        .lifecycle
        .as_mut()
        .unwrap()
        .frame_root
        .as_mut()
        .unwrap()
        .callable_id = Some(9999);
    let bytes = invalid.write_to_bytes().unwrap();
    let first = admit(&bytes, profile).err().unwrap();
    let second = admit(&bytes, profile).err().unwrap();
    assert_eq!(first.code, "reference");
    assert_eq!(first, second);
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_closure_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let bytes = fs::read(dir.join("closure.pb")).expect("read closure.pb");
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("closure.oracle.json")).expect("read closure oracle"),
    )
    .unwrap();
    let graph =
        admit(&bytes, oracle["profile"].as_str().unwrap()).expect("admit Java closure graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    assert_eq!(
        b.functions.iter().map(|f| f.callable_id.unwrap() as i64).collect::<Vec<_>>(),
        oracle["function_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_i64().unwrap())
            .collect::<Vec<_>>()
    );
    let mut names = Vec::new();
    for i in b.functions.iter().flat_map(|f| &f.instructions) {
        if let Some(instruction::Operation::Registry(op)) = &i.operation {
            match op.operation.value() {
                3 => {
                    names.push("GET_CAPTURE");
                    assert_eq!(
                        op.member.unwrap() as u64,
                        oracle["capture_index"].as_u64().unwrap()
                    );
                }
                1 => {
                    names.push("MAKE_CLOSURE");
                    assert_eq!(
                        op.function_id.unwrap() as i64,
                        oracle["captured_callable"].as_i64().unwrap()
                    );
                }
                2 => names.push("CALL_CLOSURE"),
                n => panic!("unexpected registry operation {n}"),
            }
        }
    }
    assert_eq!(
        names,
        oracle["registry_operations"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect::<Vec<_>>()
    );
    assert_eq!(
        b.functions[0].metadata.as_ref().unwrap().captures[0],
        oracle["captured_type"].as_str().unwrap()
    );
    assert!(b.functions.iter().flat_map(|f| &f.instructions).any(|i| matches!(&i.operation, Some(instruction::Operation::PushI32(x)) if x.value.map(i64::from) == oracle["literal_i32"].as_i64())));
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_array_copy_fixtures_match_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("array-copy.oracle.json")).expect("read array-copy oracle"),
    )
    .expect("parse array-copy oracle");
    for (filename, fault) in [("array-copy.pb", false), ("array-copy-fault.pb", true)] {
        let graph = admit(
            &fs::read(dir.join(filename)).expect("read array-copy fixture"),
            oracle["profile"].as_str().unwrap(),
        )
        .expect("admit Java array-copy graph");
        let b = graph.backend();
        assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
        assert_eq!(
            b.registry
                .as_ref()
                .unwrap()
                .types
                .iter()
                .map(|t| t.identity.as_str())
                .collect::<Vec<_>>(),
            oracle["registry_type_keys"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_str().unwrap())
                .collect::<Vec<_>>()
        );
        let code = &b.functions[0].instructions;
        let mut operations = Vec::new();
        for instruction in code {
            if let Some(instruction::Operation::Registry(op)) = &instruction.operation {
                let (name, expected_type) = match op.operation.value() {
                    17 => ("ARRAY_NEW", "copy:array"),
                    20 => ("ARRAY_SET", "copy:array"),
                    21 => ("ARRAY_COPY", "copy:array"),
                    14 => ("STRUCT_NEW", "copy:holder"),
                    15 => ("STRUCT_GET", "copy:holder"),
                    n => panic!("unexpected registry operation {n}"),
                };
                assert_eq!(op.type_.as_deref(), Some(expected_type));
                if name == "STRUCT_GET" {
                    assert_eq!(op.member, Some(0));
                }
                operations.push(name);
            }
        }
        let expected = oracle["operations"].as_array().unwrap();
        let mut expected_operations = vec![expected[0].as_str().unwrap()];
        expected_operations.extend(std::iter::repeat_n(
            expected[1].as_str().unwrap(),
            oracle["array_length"].as_u64().unwrap() as usize,
        ));
        if fault {
            expected_operations.extend(
                oracle["fault_variant_adds"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .map(|v| v.as_str().unwrap()),
            );
        }
        expected_operations.push(expected[2].as_str().unwrap());
        assert_eq!(operations, expected_operations, "{filename}");
        let number = |index: usize| match &code[index].operation {
            Some(instruction::Operation::PushI64(x)) => x.value.unwrap(),
            _ => panic!("expected i64 at {index}"),
        };
        assert_eq!(number(0), oracle["array_length"].as_i64().unwrap());
        assert_eq!(number(code.len() - 6), oracle["copy_source"].as_i64().unwrap());
        assert_eq!(number(code.len() - 4), oracle["copy_destination"].as_i64().unwrap());
        assert_eq!(
            number(code.len() - 3),
            oracle[if fault { "fault_count" } else { "copy_count" }].as_i64().unwrap()
        );
    }
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_identity_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("identity.oracle.json")).expect("read identity oracle"),
    )
    .expect("parse identity oracle");
    let graph = admit(
        &fs::read(dir.join("identity.pb")).expect("read identity fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java identity graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    let f = &b.functions[0];
    assert_eq!(
        f.metadata.as_ref().unwrap().signature.as_ref().unwrap().results,
        vec![oracle["return_type"].as_str().unwrap()]
    );
    let implementation = &b.registry.as_ref().unwrap().implementations[0];
    let owner = oracle["owner"].as_str().unwrap();
    let trait_type = oracle["trait"].as_str().unwrap();
    assert_eq!(implementation.identity, oracle["implementation"].as_str().unwrap());
    assert_eq!(implementation.owner, owner);
    assert_eq!(implementation.trait_, trait_type);
    let labels = oracle["registry_operations"].as_array().unwrap();
    let expected_names =
        [3, 0, 3, 1, 3, 2, 3, 4, 5, 6, 4, 6, 7, 3, 7].map(|i| labels[i].as_str().unwrap());
    let expected_types = [
        owner, owner, owner, owner, owner, owner, owner, owner, owner, owner, trait_type, owner,
        owner, owner, owner,
    ];
    let expected_targets = [
        None,
        Some(owner),
        None,
        Some(trait_type),
        None,
        Some(owner),
        None,
        None,
        None,
        Some(trait_type),
        None,
        Some(trait_type),
        Some(trait_type),
        None,
        Some(owner),
    ];
    let ops: Vec<_> = f
        .instructions
        .iter()
        .filter_map(|i| match &i.operation {
            Some(instruction::Operation::Registry(op)) => Some(op),
            _ => None,
        })
        .collect();
    assert_eq!(ops.len(), expected_names.len());
    for (index, op) in ops.iter().enumerate() {
        let name = match op.operation.value() {
            14 => "STRUCT_NEW",
            8 => "REF_IS_EXACT",
            9 => "REF_IMPLEMENTS",
            11 => "REF_CAST",
            12 => "REF_IDENTITY_HASH",
            16 => "STRUCT_SET",
            10 => "REF_TO_TRAIT",
            13 => "REF_IDENTITY_EQ",
            n => panic!("unexpected registry operation {n}"),
        };
        assert_eq!(name, expected_names[index]);
        assert_eq!(op.type_.as_deref(), Some(expected_types[index]));
        assert_eq!(op.target_type.as_deref(), expected_targets[index]);
        assert_eq!(op.member, Some(0), "{name} at {index}");
    }
    assert!(f.instructions.iter().any(|i| matches!(&i.operation, Some(instruction::Operation::PushI64(x)) if x.value == oracle["stored_i64"].as_i64())));
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_dynamic_array_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("dynamic-array.oracle.json")).expect("read dynamic array oracle"),
    )
    .expect("parse dynamic array oracle");
    let graph = admit(
        &fs::read(dir.join("dynamic-array.pb")).expect("read dynamic array fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java dynamic array graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    let code = &b.functions[0].instructions;
    let labels = oracle["registry_operations"].as_array().unwrap();
    let expected = [0, 1, 0, 2, 3, 4, 5].map(|i| labels[i].as_str().unwrap());
    let ops: Vec<_> = code
        .iter()
        .filter_map(|i| match &i.operation {
            Some(instruction::Operation::Registry(op)) => Some(op),
            _ => None,
        })
        .collect();
    assert_eq!(ops.len(), expected.len());
    for (index, op) in ops.iter().enumerate() {
        let name = match op.operation.value() {
            5 => "DYN_PACK",
            6 => "DYN_UNPACK",
            7 => "DYN_CAN_UNPACK",
            17 => "ARRAY_NEW",
            18 => "ARRAY_LEN",
            19 => "ARRAY_GET",
            n => panic!("unexpected registry operation {n}"),
        };
        assert_eq!(name, expected[index]);
        assert_eq!(op.type_.as_deref(), oracle[if index < 4 { "type" } else { "array" }].as_str());
        assert_eq!(op.member, Some(0));
        assert_eq!(op.target_type, None);
    }
    let i32_values: Vec<_> = code
        .iter()
        .filter_map(|i| match &i.operation {
            Some(instruction::Operation::PushI32(x)) => x.value,
            _ => None,
        })
        .collect();
    assert_eq!(i32_values, vec![oracle["value"].as_i64().unwrap() as i32; 2]);
    let i64_values: Vec<_> = code
        .iter()
        .filter_map(|i| match &i.operation {
            Some(instruction::Operation::PushI64(x)) => x.value,
            _ => None,
        })
        .collect();
    assert_eq!(
        i64_values,
        vec![oracle["array_length"].as_i64().unwrap(), oracle["array_index"].as_i64().unwrap()]
    );
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_trait_call_fixture_matches_oracle() {
    use prometeu_irbackend::wire::irbackend::type_declaration::Body;
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("trait-call.oracle.json")).expect("read trait call oracle"),
    )
    .expect("parse trait call oracle");
    let graph = admit(
        &fs::read(dir.join("trait-call.pb")).expect("read trait call fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java trait call graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    assert_eq!(
        b.functions.iter().map(|f| f.callable_id.unwrap() as i64).collect::<Vec<_>>(),
        oracle["function_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_i64().unwrap())
            .collect::<Vec<_>>()
    );
    let owner = oracle["owner"].as_str().unwrap();
    let trait_type = oracle["trait"].as_str().unwrap();
    let registry = b.registry.as_ref().unwrap();
    let implementation = &registry.implementations[0];
    assert_eq!(implementation.owner, owner);
    assert_eq!(implementation.trait_, trait_type);
    assert_eq!(
        implementation.methods,
        vec![oracle["implementation_callable"].as_i64().unwrap() as i32]
    );
    let declaration = registry.types.iter().find(|t| t.identity == trait_type).unwrap();
    let trait_def = match &declaration.body {
        Some(Body::Trait(t)) => t,
        _ => panic!("expected trait declaration"),
    };
    let method = &trait_def.methods[oracle["method_index"].as_u64().unwrap() as usize];
    assert_eq!(method.name.as_deref(), Some("run"));
    let signature = method.signature.as_ref().unwrap();
    assert!(signature.parameters.is_empty() && signature.results.is_empty());
    let impl_sig = b.functions[1].metadata.as_ref().unwrap().signature.as_ref().unwrap();
    assert_eq!(impl_sig.parameters.len(), 1);
    assert_eq!(impl_sig.parameters[0].type_, owner);
    assert!(impl_sig.results.is_empty());
    let ops: Vec<_> = b.functions[0]
        .instructions
        .iter()
        .filter_map(|i| match &i.operation {
            Some(instruction::Operation::Registry(op)) => Some(op),
            _ => None,
        })
        .collect();
    let labels = oracle["registry_operations"].as_array().unwrap();
    assert_eq!(ops.len(), labels.len());
    for (index, op) in ops.iter().enumerate() {
        let name = match op.operation.value() {
            14 => "STRUCT_NEW",
            10 => "REF_TO_TRAIT",
            4 => "CALL_TRAIT",
            n => panic!("unexpected registry operation {n}"),
        };
        assert_eq!(name, labels[index].as_str().unwrap());
        assert_eq!(op.type_.as_deref(), Some(if index == 2 { trait_type } else { owner }));
        assert_eq!(op.target_type.as_deref(), if index == 1 { Some(trait_type) } else { None });
        assert_eq!(op.member.unwrap() as u64, oracle["method_index"].as_u64().unwrap());
    }
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_arithmetic_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("arithmetic.oracle.json")).expect("read arithmetic oracle"),
    )
    .expect("parse arithmetic oracle");
    let graph = admit(
        &fs::read(dir.join("arithmetic.pb")).expect("read arithmetic fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java arithmetic graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    let code = &b.functions[0].instructions;
    let labels = oracle["binary_operations"].as_array().unwrap();
    assert_eq!(code.len(), labels.len() * 4 + 4);
    for (index, label) in labels.iter().enumerate() {
        let chunk = &code[index * 4..index * 4 + 4];
        for (i, operand) in oracle["binary_operands"].as_array().unwrap().iter().enumerate() {
            assert!(
                matches!(&chunk[i].operation, Some(instruction::Operation::PushI32(x)) if x.value.map(i64::from) == operand.as_i64())
            );
        }
        let op = match &chunk[2].operation {
            Some(instruction::Operation::Simple(op)) => op.operation.value(),
            _ => panic!("expected arithmetic operation"),
        };
        let name = match op {
            21 => "SUB",
            22 => "MUL",
            24 => "MOD",
            27 => "LT",
            28 => "LTE",
            29 => "GT",
            30 => "GTE",
            _ => panic!("unexpected arithmetic operation {op}"),
        };
        assert_eq!(name, label.as_str().unwrap());
        assert!(
            matches!(&chunk[3].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 19)
        );
    }
    let tail = &code[labels.len() * 4..];
    assert!(
        matches!(&tail[0].operation, Some(instruction::Operation::PushI32(x)) if x.value.map(i64::from) == oracle["unary_operand"].as_i64())
    );
    assert!(
        matches!(&tail[1].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 34)
    );
    assert_eq!(oracle["unary_operation"].as_str(), Some("NEG"));
    assert!(
        matches!(&tail[2].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 19)
    );
    assert!(
        matches!(&tail[3].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 38)
    );
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_rom_operations_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("rom-operations.oracle.json")).expect("read ROM oracle"),
    )
    .expect("parse ROM oracle");
    let graph = admit(
        &fs::read(dir.join("rom-operations.pb")).expect("read ROM fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java ROM graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    let asset = &b.rom_assets[0];
    assert_eq!(asset.id.unwrap() as u64, oracle["asset_id"].as_u64().unwrap());
    assert_eq!(
        asset.payload.as_ref().unwrap().len() as u64,
        oracle["payload_bytes"].as_u64().unwrap()
    );
    assert!(asset.payload.as_ref().unwrap().iter().all(|byte| *byte == 0));
    let mut operations = Vec::new();
    let mut indices = Vec::new();
    let mut keys = Vec::new();
    for i in &b.functions[0].instructions {
        match &i.operation {
            Some(instruction::Operation::Indexed(op))
                if (1..=13).contains(&op.operation.value()) =>
            {
                let kind = op.operation.value();
                operations.push(kind);
                assert_eq!(
                    op.index.map(i64::from),
                    oracle[if kind == 1 { "asset_id" } else { "offset" }].as_i64()
                );
            }
            Some(instruction::Operation::Simple(op))
                if (1..=13).contains(&op.operation.value()) =>
            {
                operations.push(op.operation.value())
            }
            Some(instruction::Operation::PushI64(op)) => indices.push(op.value.unwrap()),
            Some(instruction::Operation::PushConst(op)) => keys.push(op.value.as_deref().unwrap()),
            _ => {}
        }
    }
    assert_eq!(
        operations,
        vec![
            1, 2, 1, 3, 1, 4, 1, 5, 1, 6, 1, 10, 1, 11, 1, 5, 7, 1, 5, 8, 1, 6, 9, 1, 10, 12, 1,
            11, 13
        ]
    );
    assert_eq!(indices, vec![oracle["array_index"].as_i64().unwrap(); 2]);
    assert_eq!(keys, vec![oracle["map_key"].as_str().unwrap(); 2]);
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_calls_traps_fixture_matches_oracle() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let oracle: Value = serde_json::from_slice(
        &fs::read(dir.join("calls-traps.oracle.json")).expect("read calls and traps oracle"),
    )
    .expect("parse calls and traps oracle");
    let graph = admit(
        &fs::read(dir.join("calls-traps.pb")).expect("read calls and traps fixture"),
        oracle["profile"].as_str().unwrap(),
    )
    .expect("admit Java calls and traps graph");
    let b = graph.backend();
    assert_eq!(b.entry_callable_name, oracle["entry_name"].as_str().unwrap());
    assert_eq!(
        b.functions.iter().map(|f| f.callable_id.unwrap() as i64).collect::<Vec<_>>(),
        oracle["function_ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_i64().unwrap())
            .collect::<Vec<_>>()
    );
    let code = &b.functions[0].instructions;
    assert_eq!(code.len(), 8);
    let host = match &code[0].operation {
        Some(instruction::Operation::CallHost(x)) => x.target.as_ref().unwrap(),
        _ => panic!("expected host call"),
    };
    assert_eq!(host.module, oracle["host"]["module"].as_str().unwrap());
    assert_eq!(host.name, oracle["host"]["name"].as_str().unwrap());
    assert_eq!(host.version, oracle["host"]["version"].as_u64());
    assert_eq!(host.arg_slots.map(u64::from), oracle["host"]["arg_slots"].as_u64());
    assert_eq!(host.ret_slots.map(u64::from), oracle["host"]["ret_slots"].as_u64());
    let intrinsic = match &code[1].operation {
        Some(instruction::Operation::CallIntrinsic(x)) => x,
        _ => panic!("expected intrinsic call"),
    };
    assert_eq!(intrinsic.name, oracle["intrinsic"]["name"].as_str().unwrap());
    assert_eq!(intrinsic.version, oracle["intrinsic"]["version"].as_u64());
    assert_eq!(intrinsic.id.map(i64::from), oracle["intrinsic"]["id"].as_i64());
    assert_eq!(intrinsic.arg_slots.map(u64::from), oracle["intrinsic"]["arg_slots"].as_u64());
    assert_eq!(intrinsic.ret_slots.map(u64::from), oracle["intrinsic"]["ret_slots"].as_u64());
    assert!(
        matches!(&code[2].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 19)
    );
    assert!(
        matches!(&code[3].operation, Some(instruction::Operation::BuiltinConst(x)) if Some(x.target.as_str()) == oracle["builtin"].as_str() && x.ret_slots == Some(1))
    );
    assert!(
        matches!(&code[4].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 19)
    );
    assert!(
        matches!(&code[5].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 14)
    );
    assert_eq!(oracle["has_null"], true);
    assert!(
        matches!(&code[6].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 19)
    );
    assert!(
        matches!(&code[7].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 38)
    );
    assert!(
        matches!(&b.functions[1].instructions[0].operation, Some(instruction::Operation::Simple(op)) if op.operation.value() == 36)
    );
    assert!(
        matches!(&b.functions[2].instructions[0].operation, Some(instruction::Operation::Indexed(op)) if op.operation.value() == 37 && op.index.map(i64::from) == oracle["trap_cause"].as_i64())
    );
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn java_fixtures_lower_to_verified_irvm() {
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    for name in [
        "assembled.pb",
        "closure.pb",
        "array-copy.pb",
        "array-copy-fault.pb",
        "identity.pb",
        "dynamic-array.pb",
        "trait-call.pb",
        "arithmetic.pb",
        "rom-operations.pb",
        "calls-traps.pb",
    ] {
        let graph = admit(&fs::read(dir.join(name)).unwrap(), "core-v1").unwrap();
        let result =
            prometeu_irbackend::lowering::lower(&graph).unwrap_or_else(|e| panic!("{name}: {e}"));
        assert_eq!(result.profile, "core-v1");
        assert_eq!(result.functions[0].name, "main");
    }
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn branch_labels_lower_to_instruction_byte_offsets() {
    use prometeu_irbackend::wire::irbackend::{self as w, instruction::Operation as W};
    let dir = PathBuf::from(
        env::var_os("IRBACKEND_JAVA_FIXTURE").expect("IRBACKEND_JAVA_FIXTURE is required"),
    );
    let bytes = fs::read(dir.join("assembled.pb")).expect("read assembled fixture");
    let mut envelope = Envelope::parse_from_bytes(&bytes).unwrap();
    let function = &mut envelope.backend.as_mut().unwrap().functions[0];
    let span = function.instructions[0].span.clone();
    let instruction = |operation| {
        let mut i = w::Instruction::new();
        i.span = span.clone();
        i.operation = Some(operation);
        i
    };
    let mut boolean = w::Boolean::new();
    boolean.value = Some(true);
    let mut branch = w::Branch::new();
    branch.operation = w::Operation::JMP_IF_FALSE.into();
    branch.label = "end".into();
    let mut label = w::Branch::new();
    label.operation = w::Operation::LABEL.into();
    label.label = "end".into();
    let mut ret = w::SimpleOp::new();
    ret.operation = w::Operation::RET.into();
    function.max_stack_slots = Some(1);
    function.instructions = vec![
        instruction(W::PushBool(boolean)),
        instruction(W::Branch(branch)),
        instruction(W::Simple(ret.clone())),
        instruction(W::Branch(label)),
        instruction(W::Simple(ret)),
    ];
    let graph = admit(&envelope.write_to_bytes().unwrap(), "core-v1").unwrap();
    let result = prometeu_irbackend::lowering::lower(&graph).unwrap();
    let code = &result.functions[0].operations;
    assert_eq!(code.iter().map(|x| x.pc).collect::<Vec<_>>(), vec![0, 3, 9, 11]);
    assert_eq!(code[1].immediate, Some(11));
}

#[test]
#[ignore = "requires the exported Java fixture; dedicated gate runs with --include-ignored"]
fn emitted_pbx_is_deterministic_and_loadable() {
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let mut fixtures: Vec<_> = fs::read_dir(dir)
        .unwrap()
        .map(|e| e.unwrap().path())
        .filter(|p| p.extension().is_some_and(|e| e == "pb"))
        .collect();
    fixtures.sort();
    assert_eq!(fixtures.len(), 10);
    for path in fixtures {
        let graph = admit(&fs::read(&path).unwrap(), "core-v1").unwrap();
        let program = prometeu_irbackend::lowering::lower(&graph).unwrap();
        let bytes = prometeu_irbackend::compile(&fs::read(&path).unwrap(), "core-v1").unwrap();
        assert_eq!(
            bytes,
            prometeu_irbackend::compile(&fs::read(&path).unwrap(), "core-v1").unwrap()
        );
        let mut budget = prometeu_bytecode::load_limits::LoadBudget::new(Default::default());
        let image =
            prometeu_bytecode::registry_codec::OwnedPbx::parse(&bytes, &mut budget).unwrap();
        let mut vm_budget = prometeu_bytecode::load_limits::LoadBudget::new(Default::default());
        let loaded = prometeu_vm::ValidatedProgramImage::load(&bytes, &mut vm_budget, u64::MAX);
        if path.file_name().unwrap() == "calls-traps.pb" {
            // This wire fixture intentionally uses a synthetic, unregistered host ABI.
            let error = loaded.unwrap_err();
            assert!(format!("{error:?}").contains("UnknownSyscall"));
        } else {
            loaded.unwrap_or_else(|error| panic!("{}: {error:?}", path.display()));
        }
        assert_eq!(image.registry.declarations().functions.len(), program.functions.len());
        for (function, declaration) in
            program.functions.iter().zip(&image.registry.declarations().functions)
        {
            for op in &function.operations {
                let pc = (declaration.code_offset + op.pc) as usize;
                assert_eq!(
                    u16::from_le_bytes(image.code[pc..pc + 2].try_into().unwrap()),
                    op.opcode as u16
                );
            }
        }
    }
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn malformed_graph_references_and_labels_are_rejected() {
    use prometeu_irbackend::wire::irbackend::{self as w, instruction::Operation as W};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let original =
        Envelope::parse_from_bytes(&fs::read(dir.join("assembled.pb")).unwrap()).unwrap();
    let mut duplicate_function = original.clone();
    let backend = duplicate_function.backend.as_mut().unwrap();
    backend.functions[1].callable_id = backend.functions[0].callable_id;
    let error = admit(&duplicate_function.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.message.contains("duplicate callable id"), "{error:?}");
    let mut duplicate_global = original.clone();
    let backend = duplicate_global.backend.as_mut().unwrap();
    backend.globals.push(backend.globals[0].clone());
    let error = admit(&duplicate_global.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.message.contains("duplicate global slot"), "{error:?}");
    let mut missing_call = original.clone();
    let mut call = w::FunctionCall::new();
    call.callable_id = Some(999);
    missing_call.backend.as_mut().unwrap().functions[0].instructions[0].operation =
        Some(W::CallFunction(call));
    let bytes = missing_call.write_to_bytes().unwrap();
    let error = admit(&bytes, "core-v1").err().unwrap();
    let repeated = admit(&bytes, "core-v1").err().unwrap();
    assert!(error.message.contains("missing callee"), "{error:?}");
    assert_eq!(
        (error.code, &error.path, &error.message),
        (repeated.code, &repeated.path, &repeated.message)
    );
    let mut unsupported = original.clone();
    let mut simple = w::SimpleOp::new();
    simple.operation = protobuf::EnumOrUnknown::from_i32(999);
    unsupported.backend.as_mut().unwrap().functions[0].instructions[0].operation =
        Some(W::Simple(simple));
    let bytes = unsupported.write_to_bytes().unwrap();
    let first = admit(&bytes, "core-v1").err().unwrap();
    let second = admit(&bytes, "core-v1").err().unwrap();
    assert!(first.message.contains("invalid simple operation"), "{first:?}");
    assert_eq!(
        (first.code, &first.path, &first.message),
        (second.code, &second.path, &second.message)
    );
    let mut bad_width = original.clone();
    let mut call = w::FunctionCall::new();
    call.callable_id = Some(20);
    call.arg_slots = Some(1);
    bad_width.backend.as_mut().unwrap().functions[0].instructions[0].operation =
        Some(W::CallFunction(call));
    let error = admit(&bad_width.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.message.contains("call width mismatch"), "{error:?}");
    let mut missing_global = original.clone();
    let mut global = w::IndexedOp::new();
    global.operation = w::Operation::GET_GLOBAL.into();
    global.index = Some(999);
    missing_global.backend.as_mut().unwrap().functions[0].instructions[0].operation =
        Some(W::Indexed(global));
    let error = admit(&missing_global.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.message.contains("undefined global"), "{error:?}");
    let mut bad_role = original.clone();
    bad_role
        .backend
        .as_mut()
        .unwrap()
        .lifecycle
        .as_mut()
        .unwrap()
        .frame_root
        .as_mut()
        .unwrap()
        .role = "FILE_INIT_FRAGMENT".into();
    let error = admit(&bad_role.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.message.contains("lifecycle role"), "{error:?}");
    let mut missing_label = original.clone();
    let function = &mut missing_label.backend.as_mut().unwrap().functions[0];
    let mut branch = w::Branch::new();
    branch.operation = w::Operation::JMP.into();
    branch.label = "absent".into();
    function.instructions[0].operation = Some(W::Branch(branch));
    let error = admit(&missing_label.write_to_bytes().unwrap(), "core-v1").err().unwrap();
    assert!(error.path.contains("functions[0]"), "{error:?}");
    assert!(error.message.contains("missing jump target"), "{error:?}");
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn exported_graphs_execute_in_vm() {
    use prometeu_bytecode::{load_limits::LoadBudget, Value};
    use prometeu_hal::vm_fault::VmFault;
    use prometeu_vm::{
        resource_budget::RuntimeLimits, HostContext, HostReturn, NativeInterface,
        ValidatedProgramImage, VirtualMachine,
    };
    struct NoNative;
    impl NativeInterface for NoNative {
        fn syscall(
            &mut self,
            _: u32,
            _: &[Value],
            _: &mut HostReturn,
            _: &mut HostContext,
        ) -> Result<(), VmFault> {
            panic!("unexpected host call")
        }
    }
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    for (name, trap) in [
        ("arithmetic", None),
        ("closure", None),
        ("dynamic-array", None),
        ("identity", None),
        ("trait-call", None),
        ("array-copy", None),
        ("array-copy-fault", Some((14, "NullReference"))),
        ("rom-operations", Some((4, "Expected ROM string constant"))),
    ] {
        let bytes = prometeu_irbackend::compile(
            &fs::read(dir.join(format!("{name}.pb"))).unwrap(),
            "core-v1",
        )
        .unwrap();
        let image =
            ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), 0)
                .unwrap();
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        let graph = admit(&fs::read(dir.join(format!("{name}.pb"))).unwrap(), "core-v1").unwrap();
        let lowered = prometeu_irbackend::lowering::lower(&graph).unwrap();
        let main = lowered.functions.iter().position(|f| f.name == "main").unwrap();
        vm.prepare_call(&main.to_string()).unwrap();
        let mut host = HostContext::new(None);
        let mut observed_trap = None;
        for _ in 0..10000 {
            if vm.is_halted() || vm.call_stack_is_empty() {
                break;
            }
            if let Err(reason) = vm.step(&mut NoNative, &mut host) {
                observed_trap = Some(reason);
                break;
            }
        }
        if let Some((code, message)) = trap {
            match observed_trap {
                Some(prometeu_vm::LogicalFrameEndingReason::Trap(info)) => {
                    assert_eq!(info.code, code, "{name}");
                    assert!(info.message.contains(message), "{name}: {info:?}");
                }
                other => panic!("{name}: expected trap, got {other:?}"),
            }
        } else {
            assert!(observed_trap.is_none(), "{name}: {observed_trap:?}");
            assert!(vm.is_halted() || vm.call_stack_is_empty(), "{name} did not terminate");
        }
        if name == "identity" {
            assert_eq!(vm.operand_stack_top(1).to_vec(), vec![Value::Boolean(true)]);
        }
    }
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn assembled_lowering_preserves_boundaries_and_metadata() {
    use prometeu_irbackend::lowering::{lower, Constant};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let graph = admit(&fs::read(dir.join("assembled.pb")).unwrap(), "core-v1").unwrap();
    let program = lower(&graph).unwrap();
    assert_eq!(program.functions.iter().map(|f| f.callable_id).collect::<Vec<_>>(), [19, 20, 21]);
    let main = &program.functions[0];
    assert_eq!(main.operations[2].name, "PUSH_I32");
    assert_eq!(main.operations[2].immediate, Some(i32::MIN as u32));
    assert!(program.constants.contains(&Constant::Int64(i64::MAX)));
    assert!(program.constants.contains(&Constant::Float64(0x8000_0000_0000_0000)));
    assert!(main.semantic_facts.entries.iter().any(|e| e.key.as_deref() == Some("debugLocals")));
    let span = main.operations[0].span.as_ref().unwrap();
    assert_eq!((span.file_id, span.start, span.end), (Some(0), Some(2), Some(4)));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn lowered_closure_and_trait_references_target_linked_declarations() {
    use prometeu_irbackend::lowering::{lower, ImageTypeBody};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let graph = admit(&fs::read(dir.join("closure.pb")).unwrap(), "core-v1").unwrap();
    let p = lower(&graph).unwrap();
    assert_eq!(p.functions.iter().map(|f| f.callable_id).collect::<Vec<_>>(), [91, 71]);
    assert!(matches!(p.registry.types[0].body, ImageTypeBody::Builtin(16)));
    match &p.registry.types[1].body {
        ImageTypeBody::Function(signature) => {
            assert!(signature.parameters.is_empty());
            assert_eq!(signature.results, [0]);
        }
        other => panic!("expected function type: {other:?}"),
    }
    let main = &p.functions[0];
    let closure = &main.operations[1];
    assert_eq!(
        (closure.name, closure.immediate, closure.second_immediate, closure.pops, closure.pushes),
        ("REGISTRY_MAKE_CLOSURE", Some(1), Some(1), 1, 1)
    );
    let call = &main.operations[2];
    assert_eq!(
        (call.name, call.immediate, call.second_immediate, call.pops, call.pushes),
        ("REGISTRY_CALL_CLOSURE", Some(1), None, 1, 1)
    );
    let captured = &p.functions[1];
    assert_eq!(
        (
            captured.param_slots,
            captured.local_slots,
            captured.return_slots,
            captured.max_stack_slots
        ),
        (0, 0, 1, 1)
    );
    assert_eq!(captured.metadata.captures, ["builtin:16"]);
    assert_eq!(captured.metadata.role, "NONE");
    assert_eq!(captured.metadata.signature.as_ref().unwrap().results, ["builtin:16"]);
    let get = &captured.operations[0];
    assert_eq!(
        (get.name, get.immediate, get.pops, get.pushes),
        ("REGISTRY_GET_CAPTURE", Some(0), 0, 1)
    );

    let graph = admit(&fs::read(dir.join("trait-call.pb")).unwrap(), "core-v1").unwrap();
    let p = lower(&graph).unwrap();
    assert_eq!(p.functions.iter().map(|f| f.callable_id).collect::<Vec<_>>(), [0, 1]);
    assert!(
        matches!(&p.registry.types[0].body, ImageTypeBody::Struct(fields) if fields.is_empty())
    );
    assert!(
        matches!(&p.registry.types[1].body, ImageTypeBody::Trait(methods) if methods.len() == 1 && methods[0].name.as_deref() == Some("run") && methods[0].signature.parameters.is_empty() && methods[0].signature.results.is_empty())
    );
    let implementation = &p.registry.implementations[0];
    assert_eq!(
        (
            implementation.declaration_key.as_str(),
            implementation.owner,
            implementation.trait_id,
            implementation.methods.as_slice()
        ),
        ("impl", 0, 1, &[1][..])
    );
    let ops = &p.functions[0].operations;
    assert_eq!(
        (ops[0].name, ops[0].immediate, ops[0].pops, ops[0].pushes),
        ("REGISTRY_STRUCT_NEW", Some(0), 0, 1)
    );
    assert_eq!(
        (ops[1].name, ops[1].immediate, ops[1].second_immediate, ops[1].pops, ops[1].pushes),
        ("REGISTRY_REF_TO_TRAIT", Some(0), Some(1), 1, 2)
    );
    assert_eq!(
        (ops[2].name, ops[2].immediate, ops[2].second_immediate, ops[2].pops, ops[2].pushes),
        ("REGISTRY_CALL_TRAIT", Some(1), Some(0), 2, 0)
    );
    let method = &p.functions[1];
    assert_eq!((method.param_slots, method.return_slots), (1, 0));
    assert_eq!(method.metadata.signature.as_ref().unwrap().parameters[0].type_, "example:owner");
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn lowered_calls_preserve_targets_widths_and_host_binding() {
    use prometeu_irbackend::{lowering::lower, wire::irbackend as w};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let graph = admit(&fs::read(dir.join("calls-traps.pb")).unwrap(), "core-v1").unwrap();
    let p = lower(&graph).unwrap();
    let host = &p.functions[0].operations[0];
    assert_eq!((host.name, host.immediate, host.pops, host.pushes), ("HOSTCALL", Some(0), 0, 0));
    let binding = host.host.as_ref().unwrap();
    assert_eq!(
        (
            binding.module.as_str(),
            binding.name.as_str(),
            binding.version,
            binding.arg_slots,
            binding.ret_slots
        ),
        ("gfx2d", "draw_pixel", Some(1), Some(0), Some(0))
    );
    let intrinsic = &p.functions[0].operations[1];
    assert_eq!(
        (intrinsic.name, intrinsic.immediate, intrinsic.pops, intrinsic.pushes),
        ("INTRINSIC", Some(0x2112), 0, 1)
    );
    assert!(p.constants.contains(&prometeu_irbackend::lowering::Constant::Int64(255)));

    // Exercise direct-call linking using the real assembled graph; callable 20 is
    // frame, which moves to image index 1 after the entrypoint is ordered first.
    let mut envelope =
        Envelope::parse_from_bytes(&fs::read(dir.join("assembled.pb")).unwrap()).unwrap();
    let function = &mut envelope.backend.as_mut().unwrap().functions[0];
    let mut call = w::FunctionCall::new();
    call.callable_id = Some(20);
    call.arg_slots = Some(0);
    call.ret_slots = Some(0);
    function.instructions[0].operation = Some(w::instruction::Operation::CallFunction(call));
    function.instructions.remove(1); // The replaced PUSH_F64's POP is no longer needed.
    let graph = admit(&envelope.write_to_bytes().unwrap(), "core-v1").unwrap();
    let p = lower(&graph).unwrap();
    let call = &p.functions[0].operations[0];
    assert_eq!((call.name, call.immediate, call.pops, call.pushes), ("CALL", Some(1), 0, 0));
    let span = call.span.as_ref().unwrap();
    assert_eq!((span.file_id, span.start, span.end), (Some(0), Some(2), Some(4)));
}
