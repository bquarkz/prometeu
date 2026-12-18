package p.studio.compiler.workspaces.stages;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.utilities.logs.LogAggregator;

class WriteBytecodeArtifactPipelineStageTest {

    @TempDir Path tempDir;

    @Test
    void ioFailureMustBeInfrastructureWithStructuredOutputPath() throws Exception {
        var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.rootProjectPathCanon = tempDir;
        ctx.bytecodeBytes = new byte[] {1};
        Files.writeString(tempDir.resolve("build"), "blocks output directory");
        var issues = new WriteBytecodeArtifactPipelineStage().run(ctx, LogAggregator.empty());
        var issue = issues.asCollection().iterator().next();
        assertEquals("MARSHAL_ARTIFACT_WRITE_FAILED", issue.getCode());
        assertEquals(FailureKind.INFRASTRUCTURE_FAILURE, issue.getContext().failureKind());
        assertEquals(
                tempDir.resolve("build/program.pbx").toString(),
                issue.getContext().parameters().get("outputPath"));
        assertNull(ctx.bytecodeArtifactPath);
    }

    @Test
    void runMustFailWhenRootProjectPathIsMissing() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.bytecodeBytes = new byte[] {0x01};

        final var issues = new WriteBytecodeArtifactPipelineStage().run(ctx, LogAggregator.empty());
        final var firstIssue = issues.asCollection().iterator().next();

        assertTrue(issues.hasErrors());
        assertEquals("BACKEND_WRITE_ARTIFACT", firstIssue.getPhase());
        assertEquals("MARSHAL_FORMAT_STAGE_INPUT_MISSING", firstIssue.getCode());
    }

    @Test
    void runMustFailWhenBytecodeInputIsMissing() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.rootProjectPathCanon = tempDir;

        final var issues = new WriteBytecodeArtifactPipelineStage().run(ctx, LogAggregator.empty());
        final var firstIssue = issues.asCollection().iterator().next();

        assertTrue(issues.hasErrors());
        assertEquals("BACKEND_WRITE_ARTIFACT", firstIssue.getPhase());
        assertEquals("MARSHAL_FORMAT_STAGE_INPUT_MISSING", firstIssue.getCode());
    }

    @Test
    void runMustWriteBuildProgramPbxFromByteArray() throws Exception {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.rootProjectPathCanon = tempDir;
        ctx.bytecodeBytes = new byte[] {0x50, 0x42, 0x58, 0x00};

        final var issues = new WriteBytecodeArtifactPipelineStage().run(ctx, LogAggregator.empty());
        final var outputPath = tempDir.resolve("build").resolve("program.pbx");

        assertFalse(issues.hasErrors());
        assertTrue(Files.exists(outputPath));
        assertArrayEquals(ctx.bytecodeBytes, Files.readAllBytes(outputPath));
        assertEquals(outputPath, ctx.bytecodeArtifactPath);
    }

    @Test
    void runMustRejectMissingByteArray() throws Exception {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.rootProjectPathCanon = tempDir;

        final var issues = new WriteBytecodeArtifactPipelineStage().run(ctx, LogAggregator.empty());
        assertTrue(issues.hasErrors());
        assertEquals(
                "MARSHAL_FORMAT_STAGE_INPUT_MISSING",
                issues.asCollection().iterator().next().getCode());
        assertNull(ctx.bytecodeArtifactPath);
    }
}
