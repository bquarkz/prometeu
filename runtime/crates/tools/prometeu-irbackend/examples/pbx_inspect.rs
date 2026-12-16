//! Test-only PBX inspection using the runtime parser and instruction decoder.
use prometeu_bytecode::{
    decode_next,
    isa::core::CoreOpCode,
    load_limits::{LoadBudget, LoadLimits},
    registry_codec::OwnedPbx,
};
use serde_json::{json, Value};

fn main() -> Result<(), String> {
    let mut args = std::env::args().skip(1);
    let path = args.next().ok_or("usage: pbx_inspect <program.pbx>")?;
    if args.next().is_some() {
        return Err("usage: pbx_inspect <program.pbx>".into());
    }
    let bytes = std::fs::read(path).map_err(|e| e.to_string())?;
    let pbx = OwnedPbx::parse(&bytes, &mut LoadBudget::new(LoadLimits::default()))
        .map_err(|e| format!("{e:?}"))?;
    let decls = pbx.registry.declarations();
    let mut functions = Vec::new();
    for (id, function) in decls.functions.iter().enumerate() {
        let start = function.code_offset as usize;
        let end = start.checked_add(function.code_len as usize).ok_or("code length overflow")?;
        let body = pbx.code.get(..end).ok_or("function outside code")?;
        let mut pc = start;
        let mut instructions = Vec::new();
        while pc < end {
            let instruction = decode_next(pc, body).map_err(|e| format!("{e:?}"))?;
            let target = if instruction.opcode == CoreOpCode::Call {
                Some(instruction.imm_u32().map_err(|e| format!("{e:?}"))?)
            } else {
                None
            };
            let closure_target = if instruction.opcode == CoreOpCode::MakeClosure {
                Some(instruction.imm_u32x2().map_err(|e| format!("{e:?}"))?.0)
            } else {
                None
            };
            let syscall_index = if instruction.opcode == CoreOpCode::Hostcall {
                Some(instruction.imm_u32().map_err(|e| format!("{e:?}"))?)
            } else {
                None
            };
            let effect = if matches!(
                instruction.opcode,
                CoreOpCode::RefIdentityHash | CoreOpCode::RefIdentityEq | CoreOpCode::ArrayCopy
            ) {
                instruction.registry_stack_effect(&pbx.registry).map_err(|e| format!("{e:?}"))?
            } else {
                None
            };
            instructions.push(json!({"pc": pc, "opcode": format!("{:?}", instruction.opcode), "opcodeValue": instruction.opcode as u16, "immediate": instruction.imm, "callTarget": target, "closureTarget": closure_target, "syscallIndex": syscall_index, "pops": effect.map(|e| e.pops), "pushes": effect.map(|e| e.pushes)}));
            pc = instruction.next_pc;
        }
        functions.push(json!({"id": id, "name": function.name, "role": format!("{:?}", function.lifecycle_role), "parameterCount": function.signature.parameters.len(), "resultTypes": function.signature.results.iter().map(|t| t.0).collect::<Vec<_>>(), "captureCount": function.captures.len(), "codeOffset": start, "codeLength": function.code_len, "instructions": instructions}));
    }
    let types: Vec<Value> = decls
        .types
        .iter()
        .enumerate()
        .map(|(id, t)| json!({"id": id, "name": t.name, "kind": format!("{:?}", t.kind)}))
        .collect();
    let exports: Vec<Value> =
        pbx.exports.iter().map(|e| json!({"symbol": e.symbol, "function": e.func_idx})).collect();
    println!(
        "{}",
        json!({"constants": pbx.constants, "functions": functions, "types": types, "syscalls": pbx.syscalls, "exports": exports, "debug": pbx.debug})
    );
    Ok(())
}
