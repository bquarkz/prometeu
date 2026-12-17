package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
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

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

@Tag("integration")
class StudioEditorHighlightingDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeRefreshesLexicalColorsAndSchedulesSemanticWorkDuringContinuousTyping() throws Exception {
        record Admission(int revision, long at, CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>> result) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Live input", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var target = ref.rootPath().resolve("src/main.pbs");
        var code = "fn main() -> int { return 1 + missing; }\n[Frame] fn frame() -> void {}\n";
        var missing = " + missing";
        var comment = "// new comment ";
        Files.writeString(target, code);
        Files.writeString(target.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var admissions = new LinkedBlockingQueue<Admission>();
        var held = new CopyOnWriteArrayList<Admission>();
        var editTimes = new CopyOnWriteArrayList<Long>();
        var staleClosed = new CountDownLatch(1);
        var admitRealAnalysis = new AtomicBoolean();
        var retainNextAdmission = new AtomicBoolean();
        var baselineRevision = new AtomicInteger(-1);
        var typingFinished = new CompletableFuture<Long>();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference project) { backend.boot(project); }
                @Override public void shutdown(ProjectReference project) { backend.shutdown(project); }
                @Override public void bindEditorDocuments(ProjectReference project,
                        Supplier<List<ProjectDocuments.Document>> documents) {
                    backend.bindEditorDocuments(project, documents);
                }
                @Override public ProjectLanguageService language(ProjectReference project) {
                    var service = backend.language(project);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) {
                            return service.query(request);
                        }
                        @Override public Optional<ViewPresentation> editorLexicalPresentation(
                                ProjectDocuments.Document source, BooleanSupplier cancelled) {
                            assertFalse(Platform.isFxApplicationThread());
                            return service.editorLexicalPresentation(source, cancelled);
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document source, BooleanSupplier cancelled) {
                            if (baselineRevision.compareAndSet(-1, source.revision()) || admitRealAnalysis.get()) {
                                return service.openEditorView(source, cancelled);
                            }
                            var reply = retainNextAdmission.getAndSet(false)
                                    ? new CompletableFuture<Optional<ReadOnlyView>>() {
                                        @Override public boolean cancel(boolean interrupt) { return false; }
                                    }
                                    : new CompletableFuture<Optional<ReadOnlyView>>();
                            var admission = new Admission(source.revision(), System.nanoTime(), reply);
                            held.add(admission);
                            admissions.add(admission);
                            return admission.result();
                        }
                    };
                }
            };
            try (var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                         new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                         new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                         p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
                 var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
                openCode(h, ref);
                fire(h.stage, "code-show-problems");
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "main.pbs");
                var diagnosticsCurrent = javafx.css.PseudoClass.getPseudoClass("diagnostics-current");
                await(() -> fx(() -> {
                    if (!activeDocumentIs(h.stage, "main.pbs", "Project /")) {
                        return false;
                    }
                    var editor = activeDocumentEditor(h.stage);
                    return editor != null && editor.getPseudoClassStates().contains(diagnosticsCurrent)
                            && ((ToggleButton) h.stage.getScene().lookup("#code-show-problems")).getAccessibleText()
                                    .equals("Problems: 1");
                }));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var commentOffset = code.length() - missing.length();
                var input = fx(() -> {
                    assertTrue((Boolean) editorCall(editor, "isEditable"));
                    var timeline = new javafx.animation.Timeline();
                    int start = code.indexOf(missing);
                    timeline.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(40), event -> {
                        try {
                            if (editTimes.isEmpty()) {
                                replaceEditorText(editor, start, start + missing.length(), "");
                                replaceEditorText(editor, commentOffset, commentOffset, comment);
                                assertFalse(editor.getPseudoClassStates().contains(diagnosticsCurrent));
                                assertTrue(diagnosticsLabel(h.stage).getText().contains("Analyzing"));
                            } else {
                                int end = editorText(editor).length();
                                replaceEditorText(editor, end, end, "x");
                            }
                            assertFalse(codeStylesAt(editor, 0).isEmpty(), "Existing foreground survives text input");
                            editTimes.add(System.nanoTime());
                        } catch (Throwable failure) {
                            timeline.stop();
                            typingFinished.completeExceptionally(failure);
                        }
                    }));
                    timeline.setCycleCount(45);
                    timeline.setOnFinished(event -> typingFinished.complete(System.nanoTime()));
                    timeline.play();
                    return timeline;
                });
                try {
                    var first = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(first, "Input must admit a semantic request");
                    long latestBeforeAdmission = editTimes.stream().filter(time -> time <= first.at())
                            .mapToLong(Long::longValue).max().orElseThrow();
                    assertTrue(first.at() - latestBeforeAdmission < TimeUnit.MILLISECONDS.toNanos(130),
                            "A restarting 160 ms idle debounce never runs this close to an accepted edit");
                    await(() -> fx(() -> !typingFinished.isDone()
                            && !semanticCurrent(editor)
                            && editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                                    && token.getText().startsWith("// new comment ")
                                    && javafx.scene.paint.Color.web("#8b949e").equals(token.getFill()))
                            && diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    assertFalse(first.result().isDone(), "Fresh lexical colors appeared while the semantic request waited");
                    await(() -> editTimes.size() >= 10);
                    var stale = new ProjectLanguageService.ReadOnlyView() {
                        @Override public ProjectLanguageService.ViewPresentation presentation() {
                            return new ProjectLanguageService.ViewPresentation(List.of(), List.of(), true);
                        }
                        @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                            return CompletableFuture.completedFuture(Optional.empty());
                        }
                        @Override public void close() { staleClosed.countDown(); }
                    };
                    boolean delivered = first.result().complete(Optional.of(stale));
                    if (!delivered) {
                        stale.close();
                    }
                    assertTrue(delivered, "Typing supersedes the result without cancelling the in-flight full view");
                    var second = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(second, "Completion must admit another revision while typing continues");
                    assertTrue(second.revision() > first.revision());
                    assertTrue(staleClosed.await(5, TimeUnit.SECONDS));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));
                    var stoppedAt = typingFinished.get(5, TimeUnit.SECONDS);
                    assertTrue(first.at() < stoppedAt && second.at() < stoppedAt);
                    assertEquals(45, editTimes.size());
                    for (int index = 1; index < editTimes.size(); index++) {
                        assertTrue(editTimes.get(index) - editTimes.get(index - 1) < TimeUnit.MILLISECONDS.toNanos(160),
                                "The Timeline must type faster than the previous idle debounce");
                    }
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    admitRealAnalysis.set(true);
                    second.result().complete(Optional.empty());
                    await(() -> fx(() -> editor.getPseudoClassStates().contains(diagnosticsCurrent)
                            && ((ToggleButton) h.stage.getScene().lookup("#code-show-problems")).getAccessibleText()
                                    .equals("Problems: 0")));
                    assertTrue(fx(() -> hasSemanticText(editor)));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    assertEquals(code, Files.readString(target));

                    // Hold an error response from the old binding until the same file has a new tab.
                    admitRealAnalysis.set(false);
                    retainNextAdmission.set(true);
                    fx(() -> {
                        int end = editorText(editor).length();
                        replaceEditorText(editor, end, end, "x");
                        return null;
                    });
                    var retired = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(retired);
                    fx(() -> { closeActiveDocument(h.stage); return null; });
                    answerDocumentClose("discard");
                    await(() -> fx(() -> !activeDocumentIs(h.stage, "main.pbs", "Project /")));
                    openDocumentLeaf(files, "main.pbs");
                    await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /")
                            && activeDocumentEditor(h.stage) != editor));
                    var retiredClosed = new CountDownLatch(1);
                    var position = new ProjectLanguageService.Position(0, 0);
                    var error = new ProjectLanguageService.ViewDiagnostic(position, position,
                            ProjectLanguageService.Severity.ERROR, "retired", "Retired binding");
                    assertTrue(retired.result().complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                        @Override public ProjectLanguageService.ViewPresentation presentation() {
                            return new ProjectLanguageService.ViewPresentation(List.of(), List.of(error), true);
                        }
                        @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position ignored) {
                            return CompletableFuture.completedFuture(Optional.empty());
                        }
                        @Override public void close() { retiredClosed.countDown(); }
                    })));
                    assertTrue(retiredClosed.await(5, TimeUnit.SECONDS));
                    var reopened = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(reopened);
                    assertFalse(reopened.result().isDone());
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    reopened.result().complete(Optional.empty());
                } finally {
                    fx(() -> { input.stop(); return null; });
                    admitRealAnalysis.set(true);
                    held.forEach(admission -> admission.result().complete(Optional.empty()));
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    @Test void codeKeepsControllerViewportAndPadColorAcrossNativeEdits() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var fixture = GameProjectFixture.sample("beacon-workshop");
        var project = catalog.createProject(new ProjectCreationRequest("Controller rendering", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/control.pbs");
        Files.copy(fixture.resolve("src/game/control.pbs"), source);
        Files.writeString(source.resolveSibling("main.pbs"), "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var original = Files.readString(source);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var heldReview = new AtomicReference<CompletableFuture<Void>>();
        var lexicalText = new AtomicReference<String>();
        var pendingReviews = new LinkedBlockingQueue<ProjectDocuments.Document>();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference ref) { backend.boot(ref); }
                @Override public void shutdown(ProjectReference ref) { backend.shutdown(ref); }
                @Override public void bindEditorDocuments(ProjectReference ref, Supplier<List<ProjectDocuments.Document>> docs) {
                    backend.bindEditorDocuments(ref, docs);
                }
                @Override public ProjectLanguageService language(ProjectReference ref) {
                    var provider = backend.language(ref);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) {
                            return provider.query(request);
                        }
                        @Override public Optional<ViewPresentation> editorLexicalPresentation(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            var lexical = provider.editorLexicalPresentation(revision, cancelled);
                            lexical.ifPresent(result -> lexicalText.set(revision.text()));
                            return lexical;
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            var hold = heldReview.get();
                            if (hold == null) {
                                return provider.openEditorView(revision, cancelled);
                            }
                            pendingReviews.add(revision);
                            return hold.thenCompose(ignored -> provider.openEditorView(revision, cancelled));
                        }
                    };
                }
            };
            try (var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                         new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                         new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                         p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
                 var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
                openCode(h, project);
                openDocumentLeaf(showFilesForOpening(h), "control.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "control.pbs", "Project /")
                        && hasSemanticText(activeDocumentEditor(h.stage))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var robot = fx(javafx.scene.robot.Robot::new);
                var semanticPad = javafx.scene.paint.Color.web("#ff8e7a");
                var gray = javafx.scene.paint.Color.web("#d4d4d4");
                int intent = original.indexOf("fn intent");
                int endOfIntent = original.indexOf('\n', intent);
                var indentation = original.substring(original.lastIndexOf('\n', intent) + 1, intent);
                var frames = new ArrayList<ControllerFrame>();
                var samplingFailure = new AtomicReference<Exception>();
                Runnable sample = () -> {
                    try {
                        frames.add(controllerFrame(editor));
                    } catch (Exception failure) {
                        samplingFailure.compareAndSet(null, failure);
                    }
                };
                foreground(h.stage);
                fx(() -> {
                    editor.requestFocus();
                    h.stage.getScene().addPostLayoutPulseListener(sample);
                    return null;
                });
                try {
                    for (String addition : List.of("fn ", ";")) {
                        var hold = new CompletableFuture<Void>();
                        heldReview.set(hold);
                        pendingReviews.clear();
                        boolean function = addition.startsWith("fn");
                        int sameToken = function ? original.indexOf("fn intent") : endOfIntent - 1;
                        var expectedStyle = fx(() -> codeStylesAt(editor, sameToken));
                        assertFalse(expectedStyle.isEmpty());
                        fx(() -> {
                            selectEditorRange(editor, endOfIntent, endOfIntent);
                            frames.clear();
                            Platform.requestNextPulse();
                            return null;
                        });
                        await(() -> fx(() -> !frames.isEmpty() && frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, endOfIntent);
                        var expected = new StringBuilder(original).insert(endOfIntent, "\n" + indentation);
                        int caret = endOfIntent + 1 + indentation.length();
                        typeControllerInput(editor, robot, KeyCode.ENTER, expected.toString());
                        await(() -> expected.toString().equals(lexicalText.get()));
                        int afterEnter = caret;
                        await(() -> fx(() -> frames.getLast().caret() == afterEnter && !frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        for (char key : addition.toCharArray()) {
                            expected.insert(caret++, key);
                            var code = switch (key) {
                                case 'f' -> KeyCode.F;
                                case 'n' -> KeyCode.N;
                                case ' ' -> KeyCode.SPACE;
                                case ';' -> KeyCode.SEMICOLON;
                                default -> throw new AssertionError(key);
                            };
                            typeControllerInput(editor, robot, code, expected.toString());
                            int position = caret;
                            await(() -> fx(() -> frames.getLast().caret() == position && !frames.getLast().semantic()));
                            assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        }
                        assertNotNull(pendingReviews.poll(10, TimeUnit.SECONDS));
                        await(() -> expected.toString().equals(lexicalText.get()) && fx(() -> !semanticCurrent(editor)
                                && codeStylesAt(editor, afterEnter).equals(expectedStyle)));
                        var heldPhase = function ? "fn-space" : "enter-semicolon";
                        capture(h.stage, "beacon-controller-" + heldPhase + "-lexical");
                        assertFalse(fx(() -> semanticCurrent(editor)));
                        assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                        heldReview.set(null);
                        hold.complete(null);
                        await(() -> fx(() -> semanticCurrent(editor) && frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        assertNull(samplingFailure.get());
                        var evidence = fx(() -> List.copyOf(frames));
                        assertTrue(evidence.stream().anyMatch(frame -> !frame.semantic()));
                        assertTrue(evidence.stream().allMatch(frame -> frame.firstLine() == 0
                                && Math.abs(frame.scrollY()) < .5 && frame.padPaints().equals(Set.of(semanticPad))),
                                evidence::toString);
                        System.out.println("Controller " + heldPhase + " natural pulse samples: "
                                + evidence.stream().distinct().toList());
                        restoreControllerText(editor, original);
                    }

                    // A surrogate pair shifts all following UTF-16 offsets. Turning one use into a comment
                    // then removes it from the exact lexical token map while other Pad uses retain their roles.
                    var hold = new CompletableFuture<Void>();
                    heldReview.set(hold);
                    var prefix = "// 🧭\n";
                    int firstUse = original.indexOf("if Pad.down");
                    var commented = prefix + original.substring(0, firstUse) + "//" + original.substring(firstUse);
                    fx(() -> {
                        replaceEditorText(editor, 0, 0, prefix);
                        replaceEditorText(editor, prefix.length() + firstUse, prefix.length() + firstUse, "//");
                        return null;
                    });
                    await(() -> commented.equals(lexicalText.get()) && fx(() -> hasControllerComment(editor)));
                    assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                    int quotedPad = commented.indexOf("Pad.down(Button.Left)");
                    var quoted = commented.substring(0, quotedPad) + "\"Pad\"" + commented.substring(quotedPad + 3);
                    fx(() -> {
                        replaceEditorText(editor, quotedPad + 3, quotedPad + 3, "\"");
                        replaceEditorText(editor, quotedPad, quotedPad, "\"");
                        return null;
                    });
                    var stringPaint = javafx.scene.paint.Color.web("#d8b86a");
                    await(() -> quoted.equals(lexicalText.get()) && fx(() -> editor.lookupAll(".paragraph-text .text").stream()
                            .anyMatch(node -> node instanceof Text token && token.getText().equals("\"Pad\"")
                                    && stringPaint.equals(token.getFill()))));
                    assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                    heldReview.set(null);
                    hold.complete(null);
                    await(() -> fx(() -> semanticCurrent(editor)));
                    restoreControllerText(editor, original);

                    // A current semantic result can change a surviving token's role when its import is removed.
                    var withoutImport = original.substring(original.indexOf('\n') + 1);
                    fx(() -> {
                        replaceEditorText(editor, 0, original.length() - withoutImport.length(), "");
                        return null;
                    });
                    await(() -> fx(() -> semanticCurrent(editor) && controllerPadPaints(editor).equals(Set.of(gray))));
                    restoreControllerText(editor, original);

                    // Caret following still brings offscreen native input into view.
                    fx(() -> {
                        selectEditorRange(editor, original.length(), original.length());
                        return null;
                    });
                    typeControllerInput(editor, robot, KeyCode.SPACE, original + " ");
                    await(() -> fx(() -> (Integer) editorCall(editor, "firstVisibleParToAllParIndex") > 0
                            && Objects.equals(editorCall(editor, "getCurrentParagraph"),
                                    editorCall(editor, "lastVisibleParToAllParIndex"))));
                    assertEquals(original, Files.readString(source));
                } finally {
                    var held = heldReview.getAndSet(null);
                    if (held != null) {
                        held.complete(null);
                    }
                    fx(() -> {
                        h.stage.getScene().removePostLayoutPulseListener(sample);
                        return null;
                    });
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private record ControllerFrame(int firstLine, double scrollY, int caret, int anchor, boolean semantic,
                                   Set<javafx.scene.paint.Paint> padPaints) {}

    private static ControllerFrame controllerFrame(Node editor) throws Exception {
        return new ControllerFrame((Integer) editorCall(editor, "firstVisibleParToAllParIndex"), editorScrollY(editor),
                (Integer) editorCall(editor, "getCaretPosition"), (Integer) editorCall(editor, "getAnchor"),
                semanticCurrent(editor), controllerPadPaints(editor));
    }

    private static void assertControllerFrame(ControllerFrame frame, javafx.scene.paint.Paint expected, int caret) {
        assertEquals(0, frame.firstLine(), frame.toString());
        assertEquals(0, frame.scrollY(), .5, frame.toString());
        assertEquals(caret, frame.caret(), frame.toString());
        assertEquals(caret, frame.anchor(), frame.toString());
        assertEquals(Set.of(expected), frame.padPaints(), frame.toString());
    }

    private static Set<javafx.scene.paint.Paint> controllerPadPaints(Node editor) {
        var colors = new HashSet<javafx.scene.paint.Paint>();
        for (var node : editor.lookupAll(".paragraph-text .text")) {
            if (node instanceof Text token && token.getText().equals("Pad")
                    && token.getParent().getChildrenUnmodifiable().stream().anyMatch(sibling ->
                            sibling instanceof Text text && (text.getText().equals("down") || text.getText().equals("pressed")))) {
                colors.add(token.getFill());
            }
        }
        return colors;
    }

    private static boolean hasControllerComment(Node editor) {
        var color = javafx.scene.paint.Color.web("#8b949e");
        return editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                && token.getText().startsWith("//if Pad.down(") && color.equals(token.getFill()));
    }

    private static void restoreControllerText(Node editor, String original) throws Exception {
        fx(() -> {
            replaceEditorText(editor, 0, editorText(editor).length(), original);
            editor.getClass().getMethod("showParagraphAtTop", int.class).invoke(editor, 0);
            return null;
        });
        await(() -> fx(() -> semanticCurrent(editor)
                && controllerPadPaints(editor).equals(Set.of(javafx.scene.paint.Color.web("#ff8e7a")))));
    }
}
