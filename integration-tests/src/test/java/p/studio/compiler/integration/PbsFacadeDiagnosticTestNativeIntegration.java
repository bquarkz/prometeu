package p.studio.compiler.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Exact source fixtures from AGD-0113: this qualifies diagnostics, not the PBS fix. */
@org.junit.jupiter.api.Tag("integration")
class PbsFacadeDiagnosticTestNativeIntegration {
    @TempDir Path root;


    @Test
    void materializedControlMustStillCompileThroughPublicFacade() throws Exception {
        var project = writeProject("F1-local");
        var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, project.toString()));
        var result = p.studio.test.RustBackendPipeline.create().compile(ctx, LogAggregator.empty());
        assertNotNull(result.bytecodeBytes());
        assertTrue(result.diagnostics().stream().noneMatch(issue -> issue.isError()));
    }

    private Path writeProject(String id) throws Exception {
        var project = root.resolve(id);
        for (var relative : id.equals("F3-file-private") ? List.of("prometeu.json", "src/mod.barrel", "src/main.pbs", "src/helpers.pbs") : List.of("prometeu.json", "src/mod.barrel", "src/main.pbs")) {
            var file = project.resolve(relative);
            Files.createDirectories(file.getParent());
            try (var source = getClass().getResourceAsStream("/production-diagnostics/" + id + "/" + relative)) {
                assertNotNull(source);
                Files.copy(source, file);
            }
        }
        return project;
    }
}
