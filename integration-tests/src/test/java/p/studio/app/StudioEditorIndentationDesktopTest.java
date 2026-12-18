package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.InputMethodHighlight;
import javafx.scene.input.InputMethodTextRun;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioEditorIndentationDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    @Test
    void codeSharesProjectIndentationAcrossTypingFormattingWarningsAndRecovery() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var heldFormat = new AtomicReference<CompletableFuture<Void>>();
        var computedFormat = new LinkedBlockingQueue<String>();
        try (var operations = Executors.newSingleThreadExecutor();
                var backend =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper)) {
            var lsp =
                    new LspLifecyclePort() {
                        @Override
                        public void boot(ProjectReference ref) {
                            backend.boot(ref);
                        }

                        @Override
                        public void shutdown(ProjectReference ref) {
                            backend.shutdown(ref);
                        }

                        @Override
                        public void bindEditorDocuments(
                                ProjectReference ref,
                                Supplier<List<ProjectDocuments.Document>> docs) {
                            backend.bindEditorDocuments(ref, docs);
                        }

                        @Override
                        public ProjectLanguageService language(ProjectReference ref) {
                            var provider = backend.language(ref);
                            return new ProjectLanguageService() {
                                @Override
                                public CompletionStage<Result> query(Request request) {
                                    return provider.query(request);
                                }

                                @Override
                                public Optional<ViewPresentation> editorLexicalPresentation(
                                        ProjectDocuments.Document revision,
                                        BooleanSupplier cancelled) {
                                    return provider.editorLexicalPresentation(revision, cancelled);
                                }

                                @Override
                                public Optional<EditorLayout> editorLayout(
                                        ProjectDocuments.Document revision,
                                        BooleanSupplier cancelled) {
                                    assertFalse(Platform.isFxApplicationThread());
                                    return provider.editorLayout(revision, cancelled);
                                }

                                @Override
                                public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                        ProjectDocuments.Document revision,
                                        BooleanSupplier cancelled) {
                                    return provider.openEditorView(revision, cancelled);
                                }

                                @Override
                                public CompletionStage<Optional<String>> formatEditor(
                                        ProjectDocuments.Document revision,
                                        EditorIndentationSetup indentation,
                                        BooleanSupplier cancelled) {
                                    assertFalse(Platform.isFxApplicationThread());
                                    var hold = heldFormat.get();
                                    var result =
                                            provider.formatEditor(revision, indentation, cancelled);
                                    return hold == null
                                            ? result
                                            : result.thenCompose(formatted -> {
                                                computedFormat.add(formatted.orElseThrow());
                                                return hold.thenApply(ignored -> formatted);
                                            });
                                }
                            };
                        }
                    };
            try (var sessions =
                            new StudioApplicationConfiguration()
                                    .projectSessionFactory(
                                            new ProjectLocalStudioStateStore(mapper),
                                            setups,
                                            lsp,
                                            access,
                                            new ExecutorOperationExecutor(operations),
                                            p.studio.api.automation.AutomationConnectionLifecycle
                                                    .none(),
                                            p.studio.api.automation.AgentIntegrationPreparation
                                                    .unavailable(),
                                            null,
                                            null,
                                            null);
                    var h =
                            launch(
                                    catalog,
                                    known,
                                    setups,
                                    windows,
                                    noRuntimeSettings(),
                                    null,
                                    sessions)) {
                try {
                    for (var indentation :
                            List.of(
                                    new EditorIndentationSetup("spaces", 2),
                                    new EditorIndentationSetup("spaces", 8),
                                    new EditorIndentationSetup("tabs", 5))) {
                        int width = indentation.width();
                        String prefix = indentation.tabInsertion();
                        var ref =
                                catalog.createProject(
                                        new ProjectCreationRequest(
                                                "Indentation " + width,
                                                catalog.projectsRoot(),
                                                "pbs",
                                                1,
                                                ProjectTarget.Game,
                                                "src",
                                                width,
                                                null));
                        if (indentation.usesTabs()) {
                            setups.save(ref, new ProjectLocalStudioSetup(null, indentation));
                        }
                        var file = ref.rootPath().resolve("src/main.pbs");
                        String original =
                                "fn main() -> int {\nreturn 1;\n}\n[Frame] fn frame() -> void {}\n";
                        String formatted = original.replace("return 1;", prefix + "return 1;");
                        Files.writeString(file, original);
                        Files.writeString(
                                file.resolveSibling("mod.barrel"),
                                "pub fn main() -> int;\npub fn frame() -> void;\n");
                        String burstSource = "fn burst() ";
                        String closeSource = "fn closes() {\n" + prefix;
                        Files.writeString(file.resolveSibling("burst.pbs"), burstSource);
                        Files.writeString(file.resolveSibling("closes.pbs"), closeSource);
                        openCode(h, ref);
                        fire(h.stage, "code-show-problems");
                        var files = showFilesForOpening(h);
                        var editor = openAuthoringDocument(h.stage, files, "main.pbs");
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                        .getScene()
                                                        .lookup("#code-command-format")
                                                        .isDisabled()
                                                && codeProblemsCount(h.stage, 1)));
                        if (width == 2) {
                            capture(h.stage, "code-project-indentation-warning-before");
                            var hold = new CompletableFuture<Void>();
                            heldFormat.set(hold);
                            fire(h.stage, "code-command-format");
                            assertEquals(formatted, computedFormat.poll(8, TimeUnit.SECONDS));
                            fx(() -> {
                                replaceEditorText(editor, 0, 0, "// accepted later\n");
                                editorCall(editor, "undo");
                                assertEquals(original, editorText(editor));
                                return null;
                            });
                            heldFormat.set(null);
                            hold.complete(null);
                            await(() ->
                                    fx(() ->
                                            !h.stage
                                                            .getScene()
                                                            .lookup("#code-command-format")
                                                            .isDisabled()
                                                    && codeProblemsCount(h.stage, 1)));
                            assertEquals(original, fx(() -> editorText(editor)));

                            var caretHold = new CompletableFuture<Void>();
                            heldFormat.set(caretHold);
                            fire(h.stage, "code-command-format");
                            assertEquals(formatted, computedFormat.poll(8, TimeUnit.SECONDS));
                            fx(() -> {
                                selectEditorRange(editor, 1, 1);
                                return null;
                            });
                            heldFormat.set(null);
                            caretHold.complete(null);
                            await(() ->
                                    fx(() ->
                                            !h.stage
                                                    .getScene()
                                                    .lookup("#code-command-format")
                                                    .isDisabled()));
                            assertEquals(original, fx(() -> editorText(editor)));
                        }
                        int selected = original.indexOf("return");
                        fx(() -> {
                            selectEditorRange(editor, selected + 6, selected);
                            return null;
                        });
                        fire(h.stage, "code-command-format");
                        await(() ->
                                fx(() ->
                                        formatted.equals(editorText(editor))
                                                && codeProblemsCount(h.stage, 0)));
                        fx(() -> {
                            assertEquals(
                                    selected + prefix.length(),
                                    editorCall(editor, "getCaretPosition"));
                            assertEquals(
                                    selected + prefix.length() + 6,
                                    editorCall(editor, "getAnchor"));
                            editorCall(editor, "undo");
                            assertEquals(original, editorText(editor));
                            editorCall(editor, "redo");
                            assertEquals(formatted, editorText(editor));
                            return null;
                        });
                        if (width == 2) {
                            await(() -> fx(() -> codeProblemsCount(h.stage, 0)));
                            capture(h.stage, "code-project-indentation-formatted-after");
                        }
                        if (indentation.usesTabs()) {
                            await(() ->
                                    fx(() -> {
                                        var flows =
                                                editor.lookupAll(".paragraph-text").stream()
                                                        .filter(
                                                                javafx.scene.text.TextFlow.class
                                                                        ::isInstance)
                                                        .map(javafx.scene.text.TextFlow.class::cast)
                                                        .filter(Node::isVisible)
                                                        .toList();
                                        return !flows.isEmpty()
                                                && flows.stream()
                                                        .allMatch(
                                                                flow -> flow.getTabSize() == width);
                                    }));
                            capture(h.stage, "code-project-indentation-tabs");
                        }

                        var burst = openAuthoringDocument(h.stage, files, "burst.pbs");
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                .getScene()
                                                .lookup("#code-command-format")
                                                .isDisabled()));
                        var closer = openAuthoringDocument(h.stage, files, "closes.pbs");
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                .getScene()
                                                .lookup("#code-command-format")
                                                .isDisabled()));
                        fx(() -> {
                            selectEditorRange(closer, closeSource.length(), closeSource.length());
                            typeEditorCharacter(closer, "}");
                            assertEquals("fn closes() {\n}", editorText(closer));
                            editorCall(closer, "undo");
                            assertEquals(closeSource, editorText(closer));
                            editorCall(closer, "redo");
                            assertEquals("fn closes() {\n}", editorText(closer));
                            openDocumentTabs(h.stage).getSelectionModel().select(1);
                            assertSame(burst, activeDocumentEditor(h.stage));
                            selectEditorRange(burst, burstSource.length(), burstSource.length());
                            typeEditorCharacter(burst, "{");
                            pressEditorEnter(burst);
                            assertEquals(burstSource + "{\n" + prefix, editorText(burst));
                            editorCall(burst, "undo");
                            assertEquals(burstSource + "{", editorText(burst));
                            editorCall(burst, "redo");
                            assertEquals(burstSource + "{\n" + prefix, editorText(burst));
                            return null;
                        });
                        var dependencies =
                                awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
                        filterDocumentTree(dependencies, "SDK/gfx");
                        var installed = selectDocumentLeafInFilteredTree(dependencies, "main.pbs");
                        fx(() -> {
                            doubleClickSource(installed);
                            return null;
                        });
                        await(() ->
                                fx(() ->
                                        documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                                                && visibleInWindow(activeDocumentEditor(h.stage))));
                        String installedText = installedResource("sdk/gfx/main.pbs");
                        fx(() -> {
                            var readOnly = activeDocumentEditor(h.stage);
                            assertTrue(
                                    h.stage.getScene().lookup("#code-command-format").isDisabled());
                            assertEditorResistsPaste(readOnly, installedText);
                            return null;
                        });
                        if (width == 2) capture(h.stage, "code-project-indentation-readonly");

                        fire(h.stage, "code-command-new");
                        var draft = fx(() -> activeDocumentEditor(h.stage));
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                .getScene()
                                                .lookup("#code-command-format")
                                                .isDisabled()));
                        fx(() -> {
                            replaceEditorText(draft, 0, 0, "fn draft() {\nreturn;\n}");
                            return null;
                        });
                        await(() -> fx(() -> codeProblemsCount(h.stage, 1)));
                        if (width == 2) capture(h.stage, "code-project-indentation-draft-warning");
                        fx(() -> {
                            draft.fireEvent(
                                    new InputMethodEvent(
                                            InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                                            List.of(
                                                    new InputMethodTextRun(
                                                            "compose",
                                                            InputMethodHighlight.UNSELECTED_RAW)),
                                            "",
                                            7));
                            assertTrue(
                                    h.stage.getScene().lookup("#code-command-format").isDisabled());
                            draft.fireEvent(
                                    new InputMethodEvent(
                                            InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                                            List.of(),
                                            "",
                                            0));
                            return null;
                        });
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                .getScene()
                                                .lookup("#code-command-format")
                                                .isDisabled()));
                        String draftBefore = fx(() -> editorText(draft));
                        fire(h.stage, "code-command-format");
                        await(() ->
                                fx(() ->
                                        editorText(draft).contains("\n" + prefix + "return;")
                                                && codeProblemsCount(h.stage, 0)));
                        assertNotEquals(draftBefore, fx(() -> editorText(draft)));
                        String formattedDraft = fx(() -> editorText(draft));
                        await(() -> recoveryCheckpointConfirmed(h));
                        assertEquals(original, Files.readString(file));
                        var checkpoint = ref.rootPath().resolve(".studio/document-recovery-v1.bin");
                        var recovery = Files.readAllBytes(checkpoint);
                        discardDocumentsForTeardown(h);
                        if (width == 2) {
                            Files.write(checkpoint, recovery);
                            openCode(h, ref);
                            await(() ->
                                    fx(() ->
                                            activeDocumentEditor(h.stage) != null
                                                    && formattedDraft.equals(
                                                            editorText(
                                                                    activeDocumentEditor(
                                                                            h.stage)))));
                            assertEquals(original, Files.readString(file));
                            discardDocumentsForTeardown(h);
                        }
                    }
                } finally {
                    var hold = heldFormat.getAndSet(null);
                    if (hold != null) hold.complete(null);
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private static void typeEditorCharacter(Node editor, String character) {
        editor.fireEvent(
                new KeyEvent(
                        KeyEvent.KEY_TYPED,
                        character,
                        character,
                        KeyCode.UNDEFINED,
                        false,
                        false,
                        false,
                        false));
    }
}
