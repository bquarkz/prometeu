package p.studio.compiler.backend;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.structures.ReadOnlyList;

import static org.junit.jupiter.api.Assertions.*;

/** Determinism of the current native backend; historical Java snapshots remain reference inputs. */
class GoldenArtifactsTest {
    @Test
    void nativeArtifactsRemainDeterministic() throws Exception {
        var main = new IRBackendExecutableFunction(new FileId(1), new ModuleId(0), "main", new CallableId(0),
                0, 0, 0, 0, 0, 0,
                ReadOnlyList.from(new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.HALT, "", null, null, null)), null);
        var graph = IRBackend.builder().entryPointModuleId(new ModuleId(0))
                .entryPointCallableName("main").executableFunctions(ReadOnlyList.from(main)).build();
        var first = RustFixtureCompiler.compile(graph);
        assertArrayEquals(first, RustFixtureCompiler.compile(graph));
        assertEquals(1, PbxInspector.inspect(first).path("functions").size());
    }
}
