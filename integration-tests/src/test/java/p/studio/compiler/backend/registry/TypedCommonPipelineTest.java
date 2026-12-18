package p.studio.compiler.backend.registry;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.identifiers.*;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

class TypedCommonPipelineTest {
    private static IRBackendExecutableFunction.Instruction plain(
            IRBackendExecutableFunction.InstructionKind kind, String literal) {
        return new IRBackendExecutableFunction.Instruction(
                kind, null, null, null, null, null, literal, null, null, null, null);
    }

    private static IRBackendExecutableFunction.Instruction typed(IRRegistryInstruction operand) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.REGISTRY,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                operand);
    }

    @Test
    void syntheticFrontendClosureSurvivesNativeLoweringAndEmission() throws Exception {
        var integer = TypeRef.builtin(0x10);
        var fn = new TypeRef("synthetic:fn");
        var signature = new Signature(null, ReadOnlyList.from(integer));
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(integer, null, new Builtin(0x10)),
                                new TypeDeclaration(fn, null, new Fn(signature))),
                        null);
        var capture = new CallableId(71);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(91),
                        0,
                        0,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(
                                plain(IRBackendExecutableFunction.InstructionKind.PUSH_I32, "42"),
                                typed(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.MAKE_CLOSURE,
                                                fn,
                                                null,
                                                capture,
                                                0)),
                                typed(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.CALL_CLOSURE,
                                                fn,
                                                null,
                                                null,
                                                0)),
                                plain(IRBackendExecutableFunction.InstructionKind.POP, null),
                                plain(IRBackendExecutableFunction.InstructionKind.RET, null)),
                        null,
                        FunctionMetadata.empty());
        var body =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "captured",
                        capture,
                        0,
                        0,
                        0,
                        0,
                        1,
                        1,
                        ReadOnlyList.from(
                                typed(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.GET_CAPTURE,
                                                null,
                                                null,
                                                null,
                                                0)),
                                plain(IRBackendExecutableFunction.InstructionKind.RET, null)),
                        null,
                        new FunctionMetadata(signature, ReadOnlyList.from(integer), Role.NONE));
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(body, main))
                        .build();
        var module = RustFixtureCompiler.compile(backend);
        var decoded = PbxInspector.inspect(module);
        assertEquals(2, decoded.path("types").size());
        assertEquals(2, decoded.path("functions").size());
        assertEquals(1, decoded.path("functions").get(1).path("captureCount").asInt());
        assertEquals(1, decoded.path("functions").get(1).path("resultTypes").size());
        assertArrayEquals(module, RustFixtureCompiler.compile(backend));
        Files.createDirectories(Path.of(System.getProperty("pbs.registryConformanceDirectory")));
        Files.write(
                Path.of(
                        System.getProperty("pbs.registryConformanceDirectory"),
                        "common-pipeline.pbx"),
                module);
    }
}
