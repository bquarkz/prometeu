//! Compiler-internal native IRVM representation. It is not a serialized contract.
pub use crate::lower_registry::{
    ImageImplementation, ImageMethod, ImageNamedType, ImageRegistry, ImageSignature, ImageType,
    ImageTypeBody,
};
use crate::wire::irbackend as w;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Constant {
    String(String),
    Int64(i64),
    Float64(u64),
    Null,
}

#[derive(Debug, Clone)]
pub struct Operation {
    pub name: &'static str,
    pub opcode: OpCode,
    pub immediate: Option<u32>,
    pub second_immediate: Option<u32>,
    pub immediate_size: u8,
    pub pops: u32,
    pub pushes: u32,
    pub pc: u32,
    pub span: Option<w::Span>,
    pub generated_anchor: Option<w::Span>,
    pub host: Option<w::HostCall>,
}
#[derive(Debug, Clone)]
pub struct LoweredFunction {
    pub callable_id: i32,
    pub module_id: i32,
    pub name: String,
    pub param_slots: u32,
    pub local_slots: u32,
    pub return_slots: u32,
    pub max_stack_slots: u32,
    pub span: Option<w::Span>,
    pub generated_anchor: Option<w::Span>,
    pub metadata: w::FunctionMetadata,
    pub semantic_facts: w::ValueObject,
    pub operations: Vec<Operation>,
}
#[derive(Debug, Clone)]
pub struct LoweredProgram {
    pub profile: String,
    pub functions: Vec<LoweredFunction>,
    pub constants: Vec<Constant>,
    pub registry: ImageRegistry,
    pub source: w::Backend,
}

use crate::{
    fail, AdmissionError, AdmittedGraph, AttributionKind, DiagnosticContext, DiagnosticSpan,
    CONSTANTS, INTRINSICS,
};
use prometeu_bytecode::isa::core::CoreOpCode as OpCode;
use std::collections::{BTreeMap, VecDeque};

