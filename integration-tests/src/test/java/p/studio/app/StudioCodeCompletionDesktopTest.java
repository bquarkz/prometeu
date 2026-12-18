package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectTarget;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.ui.javafx.appearance.Theme;

@Tag("integration")
class StudioCodeCompletionDesktopTest extends StudioDesktopWindowSupport {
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
    void codeCompletesPbsFromNativeTypingAndAppliesOneUndoableReplacement() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Completion",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var source = project.rootPath().resolve("src/main.pbs");
        var original =
                """
                import { Pad, Button } from @sdk:input;
                fn main() -> bool { let caption = "😀"; return Pad; }
                """;
        Files.writeString(source, original);
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> bool;");
        Files.writeString(project.rootPath().resolve("second.txt"), "Second editor");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
                var backend =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper);
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
                                        setups,
                                        backend,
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
                    tabs.getSelectionModel()
                            .select(
                                    tabs.getTabs().stream()
                                            .filter(tab -> tab.getText().equals("main.pbs"))
                                            .findFirst()
                                            .orElseThrow());
                    editor.requestFocus();
                    selectEditorRange(editor, position, position);
                    return null;
                });
                await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
                var robot = fx(javafx.scene.robot.Robot::new);
                var dot = original.substring(0, position) + "." + original.substring(position);
                typeControllerInput(editor, robot, KeyCode.PERIOD, dot);
                await(() ->
                        fx(() ->
                                h.stage.isFocused()
                                        && editor.isFocused()
                                        && completionLabels()
                                                .containsAll(Set.of("down", "pressed"))));
                fx(() -> {
                    var list = completionList();
                    var bounds =
                            ((Optional<Bounds>) editorCall(editor, "getCaretBounds")).orElseThrow();
                    var popup = list.getScene().getWindow();
                    assertEquals(bounds.getMinX(), popup.getX(), 3);
                    assertEquals(bounds.getMaxY() + 2, popup.getY(), 3);
                    assertSame(editor, h.stage.getScene().getFocusOwner());
                    writeCapture(popup, "code-completion-dark", list.getScene().snapshot(null));
                    return null;
                });
                fx(() -> {
                    robot.keyType(KeyCode.DOWN);
                    return null;
                });
                await(() -> fx(() -> isCompletionSelection(1)));
                fx(() -> {
                    robot.keyType(KeyCode.UP);
                    return null;
                });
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
                var completed =
                        prefix.substring(0, position + 2) + "own" + prefix.substring(position + 2);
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
                await(() ->
                        fx(() ->
                                draft.equals(editorText(editor))
                                        && completionLabels().equals(Set.of("down"))));
                fx(() -> {
                    var list = completionList();
                    writeCapture(
                            list.getScene().getWindow(),
                            "code-completion-light-125",
                            list.getScene().snapshot(null));
                    return null;
                });
                typeControllerInput(editor, robot, KeyCode.ESCAPE, draft);
                await(() -> fx(() -> completionList() == null));
                fx(() -> {
                    invokeEditorCompletion(editor);
                    return null;
                });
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

    private static void invokeEditorCompletion(Node editor) {
        editor.fireEvent(
                new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, false, true, false, false));
    }

    private static ListView<?> completionList() {
        return Window.getWindows().stream()
                .filter(Window::isShowing)
                .map(window -> window.getScene().lookup("#code-completion"))
                .filter(ListView.class::isInstance)
                .map(node -> (ListView<?>) node)
                .findFirst()
                .orElse(null);
    }

    private static boolean isCompletionSelection(int index) {
        var list = completionList();
        return list != null && list.getSelectionModel().getSelectedIndex() == index;
    }

    private static Set<String> completionLabels() {
        var list = completionList();
        if (list == null) return Set.of();
        return list.lookupAll(".code-completion-label").stream()
                .filter(Label.class::isInstance)
                .map(Label.class::cast)
                .map(Label::getText)
                .collect(java.util.stream.Collectors.toSet());
    }
}
