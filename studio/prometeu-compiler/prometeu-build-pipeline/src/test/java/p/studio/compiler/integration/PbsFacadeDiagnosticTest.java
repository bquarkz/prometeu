package p.studio.compiler.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

/** Exact source fixtures from AGD-0113: this qualifies diagnostics, not the PBS fix. */
class PbsFacadeDiagnosticTest {
    @TempDir Path root;

    @Test
    void realPbsRejectionMustKeepStructuredSourceAndNoFalseSuccess() throws Exception {
        var project = writeProject("F3-file-private");
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, project.toString()));
        var logs = new ArrayList<String>();
        var failure =
                assertThrows(
                        BuildException.class,
                        () ->
                                BuilderPipelineService.INSTANCE
                                        .withBackend((context, backendLogs) -> {
                                            throw new AssertionError("backend must not run");
                                        })
                                        .compile(ctx, LogAggregator.with(logs::add)));
        assertTrue(failure.hasDiagnosticPayload());
        var issue =
                failure.getDiagnostics().stream()
                        .filter(item -> "E_SEM_APPLY_NON_CALLABLE_TARGET".equals(item.getCode()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(FailureKind.PROGRAM_REJECTION, issue.getContext().failureKind());
        assertEquals("FrontendPhasePipelineStage", failure.getFailedStage());
        assertNotNull(issue.getStart());
        assertTrue(issue.getEnd() > issue.getStart());
        assertEquals(
                project.resolve("src/main.pbs").toRealPath().toString(),
                failure.getSourceReferences().get(issue.getFileId()).canonicalPath());
        assertNull(issue.getPc());
        assertTrue(
                logs.stream()
                        .noneMatch(line ->
                                line.contains("builder pipeline")
                                        && line.contains("completed successfully")));
        assertTrue(
                logs.stream()
                        .noneMatch(line -> line.contains("Frontend phase completed successfully")));
    }

    private Path writeProject(String id) throws Exception {
        var project = root.resolve(id);
        for (var relative :
                id.equals("F3-file-private")
                        ? List.of(
                                "prometeu.json",
                                "src/mod.barrel",
                                "src/main.pbs",
                                "src/helpers.pbs")
                        : List.of("prometeu.json", "src/mod.barrel", "src/main.pbs")) {
            var file = project.resolve(relative);
            Files.createDirectories(file.getParent());
            try (var source =
                    getClass()
                            .getResourceAsStream(
                                    "/production-diagnostics/" + id + "/" + relative)) {
                assertNotNull(source);
                Files.copy(source, file);
            }
        }
        return project;
    }
}
