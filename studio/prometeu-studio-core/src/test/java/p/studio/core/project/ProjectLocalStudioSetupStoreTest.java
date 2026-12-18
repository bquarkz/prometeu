package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

final class ProjectLocalStudioSetupStoreTest {
    @TempDir Path tempDir;

    @Test
    void loadsDedicatedProjectSetupFile() throws Exception {
        final ProjectLocalStudioSetupStore service =
                new ProjectLocalStudioSetupStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.setupPath(project),
                """
                {
                  "prometeuRuntimePath": "/opt/prometeu/runtime",
                  "editorIndentation": {
                    "mode": "spaces",
                    "width": 2
                  }
                }
                """);

        assertEquals(
                new ProjectLocalStudioSetup(
                        "/opt/prometeu/runtime",
                        new ProjectLocalStudioSetup.EditorIndentationSetup("spaces", 2)),
                service.load(project));
    }

    @Test
    void missingDedicatedProjectSetupFileFallsBackToDefaults() {
        final ProjectLocalStudioSetupStore service =
                new ProjectLocalStudioSetupStore(new ObjectMapper());

        assertEquals(ProjectLocalStudioSetup.defaults(), service.load(project("main")));
    }

    @Test
    void malformedDedicatedProjectSetupFileFallsBackToDefaults() throws Exception {
        final ProjectLocalStudioSetupStore service =
                new ProjectLocalStudioSetupStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(ProjectStudioPaths.setupPath(project), "{ not valid json");

        assertEquals(ProjectLocalStudioSetup.defaults(), service.load(project));
    }

    @Test
    void saveWritesNormalizedDedicatedProjectSetupFile() throws Exception {
        final ProjectLocalStudioSetupStore service =
                new ProjectLocalStudioSetupStore(new ObjectMapper());
        final ProjectReference project = project("main");

        service.save(
                project,
                new ProjectLocalStudioSetup(
                        " /opt/prometeu/runtime ",
                        new ProjectLocalStudioSetup.EditorIndentationSetup("spaces", 8)));

        assertEquals(
                new ProjectLocalStudioSetup(
                        "/opt/prometeu/runtime",
                        new ProjectLocalStudioSetup.EditorIndentationSetup("spaces", 8)),
                service.load(project));
    }

    private ProjectReference project(final String name) {
        final Path projectRoot = tempDir.resolve(name);
        return new ProjectReference("Main", "1.0.0", "pbs", 1, ProjectTarget.Game, projectRoot);
    }

    @Test
    void legacyProjectAcpIsIgnoredWithoutLosingExecutionSettings() throws Exception {
        var mapper = new ObjectMapper();
        var service = new ProjectLocalStudioSetupStore(mapper);
        var project = project("acp");
        var value = new ProjectLocalStudioSetup("/runtime", null, null, "/save");
        service.save(project, value);
        var legacy = (ObjectNode) mapper.readTree(ProjectStudioPaths.setupPath(project).toFile());
        legacy.putObject("acp")
                .put("executable", "/obsolete/project-specific-npx")
                .putArray("arguments")
                .add("ignored");
        mapper.writeValue(ProjectStudioPaths.setupPath(project).toFile(), legacy);
        assertEquals(value, service.load(project));
        service.save(project, service.load(project));
        Assertions.assertFalse(
                mapper.readTree(ProjectStudioPaths.setupPath(project).toFile()).has("acp"));
    }

    @Test
    void explicitMediaSelectionIsLocalAndSurvivesSetupRoundTrip() {
        var service = new ProjectLocalStudioSetupStore(new ObjectMapper());
        var project = project("media");
        var setup = new ProjectLocalStudioSetup("/runtime", null, null, " ../shared/save.pmc ");
        service.save(project, setup);
        assertEquals(setup, service.load(project));
        assertEquals(
                project.rootPath().resolve("../shared/save.pmc").toAbsolutePath().normalize(),
                ProjectCartridgeConfiguration.selectedImage(project, service.load(project)));
        assertEquals(
                ProjectStudioPaths.studioRoot(project).resolve("memcard.pmc"),
                ProjectCartridgeConfiguration.selectedImage(
                        project, ProjectLocalStudioSetup.defaults()));
    }
}
