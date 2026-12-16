use prometeu_vm::{VirtualMachine, VmInitError};

#[test]
fn invalid_image_format_is_rejected_before_execution() {
    // Provide bytes that are not a valid PBX image. The VM must reject it with a structured load error.
    let program_bytes = b"NOT_PBX_IMAGE".to_vec();
    let mut vm = VirtualMachine::default();
    let result = vm.initialize(program_bytes);
    assert!(
        matches!(result,Err(VmInitError::RegistryLoadFailed(e)) if e.code==prometeu_bytecode::load_limits::LoadCode::InvalidFormat)
    );
}
