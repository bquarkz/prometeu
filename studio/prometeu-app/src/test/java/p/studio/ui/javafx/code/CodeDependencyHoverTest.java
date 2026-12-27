package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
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
    void resolvesPublishedDocumentationForAReadOnlySourceOpenedByItsSolutionRequest()
            throws Exception {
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
            var text = "[Doc(code=\"api.guide\")] fn api() -> int { return 7; }\n";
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
            Files.writeString(nestedSource, text);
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
                                text,
                                text.indexOf("api()"),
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
