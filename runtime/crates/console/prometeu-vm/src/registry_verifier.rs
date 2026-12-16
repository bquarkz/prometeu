//! Bounded structural preflight of declared Registry code ranges. This phase
//! checks every instruction, including unreachable code. Stack/type-flow,
//! bindings and entry validation must still succeed before image publication.
use prometeu_bytecode::isa::core::{CoreOpCode as Op, CoreOpCodeSpecExt};
use prometeu_bytecode::load_limits::{
    IdDomain, LoadBudget, LoadCode as C, LoadFailure as E, LoadReason as R, LoadResource as Q,
};
use prometeu_bytecode::registry::{FunctionId, Registry};
use prometeu_bytecode::{DecodeError, decode_next};

pub(crate) fn validate_registry_instructions(
    code: &[u8],
    registry: &Registry,
    constant_entries: usize,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    validate_registry_instructions_with_hosts(code, registry, constant_entries, None, budget)
}

pub(crate) fn validate_registry_instructions_with_hosts(
    code: &[u8],
    registry: &Registry,
    constant_entries: usize,
    hosts: Option<&[prometeu_bytecode::model::SyscallDecl]>,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    let temporary_before = budget.used(Q::TemporaryBytes);
    let result = validate_inner(code, registry, constant_entries, hosts, budget);
    // All maps live inside validate_inner and are already dropped here. Failure
    // refunds scratch while preserving attempted work and prior load ownership.
    budget.refund(Q::TemporaryBytes, budget.used(Q::TemporaryBytes) - temporary_before);
    result
}
fn validate_inner(
    code: &[u8],
    registry: &Registry,
    constants: usize,
    hosts: Option<&[prometeu_bytecode::model::SyscallDecl]>,
    budget: &mut LoadBudget,
) -> Result<(), E> {
    budget.check(Q::CodeBytes, code.len() as u64)?;
    budget.check(Q::ConstantEntries, constants as u64)?;
    budget.check(Q::Functions, registry.declarations().functions.len() as u64)?;
    for (index, function) in registry.declarations().functions.iter().enumerate() {
        let function_id = index as u32;
        budget
            .work(1)
            .map_err(|e| e.in_section(2).in_function(function_id, Some(function.code_offset)))?;
        let start = function.code_offset as usize;
        let end = start
            .checked_add(function.code_len as usize)
            .ok_or_else(|| error(R::CodeRange, function_id, start))?;
        let contextual =
            |e: E, pc: usize| e.in_section(2).in_function(function_id, u32::try_from(pc).ok());
        let body = code.get(start..end).ok_or_else(|| error(R::CodeRange, function_id, start))?;
        let widths = registry.function_layout(FunctionId(function_id)).unwrap();
        let local_slots = u64::from(widths.parameter_slots) + u64::from(function.local_slots);
        let total = local_slots + u64::from(function.max_stack_slots);
        if total > budget.frame_limit() {
            return Err(error(R::FrameSlots, function_id, start));
        }
        if u64::from(widths.result_slots) > budget.result_limit() {
            return Err(error(R::ReturnSlots, function_id, start));
        }
        let function_scratch_before = budget.used(Q::TemporaryBytes);
        let mut at_pc = start;
        let result = (|| {
            let mut boundaries = boundary_map(
                body.len().checked_add(1).ok_or_else(|| E::new(C::ResourceLimit, R::Overflow))?,
                budget,
            )?;
            let mut pc = 0;
            while pc < body.len() {
                at_pc = start + pc;
                let instruction =
                    metered_decode(pc, body, budget).map_err(|e| contextual(e, start + pc))?;
                budget.work(1)?; // Boundary write.
                boundaries[pc] = 1;
                pc = instruction.next_pc;
            }
            budget.work(1)?;
            boundaries[body.len()] = 1; // Existing jump-to-function-end return boundary.
            pc = 0;
            while pc < body.len() {
                at_pc = start + pc;
                let instruction =
                    metered_decode(pc, body, budget).map_err(|e| contextual(e, start + pc))?;
                let fail = |reason| error(reason, function_id, start + pc);
                if instruction.opcode.requires_registry() {
                    budget.work(
                        if matches!(
                            instruction.opcode,
                            Op::DynPack | Op::DynUnpack | Op::DynCanUnpack
                        ) {
                            2
                        } else {
                            4
                        },
                    )?;
                }
                instruction
                    .registry_stack_effect_in(registry, FunctionId(function_id))
                    .map_err(|e| contextual(e, start + pc))?;
                match instruction.opcode {
                    Op::Jmp | Op::JmpIfTrue | Op::JmpIfFalse => {
                        budget.work(1)?; // Branch edge.
                        let target = instruction.imm_u32().unwrap() as usize;
                        if target > body.len() {
                            return Err(fail(R::JumpTarget));
                        }
                        budget.work(1)?; // Boundary read.
                        if boundaries[target] == 0 {
                            return Err(fail(R::InstructionBoundary));
                        }
                    }
                    Op::GetLocal | Op::SetLocal => {
                        let slot = instruction.imm_u32().unwrap();
                        if u64::from(slot) >= local_slots {
                            return Err(fail(R::LocalSlot).member(slot));
                        }
                    }
                    Op::PushBool if instruction.imm_u8().unwrap() > 1 => {
                        return Err(fail(R::BooleanImmediate));
                    }
                    Op::PushF64 => {
                        if instruction.imm_f64().unwrap().to_bits() & 0x7ff0_0000_0000_0000
                            == 0x7ff0_0000_0000_0000
                        {
                            return Err(fail(R::NonFiniteValue).at(2, start + pc));
                        }
                    }
                    Op::PushConst => {
                        let id = instruction.imm_u32().unwrap();
                        if id as usize >= constants {
                            return Err(with_id(reference_error(fail(R::ConstantIndex)), id));
                        }
                    }
                    Op::Spawn | Op::Yield | Op::Sleep => return Err(fail(R::RemovedOpcode)),
                    Op::Call | Op::MakeClosure => {
                        let id = if instruction.opcode == Op::Call {
                            instruction.imm_u32().unwrap()
                        } else {
                            instruction.imm_u32x2().unwrap().0
                        };
                        let target =
                            registry.declarations().functions.get(id as usize).ok_or_else(
                                || {
                                    reference_error(fail(R::FunctionId))
                                        .reference(IdDomain::Function, id)
                                },
                            )?;
                        if instruction.opcode == Op::Call && !target.captures.is_empty() {
                            return Err(
                                fail(R::CapturedDirectCall).reference(IdDomain::Function, id)
                            );
                        }
                        if instruction.opcode == Op::MakeClosure {
                            let ty = instruction.imm_u32x2().unwrap().1;
                            let prometeu_bytecode::registry::TypeKind::Fn(signature) =
                                &registry.declarations().types[ty as usize].kind
                            else {
                                unreachable!()
                            };
                            budget
                                .work(signature.parameters.len() + signature.results.len() + 1)?;
                            if !signature.same_types(&target.signature) {
                                return Err(fail(R::Signature).reference(IdDomain::Function, id));
                            }
                        }
                    }
                    Op::Hostcall => {
                        let id = instruction.imm_u32().unwrap();
                        if hosts.is_none_or(|h| id as usize >= h.len()) {
                            return Err(with_id(fail(R::UnpatchedHostcall), id));
                        }
                    }
                    Op::Syscall => {
                        let id = instruction.imm_u32().unwrap();
                        if hosts.is_some()
                            || prometeu_hal::syscalls::Syscall::from_u32(id).is_none()
                        {
                            return Err(with_id(reference_error(fail(R::NativeId)), id));
                        }
                    }
                    Op::Intrinsic => {
                        let id = instruction.imm_u32().unwrap();
                        if crate::builtins::metered_lookup_intrinsic(id, budget)?.is_none() {
                            return Err(with_id(fail(R::NativeId), id));
                        }
                    }
                    _ => {}
                }
                pc = instruction.next_pc;
            }
            Ok(())
        })()
        .map_err(|e: E| if e.function.is_none() { contextual(e, at_pc) } else { e });
        // Free each function's map before the next. No aggregate unmetered CFG.
        budget.refund(Q::TemporaryBytes, budget.used(Q::TemporaryBytes) - function_scratch_before);
        result?;
    }
    Ok(())
}
fn boundary_map(count: usize, budget: &mut LoadBudget) -> Result<Vec<u8>, E> {
    budget.charge(Q::TemporaryBytes, count as u64)?;
    let mut values = Vec::new();
    values.try_reserve_exact(count).map_err(|_| {
        let mut e = E::resource(Q::TemporaryBytes, count as u64, budget.limit(Q::TemporaryBytes));
        e.reason = R::Allocation;
        e
    })?;
    budget.charge(Q::TemporaryBytes, (values.capacity() - count) as u64)?;
    budget.work(count)?; // Initialize every map byte before it can be read.
    values.resize(count, 0);
    Ok(values)
}
fn metered_decode<'a>(
    pc: usize,
    bytes: &'a [u8],
    budget: &mut LoadBudget,
) -> Result<prometeu_bytecode::DecodedInstr<'a>, E> {
    budget.work(bytes.len().saturating_sub(pc).min(2))?;
    let result = decode_next(pc, bytes).map_err(|e| {
        E::new(
            C::InvalidCode,
            match e {
                DecodeError::UnknownOpcode { .. } => R::UnknownOpcode,
                _ => R::Truncated,
            },
        )
    })?;
    budget.work(result.imm.len() + 1)?; // Immediate examination and instruction.
    Ok(result)
}
fn error(reason: R, function: u32, pc: usize) -> E {
    E::new(C::InvalidCode, reason).in_section(2).in_function(function, u32::try_from(pc).ok())
}
fn with_id(mut e: E, id: u32) -> E {
    e.referenced_id = Some(id);
    e
}

#[cfg(test)]
mod tests;

fn reference_error(mut e: E) -> E {
    e.code = C::InvalidReference;
    e
}

mod heights;
// The executable v1 loader is the pending production consumer.
#[allow(unused_imports)]
pub(crate) use heights::validate_registry_stacks;
pub(crate) mod types;
#[allow(unused_imports)]
pub(crate) use types::validate_registry_types;
