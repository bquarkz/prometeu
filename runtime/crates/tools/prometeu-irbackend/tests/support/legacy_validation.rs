#![cfg(feature = "java-fixture")]

use prometeu_irbackend::{
    admit, lowering,
    wire::irbackend::{self as w, instruction::Operation as W},
    AttributionKind,
};
use protobuf::Message;
use std::{env, fs, path::PathBuf};

fn fixture() -> w::Envelope {
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    w::Envelope::parse_from_bytes(&fs::read(dir.join("assembled.pb")).unwrap()).unwrap()
}

fn simple(op: w::Operation) -> W {
    let mut value = w::SimpleOp::new();
    value.operation = op.into();
    W::Simple(value)
}
fn branch(op: w::Operation, label: &str) -> W {
    let mut value = w::Branch::new();
    value.operation = op.into();
    value.label = label.into();
    W::Branch(value)
}
fn push(value: i32) -> W {
    let mut number = w::Integer32::new();
    number.value = Some(value);
    W::PushI32(number)
}
fn with_code(code: Vec<W>, max_stack: u32) -> w::Envelope {
    let mut envelope = fixture();
    let function = &mut envelope.backend.as_mut().unwrap().functions[0];
    let span = function.instructions[0].span.clone();
    function.max_stack_slots = Some(max_stack);
    function.instructions = code
        .into_iter()
        .map(|operation| {
            let mut i = w::Instruction::new();
            i.span = span.clone();
            i.operation = Some(operation);
            i
        })
        .collect();
    envelope
}
fn lower_error(envelope: w::Envelope) -> prometeu_irbackend::AdmissionError {
    let graph = admit(&envelope.write_to_bytes().unwrap(), "core-v1").expect("graph admission");
    lowering::lower(&graph).unwrap_err()
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn stack_join_mismatch_has_generated_anchor_and_join_pc() {
    let error = lower_error(with_code(
        vec![
            push(1),
            branch(w::Operation::JMP_IF_TRUE, "join"),
            push(2),
            branch(w::Operation::LABEL, "join"),
            simple(w::Operation::RET),
        ],
        2,
    ));
    assert!(error.message.contains("stack height mismatch at join"), "{error:?}");
    let diagnostic = error.diagnostic.unwrap();
    assert_eq!(diagnostic.attribution, AttributionKind::Generated);
    let span = diagnostic.span.unwrap();
    assert_eq!((span.file_id, span.start, span.end), (0, 2, 4));
    assert_eq!(diagnostic.pc, Some(18));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn return_shape_and_unterminated_paths_are_rejected() {
    let error = lower_error(with_code(vec![push(1), simple(w::Operation::RET)], 1));
    assert!(error.message.contains("return stack height mismatch"), "{error:?}");
    let diagnostic = error.diagnostic.unwrap();
    assert_eq!(diagnostic.pc, Some(6));
    assert_eq!(diagnostic.parameters.get("expectedHeight"), Some(&0));
    assert_eq!(diagnostic.parameters.get("actualHeight"), Some(&1));
    let error = lower_error(with_code(vec![push(1)], 1));
    assert!(error.message.contains("unterminated path"), "{error:?}");
    assert_eq!(error.diagnostic.unwrap().pc, Some(0));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn stack_overflow_and_host_call_underflow_are_rejected() {
    let error = lower_error(with_code(vec![push(1), push(2), simple(w::Operation::RET)], 1));
    assert!(error.message.contains("stack overflow"), "{error:?}");
    assert_eq!(error.diagnostic.unwrap().pc, Some(6));
    let mut host = w::HostCall::new();
    host.module = "example".into();
    host.name = "consume".into();
    host.version = Some(1);
    host.arg_slots = Some(1);
    host.ret_slots = Some(0);
    let mut invocation = w::HostInvocation::new();
    invocation.target = protobuf::MessageField::some(host);
    invocation.arg_slots = Some(1);
    invocation.ret_slots = Some(0);
    let error = lower_error(with_code(vec![W::CallHost(invocation), simple(w::Operation::RET)], 1));
    assert!(error.message.contains("stack underflow"), "{error:?}");
    assert_eq!(error.diagnostic.unwrap().pc, Some(0));
}

fn trait_fixture() -> w::Envelope {
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    w::Envelope::parse_from_bytes(&fs::read(dir.join("trait-call.pb")).unwrap()).unwrap()
}
fn admission_error(envelope: &w::Envelope) -> prometeu_irbackend::AdmissionError {
    admit(&envelope.write_to_bytes().unwrap(), "core-v1").err().expect("must reject graph")
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn implementation_rejects_missing_method_wrong_count_and_wrong_owner() {
    let mut missing = trait_fixture();
    missing.backend.as_mut().unwrap().registry.as_mut().unwrap().implementations[0].methods[0] =
        999;
    assert!(admission_error(&missing).message.contains("unknown function"));
    let mut count = trait_fixture();
    count.backend.as_mut().unwrap().registry.as_mut().unwrap().implementations[0].methods.clear();
    assert!(admission_error(&count).message.contains("trait method count mismatch"));
    let mut owner = trait_fixture();
    owner.backend.as_mut().unwrap().registry.as_mut().unwrap().implementations[0].owner =
        "example:trait".into();
    assert!(admission_error(&owner).message.contains("owner/trait pair"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn invalid_function_signature_and_nonfinite_literal_are_rejected() {
    let mut invalid = trait_fixture();
    invalid.backend.as_mut().unwrap().functions[1]
        .metadata
        .as_mut()
        .unwrap()
        .signature
        .as_mut()
        .unwrap()
        .parameters
        .clear();
    let error = admission_error(&invalid);
    assert!(error.message.contains("signature slot count mismatch"), "{error:?}");
    let mut invalid = fixture();
    let function = &mut invalid.backend.as_mut().unwrap().functions[0];
    let mut number = w::Float64::new();
    number.bits = Some(f64::NAN.to_bits());
    function.instructions[0].operation = Some(W::PushF64(number));
    let error = admission_error(&invalid);
    assert!(error.message.contains("nonfinite f64"), "{error:?}");
    assert!(error.path.contains("functions[0].instructions[0]"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn optional_call_width_absence_differs_from_wrong_explicit_value() {
    let mut envelope = fixture();
    let function = &mut envelope.backend.as_mut().unwrap().functions[0];
    let mut call = w::FunctionCall::new();
    call.callable_id = Some(20);
    function.instructions[0].operation = Some(W::CallFunction(call));
    function.instructions.remove(1);
    let graph = admit(&envelope.write_to_bytes().unwrap(), "core-v1").unwrap();
    let p = lowering::lower(&graph).unwrap();
    assert_eq!((p.functions[0].operations[0].pops, p.functions[0].operations[0].pushes), (0, 0));
    let Some(W::CallFunction(call)) =
        envelope.backend.as_mut().unwrap().functions[0].instructions[0].operation.as_mut()
    else {
        unreachable!()
    };
    call.arg_slots = Some(1);
    assert!(admission_error(&envelope).message.contains("call width mismatch"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn admission_errors_keep_source_and_generated_attribution_without_a_byte_pc() {
    let mut envelope = fixture();
    let mut global = w::IndexedOp::new();
    global.operation = w::Operation::GET_GLOBAL.into();
    global.index = Some(999);
    envelope.backend.as_mut().unwrap().functions[0].instructions[0].operation =
        Some(W::Indexed(global));
    let error = admission_error(&envelope);
    assert!(error.message.contains("undefined global"));
    let d = error.diagnostic.unwrap();
    assert_eq!(d.attribution, AttributionKind::Generated);
    let span = d.span.unwrap();
    assert_eq!((span.file_id, span.start, span.end), (0, 2, 4));
    assert_eq!(d.pc, None);
    assert!(d.semantic_facts.entries.iter().any(|e| e.key.as_deref() == Some("debugLocals")));

    envelope.backend.as_mut().unwrap().synthetic_functions.clear();
    // Remove lifecycle, which otherwise requires the synthetic wrapper.
    envelope.backend.as_mut().unwrap().lifecycle.clear();
    let error = admission_error(&envelope);
    assert!(error.message.contains("undefined global"), "{error:?}");
    let d = error.diagnostic.unwrap();
    assert_eq!(d.attribution, AttributionKind::Source);
    let span = d.span.unwrap();
    assert_eq!((span.file_id, span.start, span.end), (0, 2, 4));
    assert_eq!(d.pc, None);
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn lifecycle_requires_unique_entry_wrapper_guard_and_synthetic_identity() {
    let mut missing = fixture();
    missing.backend.as_mut().unwrap().entry_callable_name = "missing".into();
    assert!(admission_error(&missing).message.contains("entrypoint missing or ambiguous"));
    let mut ambiguous = fixture();
    ambiguous.backend.as_mut().unwrap().functions[1].name = "main".into();
    assert!(admission_error(&ambiguous).message.contains("entrypoint missing or ambiguous"));
    let mut no_guard = fixture();
    no_guard.backend.as_mut().unwrap().globals.clear();
    assert!(admission_error(&no_guard).message.contains("missing or duplicate boot guard"));
    let mut duplicate_guard = fixture();
    let b = duplicate_guard.backend.as_mut().unwrap();
    let mut second = b.globals[0].clone();
    second.slot = Some(1);
    b.globals.push(second);
    assert!(admission_error(&duplicate_guard).message.contains("missing or duplicate boot guard"));
    let mut duplicate_synthetic = fixture();
    let b = duplicate_synthetic.backend.as_mut().unwrap();
    b.synthetic_functions.push(b.synthetic_functions[0].clone());
    assert!(admission_error(&duplicate_synthetic).message.contains("duplicate synthetic identity"));
    let mut no_wrapper = fixture();
    no_wrapper.backend.as_mut().unwrap().synthetic_functions.clear();
    assert!(admission_error(&no_wrapper).message.contains("published wrapper required"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn trait_implementation_must_use_owner_receiver() {
    let mut envelope = trait_fixture();
    envelope.backend.as_mut().unwrap().functions[1]
        .metadata
        .as_mut()
        .unwrap()
        .signature
        .as_mut()
        .unwrap()
        .parameters[0]
        .type_ = "example:trait".into();
    let error = admission_error(&envelope);
    assert!(error.message.contains("signature"), "{error:?}");
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn admission_never_uses_function_span_as_instruction_detection() {
    let mut envelope = fixture();
    let backend = envelope.backend.as_mut().unwrap();
    backend.synthetic_functions.clear();
    backend.lifecycle.clear();
    let function = &mut backend.functions[0];
    assert!(function.span.as_ref().is_some_and(|s| s.file_id == Some(0)));
    let mut global = w::IndexedOp::new();
    global.operation = w::Operation::GET_GLOBAL.into();
    global.index = Some(999);
    function.instructions[0].operation = Some(W::Indexed(global));
    let span = function.instructions[0].span.as_mut().unwrap();
    span.file_id = Some(-1);
    span.start = Some(0);
    span.end = Some(0);
    let error = admission_error(&envelope);
    assert!(error.message.contains("undefined global"));
    let diagnostic = error.diagnostic.unwrap();
    assert_eq!(diagnostic.attribution, AttributionKind::Unknown);
    assert_eq!(diagnostic.span, None);
    assert_eq!(diagnostic.pc, None);
    let related = diagnostic.related_function_span.unwrap();
    assert_eq!((related.file_id, related.start, related.end), (0, 2, 4));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn emitted_debug_maps_every_instruction_including_rom_and_function_boundaries() {
    use prometeu_bytecode::{load_limits::LoadBudget, registry_codec::OwnedPbx};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    for fixture in ["assembled", "rom-operations"] {
        let mut envelope =
            w::Envelope::parse_from_bytes(&fs::read(dir.join(format!("{fixture}.pb"))).unwrap())
                .unwrap();
        if fixture == "rom-operations" {
            for i in &mut envelope.backend.as_mut().unwrap().functions[0].instructions {
                let mut span = w::Span::new();
                span.file_id = Some(0);
                span.start = Some(2);
                span.end = Some(4);
                i.span = protobuf::MessageField::some(span);
            }
        }
        let wire = envelope.write_to_bytes().unwrap();
        let graph = admit(&wire, "core-v1").unwrap();
        let lowered = lowering::lower(&graph).unwrap();
        let bytes = prometeu_irbackend::compile(&wire, "core-v1").unwrap();
        let image = OwnedPbx::parse(&bytes, &mut LoadBudget::new(Default::default())).unwrap();
        let debug = image.debug.unwrap();
        if fixture == "rom-operations" {
            assert!(debug
                .pc_to_span
                .iter()
                .all(|(_, span)| (span.file_id, span.start, span.end) == (0, 2, 4)));
        }
        let mut expected = Vec::new();
        for (f, declaration) in
            lowered.functions.iter().zip(&image.registry.declarations().functions)
        {
            for op in &f.operations {
                expected.push(declaration.code_offset + op.pc);
            }
        }
        assert_eq!(
            debug.pc_to_span.iter().map(|(pc, _)| *pc).collect::<Vec<_>>(),
            expected,
            "{fixture}"
        );
        assert_eq!(
            debug.function_names.iter().map(|(i, n)| (*i, n.as_str())).collect::<Vec<_>>(),
            lowered
                .functions
                .iter()
                .enumerate()
                .map(|(i, f)| (i as u32, f.name.as_str()))
                .collect::<Vec<_>>()
        );
        for (i, declaration) in image.registry.declarations().functions.iter().enumerate() {
            if i > 0 {
                let prev = &image.registry.declarations().functions[i - 1];
                assert_eq!(declaration.code_offset, prev.code_offset + prev.code_len);
            }
        }
    }
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn invalid_lifecycle_reference_uses_its_declared_origin_as_context() {
    let mut envelope = fixture();
    let frame =
        envelope.backend.as_mut().unwrap().lifecycle.as_mut().unwrap().frame_root.as_mut().unwrap();
    frame.callable_id = Some(999);
    let origin = frame.origin.as_mut().unwrap();
    origin.start = Some(12);
    origin.end = Some(18);
    let error = admission_error(&envelope);
    assert!(error.message.contains("missing lifecycle callable"));
    let diagnostic = error.diagnostic.unwrap();
    assert_eq!(diagnostic.attribution, AttributionKind::SourceContext);
    let span = diagnostic.span.unwrap();
    assert_eq!((span.file_id, span.start, span.end), (0, 12, 18));
    assert_eq!(diagnostic.pc, None);
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn intrinsic_only_pbx_has_no_host_import_and_trap_cause_has_closed_range() {
    use prometeu_bytecode::{load_limits::LoadBudget, registry_codec::OwnedPbx};
    let dir = PathBuf::from(env::var_os("IRBACKEND_JAVA_FIXTURE").expect("fixture directory"));
    let mut envelope =
        w::Envelope::parse_from_bytes(&fs::read(dir.join("calls-traps.pb")).unwrap()).unwrap();
    envelope.backend.as_mut().unwrap().functions[0].instructions.remove(0);
    let bytes =
        prometeu_irbackend::compile(&envelope.write_to_bytes().unwrap(), "core-v1").unwrap();
    let image = OwnedPbx::parse(&bytes, &mut LoadBudget::new(Default::default())).unwrap();
    assert!(image.syscalls.is_empty());
    for (cause, valid) in [(0, false), (1, true), (65535, true), (65536, false)] {
        let mut candidate = envelope.clone();
        let function = candidate
            .backend
            .as_mut()
            .unwrap()
            .functions
            .iter_mut()
            .find(|f| f.name == "cause")
            .unwrap();
        let Some(W::Indexed(op)) = function.instructions[0].operation.as_mut() else {
            panic!("expected trap cause")
        };
        op.index = Some(cause);
        let result = admit(&candidate.write_to_bytes().unwrap(), "core-v1");
        assert_eq!(result.is_ok(), valid, "cause {cause}");
        if let Ok(graph) = result {
            lowering::lower(&graph).unwrap();
        }
    }
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn stack_join_failure_points_to_destination_and_preserves_heights() {
    let mut envelope = with_code(
        vec![
            push(1),
            branch(w::Operation::JMP_IF_TRUE, "join"),
            push(2),
            branch(w::Operation::LABEL, "join"),
            simple(w::Operation::RET),
        ],
        2,
    );
    let backend = envelope.backend.as_mut().unwrap();
    backend.synthetic_functions.clear();
    backend.lifecycle.clear();
    let target = backend.functions[0].instructions[4].span.as_mut().unwrap();
    target.start = Some(12);
    target.end = Some(14);
    let error = lower_error(envelope);
    assert!(error.path.ends_with("pc[18]"), "{error:?}");
    let d = error.diagnostic.unwrap();
    assert_eq!(d.attribution, AttributionKind::Source);
    assert_eq!(d.pc, Some(18));
    let span = d.span.unwrap();
    assert_eq!((span.start, span.end), (12, 14));
    assert_eq!(d.parameters.get("existingHeight"), Some(&0));
    assert_eq!(d.parameters.get("incomingHeight"), Some(&1));
    assert_eq!(d.function_index, Some(0));
    assert!(d.semantic_facts.entries.iter().any(|e| e.key.as_deref() == Some("debugLocals")));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn qualified_entrypoint_selects_module_and_missing_module_is_rejected() {
    let mut envelope = fixture();
    let b = envelope.backend.as_mut().unwrap();
    b.synthetic_functions.clear();
    b.lifecycle.clear();
    b.globals.clear();
    let mut alpha = w::Module::new();
    alpha.project = "app".into();
    alpha.path_segments.push("alpha".into());
    let mut beta = w::Module::new();
    beta.project = "app".into();
    beta.path_segments.push("beta".into());
    b.modules = vec![alpha, beta];
    b.functions[1].name = "main".into();
    b.functions[1].module_id = Some(1);
    b.entry_module_id = Some(1);
    let graph = admit(&envelope.write_to_bytes().unwrap(), "core-v1").unwrap();
    let p = lowering::lower(&graph).unwrap();
    assert_eq!((p.functions[0].callable_id, p.functions[0].module_id), (20, 1));
    envelope.backend.as_mut().unwrap().entry_module_id = Some(5);
    assert!(admission_error(&envelope).message.contains("entrypoint missing or ambiguous"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn lifecycle_module_must_resolve_and_be_unique() {
    let mut envelope = fixture();
    let b = envelope.backend.as_mut().unwrap();
    let mut module = w::Module::new();
    module.project = "app".into();
    b.modules.push(module);
    b.lifecycle.as_mut().unwrap().modules[0].module_id = Some(1);
    assert!(admission_error(&envelope).message.contains("module"));
    let mut envelope = fixture();
    let modules = &mut envelope.backend.as_mut().unwrap().lifecycle.as_mut().unwrap().modules;
    modules.push(modules[0].clone());
    assert!(admission_error(&envelope).message.contains("duplicate module"));
}

#[test]
#[ignore = "requires Java fixture; dedicated gate runs with --include-ignored"]
fn duplicate_global_reports_second_declaration_as_context() {
    let mut envelope = fixture();
    let globals = &mut envelope.backend.as_mut().unwrap().globals;
    let mut second = globals[0].clone();
    let span = second.span.as_mut().unwrap();
    span.start = Some(20);
    span.end = Some(24);
    globals.push(second);
    let error = admission_error(&envelope);
    assert!(error.message.contains("duplicate global slot"));
    assert_eq!(error.path, "backend.globals[1]");
    let diagnostic = error.diagnostic.unwrap();
    assert_eq!(diagnostic.attribution, AttributionKind::Unknown);
    let span = diagnostic.span.unwrap();
    assert_eq!((span.file_id, span.start, span.end), (0, 20, 24));
    assert_eq!(diagnostic.pc, None);
}
