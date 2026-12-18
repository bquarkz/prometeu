package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.control.ToggleButton;
import javafx.scene.text.Text;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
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
class StudioEditorHighlightingDesktopTest extends StudioDesktopWindowSupport {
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
    void codeRefreshesLexicalColorsAndSchedulesSemanticWorkDuringContinuousTyping()
            throws Exception {
        record Admission(
                int revision,
                CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>> result) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var ref =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Live input",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var target = ref.rootPath().resolve("src/main.pbs");
        var code = "fn main() -> int { return 1 + missing; }\n[Frame] fn frame() -> void {}\n";
        var missing = " + missing";
        var comment = "// new comment ";
        Files.writeString(target, code);
        Files.writeString(
                target.resolveSibling("mod.barrel"),
                "pub fn main() -> int;\npub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var admissions = new LinkedBlockingQueue<Admission>();
        var held = new CopyOnWriteArrayList<Admission>();
        var edits = new AtomicInteger();
        var staleClosed = new CountDownLatch(1);
        var admitRealAnalysis = new AtomicBoolean();
        var retainNextAdmission = new AtomicBoolean();
        var baselineRevision = new AtomicInteger(-1);
        var typingFinished = new CompletableFuture<Void>();
        try (var operations = Executors.newSingleThreadExecutor();
                var backend =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper)) {
            var lsp =
                    new LspLifecyclePort() {
                        @Override
                        public void boot(ProjectReference project) {
                            backend.boot(project);
                        }

                        @Override
                        public void shutdown(ProjectReference project) {
                            backend.shutdown(project);
                        }

                        @Override
                        public void bindEditorDocuments(
                                ProjectReference project,
                                Supplier<List<ProjectDocuments.Document>> documents) {
                            backend.bindEditorDocuments(project, documents);
                        }

                        @Override
                        public ProjectLanguageService language(ProjectReference project) {
                            var service = backend.language(project);
                            return new ProjectLanguageService() {
                                @Override
                                public CompletionStage<Result> query(Request request) {
                                    return service.query(request);
                                }

                                @Override
                                public Optional<ViewPresentation> editorLexicalPresentation(
                                        ProjectDocuments.Document source,
                                        BooleanSupplier cancelled) {
                                    assertFalse(Platform.isFxApplicationThread());
                                    return service.editorLexicalPresentation(source, cancelled);
                                }

                                @Override
                                public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                        ProjectDocuments.Document source,
                                        BooleanSupplier cancelled) {
                                    if (baselineRevision.compareAndSet(-1, source.revision())
                                            || admitRealAnalysis.get()) {
                                        return service.openEditorView(source, cancelled);
                                    }
                                    var reply =
                                            retainNextAdmission.getAndSet(false)
                                                    ? new CompletableFuture<
                                                            Optional<ReadOnlyView>>() {
                                                        @Override
                                                        public boolean cancel(boolean interrupt) {
                                                            return false;
                                                        }
                                                    }
                                                    : new CompletableFuture<
                                                            Optional<ReadOnlyView>>();
                                    var admission = new Admission(source.revision(), reply);
                                    held.add(admission);
                                    admissions.add(admission);
                                    return admission.result();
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
                openCode(h, ref);
                fire(h.stage, "code-show-problems");
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "main.pbs");
                var diagnosticsCurrent =
                        javafx.css.PseudoClass.getPseudoClass("diagnostics-current");
                await(() ->
                        fx(() -> {
                            if (!activeDocumentIs(h.stage, "main.pbs", "Project /")) {
                                return false;
                            }
                            var editor = activeDocumentEditor(h.stage);
                            return editor != null
                                    && editor.getPseudoClassStates().contains(diagnosticsCurrent)
                                    && ((ToggleButton)
                                                    h.stage
                                                            .getScene()
                                                            .lookup("#code-show-problems"))
                                            .getAccessibleText()
                                            .equals("Problems: 1");
                        }));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var commentOffset = code.length() - missing.length();
                var input =
                        fx(() -> {
                            assertTrue((Boolean) editorCall(editor, "isEditable"));
                            var timeline = new javafx.animation.Timeline();
                            int start = code.indexOf(missing);
                            timeline.getKeyFrames()
                                    .add(
                                            new javafx.animation.KeyFrame(
                                                    javafx.util.Duration.millis(40),
                                                    event -> {
                                                        try {
                                                            if (edits.get() == 0) {
                                                                replaceEditorText(
                                                                        editor,
                                                                        start,
                                                                        start + missing.length(),
                                                                        "");
                                                                replaceEditorText(
                                                                        editor,
                                                                        commentOffset,
                                                                        commentOffset,
                                                                        comment);
                                                                assertFalse(
                                                                        editor.getPseudoClassStates()
                                                                                .contains(
                                                                                        diagnosticsCurrent));
                                                                assertTrue(
                                                                        diagnosticsLabel(h.stage)
                                                                                .getText()
                                                                                .contains(
                                                                                        "Analyzing"));
                                                            } else {
                                                                int end =
                                                                        editorText(editor).length();
                                                                replaceEditorText(
                                                                        editor, end, end, "x");
                                                            }
                                                            assertFalse(
                                                                    codeStylesAt(editor, 0)
                                                                            .isEmpty(),
                                                                    "Existing foreground survives text input");
                                                            edits.incrementAndGet();
                                                        } catch (Throwable failure) {
                                                            timeline.stop();
                                                            typingFinished.completeExceptionally(
                                                                    failure);
                                                        }
                                                    }));
                            timeline.setCycleCount(45);
                            timeline.setOnFinished(event -> typingFinished.complete(null));
                            timeline.play();
                            return timeline;
                        });
                try {
                    var first = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(first, "Input must admit a semantic request");
                    await(() ->
                            fx(() ->
                                    !typingFinished.isDone()
                                            && !semanticCurrent(editor)
                                            && editor.lookupAll(".paragraph-text .text").stream()
                                                    .anyMatch(node ->
                                                            node instanceof Text token
                                                                    && token.getText()
                                                                            .startsWith(
                                                                                    "// new comment ")
                                                                    && javafx.scene.paint.Color.web(
                                                                                    "#8b949e")
                                                                            .equals(
                                                                                    token
                                                                                            .getFill()))
                                            && diagnosticsLabel(h.stage)
                                                    .getText()
                                                    .contains("Analyzing")));
                    assertFalse(
                            first.result().isDone(),
                            "Fresh lexical colors appeared while the semantic request waited");
                    await(() -> edits.get() >= 10);
                    var stale =
                            new ProjectLanguageService.ReadOnlyView() {
                                @Override
                                public ProjectLanguageService.ViewPresentation presentation() {
                                    return new ProjectLanguageService.ViewPresentation(
                                            List.of(), List.of(), true);
                                }

                                @Override
                                public CompletionStage<Optional<String>> hover(
                                        ProjectLanguageService.Position position) {
                                    return CompletableFuture.completedFuture(Optional.empty());
                                }

                                @Override
                                public void close() {
                                    staleClosed.countDown();
                                }
                            };
                    boolean delivered = first.result().complete(Optional.of(stale));
                    if (!delivered) {
                        stale.close();
                    }
                    assertTrue(
                            delivered,
                            "Typing supersedes the result without cancelling the in-flight full view");
                    var second = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(
                            second,
                            "Completion must admit another revision while typing continues");
                    assertFalse(
                            typingFinished.isDone(),
                            "Another revision must be admitted while typing continues");
                    assertTrue(second.revision() > first.revision());
                    assertTrue(staleClosed.await(5, TimeUnit.SECONDS));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));
                    typingFinished.get(5, TimeUnit.SECONDS);
                    assertEquals(45, edits.get());
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    admitRealAnalysis.set(true);
                    second.result().complete(Optional.empty());
                    await(() ->
                            fx(() ->
                                    editor.getPseudoClassStates().contains(diagnosticsCurrent)
                                            && ((ToggleButton)
                                                            h.stage
                                                                    .getScene()
                                                                    .lookup("#code-show-problems"))
                                                    .getAccessibleText()
                                                    .equals("Problems: 0")));
                    assertTrue(fx(() -> hasSemanticText(editor)));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    assertEquals(code, Files.readString(target));

                    // Hold an error response from the old binding until the same file has a new
                    // tab.
                    admitRealAnalysis.set(false);
                    retainNextAdmission.set(true);
                    fx(() -> {
                        int end = editorText(editor).length();
                        replaceEditorText(editor, end, end, "x");
                        return null;
                    });
                    var retired = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(retired);
                    fx(() -> {
                        closeActiveDocument(h.stage);
                        return null;
                    });
                    answerDocumentClose("discard");
                    await(() -> fx(() -> !activeDocumentIs(h.stage, "main.pbs", "Project /")));
                    openDocumentLeaf(files, "main.pbs");
                    await(() ->
                            fx(() ->
                                    activeDocumentIs(h.stage, "main.pbs", "Project /")
                                            && activeDocumentEditor(h.stage) != editor));
                    var retiredClosed = new CountDownLatch(1);
                    var position = new ProjectLanguageService.Position(0, 0);
                    var error =
                            new ProjectLanguageService.ViewDiagnostic(
                                    position,
                                    position,
                                    ProjectLanguageService.Severity.ERROR,
                                    "retired",
                                    "Retired binding");
                    assertTrue(
                            retired.result()
                                    .complete(
                                            Optional.of(
                                                    new ProjectLanguageService.ReadOnlyView() {
                                                        @Override
                                                        public ProjectLanguageService
                                                                        .ViewPresentation
                                                                presentation() {
                                                            return new ProjectLanguageService
                                                                    .ViewPresentation(
                                                                    List.of(),
                                                                    List.of(error),
                                                                    true);
                                                        }

                                                        @Override
                                                        public CompletionStage<Optional<String>>
                                                                hover(
                                                                        ProjectLanguageService
                                                                                        .Position
                                                                                ignored) {
                                                            return CompletableFuture
                                                                    .completedFuture(
                                                                            Optional.empty());
                                                        }

                                                        @Override
                                                        public void close() {
                                                            retiredClosed.countDown();
                                                        }
                                                    })));
                    assertTrue(retiredClosed.await(5, TimeUnit.SECONDS));
                    var reopened = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(reopened);
                    assertFalse(reopened.result().isDone());
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    reopened.result().complete(Optional.empty());
                } finally {
                    fx(() -> {
                        input.stop();
                        return null;
                    });
                    admitRealAnalysis.set(true);
                    held.forEach(admission -> admission.result().complete(Optional.empty()));
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }
}
