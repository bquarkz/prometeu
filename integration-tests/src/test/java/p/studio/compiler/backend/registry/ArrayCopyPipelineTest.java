package p.studio.compiler.backend.registry;

import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;
import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;

import java.nio.file.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.identifiers.*;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

/** Neutral frontend fixtures with independent runtime cost/fault/storage oracles. */
class ArrayCopyPipelineTest {
    @Test
    void completeGroupsEmptyRangesOverlapAndFaultsUseNativeProducer() throws Exception {
        for (String name :
                new String[] {
                    "scalar",
                    "vec2",
                    "string",
                    "zero",
                    "bad-range",
                    "bad-empty-range",
                    "null-source",
                    "null-zero",
                    "negative-count",
                    "huge-count",
                    "fault-order"
                }) generate(name);
    }

    private static void generate(String name) throws Exception {
        int builtin = name.equals("vec2") ? 2 : name.equals("string") ? 0x14 : 0x10;
        var element = TypeRef.builtin(builtin);
        var array = new TypeRef("copy:array");
        var holder = new TypeRef("copy:holder");
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(element, null, new Builtin(builtin)),
                                new TypeDeclaration(array, "CopyArray", new Array(element)),
                                new TypeDeclaration(
                                        holder,
                                        "CopyHolder",
                                        new Struct(
                                                ReadOnlyList.from(new NamedType(array, "empty"))))),
                        null);
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        class Emit {
            void plain(IRBackendExecutableFunction.InstructionKind kind, String value) {
                code.add(
                        new IRBackendExecutableFunction.Instruction(
                                kind, null, null, null, null, null, value, null, null, null, null));
            }

            void number(long value) {
                plain(PUSH_I64, Long.toString(value));
            }

            void local(IRBackendExecutableFunction.InstructionKind kind) {
                code.add(
                        new IRBackendExecutableFunction.Instruction(
                                kind, null, null, null, null, null, null, null, 0, null, null));
            }

            void typed(IRRegistryInstruction.Kind kind, TypeRef type) {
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
                                new IRRegistryInstruction(kind, type, null, null, 0)));
            }
        }
        var emit = new Emit();
        emit.number(12);
        emit.typed(ARRAY_NEW, array);
        emit.local(SET_LOCAL);
        for (int i = 0; i < 12; i++) {
            emit.local(GET_LOCAL);
            emit.number(i);
            if (builtin == 2) {
                emit.plain(PUSH_F64, Double.toString(i + 1));
                emit.plain(PUSH_F64, Double.toString(-i - 1));
            } else if (builtin == 0x14) emit.plain(PUSH_CONST, "slot-" + i + "-Δ");
            else emit.plain(PUSH_I32, Integer.toString(i + 1));
            emit.typed(ARRAY_SET, array);
        }
        if (name.startsWith("null-") || name.equals("fault-order")) {
            emit.typed(STRUCT_NEW, holder);
            emit.typed(STRUCT_GET, holder);
        } else emit.local(GET_LOCAL);
        emit.number(
                name.equals("bad-range")
                        ? 3
                        : name.equals("bad-empty-range") ? 13 : name.equals("zero") ? 12 : 0);
        emit.local(GET_LOCAL);
        emit.number(name.equals("zero") || name.equals("bad-empty-range") ? 12 : 2);
        emit.number(
                name.equals("zero") || name.equals("null-zero") || name.equals("bad-empty-range")
                        ? 0
                        : name.equals("negative-count") || name.equals("fault-order")
                                ? -1
                                : name.equals("huge-count") ? 4294967296L : 10);
        emit.typed(ARRAY_COPY, array);
        emit.plain(HALT, null);
        var function =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        1,
                        0,
                        5,
                        ReadOnlyList.wrap(code),
                        null,
                        FunctionMetadata.empty());
        var backend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .entryPointCallableName("main")
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(function))
                        .build();
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(
                directory.resolve("common-copy-" + name + ".pbx"),
                RustFixtureCompiler.compile(backend));
    }
}
