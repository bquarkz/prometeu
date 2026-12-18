package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.IntrinsicReference;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

/** Catalog PBX is exercised by the native conformance harness. */
class RuntimeCatalogPipelineTestNativeIntegration {
    private static final IRRegistry REGISTRY =
            new IRRegistry(
                    ReadOnlyList.from(
                            new TypeDeclaration(TypeRef.builtin(0x10), null, new Builtin(0x10)),
                            new TypeDeclaration(TypeRef.builtin(0x11), null, new Builtin(0x11)),
                            new TypeDeclaration(TypeRef.builtin(0x12), null, new Builtin(0x12)),
                            new TypeDeclaration(TypeRef.builtin(0x16), null, new Builtin(0x16)),
                            new TypeDeclaration(TypeRef.builtin(2), null, new Builtin(2))),
                    null);

    @Test
    void commonPipelinePreservesAliasedRandomMutationAndDiscardedResult() throws Exception {
        var source = new CommonInput();
        source.integer64(42);
        source.call("random.new", 1, 1);
        source.local(SET_LOCAL, 0);
        source.local(GET_LOCAL, 0);
        source.local(SET_LOCAL, 1);
        source.local(GET_LOCAL, 0);
        source.call("random.next", 1, 1);
        source.plain(POP);
        source.local(GET_LOCAL, 1);
        source.call("random.nextf", 1, 1);
        source.local(GET_LOCAL, 0);
        source.integer64(-7);
        source.integer64(-6);
        source.call("random.range", 3, 1);
        source.local(GET_LOCAL, 1);
        source.call("random.next", 1, 1);
        source.plain(HALT);
        byte[] pbx = RustFixtureCompiler.compile(source.backend());
        var image = PbxInspector.inspect(pbx);
        var trace = new ArrayList<Integer>();
        for (var instruction : image.path("functions").get(0).path("instructions")) {
            if (!instruction.path("opcode").asText().equals("Intrinsic")) continue;
            var imm = instruction.path("immediate");
            trace.add(
                    imm.get(0).asInt()
                            | imm.get(1).asInt() << 8
                            | imm.get(2).asInt() << 16
                            | imm.get(3).asInt() << 24);
        }
        assertEquals(
                List.of(0x3014, 0x4000, 0x4001, 0x4002, 0x3014, 0x3014, 0x4003, 0x4001), trace);
        var directory = directory();
        Files.createDirectories(directory);
        Files.write(directory.resolve("catalog-random.pbx"), pbx);
    }

    private static Path directory() {
        return Path.of(
                System.getProperty(
                        "pbs.registryConformanceDirectory", "build/registry-conformance"));
    }

    @Test
    void loweringRejectsRetiredNamesAndChangedReceiverAbi() {
        var retired = new CommonInput();
        retired.call("input.pad", 0, 1);
        retired.plain(HALT);
        assertThrows(
                IllegalStateException.class, () -> RustFixtureCompiler.compile(retired.backend()));
        var stale = new CommonInput();
        stale.integer32(0);
        stale.call("input.touch.x", 1, 1);
        stale.plain(HALT);
        assertThrows(
                IllegalStateException.class, () -> RustFixtureCompiler.compile(stale.backend()));
    }

    // Carrier, nullability and malformed instruction admission are independently
    // exercised in runtime builtin_contract, identity_hashing and numeric_contract.
    private static final class CommonInput {
        final List<IRBackendExecutableFunction.Instruction> instructions = new ArrayList<>();
        final List<IntrinsicReference> pool = new ArrayList<>();

        void plain(IRBackendExecutableFunction.InstructionKind kind) {
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(kind, "", null, null, Span.none()));
        }

        void integer32(int value) {
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            PUSH_I32,
                            null,
                            null,
                            null,
                            null,
                            null,
                            Integer.toString(value),
                            null,
                            null,
                            null,
                            Span.none()));
        }

        void integer64(int value) {
            integer32(value);
            call("math.i32.to_i64", 1, 1);
        }

        void local(IRBackendExecutableFunction.InstructionKind kind, int slot) {
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            kind, "", null, null, slot, null, Span.none()));
        }

        void call(String name, int arguments, int results) {
            var id = new IntrinsicId(pool.size());
            pool.add(new IntrinsicReference(name, 1));
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            CALL_INTRINSIC,
                            "",
                            null,
                            new IRBackendExecutableFunction.IntrinsicCallMetadata(name, 1, id),
                            arguments,
                            results,
                            Span.none()));
        }

        IRBackend backend() {
            return IRBackend.builder()
                    .entryPointModuleId(new ModuleId(0))
                    .registry(REGISTRY)
                    .intrinsicPool(ReadOnlyList.wrap(pool))
                    .executableFunctions(
                            ReadOnlyList.from(
                                    new IRBackendExecutableFunction(
                                            new FileId(0),
                                            new ModuleId(0),
                                            "main",
                                            new CallableId(0),
                                            0,
                                            0,
                                            0,
                                            2,
                                            0,
                                            8,
                                            ReadOnlyList.wrap(instructions),
                                            Span.none(),
                                            FunctionMetadata.empty())))
                    .build();
        }
    }
}
