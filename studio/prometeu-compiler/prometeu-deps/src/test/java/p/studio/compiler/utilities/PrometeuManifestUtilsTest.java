package p.studio.compiler.utilities;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.BuildingIssueSink;

class PrometeuManifestUtilsTest {

    @TempDir Path tempDir;

    @Test
    void testTargetsAreVersionedStrictAndPreserveMachineAndApplicationIdentity() throws Exception {
        String target =
                """
                {"id":"life","entrypoint":"tests/life/main.pbs","sourceRoots":["src","tests/life"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["health"],"logTag":41000}
                """;
        String prefix =
                "{\"name\":\"fixture\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"app_id\":123,\"dependencies\":[],\"testTargets\":{\"schemaVersion\":1,\"targets\":[";
        var path = writeManifest(prefix + target + "]}}");
        var issues = BuildingIssueSink.empty();
        var manifest = PrometeuManifestUtils.buildManifest(tempDir, path, issues).orElseThrow();
        assertEquals("12345678-1234-4234-8234-1234deadbeef", manifest.appId());
        assertEquals(AppMode.Game, manifest.target());
        assertEquals(
                "tests/life/main.pbs",
                manifest.testTargets().find("life").orElseThrow().entrypoint());
        for (var invalid :
                List.of(
                        target.replace("41000", "1.5"),
                        target.replace("41000", "\"41000\""),
                        target.replace("\"life\"", "\"production\""),
                        target.replace("tests/life/main.pbs", "../main.pbs"))) {
            path = writeManifest(prefix + invalid + "]}}");
            issues = BuildingIssueSink.empty();
            assertTrue(PrometeuManifestUtils.buildManifest(tempDir, path, issues).isEmpty());
            assertTrue(
                    issues.asCollection().stream()
                            .anyMatch(i -> "TEST_TARGETS_INVALID".equals(i.getCode())));
        }
        path = writeManifest(prefix + target + "," + target + "]}}");
        issues = BuildingIssueSink.empty();
        assertTrue(PrometeuManifestUtils.buildManifest(tempDir, path, issues).isEmpty());
    }

    @Test
    void buildManifestParsesStdlib() throws IOException {
        final var manifestPath =
                writeManifest(
                        """
                        {
                          "name": "main",
                          "version": "1.0.0",
                          "language": "pbs",
                          "stdlib": "1",
                          "target": "Game",
                          "dependencies": []
                        }
                        """);

        final var issues = BuildingIssueSink.empty();
        final var manifest = PrometeuManifestUtils.buildManifest(tempDir, manifestPath, issues);

        assertTrue(manifest.isPresent());
        assertFalse(issues.hasErrors());
        assertEquals(1, manifest.get().stdlib());
    }

    @Test
    void buildManifestRejectsMissingStdlib() throws IOException {
        final var manifestPath =
                writeManifest(
                        """
                        {
                          "name": "main",
                          "version": "1.0.0",
                          "language": "pbs",
                          "dependencies": []
                        }
                        """);

        final var issues = BuildingIssueSink.empty();
        final var manifest = PrometeuManifestUtils.buildManifest(tempDir, manifestPath, issues);

        assertTrue(manifest.isEmpty());
        assertTrue(issues.hasErrors());
        assertTrue(
                issues.asCollection().stream()
                        .anyMatch(issue -> issue.getMessage().contains("missing 'stdlib'")));
    }

    @Test
    void buildManifestRejectsNonMajorStdlib() throws IOException {
        final var manifestPath =
                writeManifest(
                        """
                        {
                          "name": "main",
                          "version": "1.0.0",
                          "language": "pbs",
                          "stdlib": "1.0",
                          "dependencies": []
                        }
                        """);

        final var issues = BuildingIssueSink.empty();
        final var manifest = PrometeuManifestUtils.buildManifest(tempDir, manifestPath, issues);

        assertTrue(manifest.isEmpty());
        assertTrue(issues.hasErrors());
        assertTrue(
                issues.asCollection().stream()
                        .anyMatch(issue -> issue.getMessage().contains("invalid 'stdlib'")));
    }

    @Test
    void buildManifestRejectsNoTarget() throws IOException {
        final var manifestPath =
                writeManifest(
                        """
                        {
                          "name": "main",
                          "version": "1.0.0",
                          "language": "pbs",
                          "stdlib": "1",
                          "dependencies": []
                        }
                        """);

        final var issues = BuildingIssueSink.empty();
        final var manifest = PrometeuManifestUtils.buildManifest(tempDir, manifestPath, issues);

        assertTrue(manifest.isEmpty());
        assertTrue(issues.hasErrors());
        assertTrue(
                issues.asCollection().stream()
                        .anyMatch(issue -> issue.getMessage().contains("missing 'target'")));
    }

    @Test
    void buildManifestRejectsInvalidTarget() throws IOException {
        final var manifestPath =
                writeManifest(
                        """
                        {
                          "name": "main",
                          "version": "1.0.0",
                          "language": "pbs",
                          "stdlib": "1",
                          "target": "UnknownTarget",
                          "dependencies": []
                        }
                        """);

        final var issues = BuildingIssueSink.empty();
        final var manifest = PrometeuManifestUtils.buildManifest(tempDir, manifestPath, issues);

        assertTrue(manifest.isEmpty());
        assertTrue(issues.hasErrors());
        assertTrue(
                issues.asCollection().stream()
                        .anyMatch(issue -> issue.getMessage().contains("invalid 'target'")));
    }

    @Test
    void invalidIdentityReportsDiagnosticWithoutRegenerating() throws Exception {
        var path =
                writeManifest(
                        "{\"name\":\"main\",\"version\":\"1\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        var mapper = new ObjectMapper();
        var valid = (ObjectNode) mapper.readTree(path.toFile());
        for (var field : List.of("manifest_version", "app_id", "identity_sha256")) {
            for (var value : List.of("null", "true", "1", "\"bad\"")) {
                var bad = valid.deepCopy();
                bad.set(field, mapper.readTree(value));
                mapper.writeValue(path.toFile(), bad);
                var before = Files.readAllBytes(path);
                var issues = BuildingIssueSink.empty();
                assertTrue(PrometeuManifestUtils.buildManifest(tempDir, path, issues).isEmpty());
                assertTrue(
                        issues.asCollection().stream()
                                .anyMatch(
                                        issue -> "TITLE_IDENTITY_INVALID".equals(issue.getCode())));
                assertArrayEquals(before, Files.readAllBytes(path));
            }
        }
    }

    private Path writeManifest(final String content) throws IOException {
        final var manifestPath = tempDir.resolve("prometeu.json");
        var mapper = new ObjectMapper();
        var json = (ObjectNode) mapper.readTree(content);
        json.put("manifest_version", 2)
                .put("app_id", "12345678-1234-4234-8234-1234deadbeef")
                .put(
                        "identity_sha256",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        Files.writeString(manifestPath, json.toString());
        return manifestPath;
    }
}
