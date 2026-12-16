//! Finite conservative facts, with errors decided only after convergence.
//! This never removes runtime group, null, generation or bounds validation.
use super::heights::{basic_blocks, propagate, scratch};
use super::*;
use crate::builtins::{AbiType, BuiltinScalarType};
use prometeu_bytecode::model::ConstantPoolEntry as Constant;
use prometeu_bytecode::registry::{BuiltinId as B, TypeId, TypeKind};

const I32: u16 = 1;
const I64: u16 = 2;
const FLOAT: u16 = 4;
const BOOL: u16 = 8;
const STRING: u16 = 16;
const REFERENCE: u16 = 32;
const NULL: u16 = 64;
const ROM_REF: u16 = 128;
const ROM_ARRAY: u16 = 256;
const ROM_MAP: u16 = 512;
const ROM_REF_ARRAY: u16 = 1024;
const ROM_REF_MAP: u16 = 2048;
const NATIVE_REF: u16 = 4096;
const ANY: u16 = 8191;
const NUMERIC: u16 = I32 | I64 | FLOAT;

#[derive(Clone, Copy, PartialEq, Eq)]
enum Fact {
    Unknown,
    Null,
    Carrier(u16),
    Int64(i64),
    Group { ty: TypeId, part: u32, origin: u64 },
    Dynamic { part: u32, origin: u64 },
}

#[derive(Clone, Copy)]
struct FunctionScope {
    id: u32,
    locals: usize,
}

pub(crate) fn validate_registry_types(
    code: &[u8],
    registry: &Registry,
    constants: &[Constant],
    budget: &mut LoadBudget,
) -> Result<(), E> {
    validate_registry_types_with_hosts(code, registry, constants, None, budget)
}

pub(crate) fn validate_registry_types_with_hosts(
    code: &[u8],
    registry: &Registry,
    constants: &[Constant],
    hosts: Option<&[prometeu_bytecode::model::SyscallDecl]>,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    heights::validate_registry_stacks_with_hosts(code, registry, constants.len(), hosts, budget)?;
    let before = budget.used(Q::TemporaryBytes);
    let result = (|| {
        for (id, function) in registry.declarations().functions.iter().enumerate() {
            let phase_before = budget.used(Q::TemporaryBytes);
            let start = function.code_offset as usize;
            let body = &code[start..start + function.code_len as usize];
            let mut pc = 0;
            let result = analyze(body, registry, id as u32, constants, hosts, budget, &mut pc)
                .map_err(|e| e.in_section(2).in_function(id as u32, Some((start + pc) as u32)));
            budget.refund(Q::TemporaryBytes, budget.used(Q::TemporaryBytes) - phase_before);
            result?;
        }
        Ok(())
    })();
    budget.refund(Q::TemporaryBytes, budget.used(Q::TemporaryBytes) - before);
    result
}

