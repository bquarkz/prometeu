package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.utilities.logs.LogAggregator;

class RustBackendPipelineStageTest {
    @TempDir Path temp;

    private BuilderPipelineContext context() {
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend = IRBackendProtobufCodecTest.fixture();
        return ctx;
    }

    @Test
    void missingCompilerFailsWithoutFallback() {
        var ctx = context();
        var issues =
                new RustBackendPipelineStage(temp.resolve("missing"))
                        .run(ctx, LogAggregator.with(s -> {}));
        assertTrue(issues.hasErrors());
        assertEquals(
                "RUST_BACKEND_EXECUTABLE_MISSING",
                issues.asCollection().iterator().next().getCode());
        assertNull(ctx.bytecodeBytes);
    }

    @Test
    void missingGraphFailsWithoutPublishingOutput() {
        var ctx = context();
        ctx.irBackend = null;
        var issues =
                new RustBackendPipelineStage(temp.resolve("missing"))
                        .run(ctx, LogAggregator.with(s -> {}));
        assertTrue(issues.hasErrors());
        assertEquals(
                "MARSHAL_FORMAT_STAGE_INPUT_MISSING",
                issues.asCollection().iterator().next().getCode());
        assertNull(ctx.bytecodeBytes);
    }

    @Test
    void structuredDiagnosticPreservesNullsAndSource() throws Exception {
        var executable = temp.resolve("compiler");
        Files.writeString(
                executable,
                "#!/bin/sh\necho '{\"version\":1,\"code\":\"TEST\",\"message\":\"bad\",\"path\":\"graph\",\"diagnostic\":{\"attribution\":\"source\",\"span\":{\"file_id\":0,\"start\":1,\"end\":2},\"pc\":null,\"semantic_facts\":[]}}' >&2\nexit 4\n");
        assertTrue(executable.toFile().setExecutable(true));
        var issues =
                new RustBackendPipelineStage(executable)
                        .run(context(), LogAggregator.with(s -> {}));
        var issue = issues.asCollection().iterator().next();
        assertEquals("TEST", issue.getCode());
        assertEquals(1, issue.getStart());
        var diagnostic = (Map<?, ?>) issue.getContext().enrichment().get("rustDiagnostic");
        assertTrue(diagnostic.containsKey("pc"));
        assertNull(diagnostic.get("pc"));
    }

    @Test
    void unknownLoweredInstructionDistinguishesMissingSpanFromUncertainDiagnostics()
            throws Exception {
        var executable = temp.resolve("compiler-diagnostics");
        var cases =
                new String[][] {
                    {
                        "\"attribution\":\"unknown\",\"span\":null,\"pc\":4,\"function_index\":2",
                        "no-source-span"
                    },
                    {"\"attribution\":\"unknown\",\"pc\":4,\"function_index\":2", "unknown"},
                    {
                        "\"attribution\":\"unknown\",\"span\":{},\"pc\":4,\"function_index\":2",
                        "unknown"
                    },
                    {
                        "\"attribution\":\"unknown\",\"span\":null,\"pc\":null,\"function_index\":2",
                        "unknown"
                    },
                    {
                        "\"attribution\":\"unknown\",\"span\":null,\"pc\":4,\"function_index\":-1",
                        "unknown"
                    },
                    {"\"span\":null,\"pc\":4,\"function_index\":2", "unknown"},
                    {
                        "\"attribution\":\"generated\",\"span\":null,\"pc\":4,\"function_index\":2",
                        "generated-without-anchor"
                    }
                };
        for (var testCase : cases) {
            var json =
                    "{\"version\":1,\"code\":\"TEST\",\"message\":\"bad\",\"diagnostic\":{"
                            + testCase[0]
                            + ",\"related_function_span\":{\"file_id\":0,\"start\":1,\"end\":8}}}";
            Files.writeString(executable, "#!/bin/sh\necho '" + json + "' >&2\nexit 4\n");
            assertTrue(executable.toFile().setExecutable(true));
            var issue =
                    new RustBackendPipelineStage(executable)
                            .run(context(), LogAggregator.with(s -> {}))
                            .asCollection()
                            .iterator()
                            .next();
            assertEquals(
                    testCase[1], issue.getContext().attribution().absenceReason(), testCase[0]);
            assertNull(issue.getSourceSpan());
            assertEquals(1, issue.getRelated().size());
            if (testCase[0].contains("\"pc\":4") && testCase[0].contains("\"function_index\":2"))
                assertNotNull(issue.getContext().verification());
        }
    }

    @Test
    void inheritedStderrCannotBlockBuildOrPublishOutput() throws Exception {
        var executable = temp.resolve("compiler-with-child");
        Files.writeString(executable, "#!/bin/sh\nsleep 10 >&2 &\nexit 0\n");
        assertTrue(executable.toFile().setExecutable(true));
        var ctx = context();
        var started = System.nanoTime();
        var issues = new RustBackendPipelineStage(executable).run(ctx, LogAggregator.with(s -> {}));
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 5);
        assertTrue(issues.hasErrors());
        assertNull(ctx.bytecodeBytes);
    }

    @Test
    void successfulCompilerPublishesOutput() throws Exception {
        var executable = temp.resolve("compiler-success");
        Files.writeString(
                executable,
                "#!/bin/sh\n[ \"$1\" = compile ] && [ \"$2\" = --input ] && [ -s \"$3\" ] && [ \"$4\" = --output ] && [ \"$6\" = --profile ] && [ \"$7\" = core-v1 ] || exit 2\nprintf PBX > \"$5\"\n");
        assertTrue(executable.toFile().setExecutable(true));
        var ctx = context();
        var issues = new RustBackendPipelineStage(executable).run(ctx, LogAggregator.with(s -> {}));
        assertFalse(issues.hasErrors());
        assertArrayEquals(new byte[] {'P', 'B', 'X'}, ctx.bytecodeBytes);
    }

    @Test
    void malformedDiagnosticAndMissingOutputFailWithoutFallback() throws Exception {
        var executable = temp.resolve("compiler-bad");
        Files.writeString(executable, "#!/bin/sh\necho invalid >&2\nexit 4\n");
        assertTrue(executable.toFile().setExecutable(true));
        var ctx = context();
        var issues = new RustBackendPipelineStage(executable).run(ctx, LogAggregator.with(s -> {}));
        assertTrue(issues.hasErrors());
        assertEquals(
                "RUST_BACKEND_OPERATION_FAILURE",
                issues.asCollection().iterator().next().getCode());
        assertNull(ctx.bytecodeBytes);
        Files.writeString(executable, "#!/bin/sh\nexit 0\n");
        ctx = context();
        issues = new RustBackendPipelineStage(executable).run(ctx, LogAggregator.with(s -> {}));
        assertTrue(issues.hasErrors());
        assertEquals(
                "RUST_BACKEND_OPERATION_FAILURE",
                issues.asCollection().iterator().next().getCode());
        assertNull(ctx.bytecodeBytes);
    }
}
