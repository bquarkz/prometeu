package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.text.Text;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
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
import p.studio.ui.javafx.appearance.Theme;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

@Tag("integration")
class StudioCodeCompletionDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeCompletesPbsFromNativeTypingAndAppliesOneUndoableReplacement() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Completion", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/main.pbs");
        var original = """
                import { Pad, Button } from @sdk:input;
                fn main() -> bool { let caption = "😀"; return Pad; }
                """;
        Files.writeString(source, original);
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> bool;");
        Files.writeString(project.rootPath().resolve("second.txt"), "Second editor");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "main.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                openDocumentLeaf(files, "second.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "second.txt", "Project /")));
                int position = original.indexOf("Pad;") + "Pad".length();
                foreground(h.stage);
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    tabs.getSelectionModel().select(tabs.getTabs().stream().filter(tab -> tab.getText().equals("main.pbs"))
                            .findFirst().orElseThrow());
                    editor.requestFocus();
                    selectEditorRange(editor, position, position);
                    return null;
                });
                await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
                var robot = fx(javafx.scene.robot.Robot::new);
                var dot = original.substring(0, position) + "." + original.substring(position);
                typeControllerInput(editor, robot, KeyCode.PERIOD, dot);
                await(() -> fx(() -> h.stage.isFocused() && editor.isFocused()
                        && completionLabels().containsAll(Set.of("down", "pressed"))));
                fx(() -> {
                    var list = completionList();
                    var bounds = ((Optional<Bounds>) editorCall(editor, "getCaretBounds")).orElseThrow();
                    var popup = list.getScene().getWindow();
                    assertEquals(bounds.getMinX(), popup.getX(), 3);
                    assertEquals(bounds.getMaxY() + 2, popup.getY(), 3);
                    assertSame(editor, h.stage.getScene().getFocusOwner());
                    writeCapture(popup, "code-completion-dark", list.getScene().snapshot(null));
                    return null;
                });
                fx(() -> { robot.keyType(KeyCode.DOWN); return null; });
                await(() -> fx(() -> isCompletionSelection(1)));
                fx(() -> { robot.keyType(KeyCode.UP); return null; });
                await(() -> fx(() -> isCompletionSelection(0)));
                assertEquals(position + 1, fx(() -> editorCall(editor, "getCaretPosition")));
                assertSame(editor, fx(() -> h.stage.getScene().getFocusOwner()));
                var prefix = dot.substring(0, position + 1) + "d" + dot.substring(position + 1);
                typeControllerInput(editor, robot, KeyCode.D, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, dot);
                await(() -> fx(() -> completionLabels().containsAll(Set.of("down", "pressed"))));
                typeControllerInput(editor, robot, KeyCode.D, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                var completed = prefix.substring(0, position + 2) + "own" + prefix.substring(position + 2);
                typeControllerInput(editor, robot, KeyCode.TAB, completed);
                assertNull(fx(StudioCodeCompletionDesktopTest::completionList));
                assertEquals(original, Files.readString(source));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(prefix, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(completed, editorText(editor));
                    return null;
                });

                changeFilesAppearance(h, Theme.LIGHT, 1.25);
                foreground(h.stage);
                var draft = completed.replace("Pad.down", "Pad.draft");
                fx(() -> {
                    int from = position + 1;
                    replaceEditorText(editor, from, from + "down".length(), "draft");
                    selectEditorRange(editor, from + 1, from + 1);
                    editor.requestFocus();
                    return null;
                });
                await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
                fx(() -> {
                    assertEquals(draft, editorText(editor));
                    invokeEditorCompletion(editor);
                    return null;
                });
                await(() -> fx(() -> draft.equals(editorText(editor)) && completionLabels().equals(Set.of("down"))));
                fx(() -> {
                    var list = completionList();
                    writeCapture(list.getScene().getWindow(), "code-completion-light-125", list.getScene().snapshot(null));
                    return null;
                });
                typeControllerInput(editor, robot, KeyCode.ESCAPE, draft);
                await(() -> fx(() -> completionList() == null));
                fx(() -> { invokeEditorCompletion(editor); return null; });
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                typeControllerInput(editor, robot, KeyCode.ENTER, completed);
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(draft, editorText(editor));
                    return null;
                });
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void codeDiscardsLateCompletionAndProtectsReadonlyDocuments() throws Exception {
        record Admission(ProjectDocuments.Document document, ProjectLanguageService.Position caret, BooleanSupplier cancelled,
                         CompletableFuture<List<ProjectLanguageService.CompletionSuggestion>> reply) {}
        record SignatureAdmission(BooleanSupplier cancelled,
                                  CompletableFuture<Optional<ProjectLanguageService.SignatureHelp>> reply) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Stale completion", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var text = "😀word";
        Files.writeString(project.rootPath().resolve("draft.txt"), text);
        var requests = new LinkedBlockingQueue<Admission>();
        var signatures = new LinkedBlockingQueue<SignatureAdmission>();
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request.operation());
            }

            @Override public CompletionStage<List<CompletionSuggestion>> completeEditor(ProjectDocuments.Document document,
                    Position caret, String trigger, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                assertEquals("", trigger);
                var reply = new CompletableFuture<List<CompletionSuggestion>>() {
                    @Override public boolean cancel(boolean interrupt) { return false; }
                };
                requests.add(new Admission(document, caret, cancelled, reply));
                return reply;
            }

            @Override public CompletionStage<Optional<SignatureHelp>> signatureHelpEditor(ProjectDocuments.Document document,
                    Position caret, Set<String> triggers, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                assertTrue(triggers.isEmpty());
                var reply = new CompletableFuture<Optional<SignatureHelp>>() {
                    @Override public boolean cancel(boolean interrupt) { return false; }
                };
                signatures.add(new SignatureAdmission(cancelled, reply));
                return reply;
            }
        };
        var lsp = new LspLifecyclePort() {
            @Override public void boot(ProjectReference reference) {}
            @Override public void shutdown(ProjectReference reference) {}
            @Override public ProjectLanguageService language(ProjectReference reference) { return language; }
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "draft.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "draft.txt", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                foreground(h.stage);
                fx(() -> {
                    editor.requestFocus();
                    selectEditorRange(editor, text.length(), text.length());
                    invokeEditorCompletion(editor);
                    return null;
                });
                var stale = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(stale);
                var eof = new ProjectLanguageService.Position(0, text.length());
                assertEquals(eof, stale.caret());
                assertEquals(text, stale.document().text());
                var fullDetail = "Worker result " + "with a long signature detail ".repeat(10);
                var valid = new ProjectLanguageService.CompletionSuggestion("Candidate", fullDetail,
                        new ProjectLanguageService.Position(0, 2), eof, "candidate");
                fx(() -> {
                    selectEditorRange(editor, 0, 0);
                    selectEditorRange(editor, text.length(), text.length());
                    return null;
                });
                assertTrue(stale.cancelled().getAsBoolean());
                assertTrue(stale.reply().complete(List.of(valid)));
                fx(() -> {
                    assertNull(completionList());
                    assertEquals(text, editorText(editor));
                    invokeEditorCompletion(editor);
                    return null;
                });
                var next = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(next);
                var split = new ProjectLanguageService.CompletionSuggestion("Invalid", "",
                        new ProjectLanguageService.Position(0, 1), eof, "invalid");
                assertTrue(next.reply().complete(List.of(split, valid)));
                await(() -> fx(() -> completionLabels().equals(Set.of("Candidate"))));
                fx(() -> {
                    verifyCompletionRow("Candidate", fullDetail, true);
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                            false, false, false, false));
                    assertEquals("😀candidate", editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    invokeEditorCompletion(editor);
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                var switched = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(switched);
                var switchedSignature = signatures.poll(10, TimeUnit.SECONDS);
                assertNotNull(switchedSignature);
                openDocumentLeaf(files, "prometeu.json");
                await(() -> fx(() -> activeDocumentIs(h.stage, "prometeu.json", "Read only")));
                assertTrue(switched.cancelled().getAsBoolean());
                assertTrue(switched.reply().complete(List.of(valid)));
                assertTrue(switchedSignature.cancelled().getAsBoolean());
                assertTrue(switchedSignature.reply().complete(Optional.of(new ProjectLanguageService.SignatureHelp(
                        List.of(new ProjectLanguageService.Signature("call()", List.of())), 0, 0))));
                fx(() -> {
                    var readonly = activeDocumentEditor(h.stage);
                    assertFalse((Boolean) editorCall(readonly, "isEditable"));
                    readonly.requestFocus();
                    invokeEditorCompletion(readonly);
                    invokeEditorSignatureHelp(readonly);
                    assertNull(completionList());
                    assertNull(signaturePopup());
                    assertEquals(text, editorText(editor));
                    return null;
                });
                assertNull(requests.poll(400, TimeUnit.MILLISECONDS));
                assertTrue(signatures.isEmpty());
                System.out.println("Completion qualification controlled provider requested=3 displayed=1 staleDiscarded=2"
                        + " readonlyDispatch=0 residualRequests=0");
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void controllerCompletionAndSignatureHelpUseTheRealSdkInTheDesktopEditor() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Beacon Workshop Controller", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/control.pbs");
        var fixture = GameProjectFixture.sample("beacon-workshop").resolve("src/game/control.pbs");
        Files.copy(fixture, source);
        Files.writeString(source.resolveSibling("main.pbs"), "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var original = Files.readString(source);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "control.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "control.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                foreground(h.stage);
                var robot = fx(javafx.scene.robot.Robot::new);
                String originalCall = "Pad.pressed(Button.A)";
                String hint = "released(button: Button) -> bool";
                int start = original.indexOf(originalCall);
                int end = start + originalCall.length();
                var before = original.substring(0, start);
                var after = original.substring(end);
                fx(() -> {
                    editor.requestFocus();
                    selectEditorRange(editor, start + "Pad".length(), end);
                    return null;
                });
                await(() -> fx(() -> editor.isFocused()));
                typeControllerInput(editor, robot, KeyCode.PERIOD, before + "Pad." + after);
                typeControllerInput(editor, robot, KeyCode.R, before + "Pad.r" + after);
                typeControllerInput(editor, robot, KeyCode.E, before + "Pad.re" + after);
                typeControllerInput(editor, robot, KeyCode.L, before + "Pad.rel" + after);
                var prefix = before + "Pad.rele" + after;
                typeControllerInput(editor, robot, KeyCode.E, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("released"))));
                var completed = before + "Pad.released" + after;
                var label = fx(() -> verifyCompletionRow("released", hint, false));
                capturePopupAndOwner(h.stage, robot, StudioCodeCompletionDesktopTest::completionList, "controller-completion-dark");
                fx(() -> {
                    var bounds = label.localToScreen(label.getBoundsInLocal());
                    robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() -> fx(() -> completed.equals(editorText(editor))));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(prefix, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(completed, editorText(editor));
                    int caret = start + "Pad.released".length();
                    System.out.println("Completion redo caret=" + editorCall(editor, "getCaretPosition")
                            + ", anchor=" + editorCall(editor, "getAnchor") + ", call end=" + caret);
                    selectEditorRange(editor, caret, caret);
                    return null;
                });
                var unknown = before + "Pad.release" + after;
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, unknown);
                typeControllerSymbol(editor, robot, KeyCode.DIGIT9, before + "Pad.release(" + after);
                fx(() -> {
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, unknown);
                typeControllerInput(editor, robot, KeyCode.D, completed);
                typeControllerSymbol(editor, robot, KeyCode.DIGIT9, before + "Pad.released(" + after);
                await(() -> fx(() -> signatureText(".code-signature-label").equals(hint)));
                fx(() -> {
                    assertEquals("button: Button", signatureText(".code-signature-parameter"));
                    assertEquals("", signatureText(".code-signature-overload"));
                    var bounds = ((Optional<Bounds>) editorCall(editor, "getCaretBounds")).orElseThrow();
                    var popup = signaturePopup();
                    assertTrue(popup.localToScreen(popup.getBoundsInLocal()).getMaxY() <= bounds.getMinY() + 1);
                    assertSame(editor, h.stage.getScene().getFocusOwner());
                    return null;
                });
                capturePopupAndOwner(h.stage, robot, StudioCodeCompletionDesktopTest::signaturePopup, "controller-signature-dark");
                typeControllerInput(editor, robot, KeyCode.COMMA, before + "Pad.released(," + after);
                await(() -> fx(() -> signatureText(".code-signature-label").equals(hint)
                        && signatureText(".code-signature-parameter").isEmpty()));
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, before + "Pad.released(" + after);
                await(() -> fx(() -> signatureText(".code-signature-parameter").equals("button: Button")));
                typeControllerSymbol(editor, robot, KeyCode.DIGIT0, before + "Pad.released()" + after);
                await(() -> fx(() -> signaturePopup() == null));

                changeFilesAppearance(h, Theme.LIGHT, 1.25);
                foreground(h.stage);
                fx(() -> {
                    replaceEditorText(editor, start, start + "Pad.released()".length(), "Pad.rele");
                    editor.requestFocus();
                    invokeEditorCompletion(editor);
                    return null;
                });
                await(() -> fx(() -> completionLabels().equals(Set.of("released"))));
                fx(() -> verifyCompletionRow("released", hint, false));
                capturePopupAndOwner(h.stage, robot, StudioCodeCompletionDesktopTest::completionList, "controller-completion-light-125");
                typeControllerInput(editor, robot, KeyCode.ESCAPE, prefix);
                var math = "math.clamp(1, math.min(2, 3), 9) > 0";
                int outer = start + "math.clamp(".length();
                fx(() -> {
                    replaceEditorText(editor, start, start + "Pad.rele".length(), math);
                    selectEditorRange(editor, outer, outer);
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("clamp(value: int")));
                fx(() -> {
                    assertEquals("value: int", signatureText(".code-signature-parameter"));
                    assertTrue(signatureText(".code-signature-overload").contains("1 of 2"));
                    invokeEditorSignatureHelp(editor);
                    assertTrue(signatureText(".code-signature-label").startsWith("clamp(value: long"));
                    assertEquals("value: long", signatureText(".code-signature-parameter"));
                    assertTrue(signatureText(".code-signature-overload").contains("2 of 2"));
                    return null;
                });
                capturePopupAndOwner(h.stage, robot, StudioCodeCompletionDesktopTest::signaturePopup, "controller-signature-light-125");
                fx(() -> {
                    int inner = start + math.indexOf(" 3");
                    selectEditorRange(editor, inner, inner);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("min(a: int")));
                assertEquals("b: int", fx(() -> signatureText(".code-signature-parameter")));
                fx(() -> {
                    int outerAgain = start + math.indexOf("), 9") + 1;
                    selectEditorRange(editor, outerAgain, outerAgain);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("clamp(value: int")));
                assertEquals("min: int", fx(() -> signatureText(".code-signature-parameter")));
                typeControllerInput(editor, robot, KeyCode.ESCAPE, before + math + after);
                await(() -> fx(() -> signaturePopup() == null));
                assertEquals(original, Files.readString(source));
                assertEquals(-1L, Files.mismatch(source, fixture));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void invokeEditorSignatureHelp(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, true, true, false, false));
    }

    private static Node signaturePopup() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().lookup("#code-signature-help"))
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static String signatureText(String selector) {
        var popup = signaturePopup();
        if (popup == null) return "";
        var label = (Label) popup.lookup(selector);
        return label != null && label.isVisible() ? label.getText() : "";
    }

    private static void typeControllerSymbol(Node editor, javafx.scene.robot.Robot robot, KeyCode key, String expected)
            throws Exception {
        fx(() -> {
            assertSame(editor, editor.getScene().getFocusOwner());
            robot.keyPress(KeyCode.SHIFT);
            try {
                robot.keyType(key);
            } finally {
                robot.keyRelease(KeyCode.SHIFT);
            }
            return null;
        });
        await(() -> fx(() -> expected.equals(editorText(editor))));
    }

    private static Label verifyCompletionRow(String expected, String fullDetail, boolean elided) {
        var list = completionList();
        assertNotNull(list);
        list.applyCss();
        list.layout();
        assertEquals(1, list.getItems().size());
        var cell = list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                .map(node -> (ListCell<?>) node).filter(item -> item.getIndex() == 0 && item.getItem() != null)
                .findFirst().orElseThrow();
        var label = (Label) cell.lookup(".code-completion-label");
        var detail = (Label) cell.lookup(".code-completion-detail");
        var labelText = (Text) label.lookup(".text");
        var detailText = (Text) detail.lookup(".text");
        assertEquals(expected, labelText.getText());
        assertEquals(fullDetail, detail.getText());
        assertEquals(expected + ", " + fullDetail, cell.getAccessibleText());
        assertEquals(cell.getAccessibleText(), cell.getTooltip().getText());
        if (elided) {
            assertTrue(detailText.getText().startsWith("Worker result"), detailText::getText);
            assertNotEquals(fullDetail, detailText.getText());
        } else {
            assertEquals(fullDetail, detailText.getText());
        }
        var viewport = list.lookup(".clipped-container");
        var visible = viewport.localToScreen(viewport.getClip().getBoundsInParent());
        var labelBounds = labelText.localToScreen(labelText.getBoundsInLocal());
        var detailBounds = detailText.localToScreen(detailText.getBoundsInLocal());
        assertTrue(visible.contains(labelBounds), () -> "Viewport " + visible + " clips label " + labelBounds);
        assertTrue(visible.contains(detailBounds), () -> "Viewport " + visible + " clips detail " + detailBounds);
        var row = cell.localToScreen(cell.getBoundsInLocal());
        assertTrue(row.contains(labelBounds));
        assertTrue(row.contains(detailBounds));
        assertTrue(visible.getHeight() >= list.getFixedCellSize());
        assertFalse(list.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                .map(node -> (ScrollBar) node).anyMatch(bar -> bar.isVisible() && bar.getOrientation() == Orientation.HORIZONTAL));
        System.out.println("Completion " + expected + ": row=" + row + ", viewport=" + visible
                + ", label=" + labelBounds + ", detail=" + detailBounds + ", elided=" + elided);
        return label;
    }

    private static void capturePopupAndOwner(Stage stage, javafx.scene.robot.Robot robot, Supplier<Node> popup, String name)
            throws Exception {
        // Let the OS composite the selection change before taking its screen image.
        Thread.sleep(150);
        fx(() -> {
            var scene = Objects.requireNonNull(popup.get()).getScene();
            var window = scene.getWindow();
            var surface = new Rectangle2D(window.getX(), window.getY(), window.getWidth(), window.getHeight());
            var owner = new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
            var display = Screen.getScreens().stream().map(Screen::getVisualBounds)
                    .filter(bounds -> bounds.contains(surface.getMinX() + 1, surface.getMinY() + 1,
                            surface.getWidth() - 2, surface.getHeight() - 2))
                    .findFirst().orElseThrow(() -> new AssertionError("Popup exceeds visible display " + surface));
            double x = Math.max(display.getMinX(), Math.min(surface.getMinX(), owner.getMinX()));
            double y = Math.max(display.getMinY(), Math.min(surface.getMinY(), owner.getMinY()));
            double width = Math.min(display.getMaxX(), Math.max(surface.getMaxX(), owner.getMaxX())) - x;
            double height = Math.min(display.getMaxY(), Math.max(surface.getMaxY(), owner.getMaxY())) - y;
            var desktop = robot.getScreenCapture(null, x, y, width, height, false);
            // Transparent pixels keep unrelated windows outside both captured surfaces private.
            if (!owner.contains(surface)) {
                var pixels = desktop.getPixelWriter();
                for (int row = 0; row < desktop.getHeight(); row++) {
                    for (int column = 0; column < desktop.getWidth(); column++) {
                        double screenX = x + (column + .5) * width / desktop.getWidth();
                        double screenY = y + (row + .5) * height / desktop.getHeight();
                        if (!owner.contains(screenX, screenY) && !surface.contains(screenX, screenY)) {
                            pixels.setArgb(column, row, 0);
                        }
                    }
                }
            }
            writeCapture(window, name, scene.snapshot(null));
            writeCapture(stage, name + "-desktop", desktop);
            System.out.println("Capture " + name + ": popup=" + surface + ", owner=" + owner + ", display=" + display);
            return null;
        });
    }

    private static void invokeEditorCompletion(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, false, true, false, false));
    }

    private static ListView<?> completionList() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().lookup("#code-completion"))
                .filter(ListView.class::isInstance).map(node -> (ListView<?>) node).findFirst().orElse(null);
    }

    private static boolean isCompletionSelection(int index) {
        var list = completionList();
        return list != null && list.getSelectionModel().getSelectedIndex() == index;
    }

    private static Set<String> completionLabels() {
        var list = completionList();
        if (list == null) return Set.of();
        return list.lookupAll(".code-completion-label").stream().filter(Label.class::isInstance).map(Label.class::cast)
                .map(Label::getText).collect(java.util.stream.Collectors.toSet());
    }
}
