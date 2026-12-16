package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.utilities.structures.ReadOnlyList;

class WireContractTest {
    @Test
    void explicitlyPresentEmptyCallableMetadataIsRejected() {
        var call = IRBackendWire.FunctionCall.newBuilder().setCallableId(0);
        var module =
                IRBackendWire.Instruction.newBuilder()
                        .setSpan(WireSupport.span(Span.none()))
                        .setCallFunction(call.clone().setModuleId(-1))
                        .build();
        var name =
                IRBackendWire.Instruction.newBuilder()
                        .setSpan(WireSupport.span(Span.none()))
                        .setCallFunction(call.clone().setName(""))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> InstructionCodec.decode(module));
        assertThrows(IllegalArgumentException.class, () -> InstructionCodec.decode(name));
    }

    @Test
    void nullableEditorialSummaryFieldsRemainAbsent() {
        var wire =
                IRBackendWire.Backend.newBuilder()
                        .setEntryModuleId(0)
                        .setEntryCallableName("main")
                        .setRegistry(IRBackendWire.Registry.getDefaultInstance())
                        .setReservedMetadata(IRBackendWire.ReservedMetadata.getDefaultInstance())
                        .addSummaries(
                                IRBackendWire.FunctionSummary.newBuilder()
                                        .setParameterCount(0)
                                        .setExplicitReturnType(false))
                        .build();
        var graph = GraphCodec.decode(wire);
        var summary = graph.getFunctions().get(0);
        assertNull(summary.fileId());
        assertNull(summary.name());
        assertNull(summary.span());
        assertEquals(wire, GraphCodec.encode(graph));
    }

    @Test
    void encoderRejectsUnpairedSurrogateRatherThanSubstitution() {
        var facts = new java.util.LinkedHashMap<String, Object>();
        facts.put("text", "\ud800");
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        null,
                                        null,
                                        Span.none())),
                        Span.none(),
                        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata.empty(),
                        facts);
        var graph =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(f))
                        .build();
        var failure =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new IRBackendProtobufCodec().encode(graph, "core-v1"));
        assertTrue(failure.getMessage().contains("UTF-16"));
    }

    @Test
    void emptyRomPayloadMustBeExplicitlyPresent() {
        var base =
                IRBackendWire.Backend.newBuilder()
                        .setEntryModuleId(0)
                        .setEntryCallableName("main")
                        .setRegistry(IRBackendWire.Registry.getDefaultInstance())
                        .setReservedMetadata(IRBackendWire.ReservedMetadata.getDefaultInstance());
        var bad = base.addRomAssets(IRBackendWire.RomAsset.newBuilder().setId(1)).build();
        assertThrows(IllegalArgumentException.class, () -> GraphCodec.decode(bad));
        var good =
                bad.toBuilder()
                        .setRomAssets(
                                0,
                                bad.getRomAssets(0).toBuilder()
                                        .setPayload(com.google.protobuf.ByteString.EMPTY))
                        .build();
        assertEquals(0, GraphCodec.decode(good).getRomAssets().get(0).byteSize());
    }
}
