package p.studio.compiler.backend.registry;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;
import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.identifiers.*;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

/** Neutral producer: no PBS type, spelling or collection binding reaches the backend. */
class IdentityHashingPipelineTestNativeIntegration {
    private static final TypeRef LONG = TypeRef.builtin(0x11),
            BOOL = TypeRef.builtin(0x13),
            OWNER = new TypeRef("neutral:object"),
            VIEW = new TypeRef("neutral:view");
    private final List<IRBackendExecutableFunction.Instruction> code = new ArrayList<>();

    private void emit(IRBackendExecutableFunction.InstructionKind op, String label, Integer index) {
        code.add(
                new IRBackendExecutableFunction.Instruction(
                        op, null, null, null, null, null, label, null, index, null, null));
    }

    private void typed(IRRegistryInstruction.Kind op, TypeRef left, TypeRef right, int field) {
        code.add(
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
                        new IRRegistryInstruction(op, left, right, null, field)));
    }

    @Test
    void completeTraitViewsAndConcreteAliasesUseBothTypedQueries() throws Exception {
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(LONG, null, new Builtin(0x11)),
                                new TypeDeclaration(BOOL, null, new Builtin(0x13)),
                                new TypeDeclaration(
                                        OWNER,
                                        "Object",
                                        new Struct(
                                                ReadOnlyList.from(new NamedType(LONG, "value")))),
                                new TypeDeclaration(VIEW, "View", new Trait(null))),
                        ReadOnlyList.from(
                                new Implementation("neutral:implementation", OWNER, VIEW, null)));
        typed(STRUCT_NEW, OWNER, null, 0);
        emit(SET_LOCAL, null, 0);
        emit(GET_LOCAL, null, 0);
        typed(REF_IDENTITY_HASH, OWNER, null, 0);
        emit(SET_LOCAL, null, 1);
        emit(GET_LOCAL, null, 0);
        emit(PUSH_I64, "42", null);
        typed(STRUCT_SET, OWNER, null, 0);
        emit(GET_LOCAL, null, 0);
        typed(REF_TO_TRAIT, OWNER, VIEW, 0);
        typed(REF_IDENTITY_HASH, VIEW, null, 0);
        emit(GET_LOCAL, null, 1);
        emit(EQ, null, null);
        emit(GET_LOCAL, null, 0);
        emit(GET_LOCAL, null, 0);
        typed(REF_TO_TRAIT, OWNER, VIEW, 0);
        typed(REF_IDENTITY_EQ, OWNER, VIEW, 0);
        emit(AND, null, null);
        emit(GET_LOCAL, null, 0);
        typed(STRUCT_NEW, OWNER, null, 0);
        typed(REF_IDENTITY_EQ, OWNER, OWNER, 0);
        emit(NOT, null, null);
        emit(AND, null, null);
        emit(RET, null, null);
        var f =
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
                        5,
                        ReadOnlyList.wrap(code),
                        null,
                        FunctionMetadata.ordinary(new Signature(null, ReadOnlyList.from(BOOL))));
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .entryPointCallableName("main")
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(f))
                        .build();
        var pbx = RustFixtureCompiler.compile(backend);
        var inspection = PbxInspector.inspect(pbx);
        var instructions = inspection.path("functions").get(0).path("instructions");
        var queries = new ArrayList<JsonNode>();
        for (var instruction : instructions)
            if (Set.of("RefIdentityHash", "RefIdentityEq")
                    .contains(instruction.path("opcode").asText())) queries.add(instruction);
        assertEquals(4, queries.size());
        assertEquals(
                List.of(6, 6, 10, 10),
                queries.stream().map(i -> 2 + i.path("immediate").size()).toList());
        assertEquals(
                List.of(1, 2, 3, 2), queries.stream().map(i -> i.path("pops").asInt()).toList());
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("common-identity.pbx"), pbx);
        int hashPc = queries.get(0).path("pc").asInt();
        int eqPc =
                queries.stream()
                        .filter(i -> i.path("opcode").asText().equals("RefIdentityEq"))
                        .findFirst()
                        .orElseThrow()
                        .path("pc")
                        .asInt();
        int boolId = -1;
        for (var type : inspection.path("types"))
            if (type.path("kind").asText().equals("Builtin(BuiltinId(19))"))
                boolId = type.path("id").asInt();
        assertTrue(boolId >= 0, "negative fixture must target bool");
        int codeOffset = RustFixtureCompiler.codeSectionOffset(pbx);
        for (var negative :
                new String[] {"bad-category", "bad-right", "dead-bad-category", "bad-typeid"}) {
            byte[] malformed = pbx.clone();
            var buffer = ByteBuffer.wrap(malformed).order(ByteOrder.LITTLE_ENDIAN);
            if (negative.equals("bad-right")) buffer.putInt(codeOffset + eqPc + 6, boolId);
            else
                buffer.putInt(codeOffset + hashPc + 2, negative.equals("bad-typeid") ? -1 : boolId);
            if (negative.startsWith("dead"))
                for (int offset = 0; offset < 6; offset += 2)
                    buffer.putShort(codeOffset + offset, (short) 1);
            // Runtime conformance asserts admission rejection for each deliberately malformed PBX.
            Files.write(directory.resolve("common-identity-" + negative + ".pbx"), malformed);
        }
    }

    @Test
    void neutralUnknownInputsKeepRuntimeValidationOfTheCompleteRightView() throws Exception {
        String executable = System.getProperty("prometeu.test.pbxFixtureExecutable", "");
        if (executable.isBlank())
            throw new IllegalStateException(
                    "Set -PpbxFixtureExecutable to the Rust synthetic PBX generator");
        var directory =
                Path.of(System.getProperty("pbs.registryConformanceDirectory")).toAbsolutePath();
        Files.createDirectories(directory);
        var process =
                new ProcessBuilder(executable, directory.toString())
                        .redirectErrorStream(true)
                        .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        for (var name :
                List.of(
                        "null-views",
                        "right-after-null",
                        "right-after-distinct",
                        "partial",
                        "truncated"))
            assertTrue(
                    Files.isRegularFile(directory.resolve("common-identity-" + name + ".pbx")),
                    name);
        // Runtime conformance individually checks admission, rejection, and execution of these
        // synthetic PBXs.
    }
}