fn analyze(
    body: &[u8],
    registry: &Registry,
    id: u32,
    constants: &[Constant],
    hosts: Option<&[prometeu_bytecode::model::SyscallDecl]>,
    budget: &mut LoadBudget,
    at_pc: &mut usize,
) -> Result<(), E> {
    let function = &registry.declarations().functions[id as usize];
    let layout = registry.function_layout(FunctionId(id)).unwrap();
    let locals = layout.parameter_slots as usize + function.local_slots as usize;
    let scope = FunctionScope { id, locals };
    let mut blocks = basic_blocks::<Fact>(body, budget, at_pc)?;
    let mut initial = scratch::<Fact>(locals, budget)?;
    budget.work(locals)?;
    initial.resize(locals, Fact::Null);
    let mut offset = 0;
    for (index, parameter) in function.signature.parameters.iter().enumerate() {
        let width = group(
            &mut initial[offset..],
            registry,
            parameter.type_id,
            (1u64 << 63) | index as u64,
            budget,
        )?;
        offset += width;
    }
    budget.work(2)?;
    blocks[0].state = Some(initial);
    blocks[0].queued = true;
    let mut queue = scratch::<usize>(blocks.len(), budget)?;
    queue.push(0);
    let count = locals + function.max_stack_slots as usize;
    let mut working = scratch::<Fact>(count, budget)?;
    budget.work(count)?;
    working.resize(count, Fact::Unknown);
    // Phase one transfers and widens facts without reporting state-dependent
    // mismatches. Calls use signatures, not interprocedural body inference.
    while let Some(index) = queue.pop() {
        *at_pc = blocks[index].start;
        budget.work(3)?;
        blocks[index].queued = false;
        let input = blocks[index].state.as_ref().unwrap();
        budget.work(input.len() * 2)?;
        working[..input.len()].copy_from_slice(input);
        let mut height = input.len() - locals;
        let mut pc = blocks[index].start;
        let end = blocks[index].end;
        while pc < end {
            *at_pc = pc;
            let instruction = metered_decode(pc, body, budget)?;
            transfer(
                &instruction,
                &mut working,
                scope,
                &mut height,
                registry,
                (constants, hosts),
                budget,
            )?;
            let spec = instruction.opcode.spec();
            if spec.is_branch {
                let target = instruction.imm_u32().unwrap() as usize;
                if target < body.len() {
                    propagate(
                        target,
                        &working[..locals + height],
                        locals,
                        Fact::Unknown,
                        &mut blocks,
                        &mut queue,
                        budget,
                    )?;
                }
            }
            if spec.is_terminator {
                break;
            }
            pc = instruction.next_pc;
            if pc == end && pc < body.len() {
                propagate(
                    pc,
                    &working[..locals + height],
                    locals,
                    Fact::Unknown,
                    &mut blocks,
                    &mut queue,
                    budget,
                )?;
            }
        }
    }
    // Phase two deterministically replays only stabilized reachable states.
    for block in &blocks {
        *at_pc = block.start;
        budget.work(1)?;
        let Some(input) = &block.state else {
            continue;
        };
        budget.work(input.len() * 2)?;
        working[..input.len()].copy_from_slice(input);
        let mut height = input.len() - locals;
        let mut pc = block.start;
        while pc < block.end {
            *at_pc = pc;
            let instruction = metered_decode(pc, body, budget)?;
            check(&instruction, &working, locals, height, registry, id, budget)?;
            transfer(
                &instruction,
                &mut working,
                scope,
                &mut height,
                registry,
                (constants, hosts),
                budget,
            )?;
            if instruction.opcode.spec().is_branch
                && instruction.imm_u32().unwrap() as usize == body.len()
            {
                // The taken edge returns after consuming a conditional operand.
                // Check only stabilized facts, just as for an explicit RET.
                check_results(&working[locals..locals + height], registry, id, budget)?;
            }
            if instruction.opcode.spec().is_terminator {
                break;
            }
            pc = instruction.next_pc;
        }
    }
    Ok(())
}

