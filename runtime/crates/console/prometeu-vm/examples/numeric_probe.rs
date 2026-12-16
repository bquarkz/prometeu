//! Reproducible bit-level probe for independent tooling; not a cartridge dependency.
//! stdin: intrinsic hex ID followed by f:bits / i:decimal / l:decimal.
//! Arithmetic opcode names ADD/SUB/MUL/DIV execute a validated PBX program.
use prometeu_bytecode::{Value, assemble};
use prometeu_hal::vm_fault::VmFault;
use prometeu_vm::{
    HostContext, HostReturn, LogicalFrameEndingReason, NativeInterface, VirtualMachine,
    lookup_intrinsic_by_id,
};
use std::io::{self, BufRead, Write};
struct NoNative;
impl NativeInterface for NoNative {
    fn syscall(
        &mut self,
        _: u32,
        _: &[Value],
        _: &mut HostReturn,
        _: &mut HostContext,
    ) -> Result<(), VmFault> {
        panic!("no native call in numeric probe")
    }
}
fn text(value: &Value) -> String {
    match value {
        Value::Float(x) => format!("f:{:016x}", x.to_bits()),
        Value::Int32(x) => format!("i:{x}"),
        Value::Int64(x) => format!("l:{x}"),
        _ => panic!("numeric output"),
    }
}
fn run(input: impl BufRead, mut output: impl Write) {
    for line in input.lines() {
        let line = line.unwrap();
        let mut words = line.split_whitespace();
        let op = words.next().unwrap();
        let args: Vec<_> = words
            .map(|s| {
                let (kind, v) = s.split_once(':').unwrap();
                match kind {
                    "f" => Value::Float(f64::from_bits(u64::from_str_radix(v, 16).unwrap())),
                    "i" => Value::Int32(v.parse().unwrap()),
                    "l" => Value::Int64(v.parse().unwrap()),
                    _ => panic!("carrier"),
                }
            })
            .collect();
        if !matches!(op, "ADD" | "SUB" | "MUL" | "DIV") {
            let id = u32::from_str_radix(op, 16).unwrap();
            let m = lookup_intrinsic_by_id(id).unwrap();
            if (0x3000..=0x3019).contains(&id) {
                m.validate_argument_values(&args).unwrap();
                let mut input_vm = VirtualMachine::default();
                let mut invalid = None;
                for value in &args {
                    if let Err(fault) = input_vm.push(value.clone()) {
                        invalid = Some(fault);
                        break;
                    }
                }
                if let Some(VmFault::Trap(code, _)) = invalid {
                    writeln!(output, "trap:{code:x} {}", m.cost_cycles).unwrap();
                    continue;
                }
                assert!(invalid.is_none(), "unexpected resource fault: {invalid:?}");
                let mut source = String::new();
                for v in &args {
                    source.push_str(&match v {
                        Value::Float(x) => format!("PUSH_F64 f64:0x{:016x}\n", x.to_bits()),
                        Value::Int32(x) => format!("PUSH_I32 {x}\n"),
                        Value::Int64(x) => format!("PUSH_I64 {x}\n"),
                        _ => unreachable!(),
                    });
                }
                source.push_str(&format!("INTRINSIC 0x{id:x}\nHALT"));
                let bytes = prometeu_test_support::program::TestProgram::single(
                    assemble(&source).unwrap(),
                    Default::default(),
                    0,
                    8,
                )
                .serialize();
                let mut vm = VirtualMachine::default();
                vm.initialize(bytes).unwrap();
                vm.prepare_call("0").unwrap();
                let report =
                    vm.run_budget(1000, &mut NoNative, &mut HostContext::new(None)).unwrap();
                match report.reason {
                    LogicalFrameEndingReason::Halted => {
                        writeln!(output, "{} {}", text(&vm.operand_stack_top(1)[0]), m.cost_cycles)
                            .unwrap()
                    }
                    LogicalFrameEndingReason::Trap(e) => {
                        writeln!(output, "trap:{:x} {}", e.code, m.cost_cycles).unwrap()
                    }
                    e => panic!("{e:?}"),
                }
                continue;
            }
            match (m.implementation.host_callback().expect("host intrinsic"))(
                &args,
                &mut HostContext::new(None),
            ) {
                Ok(v) => writeln!(output, "{} {}", text(&v[0]), m.cost_cycles).unwrap(),
                Err(prometeu_vm::IntrinsicExecutionError::Numeric(e)) => {
                    writeln!(output, "trap:{:x} {}", e.code, m.cost_cycles).unwrap()
                }
                Err(e) => panic!("{e:?}"),
            }
        } else {
            let mut source = String::new();
            for v in args {
                source.push_str(&match v {
                    Value::Float(x) => format!("PUSH_F64 f64:0x{:016x}\n", x.to_bits()),
                    Value::Int32(x) => format!("PUSH_I32 {x}\n"),
                    Value::Int64(x) => format!("PUSH_I64 {x}\n"),
                    _ => unreachable!(),
                });
            }
            source.push_str(op);
            source.push_str("\nHALT");
            let bytes = prometeu_test_support::program::TestProgram::single(
                assemble(&source).unwrap(),
                Default::default(),
                0,
                8,
            )
            .serialize();
            let mut vm = VirtualMachine::default();
            vm.initialize(bytes).unwrap();
            vm.prepare_call("0").unwrap();
            let r = vm.run_budget(100, &mut NoNative, &mut HostContext::new(None)).unwrap();
            match r.reason {
                LogicalFrameEndingReason::Halted => {
                    writeln!(output, "{} {}", text(&vm.operand_stack_top(1)[0]), r.cycles_used)
                        .unwrap()
                }
                LogicalFrameEndingReason::Trap(e) => {
                    writeln!(output, "trap:{:x} {}", e.code, r.cycles_used).unwrap()
                }
                e => panic!("{e:?}"),
            }
        }
    }
}

fn main() {
    run(io::stdin().lock(), io::stdout().lock());
}

#[cfg(test)]
mod tests {
    #[test]
    fn nonfinite_input_does_not_stop_following_lines() {
        let input = b"3010 f:7ff8000000000000\n3010 f:4010000000000000\n";
        let mut output = Vec::new();
        super::run(&input[..], &mut output);
        assert_eq!(String::from_utf8(output).unwrap(), "trap:14 16\nf:4000000000000000 16\n");
    }
}