fn error(path: impl Into<String>, message: impl Into<String>) -> AdmissionError {
    fail("lowering", path, message)
}
fn utf16_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    a.encode_utf16().cmp(b.encode_utf16())
}
fn module_key(b: &w::Backend, id: i32) -> String {
    b.modules
        .get(id as usize)
        .map(|m| format!("{}:{}", m.project, m.path_segments.join("/")))
        .unwrap_or_default()
}
fn intern(pool: &mut Vec<Constant>, value: Constant) -> u32 {
    if let Some(i) = pool.iter().position(|v| *v == value) {
        i as u32
    } else {
        let i = pool.len() as u32;
        pool.push(value);
        i
    }
}
fn builtin(target: &str) -> Option<Vec<Constant>> {
    let mut slots = Vec::new();
    for line in std::str::from_utf8(CONSTANTS).ok()?.lines().skip(1) {
        let c: Vec<_> = line.split(',').collect();
        if format!("{}.{}@{}", c.first()?, c.get(1)?, c.get(2)?) != target {
            continue;
        }
        if c.get(3)?.parse::<usize>().ok()? != slots.len() {
            return None;
        }
        slots.push(match *c.get(4)? {
            "Int64" => Constant::Int64(c.get(5)?.parse().ok()?),
            "Float" => {
                Constant::Float64(u64::from_str_radix(c.get(5)?.strip_prefix("0x")?, 16).ok()?)
            }
            _ => return None,
        });
    }
    if slots.is_empty() {
        None
    } else {
        Some(slots)
    }
}
fn intrinsic(name: &str, version: u64) -> Option<u32> {
    std::str::from_utf8(INTRINSICS).ok()?.lines().skip(1).find_map(|line| {
        let c: Vec<_> = line.split(',').collect();
        if c.get(2) == Some(&name) && c.get(3)?.parse::<u64>().ok() == Some(version) {
            c.get(1)?.parse().ok()
        } else {
            None
        }
    })
}
fn basic(k: i32) -> Option<(&'static str, OpCode, u8, u32, u32)> {
    Some(match k {
        1 => ("ROM_ASSET", OpCode::RomAsset, 4, 0, 1),
        2 => ("ROM_READ_I32", OpCode::RomReadI32, 4, 1, 1),
        3 => ("ROM_READ_STR", OpCode::RomReadStr, 4, 1, 1),
        4 => ("ROM_READ_REF", OpCode::RomReadRef, 4, 1, 1),
        5 => ("ROM_ARRAY_I32", OpCode::RomArrayI32, 4, 1, 1),
        6 => ("ROM_ARRAY_REF", OpCode::RomArrayRef, 4, 1, 1),
        7 => ("ROM_ARRAY_LEN", OpCode::RomArrayLen, 0, 1, 1),
        8 => ("ROM_ARRAY_GET_I32", OpCode::RomArrayGetI32, 0, 2, 1),
        9 => ("ROM_ARRAY_GET_REF", OpCode::RomArrayGetRef, 0, 2, 1),
        10 => ("ROM_MAP_STR_I32", OpCode::RomMapStrI32, 4, 1, 1),
        11 => ("ROM_MAP_STR_REF", OpCode::RomMapStrRef, 4, 1, 1),
        12 => ("ROM_MAP_FIND_I32", OpCode::RomMapFindI32, 0, 2, 2),
        13 => ("ROM_MAP_FIND_REF", OpCode::RomMapFindRef, 0, 2, 2),
        15 => ("GET_LOCAL", OpCode::GetLocal, 4, 0, 1),
        16 => ("GET_GLOBAL", OpCode::GetGlobal, 4, 0, 1),
        17 => ("SET_LOCAL", OpCode::SetLocal, 4, 1, 0),
        18 => ("SET_GLOBAL", OpCode::SetGlobal, 4, 1, 0),
        19 => ("POP", OpCode::Pop, 0, 1, 0),
        20 => ("ADD", OpCode::Add, 0, 2, 1),
        21 => ("SUB", OpCode::Sub, 0, 2, 1),
        22 => ("MUL", OpCode::Mul, 0, 2, 1),
        23 => ("DIV", OpCode::Div, 0, 2, 1),
        24 => ("MOD", OpCode::Mod, 0, 2, 1),
        25 => ("EQ", OpCode::Eq, 0, 2, 1),
        26 => ("NEQ", OpCode::Neq, 0, 2, 1),
        27 => ("LT", OpCode::Lt, 0, 2, 1),
        28 => ("LTE", OpCode::Lte, 0, 2, 1),
        29 => ("GT", OpCode::Gt, 0, 2, 1),
        30 => ("GTE", OpCode::Gte, 0, 2, 1),
        31 => ("AND", OpCode::And, 0, 2, 1),
        32 => ("OR", OpCode::Or, 0, 2, 1),
        33 => ("NOT", OpCode::Not, 0, 1, 1),
        34 => ("NEG", OpCode::Neg, 0, 1, 1),
        35 => ("HALT", OpCode::Halt, 0, 0, 0),
        36 => ("TRAP", OpCode::Trap, 0, 0, 0),
        37 => ("TRAP_CAUSE", OpCode::TrapCause, 2, 0, 0),
        38 => ("RET", OpCode::Ret, 0, 0, 0),
        40 => ("JMP", OpCode::Jmp, 4, 0, 0),
        41 => ("JMP_IF_TRUE", OpCode::JmpIfTrue, 4, 1, 0),
        42 => ("JMP_IF_FALSE", OpCode::JmpIfFalse, 4, 1, 0),
        _ => return None,
    })
}
fn op(
    name: &'static str,
    opcode: OpCode,
    size: u8,
    imm: Option<u32>,
    pops: u32,
    pushes: u32,
    source: (Option<w::Span>, Option<w::Span>),
) -> Operation {
    Operation {
        name,
        opcode,
        immediate: imm,
        second_immediate: None,
        immediate_size: size,
        pops,
        pushes,
        pc: 0,
        span: source.0,
        generated_anchor: source.1,
        host: None,
    }
}