fn group(
    out: &mut [Fact],
    registry: &Registry,
    ty: TypeId,
    origin: u64,
    budget: &mut LoadBudget,
) -> Result<usize, E> {
    budget.work(1)?;
    let width = registry.type_layout(ty).unwrap().storage.slots as usize;
    budget.work(width)?;
    for (part, fact) in out[..width].iter_mut().enumerate() {
        *fact = Fact::Group { ty, part: part as u32, origin };
    }
    Ok(width)
}
fn component(
    registry: &Registry,
    ty: TypeId,
    part: u32,
    budget: &mut LoadBudget,
) -> Result<u16, E> {
    budget.work(1)?;
    Ok(match &registry.declarations().types[ty.0 as usize].kind {
        TypeKind::Struct(_) | TypeKind::Array(_) | TypeKind::Fn(_) => REFERENCE | NULL,
        TypeKind::Trait(_) => {
            if part == 0 {
                REFERENCE | NULL
            } else {
                I64 | NULL
            }
        }
        TypeKind::Builtin(B::ROM_REF) => ROM_REF,
        TypeKind::Builtin(B::ROM_ARRAY_I32) => ROM_ARRAY,
        TypeKind::Builtin(B::ROM_ARRAY_REF) => ROM_REF_ARRAY,
        TypeKind::Builtin(B::ROM_MAP_STR_I32) => ROM_MAP,
        TypeKind::Builtin(B::ROM_MAP_STR_REF) => ROM_REF_MAP,
        TypeKind::Builtin(B::INT32) => I32,
        TypeKind::Builtin(B::INT64 | B::COLOR | B::PIXEL) => I64,
        TypeKind::Builtin(B::FLOAT | B::VEC2) => FLOAT,
        TypeKind::Builtin(B::BOOL) => BOOL,
        TypeKind::Builtin(B::STRING) => STRING | NULL,
        TypeKind::Builtin(B::RANDOM) => REFERENCE | NULL,
        TypeKind::Builtin(B::NATIVE_REF) => NATIVE_REF | NULL,
        TypeKind::Builtin(B::DYNAMIC) => {
            if part == 0 {
                I64 | NULL
            } else {
                ANY
            }
        }
        _ => unreachable!("Registry rejects unsupported BuiltinIds"),
    })
}
fn mask(fact: Fact, registry: &Registry, budget: &mut LoadBudget) -> Result<u16, E> {
    budget.work(1)?;
    Ok(match fact {
        Fact::Unknown => ANY,
        Fact::Null => NULL,
        Fact::Carrier(mask) => mask,
        Fact::Int64(_) => I64,
        Fact::Group { ty, part, .. } => return component(registry, ty, part, budget),
        Fact::Dynamic { part: 0, .. } => I64 | NULL,
        Fact::Dynamic { .. } => ANY,
    })
}
fn invalidate(
    working: &mut [Fact],
    ty: TypeId,
    origin: u64,
    registry: &Registry,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    budget.work(1)?;
    if registry.type_layout(ty).unwrap().storage.slots <= 1 {
        return Ok(());
    }
    budget.work(working.len() * 2)?;
    for fact in working {
        if let Fact::Group { ty, part, origin: other } = *fact
            && origin == other
        {
            let carrier = component(registry, ty, part, budget)?;
            budget.work(1)?;
            *fact = if carrier == ANY { Fact::Unknown } else { Fact::Carrier(carrier) };
        }
    }
    Ok(())
}
fn transfer(
    instruction: &prometeu_bytecode::DecodedInstr<'_>,
    working: &mut [Fact],
    scope: FunctionScope,
    height: &mut usize,
    registry: &Registry,
    inputs: (&[Constant], Option<&[prometeu_bytecode::model::SyscallDecl]>),
    budget: &mut LoadBudget,
) -> Result<(), E> {
    let (constants, hosts) = inputs;
    let FunctionScope { id, locals } = scope;
    budget.work(1)?;
    let opcode = instruction.opcode;
    let spec = opcode.spec();
    let (mut pops, mut pushes) = if opcode.requires_registry() {
        budget.work(4)?;
        let effect = instruction.registry_stack_effect_in(registry, FunctionId(id))?.unwrap();
        (effect.pops as usize, effect.pushes as usize)
    } else {
        (spec.pops.unwrap() as usize, spec.pushes.unwrap() as usize)
    };
    let mut call = None;
    let mut native = None;
    match opcode {
        Op::PopN => pops = instruction.imm_u32().unwrap() as usize,
        Op::Call => {
            let target = instruction.imm_u32().unwrap();
            budget.work(1)?;
            let layout = registry.function_layout(FunctionId(target)).unwrap();
            pops = layout.parameter_slots as usize;
            pushes = layout.result_slots as usize;
            call = Some(&registry.declarations().functions[target as usize].signature);
        }
        Op::CallClosure => {
            let ty = instruction.imm_u32().unwrap();
            let TypeKind::Fn(s) = &registry.declarations().types[ty as usize].kind else {
                unreachable!()
            };
            call = Some(s);
        }
        Op::CallTrait => {
            let (ty, method) = instruction.imm_u32x2().unwrap();
            let TypeKind::Trait(methods) = &registry.declarations().types[ty as usize].kind else {
                unreachable!()
            };
            call = Some(&methods[method as usize].signature);
        }
        Op::Ret => {
            // Stack analysis has already proved exact height; no continuation.
            pops = *height;
            pushes = 0;
        }
        Op::Hostcall => {
            let host = &hosts.unwrap()[instruction.imm_u32().unwrap() as usize];
            pops = host.arg_slots as usize;
            pushes = host.ret_slots as usize;
        }
        Op::Syscall => {
            budget.work(1)?;
            let syscall =
                prometeu_hal::syscalls::Syscall::from_u32(instruction.imm_u32().unwrap()).unwrap();
            pops = syscall.args_count();
            pushes = syscall.results_count();
        }
        Op::Intrinsic => {
            let meta =
                crate::builtins::metered_lookup_intrinsic(instruction.imm_u32().unwrap(), budget)?
                    .unwrap();
            pops = meta.arg_slots();
            pushes = meta.ret_slots();
            native = Some(meta);
        }
        _ => {}
    }
    let base = locals + *height - pops;
    let before = locals + *height;
    // A partial pop destroys the group's relational proof, including copies.
    // Every group has at most three components; do not do an unbounded search.
    for index in base..before {
        budget.work(1)?;
        if let Fact::Group { ty, origin, part } = working[index] {
            budget.work(1)?;
            let width = registry.type_layout(ty).unwrap().storage.slots as usize;
            if width > 1 {
                let start = index.checked_sub(part as usize);
                budget.work(width * 2)?;
                let intact = start.is_some_and(|start| start >= base && start + width <= before)
                    && (0..width).all(|part| {
                        working[start.unwrap() + part]
                            == Fact::Group { ty, origin, part: part as u32 }
                    });
                if !intact {
                    invalidate(&mut working[..base], ty, origin, registry, budget)?;
                }
            }
        }
        if let Fact::Dynamic { origin, part } = working[index] {
            budget.work(4)?;
            let start = index.checked_sub(part as usize);
            let intact = start.is_some_and(|start| start >= base && start + 2 <= before)
                && (0..2).all(|part| {
                    working[start.unwrap() + part] == Fact::Dynamic { part: part as u32, origin }
                });
            if !intact {
                invalidate_dynamic(&mut working[..base], origin, budget)?;
            }
        }
    }
    match opcode {
        Op::Dup => {
            budget.work(3)?;
            let fact = working[before - 1];
            working[base] = fact;
            working[base + 1] = fact;
        }
        Op::Swap => {
            budget.work(4)?;
            working.swap(base, base + 1);
        }
        Op::GetLocal => {
            budget.work(2)?;
            working[base] = working[instruction.imm_u32().unwrap() as usize];
        }
        Op::SetLocal => {
            budget.work(3)?;
            let slot = instruction.imm_u32().unwrap() as usize;
            let source = working[base];
            if let Fact::Group { ty, origin, .. } = working[slot] {
                invalidate(&mut working[..before], ty, origin, registry, budget)?;
            }
            if let Fact::Dynamic { origin, .. } = working[slot] {
                invalidate_dynamic(&mut working[..before], origin, budget)?;
            }
            working[slot] = source;
        }
        Op::RomAsset | Op::RomReadRef | Op::RomArrayGetRef => {
            working[base] = Fact::Carrier(ROM_REF)
        }
        Op::RomArrayI32 => working[base] = Fact::Carrier(ROM_ARRAY),
        Op::RomArrayRef => working[base] = Fact::Carrier(ROM_REF_ARRAY),
        Op::RomMapStrI32 => working[base] = Fact::Carrier(ROM_MAP),
        Op::RomMapStrRef => working[base] = Fact::Carrier(ROM_REF_MAP),
        Op::RomMapFindI32 | Op::RomMapFindRef => {
            budget.work(2)?;
            working[base] = Fact::Carrier(if opcode == Op::RomMapFindRef { ROM_REF } else { I32 });
            working[base + 1] = Fact::Carrier(BOOL);
        }
        Op::RomArrayLen => working[base] = Fact::Carrier(I64),
        Op::RomReadStr => {
            budget.work(1)?;
            working[base] = Fact::Carrier(STRING);
        }
        Op::PushI32 | Op::RomReadI32 | Op::RomArrayGetI32 => {
            budget.work(1)?;
            working[base] = Fact::Carrier(I32);
        }
        Op::PushI64 => {
            budget.work(1)?;
            working[base] = Fact::Int64(i64::from_le_bytes(instruction.imm.try_into().unwrap()));
        }
        Op::PushF64 => {
            budget.work(1)?;
            working[base] = Fact::Carrier(FLOAT);
        }
        Op::PushBool => {
            budget.work(1)?;
            working[base] = Fact::Carrier(BOOL);
        }
        Op::PushConst => {
            budget.work(2)?;
            working[base] = match &constants[instruction.imm_u32().unwrap() as usize] {
                Constant::Null => Fact::Null,
                Constant::Int32(_) => Fact::Carrier(I32),
                Constant::Int64(value) => Fact::Int64(*value),
                Constant::Float64(_) => Fact::Carrier(FLOAT),
                Constant::Boolean(_) => Fact::Carrier(BOOL),
                Constant::String(_) => Fact::Carrier(STRING),
            };
        }
        Op::MakeClosure | Op::GetCapture => {
            let ty = if opcode == Op::MakeClosure {
                TypeId(instruction.imm_u32x2().unwrap().1)
            } else {
                registry.function_layout(FunctionId(id)).unwrap().captures
                    [instruction.imm_u32().unwrap() as usize]
                    .type_id
            };
            group(&mut working[base..], registry, ty, (instruction.pc as u64) << 32, budget)?;
        }
        Op::Call | Op::CallClosure | Op::CallTrait => {
            let mut offset = base;
            for (index, ty) in call.unwrap().results.iter().enumerate() {
                offset += group(
                    &mut working[offset..],
                    registry,
                    *ty,
                    (instruction.pc as u64) << 32 | index as u64,
                    budget,
                )?;
            }
        }
        Op::Intrinsic => {
            for (offset, abi) in native.unwrap().ret_layout.iter().enumerate() {
                budget.work(1)?;
                working[base + offset] = Fact::Carrier(abi_mask(*abi));
            }
        }
        Op::StructNew | Op::ArrayNew => {
            group(
                &mut working[base..],
                registry,
                TypeId(instruction.imm_u32().unwrap()),
                (instruction.pc as u64) << 32,
                budget,
            )?;
        }
        Op::ArrayLen => {
            budget.work(1)?;
            working[base] = Fact::Carrier(I64);
        }
        Op::StructGet | Op::ArrayGet => {
            budget.work(3)?;
            let (id, field) = if instruction.opcode == Op::StructGet {
                instruction.imm_u32x2().unwrap()
            } else {
                (instruction.imm_u32().unwrap(), 0)
            };
            let layout = registry.type_layout(TypeId(id)).unwrap();
            let ty = if instruction.opcode == Op::StructGet {
                layout.instance.as_ref().unwrap().fields[field as usize].type_id
            } else {
                layout.array.unwrap().element_type_id
            };
            group(&mut working[base..], registry, ty, (instruction.pc as u64) << 32, budget)?;
        }
        Op::DynPack => {
            budget.work(1)?;
            let ty = TypeId(instruction.imm_u32().unwrap());
            if !matches!(
                registry.declarations().types[ty.0 as usize].kind,
                TypeKind::Builtin(B::DYNAMIC)
            ) {
                budget.work(2)?;
                let origin = (1u64 << 62) | instruction.pc as u64;
                working[base] = Fact::Dynamic { part: 0, origin };
                working[base + 1] = Fact::Dynamic { part: 1, origin };
            }
        }
        Op::DynUnpack => {
            budget.work(1)?;
            let ty = TypeId(instruction.imm_u32().unwrap());
            if !matches!(
                registry.declarations().types[ty.0 as usize].kind,
                TypeKind::Builtin(B::DYNAMIC)
            ) {
                group(&mut working[base..], registry, ty, (instruction.pc as u64) << 32, budget)?;
            }
        }
        Op::RefIdentityHash => {
            budget.work(1)?;
            working[base] = Fact::Carrier(I64);
        }
        Op::RefCast | Op::RefToTrait => {
            group(
                &mut working[base..],
                registry,
                TypeId(instruction.imm_u32x2().unwrap().1),
                (instruction.pc as u64) << 32,
                budget,
            )?;
        }
        Op::Eq
        | Op::Neq
        | Op::Lt
        | Op::Gt
        | Op::Lte
        | Op::Gte
        | Op::And
        | Op::Or
        | Op::Not
        | Op::RefIdentityEq
        | Op::RefIsExact
        | Op::RefImplements
        | Op::DynCanUnpack => {
            budget.work(1)?;
            working[base] = Fact::Carrier(BOOL);
        }
        Op::Add
        | Op::Sub
        | Op::Mul
        | Op::Div
        | Op::Mod
        | Op::BitAnd
        | Op::BitOr
        | Op::BitXor
        | Op::Shl
        | Op::Shr => {
            let left = mask(working[base], registry, budget)?;
            let right = mask(working[base + 1], registry, budget)?;
            let out = if opcode == Op::Add && (left == STRING || right == STRING) {
                STRING
            } else if left & !NUMERIC == 0 && right & !NUMERIC == 0 {
                if left == FLOAT || right == FLOAT {
                    FLOAT
                } else if left == I64 || right == I64 {
                    I64
                } else {
                    I32
                }
            } else {
                ANY
            };
            budget.work(1)?;
            working[base] = if out == ANY { Fact::Unknown } else { Fact::Carrier(out) };
        }
        Op::Neg => {
            let carrier = mask(working[base], registry, budget)?;
            budget.work(1)?;
            working[base] = Fact::Carrier(carrier);
        }
        _ => {
            budget.work(pushes)?;
            working[base..base + pushes].fill(Fact::Unknown);
        }
    }
    *height = *height - pops + pushes;
    Ok(())
}

