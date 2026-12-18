package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.IRBackendExecutableFunction.Instruction;
import p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.ModuleId;

class InstructionCodecTest {
    @Test
    void everyInstructionKindHasTypedRoundTrip() {
        var span = WireSupport.span(Span.none());
        for (var k : InstructionKind.values()) {
            var b = IRBackendWire.Instruction.newBuilder().setSpan(span);
            switch (k) {
                case PUSH_I32 ->
                        b.setPushI32(
                                IRBackendWire.Integer32.newBuilder().setValue(Integer.MIN_VALUE));
                case PUSH_I64 ->
                        b.setPushI64(IRBackendWire.Integer64.newBuilder().setValue(Long.MAX_VALUE));
                case PUSH_F64 ->
                        b.setPushF64(
                                IRBackendWire.Float64.newBuilder().setBits(0x8000000000000000L));
                case PUSH_BOOL -> b.setPushBool(IRBackendWire.Boolean.newBuilder().setValue(false));
                case PUSH_CONST -> b.setPushConst(IRBackendWire.Text.newBuilder().setValue(""));
                case BUILTIN_CONST ->
                        b.setBuiltinConst(
                                IRBackendWire.BuiltinConstant.newBuilder()
                                        .setTarget("target.name@1")
                                        .setRetSlots(1));
                case CALL_FUNC ->
                        b.setCallFunction(
                                IRBackendWire.FunctionCall.newBuilder()
                                        .setCallableId(0)
                                        .setArgSlots(0));
                case CALL_HOST ->
                        b.setCallHost(
                                IRBackendWire.HostInvocation.newBuilder()
                                        .setTarget(
                                                IRBackendWire.HostCall.newBuilder()
                                                        .setModule("m")
                                                        .setName("f")
                                                        .setVersion(0)
                                                        .setArgSlots(0)
                                                        .setRetSlots(0))
                                        .setRetSlots(0));
                case CALL_INTRINSIC ->
                        b.setCallIntrinsic(
                                IRBackendWire.IntrinsicCall.newBuilder()
                                        .setName("name")
                                        .setVersion(0)
                                        .setId(0)
                                        .setArgSlots(0)
                                        .setRetSlots(0));
                case REGISTRY ->
                        b.setRegistry(
                                IRBackendWire.RegistryOp.newBuilder()
                                        .setOperation(IRBackendWire.RegistryOperation.GET_CAPTURE)
                                        .setMember(0));
                case LABEL, JMP, JMP_IF_TRUE, JMP_IF_FALSE ->
                        b.setBranch(
                                IRBackendWire.Branch.newBuilder()
                                        .setOperation(IRBackendWire.Operation.valueOf(k.name()))
                                        .setLabel("label"));
                case GET_LOCAL,
                        SET_LOCAL,
                        GET_GLOBAL,
                        SET_GLOBAL,
                        TRAP_CAUSE,
                        ROM_ASSET,
                        ROM_READ_I32,
                        ROM_READ_STR,
                        ROM_READ_REF,
                        ROM_ARRAY_I32,
                        ROM_ARRAY_REF,
                        ROM_MAP_STR_I32,
                        ROM_MAP_STR_REF ->
                        b.setIndexed(
                                IRBackendWire.IndexedOp.newBuilder()
                                        .setOperation(IRBackendWire.Operation.valueOf(k.name()))
                                        .setIndex(k == InstructionKind.TRAP_CAUSE ? 1 : 0));
                case PUSH_NULL,
                        POP,
                        ADD,
                        SUB,
                        MUL,
                        DIV,
                        MOD,
                        EQ,
                        NEQ,
                        LT,
                        LTE,
                        GT,
                        GTE,
                        AND,
                        OR,
                        NOT,
                        NEG,
                        HALT,
                        TRAP,
                        RET,
                        ROM_ARRAY_LEN,
                        ROM_ARRAY_GET_I32,
                        ROM_ARRAY_GET_REF,
                        ROM_MAP_FIND_I32,
                        ROM_MAP_FIND_REF ->
                        b.setSimple(
                                IRBackendWire.SimpleOp.newBuilder()
                                        .setOperation(IRBackendWire.Operation.valueOf(k.name())));
            }
            var wire = b.build();
            var decoded = InstructionCodec.decode(wire);
            assertEquals(k, decoded.kind(), k.name());
            assertEquals(wire, InstructionCodec.encode(decoded), k.name());
        }
    }

    @Test
    void everyRegistryInstructionVariantPreservesItsOperands() {
        for (var k : IRRegistryInstruction.Kind.values()) {
            var op =
                    IRBackendWire.RegistryOp.newBuilder()
                            .setOperation(IRBackendWire.RegistryOperation.valueOf(k.name()))
                            .setMember(0);
            if (k != IRRegistryInstruction.Kind.GET_CAPTURE) op.setType("type");
            if (k == IRRegistryInstruction.Kind.MAKE_CLOSURE) op.setFunctionId(0);
            switch (k) {
                case REF_IS_EXACT, REF_IMPLEMENTS, REF_TO_TRAIT, REF_CAST, REF_IDENTITY_EQ ->
                        op.setTargetType("target");
                default -> {}
            }
            var wire =
                    IRBackendWire.Instruction.newBuilder()
                            .setSpan(WireSupport.span(Span.none()))
                            .setRegistry(op)
                            .build();
            assertEquals(wire, InstructionCodec.encode(InstructionCodec.decode(wire)), k.name());
        }
    }

    @Test
    void booleanSpellingUsesReferenceNormalization() {
        for (String text : new String[] {"TRUE", " true ", " 1 "}) {
            var instruction =
                    new Instruction(
                            InstructionKind.PUSH_BOOL,
                            ModuleId.none(),
                            "",
                            null,
                            null,
                            null,
                            text,
                            "",
                            null,
                            null,
                            Span.none());
            assertTrue(InstructionCodec.encode(instruction).getPushBool().getValue(), text);
        }
    }

    @Test
    void missingAndUnknownKindsFailClosed() {
        assertThrows(
                IllegalArgumentException.class,
                () -> InstructionCodec.decode(IRBackendWire.Instruction.getDefaultInstance()));
        var empty =
                IRBackendWire.Instruction.newBuilder()
                        .setPushConst(IRBackendWire.Text.getDefaultInstance())
                        .build();
        assertThrows(IllegalArgumentException.class, () -> InstructionCodec.decode(empty));
        var invalid =
                IRBackendWire.Instruction.newBuilder()
                        .setSimple(IRBackendWire.SimpleOp.newBuilder().setOperationValue(999))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> InstructionCodec.decode(invalid));
    }
}