/// Lower an already admitted graph into compiler-internal IRVM; this does not emit PBX.
pub fn lower(graph: &AdmittedGraph) -> Result<LoweredProgram, AdmissionError> {
    use w::instruction::Operation as W;
    let b = graph.backend();
    let mut ordered: Vec<_> = b.functions.iter().collect();
    ordered.sort_by(|a, bf| {
        utf16_cmp(&module_key(b, a.module_id.unwrap()), &module_key(b, bf.module_id.unwrap()))
            .then_with(|| utf16_cmp(&a.name, &bf.name))
            .then_with(|| a.callable_id.cmp(&bf.callable_id))
            .then_with(|| a.source_start.cmp(&bf.source_start))
    });
    let entry = ordered
        .iter()
        .position(|f| f.module_id == b.entry_module_id && f.name == b.entry_callable_name)
        .ok_or_else(|| error("entrypoint", "missing entrypoint"))?;
    let entry = ordered.remove(entry);
    ordered.insert(0, entry);
    let ids: BTreeMap<i32, (&w::Function, u32)> =
        ordered.iter().enumerate().map(|(i, f)| (f.callable_id.unwrap(), (*f, i as u32))).collect();
    let layout = crate::lower_registry::RegistryLayout::new(b)?;
    let image_registry = layout.image(b, &ids)?;
    let mut pool = Vec::new();
    let mut lowered = Vec::new();
    for (fi, f) in ordered.iter().enumerate() {
        let path = format!("functions[{fi}]");
        let anchor = b
            .synthetic_functions
            .iter()
            .find(|s| s.module_id == f.module_id && s.name == f.name)
            .and_then(|s| s.span.as_ref().cloned());
        let mut operations = Vec::new();
        let mut labels = BTreeMap::new();
        let mut patches = Vec::new();
        let mut pc = 0u32;
        for (ii, i) in f.instructions.iter().enumerate() {
            let p = format!("{path}.instructions[{ii}]");
            let span = i.span.as_ref().cloned();
            let mut add = Vec::new();
            (|| -> Result<(), AdmissionError> {
                match i.operation.as_ref().ok_or_else(|| error(&p, "missing operation"))? {
                    W::Simple(x) if x.operation.value() == 14 => {
                        let n = intern(&mut pool, Constant::Null);
                        add.push(op(
                            "PUSH_CONST",
                            OpCode::PushConst,
                            4,
                            Some(n),
                            0,
                            1,
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::Simple(x) => {
                        let (n, c, z, a, r) = basic(x.operation.value())
                            .ok_or_else(|| error(&p, "unsupported simple operation"))?;
                        add.push(op(n, c, z, None, a, r, (span.clone(), anchor.clone())));
                    }
                    W::Indexed(x) => {
                        let (n, c, z, a, r) = basic(x.operation.value())
                            .ok_or_else(|| error(&p, "unsupported indexed operation"))?;
                        add.push(op(
                            n,
                            c,
                            z,
                            Some(x.index.unwrap() as u32),
                            a,
                            r,
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::PushI32(x) => add.push(op(
                        "PUSH_I32",
                        OpCode::PushI32,
                        4,
                        Some(x.value.unwrap() as u32),
                        0,
                        1,
                        (span.clone(), anchor.clone()),
                    )),
                    W::PushI64(x) => {
                        let n = intern(&mut pool, Constant::Int64(x.value.unwrap()));
                        add.push(op(
                            "PUSH_CONST",
                            OpCode::PushConst,
                            4,
                            Some(n),
                            0,
                            1,
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::PushF64(x) => {
                        let n = intern(&mut pool, Constant::Float64(x.bits.unwrap()));
                        add.push(op(
                            "PUSH_CONST",
                            OpCode::PushConst,
                            4,
                            Some(n),
                            0,
                            1,
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::PushConst(x) => {
                        let n = intern(&mut pool, Constant::String(x.value.clone().unwrap()));
                        add.push(op(
                            "PUSH_CONST",
                            OpCode::PushConst,
                            4,
                            Some(n),
                            0,
                            1,
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::PushBool(x) => add.push(op(
                        "PUSH_BOOL",
                        OpCode::PushBool,
                        1,
                        Some(u32::from(x.value.unwrap())),
                        0,
                        1,
                        (span.clone(), anchor.clone()),
                    )),
                    W::BuiltinConst(x) => {
                        for v in builtin(&x.target)
                            .ok_or_else(|| error(&p, "unknown builtin constant"))?
                        {
                            let n = intern(&mut pool, v);
                            add.push(op(
                                "PUSH_CONST",
                                OpCode::PushConst,
                                4,
                                Some(n),
                                0,
                                1,
                                (span.clone(), anchor.clone()),
                            ));
                        }
                    }
                    W::Branch(x) if x.operation.value() == 39 => {
                        labels.insert(x.label.clone(), pc);
                    }
                    W::Branch(x) => {
                        let (n, c, z, a, r) = basic(x.operation.value())
                            .ok_or_else(|| error(&p, "unsupported branch"))?;
                        patches.push((operations.len(), x.label.clone()));
                        add.push(op(n, c, z, Some(0), a, r, (span.clone(), anchor.clone())));
                    }
                    W::CallFunction(x) => {
                        let (target, id) = ids
                            .get(&x.callable_id.unwrap())
                            .ok_or_else(|| error(&p, "missing callee"))?;
                        add.push(op(
                            "CALL",
                            OpCode::Call,
                            4,
                            Some(*id),
                            target.param_slots.unwrap(),
                            target.return_slots.unwrap(),
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::CallHost(x) => {
                        let host = x.target.as_ref().unwrap();
                        let mut item = op(
                            "HOSTCALL",
                            OpCode::Hostcall,
                            4,
                            Some(0),
                            host.arg_slots.unwrap(),
                            host.ret_slots.unwrap(),
                            (span.clone(), anchor.clone()),
                        );
                        item.host = Some(host.clone());
                        add.push(item);
                    }
                    W::CallIntrinsic(x) => {
                        let id = intrinsic(&x.name, x.version.unwrap())
                            .ok_or_else(|| error(&p, "unknown intrinsic"))?;
                        add.push(op(
                            "INTRINSIC",
                            OpCode::Intrinsic,
                            4,
                            Some(id),
                            x.arg_slots.unwrap(),
                            x.ret_slots.unwrap(),
                            (span.clone(), anchor.clone()),
                        ));
                    }
                    W::Registry(x) => {
                        let (c, first, second, pops, pushes) =
                            crate::lower_registry::lower(x, &layout, f, &ids)?;
                        let n = registry_name(x.operation.value())
                            .ok_or_else(|| error(&p, "unknown registry operation"))?;
                        let mut item = op(
                            n,
                            OpCode::try_from(c)
                                .map_err(|_| error(&p, "unknown registry opcode"))?,
                            if second.is_some() { 8 } else { 4 },
                            Some(first),
                            pops,
                            pushes,
                            (span.clone(), anchor.clone()),
                        );
                        item.second_immediate = second;
                        add.push(item);
                    }
                }
                for mut item in add {
                    item.pc = pc;
                    pc = pc
                        .checked_add(2 + u32::from(item.immediate_size))
                        .ok_or_else(|| error(&p, "function size overflow"))?;
                    operations.push(item);
                }
                Ok(())
            })()
            .map_err(|e| {
                attach_context(
                    e,
                    &f.name,
                    f.semantic_facts.as_ref().unwrap(),
                    span.as_ref(),
                    anchor.as_ref(),
                    f.span.as_ref(),
                    pc,
                )
            })?;
        }
        for (i, label) in patches {
            operations[i].immediate = Some(*labels.get(&label).ok_or_else(|| {
                attach_context(
                    error(&path, "missing label"),
                    &f.name,
                    f.semantic_facts.as_ref().unwrap(),
                    operations[i].span.as_ref(),
                    anchor.as_ref(),
                    f.span.as_ref(),
                    operations[i].pc,
                )
            })?);
        }
        let result = LoweredFunction {
            callable_id: f.callable_id.unwrap(),
            module_id: f.module_id.unwrap(),
            name: f.name.clone(),
            param_slots: f.param_slots.unwrap(),
            local_slots: f.local_slots.unwrap(),
            return_slots: f.return_slots.unwrap(),
            max_stack_slots: f.max_stack_slots.unwrap(),
            span: f.span.as_ref().cloned(),
            generated_anchor: anchor,
            metadata: f.metadata.as_ref().unwrap().clone(),
            semantic_facts: f.semantic_facts.as_ref().unwrap().clone(),
            operations,
        };
        verify(&result, &path).map_err(|mut failure| {
            if let Some(context) = failure.diagnostic.as_mut() {
                context.function_index = u32::try_from(fi).ok();
                context.module_name = usize::try_from(result.module_id)
                    .ok()
                    .and_then(|id| b.modules.get(id))
                    .map(|module| format!("{}:{}", module.project, module.path_segments.join("/")));
            }
            failure
        })?;
        lowered.push(result);
    }
    Ok(LoweredProgram {
        profile: graph.profile().to_owned(),
        functions: lowered,
        constants: pool,
        registry: image_registry,
        source: b.clone(),
    })
}
fn registry_name(k: i32) -> Option<&'static str> {
    Some(match k {
        1 => "REGISTRY_MAKE_CLOSURE",
        2 => "REGISTRY_CALL_CLOSURE",
        3 => "REGISTRY_GET_CAPTURE",
        4 => "REGISTRY_CALL_TRAIT",
        5 => "REGISTRY_DYN_PACK",
        6 => "REGISTRY_DYN_UNPACK",
        7 => "REGISTRY_DYN_CAN_UNPACK",
        8 => "REGISTRY_REF_IS_EXACT",
        9 => "REGISTRY_REF_IMPLEMENTS",
        10 => "REGISTRY_REF_TO_TRAIT",
        11 => "REGISTRY_REF_CAST",
        12 => "REGISTRY_REF_IDENTITY_HASH",
        13 => "REGISTRY_REF_IDENTITY_EQ",
        14 => "REGISTRY_STRUCT_NEW",
        15 => "REGISTRY_STRUCT_GET",
        16 => "REGISTRY_STRUCT_SET",
        17 => "REGISTRY_ARRAY_NEW",
        18 => "REGISTRY_ARRAY_LEN",
        19 => "REGISTRY_ARRAY_GET",
        20 => "REGISTRY_ARRAY_SET",
        21 => "REGISTRY_ARRAY_COPY",
        _ => return None,
    })
}
fn attach_context(
    mut failure: AdmissionError,
    name: &str,
    facts: &w::ValueObject,
    source: Option<&w::Span>,
    anchor: Option<&w::Span>,
    function_span: Option<&w::Span>,
    pc: u32,
) -> AdmissionError {
    let (attribution, candidate) = if let Some(anchor) = anchor {
        (AttributionKind::Generated, Some(anchor))
    } else {
        (AttributionKind::Source, source)
    };
    let span = candidate.and_then(|s| match (s.file_id, s.start, s.end) {
        (Some(file_id), Some(start), Some(end)) if file_id >= 0 => {
            Some(DiagnosticSpan { file_id, start, end })
        }
        _ => None,
    });
    let attribution = if span.is_none() && attribution == AttributionKind::Source {
        AttributionKind::Unknown
    } else {
        attribution
    };
    failure.diagnostic = Some(Box::new(DiagnosticContext {
        attribution,
        span,
        function_name: name.to_owned(),
        pc: Some(pc),
        semantic_facts: facts.clone(),
        parameters: Default::default(),
        function_index: None,
        module_name: None,
        related_function_span: crate::diagnostic_span(function_span),
        check_id: None,
    }));
    failure
}
fn attach(failure: AdmissionError, f: &LoweredFunction, operation: &Operation) -> AdmissionError {
    attach_context(
        failure,
        &f.name,
        &f.semantic_facts,
        operation.span.as_ref(),
        operation.generated_anchor.as_ref(),
        f.span.as_ref(),
        operation.pc,
    )
}

fn verify(f: &LoweredFunction, path: &str) -> Result<(), AdmissionError> {
    if f.operations.is_empty() {
        return Ok(());
    }
    let by_pc: BTreeMap<u32, usize> =
        f.operations.iter().enumerate().map(|(i, o)| (o.pc, i)).collect();
    let mut incoming = vec![None; f.operations.len()];
    incoming[0] = Some(0u32);
    let mut queue = VecDeque::from([0usize]);
    while let Some(i) = queue.pop_front() {
        let o = &f.operations[i];
        let h = incoming[i].unwrap();
        let p = format!("{path}.pc[{}]", o.pc);
        if h < o.pops {
            let mut failure = attach(
                fail("MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW", &p, "stack underflow"),
                f,
                o,
            );
            let parameters = &mut failure.diagnostic.as_mut().expect("attached context").parameters;
            parameters.insert("requiredHeight".into(), o.pops);
            parameters.insert("actualHeight".into(), h);
            return Err(failure);
        }
        let next = h - o.pops + o.pushes;
        if next > f.max_stack_slots {
            return Err(attach(error(&p, "stack overflow"), f, o));
        }
        if o.name == "RET" && next != f.return_slots {
            let mut failure = attach(
                fail(
                    "MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT",
                    &p,
                    "return stack height mismatch",
                ),
                f,
                o,
            );
            failure.diagnostic.as_mut().unwrap().check_id =
                Some("compiler.verify.ret-stack-height");
            let parameters = &mut failure.diagnostic.as_mut().expect("attached context").parameters;
            parameters.insert("expectedHeight".into(), f.return_slots);
            parameters.insert("actualHeight".into(), next);
            return Err(failure);
        }
        if matches!(o.name, "RET" | "HALT" | "TRAP" | "TRAP_CAUSE") {
            continue;
        }
        let mut successors = Vec::new();
        if matches!(o.name, "JMP" | "JMP_IF_TRUE" | "JMP_IF_FALSE") {
            successors.push(
                *by_pc
                    .get(&o.immediate.unwrap())
                    .ok_or_else(|| attach(error(&p, "invalid jump target"), f, o))?,
            );
        }
        if o.name != "JMP" {
            if i + 1 >= f.operations.len() {
                return Err(attach(error(&p, "unterminated path"), f, o));
            }
            successors.push(i + 1);
        }
        for j in successors {
            match incoming[j] {
                None => {
                    incoming[j] = Some(next);
                    queue.push_back(j);
                }
                Some(h) if h != next => {
                    let target = &f.operations[j];
                    let mut failure = attach(
                        fail(
                            "MARSHAL_VERIFY_PRECHECK_STACK_MISMATCH_JOIN",
                            format!("{path}.pc[{}]", target.pc),
                            "stack height mismatch at join",
                        ),
                        f,
                        target,
                    );
                    failure.diagnostic.as_mut().unwrap().check_id =
                        Some("compiler.verify.join-stack-height");
                    let parameters =
                        &mut failure.diagnostic.as_mut().expect("attached context").parameters;
                    parameters.insert("existingHeight".into(), h);
                    parameters.insert("incomingHeight".into(), next);
                    return Err(failure);
                }
                _ => {}
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn instruction(
        name: &'static str,
        pc: u32,
        imm: Option<u32>,
        pops: u32,
        pushes: u32,
    ) -> Operation {
        let mut o = op(
            name,
            OpCode::Nop,
            if imm.is_some() { 4 } else { 0 },
            imm,
            pops,
            pushes,
            (None, None),
        );
        o.pc = pc;
        o
    }
    fn function(
        operations: Vec<Operation>,
        max_stack_slots: u32,
        return_slots: u32,
    ) -> LoweredFunction {
        LoweredFunction {
            callable_id: 0,
            module_id: 0,
            name: "test".into(),
            param_slots: 0,
            local_slots: 0,
            return_slots,
            max_stack_slots,
            span: None,
            generated_anchor: None,
            metadata: w::FunctionMetadata::new(),
            semantic_facts: w::ValueObject::new(),
            operations,
        }
    }
    #[test]
    fn verifies_reachable_joins_and_rejects_bad_stack_heights() {
        let valid = function(
            vec![
                instruction("PUSH_BOOL", 0, None, 0, 1),
                instruction("JMP_IF_FALSE", 2, Some(12), 1, 0),
                instruction("PUSH_I32", 8, None, 0, 1),
                instruction("RET", 12, None, 0, 0),
            ],
            1,
            1,
        );
        assert!(verify(&valid, "f").is_err());
        let valid = function(
            vec![
                instruction("PUSH_BOOL", 0, None, 0, 1),
                instruction("JMP_IF_FALSE", 2, Some(12), 1, 0),
                instruction("JMP", 8, Some(12), 0, 0),
                instruction("RET", 12, None, 0, 0),
            ],
            1,
            0,
        );
        assert!(verify(&valid, "f").is_ok());
        let underflow = function(vec![instruction("POP", 0, None, 1, 0)], 1, 0);
        assert!(verify(&underflow, "f").unwrap_err().message.contains("underflow"));
        let overflow = function(vec![instruction("PUSH_I32", 0, None, 0, 1)], 0, 0);
        assert!(verify(&overflow, "f").unwrap_err().message.contains("overflow"));
        assert!(verify(&function(vec![], 0, 0), "f").is_ok());
    }
    #[test]
    fn lowering_failures_retain_source_generated_and_unknown_attribution() {
        let mut f = function(vec![instruction("POP", 0, None, 1, 0)], 1, 0);
        let mut span = w::Span::new();
        span.file_id = Some(7);
        span.start = Some(4);
        span.end = Some(9);
        f.operations[0].span = Some(span.clone());
        let mut entry = w::ObjectEntry::new();
        entry.key = Some("missing".into());
        let mut value = w::Value::new();
        value.kind = Some(w::value::Kind::NullValue(true));
        entry.value = protobuf::MessageField::some(value);
        f.semantic_facts.entries.push(entry);
        let d = verify(&f, "f").unwrap_err().diagnostic.unwrap();
        assert_eq!(d.attribution, AttributionKind::Source);
        assert_eq!(d.span, Some(DiagnosticSpan { file_id: 7, start: 4, end: 9 }));
        assert_eq!(d.pc, Some(0));
        assert!(matches!(
            d.semantic_facts.entries[0].value.as_ref().unwrap().kind,
            Some(w::value::Kind::NullValue(true))
        ));
        span.file_id = Some(8);
        f.operations[0].generated_anchor = Some(span);
        let d = verify(&f, "f").unwrap_err().diagnostic.unwrap();
        assert_eq!(d.attribution, AttributionKind::Generated);
        assert_eq!(d.span.unwrap().file_id, 8);
        f.operations[0].span = None;
        f.operations[0].generated_anchor = None;
        let d = verify(&f, "f").unwrap_err().diagnostic.unwrap();
        assert_eq!(d.attribution, AttributionKind::Unknown);
        assert!(d.span.is_none());
    }

    #[test]
    fn negative_graph_lowering_reports_generated_anchor_and_facts() {
        let mut b = w::Backend::new();
        b.entry_module_id = Some(0);
        b.entry_callable_name = "main".into();
        b.registry = protobuf::MessageField::some(w::Registry::new());
        let mut span = w::Span::new();
        span.file_id = Some(3);
        span.start = Some(8);
        span.end = Some(12);
        let mut source = span.clone();
        source.file_id = Some(4);
        let mut operation = w::SimpleOp::new();
        operation.operation = w::Operation::POP.into();
        let mut instruction = w::Instruction::new();
        instruction.span = protobuf::MessageField::some(source);
        instruction.operation = Some(w::instruction::Operation::Simple(operation));
        let mut f = w::Function::new();
        f.name = "main".into();
        f.callable_id = Some(0);
        f.module_id = Some(0);
        f.param_slots = Some(0);
        f.local_slots = Some(0);
        f.return_slots = Some(0);
        f.max_stack_slots = Some(1);
        f.metadata = protobuf::MessageField::some(w::FunctionMetadata::new());
        f.semantic_facts = protobuf::MessageField::some(w::ValueObject::new());
        f.instructions.push(instruction);
        b.functions.push(f);
        let mut synthetic = w::Synthetic::new();
        synthetic.module_id = Some(0);
        synthetic.name = "main".into();
        synthetic.span = protobuf::MessageField::some(span);
        b.synthetic_functions.push(synthetic);
        let graph = AdmittedGraph { backend: b, profile: "core-v1".into() };
        let failure = lower(&graph).unwrap_err();
        assert_eq!(failure.message, "stack underflow");
        let d = failure.diagnostic.unwrap();
        assert_eq!(d.attribution, AttributionKind::Generated);
        assert_eq!(d.span.unwrap().file_id, 3);
        assert_eq!(d.function_name, "main");
    }

    #[test]
    fn constants_and_java_utf16_order_are_preserved() {
        let mut pool = vec![];
        assert_ne!(
            intern(&mut pool, Constant::Float64(0)),
            intern(&mut pool, Constant::Float64(1u64 << 63))
        );
        assert_eq!(builtin("vec2.zero@1"), Some(vec![Constant::Float64(0), Constant::Float64(0)]));
        assert_eq!(builtin("color.white@1"), Some(vec![Constant::Int64(4294967295)]));
        assert_eq!(utf16_cmp("\u{10000}", "\u{e000}"), std::cmp::Ordering::Less);
    }
}
