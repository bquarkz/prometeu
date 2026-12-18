package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.utilities.structures.ReadOnlyList;

class IRBackendProtobufCodecTest {
    static IRBackend fixture() {
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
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
                                        new Span(new FileId(0), 0, 1))),
                        new Span(new FileId(0), 0, 4));
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .executableFunctions(ReadOnlyList.from(f))
                .build();
    }

    @Test
    void neutralGraphRoundTripPreservesWire() {
        var codec = new IRBackendProtobufCodec();
        var original = fixture();
        byte[] wire = codec.encode(original, "core-v1");
        var decoded = codec.decode(wire, "core-v1");
        assertArrayEquals(wire, codec.encode(decoded, "core-v1"));
    }

    @Test
    void structuralCodecDoesNotApplyJavaBackendProfileAdmission() {
        var codec = new IRBackendProtobufCodec();
        var wire = codec.encode(fixture(), "future-profile");
        assertArrayEquals(
                wire, codec.encode(codec.decode(wire, "future-profile"), "future-profile"));
    }

    @Test
    void assembledGraphPreservesLifecycleRomAndDebugMetadata() {
        var span = new Span(new FileId(0), 2, 4);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var facts = new LinkedHashMap<String, Object>();
        facts.put("debugLocals", List.of(Map.of("name", "local", "slot", 0)));
        facts.put("missing", null);
        var wrapper =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span,
                        IRRegistry.FunctionMetadata.empty(),
                        facts);
        var frame =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "frame",
                        new CallableId(20),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var fileInit =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "init",
                        new CallableId(21),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var frameRef =
                new IRLifecycleCallableReference(
                        new ModuleId(0),
                        new FileId(0),
                        new CallableId(20),
                        IRLifecycleCallableRole.FRAME_ROOT,
                        span);
        var initRef =
                new IRLifecycleCallableReference(
                        new ModuleId(0),
                        new FileId(0),
                        new CallableId(21),
                        IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                        span);
        var lifecycle =
                new IRLifecycleDeclaration(
                        ReadOnlyList.from(
                                new IRLifecycleModuleDeclaration(
                                        new ModuleId(0), ReadOnlyList.from(initRef))),
                        null,
                        frameRef);
        var global =
                new IRGlobal(
                        new FileId(0),
                        new ModuleId(0),
                        "boot",
                        "bool",
                        0,
                        IRGlobalVisibility.MODULE,
                        true,
                        IRHiddenGlobalKind.BOOT_GUARD,
                        new IRGlobalOrigin(new FileId(0), new ModuleId(0), "frame", span, "boot"),
                        span);
        var synthetic =
                new IRSyntheticFunction(
                        new ModuleId(0),
                        "main",
                        IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                        new IRSyntheticOrigin(new FileId(0), "frame", span));
        var asset =
                new IRRomAsset(
                        7, new byte[8], ReadOnlyList.from(new IRRomAsset.StringField(0, "hello")));
        var original =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .globals(ReadOnlyList.from(global))
                        .syntheticFunctions(ReadOnlyList.from(synthetic))
                        .executableFunctions(ReadOnlyList.from(wrapper, frame, fileInit))
                        .lifecycleDeclaration(lifecycle)
                        .romAssets(ReadOnlyList.from(asset))
                        .build();
        var codec = new IRBackendProtobufCodec();
        var wire = codec.encode(original, "core-v1");
        var decoded = codec.decode(wire, "core-v1");
        assertArrayEquals(wire, codec.encode(decoded, "core-v1"));
        assertEquals(20, decoded.getLifecycleDeclaration().frameRoot().callableId().getIndex());
        assertEquals(
                21,
                decoded.getLifecycleDeclaration()
                        .modules()
                        .get(0)
                        .fileInitFragments()
                        .get(0)
                        .callableId()
                        .getIndex());
        assertEquals(2, decoded.getLifecycleDeclaration().frameRoot().origin().getStart());
        assertEquals("frame", decoded.getSyntheticFunctions().get(0).origin().anchorCallableName());
        assertArrayEquals(asset.bytes(), decoded.getRomAssets().get(0).bytes());
        assertEquals("hello", decoded.getRomAssets().get(0).stringFields().get(0).text());
        assertTrue(decoded.getExecutableFunctions().get(0).semanticFacts().containsKey("missing"));
        assertNull(decoded.getExecutableFunctions().get(0).semanticFacts().get("missing"));
        assertEquals(
                facts.get("debugLocals"),
                decoded.getExecutableFunctions().get(0).semanticFacts().get("debugLocals"));
    }

    @Test
    void rejectsMissingPresenceMismatchAndUnknownNestedFields() throws Exception {
        var codec = new IRBackendProtobufCodec();
        var wire = codec.encode(fixture(), "core-v1");
        var envelope = IRBackendWire.Envelope.parseFrom(wire);
        assertThrows(IllegalArgumentException.class, () -> codec.decode(wire, "other-profile"));
        var noVersion =
                envelope.toBuilder()
                        .setCompatibility(envelope.getCompatibility().toBuilder().clearPbxVersion())
                        .build()
                        .toByteArray();
        assertThrows(IllegalArgumentException.class, () -> codec.decode(noVersion, "core-v1"));
        var changed =
                envelope.toBuilder()
                        .setCompatibility(
                                envelope.getCompatibility().toBuilder()
                                        .setIntrinsicsSha256(ByteString.copyFrom(new byte[32])))
                        .build()
                        .toByteArray();
        assertThrows(IllegalArgumentException.class, () -> codec.decode(changed, "core-v1"));
        var unknown =
                UnknownFieldSet.newBuilder()
                        .addField(777, UnknownFieldSet.Field.newBuilder().addVarint(1).build())
                        .build();
        var first = envelope.getBackend().getFunctions(0).toBuilder().mergeUnknownFields(unknown);
        var bad =
                envelope.toBuilder()
                        .setBackend(envelope.getBackend().toBuilder().setFunctions(0, first))
                        .build()
                        .toByteArray();
        assertThrows(IllegalArgumentException.class, () -> codec.decode(bad, "core-v1"));
    }
}
