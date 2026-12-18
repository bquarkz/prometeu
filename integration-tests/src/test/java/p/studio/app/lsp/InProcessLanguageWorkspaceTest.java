package p.studio.app.lsp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.localization.ModuleResources;
import p.studio.api.localization.ModuleResources.ResourceId;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectDependencyRoots;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.*;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;
import p.studio.api.session.ProjectLanguageService.NavigationIntent;
import p.studio.app.GameProjectFixture;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.compiler.CompilerProjectSourceReader;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendSelectionRange;
import p.studio.core.language.TaskLanguageQueries;
import p.studio.core.project.*;
import p.studio.core.session.*;
import p.studio.lsp.messages.BaselineCodeAction;
import p.studio.lsp.services.compiler.ExternalSourceRegistry;
import p.studio.utilities.structures.ReadOnlySet;

/** Component contract against the actual compiler and in-memory language backend. No transport. */
class InProcessLanguageWorkspaceTest {
    @TempDir Path temporary;
    final ObjectMapper json = new ObjectMapper();
    final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    final ProjectAccessRegistry access = new ProjectAccessRegistry();
    InProcessLanguageWorkspace language;
    ProjectSession session;
    DefaultProjectSessionFactory factory;
    ProjectCatalogService catalog;
    TaskLanguageQueries queries;
    Path root, source;
    String task;
    volatile boolean holdContext;
    final CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1);
    volatile String analysisThread;
    static final String CODE =
            "fn helper() -> int { return 1; }\nfn main() -> int { return helper(); }\n[Frame] fn frame() -> void {}\n";

    @BeforeEach
    void open() throws Exception {
        root = Files.createDirectory(temporary.resolve("app")).toRealPath();
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"app\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        source = Files.createDirectories(root.resolve("src")).resolve("main.pbs");
        Files.writeString(source, CODE);
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\npub fn frame() -> void;\n");
        var setup = new ProjectLocalStudioSetupStore(json);
        catalog = new ProjectCatalogService(temporary, json, setup);
        var savedKnowledge = new CompilerProjectKnowledge(access, catalog, json);
        ProjectKnowledge knowledge =
                new ProjectKnowledge() {
                    public Context context(Path root) {
                        if (holdContext) {
                            analysisThread = Thread.currentThread().getName();
                            entered.countDown();
                            boolean interrupted = false;
                            while (resume.getCount() != 0)
                                try {
                                    resume.await();
                                } catch (InterruptedException ignored) {
                                    interrupted = true;
                                }
                            if (interrupted) Thread.currentThread().interrupt();
                        }
                        return savedKnowledge.context(root);
                    }

                    public ReferencePage readReference(
                            Path root, String id, int offset, int limit) {
                        return savedKnowledge.readReference(root, id, offset, limit);
                    }
                };
        language = new InProcessLanguageWorkspace(null, null, catalog, knowledge, json);
        factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(json),
                        setup,
                        language,
                        access,
                        new ExecutorOperationExecutor(workers));
        session = factory.openForPlay(catalog.openProject(root));
        queries = new TaskLanguageQueries(access, language.savedQueries());
        assertTrue(
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .success());
        task = session.automation().acquire().task().value();
    }

    @AfterEach
    void close() {
        resume.countDown();
        if (factory != null) factory.close();
        if (language != null) language.close();
        workers.close();
    }

    JsonNode query(String operation, Map<String, Object> parameters) {
        return json.valueToTree(queries.query(root, task, operation, parameters));
    }

    Map<String, Object> at(int line, int character) {
        return Map.of(
                "uri",
                source.toUri().toString(),
                "position",
                Map.of("line", line, "character", character));
    }

    @Test
    void independentModuleHelpIsResolvedThroughProjectLanguageService() throws Exception {
        var catalog = Files.createDirectory(root.resolve("src/i18n"));
        Files.writeString(catalog.resolve("pt.properties"), "helper.guide=@markdown:guide.md\n");
        Files.writeString(catalog.resolve("guide.md"), "# Guia independente\n");
        Files.writeString(
                Files.createDirectory(catalog.resolve("original")).resolve("guide.md"),
                "# Independent guide\n");
        var id = new ResourceId("@app:", "helper.guide", ModuleResources.Format.MARKDOWN);
        assertEquals(
                "# Guia independente\n",
                await(
                        session.language()
                                .authoringResource(
                                        id, Locale.forLanguageTag("pt-BR"), "Original")));
        assertEquals(
                "Original",
                await(session.language().authoringResource(id, Locale.ENGLISH, "Original")));
        assertTrue(
                await(session.language().authoringHelpers()).stream()
                        .anyMatch(helper ->
                                helper.resource().equals(id)
                                        && helper.original().contains("Independent guide")));
    }

    @Test
    void diagnosticsKeepProducerTemplatesAndOriginalMessageForEditorActions() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        String text =
                "import { Color } from @core:color;\n"
                        + CODE.replace(
                                "fn frame() -> void {}",
                                "fn frame() -> void { Color.rgb(1, 2, 3); }");
        var editor =
                new ProjectDocuments.Document(
                        "source", "src/main.pbs", "pbs", UUID.randomUUID(), 1, text, true, true);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(editor));
        var issue =
                editorIssues(session.language(), editor).stream()
                        .filter(d -> "W_SEM_IGNORED_VALUE".equals(d.code()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("pbs", issue.language());
        assertEquals("pbs.ignored-value.call", issue.template());
        assertEquals(Map.of("callee", "Color.rgb"), issue.parameters());
        assertEquals("The return value of 'Color.rgb' is unused", issue.message());
    }

    @Test
    void formattingAndWarningsUseExactBoundAndUnnamedRevisionsWithoutSaving() throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        var bound =
                new ProjectDocuments.Document(
                        "source",
                        "src/main.pbs",
                        "pbs",
                        UUID.randomUUID(),
                        1,
                        "fn overlay() {\nreturn 1;\n}\n",
                        true,
                        true);
        var unnamed =
                new ProjectDocuments.Document(
                        "draft",
                        null,
                        "text",
                        UUID.randomUUID(),
                        2,
                        "fn unfinished() {\nreturn 2;\n",
                        true,
                        true);
        var current = new AtomicReference<>(List.of(bound, unnamed));
        language.bindEditorDocuments(catalog.openProject(root), current::get);
        var service = session.language();

        for (var document : List.of(bound, unnamed)) {
            var layout = service.editorLayout(document, () -> false).orElseThrow();
            assertEquals(1, layout.afterOpening(document.text().indexOf('{') + 1).orElseThrow());
            var warning =
                    layout.warnings(new EditorIndentationSetup("spaces", 2), 10, () -> false)
                            .getFirst();
            assertEquals(ProjectLanguageService.Severity.WARNING, warning.severity());
            assertEquals("style.indentation", warning.code());
            assertEquals(position(1, 0), warning.start());
            assertEquals(position(1, 1), warning.end());
            for (var indentation :
                    List.of(
                            new EditorIndentationSetup("spaces", 2),
                            new EditorIndentationSetup("spaces", 8),
                            new EditorIndentationSetup("tabs", 4))) {
                String formatted =
                        await(service.formatEditor(document, indentation, () -> false))
                                .orElseThrow();
                assertEquals(
                        document.text().replace("return", indentation.tabInsertion() + "return"),
                        formatted);
            }
        }
        var indentation = new EditorIndentationSetup("spaces", 2);
        String formatted =
                await(service.formatEditor(unnamed, indentation, () -> false)).orElseThrow();
        var newer =
                new ProjectDocuments.Document(
                        unnamed.id(),
                        null,
                        unnamed.languageId(),
                        unnamed.binding(),
                        5,
                        formatted,
                        true,
                        true);
        current.set(List.of(bound, newer));
        assertTrue(service.editorLayout(unnamed, () -> false).isEmpty());
        assertTrue(await(service.formatEditor(unnamed, indentation, () -> false)).isEmpty());
        assertTrue(
                service.editorLayout(newer, () -> false)
                        .orElseThrow()
                        .warnings(indentation, 10, () -> false)
                        .isEmpty());
        assertTrue(await(service.openEditorView(newer, () -> false)).isEmpty());
        assertEquals(CODE, Files.readString(source));
    }

    @Test
    void taskFormattingUsesProjectIndentationWithoutChangingSavedSource() throws Exception {
        String unformatted = CODE.replace("{ return 1; }", "{\nreturn 1;\n}");
        Files.writeString(source, unformatted);
        var setup = new ProjectLocalStudioSetupStore(json);
        var project = catalog.openProject(root);
        var indentation = new EditorIndentationSetup("spaces", 2);
        setup.save(project, new ProjectLocalStudioSetup(null, indentation));
        var formatting =
                query("formatting", Map.of("uri", source.toUri().toString())).path("result");
        assertEquals(1, formatting.size());
        assertEquals(
                unformatted.replace("return 1;", indentation.tabInsertion() + "return 1;"),
                formatting.get(0).path("newText").asText());
        assertEquals(
                "passed",
                query("diagnostics", at(0, 0))
                        .path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText());
        assertEquals(unformatted, Files.readString(source));
    }

    @Test
    void taskOwnedSourcesAndHierarchyExpireWithoutTcp() throws Exception {
        var sdk = source.resolveSibling("sdk.pbs");
        String function = "fn sdk() -> void { Gfx.clear(0); }";
        Files.writeString(sdk, "import { Gfx } from @sdk:gfx;\n" + function + "\n");
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\npub fn frame() -> void;\npub fn sdk() -> void;\n");
        String external =
                query(
                                "definition",
                                Map.of(
                                        "uri",
                                        sdk.toUri().toString(),
                                        "position",
                                        Map.of(
                                                "line",
                                                1,
                                                "character",
                                                function.indexOf("clear") + 1)))
                        .path("result")
                        .get(0)
                        .path("uri")
                        .asText();
        assertTrue(external.startsWith("prometeu-source:"));
        String item =
                query("prepareCallHierarchy", at(0, 4))
                        .path("result")
                        .get(0)
                        .path("itemId")
                        .asText();
        assertEquals(CODE, Files.readString(source));
        assertFalse(Files.exists(root.resolve(".studio/lsp.json")));
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        session.automation().beginIntegratedActivity().toCompletableFuture().join();
        task = session.automation().acquire().task().value();
        assertThrows(
                IllegalArgumentException.class,
                () -> query("incomingCalls", Map.of("itemId", item)));
        assertThrows(
                AutomationException.class,
                () -> query("readExternalSource", Map.of("uri", external)));
    }

    @Test
    void editorAndSavedQueriesHaveIndependentRevisionViewsAndClosingFencesOldService()
            throws Exception {
        var editor = session.language();
        String uri = source.toUri().toString();
        assertEquals(
                "passed",
                query("diagnostics", at(0, 0))
                        .path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText());
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        var invalid =
                new ProjectLanguageService.Request(
                        "diagnostics",
                        new ProjectLanguageService.Document(uri, 2, "fn main( {"),
                        Map.of());
        var result =
                json.valueToTree(
                        editor.query(invalid)
                                .toCompletableFuture()
                                .get(10, TimeUnit.SECONDS)
                                .values());
        assertFalse(
                result.path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText()
                        .equals("passed"));
        assertEquals(
                "passed",
                json.valueToTree(
                                language.savedQueries()
                                        .query(
                                                new TaskIdentity(root, "saved-view-probe"),
                                                "diagnostics",
                                                at(0, 0)))
                        .path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText());
        assertEquals(
                ControlResult.Status.DIRTY_DOCUMENTS,
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .status());
        assertEquals(CODE, Files.readString(source));
        assertTrue(
                editor.query(
                                new ProjectLanguageService.Request(
                                        "diagnostics",
                                        new ProjectLanguageService.Document(uri, 1, CODE),
                                        Map.of()))
                        .toCompletableFuture()
                        .isCompletedExceptionally());
        editor.closeDocument(uri);
        assertTrue(
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .success());
        assertTrue(editor.query(invalid).toCompletableFuture().isCompletedExceptionally());
        session.close();
        session = null;
        assertTrue(editor.query(invalid).toCompletableFuture().isCompletedExceptionally());
    }

    @Test
    void sessionOwnedDraftDrivesEditorLanguageWithoutChangingTheMcpSavedView() throws Exception {
        Assumptions.assumeTrue(
                "Mac OS X".equals(System.getProperty("os.name")),
                "Current native editing capability");
        factory.close();
        final var executor = new ExecutorOperationExecutor(workers);
        factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(json),
                        new ProjectLocalStudioSetupStore(json),
                        language,
                        access,
                        executor,
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        ignored -> Optional.empty(),
                        ignored -> Optional.empty(),
                        project -> Optional.of(new CompilerProjectSourceReader(project)));
        session = factory.openForPlay(catalog.openProject(root));
        final var reader = session.sourceReader().orElseThrow();
        final var documents = session.documents().orElseThrow();
        final var files = new ProjectSourceReader.FileEntry("src/main.pbs");
        final var original =
                assertInstanceOf(
                        ProjectSourceReader.Snapshot.class, reader.read(files, () -> false));
        final var preparation = documents.prepare(files, original, () -> false);
        final var editor =
                documents.open(
                        assertInstanceOf(
                                ProjectDocuments.Prepared.class,
                                preparation,
                                () -> preparation.toString()));

        final var sourceId = ProjectOrganization.DocumentRef.forPath(source).value();
        final var solution = new ProjectSourceReader.SolutionSource(sourceId);
        final var solutionSnapshot =
                assertInstanceOf(
                        ProjectSourceReader.Snapshot.class, reader.read(solution, () -> false));
        final var solutionAdmission = documents.prepare(solution, solutionSnapshot, () -> false);
        assertSame(
                editor,
                documents.open(
                        assertInstanceOf(ProjectDocuments.Prepared.class, solutionAdmission)));

        final var projectLanguage = session.language();
        final var clean = editor.snapshot();
        final var cleanView =
                await(projectLanguage.openEditorView(clean, () -> false)).orElseThrow();
        try (cleanView) {
            assertTrue(cleanView.presentation().diagnosticsAvailable());
            final int offset = clean.text().indexOf("return 1") + "return ".length();
            final var draft = editor.replace(clean.revision(), offset, offset + 1, "false");
            assertTrue(await(projectLanguage.openEditorView(clean, () -> false)).isEmpty());
            assertThrows(
                    CancellationException.class, () -> await(cleanView.hover(position(1, 28))));
            final var forged =
                    new ProjectDocuments.Document(
                            draft.id(),
                            draft.path(),
                            draft.languageId(),
                            UUID.randomUUID(),
                            draft.revision(),
                            draft.text(),
                            draft.dirty(),
                            draft.available());
            assertTrue(await(projectLanguage.openEditorView(forged, () -> false)).isEmpty());

            try (var view =
                    await(projectLanguage.openEditorView(draft, () -> false)).orElseThrow()) {
                assertTrue(view.presentation().diagnosticsAvailable());
                assertTrue(
                        view.presentation().diagnostics().stream()
                                .anyMatch(issue ->
                                        issue.severity() == ProjectLanguageService.Severity.ERROR));
            }
            final var mcpTask = new TaskIdentity(root, "independent-editor-saved-view");
            final var saved =
                    json.valueToTree(
                            language.savedQueries().query(mcpTask, "diagnostics", at(0, 0)));
            assertEquals(
                    "passed",
                    saved.path("analysis").path("summary").path("validationStatus").asText());
            assertEquals(CODE, Files.readString(source));
            assertEquals(
                    ControlResult.Status.DIRTY_DOCUMENTS,
                    await(session.automation().beginIntegratedActivity()).status());
            assertThrows(
                    ExecutionException.class,
                    () ->
                            await(
                                    projectLanguage.query(
                                            new ProjectLanguageService.Request(
                                                    "diagnostics",
                                                    new ProjectLanguageService.Document(
                                                            source.toUri().toString(),
                                                            draft.revision() + 1,
                                                            "unadmitted overlay"),
                                                    Map.of()))));
        }
    }

    @Test
    void editorLexicalPresentationUsesTheExactLiveRevisionWhileTheLanguageQueueIsBusy()
            throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var service = session.language();
        var binding = UUID.randomUUID();
        var baseline =
                new ProjectDocuments.Document(
                        "source", "src/main.pbs", "pbs", binding, 1, CODE, false, true);
        var draft =
                new ProjectDocuments.Document(
                        baseline.id(),
                        baseline.path(),
                        baseline.languageId(),
                        binding,
                        2,
                        CODE.replace("return 1", "return false") + "// current draft\n",
                        true,
                        true);
        var current = new AtomicReference<>(draft);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(current.get()));
        holdContext = true;
        var running =
                service.query(
                        new ProjectLanguageService.Request("workspaceSymbols", null, Map.of()));
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        var queued = service.openEditorView(draft, () -> false).toCompletableFuture();
        try {
            assertFalse(queued.isDone());
            var lexical =
                    workers.submit(() -> service.editorLexicalPresentation(draft, () -> false))
                            .get(3, TimeUnit.SECONDS)
                            .orElseThrow();
            assertFalse(lexical.themes().isEmpty());
            assertFalse(lexical.diagnosticsAvailable());
            assertTrue(lexical.diagnostics().isEmpty());
            assertTrue(
                    lexical.spans().stream()
                            .anyMatch(span ->
                                    span.start().line() == 3
                                            && span.start().character() == 0
                                            && span.semanticKey().equals("pbs-comment")));
            assertFalse(
                    queued.isDone(),
                    "The real language worker remains blocked while lexical presentation returns");
            assertTrue(service.editorLexicalPresentation(baseline, () -> false).isEmpty());
            var forged =
                    new ProjectDocuments.Document(
                            draft.id(),
                            draft.path(),
                            draft.languageId(),
                            UUID.randomUUID(),
                            draft.revision(),
                            draft.text(),
                            true,
                            true);
            assertTrue(service.editorLexicalPresentation(forged, () -> false).isEmpty());
            var forgedText =
                    new ProjectDocuments.Document(
                            draft.id(),
                            draft.path(),
                            draft.languageId(),
                            binding,
                            draft.revision(),
                            baseline.text(),
                            true,
                            true);
            assertTrue(service.editorLexicalPresentation(forgedText, () -> false).isEmpty());
            assertThrows(
                    CancellationException.class,
                    () -> service.editorLexicalPresentation(draft, () -> true));
        } finally {
            holdContext = false;
            resume.countDown();
        }
        await(running);
        try (var full = await(queued).orElseThrow()) {
            assertTrue(full.presentation().diagnosticsAvailable());
            assertTrue(
                    full.presentation().diagnostics().stream()
                            .anyMatch(issue ->
                                    issue.severity() == ProjectLanguageService.Severity.ERROR));
        }
        var empty =
                new ProjectDocuments.Document(
                        draft.id(), draft.path(), draft.languageId(), binding, 3, "", true, true);
        var checks = new AtomicInteger();
        assertTrue(
                service.editorLexicalPresentation(
                                draft,
                                () -> {
                                    if (checks.incrementAndGet() == 2) current.set(empty);
                                    return false;
                                })
                        .isEmpty(),
                "A revision superseded during token generation must not publish");
        assertTrue(
                service.editorLexicalPresentation(current.get(), () -> false)
                        .orElseThrow()
                        .spans()
                        .isEmpty());
        session.close();
        assertThrows(
                CancellationException.class,
                () -> service.editorLexicalPresentation(current.get(), () -> false));
    }

    @Test
    void signatureHelpAdmitsExactEditorRevisionAndReturnsOnlyResolvedSignatures() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var service = session.language();
        var body = "fn sample() -> bool { return Pad.released(\"😀\"); }";
        var text = "import { Pad, Button } from @sdk:input;\n" + body + "\n" + CODE;
        var binding = UUID.randomUUID();
        var draft =
                new ProjectDocuments.Document(
                        "source", "src/main.pbs", "pbs", binding, 2, text, true, true);
        var current = new AtomicReference<>(draft);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(current.get()));
        var caret = position(1, body.indexOf("released(") + "released(".length());

        assertTrue(
                await(service.signatureHelpEditor(draft, caret, Set.of("."), () -> false))
                        .isEmpty());
        var help =
                await(service.signatureHelpEditor(draft, caret, Set.of(".", "("), () -> false))
                        .orElseThrow();
        assertEquals(
                List.of(
                        new ProjectLanguageService.Signature(
                                "released(button: Button) -> bool", List.of("button: Button"))),
                help.signatures());
        assertEquals(0, help.activeSignature());
        assertEquals(0, help.activeParameter());
        int supplementary = body.indexOf("😀");
        assertTrue(
                await(
                                service.signatureHelpEditor(
                                        draft, position(1, supplementary), Set.of(), () -> false))
                        .isPresent());
        assertTrue(
                await(
                                service.signatureHelpEditor(
                                        draft,
                                        position(1, supplementary + 1),
                                        Set.of(),
                                        () -> false))
                        .isEmpty());
        assertTrue(
                await(
                                service.signatureHelpEditor(
                                        draft,
                                        position(1, body.length() + 1),
                                        Set.of(),
                                        () -> false))
                        .isEmpty());
        var unavailable =
                new ProjectDocuments.Document(
                        draft.id(),
                        draft.path(),
                        draft.languageId(),
                        binding,
                        draft.revision(),
                        draft.text(),
                        draft.dirty(),
                        false);
        assertTrue(
                await(service.signatureHelpEditor(unavailable, caret, Set.of(), () -> false))
                        .isEmpty());
        assertThrows(
                CancellationException.class,
                () -> await(service.signatureHelpEditor(draft, caret, Set.of(), () -> true)));

        var unknown =
                new ProjectDocuments.Document(
                        draft.id(),
                        draft.path(),
                        draft.languageId(),
                        binding,
                        3,
                        text.replace("Pad.released(", "Pad.release("),
                        true,
                        true);
        current.set(unknown);
        assertTrue(
                await(service.signatureHelpEditor(draft, caret, Set.of(), () -> false)).isEmpty());
        assertTrue(
                await(
                                service.signatureHelpEditor(
                                        unknown,
                                        position(1, caret.character() - 1),
                                        Set.of("("),
                                        () -> false))
                        .isEmpty());

        var incomplete =
                new ProjectDocuments.Document(
                        draft.id(),
                        draft.path(),
                        draft.languageId(),
                        binding,
                        4,
                        text.substring(0, text.indexOf(body) + caret.character()),
                        true,
                        true);
        current.set(incomplete);
        assertTrue(
                await(service.signatureHelpEditor(incomplete, caret, Set.of("("), () -> false))
                        .isPresent());
        assertTrue(
                await(
                                service.signatureHelpEditor(
                                        incomplete,
                                        position(1, caret.character() + 1),
                                        Set.of(),
                                        () -> false))
                        .isEmpty());

        current.set(draft);
        var checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        await(
                                service.signatureHelpEditor(
                                        draft,
                                        caret,
                                        Set.of(),
                                        () -> {
                                            if (checks.incrementAndGet() == 4) current.set(unknown);
                                            return false;
                                        })));
        assertEquals(CODE, Files.readString(source));
    }

    @Test
    void compilerQuickFixPreservesAlternativeTitlesAndRequiresTheSelectedActionAtConfirmation() {
        final var revision =
                new ProjectDocuments.Document(
                        "editor",
                        "src/main.pbs",
                        "pbs",
                        UUID.randomUUID(),
                        1,
                        "before",
                        true,
                        true);
        final var diagnostic =
                new ProjectLanguageService.ViewDiagnostic(
                        position(0, 0),
                        position(0, 6),
                        ProjectLanguageService.Severity.ERROR,
                        "fixture",
                        "A test diagnostic");
        final var uri = source.toUri().toString();
        final var first =
                new BaselineCodeAction("First alternative", "fixture", uri, 0, 0, 0, 6, "after");
        final var second =
                new BaselineCodeAction("Second alternative", "fixture", uri, 0, 0, 0, 6, "after");
        final var offered =
                InProcessLanguageWorkspace.compilerCodeActionIdentities(
                        revision, diagnostic, List.of(first, second, first), () -> false, () -> {});
        assertEquals(
                List.of(first.title(), second.title()),
                offered.stream()
                        .map(InProcessLanguageWorkspace.CodeActionIdentity::title)
                        .toList());
        assertNotEquals(offered.getFirst().id(), offered.getLast().id());
        final var current =
                InProcessLanguageWorkspace.compilerCodeActionIdentities(
                        revision, diagnostic, List.of(second), () -> false, () -> {});
        assertFalse(
                current.contains(offered.getFirst()),
                "An identical edit must not substitute for the selected action");
        assertTrue(current.contains(offered.getLast()));
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void compilerQuickFixMatchesThePublishedErrorAndPreservesAnotherErrorAndRawFormat()
            throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var secondAttribute = "[Doc(markdown = \"\"\"\nSecond 😀.\n\"\"\")]";
        final var dirtyText =
                ("""
                [Doc(markdown = \"""
                First.
                \""")]
                %s
                fn documented() -> void { return; }
                [Doc(text = \"""
                Separate malformed attribute.
                \""")]
                fn broken() -> void { return; }
                """)
                                .formatted(secondAttribute)
                        + CODE;
        final var originalDisk = "\ufeff" + CODE.replace("\n", "\r\n");
        Files.writeString(source, originalDisk);
        final var dependency =
                Files.writeString(source.resolveSibling("member.pbs"), "fn unused() -> void {}\n");
        reopenWithEditorDocuments();
        final var documents = session.documents().orElseThrow();
        final var editor = openMainEditor(documents);
        final var baseline = editor.snapshot();
        final var draft =
                editor.replace(baseline.revision(), 0, baseline.text().length(), dirtyText);
        final var service = session.language();
        final var issue =
                editorIssues(service, draft).stream()
                        .filter(diagnostic ->
                                diagnostic.code().equals("E_SEM_DUPLICATE_RESERVED_ATTRIBUTE"))
                        .findFirst()
                        .orElseThrow();

        final var forged =
                new ProjectLanguageService.ViewDiagnostic(
                        issue.start(),
                        issue.end(),
                        issue.severity(),
                        issue.code(),
                        issue.message() + ".");
        assertEquals(
                ProjectLanguageService.CodeActionStatus.STALE,
                await(
                                service.codeActionsEditor(
                                        draft,
                                        forged,
                                        EditorIndentationSetup.defaults(),
                                        () -> false))
                        .status());
        final var actions =
                await(
                        service.codeActionsEditor(
                                draft, issue, EditorIndentationSetup.defaults(), () -> false));
        assertEquals(
                ProjectLanguageService.CodeActionStatus.AVAILABLE,
                actions.status(),
                actions::toString);
        assertEquals(1, actions.actions().size(), actions::toString);
        final var action = actions.actions().getFirst();
        assertTrue(action.id().startsWith("compiler:E_SEM_DUPLICATE_RESERVED_ATTRIBUTE:"));
        assertEquals("Remove duplicate reserved attribute", action.title());
        final var replacement = action.edit().files().getFirst().edits().getFirst();
        assertEquals(
                secondAttribute, draft.text().substring(replacement.start(), replacement.end()));
        assertEquals("", replacement.newText());
        final var stalePreview = preview(documents, action.edit());
        Files.writeString(dependency, "// changed semantic input\nfn unused() -> void {}\n");
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(stalePreview, () -> false).status());
        assertEquals(draft, editor.snapshot());

        final var fresh =
                await(
                        service.codeActionsEditor(
                                draft, issue, EditorIndentationSetup.defaults(), () -> false));
        final var current = preview(documents, fresh.actions().getFirst().edit());
        assertEquals(originalDisk, Files.readString(source));
        final var applied = documents.applyWorkspaceEdit(current, () -> false);
        assertTrue(applied.success(), applied::toString);
        final var after = editor.snapshot();
        assertTrue(after.dirty());
        assertEquals(dirtyText.replace(secondAttribute, ""), after.text());
        final var remaining = editorIssues(service, after);
        assertTrue(
                remaining.stream()
                        .anyMatch(diagnostic ->
                                diagnostic.severity() == ProjectLanguageService.Severity.ERROR
                                        && diagnostic
                                                .code()
                                                .equals("E_SEM_MALFORMED_RESERVED_ATTRIBUTE")),
                remaining::toString);
        assertTrue(
                remaining.stream().noneMatch(diagnostic -> diagnostic.code().equals(issue.code())));
        assertEquals(originalDisk, Files.readString(source));
        assertEquals(
                ProjectLanguageService.CodeActionStatus.STALE,
                await(
                                service.codeActionsEditor(
                                        draft,
                                        issue,
                                        EditorIndentationSetup.defaults(),
                                        () -> false))
                        .status());
        assertThrows(
                CancellationException.class,
                () ->
                        await(
                                service.codeActionsEditor(
                                        after,
                                        issue,
                                        EditorIndentationSetup.defaults(),
                                        () -> true)));
        assertTrue(editor.save(after.revision(), () -> false).success());
        assertEquals("\ufeff" + after.text().replace("\n", "\r\n"), Files.readString(source));
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void layoutQuickFixUsesProjectIndentationAndExpiresAfterSettingsChange() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        reopenWithEditorDocuments();
        final var documents = session.documents().orElseThrow();
        final var editor = openMainEditor(documents);
        final var baseline = editor.snapshot();
        final var text = "fn sample() -> int {\n return 1;\n}\n" + CODE;
        final var draft = editor.replace(baseline.revision(), 0, baseline.text().length(), text);
        final var service = session.language();
        final var store = new ProjectLocalStudioSetupStore(json);
        final var spaces = EditorIndentationSetup.defaults();
        final var tabs = new EditorIndentationSetup("tabs", 4);

        final var layout = service.editorLayout(draft, () -> false).orElseThrow();
        final var spacesWarning = layout.warnings(spaces, 20, () -> false).getFirst();
        final var spacesActions =
                await(service.codeActionsEditor(draft, spacesWarning, spaces, () -> false));
        final var spacesAction = spacesActions.actions().getFirst();
        assertEquals("Format document using project settings", spacesAction.title());
        assertTrue(
                spacesAction
                        .edit()
                        .files()
                        .getFirst()
                        .edits()
                        .getFirst()
                        .newText()
                        .contains("\n    return 1;"));
        final var outdated = preview(documents, spacesAction.edit());
        store.save(session.projectReference(), new ProjectLocalStudioSetup(null, tabs));
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(outdated, () -> false).status());
        assertEquals(draft, editor.snapshot());
        assertEquals(
                ProjectLanguageService.CodeActionStatus.STALE,
                await(service.codeActionsEditor(draft, spacesWarning, spaces, () -> false))
                        .status());

        final var tabsWarning = layout.warnings(tabs, 20, () -> false).getFirst();
        final var tabsActions =
                await(service.codeActionsEditor(draft, tabsWarning, tabs, () -> false));
        final var tabsAction = tabsActions.actions().getFirst();
        assertTrue(tabsAction.id().startsWith("layout:style.indentation:"));
        assertTrue(
                documents
                        .applyWorkspaceEdit(preview(documents, tabsAction.edit()), () -> false)
                        .success());
        assertEquals(text.replace("\n return 1;", "\n\treturn 1;"), editor.snapshot().text());
        assertEquals(CODE, Files.readString(source));
        assertEquals(
                ProjectLanguageService.CodeActionStatus.UNSUPPORTED,
                await(
                                service.codeActionsEditor(
                                        documents.createDraft().snapshot(),
                                        tabsWarning,
                                        tabs,
                                        () -> false))
                        .status());
    }

    private void reopenWithEditorDocuments() {
        factory.close();
        final var setup = new ProjectLocalStudioSetupStore(json);
        factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(json),
                        setup,
                        language,
                        access,
                        new ExecutorOperationExecutor(workers),
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        ignored -> Optional.empty(),
                        ignored -> Optional.empty(),
                        project -> Optional.of(new CompilerProjectSourceReader(project)));
        session = factory.openForPlay(catalog.openProject(root));
    }

    private ProjectDocuments.Editor openMainEditor(ProjectDocuments documents) {
        final var file = new ProjectSourceReader.FileEntry("src/main.pbs");
        final var admission = documents.prepare(file, read(file), () -> false);
        return documents.open(
                assertInstanceOf(ProjectDocuments.Prepared.class, admission, admission::toString));
    }

    private static ProjectDocuments.WorkspaceEditPreview preview(
            ProjectDocuments documents, ProjectDocuments.WorkspaceEdit edit) {
        final var preparation = documents.prepareWorkspaceEdit(edit, () -> false);
        return assertInstanceOf(
                ProjectDocuments.WorkspaceEditPreview.class, preparation, preparation::toString);
    }

    private static List<ProjectLanguageService.ViewDiagnostic> editorIssues(
            ProjectLanguageService service, ProjectDocuments.Document revision) throws Exception {
        try (final var view = await(service.openEditorView(revision, () -> false)).orElseThrow()) {
            return view.presentation().diagnostics();
        }
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void symbolRenameUsesDirtyImportsAndExactRawTargetsAndRevalidatesUntouchedInputs()
            throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var library = Files.createDirectory(source.getParent().resolve("library"));
        var declaration = library.resolve("definition.pbs");
        var exported = library.resolve("mod.barrel");
        var untouched = source.resolveSibling("untouched.pbs");
        final String definition =
                "declare const caption: string = \"😀\"; fn extra() -> int { return 1; }";
        final String dirty =
                """
                import { extra } from @app:library;
                fn main() -> int { let caption = "😀 extra"; return extra(); }
                fn unrelated() -> int { let extra = 1; return extra; }
                [Frame] fn frame() -> void {}
                """;
        Files.writeString(
                source, "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn main() -> int;\npub fn frame() -> void;\n");
        Files.writeString(declaration, "\ufeff" + definition + "\r\n");
        Files.writeString(exported, "pub fn extra() -> int;\n");
        Files.writeString(untouched, "// initial\n");
        reopenWithEditorDocuments();
        final var documents = session.documents().orElseThrow();
        final var editor = openMainEditor(documents);
        final var initial = editor.snapshot();
        final var document = editor.replace(initial.revision(), 0, initial.text().length(), dirty);
        final var call = dirty.split("\n")[1];
        final var caret = position(1, call.indexOf("extra()"));
        final var service = session.language();
        Files.writeString(untouched, "fn incomplete() -> int { return extra(\n");
        final var blocked = await(service.renameEditor(document, caret, "calculate", () -> false));
        assertEquals(
                ProjectLanguageService.RenameStatus.REFUSED, blocked.status(), blocked::toString);
        assertTrue(blocked.message().contains("analysis errors"), blocked::toString);
        assertNull(blocked.edit());
        assertEquals(
                ProjectLanguageService.RenameStatus.REFUSED,
                await(service.prepareRenameEditor(document, caret, () -> false)).status());
        assertEquals(document, editor.snapshot());
        Files.writeString(untouched, "// initial\n");
        final var selection = await(service.prepareRenameEditor(document, caret, () -> false));
        assertEquals(
                ProjectLanguageService.RenameStatus.READY, selection.status(), selection::toString);
        assertEquals("extra", selection.placeholder());

        final var renamed = await(service.renameEditor(document, caret, "calculate", () -> false));
        assertEquals(
                ProjectLanguageService.RenameStatus.READY, renamed.status(), renamed::toString);
        assertEquals(
                Set.of("src/main.pbs", "src/library/definition.pbs", "src/library/mod.barrel"),
                renamed.edit().files().stream()
                        .map(ProjectDocuments.WorkspaceFileEdit::path)
                        .collect(Collectors.toSet()));
        final var preparation = documents.prepareWorkspaceEdit(renamed.edit(), () -> false);
        final var preview =
                assertInstanceOf(
                        ProjectDocuments.WorkspaceEditPreview.class,
                        preparation,
                        preparation::toString);
        assertEquals(document, editor.snapshot());
        Files.writeString(untouched, "// changed semantic input\n");
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(preview, () -> false).status());
        assertEquals(document, editor.snapshot());

        final var refreshed =
                await(service.renameEditor(document, caret, "calculate", () -> false));
        assertEquals(
                ProjectLanguageService.RenameStatus.READY, refreshed.status(), refreshed::toString);
        final var current = documents.prepareWorkspaceEdit(refreshed.edit(), () -> false);
        final var applied =
                documents.applyWorkspaceEdit(
                        assertInstanceOf(
                                ProjectDocuments.WorkspaceEditPreview.class,
                                current,
                                current::toString),
                        () -> false);
        assertTrue(applied.success(), applied::toString);
        assertTrue(applied.files().stream().allMatch(change -> change.after().dirty()));
        assertEquals(
                dirty.replace("import { extra }", "import { calculate }")
                        .replace("return extra()", "return calculate()"),
                editor.snapshot().text());
        assertEquals(
                definition.replace("fn extra", "fn calculate") + "\n",
                applied.files().stream()
                        .filter(change -> change.after().path().endsWith("definition.pbs"))
                        .findFirst()
                        .orElseThrow()
                        .after()
                        .text());
        assertEquals("\ufeff" + definition + "\r\n", Files.readString(declaration));
        assertEquals("pub fn extra() -> int;\n", Files.readString(exported));
        assertThrows(
                CancellationException.class,
                () -> await(service.renameEditor(editor.snapshot(), caret, "another", () -> true)));
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void editorStructuralNavigationUsesTheExactOverlayAndOpaqueCallItems() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var module = Files.createDirectory(source.getParent().resolve("library"));
        final var linked = "fn provided() -> int { return 7; }";
        final var linkedFile =
                Files.writeString(module.resolve("main.pbs"), "\ufeff" + linked + "\r\n");
        Files.writeString(module.resolve("mod.barrel"), "pub fn provided() -> int;\n");
        final var body = "  let note = \"😀\"; let external = provided(); return leaf();";
        final var text =
                """
                import { provided } from @app:library;
                fn leaf() -> int { return 1; }
                fn caller() -> int {
                """
                        + body
                        + "\n}\n"
                        + CODE;
        reopenWithEditorDocuments();
        final var documents = session.documents().orElseThrow();
        final var editor = openMainEditor(documents);
        final var original = editor.snapshot();
        final var draft = editor.replace(original.revision(), 0, original.text().length(), text);
        final var service = session.language();
        final var structure = await(service.structureEditor(draft, () -> false));
        assertEquals(
                ProjectLanguageService.StructureStatus.READY,
                structure.status(),
                structure::toString);
        assertTrue(
                structure.folds().stream()
                        .anyMatch(fold -> fold.start().line() == 2 && fold.end().line() == 4));
        final var link = structure.links().getFirst();
        assertEquals("src/library/main.pbs", link.target().path());
        assertEquals("\ufeff" + linked + "\r\n", link.target().text());
        assertEquals(
                "@app:library",
                text.lines()
                        .findFirst()
                        .orElseThrow()
                        .substring(
                                link.range().start().character(), link.range().end().character()));

        final int leafColumn = body.indexOf("leaf");
        final var selections =
                await(
                        service.selectionRangesEditor(
                                draft, position(3, leafColumn + 1), () -> false));
        assertTrue(selections.ranges().size() >= 2, selections::toString);
        assertEquals(
                new ProjectLanguageService.SourceRange(
                        position(3, leafColumn), position(3, leafColumn + 4)),
                selections.ranges().getFirst());
        assertTrue(
                await(
                                service.selectionRangesEditor(
                                        draft, position(3, body.indexOf("😀") + 1), () -> false))
                        .ranges()
                        .isEmpty());

        final var leaf =
                await(service.prepareCallHierarchyEditor(draft, position(1, 4), () -> false))
                        .items()
                        .getFirst();
        final var incoming =
                await(
                        service.callHierarchy(
                                leaf, ProjectLanguageService.CallDirection.INCOMING, () -> false));
        assertEquals(
                List.of("caller"),
                incoming.items().stream()
                        .map(ProjectLanguageService.CallHierarchyItem::name)
                        .toList());
        final var caller = incoming.items().getFirst();
        assertEquals(1, caller.sites().size());
        assertEquals(position(3, leafColumn), caller.sites().getFirst().start());
        assertEquals(draft.text(), caller.target().text());
        final var outgoing =
                await(
                        service.callHierarchy(
                                caller,
                                ProjectLanguageService.CallDirection.OUTGOING,
                                () -> false));
        assertEquals(
                List.of("leaf"),
                outgoing.items().stream()
                        .map(ProjectLanguageService.CallHierarchyItem::name)
                        .toList());
        final var fabricated =
                new ProjectLanguageService.CallHierarchyItem(
                        "another", leaf.method(), leaf.target(), leaf.handle(), leaf.sites());
        assertEquals(
                ProjectLanguageService.StructureStatus.STALE,
                await(
                                service.callHierarchy(
                                        fabricated,
                                        ProjectLanguageService.CallDirection.OUTGOING,
                                        () -> false))
                        .status());
        editor.replace(draft.revision(), 0, 0, "// different revision\n");
        assertEquals(
                ProjectLanguageService.StructureStatus.STALE,
                await(
                                service.callHierarchy(
                                        caller,
                                        ProjectLanguageService.CallDirection.OUTGOING,
                                        () -> false))
                        .status());
        assertEquals(
                ProjectLanguageService.StructureStatus.STALE,
                await(service.structureEditor(draft, () -> false)).status());
        assertEquals(CODE, Files.readString(source));
        assertEquals("\ufeff" + linked + "\r\n", Files.readString(linkedFile));
        assertThrows(
                CancellationException.class,
                () -> await(service.structureEditor(editor.snapshot(), () -> true)));
        assertTrue(editor.save(editor.snapshot().revision(), () -> false).success());
        assertEquals(editor.snapshot().text(), Files.readString(source));
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void distinctFixtureProviderControlsItsCapabilitiesAndKeepsNormalEditing() throws Exception {
        final String id = "editor-structure-fixture";
        final var spec =
                FrontendSpec.builder()
                        .languageId(id)
                        .sourceRoots(ReadOnlySet.from("src"))
                        .allowedExtensions(ReadOnlySet.from("fixture"))
                        .stdlibVersions(List.of(FrontendSpec.Stdlib.asDefault(1)))
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return spec;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError(
                                "Document-only structures do not compile the fixture");
                    }

                    @Override
                    public Optional<FrontendLanguageService> languageService() {
                        return Optional.of(
                                new FrontendLanguageService() {
                                    @Override
                                    public boolean foldingRangesSupported() {
                                        return true;
                                    }

                                    @Override
                                    public boolean selectionRangesSupported() {
                                        return true;
                                    }

                                    @Override
                                    public List<FrontendFoldingRange> foldingRanges(
                                            FrontendDocumentRequest request,
                                            FrontendEditorialContext context) {
                                        return List.of(
                                                new FrontendFoldingRange(0, fixtureBytes(request)),
                                                new FrontendFoldingRange(1, fixtureBytes(request)));
                                    }

                                    @Override
                                    public List<FrontendSelectionRange> selectionRanges(
                                            FrontendDocumentRequest request,
                                            FrontendEditorialContext context,
                                            List<Integer> positions) {
                                        return switch (positions.getFirst()) {
                                            case 5 ->
                                                    List.of(
                                                            new FrontendSelectionRange(
                                                                    1,
                                                                    fixtureBytes(request),
                                                                    null));
                                            case 6 ->
                                                    List.of(
                                                            new FrontendSelectionRange(
                                                                    0,
                                                                    7,
                                                                    new FrontendSelectionRange(
                                                                            0, 6, null)));
                                            default ->
                                                    List.of(
                                                            new FrontendSelectionRange(
                                                                    0,
                                                                    fixtureBytes(request),
                                                                    null));
                                        };
                                    }
                                });
                    }
                });
        try {
            final var fixtureRoot =
                    Files.createDirectory(temporary.resolve("fixture")).toRealPath();
            Files.writeString(
                    fixtureRoot.resolve("prometeu.json"),
                    """
                    {"name":"fixture","version":"1.0.0","language":"%s","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                    """
                            .formatted(id));
            final var path =
                    Files.writeString(
                            Files.createDirectory(fixtureRoot.resolve("src"))
                                    .resolve("view.fixture"),
                            "😀 raw\r\nsecond\r\n");
            final var project = catalog.openProject(fixtureRoot);
            final var setup = new ProjectLocalStudioSetupStore(json);
            try (var ownFactory =
                            new DefaultProjectSessionFactory(
                                    new ProjectLocalStudioStateStore(json),
                                    setup,
                                    language,
                                    access,
                                    new ExecutorOperationExecutor(workers),
                                    AutomationConnectionLifecycle.none(),
                                    AgentIntegrationPreparation.unavailable(),
                                    ignored -> Optional.empty(),
                                    ignored -> Optional.empty(),
                                    ref -> Optional.of(new CompilerProjectSourceReader(ref)));
                    var fixture = ownFactory.openForPlay(project)) {
                final var documents = fixture.documents().orElseThrow();
                final var file = new ProjectSourceReader.FileEntry("src/view.fixture");
                final var observed =
                        assertInstanceOf(
                                ProjectSourceReader.Snapshot.class,
                                fixture.sourceReader().orElseThrow().read(file, () -> false));
                assertEquals(id, observed.languageId());
                final var editor =
                        documents.open(
                                assertInstanceOf(
                                        ProjectDocuments.Prepared.class,
                                        documents.prepare(file, observed, () -> false)));
                final var admitted = editor.snapshot();
                final var draft = editor.replace(admitted.revision(), 3, 6, "edited");
                final var service = fixture.language();
                final var structure = await(service.structureEditor(draft, () -> false));
                assertEquals(
                        List.of(
                                new ProjectLanguageService.SourceRange(
                                        position(0, 0), position(2, 0))),
                        structure.folds());
                assertTrue(structure.foldingSupported());
                assertFalse(structure.linksSupported());
                assertTrue(structure.links().isEmpty());
                assertEquals(
                        structure.folds(),
                        await(service.selectionRangesEditor(draft, position(0, 2), () -> false))
                                .ranges());
                assertTrue(
                        await(service.selectionRangesEditor(draft, position(0, 3), () -> false))
                                .ranges()
                                .isEmpty());
                assertTrue(
                        await(service.selectionRangesEditor(draft, position(0, 4), () -> false))
                                .ranges()
                                .isEmpty());
                assertEquals(
                        ProjectLanguageService.StructureStatus.UNSUPPORTED,
                        await(
                                        service.prepareCallHierarchyEditor(
                                                draft, position(0, 2), () -> false))
                                .status());
                assertTrue(
                        await(service.completeEditor(draft, position(0, 2), "", () -> false))
                                .isEmpty());
                assertEquals("😀 raw\r\nsecond\r\n", Files.readString(path));
                assertTrue(editor.save(draft.revision(), () -> false).success());
                assertEquals("😀 edited\r\nsecond\r\n", Files.readString(path));
            }
        } finally {
            FrontendRegistryService.unregister(id);
        }
    }

    private static int fixtureBytes(FrontendDocumentRequest request) {
        return request.documentText().getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    void consultationStructuresAndCallsUseAnObservedSourceAndExpireWhenItsBytesChange()
            throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var program =
                "fn leaf() -> int { return 1; }\nfn caller() -> int {\n  return leaf();\n}\n"
                        + CODE;
        Files.writeString(source, "\ufeff" + program.replace("\n", "\r\n"));
        final var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        final var snapshot = read(request);
        try (final var view = openView(request, snapshot)) {
            final var structure = await(view.structure(() -> false));
            assertEquals(ProjectLanguageService.StructureStatus.READY, structure.status());
            assertTrue(
                    structure.folds().stream()
                            .anyMatch(fold -> fold.start().line() == 1 && fold.end().line() == 3));
            final var selected = await(view.selectionRanges(position(2, 10), () -> false));
            assertEquals(
                    new ProjectLanguageService.SourceRange(position(2, 9), position(2, 13)),
                    selected.ranges().getFirst());
            final var caller =
                    await(view.prepareCallHierarchy(position(1, 4), () -> false))
                            .items()
                            .getFirst();
            assertEquals(request, caller.target().request());
            assertTrue(caller.target().text().startsWith("\ufeff"));
            final var outgoing =
                    await(
                            session.language()
                                    .callHierarchy(
                                            caller,
                                            ProjectLanguageService.CallDirection.OUTGOING,
                                            () -> false));
            assertEquals(
                    List.of("leaf"),
                    outgoing.items().stream()
                            .map(ProjectLanguageService.CallHierarchyItem::name)
                            .toList());
            Files.writeString(source, "// a different snapshot\n" + program);
            assertEquals(
                    ProjectLanguageService.StructureStatus.STALE,
                    await(view.structure(() -> false)).status());
            assertEquals(
                    ProjectLanguageService.StructureStatus.STALE,
                    await(
                                    session.language()
                                            .callHierarchy(
                                                    caller,
                                                    ProjectLanguageService.CallDirection.OUTGOING,
                                                    () -> false))
                            .status());
        }
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void completionRequestsRemainValidAndBoundedWhenSaturated() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        reopenWithEditorDocuments();
        final var editor = openMainEditor(session.documents().orElseThrow());
        final var baseline = editor.snapshot();
        final var draftText = CODE.replace("return helper()", "return hel()");
        final var draft =
                editor.replace(baseline.revision(), 0, baseline.text().length(), draftText);
        final var service = session.language();
        final var main = draftText.lines().skip(1).findFirst().orElseThrow();
        final var caret = position(1, main.indexOf("hel()") + 3);
        for (int i = 0; i < 7; i++) {
            final var result = await(service.completeEditor(draft, caret, "", () -> false));
            assertTrue(
                    result.stream().anyMatch(candidate -> candidate.label().equals("helper")),
                    result::toString);
        }

        final var held =
                new ArrayList<CompletionStage<List<ProjectLanguageService.CompletionSuggestion>>>();
        holdContext = true;
        final var blocker =
                service.query(
                        new ProjectLanguageService.Request("workspaceSymbols", null, Map.of()));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 18; i++)
                held.add(service.completeEditor(draft, caret, "", () -> false));
        } finally {
            holdContext = false;
            resume.countDown();
        }
        await(blocker);
        int valid = 0;
        int dropped = 0;
        for (final var request : held) {
            try {
                assertTrue(
                        await(request).stream()
                                .anyMatch(candidate -> candidate.label().equals("helper")));
                valid++;
            } catch (ExecutionException unavailable) {
                assertTrue(
                        unavailable.getCause().getMessage().contains("queue is full"),
                        unavailable::toString);
                dropped++;
            }
        }
        assertEquals(16, valid);
        assertEquals(2, dropped);
    }

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current native editing capability")
    @Test
    void symbolNavigationUsesDirtyDeclarationsAndExactUtf16Ranges() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var unopened = source.resolveSibling("other.pbs");
        final var saved =
                "declare const caption: string = \"😀\"; fn savedOnly() -> int { return 1; }";
        final var raw = "\ufeff" + saved + "\r\n";
        Files.writeString(unopened, raw);
        reopenWithEditorDocuments();
        final var service = session.language();
        assertEquals(
                ProjectLanguageService.SymbolStatus.READY,
                await(service.workspaceSymbolsEditor("savedOnly", () -> false)).status());
        final var documents = session.documents().orElseThrow();
        final var editor = openMainEditor(documents);
        final var before = editor.snapshot();
        final var first =
                "declare const title: string = \"😀\"; fn overlayOnly() -> int { return 2; }";
        final var text =
                first
                        + "\ndeclare struct Sample(pub value: int) {\n"
                        + "  fn amount() -> int { return this.value; }\n}\n"
                        + CODE;
        final var draft = editor.replace(before.revision(), 0, before.text().length(), text);
        final var outline = await(service.documentSymbolsEditor(draft, () -> false));
        assertEquals(
                ProjectLanguageService.SymbolStatus.READY, outline.status(), outline::toString);
        final var overlay =
                outline.symbols().stream()
                        .filter(symbol -> symbol.name().equals("overlayOnly"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(position(0, first.indexOf("overlayOnly")), overlay.target().start());
        assertEquals(
                position(0, first.indexOf("overlayOnly") + "overlayOnly".length()),
                overlay.target().end());
        assertEquals(draft.text(), overlay.target().text());
        assertEquals(draft.sourceId(), overlay.target().id());
        final var structure =
                outline.symbols().stream()
                        .filter(symbol -> symbol.name().equals("Sample"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                List.of("value", "amount"),
                structure.children().stream()
                        .map(ProjectLanguageService.EditorSymbol::name)
                        .toList());
        assertEquals(position(2, 5), structure.children().getLast().target().start());

        final var hits = await(service.workspaceSymbolsEditor("overlayONLY", () -> false));
        assertEquals(ProjectLanguageService.SymbolStatus.READY, hits.status(), hits::toString);
        assertEquals(
                List.of(overlay.target()),
                hits.symbols().stream().map(ProjectLanguageService.EditorSymbol::target).toList());
        final var catalog =
                awaitDocumentationCatalog(
                        service.documentationSymbols(Locale.ENGLISH, () -> false));
        assertEquals(ProjectLanguageService.SymbolStatus.READY, catalog.status());
        assertTrue(
                catalog.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("project")
                                        && symbol.name().equals("overlayOnly")
                                        && symbol.target().text().equals(text)));
        final var savedResult =
                await(service.workspaceSymbolsEditor("savedOnly", () -> false))
                        .symbols()
                        .getFirst()
                        .target();
        assertEquals(raw, savedResult.text());
        assertEquals(position(0, saved.indexOf("savedOnly")), savedResult.start());
        assertEquals(
                position(0, saved.indexOf("savedOnly") + "savedOnly".length()), savedResult.end());
        assertInstanceOf(ProjectSourceReader.SolutionSource.class, savedResult.request());
        assertEquals(CODE, Files.readString(source));
        assertEquals(raw, Files.readString(unopened));

        editor.replace(draft.revision(), 0, 0, "// newer\n");
        assertEquals(
                ProjectLanguageService.SymbolStatus.STALE,
                await(service.documentSymbolsEditor(draft, () -> false)).status());
        assertThrows(
                CancellationException.class,
                () -> await(service.workspaceSymbolsEditor("", () -> true)));
    }

    @Test
    void consultedSymbolsKeepInstalledIdentityAndExpireAChangedLocalSnapshot() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var request = installed(ProjectBundledSources.Family.SDK, "gfx", "mod.barrel");
        final var snapshot = read(request);
        try (final var view = openView(request, snapshot)) {
            final var result = await(view.documentSymbols(() -> false));
            assertEquals(
                    ProjectLanguageService.SymbolStatus.READY, result.status(), result::toString);
            final var symbol =
                    result.symbols().stream()
                            .filter(item -> item.name().equals("Gfx"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(request, symbol.target().request());
            assertEquals(snapshot.id(), symbol.target().id());
            final var line =
                    symbol.target().text().lines().toList().get(symbol.target().start().line());
            assertEquals(
                    "Gfx",
                    line.substring(
                            symbol.target().start().character(),
                            symbol.target().end().character()));
        }

        final var local = new ProjectSourceReader.FileEntry("src/main.pbs");
        try (final var view = openView(local, read(local))) {
            final var symbols = await(view.documentSymbols(() -> false));
            assertEquals(ProjectLanguageService.SymbolStatus.READY, symbols.status());
            assertFalse(symbols.symbols().isEmpty());
            assertEquals(local, symbols.symbols().getFirst().target().request());
            Files.writeString(source, "// changed\n" + CODE);
            assertEquals(
                    ProjectLanguageService.SymbolStatus.STALE,
                    await(view.documentSymbols(() -> false)).status());
        }
    }

    @Test
    void documentationCatalogIncludesUnimportedSdkAndProjectDeclarations() throws Exception {
        Files.writeString(
                source,
                "[Doc(markdown = \"\"\"Private overload\"\"\")] fn helper(x: int) -> int { return x; }\n"
                        + "[Doc(markdown = \"\"\"Project exclusive phrase\"\"\")] fn helper() -> int { return 1; }\n"
                        + "[Doc(markdown = \"\"\"Internal phrase\"\"\")] fn secret() -> int { return 2; }\n"
                        + "fn main() -> int { return helper(); }\n[Frame] fn frame() -> void {}\n");
        final var result =
                awaitDocumentationCatalog(
                        session.language().documentationSymbols(Locale.ENGLISH, () -> false));
        assertEquals(ProjectLanguageService.SymbolStatus.READY, result.status());
        assertFalse(result.partial(), "The installed catalogue should load completely");
        assertTrue(
                result.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("project")
                                        && symbol.name().equals("helper")
                                        && symbol.publicApi()
                                        && symbol.markdown().contains("Project exclusive phrase")));
        assertTrue(
                result.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("project")
                                        && symbol.name().equals("helper")
                                        && !symbol.publicApi()
                                        && symbol.markdown().contains("Private overload")),
                () ->
                        result.symbols().stream()
                                .filter(symbol ->
                                        symbol.origin().equals("project")
                                                && symbol.name().equals("helper"))
                                .map(symbol ->
                                        List.of(
                                                symbol.publicApi(),
                                                symbol.target().start(),
                                                symbol.markdown()))
                                .toList()
                                .toString());
        assertTrue(
                result.symbols().stream()
                        .noneMatch(symbol ->
                                symbol.target().path().endsWith("mod.barrel")
                                        && symbol.publicApi()),
                "Barrel navigation entries must not create duplicate reference pages");
        assertTrue(
                result.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("project")
                                        && symbol.name().equals("secret")
                                        && !symbol.publicApi()
                                        && symbol.markdown().contains("Internal phrase")),
                "Internal documentation must remain available for contextual lookup");
        assertTrue(
                result.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("project")
                                        && symbol.name().equals("main")
                                        && symbol.publicApi()
                                        && symbol.markdown().isBlank()));
        assertTrue(result.symbols().stream().anyMatch(symbol -> symbol.origin().equals("core")));
        final var pan =
                result.symbols().stream()
                        .filter(symbol ->
                                symbol.origin().equals("sdk")
                                        && symbol.qualifiedName().equals("LowAudio.set_pan")
                                        && symbol.markdown().contains("stereo position"))
                        .findFirst()
                        .orElseThrow();
        assertInstanceOf(ProjectSourceReader.InstalledSource.class, pan.target().request());
        assertFalse(
                pan.publicApi(),
                "LowAudio is module-local even though its bindings are documented");
        assertTrue(
                result.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("sdk")
                                        && symbol.qualifiedName().equals("list._at")
                                        && !symbol.publicApi()));
        final var portuguese =
                awaitDocumentationCatalog(
                        session.language()
                                .documentationSymbols(Locale.forLanguageTag("pt-BR"), () -> false));
        assertTrue(
                portuguese.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.origin().equals("core")
                                        && symbol.qualifiedName().equals("Color.rgb")
                                        && symbol.publicApi()
                                        && symbol.markdown().contains("Cria uma cor opaca")));
        assertThrows(
                CancellationException.class,
                () -> await(session.language().documentationSymbols(Locale.ENGLISH, () -> true)));
    }

    @Test
    void behaviourDefinitionFindsProjectAndInstalledStructs() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var game = Files.createDirectories(root.resolve("src/game"));
        Files.writeString(game.resolve("main.pbs"), "rom BeaconDef {}\n");
        Files.writeString(game.resolve("actors.pbs"), "declare struct Beacon() {}\n");
        Files.writeString(game.resolve("mod.barrel"), "pub struct Beacon;\n");
        var result =
                await(session.language().behaviourDefinition("@app:game", "Beacon", () -> false));
        assertEquals(DefinitionStatus.FOUND, result.status(), result::toString);
        assertEquals("src/game/actors.pbs", result.targets().getFirst().path());
        assertInstanceOf(
                ProjectSourceReader.SolutionSource.class, result.targets().getFirst().request());
        Files.writeString(
                game.resolve("actors.pbs"), "\ufeff// á 😀\r\ndeclare struct Beacon() {}\r\n");
        var bom = await(session.language().behaviourDefinition("@app:game", "Beacon", () -> false));
        assertEquals(DefinitionStatus.FOUND, bom.status(), bom::toString);
        assertEquals(Files.readString(game.resolve("actors.pbs")), bom.targets().getFirst().text());
        assertEquals(position(1, 15), bom.targets().getFirst().start());
        var document =
                new ProjectDocuments.Document(
                        "source",
                        "src/game/actors.pbs",
                        "pbs",
                        UUID.randomUUID(),
                        1,
                        "// unsaved\ndeclare struct Beacon() {}\n",
                        true,
                        true);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(document));
        var overlay =
                await(session.language().behaviourDefinition("@app:game", "Beacon", () -> false));
        assertEquals(DefinitionStatus.FOUND, overlay.status(), overlay::toString);
        assertEquals(document.text(), overlay.targets().getFirst().text());
        assertEquals(1, overlay.targets().getFirst().start().line());

        var builtin =
                await(
                        session.language()
                                .behaviourDefinition("@core:scene/ui", "GlyphUI", () -> false));
        assertEquals(DefinitionStatus.FOUND, builtin.status(), builtin::toString);
        assertEquals("scene/ui/main.pbs", builtin.targets().getFirst().path());
        assertInstanceOf(
                ProjectSourceReader.InstalledSource.class, builtin.targets().getFirst().request());
        assertEquals(
                DefinitionStatus.UNAVAILABLE,
                await(session.language().behaviourDefinition("@app:other", "Beacon", () -> false))
                        .status());
    }

    @Test
    void behaviourDefinitionFindsAdmittedDependencyReadOnly() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var dependency = Files.createDirectories(root.resolve(".workspace/repos/lib"));
        Files.writeString(root.resolve(".workspace/repos/registry.json"), "{}");
        var manifest = json.readTree(root.resolve("prometeu.json").toFile());
        ((ObjectNode) manifest)
                .putArray("dependencies")
                .addObject()
                .put("path", ".workspace/repos/lib");
        json.writeValue(root.resolve("prometeu.json").toFile(), manifest);
        Files.writeString(
                dependency.resolve("prometeu.json"),
                """
                {"name":"lib","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var module = Files.createDirectories(dependency.resolve("src/shared"));
        Files.writeString(module.resolve("actor.pbs"), "declare struct Enemy() {}\n");
        Files.writeString(module.resolve("mod.barrel"), "pub struct Enemy;\n");
        var result =
                await(session.language().behaviourDefinition("@lib:shared", "Enemy", () -> false));
        var layout = ProjectDependencyRoots.layoutForProject(root);
        var depReader = new CompilerProjectSourceReader(catalog.openProject(root));
        var request =
                new ProjectSourceReader.SolutionSource(
                        ProjectOrganization.DocumentRef.forPath(module.resolve("actor.pbs"))
                                .value());
        var observed = depReader.read(request, () -> false);
        assertEquals(
                DefinitionStatus.FOUND,
                result.status(),
                result + " layout=" + layout + " source=" + observed);
        var target = result.targets().getFirst();
        assertEquals(".workspace/repos/lib/src/shared/actor.pbs", target.path());
        var snapshot = (ProjectSourceReader.Snapshot) depReader.read(target.request(), () -> false);
        assertEquals(ProjectSourceReader.Origin.STUDIO_MANAGED, snapshot.origin());
        assertEquals(target.text(), snapshot.text());
    }

    @Test
    void definitionsUseExactEditableAndReadOnlyOriginsWithCurrentOverlayTargets() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var service = session.language();
        final var member = source.resolveSibling("extra.pbs");
        final var saved = "fn extra() -> int { return 1; }\n";
        final var shifted = "// draft\n\n" + saved;
        final var body = "fn main() -> int { let _note = \"😀\"; return extra(); }";
        final var origin = "// observed\r\n" + body + "\r\n[Frame] fn frame() -> void {}\n";
        Files.writeString(source, origin);
        Files.writeString(member, saved);
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn main() -> int;\npub fn extra() -> int;\n");
        final var document =
                new ProjectDocuments.Document(
                        "origin", "src/main.pbs", "pbs", UUID.randomUUID(), 1, origin, false, true);
        final var target =
                new ProjectDocuments.Document(
                        "member",
                        "src/extra.pbs",
                        "pbs",
                        UUID.randomUUID(),
                        1,
                        shifted,
                        true,
                        true);
        final var current = new AtomicReference<>(List.of(document, target));
        language.bindEditorDocuments(catalog.openProject(root), current::get);

        final var reference = position(1, body.indexOf("extra") + 1);
        final var result = await(service.definitionEditor(document, reference, () -> false));
        assertEquals(DefinitionStatus.FOUND, result.status());
        final var definition = result.targets().getFirst();
        assertInstanceOf(ProjectSourceReader.SolutionSource.class, definition.request());
        assertEquals("local:" + member, definition.id());
        assertEquals(shifted, definition.text());
        assertEquals(position(2, 0), definition.start());
        assertEquals(saved, read(definition.request()).text());

        final int emoji = body.indexOf("😀");
        assertEquals(
                DefinitionStatus.INVALID_POSITION,
                await(service.definitionEditor(document, position(1, emoji + 1), () -> false))
                        .status());
        assertEquals(
                DefinitionStatus.INVALID_POSITION,
                await(
                                service.definitionEditor(
                                        document, position(1, body.length() + 1), () -> false))
                        .status());
        assertEquals(
                DefinitionStatus.NO_RESULT,
                await(service.definitionEditor(document, position(0, 0), () -> false)).status());
        assertThrows(
                CancellationException.class,
                () -> await(service.definitionEditor(document, reference, () -> true)));

        // The unbound consultation starts from its admitted disk snapshot.
        current.set(List.of(target));
        assertEquals(
                DefinitionStatus.STALE,
                await(service.definitionEditor(document, reference, () -> false)).status());
        final var file = new ProjectSourceReader.FileEntry("src/main.pbs");
        try (var view = openView(file, read(file))) {
            final var newer =
                    new ProjectDocuments.Document(
                            target.id(),
                            target.path(),
                            target.languageId(),
                            target.binding(),
                            2,
                            "\n" + shifted,
                            true,
                            true);
            current.set(List.of(newer));
            final var readOnly = await(view.definition(reference, () -> false));
            assertEquals(DefinitionStatus.FOUND, readOnly.status());
            assertEquals(position(3, 0), readOnly.targets().getFirst().start());
            assertEquals(newer.text(), readOnly.targets().getFirst().text());
        }
        assertEquals(saved, Files.readString(member));
        assertEquals(origin, Files.readString(source));
    }

    @Test
    void officialInterfaceAllowsReservedDeclarations() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var request = installed(ProjectBundledSources.Family.SDK, "input", "main.pbs");
        try (var view = openView(request, read(request))) {
            assertTrue(view.presentation().diagnosticsAvailable());
            assertTrue(
                    view.presentation().diagnostics().stream()
                            .noneMatch(d -> d.code().equals("E_PARSE_RESERVED_DECLARATION")),
                    view.presentation().diagnostics().toString());
        }
    }

    @Test
    void projectCopyWithOfficialLookingNameStillRejectsBuiltinDeclaration() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        var copy =
                Files.createDirectories(source.getParent().resolve("@stdlib/sdk/input"))
                        .resolve("main.pbs");
        Files.writeString(copy, "declare builtin type LowPad;\n");
        var request = new ProjectSourceReader.FileEntry("src/@stdlib/sdk/input/main.pbs");
        try (var view = openView(request, read(request))) {
            var diagnostic =
                    view.presentation().diagnostics().stream()
                            .filter(d -> d.code().equals("E_PARSE_RESERVED_DECLARATION"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(0, diagnostic.start().line());
        }
    }

    @Test
    void installedDefinitionsOpenThroughTheCanonicalSdkAndCoreCatalogue() throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var pad = "fn pad() -> bool { return Pad.down(Button.A); }";
        final var color = "fn color() -> Color { return Color.rgb(1, 2, 3); }";
        final var draft =
                "import { Pad, Button } from @sdk:input;\nimport { Color } from @core:color;\n"
                        + pad
                        + "\n"
                        + color
                        + "\n"
                        + CODE;
        final var document =
                new ProjectDocuments.Document(
                        "source", "src/main.pbs", "pbs", UUID.randomUUID(), 1, draft, true, true);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(document));
        final var service = session.language();
        final var sdk = installed(ProjectBundledSources.Family.SDK, "input", "main.pbs");
        final var core = installed(ProjectBundledSources.Family.CORE, "color", "main.pbs");
        final var down =
                await(
                        service.definitionEditor(
                                document, position(2, pad.indexOf("down") + 1), () -> false));
        final var colorType =
                await(
                        service.definitionEditor(
                                document, position(3, color.indexOf("Color") + 1), () -> false));
        assertInstalledDefinition(down, sdk, ProjectSourceReader.Origin.SDK);
        assertInstalledDefinition(colorType, core, ProjectSourceReader.Origin.CORE);

        final var gfx = installed(ProjectBundledSources.Family.SDK, "gfx", "main.pbs");
        final var snapshot = read(gfx);
        final var call = "LowGfx.clear(color)";
        final int occurrence = snapshot.text().indexOf(call);
        assertTrue(occurrence >= 0, snapshot.path());
        final int offset = occurrence + "LowGfx.".length();
        final var preceding = snapshot.text().substring(0, offset).split("\\R", -1);
        try (var view = openView(gfx, snapshot)) {
            final var nested =
                    await(
                            view.definition(
                                    position(
                                            preceding.length - 1,
                                            preceding[preceding.length - 1].length()),
                                    () -> false));
            assertInstalledDefinition(nested, gfx, ProjectSourceReader.Origin.SDK);
        }
        assertEquals(CODE, Files.readString(source));
    }

    @Test
    void declarationUsagesUseUnsavedProjectLocationsFromEditableAndInstalledSources()
            throws Exception {
        await(session.automation().finishIntegratedActivity(false));
        final var helper = source.resolveSibling("extra.pbs");
        final var declaration = "fn extra(value: int) -> int { return extra(value); }\n";
        final var idle = "fn unused() -> void {}\n";
        final var saved = declaration + idle;
        Files.writeString(helper, saved);
        final var call = "fn use(color: Color) -> int { Gfx.clear(color); return extra(1); }";
        final var draft =
                """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;

                """
                        + call
                        + "\n"
                        + CODE;
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                """
                pub fn helper() -> int;
                pub fn main() -> int;
                pub fn frame() -> void;
                pub fn use(color: Color) -> int;
                pub fn extra(value: int) -> int;
                pub fn unused() -> void;
                """);
        final var caller =
                new ProjectDocuments.Document(
                        "caller", "src/main.pbs", "pbs", UUID.randomUUID(), 1, draft, true, true);
        final var member =
                new ProjectDocuments.Document(
                        "extra", "src/extra.pbs", "pbs", UUID.randomUUID(), 1, saved, false, true);
        language.bindEditorDocuments(catalog.openProject(root), () -> List.of(caller, member));
        final var service = session.language();
        final var usages =
                await(
                        service.definitionEditor(
                                member, position(0, declaration.indexOf("extra")), () -> false));
        assertEquals(NavigationIntent.USAGES, usages.intent());
        assertEquals(DefinitionStatus.FOUND, usages.status());
        assertEquals(
                Set.of("src/main.pbs", "src/extra.pbs"),
                usages.targets().stream()
                        .map(ProjectLanguageService.DefinitionTarget::path)
                        .collect(Collectors.toSet()));
        assertEquals(2, usages.targets().size(), usages.toString());
        assertTrue(
                usages.targets().stream()
                        .anyMatch(target ->
                                target.text().equals(draft)
                                        && target.start()
                                                .equals(position(3, call.indexOf("extra")))),
                usages.toString());
        final var recursive =
                await(
                        service.definitionEditor(
                                member,
                                position(0, declaration.lastIndexOf("extra")),
                                () -> false));
        assertEquals(NavigationIntent.DEFINITION, recursive.intent());
        assertEquals(DefinitionStatus.FOUND, recursive.status());
        final var unused =
                await(
                        service.definitionEditor(
                                member, position(1, idle.indexOf("unused")), () -> false));
        assertEquals(NavigationIntent.USAGES, unused.intent());
        assertEquals(DefinitionStatus.NO_RESULT, unused.status());

        assertInstalledUsages(
                installed(ProjectBundledSources.Family.SDK, "gfx", "main.pbs"),
                "fn clear(color: Color) -> void\n",
                "fn ".length(),
                caller,
                call.indexOf("clear"));
        assertInstalledUsages(
                installed(ProjectBundledSources.Family.CORE, "color", "main.pbs"),
                "declare builtin type Color",
                "declare builtin type ".length(),
                caller,
                call.indexOf("Color"));
        assertEquals(CODE, Files.readString(source));
        assertEquals(saved, Files.readString(helper));
    }

    private void assertInstalledUsages(
            ProjectSourceReader.InstalledSource installed,
            String declaration,
            int nameOffset,
            ProjectDocuments.Document caller,
            int column)
            throws Exception {
        final var snapshot = read(installed);
        final int index = snapshot.text().indexOf(declaration);
        assertTrue(index >= 0, snapshot.path());
        final var prefix = snapshot.text().substring(0, index + nameOffset).split("\\R", -1);
        try (var view = openView(installed, snapshot)) {
            final var result =
                    await(
                            view.definition(
                                    position(prefix.length - 1, prefix[prefix.length - 1].length()),
                                    () -> false));
            assertEquals(NavigationIntent.USAGES, result.intent());
            assertEquals(DefinitionStatus.FOUND, result.status());
            assertTrue(
                    result.targets().stream()
                            .anyMatch(target ->
                                    target.path().equals(caller.path())
                                            && target.text().equals(caller.text())
                                            && target.start().equals(position(3, column))),
                    result.toString());
        }
    }

    private void assertInstalledDefinition(
            ProjectLanguageService.DefinitionResult result,
            ProjectSourceReader.InstalledSource request,
            ProjectSourceReader.Origin origin) {
        assertEquals(DefinitionStatus.FOUND, result.status());
        final var snapshot = read(request);
        assertEquals(origin, snapshot.origin());
        assertTrue(
                result.targets().stream()
                        .anyMatch(target ->
                                target.request().equals(request)
                                        && target.id().equals(snapshot.id())
                                        && target.text().equals(snapshot.text())),
                result.toString());
    }

    @Test
    void multipleEditorDocumentsShareAnOverlaySnapshotWithoutChangingSavedSources()
            throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        Path extra = source.resolveSibling("extra.pbs");
        Files.writeString(extra, "fn extra() -> int { return 1; }\n");
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\npub fn frame() -> void;\npub fn extra() -> int;\n");
        var editor = session.language();
        editor.query(
                        new ProjectLanguageService.Request(
                                "diagnostics",
                                new ProjectLanguageService.Document(
                                        extra.toUri().toString(),
                                        1,
                                        "fn extra() -> int { return false; }"),
                                Map.of()))
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);
        var main =
                new ProjectLanguageService.Request(
                        "diagnostics",
                        new ProjectLanguageService.Document(source.toUri().toString(), 1, CODE),
                        Map.of());
        var overlaid =
                json.valueToTree(
                        editor.query(main)
                                .toCompletableFuture()
                                .get(10, TimeUnit.SECONDS)
                                .values());
        assertNotEquals(
                "passed",
                overlaid.path("analysis").path("summary").path("validationStatus").asText());
        editor.closeDocument(extra.toUri().toString());
        var saved =
                json.valueToTree(
                        editor.query(main)
                                .toCompletableFuture()
                                .get(10, TimeUnit.SECONDS)
                                .values());
        assertEquals(
                "passed", saved.path("analysis").path("summary").path("validationStatus").asText());
        assertEquals("fn extra() -> int { return 1; }\n", Files.readString(extra));
    }

    @Test
    void secondProjectAndReopenDoNotReuseAuthorityOrOldEditorHandles() throws Exception {
        Path other = Files.createDirectory(temporary.resolve("other"));
        Files.copy(root.resolve("prometeu.json"), other.resolve("prometeu.json"));
        Files.createDirectory(other.resolve("src"));
        Files.copy(source, other.resolve("src/main.pbs"));
        Files.copy(source.resolveSibling("mod.barrel"), other.resolve("src/mod.barrel"));
        var second = factory.openForPlay(catalog.openProject(other));
        assertTrue(second.automation().snapshot().manualAllowed());
        assertThrows(
                ControlDeniedException.class,
                () ->
                        queries.query(
                                other,
                                task,
                                "diagnostics",
                                Map.of("uri", other.resolve("src/main.pbs").toUri().toString())));
        var old = session.language();
        String oldTask = task;
        session.close();
        session = factory.openForPlay(catalog.openProject(root));
        assertTrue(
                old.query(new ProjectLanguageService.Request("workspaceSymbols", null, Map.of()))
                        .toCompletableFuture()
                        .isCompletedExceptionally());
        assertTrue(
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .success());
        task = session.automation().acquire().task().value();
        assertNotEquals(oldTask, task);
        assertThrows(
                ControlDeniedException.class,
                () -> queries.query(root, oldTask, "diagnostics", at(0, 0)));
        assertEquals(
                "passed",
                query("diagnostics", at(0, 0))
                        .path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText());
        assertTrue(second.automation().snapshot().manualAllowed());
        second.close();
    }

    @Test
    void cancellationAndCompletedFutureDoNotPretendTheEditorWorkerTerminated() throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        holdContext = true;
        var editor = session.language();
        var request = new ProjectLanguageService.Request("workspaceSymbols", null, Map.of());
        var running = editor.query(request).toCompletableFuture();
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        assertTrue(analysisThread.startsWith("studio-editor-language-"));
        var queued = new ArrayList<CompletableFuture<ProjectLanguageService.Result>>();
        for (int i = 0; i < 20; i++) queued.add(editor.query(request).toCompletableFuture());
        assertTrue(
                queued.stream().anyMatch(CompletableFuture::isCompletedExceptionally),
                "Admission must be bounded");
        running.cancel(true);
        assertTrue(running.isDone());
        assertThrows(
                IllegalStateException.class,
                session::close,
                "Cancelled response cannot prove a retained worker stopped");
        assertFalse(session.automation().snapshot().manualAllowed());
        holdContext = false;
        resume.countDown();
        session.close();
        assertTrue(queued.stream().allMatch(CompletableFuture::isDone));
        assertTrue(editor.query(request).toCompletableFuture().isCompletedExceptionally());
    }

    @Test
    void resultFromSupersededEditorSnapshotIsRejectedAfterAnalysis() throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        holdContext = true;
        var editor = session.language();
        String uri = source.toUri().toString();
        var first =
                editor.query(
                                new ProjectLanguageService.Request(
                                        "diagnostics",
                                        new ProjectLanguageService.Document(uri, 1, CODE),
                                        Map.of()))
                        .toCompletableFuture();
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        var next =
                editor.query(
                                new ProjectLanguageService.Request(
                                        "diagnostics",
                                        new ProjectLanguageService.Document(uri, 2, CODE + "\n"),
                                        Map.of()))
                        .toCompletableFuture();
        holdContext = false;
        resume.countDown();
        assertThrows(ExecutionException.class, () -> first.get(10, TimeUnit.SECONDS));
        assertEquals(
                2,
                json.valueToTree(next.get(10, TimeUnit.SECONDS).values())
                        .path("context")
                        .path("document")
                        .path("version")
                        .asInt());
    }

    @Test
    void readOnlyLocalViewsUseTheObservedRevisionAndKeepEditorDraftsSeparate() throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        final var mainRequest = new ProjectSourceReader.FileEntry("src/main.pbs");
        final var mainCall = "fn main() -> int { return helper(); }";
        final var sourceText =
                "\ufeff// 😀\r\nfn helper() -> int { return 1; }\r"
                        + mainCall
                        + "\nfn broken() -> int { return false; }\r[Frame] fn frame() -> void {}\n";
        Files.writeString(source, sourceText);
        final var snapshot = read(mainRequest);
        assertTrue(snapshot.format().utf8Bom());
        assertEquals(ProjectSourceReader.LineEndings.MIXED, snapshot.format().lineEndings());

        final var extra =
                Files.writeString(
                        source.resolveSibling("extra.pbs"), "fn extra() -> int { return 1; }\n");
        final var languageService = session.language();
        await(
                languageService.query(
                        new ProjectLanguageService.Request(
                                "diagnostics",
                                new ProjectLanguageService.Document(
                                        extra.toUri().toString(), 1, "fn extra( {"),
                                Map.of())));

        final var callStart = mainCall.indexOf("helper");
        try (var view = openView(mainRequest, snapshot)) {
            final var presentation = view.presentation();
            final var provider =
                    FrontendRegistryService.require("pbs")
                            .specification()
                            .getSemanticPresentation();
            assertEquals("pbs-default", presentation.defaultThemeId());
            assertEquals(
                    List.of(
                            ProjectLanguageService.ThemeTone.DARK,
                            ProjectLanguageService.ThemeTone.LIGHT),
                    presentation.themes().stream()
                            .map(ProjectLanguageService.ViewTheme::tone)
                            .toList());
            for (final var theme : presentation.themes()) {
                final var authored =
                        provider.themes().stream()
                                .filter(entry -> entry.themeId().equals(theme.id()))
                                .findFirst()
                                .orElseThrow();
                assertEquals(
                        Set.copyOf(provider.semanticKeys()), theme.stylesBySemanticKey().keySet());
                assertEquals(
                        authored.editorPalette().selectionBackground(),
                        theme.palette().selectionBackground());
                assertEquals(
                        authored.editorPalette().baseForeground(),
                        theme.palette().baseForeground());
                assertEquals(
                        authored.editorPalette().lineNumberForeground(),
                        theme.palette().lineNumberForeground());
                final var authoredKeyword = authored.requireTokenStyle("pbs-keyword");
                assertEquals(
                        authoredKeyword.foreground(),
                        theme.stylesBySemanticKey().get("pbs-keyword").foreground());
            }
            assertTrue(presentation.diagnosticsAvailable());
            assertTrue(
                    presentation.diagnostics().stream()
                            .anyMatch(issue ->
                                    issue.severity() == ProjectLanguageService.Severity.ERROR
                                            && issue.start().line() == 3
                                            && !issue.code().isBlank()),
                    presentation.diagnostics().toString());
            assertTrue(
                    presentation.diagnostics().stream()
                            .noneMatch(issue -> issue.start().line() == 0));
            assertTrue(
                    presentation.spans().stream()
                            .anyMatch(span ->
                                    span.start().equals(position(2, callStart))
                                            && span.end()
                                                    .equals(
                                                            position(
                                                                    2,
                                                                    callStart + "helper".length()))
                                            && span.semanticKey().equals("pbs-function")
                                            && span.style()
                                                    .foreground()
                                                    .equals(providerForeground("pbs-function"))));
            assertTrue(
                    await(view.hover(position(2, callStart + 1))).orElseThrow().contains("helper"));
            assertTrue(
                    await(view.hover(position(0, 4))).isEmpty(),
                    "The column splits the supplementary character");
            assertTrue(await(view.hover(position(99, 0))).isEmpty());
        }

        final var barrel = source.resolveSibling("mod.barrel");
        Files.writeString(
                barrel, Files.readString(barrel) + "pub fn helper(value: int) -> void;\n");
        final var barrelRequest = new ProjectSourceReader.FileEntry("src/mod.barrel");
        try (var view = openView(barrelRequest, read(barrelRequest))) {
            final var symbol = await(view.hover(position(0, 8))).orElseThrow();
            assertTrue(symbol.contains("pub fn helper() -> int;"), symbol);
            assertTrue(symbol.contains("@app"), symbol);
            assertTrue(
                    await(view.hover(position(0, 0))).isEmpty(),
                    "The visibility keyword is not the bound name");
            assertTrue(
                    await(view.hover(position(3, 8))).isEmpty(),
                    "The same name with an unmatched signature is unbound");
            assertTrue(
                    view.presentation().diagnostics().stream()
                            .anyMatch(issue -> issue.start().line() == 3));
            assertTrue(
                    view.presentation().spans().stream()
                            .anyMatch(span ->
                                    span.start().equals(position(3, 14))
                                            && span.end().equals(position(3, 19))
                                            && span.semanticKey().equals("pbs-parameter")));
        }
        assertEquals(
                ControlResult.Status.DIRTY_DOCUMENTS,
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .status());
        languageService.closeDocument(extra.toUri().toString());
        assertTrue(
                session.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .success());
        assertEquals("fn extra() -> int { return 1; }\n", Files.readString(extra));
        assertEquals(sourceText, Files.readString(source));
    }

    @Test
    void unimportedInstalledViewsProvideSourceAndBarrelSymbolsAndReleaseTheirGrants()
            throws Exception {
        assertFalse(Files.readString(source).contains("import "));
        final var sdk = installed(ProjectBundledSources.Family.SDK, "gfx", "main.pbs");
        final var sdkSurface = installed(ProjectBundledSources.Family.SDK, "gfx", "mod.barrel");
        final var core = installed(ProjectBundledSources.Family.CORE, "color", "main.pbs");
        final var coreSurface = installed(ProjectBundledSources.Family.CORE, "color", "mod.barrel");
        final var registry = externalRegistry();
        final var initialConsumers = consumerCount(registry);

        assertInstalledSymbol(sdk, "LowGfx.clear", "clear", "clear");
        assertInstalledSymbol(sdkSurface, "mod host LowGfx", "LowGfx", "mod host LowGfx;");
        assertInstalledSymbol(core, "declare builtin type Color", "Color", "Color");
        assertInstalledSymbol(coreSurface, "pub struct Color", "Color", "pub struct Color;");

        final var local = new ProjectSourceReader.FileEntry("src/main.pbs");
        try (var ignored = openView(local, read(local))) {
            assertEquals(
                    initialConsumers,
                    consumerCount(registry),
                    "Closed view consumers must release their grants");
        }
        final var snapshot = read(sdk);
        final var substituted =
                new ProjectSourceReader.Snapshot(
                        snapshot.id(),
                        snapshot.path(),
                        snapshot.origin(),
                        snapshot.languageId(),
                        snapshot.text(),
                        new ProjectSourceReader.Format(
                                snapshot.format().utf8Bom(),
                                snapshot.format().lineEndings(),
                                snapshot.format().finalTerminator(),
                                "0".repeat(64),
                                snapshot.format().byteCount()));
        assertTrue(await(session.language().openView(sdk, substituted, () -> false)).isEmpty());
        assertTrue(
                await(
                                session.language()
                                        .openView(
                                                new ProjectSourceReader.InstalledSource(
                                                        snapshot.path()),
                                                snapshot,
                                                () -> false))
                        .isEmpty());

        final var observedGrant = new AtomicBoolean();
        final var cancelled =
                session.language()
                        .openView(
                                sdk,
                                snapshot,
                                () -> {
                                    final var acquired = consumerCount(registry) > initialConsumers;
                                    if (acquired) observedGrant.set(true);
                                    return acquired;
                                });
        assertThrows(CancellationException.class, () -> await(cancelled));
        assertTrue(
                observedGrant.get(), "Cancellation happens after registering the installed source");
        try (var ignored = openView(local, read(local))) {
            assertEquals(
                    initialConsumers,
                    consumerCount(registry),
                    "Discarding a cancelled view must release its grant");
        }
    }

    @Test
    void queuedViewsAreDiscardedAndOldSessionCannotBindAReopenedProject() throws Exception {
        session.automation().finishIntegratedActivity(false).toCompletableFuture().join();
        final var languageService = session.language();
        final var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        final var old = read(request);
        Files.writeString(source, CODE.replace("return 1", "return 2"));
        assertTrue(await(languageService.openView(request, old, () -> false)).isEmpty());
        final var fresh = read(request);
        holdContext = true;
        final var holding =
                languageService.query(
                        new ProjectLanguageService.Request("workspaceSymbols", null, Map.of()));
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        final var queued =
                languageService.openView(request, fresh, () -> false).toCompletableFuture();
        assertTrue(queued.cancel(true));
        holdContext = false;
        resume.countDown();
        await(holding);
        assertThrows(CancellationException.class, () -> await(queued));

        final var closedSession = session;
        final var closingView = openView(request, fresh);
        session.close();
        session = factory.openForPlay(catalog.openProject(root));
        try (closingView;
                var reopened = openView(request, fresh)) {
            assertTrue(reopened.presentation().diagnosticsAvailable());
            assertThrows(ExecutionException.class, () -> await(closingView.hover(position(0, 4))));
            assertTrue(
                    await(closedSession.language().openView(request, fresh, () -> false))
                            .isEmpty());
            assertThrows(
                    ExecutionException.class,
                    () -> await(languageService.openView(request, fresh, () -> false)));
        }
    }

    @Test
    void pongViewsUseCurrentArenaPlayAndOpenAlreadyImportedSources() throws Exception {
        final var copy = temporary.resolve("pong");
        GameProjectFixture.copy(GameProjectFixture.sample("pong"), copy);
        session.close();
        session = factory.openForPlay(catalog.openProject(copy));
        final var flow = new ProjectSourceReader.FileEntry("src/game/court.pbs");
        final var observed = read(flow);
        assertTrue(observed.text().contains("from @sdk:gfx"));
        assertTrue(observed.text().contains("from @core:color"));
        assertTrue(observed.text().contains("from @core:scene;"));
        try (var view = openView(flow, observed)) {
            assertTrue(view.presentation().diagnosticsAvailable());
            assertTrue(
                    view.presentation().diagnostics().isEmpty(),
                    view.presentation().diagnostics().toString());
        }

        final var saved =
                language.savedQueries()
                        .query(
                                new TaskIdentity(copy, "pong-diagnostics"),
                                "diagnostics",
                                Map.of(
                                        "uri",
                                        copy.resolve("src/game/court.pbs").toUri().toString()));
        assertTrue(json.valueToTree(saved).path("result").isEmpty());
        assertEquals(
                "passed",
                json.valueToTree(saved)
                        .path("analysis")
                        .path("summary")
                        .path("validationStatus")
                        .asText());

        final var gfx = installed(ProjectBundledSources.Family.SDK, "gfx", "main.pbs");
        assertInstalledSymbol(gfx, "LowGfx.clear", "clear", "clear");
        assertInstalledSymbol(
                installed(ProjectBundledSources.Family.SDK, "gfx", "mod.barrel"),
                "mod host LowGfx",
                "LowGfx",
                "mod host LowGfx;");
        assertInstalledSymbol(
                installed(ProjectBundledSources.Family.CORE, "color", "main.pbs"),
                "declare builtin type Color",
                "Color",
                "Color");
        assertInstalledSymbol(
                installed(ProjectBundledSources.Family.CORE, "color", "mod.barrel"),
                "pub struct Color",
                "Color",
                "pub struct Color;");
        final var sdk = read(gfx);
        assertTrue(
                await(
                                session.language()
                                        .openView(
                                                new ProjectSourceReader.InstalledSource(sdk.path()),
                                                sdk,
                                                () -> false))
                        .isEmpty());

        final var composition = copy.resolve("scenes/.play.json");
        Files.writeString(composition, "{invalid");
        assertThrows(
                ExecutionException.class,
                () -> await(session.language().openView(flow, observed, () -> false)));
        Files.delete(composition);
        try (var view = openView(flow, observed)) {
            assertTrue(view.presentation().diagnosticsAvailable());
            assertTrue(
                    view.presentation().diagnostics().stream()
                            .noneMatch(
                                    issue -> issue.code().equals("E_SEM_MISSING_PROJECT_FRAME")));
        }
        assertEquals(observed, read(flow));
        assertFalse(
                Files.exists(composition),
                "Language analysis must not publish the inferred Play composition");
    }

    @Test
    void projectsWithoutArenaPlayStillReportAMissingFrame() throws Exception {
        final var noFrame = CODE.replace("[Frame] fn frame() -> void {}\n", "");
        Files.writeString(source, noFrame);
        final var barrel = source.resolveSibling("mod.barrel");
        Files.writeString(
                barrel, Files.readString(barrel).replace("pub fn frame() -> void;\n", ""));
        final var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        try (var view = openView(request, read(request))) {
            assertTrue(view.presentation().diagnosticsAvailable());
            assertTrue(
                    view.presentation().diagnostics().stream()
                            .anyMatch(issue ->
                                    issue.severity() == ProjectLanguageService.Severity.ERROR
                                            && issue.code().equals("E_SEM_MISSING_PROJECT_FRAME")));
        }
        assertEquals(noFrame, Files.readString(source));
    }

    private ProjectSourceReader.InstalledSource installed(
            ProjectBundledSources.Family family, String module, String file) {
        final var source =
                new CompilerProjectBundledSources(session.projectReference())
                        .scan(() -> false).roots().stream()
                                .filter(root -> root.family() == family)
                                .flatMap(root -> root.modules().stream())
                                .filter(entry -> entry.pathSegments().equals(List.of(module)))
                                .flatMap(entry -> entry.sources().stream())
                                .filter(entry -> entry.name().equals(file))
                                .findFirst()
                                .orElseThrow();
        return new ProjectSourceReader.InstalledSource(source.id());
    }

    private void assertInstalledSymbol(
            ProjectSourceReader.InstalledSource request,
            String lineFragment,
            String name,
            String expectedHover)
            throws Exception {
        final var snapshot = read(request);
        final var text = snapshot.text();
        final int line = text.indexOf(lineFragment);
        assertTrue(line >= 0, snapshot.path());
        final int index = line + lineFragment.lastIndexOf(name);
        final var before = text.substring(0, index).split("\\R", -1);
        final var start = position(before.length - 1, before[before.length - 1].length());
        try (var view = openView(request, snapshot)) {
            final var presentation = view.presentation();
            assertTrue(presentation.diagnosticsAvailable(), snapshot.path());
            assertTrue(
                    presentation.spans().stream()
                                    .map(span -> span.style().foreground())
                                    .distinct()
                                    .count()
                            > 1,
                    snapshot.path());
            assertTrue(
                    presentation.spans().stream()
                            .anyMatch(span ->
                                    span.start().equals(start)
                                            && span.end().character()
                                                    == start.character() + name.length()),
                    snapshot.path());
            final var hover =
                    await(view.hover(position(start.line(), start.character() + 1))).orElseThrow();
            assertTrue(hover.contains(expectedHover), hover);
        }
        assertEquals(snapshot, read(request));
    }

    private ProjectSourceReader.Snapshot read(ProjectSourceReader.Request request) {
        return assertInstanceOf(
                ProjectSourceReader.Snapshot.class,
                new CompilerProjectSourceReader(session.projectReference())
                        .read(request, () -> false));
    }

    private ProjectLanguageService.ReadOnlyView openView(
            ProjectSourceReader.Request request, ProjectSourceReader.Snapshot snapshot)
            throws Exception {
        return await(session.language().openView(request, snapshot, () -> false)).orElseThrow();
    }

    private static ProjectLanguageService.Position position(int line, int character) {
        return new ProjectLanguageService.Position(line, character);
    }

    // Building the full PBS documentation corpus can take longer under concurrent verification
    // load.
    private static <T> T awaitDocumentationCatalog(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(60, TimeUnit.SECONDS);
    }

    private static <T> T await(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(15, TimeUnit.SECONDS);
    }

    private static String providerForeground(String key) {
        return FrontendRegistryService.require("pbs")
                .specification()
                .getSemanticPresentation()
                .defaultTheme()
                .tokenStyles()
                .stream()
                .filter(style -> style.semanticKey().equals(key))
                .findFirst()
                .orElseThrow()
                .foreground();
    }

    private ExternalSourceRegistry externalRegistry() throws ReflectiveOperationException {
        final var projects = (Map<?, ?>) field(language, "projects");
        return (ExternalSourceRegistry) field(projects.get(root), "sources");
    }

    private static int consumerCount(ExternalSourceRegistry registry) {
        synchronized (registry) {
            try {
                return ((Map<?, ?>) field(registry, "consumers")).size();
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        final var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