fn abi_mask(abi: AbiType) -> u16 {
    match abi {
        AbiType::Scalar(BuiltinScalarType::Int32) => I32,
        AbiType::Scalar(BuiltinScalarType::Int64) => I64,
        AbiType::Scalar(BuiltinScalarType::Float) => FLOAT,
        AbiType::Scalar(BuiltinScalarType::Bool) => BOOL,
        AbiType::Scalar(BuiltinScalarType::String) => STRING,
        AbiType::Builtin(key) if key.name == "color" => I64,
        AbiType::Builtin(key) if key.name == "Random" => REFERENCE | NULL,
        AbiType::DynamicTag => I64 | NULL,
        _ => ANY,
    }
}
fn invalidate_dynamic(values: &mut [Fact], origin: u64, budget: &mut LoadBudget) -> Result<(), E> {
    budget.work(values.len() * 2)?;
    for value in values {
        if let Fact::Dynamic { part, origin: other } = *value
            && origin == other
        {
            budget.work(1)?;
            *value = if part == 0 { Fact::Carrier(I64 | NULL) } else { Fact::Unknown };
        }
    }
    Ok(())
}
fn mismatch(member: usize) -> E {
    E::new(C::InvalidCode, R::TypeMismatch).member(member as u32)
}
fn require(
    value: Fact,
    allowed: u16,
    member: usize,
    registry: &Registry,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    if mask(value, registry, budget)? & allowed == 0 { Err(mismatch(member)) } else { Ok(()) }
}
fn check_group(
    values: &[Fact],
    ty: TypeId,
    registry: &Registry,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    budget.work(2)?;
    let kind = &registry.declarations().types[ty.0 as usize].kind;
    let width = registry.type_layout(ty).unwrap().storage.slots as usize;
    budget.work(1)?;
    if let Fact::Group { ty: source, part: 0, origin } = values[0] {
        budget.work(1)?;
        if source != ty && registry.type_layout(source).unwrap().storage.slots as usize == width {
            budget.work(width * 2)?;
            if values[..width]
                .iter()
                .enumerate()
                .all(|(part, &fact)| fact == Fact::Group { ty: source, part: part as u32, origin })
            {
                return Err(mismatch(0).reference(IdDomain::Type, ty.0));
            }
        }
    }
    if let [Fact::Dynamic { part: 0, origin: left }, Fact::Dynamic { part: 1, origin: right }] =
        &values[..width]
    {
        budget.work(1)?;
        if left == right && !matches!(kind, TypeKind::Builtin(B::DYNAMIC)) {
            return Err(mismatch(0).reference(IdDomain::Type, ty.0));
        }
    }
    for (part, &value) in values[..width].iter().enumerate() {
        require(value, component(registry, ty, part as u32, budget)?, part, registry, budget)
            .map_err(|e| e.reference(IdDomain::Type, ty.0))?;
    }
    // Known invalid pair/range facts are proof; uncertain relations retain the
    // runtime whole-group check, even if their component carriers match.
    if matches!(kind, TypeKind::Trait(_) | TypeKind::Builtin(B::DYNAMIC))
        && values[0] == Fact::Null
        && mask(values[1], registry, budget)? & NULL == 0
    {
        return Err(mismatch(1).reference(IdDomain::Type, ty.0));
    }
    let color = matches!(kind, TypeKind::Builtin(B::COLOR | B::PIXEL));
    if color {
        budget.work(1)?;
        if let Fact::Int64(value) = values[width - 1]
            && u32::try_from(value).is_err()
        {
            return Err(mismatch(width - 1).reference(IdDomain::Type, ty.0));
        }
    }
    Ok(())
}
fn check(
    instruction: &prometeu_bytecode::DecodedInstr<'_>,
    working: &[Fact],
    locals: usize,
    height: usize,
    registry: &Registry,
    id: u32,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    budget.work(1)?;
    let end = locals + height;
    match instruction.opcode {
        Op::Call => {
            let target = instruction.imm_u32().unwrap();
            budget.work(1)?;
            let callee = registry.function_layout(FunctionId(target)).unwrap();
            let mut base = end - callee.parameter_slots as usize;
            for parameter in
                &registry.declarations().functions[target as usize].signature.parameters
            {
                check_group(&working[base..], parameter.type_id, registry, budget)?;
                budget.work(1)?;
                base += registry.type_layout(parameter.type_id).unwrap().storage.slots as usize;
            }
        }
        Op::Ret => {
            check_results(&working[locals..end], registry, id, budget)?;
        }
        Op::MakeClosure => {
            let target = instruction.imm_u32x2().unwrap().0;
            let layout = registry.function_layout(FunctionId(target)).unwrap();
            let mut base = end - layout.capture_slots as usize;
            for capture in &layout.captures {
                check_group(&working[base..], capture.type_id, registry, budget)?;
                base += capture.slots as usize;
            }
        }
        Op::CallClosure | Op::CallTrait => {
            let (ty, view_slots, signature) = if instruction.opcode == Op::CallClosure {
                let ty = TypeId(instruction.imm_u32().unwrap());
                let TypeKind::Fn(signature) = &registry.declarations().types[ty.0 as usize].kind
                else {
                    unreachable!()
                };
                (ty, 1, signature)
            } else {
                let (ty, method) = instruction.imm_u32x2().unwrap();
                let TypeKind::Trait(methods) = &registry.declarations().types[ty as usize].kind
                else {
                    unreachable!()
                };
                (TypeId(ty), 2, &methods[method as usize].signature)
            };
            check_group(&working[end - view_slots..end], ty, registry, budget)?;
            let effect = instruction.registry_stack_effect_in(registry, FunctionId(id))?.unwrap();
            let mut base = end - effect.pops as usize;
            for parameter in &signature.parameters {
                check_group(&working[base..], parameter.type_id, registry, budget)?;
                budget.work(1)?;
                base += registry.type_layout(parameter.type_id).unwrap().storage.slots as usize;
            }
        }
        Op::RomMapFindI32 => {
            require(working[end - 2], ROM_MAP, 0, registry, budget)?;
            require(working[end - 1], STRING, 0, registry, budget)?;
        }
        Op::RomMapFindRef => {
            require(working[end - 2], ROM_REF_MAP, 0, registry, budget)?;
            require(working[end - 1], STRING, 0, registry, budget)?;
        }
        Op::RomArrayGetI32 => {
            require(working[end - 2], ROM_ARRAY, 0, registry, budget)?;
            require(working[end - 1], I64, 0, registry, budget)?;
        }
        Op::RomArrayGetRef => {
            require(working[end - 2], ROM_REF_ARRAY, 0, registry, budget)?;
            require(working[end - 1], I64, 0, registry, budget)?;
        }
        Op::RomArrayLen => {
            require(working[end - 1], ROM_ARRAY | ROM_REF_ARRAY, 0, registry, budget)?
        }
        Op::RomReadI32
        | Op::RomReadStr
        | Op::RomReadRef
        | Op::RomArrayI32
        | Op::RomArrayRef
        | Op::RomMapStrRef
        | Op::RomMapStrI32 => require(working[end - 1], ROM_REF, 0, registry, budget)?,
        Op::ArrayNew => require(working[end - 1], I64, 0, registry, budget)?,
        Op::ArrayCopy => {
            let array = TypeId(instruction.imm_u32().unwrap());
            let base = end - 5;
            check_group(&working[base..base + 1], array, registry, budget)?;
            check_group(&working[base + 2..base + 3], array, registry, budget)?;
            for i in [1, 3, 4] {
                require(working[base + i], I64, i, registry, budget)?;
            }
        }
        Op::StructGet | Op::StructSet | Op::ArrayLen | Op::ArrayGet | Op::ArraySet => {
            budget.work(3)?;
            let (id, field) = if matches!(instruction.opcode, Op::StructGet | Op::StructSet) {
                instruction.imm_u32x2().unwrap()
            } else {
                (instruction.imm_u32().unwrap(), 0)
            };
            let ty = TypeId(id);
            let effect = instruction.registry_stack_effect_in(registry, FunctionId(id))?.unwrap();
            let base = end - effect.pops as usize;
            check_group(&working[base..base + 1], ty, registry, budget)?;
            let array = matches!(instruction.opcode, Op::ArrayGet | Op::ArraySet);
            if array {
                require(working[base + 1], I64, 1, registry, budget)?;
            }
            if matches!(instruction.opcode, Op::StructSet | Op::ArraySet) {
                let layout = registry.type_layout(ty).unwrap();
                let value_ty = if array {
                    layout.array.unwrap().element_type_id
                } else {
                    layout.instance.as_ref().unwrap().fields[field as usize].type_id
                };
                check_group(&working[base + 1 + usize::from(array)..], value_ty, registry, budget)?;
            }
        }
        Op::DynPack => {
            budget.work(1)?;
            let ty = TypeId(instruction.imm_u32().unwrap());
            let width = registry.type_layout(ty).unwrap().storage.slots as usize;
            check_group(&working[end - width..], ty, registry, budget)?;
        }
        Op::DynUnpack | Op::DynCanUnpack => {
            if let [
                Fact::Group { ty, part: 0, origin: left },
                Fact::Group { ty: other, part: 1, origin: right },
            ] = &working[end - 2..end]
            {
                budget.work(1)?;
                if ty == other
                    && left == right
                    && !matches!(
                        registry.declarations().types[ty.0 as usize].kind,
                        TypeKind::Builtin(B::DYNAMIC)
                    )
                {
                    return Err(mismatch(0));
                }
            }
            require(working[end - 2], I64 | NULL, 0, registry, budget)?;
            if working[end - 2] == Fact::Null
                && mask(working[end - 1], registry, budget)? & NULL == 0
            {
                return Err(mismatch(1));
            }
        }
        Op::RefIdentityHash | Op::RefIdentityEq => {
            let (left, right) = if instruction.opcode == Op::RefIdentityHash {
                (instruction.imm_u32().unwrap(), None)
            } else {
                let (a, b) = instruction.imm_u32x2().unwrap();
                (a, Some(b))
            };
            let lw = registry.type_layout(TypeId(left)).unwrap().storage.slots as usize;
            let rw = right
                .map_or(0, |id| registry.type_layout(TypeId(id)).unwrap().storage.slots as usize);
            check_group(&working[end - lw - rw..end - rw], TypeId(left), registry, budget)?;
            if let Some(id) = right {
                check_group(&working[end - rw..end], TypeId(id), registry, budget)?;
            }
        }
        Op::RefCast | Op::RefToTrait | Op::RefIsExact | Op::RefImplements => {
            budget.work(1)?;
            let ty = TypeId(instruction.imm_u32x2().unwrap().0);
            let width = registry.type_layout(ty).unwrap().storage.slots as usize;
            check_group(&working[end - width..], ty, registry, budget)?;
        }
        Op::Intrinsic => {
            let native =
                crate::builtins::metered_lookup_intrinsic(instruction.imm_u32().unwrap(), budget)?
                    .unwrap();
            let base = end - native.arg_slots();
            for (part, abi) in native.arg_layout.iter().enumerate() {
                let accepted = if native.arg_nullable[part] {
                    abi_mask(*abi) | NULL
                } else {
                    abi_mask(*abi) & !NULL
                };
                require(working[base + part], accepted, part, registry, budget)?;
            }
        }
        Op::JmpIfTrue | Op::JmpIfFalse | Op::Not => {
            require(working[end - 1], BOOL, 0, registry, budget)?
        }
        Op::And | Op::Or => {
            require(working[end - 2], BOOL, 0, registry, budget)?;
            require(working[end - 1], BOOL, 1, registry, budget)?;
        }
        Op::Neg => require(working[end - 1], NUMERIC, 0, registry, budget)?,
        Op::Lt | Op::Gt | Op::Lte | Op::Gte => {
            let left = mask(working[end - 2], registry, budget)?;
            let right = mask(working[end - 1], registry, budget)?;
            if !(left & NUMERIC != 0 && right & NUMERIC != 0
                || left & STRING != 0 && right & STRING != 0
                || left & BOOL != 0 && right & BOOL != 0)
            {
                return Err(mismatch(0));
            }
        }
        Op::Add
        | Op::Sub
        | Op::Mul
        | Op::Div
        | Op::Mod
        | Op::BitAnd
        | Op::BitOr
        | Op::BitXor
        | Op::Shl
        | Op::Shr => {
            let left = mask(working[end - 2], registry, budget)?;
            let right = mask(working[end - 1], registry, budget)?;
            if instruction.opcode != Op::Add || (left & STRING == 0 && right & STRING == 0) {
                let allowed = if matches!(
                    instruction.opcode,
                    Op::BitAnd | Op::BitOr | Op::BitXor | Op::Shl | Op::Shr
                ) {
                    I32 | I64
                } else {
                    NUMERIC
                };
                require(working[end - 2], allowed, 0, registry, budget)?;
                require(working[end - 1], allowed, 1, registry, budget)?;
            }
        }
        _ => {}
    }
    Ok(())
}

fn check_results(
    values: &[Fact],
    registry: &Registry,
    id: u32,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    let mut base = 0;
    for ty in &registry.declarations().functions[id as usize].signature.results {
        check_group(&values[base..], *ty, registry, budget)?;
        budget.work(1)?;
        base += registry.type_layout(*ty).unwrap().storage.slots as usize;
    }
    Ok(())
}

#[cfg(test)]
mod tests;
