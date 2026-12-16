#[allow(dead_code)]
#[path = "../../../console/prometeu-vm/tests/support/callables.rs"]
mod support;
use prometeu_bytecode::{registry::TypeId, Value};
use prometeu_vm::LogicalFrameEndingReason;
#[test]
fn tuple_returned_callbacks_capture_state_across_a_real_frame_boundary() {
    let mut vm=support::vm(&[("CALL 1\nSET_GLOBAL 1\nSET_GLOBAL 0\nFRAME_SYNC\nGET_GLOBAL 0\nCALL_CLOSURE 4\nGET_GLOBAL 1\nCALL_CLOSURE 4\nRET",support::sig(&[],&[0,0]),vec![]),("PUSH_I32 13\nMAKE_CLOSURE fn=2,type=4\nPUSH_I32 29\nMAKE_CLOSURE fn=2,type=4\nRET",support::sig(&[],&[4,4]),vec![]),("GET_CAPTURE 0\nRET",support::sig(&[],&[0]),vec![TypeId(0)])]);
    assert_eq!(support::run(&mut vm, 1000).reason, LogicalFrameEndingReason::FrameSync);
    assert_eq!(support::run(&mut vm, 1000).reason, LogicalFrameEndingReason::EndOfRom);
    assert_eq!(vm.operand_stack_top(2), vec![Value::Int32(29), Value::Int32(13)]);
}
