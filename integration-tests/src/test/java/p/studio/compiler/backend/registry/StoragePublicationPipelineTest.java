package p.studio.compiler.backend.registry;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;
import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;

import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

/** A synthetic frontend qualifies generic storage without a language dependency. */
class StoragePublicationPipelineTest {
    private static final TypeRef INTEGER = TypeRef.builtin(0x10),
            LONG = TypeRef.builtin(0x11),
            BUFFER = new TypeRef("synthetic:buffer"),
            OWNER = new TypeRef("synthetic:state");
    private final ArrayList<IRBackendExecutableFunction.Instruction> instructions =
            new ArrayList<>();

    private void literal(IRBackendExecutableFunction.InstructionKind kind, String value) {
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        kind, null, null, null, null, null, value, null, null, null, null));
    }

    private void local(IRBackendExecutableFunction.InstructionKind kind, int index) {
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        kind, null, null, null, null, null, null, null, index, null, null));
    }

    private void typed(IRRegistryInstruction.Kind kind, TypeRef type, int member) {
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        REGISTRY,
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
                        new IRRegistryInstruction(kind, type, null, null, member)));
    }

    private void number(long value) {
        literal(PUSH_I64, Long.toString(value));
    }

    @Test
    void ordinaryFieldStoresUseNativeProducer() throws Exception {
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(INTEGER, null, new Builtin(0x10)),
                                new TypeDeclaration(LONG, null, new Builtin(0x11)),
                                new TypeDeclaration(
                                        OWNER,
                                        "State",
                                        new Struct(
                                                ReadOnlyList.from(
                                                        new NamedType(LONG, "generation"),
                                                        new NamedType(INTEGER, "answer"))))),
                        null);
        typed(STRUCT_NEW, OWNER, 0);
        local(SET_LOCAL, 0);
        typed(STRUCT_NEW, OWNER, 0);
        local(SET_LOCAL, 1);
        local(GET_LOCAL, 0);
        number(7);
        typed(STRUCT_SET, OWNER, 0);
        local(GET_LOCAL, 0);
        literal(PUSH_I32, "20");
        typed(STRUCT_SET, OWNER, 1);
        local(GET_LOCAL, 1);
        number(9);
        typed(STRUCT_SET, OWNER, 0);
        local(GET_LOCAL, 1);
        literal(PUSH_I32, "42");
        typed(STRUCT_SET, OWNER, 1);
        local(GET_LOCAL, 1);
        typed(STRUCT_GET, OWNER, 1);
        literal(RET, null);
        var function =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        2,
                        1,
                        6,
                        ReadOnlyList.wrap(instructions),
                        null,
                        new FunctionMetadata(
                                new Signature(null, ReadOnlyList.from(INTEGER)), null, Role.NONE));
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .entryPointCallableName("main")
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(function))
                        .build();
        var pbx = RustFixtureCompiler.compile(backend);
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("common-fields.pbx"), pbx);
    }

    @Test
    void terminalFailureKeepsEarlierStoresAndSourceSpan() throws Exception {
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(INTEGER, null, new Builtin(0x10)),
                                new TypeDeclaration(LONG, null, new Builtin(0x11)),
                                new TypeDeclaration(
                                        OWNER,
                                        "State",
                                        new Struct(
                                                ReadOnlyList.from(
                                                        new NamedType(LONG, "generation"),
                                                        new NamedType(INTEGER, "answer"))))),
                        null);
        typed(STRUCT_NEW, OWNER, 0);
        local(SET_LOCAL, 0);
        local(GET_LOCAL, 0);
        literal(PUSH_I32, "20");
        typed(STRUCT_SET, OWNER, 1);
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        TRAP, "", null, null, new Span(new FileId(0), 12, 18)));
        var function =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        18,
                        0,
                        1,
                        1,
                        2,
                        ReadOnlyList.wrap(instructions),
                        null,
                        new FunctionMetadata(
                                new Signature(null, ReadOnlyList.from(INTEGER)), null, Role.NONE));
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .entryPointCallableName("main")
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(function))
                        .build();
        var pbx = RustFixtureCompiler.compile(backend);
        var inspected = PbxInspector.inspect(pbx);
        var operations = inspected.path("functions").get(0).path("instructions");
        assertEquals("Trap", operations.get(operations.size() - 1).path("opcode").asText());
        boolean span = false;
        for (var entry : inspected.path("debug").path("pc_to_span"))
            if (entry.get(1).path("start").asInt() == 12 && entry.get(1).path("end").asInt() == 18)
                span = true;
        assertTrue(span, "trap source span must survive native emission");
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("common-partial-fault.pbx"), pbx);
    }

    @Test
    void typedCopyAndOrdinaryStoresSurviveNativeProducer() throws Exception {
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(INTEGER, null, new Builtin(0x10)),
                                new TypeDeclaration(LONG, null, new Builtin(0x11)),
                                new TypeDeclaration(BUFFER, "Buffer", new Array(INTEGER)),
                                new TypeDeclaration(
                                        OWNER,
                                        "State",
                                        new Struct(
                                                ReadOnlyList.from(
                                                        new NamedType(LONG, "generation"),
                                                        new NamedType(INTEGER, "answer"))))),
                        null);
        number(3);
        typed(ARRAY_NEW, BUFFER, 0);
        local(SET_LOCAL, 0);
        typed(STRUCT_NEW, OWNER, 0);
        local(SET_LOCAL, 1);
        for (int i = 0; i < 2; i++) {
            local(GET_LOCAL, 0);
            number(i);
            literal(PUSH_I32, Integer.toString((i + 1) * 10));
            typed(ARRAY_SET, BUFFER, 0);
        }
        local(GET_LOCAL, 0);
        number(0);
        local(GET_LOCAL, 0);
        number(1);
        number(2);
        typed(ARRAY_COPY, BUFFER, 0);
        local(GET_LOCAL, 0);
        number(1);
        local(GET_LOCAL, 0);
        number(0);
        number(2);
        typed(ARRAY_COPY, BUFFER, 0);
        local(GET_LOCAL, 0);
        number(2);
        literal(PUSH_I32, "7");
        typed(ARRAY_SET, BUFFER, 0);
        local(GET_LOCAL, 1);
        number(9);
        typed(STRUCT_SET, OWNER, 0);
        local(GET_LOCAL, 1);
        literal(PUSH_I32, "42");
        typed(STRUCT_SET, OWNER, 1);
        local(GET_LOCAL, 1);
        typed(STRUCT_GET, OWNER, 1);
        literal(RET, null);
        var function =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        2,
                        1,
                        11,
                        ReadOnlyList.wrap(instructions),
                        null,
                        new FunctionMetadata(
                                new Signature(null, ReadOnlyList.from(INTEGER)), null, Role.NONE));
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .entryPointCallableName("main")
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(function))
                        .build();
        var pbx = RustFixtureCompiler.compile(backend);
        var operations = PbxInspector.inspect(pbx).path("functions").get(0).path("instructions");
        boolean copy = false;
        for (var instruction : operations) {
            assertFalse(
                    Set.of(0xa7, 0xa8, 0xaa, 0xab)
                            .contains(instruction.path("opcodeValue").asInt()));
            if (instruction.path("opcode").asText().equals("ArrayCopy")) {
                assertEquals(4, instruction.path("immediate").size());
                copy = true;
            }
        }
        assertTrue(copy, "ARRAY_COPY must be present");
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("common-storage.pbx"), pbx);
        for (int opcode : new int[] {0xa7, 0xa8, 0xaa, 0xab})
            assertFalse(
                    Arrays.stream(IRRegistryInstruction.Kind.values())
                            .anyMatch(k -> k.opcode() == opcode));
    }
}
