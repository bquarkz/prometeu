package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.language.api.LanguageCatalog;

class CodeDependencyHoverTest {
    @TempDir Path home;

    @Test
    void consultsPublishedDependenciesThroughTheirAdmittedSolutionRequests() throws Exception {
        var oldHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        try (var app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(true)
                        .run()) {
            var catalog = app.getBean(ProjectCatalog.class);
            var project =
                    catalog.createProject(
                            new ProjectCreationRequest(
                                    "Game", home, "pbs", 1, ProjectTarget.Game, "src", 4, null));
            var library =
                    catalog.createProject(
                            new ProjectCreationRequest(
                                    "Library", home, "pbs", 1, ProjectTarget.Game, "src", 4, null));
            var nested =
                    catalog.createProject(
                            new ProjectCreationRequest(
                                    "Nested",
                                    library.rootPath(),
                                    "pbs",
                                    1,
                                    ProjectTarget.Game,
                                    "src",
                                    4,
                                    null));
            var mapper = new ObjectMapper();
            var manifestPath = project.rootPath().resolve("prometeu.json");
            var manifest = mapper.readValue(manifestPath.toFile(), ObjectNode.class);
            var dependencies = manifest.putArray("dependencies");
            dependencies
                    .addObject()
                    .put("path", project.rootPath().relativize(library.rootPath()).toString());
            dependencies
                    .addObject()
                    .put("path", project.rootPath().relativize(nested.rootPath()).toString());
            mapper.writeValue(manifestPath.toFile(), manifest);
            var registry = project.rootPath().resolve(".workspace/repos/registry.json");
            Files.createDirectories(registry.getParent());
            Files.writeString(registry, "{}");
            var main = "import { api } from @Library:math;\nfn run() -> int { return api(); }\n";
            Files.writeString(project.rootPath().resolve("src/main.pbs"), main);
            var module = Files.createDirectories(library.rootPath().resolve("src/math"));
            var source = module.resolve("api.pbs");
            var text =
                    "import { api as nestedApi } from @Nested:math;\n"
                            + "[Doc(code=\"api.guide\")] fn api() -> int { return nestedApi(); }\n";
            Files.writeString(source, text);
            Files.writeString(module.resolve("mod.barrel"), "pub fn api() -> int;\n");
            Files.writeString(
                    library.rootPath().resolve("authoring-resources-v1.json"),
                    """
                    {"version":1,"resources":[
                      {"module":"@Library:math","locale":"pt","key":"api.guide","format":"markdown","content":"Guia da biblioteca"}
                    ]}
                    """);
            var nestedModule = Files.createDirectories(nested.rootPath().resolve("src/math"));
            var nestedSource = nestedModule.resolve("api.pbs");
            Files.writeString(
                    nestedSource, "[Doc(code=\"api.guide\")] fn api() -> int { return 7; }\n");
            Files.writeString(nestedModule.resolve("mod.barrel"), "pub fn api() -> int;\n");
            Files.writeString(
                    nested.rootPath().resolve("authoring-resources-v1.json"),
                    """
                    {"version":1,"resources":[
                      {"module":"@Nested:math","locale":"pt","key":"api.guide","format":"markdown","content":"Guia da dependência aninhada"}
                    ]}
                    """);
            try (var session = app.getBean(ProjectSessionFactory.class).open(project);
                    var bridge =
                            new CodeHighlightContext(
                                    session.highlightContext().orElseThrow(), () -> {})) {
                var request =
                        new ProjectSourceReader.SolutionSource(
                                DocumentRef.forPath(source.toRealPath()).value());
                var reader = session.sourceReader().orElseThrow();
                var read = reader.read(request, () -> false);
                var opened =
                        assertInstanceOf(ProjectSourceReader.Snapshot.class, read, read::toString);
                assertEquals(ProjectSourceReader.Origin.STUDIO_MANAGED, opened.origin());
                var target = CodeHoverTarget.consultationRequest(request, opened);
                assertEquals(request, target);
                var captured = awaitCapture(() -> bridge.captureHover(target, () -> false));
                assertTrue(captured.document().readOnly());
                var provider =
                        app.getBean(LanguageCatalog.class)
                                .find("pbs")
                                .orElseThrow()
                                .hover()
                                .orElseThrow();
                var result =
                        CodeHover.resolve(
                                bridge,
                                captured,
                                provider,
                                opened.text(),
                                text.indexOf("api()"),
                                Locale.forLanguageTag("pt-BR"),
                                () -> false);
                assertNotNull(result);
                assertEquals(
                        "Guia da biblioteca",
                        result.result().candidates().getFirst().documentation());

                var nestedRequest =
                        new ProjectSourceReader.SolutionSource(
                                DocumentRef.forPath(nestedSource.toRealPath()).value());
                var nestedCapture =
                        awaitCapture(() -> bridge.captureHover(nestedRequest, () -> false));
                var docs = bridge.hoverDocumentation(nestedCapture).orElseThrow();
                assertEquals(
                        library.rootPath().toRealPath(),
                        docs.dependencyRoots().get(source.toRealPath()));
                assertEquals(
                        nested.rootPath().toRealPath(),
                        docs.dependencyRoots().get(nestedSource.toRealPath()));
                var nestedHover =
                        CodeHover.resolve(
                                bridge,
                                nestedCapture,
                                provider,
                                nestedCapture.document().text(),
                                nestedCapture.document().text().indexOf("api()"),
                                Locale.forLanguageTag("pt-BR"),
                                () -> false);
                assertNotNull(nestedHover);
                assertEquals(
                        "Guia da dependência aninhada",
                        nestedHover.result().candidates().getFirst().documentation());

                var mainRequest = new ProjectSourceReader.FileEntry("src/main.pbs");
                var mainSource =
                        assertInstanceOf(
                                ProjectSourceReader.Snapshot.class,
                                reader.read(mainRequest, () -> false));
                var documents = session.documents().orElseThrow();
                try (var prepared =
                        assertInstanceOf(
                                ProjectDocuments.Prepared.class,
                                documents.prepare(mainRequest, mainSource, () -> false))) {
                    var editor = documents.open(prepared);
                    var imported =
                            awaitCapture(() -> bridge.captureHover(editor.snapshot(), () -> false));
                    var importedResult =
                            CodeHover.resolve(
                                    bridge,
                                    imported,
                                    provider,
                                    main,
                                    main.indexOf("api()"),
                                    Locale.forLanguageTag("pt-BR"),
                                    () -> false);
                    assertNotNull(importedResult);
                    assertFalse(
                            importedResult.result().candidates().isEmpty(),
                            () ->
                                    imported.sources().stream()
                                            .filter(item -> item.origin().equals("STUDIO_MANAGED"))
                                            .map(item ->
                                                    item.moduleProject()
                                                            + " "
                                                            + item.modulePath()
                                                            + " "
                                                            + item.role()
                                                            + " "
                                                            + item.text())
                                            .toList()
                                            .toString());
                    assertEquals(
                            "Guia da biblioteca",
                            importedResult.result().candidates().getFirst().documentation());
                    var language = app.getBean(LanguageCatalog.class).find("pbs").orElseThrow();
                    var links = language.documentLinks().orElseThrow();
                    var hierarchy = language.callHierarchy().orElseThrow();
                    var mainInput =
                            new CodeConsultationInput(
                                    null, editor.snapshot(), null, "pbs", main, true);
                    var linksInProject =
                            CodeDocumentLinks.resolve(
                                    mainInput, bridge, links, new AtomicBoolean());
                    assertNotNull(linksInProject);
                    assertEquals(1, linksInProject.entries().size());
                    var projectLink = linksInProject.entries().getFirst();
                    assertEquals(module.resolve("mod.barrel"), projectLink.source().path());
                    assertTrue(
                            bridge.captureConsultation(
                                            new ProjectSourceReader.SolutionSource(
                                                    DocumentRef.forPath(
                                                                    project.rootPath()
                                                                            .resolve(
                                                                                    "src/main.pbs"))
                                                            .value()),
                                            () -> false)
                                    .isEmpty());
                    var dependencyInput =
                            new CodeConsultationInput(null, null, target, "pbs", text, true);
                    var linksInDependency =
                            CodeDocumentLinks.resolve(
                                    dependencyInput, bridge, links, new AtomicBoolean());
                    assertNotNull(linksInDependency);
                    assertEquals(
                            nestedModule.resolve("mod.barrel"),
                            linksInDependency.entries().getFirst().source().path());

                    var callers =
                            CodeCallHierarchy.resolve(
                                    dependencyInput,
                                    text.indexOf("fn api") + 3,
                                    bridge,
                                    hierarchy,
                                    new AtomicBoolean());
                    assertNotNull(callers);
                    var projectPath = project.rootPath().resolve("src/main.pbs");
                    assertTrue(
                            callers.roots().stream()
                                    .anyMatch(root ->
                                            callers
                                                    .graph()
                                                    .branches(
                                                            root,
                                                            CodeCallHierarchyGraph.Direction
                                                                    .INCOMING)
                                                    .stream()
                                                    .anyMatch(branch ->
                                                            branch.target()
                                                                    .source()
                                                                    .equals(projectPath))),
                            () -> callers.toString());

                    var invalidated = new CountDownLatch(2);
                    try (var linkObservation =
                                    bridge.observeDependencySources(
                                            linksInProject.snapshot(), invalidated::countDown);
                            var hierarchyObservation =
                                    bridge.observeDependencySources(
                                            callers.snapshot(), invalidated::countDown)) {
                        Files.writeString(source, text.replace("nestedApi()", "nestedApi() + 1"));
                        assertTrue(
                                invalidated.await(10, TimeUnit.SECONDS),
                                "Published links and hierarchy should observe the external edit");
                    }
                    assertEquals(
                            DefinitionStatus.STALE,
                            CodeNavigation.verifyCapturedVisit(
                                            bridge,
                                            linksInProject.snapshot(),
                                            projectLink.target(),
                                            () -> false)
                                    .status());
                    assertFalse(bridge.isCurrentOnDisk(callers.snapshot(), () -> false));
                }
            }
        } finally {
            System.setProperty("user.home", oldHome);
        }
    }

    private static <T> T awaitCapture(Supplier<Optional<T>> capture) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            var result = capture.get();
            if (result.isPresent()) return result.orElseThrow();
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        return fail("Project capture did not become available");
    }
}
