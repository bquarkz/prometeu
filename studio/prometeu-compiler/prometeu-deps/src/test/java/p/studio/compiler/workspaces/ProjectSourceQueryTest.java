package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.SourceRoot;
import p.studio.compiler.workspaces.ProjectSourceQuery.State;
import p.studio.compiler.workspaces.stages.ProjectSourceSelector.AdmittedFile;

class ProjectSourceQueryTest {
    @TempDir Path root;

    @BeforeEach
    void canonicalizeFixtureRoot() throws IOException {
        root = root.toRealPath();
    }

    @Test
    void observesLocalSourcesWithoutDecodingDependenciesOrSourceContents() throws Exception {
        final var manifest =
                writeManifest(
                        """
                        {"name":"fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","language":" ",
                         "dependencies":[{"notADeclaration":true}],
                         "stdlib":"irrelevant-to-admission","app_id":[]}
                        """);
        final var source = Files.createDirectories(root.resolve("src")).resolve("not-code.pbs");
        final var invalidUtf8 = new byte[] {(byte) 0xff, (byte) 0xfe, 0};
        Files.write(source, invalidUtf8);
        final var before = projectPaths();

        final var result = ProjectSourceQuery.inspectAll(root, () -> {});
        final var observation = result.observation().orElseThrow();
        final var target = result.targets().getFirst();
        final var inventory = target.inventory().orElseThrow();

        assertEquals(State.COMPLETE, result.state());
        assertEquals(List.of("production"), observation.availableTargets());
        assertEquals("pbs", observation.languageId());
        assertEquals(
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(Files.readAllBytes(manifest))),
                observation.manifestSha256());
        assertTrue(inventory.revision().isEmpty());
        assertEquals(source, target.files().getFirst().location().canonicalPath());
        assertEquals(invalidUtf8.length, target.files().getFirst().size());
        assertEquals(
                Files.getLastModifiedTime(source).toMillis(),
                target.files().getFirst().lastModifiedMillis());
        final var policy =
                FrontendRegistryService.getFrontendSpec(observation.languageId())
                        .orElseThrow()
                        .getProjectPolicy()
                        .orElseThrow();
        assertEquals(
                DocumentRef.forPath(source),
                policy.describe(inventory, () -> {})
                        .associations()
                        .getFirst()
                        .participation()
                        .document());
        assertEquals(before, projectPaths());
        assertArrayEquals(invalidUtf8, Files.readAllBytes(source));
        assertNotEquals(
                observation.id(),
                ProjectSourceQuery.inspectAll(root, () -> {}).observation().orElseThrow().id());
        assertThrows(UnsupportedOperationException.class, () -> target.files().clear());
    }

    @Test
    void keepsEachDeclaredAliasAndRoleInEffectiveBindingOrder() throws IOException {
        writeManifest(
                """
                {"name":"fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "testTargets":{"schemaVersion":1,"targets":[
                   {"id":"checks","entrypoint":"tests/real/main.pbs",
                    "sourceRoots":["src","tests/real","tests/alias"],"supportRoots":["tests/real","tests/support-alias"],
                    "exclusions":["src/excluded.pbs"],"cases":[],"logTag":1}]}}
                """);
        final var sourceRoot = Files.createDirectories(root.resolve("src"));
        final var testRoot = Files.createDirectories(root.resolve("tests/real"));
        final var source = Files.writeString(testRoot.resolve("main.pbs"), "");
        final var rootSource = Files.writeString(sourceRoot.resolve("ordinary.PBS"), "");
        Files.writeString(sourceRoot.resolve("excluded.pbs"), "");
        Files.createSymbolicLink(root.resolve("tests/alias"), Path.of("real"));
        Files.createSymbolicLink(root.resolve("tests/support-alias"), Path.of("real"));
        Files.createSymbolicLink(sourceRoot.resolve("internal-link.pbs"), rootSource);
        Files.writeString(
                Files.createDirectories(sourceRoot.resolve(".workspace")).resolve("hidden.pbs"),
                "");

        final var result = ProjectSourceQuery.inspect(root, List.of("checks"), () -> {});
        final var target = result.targets().getFirst();
        final var inventory = target.inventory().orElseThrow();
        final var effective = inventory.targets().getFirst();
        final var entry =
                inventory.sources().stream()
                        .filter(admitted ->
                                admitted.participation()
                                        .document()
                                        .equals(DocumentRef.forPath(source)))
                        .findFirst()
                        .orElseThrow();

        assertEquals(State.COMPLETE, result.state(), target.diagnostics()::toString);
        assertEquals(
                List.of("production", "checks"),
                result.observation().orElseThrow().availableTargets());
        assertEquals(
                List.of(rootSource, source),
                target.files().stream()
                        .map(AdmittedFile::location)
                        .map(location -> location.canonicalPath())
                        .toList());
        assertEquals(DocumentRef.forPath(source), effective.entrypoint().orElseThrow());
        assertEquals("checks", entry.participation().targetId());
        assertEquals(
                List.of(
                        Path.of("src"),
                        Path.of("tests/real"),
                        Path.of("tests/alias"),
                        Path.of("tests/support-alias")),
                effective.roots().stream().map(root -> root.declaredPath().orElseThrow()).toList());
        final var bindings =
                entry.rootBindings().stream().map(binding -> binding.sourceRoot()).toList();
        assertEquals(effective.roots().subList(1, 4), bindings);
        assertEquals(
                List.of(testRoot, testRoot, testRoot),
                bindings.stream().map(SourceRoot::canonicalPath).toList());
        assertEquals(
                List.of(
                        Set.of(SourceRoot.Role.SOURCE, SourceRoot.Role.SUPPORT),
                        Set.of(SourceRoot.Role.SOURCE),
                        Set.of(SourceRoot.Role.SUPPORT)),
                bindings.stream().map(SourceRoot::roles).toList());
        assertTrue(
                entry.rootBindings().stream()
                        .allMatch(binding -> binding.relativePath().equals(Path.of("main.pbs"))));
    }

    @Test
    void distinguishesEmptyAdmissionPartialCoverageAndUnavailableTargets() throws IOException {
        writeManifest(
                """
                {"name":"fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "testTargets":{"schemaVersion":1,"targets":[
                   {"id":"partial","entrypoint":"tests/live/main.pbs","sourceRoots":["tests/live","tests/missing"],
                    "supportRoots":[],"exclusions":[],"cases":[],"logTag":1},
                   {"id":"offline","entrypoint":"tests/missing/main.pbs","sourceRoots":["tests/missing"],
                    "supportRoots":[],"exclusions":[],"cases":[],"logTag":2}]}}
                """);
        Files.createDirectories(root.resolve("src"));
        final var source =
                Files.writeString(
                        Files.createDirectories(root.resolve("tests/live")).resolve("main.pbs"),
                        "");

        final var result = ProjectSourceQuery.inspectAll(root, () -> {});
        assertEquals(State.PARTIAL, result.state());
        assertEquals(
                List.of("production", "partial", "offline"),
                result.targets().stream().map(t -> t.targetId()).toList());
        assertEquals(
                List.of(State.COMPLETE, State.PARTIAL, State.UNAVAILABLE),
                result.targets().stream().map(t -> t.state()).toList());
        assertTrue(result.targets().getFirst().files().isEmpty());
        assertEquals(source, result.targets().get(1).files().getFirst().location().canonicalPath());
        assertFalse(result.targets().get(1).diagnostics().isEmpty());
        assertTrue(result.targets().getLast().inventory().isPresent());
        assertTrue(result.targets().getLast().files().isEmpty());
        assertFalse(result.targets().getLast().diagnostics().isEmpty());

        final var missing = ProjectSourceQuery.inspect(root, List.of("unknown"), () -> {});
        final var target = missing.targets().getFirst();
        assertEquals(State.UNAVAILABLE, missing.state());
        assertTrue(target.files().isEmpty());
        assertTrue(target.inventory().isEmpty());
        assertTrue(
                target.diagnostics().stream()
                        .anyMatch(issue -> "TEST_TARGET_NOT_FOUND".equals(issue.code())));
    }

    @Test
    void rejectsTrailingJsonEvenWhenTheFirstObjectLooksValid() throws IOException {
        writeManifest(
                """
                {"name":"fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                {"second":"object"}
                """);
        Files.createDirectory(root.resolve("src"));

        final var result = ProjectSourceQuery.inspectAll(root, () -> {});
        assertEquals(State.UNAVAILABLE, result.state());
        assertTrue(result.observation().isEmpty());
        assertTrue(result.targets().isEmpty());
        assertFalse(result.diagnostics().isEmpty());
    }

    @Test
    void propagatesCancellationForAnEmptySourceSet() throws IOException {
        writeManifest(
                """
                {"name":"fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        Files.createDirectory(root.resolve("src"));

        assertThrows(
                CancellationException.class,
                () ->
                        ProjectSourceQuery.inspectAll(
                                root,
                                () -> {
                                    throw new CancellationException();
                                }));
    }

    private Path writeManifest(String json) throws IOException {
        return Files.writeString(root.resolve("prometeu.json"), json);
    }

    private List<Path> projectPaths() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.sorted().toList();
        }
    }
}
