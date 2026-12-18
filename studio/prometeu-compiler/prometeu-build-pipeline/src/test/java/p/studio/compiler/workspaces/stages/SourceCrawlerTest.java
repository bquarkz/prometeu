package p.studio.compiler.workspaces.stages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.workspaces.AuthoringDependencyRoots;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlySet;

class SourceCrawlerTest {
    @TempDir Path project;

    @Test
    void sceneReadsSelectedVersionsOfTwoPublishedProducers() throws Exception {
        var registry = Files.createDirectories(project.resolve(".workspace/repos"));
        Files.createDirectory(project.resolve("src"));
        var producer = FrontendRegistryService.require("pbs");
        var one = makeProducer("first", "First", "1.0.0", "Primeiro");
        var two = makeProducer("second", "Second", "1.0.0", "Segundo");
        producer.publishProject(one, registry.resolve("first1"));
        producer.publishProject(two, registry.resolve("second1"));
        Files.writeString(one.resolve("prometeu.json"), manifest("first", "2.0.0", "[]"));
        Files.writeString(one.resolve("src/i18n/pt.properties"), "same=Atualizado\n");
        producer.publishProject(one, registry.resolve("first2"));
        Files.writeString(
                registry.resolve("registry.json"),
                """
                {"first@1.0.0":".workspace/repos/first1","first@2.0.0":".workspace/repos/first2",
                 "second@1.0.0":".workspace/repos/second1"}
                """);
        String oldDeps =
                "[{\"name\":\"first\",\"version\":\"1.0.0\"},{\"name\":\"second\",\"version\":\"1.0.0\"}]";
        Files.writeString(project.resolve("prometeu.json"), manifest("app", "1.0.0", oldDeps));
        var scene = ProjectSceneFiles.create(project, "Packages");
        var pt = Locale.forLanguageTag("pt");
        assertEquals(
                "Primeiro",
                scene.behaviourCatalog().get("First").fields().get("value").label(pt, "value"));
        assertEquals(
                "Segundo",
                scene.behaviourCatalog().get("Second").fields().get("value").label(pt, "value"));
        Files.writeString(
                project.resolve("prometeu.json"),
                manifest(
                        "app",
                        "1.0.0",
                        oldDeps.replace(
                                "first\",\"version\":\"1.0.0", "first\",\"version\":\"2.0.0")));
        assertEquals(
                "Atualizado",
                scene.behaviourCatalog().get("First").fields().get("value").label(pt, "value"));
        assertEquals(
                "Segundo",
                scene.behaviourCatalog().get("Second").fields().get("value").label(pt, "value"));
    }

    private Path makeProducer(String name, String behaviour, String version, String text)
            throws Exception {
        var root = Files.createDirectories(project.resolve("producers").resolve(name));
        var src = Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("prometeu.json"), manifest(name, version, "[]"));
        Files.writeString(
                src.resolve("main.pbs"),
                "[Behaviour(name=\""
                        + behaviour
                        + "\")] rom "
                        + behaviour
                        + "Def { [Label(code=\"same\")] value: int; }");
        Files.writeString(
                Files.createDirectory(src.resolve("i18n")).resolve("pt.properties"),
                "same=" + text + "\n");
        return root;
    }

    private static String manifest(String name, String version, String dependencies) {
        return "{\"name\":\""
                + name
                + "\",\"version\":\""
                + version
                + "\",\"language\":\"pbs\","
                + "\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,"
                + "\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\","
                + "\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
                + "\"dependencies\":"
                + dependencies
                + "}";
    }

    @Test
    void resolvedWorkspaceLibraryEntersFileTable() throws Exception {
        final Path library =
                Files.createDirectories(project.resolve(".workspace/repos/lib/src")).getParent();
        Files.createDirectories(project.resolve("src"));
        Files.writeString(
                project.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "dependencies":[{"path":".workspace/repos/lib"}]}
                """);
        Files.writeString(
                library.resolve("prometeu.json"),
                """
                {"name":"lib","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "dependencies":[]}
                """);
        Files.writeString(project.resolve(".workspace/repos/registry.json"), "{}");
        Assertions.assertEquals(
                List.of(library.toRealPath()), new AuthoringDependencyRoots().resolve(project));
        final Path source =
                Files.writeString(
                        library.resolve("src/main.pbs"), "fn value() -> int { return 1; }");
        Files.writeString(
                library.resolve("src/behaviour.pbs"),
                "[Behaviour(name=\"LibraryLight\")] rom LibraryLightDef { [Label(code=\"power\")] power: int; }");
        var catalog = Files.createDirectories(library.resolve("src/i18n"));
        Files.writeString(catalog.resolve("pt.properties"), "power=Potência\n");
        var scene = ProjectSceneFiles.create(project, "Lab");
        var field = scene.behaviourCatalog().get("LibraryLight").fields().get("power");
        Assertions.assertEquals("Potência", field.label(Locale.forLanguageTag("pt"), "power"));
        Files.writeString(library.resolve("src/mod.barrel"), "export { value };\n");
        final var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, project.toString()));
        final var logs = LogAggregator.empty();
        Assertions.assertFalse(new ResolveDepsPipelineStage().run(context, logs).hasErrors());
        Assertions.assertFalse(new LoadSourcesPipelineStage().run(context, logs).hasErrors());
        final var loaded = new ArrayList<Path>();
        for (int i = 0; i < context.fileTable.size(); i++) {
            loaded.add(context.fileTable.get(new FileId(i)).getCanonPath());
        }
        Assertions.assertTrue(loaded.contains(source.toRealPath()), loaded.toString());
    }

    @Test
    void explicitlyAdmittedDependencyRootInsideWorkspaceIsTraversed() throws Exception {
        final Path sourceRoot =
                Files.createDirectories(project.resolve(".workspace/repos/lib/src"));
        final Path source =
                Files.writeString(
                        sourceRoot.resolve("main.pbs"), "fn value() -> int { return 1; }");
        final Path incidental =
                Files.createDirectories(sourceRoot.resolve(".workspace/incidental"));
        Files.writeString(incidental.resolve("hidden.pbs"), "fn hidden() -> int { return 2; }");
        final var paths = new ArrayList<Path>();
        Files.walkFileTree(sourceRoot, new SourceCrawler(ReadOnlySet.wrap(Set.of("pbs")), paths));
        assertEquals(List.of(source), paths);
    }

    @Test
    void ordinaryRootDoesNotCollectIncidentalWorkspaceSources() throws Exception {
        final Path source =
                Files.writeString(project.resolve("main.pbs"), "fn value() -> int { return 1; }");
        final Path hidden = Files.createDirectories(project.resolve(".workspace/repos/lib"));
        Files.writeString(hidden.resolve("hidden.pbs"), "fn hidden() -> int { return 2; }");
        final var paths = new ArrayList<Path>();
        Files.walkFileTree(project, new SourceCrawler(ReadOnlySet.wrap(Set.of("pbs")), paths));
        assertEquals(List.of(source), paths);
    }

    @Test
    void checksForCancellationBeforeSkippingAnIgnoredDirectory() throws Exception {
        Files.createDirectory(project.resolve(".workspace"));
        final var checkpoints = new AtomicInteger();
        final var visitor =
                new SourceCrawler(
                        ReadOnlySet.wrap(Set.of("pbs")),
                        new ArrayList<>(),
                        () -> {
                            if (checkpoints.incrementAndGet() == 2) {
                                throw new CancellationException();
                            }
                        });

        assertThrows(CancellationException.class, () -> Files.walkFileTree(project, visitor));
    }
}
