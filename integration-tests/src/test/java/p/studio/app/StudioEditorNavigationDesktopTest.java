package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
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

@Tag("integration")
class StudioEditorNavigationDesktopTest extends StudioDesktopWindowSupport {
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
    void codeNavigatesFromNativeControlClickAndRestoresHistory() throws Exception {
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
                                "Definition navigation",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var source = project.rootPath().resolve("src/main.pbs");
        var helper = source.resolveSibling("helper.pbs");
        var original =
                "import { Gfx } from @sdk:gfx;\n"
                        + "// before\n".repeat(45)
                        + """
                        fn main() -> bool {
                            let caption = "😀"; let number = helper();
                            Gfx.clear(0);
                            return true;
                        }
                        """
                        + "// after\n".repeat(45);
        var helperText = "fn helper() -> int { return 1; }\n";
        var mainDraft = original.replace("helper();", "draft_only();");
        var helperDraft =
                """
                // draft only

                fn draft_only() -> int { return draft_only(); }
                fn unused() -> int { return 1; }
                """;
        Files.writeString(source, original);
        Files.writeString(helper, helperText);
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                """
                pub fn main() -> bool;
                pub fn helper() -> int;
                pub fn draft_only() -> int;
                """);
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
            var robot = fx(javafx.scene.robot.Robot::new);
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                var helperEditor = openAuthoringDocument(h.stage, files, "helper.pbs");
                var mainEditor = openAuthoringDocument(h.stage, files, "main.pbs");
                var mainTab =
                        fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                foreground(h.stage);
                int anchor = mainDraft.indexOf("number");
                int caret = mainDraft.indexOf("caption");
                int call = mainDraft.indexOf("draft_only()");
                fx(() -> {
                    replaceEditorText(helperEditor, 0, helperText.length(), helperDraft);
                    replaceEditorText(mainEditor, 0, original.length(), mainDraft);
                    mainEditor.requestFocus();
                    selectEditorRange(mainEditor, anchor, caret);
                    mainEditor
                            .getClass()
                            .getMethod("showParagraphAtTop", int.class)
                            .invoke(mainEditor, 40);
                    return null;
                });
                await(() ->
                        fx(() ->
                                editorScrollY(mainEditor) > 400
                                        && definitionClickBounds(mainEditor, call).isPresent()));
                double originScroll = fx(() -> editorScrollY(mainEditor));
                controlClickCharacter(robot, mainEditor, call + 2);
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == helperEditor
                                        && hasCollapsedCaretAt(
                                                helperEditor,
                                                helperDraft.indexOf("fn draft_only"))));
                fx(() -> {
                    assertEquals(2, openDocumentTabs(h.stage).getTabs().size());
                    assertEquals(helperDraft, editorText(helperEditor));
                    assertTrue(
                            Window.getWindows().stream()
                                    .noneMatch(window ->
                                            window.isShowing() && window instanceof ContextMenu));
                    return null;
                });
                capture(h.stage, "code-navigation-project-definition");
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == mainEditor
                                        && (Integer) editorCall(mainEditor, "getAnchor") == anchor
                                        && (Integer) editorCall(mainEditor, "getCaretPosition")
                                                == caret
                                        && Math.abs(editorScrollY(mainEditor) - originScroll)
                                                < .5));
                fire(h.stage, "code-command-forward");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == helperEditor
                                        && hasCollapsedCaretAt(
                                                helperEditor,
                                                helperDraft.indexOf("fn draft_only"))));
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == mainEditor
                                        && Math.abs(editorScrollY(mainEditor) - originScroll)
                                                < .5));
                int gfxCall = mainDraft.indexOf("clear(0)");
                controlClickCharacter(robot, mainEditor, gfxCall + 1);
                var installed = installedResource("sdk/gfx/main.pbs");
                await(() -> fx(() -> editorText(activeDocumentEditor(h.stage)).equals(installed)));
                var sdkEditor = fx(() -> activeDocumentEditor(h.stage));
                int sdkDeclaration = installed.lastIndexOf("fn clear(color: Color)");
                int sdkCall =
                        installed.indexOf("LowGfx.clear(color)", sdkDeclaration)
                                + "LowGfx.".length();
                await(() ->
                        fx(() ->
                                visibleInWindow(sdkEditor)
                                        && !sdkEditor.isDisabled()
                                        && hasCollapsedCaretAt(sdkEditor, sdkDeclaration)
                                        && definitionClickBounds(sdkEditor, sdkDeclaration + 3)
                                                .isPresent()
                                        && definitionClickBounds(sdkEditor, sdkCall + 1)
                                                .isPresent()));
                fx(() -> {
                    assertEditorResistsPaste(sdkEditor, installed);
                    assertTrue(
                            ((ButtonBase) h.stage.getScene().lookup("#code-command-forward"))
                                    .isDisabled());
                    return null;
                });
                capture(h.stage, "code-navigation-sdk-definition");
                controlClickCharacter(robot, sdkEditor, sdkCall + 1);
                int sdkLowDeclaration = installed.indexOf("fn clear(color: Color)");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == sdkEditor
                                        && hasCollapsedCaretAt(sdkEditor, sdkLowDeclaration)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == sdkEditor
                                        && hasCollapsedCaretAt(sdkEditor, sdkDeclaration)));
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == mainEditor
                                        && (Integer) editorCall(mainEditor, "getCaretPosition")
                                                == caret));

                fx(() -> {
                    openDocumentTabs(h.stage)
                            .getSelectionModel()
                            .select(documentTab(h.stage, "helper.pbs"));
                    int previousCaret = helperDraft.indexOf("fn unused");
                    selectEditorRange(helperEditor, previousCaret, previousCaret);
                    return null;
                });
                int declaration = helperDraft.indexOf("draft_only");
                int recursion = helperDraft.lastIndexOf("draft_only");
                controlClickCharacter(robot, helperEditor, recursion + 2);
                await(() ->
                        fx(() ->
                                hasCollapsedCaretAt(
                                        helperEditor, helperDraft.indexOf("fn draft_only"))));
                assertNull(fx(StudioLanguageNavigationSupport::usageChooser));
                controlClickCharacter(robot, helperEditor, declaration + 2);
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    var chooser = usageChooser();
                    assertEquals("Usages", chooser.getItems().getFirst().getText());
                    assertTrue(chooser.getItems().getFirst().isDisable());
                    var rows = usageRows(chooser);
                    assertEquals(2, rows.size());
                    for (var row : rows) {
                        assertFalse(row.isMnemonicParsing());
                        var label = (Label) row.getStyleableNode().lookup(".label");
                        assertEquals(row.getText(), label.getText());
                        assertFalse(label.isMnemonicParsing());
                        assertTrue(visibleInWindow(label));
                    }
                    assertTrue(
                            rows.stream()
                                    .anyMatch(row ->
                                            row.getText().contains("src/helper.pbs")
                                                    && row.getText()
                                                            .contains("return draft_only();")));
                    assertTrue(
                            rows.stream()
                                    .anyMatch(row ->
                                            row.getText().contains("src/main.pbs")
                                                    && row.getText()
                                                            .contains(
                                                                    "let number = draft_only();")));
                    return null;
                });
                capture(
                        fx(StudioLanguageNavigationSupport::usageChooser),
                        "code-usages-project-dark");
                clickUsageRow(robot, "src/main.pbs");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == mainEditor
                                        && hasCollapsedCaretAt(mainEditor, call)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == helperEditor
                                        && hasCollapsedCaretAt(
                                                helperEditor,
                                                helperDraft.indexOf("fn draft_only"))));

                controlClickCharacter(robot, helperEditor, helperDraft.indexOf("unused") + 2);
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    var chooser = usageChooser();
                    assertTrue(usageRows(chooser).isEmpty());
                    assertTrue(
                            chooser.getItems().stream()
                                    .anyMatch(row ->
                                            row.isDisable()
                                                    && row.getText().equals("No usages found")));
                    robot.keyType(KeyCode.ESCAPE);
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertTrue(
                        fx(() ->
                                hasCollapsedCaretAt(
                                        helperEditor, helperDraft.indexOf("fn draft_only"))));

                await(() -> fx(() -> visibleInWindow(mainTab.getGraphic())));
                fx(() -> {
                    movePointerTo(robot, mainTab.getGraphic());
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() ->
                        fx(() ->
                                h.stage.isFocused()
                                        && activeDocumentEditor(h.stage) == mainEditor
                                        && openDocumentTabs(h.stage)
                                                        .getSelectionModel()
                                                        .getSelectedItem()
                                                == mainTab));
                assertNativeNavigation(
                        h.stage,
                        robot,
                        mainEditor,
                        gfxCall + 1,
                        "SDK revisit",
                        () ->
                                activeDocumentEditor(h.stage) == sdkEditor
                                        && hasCollapsedCaretAt(sdkEditor, sdkDeclaration));
                int sdkName = installed.indexOf("clear", sdkDeclaration);
                assertNativeNavigation(
                        h.stage,
                        robot,
                        sdkEditor,
                        sdkName + 1,
                        "Read-only SDK declaration",
                        () -> usageChooser() != null);
                fx(() -> {
                    var rows = usageRows(usageChooser());
                    assertEquals(1, rows.size());
                    assertTrue(rows.getFirst().getText().contains("src/main.pbs"));
                    assertTrue(rows.getFirst().getText().contains("Gfx.clear(0);"));
                    return null;
                });
                capture(
                        fx(StudioLanguageNavigationSupport::usageChooser),
                        "code-usages-sdk-declaration");
                clickUsageRow(robot, "src/main.pbs");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == mainEditor
                                        && hasCollapsedCaretAt(mainEditor, gfxCall)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                assertEquals(original, Files.readString(source));
                assertEquals(helperText, Files.readString(helper));
            } finally {
                try {
                    fx(() -> {
                        robot.keyRelease(KeyCode.CONTROL);
                        return null;
                    });
                } finally {
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private static void assertNativeNavigation(
            Stage stage,
            javafx.scene.robot.Robot robot,
            Node origin,
            int offset,
            String gesture,
            Callable<Boolean> settled)
            throws Exception {
        var presses = new ArrayList<MouseEvent>();
        javafx.event.EventHandler<MouseEvent> observePress = presses::add;
        var scene = fx(stage::getScene);
        fx(() -> {
            scene.addEventFilter(MouseEvent.MOUSE_PRESSED, observePress);
            return null;
        });
        try {
            controlClickCharacter(robot, origin, offset);
            await(() -> fx(settled));
            assertEquals(
                    1L,
                    fx(() -> presses.stream().filter(MouseEvent::isControlDown).count())
                            .longValue());
        } catch (AssertionError failure) {
            throw fx(() -> {
                var status = (Label) scene.lookup("#code-document-access");
                var selected = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
                var menus =
                        Window.getWindows().stream()
                                .filter(Window::isShowing)
                                .filter(ContextMenu.class::isInstance)
                                .map(ContextMenu.class::cast)
                                .map(ContextMenu::getId)
                                .toList();
                var nativePresses =
                        presses.stream()
                                .map(event ->
                                        event.getButton()
                                                + " at "
                                                + event.getScreenX()
                                                + ","
                                                + event.getScreenY()
                                                + " on "
                                                + event.getTarget().getClass().getSimpleName()
                                                + " with Control="
                                                + event.isControlDown())
                                .toList();
                return new AssertionError(
                        gesture
                                + ": presses="
                                + nativePresses
                                + ", stage focused="
                                + stage.isFocused()
                                + ", scene focus="
                                + scene.getFocusOwner()
                                + ", selected="
                                + selected.getId()
                                + ", origin focused="
                                + origin.isFocused()
                                + ", origin caret="
                                + editorCall(origin, "getCaretPosition")
                                + ", origin semantic presentation="
                                + semanticCurrent(origin)
                                + ", origin character bounds="
                                + definitionClickBounds(origin, offset)
                                + ", menus="
                                + menus
                                + ", access="
                                + status.getText()
                                + ", notice="
                                + (status.getTooltip() == null
                                        ? ""
                                        : status.getTooltip().getText()),
                        failure);
            });
        } finally {
            fx(() -> {
                scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, observePress);
                return null;
            });
        }
    }

    private static void clickUsageRow(javafx.scene.robot.Robot robot, String path)
            throws Exception {
        fx(() -> {
            var row =
                    usageRows(usageChooser()).stream()
                            .filter(item -> item.getText().contains(path))
                            .findFirst()
                            .orElseThrow();
            movePointerTo(robot, row.getStyleableNode());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
    }
}
