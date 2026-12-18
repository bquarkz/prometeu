package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

class ProjectCatalogServiceTest {
    @TempDir Path tempDir;

    @Test
    void exposesExistingProjectsDirectoryWithoutChangingConfiguredRoot() {
        final ProjectCatalogService service = service(tempDir.resolve("child/.."));

        assertEquals(
                tempDir.toAbsolutePath().normalize(), service.existingProjectsRoot().orElseThrow());
        assertEquals(service.projectsRoot(), service.existingProjectsRoot().orElseThrow());
    }

    @Test
    void doesNotCreateMissingProjectsRootForDirectorySelection() {
        final Path missing = tempDir.resolve("missing");
        final ProjectCatalogService service = service(missing);

        assertTrue(service.existingProjectsRoot().isEmpty());
        assertEquals(missing.toAbsolutePath().normalize(), service.projectsRoot());
        assertFalse(Files.exists(missing));
    }

    @Test
    void doesNotOfferRegularFileAsProjectsDirectory() throws Exception {
        final Path file = Files.writeString(tempDir.resolve("projects"), "not a directory");

        assertTrue(service(file).existingProjectsRoot().isEmpty());
        assertEquals("not a directory", Files.readString(file));
    }

    @Test
    void createsAndReopensAProjectWithLocalSetup() throws Exception {
        final ProjectCatalogService service = service(tempDir);
        final ProjectReference project =
                service.createProject(
                        new ProjectCreationRequest(
                                "Core Project",
                                tempDir,
                                "pbs",
                                7,
                                ProjectTarget.Game,
                                "code",
                                8,
                                "/runtime"));

        assertEquals("Core Project", project.name());
        assertEquals(ProjectTarget.Game, project.target());
        assertTrue(Files.isDirectory(project.rootPath().resolve("code")));
        assertTrue(Files.isRegularFile(project.rootPath().resolve(".studio/setup.json")));
        assertTrue(
                Files.readString(project.rootPath().resolve(".gitignore"))
                        .lines()
                        .anyMatch("build/"::equals));
        var coverPath = project.rootPath().resolve("cartridge/cover.png");
        assertFalse(Files.exists(coverPath));
        assertEquals(project, service.openProject(project.rootPath()));
    }

    @Test
    void listsOnlyDirectoriesWithValidProjectManifests() throws Exception {
        Files.createDirectories(tempDir.resolve("alpha"));
        Files.createDirectories(tempDir.resolve("scratch"));
        Files.writeString(
                tempDir.resolve("alpha/prometeu.json"),
                """
                {"manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","name":"Alpha","version":"1","language":"pbs","stdlib":"1","target":"Game"}
                """);

        assertEquals(
                List.of("Alpha"),
                service(tempDir).listProjects().stream().map(ProjectReference::name).toList());
    }

    @Test
    void identitySurvivesEditsCopyAndReopenAndPhraseIsNotPersisted() throws Exception {
        var service = service(tempDir);
        var phrase = "  Olá 🎮  ";
        var first =
                service.createProject(
                        new ProjectCreationRequest(
                                "First",
                                tempDir,
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null,
                                phrase));
        var expected =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(phrase.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, first.identitySha256());
        assertEquals(4, UUID.fromString(first.appId()).version());
        assertEquals(2, UUID.fromString(first.appId()).variant());
        var mapper = new ObjectMapper();
        var path = first.rootPath().resolve("prometeu.json");
        var manifest = (ObjectNode) mapper.readTree(path.toFile());
        assertEquals(2, manifest.path("manifest_version").intValue());
        assertFalse(Files.readString(path).contains(phrase));
        manifest.put("name", "Renamed").put("version", "9");
        mapper.writeValue(path.toFile(), manifest);
        Files.writeString(first.rootPath().resolve("src/main.pbs"), "edited");
        Files.writeString(first.rootPath().resolve("assets/new.txt"), "asset");
        var reopened = service.openProject(first.rootPath());
        assertEquals(first.appId(), reopened.appId());
        assertEquals(expected, reopened.identitySha256());
        var copy = Files.createDirectory(tempDir.resolve("copy"));
        try (var files = Files.walk(first.rootPath())) {
            for (var source : files.toList()) {
                var destination = copy.resolve(first.rootPath().relativize(source));
                if (Files.isDirectory(source)) Files.createDirectories(destination);
                else Files.copy(source, destination);
            }
        }
        assertEquals(first.appId(), service.openProject(copy).appId());
        assertEquals(expected, service.openProject(copy).identitySha256());
        var second =
                service.createProject(
                        new ProjectCreationRequest(
                                "Second", tempDir, "pbs", 1, ProjectTarget.Game, "src", 4, null));
        assertFalse(first.appId().equals(second.appId()));
        assertEquals(second, service.openProject(second.rootPath()));
        assertEquals(64, second.identitySha256().length());
    }

    private ProjectCatalogService service(Path root) {
        final ObjectMapper mapper = new ObjectMapper();
        return new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper));
    }
}
