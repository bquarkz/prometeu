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
import p.studio.utilities.structures.ReadOnlyList;

/** Catalog PBX is exercised by the native conformance harness. */
class RuntimeCatalogPipelineTest {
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
    void syntheticCatalogFixturesAreProducedForNativeAdmissionChecks() throws Exception {
        var executable = System.getProperty("prometeu.test.pbxFixtureExecutable");
        assertNotNull(executable, "Set -PpbxFixtureExecutable to the test fixture generator");
        var process =
                new ProcessBuilder(executable, directory().toAbsolutePath().toString())
                        .inheritIO()
                        .start();
        assertEquals(0, process.waitFor(), "synthetic PBX fixture generator");
    }

    private static Path directory() {
        return Path.of(
                System.getProperty(
                        "pbs.registryConformanceDirectory", "build/registry-conformance"));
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
