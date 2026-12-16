//! Local host timing only; these measurements never define guest cycles.
use prometeu_bytecode::{Value, assemble, load_limits::LoadBudget};
use prometeu_hal::vm_fault::VmFault;
use prometeu_test_support::program::TestProgram;
use prometeu_vm::{
    HostContext, HostReturn, NativeInterface, ValidatedProgramImage, VirtualMachine,
    lookup_intrinsic_by_id, resource_budget::RuntimeLimits,
};
use std::time::Instant;

struct NoNative;
impl NativeInterface for NoNative {
    fn syscall(
        &mut self,
        _: u32,
        _: &[Value],
        _: &mut HostReturn,
        _: &mut HostContext,
    ) -> Result<(), VmFault> {
        panic!("unexpected syscall")
    }
}
fn main() {
    let iterations: u32 =
        std::env::args().nth(1).unwrap_or_else(|| "20000".into()).parse().unwrap();
    for (id, args) in [
        (0x3010, vec![2.]),
        (0x3011, vec![f64::from_bits(0x6974e718d7d7625a)]),
        (0x3012, vec![f64::from_bits(0x7fefffffffffffff)]),
        (0x3013, vec![1., 3.]),
        (0x1000, vec![1., 2., 3., 4.]),
        (0x1001, vec![1e200, 1e200]),
    ] {
        let meta = lookup_intrinsic_by_id(id).unwrap();
        let source = args
            .iter()
            .map(|x: &f64| format!("PUSH_F64 f64:0x{:016x}\n", x.to_bits()))
            .collect::<String>()
            + &format!("INTRINSIC 0x{id:x}\nPOP\nJMP 0");
        let bytes =
            TestProgram::single(assemble(&source).unwrap(), Default::default(), 0, 8).serialize();
        let image =
            ValidatedProgramImage::load(&bytes, &mut LoadBudget::new(Default::default()), 0)
                .unwrap();
        let mut vm = VirtualMachine::from_image(image, RuntimeLimits::default());
        vm.prepare_call("0").unwrap();
        let mut host = HostContext::new(None);
        let steps = args.len() + 3;
        for _ in 0..steps * 100 {
            vm.step(&mut NoNative, &mut host).unwrap();
        }
        let start = Instant::now();
        for _ in 0..steps * iterations as usize {
            vm.step(&mut NoNative, &mut host).unwrap();
        }
        let elapsed = start.elapsed().as_nanos();
        println!(
            "{}.{} iterations={} total_ns={} ns_per_loop={:.2} virtual_cycles={}",
            meta.owner,
            meta.name,
            iterations,
            elapsed,
            elapsed as f64 / f64::from(iterations),
            meta.cost_cycles
        );
    }
}
