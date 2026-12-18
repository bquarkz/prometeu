package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectReference;

class KnownProjectsServiceTest {
    @TempDir Path tempDir;

    @Test
    void seedsRemembersAndForgetsWithoutDeletingProjects() throws Exception {
        final Path root = tempDir.resolve("projects");
        Files.createDirectories(root.resolve("alpha"));
        Files.writeString(
                root.resolve("alpha/prometeu.json"),
                """
                {"name":"Alpha","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        final ObjectMapper mapper = new ObjectMapper();
        final var catalog =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper));
        final var known = new KnownProjectsService(tempDir.resolve("known.txt"), catalog);

        final ProjectReference alpha = known.listKnownProjects().getFirst();
        known.forget(alpha);
        assertEquals(List.of(), known.listKnownProjects());
        known.remember(alpha);
        assertEquals(
                List.of("Alpha"),
                known.listKnownProjects().stream().map(ProjectReference::name).toList());
    }

    @Test
    void invalidKnownManifestDoesNotHideValidProjectsAndRemainsRegisteredForRepair()
            throws Exception {
        var root = tempDir.resolve("projects");
        var valid = Files.createDirectories(root.resolve("valid"));
        var legacy = Files.createDirectories(root.resolve("legacy"));
        var malformed = Files.createDirectories(root.resolve("malformed"));
        var missing = root.resolve("missing");
        String manifest =
                """
                {"name":"Valid","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """;
        Files.writeString(valid.resolve("prometeu.json"), manifest);
        Files.writeString(legacy.resolve("prometeu.json"), "{\"name\":\"Legacy\"}");
        Files.writeString(malformed.resolve("prometeu.json"), "{");
        var storage = tempDir.resolve("known.txt");
        Files.write(
                storage,
                List.of(
                        valid.toString(),
                        legacy.toString(),
                        malformed.toString(),
                        missing.toString()));
        var mapper = new ObjectMapper();
        var catalog =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper));
        var known = new KnownProjectsService(storage, catalog);

        assertEquals(
                List.of("Valid"),
                known.listKnownProjects().stream().map(ProjectReference::name).toList());
        assertEquals(
                List.of("Valid"),
                catalog.listProjects().stream().map(ProjectReference::name).toList());
        assertThrows(IllegalArgumentException.class, () -> catalog.openProject(legacy));
        var retained = Files.readAllLines(storage);
        assertTrue(retained.contains(legacy.toString()));
        assertTrue(retained.contains(malformed.toString()));
        assertEquals(3, retained.size());

        Files.writeString(legacy.resolve("prometeu.json"), manifest.replace("Valid", "Legacy"));
        assertEquals(
                List.of("Legacy", "Valid"),
                known.listKnownProjects().stream().map(ProjectReference::name).toList());
    }
}
