package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeView;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.PickResult;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioProjectFileOperationsDesktopTest extends StudioDesktopWindowSupport {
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
    void codeQuickOpensAndRelocatesTheSameBoundEditor() throws Exception {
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
                                "Source actions",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var root = project.rootPath();
        var original = root.resolve("src/source-notes.pbs");
        var folder = Files.createDirectories(root.resolve("src/destination"));
        var moved = folder.resolve("source-notes.pbs");
        var renamed = root.resolve("src/renamed-notes.pbs");
        String text = "// one\n// two 😀\n// three\nfn notes() -> void {}\n";
        String dirty = text + "// unsaved\n";
        Files.writeString(original, text);
        Files.writeString(folder.resolve("mod.barrel"), "// Destination module\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
                var lsp =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper);
                var sessions =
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
                openCode(h, project);
                var files = showFilesForOpening(h);
                var reader = fx(h.window::projectSession).sourceReader().orElseThrow();
                var admitted =
                        reader.read(
                                new ProjectSourceReader.FileEntry("src/source-notes.pbs"),
                                () -> false);
                assertEquals(
                        "pbs",
                        assertInstanceOf(ProjectSourceReader.Snapshot.class, admitted)
                                .languageId());
                fire(h.stage, "code-files-expand-all");
                fire(h.stage, "code-command-open");
                var quick = chatDialog("code-quick-open-dialog");
                fx(() -> {
                    ((TextField) quick.getScene().lookup("#code-quick-open-query"))
                            .setText("source-notes");
                    assertEquals(
                            List.of("src/source-notes.pbs"),
                            ((ListView<?>) quick.getScene().lookup("#code-quick-open-results"))
                                    .getItems());
                    return null;
                });
                fire(quick, "code-quick-open-source");
                await(() ->
                        fx(() -> activeDocumentReady(h.stage, "source-notes.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var tab = fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                fireStructure(h.stage, "goToLine");
                var gotoLine = chatDialog("code-go-to-line-dialog");
                fx(() -> {
                    var value = (TextField) gotoLine.getScene().lookup("#code-go-to-line-value");
                    value.setText("999");
                    assertTrue(gotoLine.getScene().lookup("#code-go-to-line-confirm").isDisabled());
                    value.setText("3");
                    return null;
                });
                fire(gotoLine, "code-go-to-line-confirm");
                await(() ->
                        fx(() ->
                                editorCall(editor, "getCaretPosition")
                                        .equals(text.indexOf("// three"))));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(0)));

                fx(() -> {
                    replaceEditorText(editor, text.length(), text.length(), "// unsaved\n");
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-move");
                chooseSourceDestination("src/destination");
                var preview = fileActionDialog("move");
                assertTrue(
                        fx(() ->
                                ((DialogPane) preview.getScene().lookup("#code-file-move-dialog"))
                                        .getContentText()
                                        .contains("Unsaved")));
                fire(preview, "code-file-move-cancel");
                assertFalse(Files.exists(moved));

                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-move");
                chooseSourceDestination("src/destination");
                fire(fileActionDialog("move"), "code-file-move-confirm");
                await(() ->
                        Files.exists(moved)
                                && !Files.exists(original)
                                && fx(() ->
                                        documentLocation(h.stage)
                                                        .equals(
                                                                "Project / src/destination/source-notes.pbs")
                                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(text, Files.readString(moved));
                fx(() -> {
                    assertSame(
                            tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(dirty, editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(dirty, editorText(editor));
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                fileHierarchyCommand(() -> fileRow(files, "destination"), "code-file-undo");
                await(() ->
                        Files.exists(original)
                                && !Files.exists(moved)
                                && fx(() ->
                                        documentLocation(h.stage)
                                                        .equals("Project / src/source-notes.pbs")
                                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(dirty, fx(() -> editorText(editor)));
                await(() -> fx(() -> hasSourceRow(files, "source-notes.pbs")));

                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-rename");
                enterSourceFilename("renamed-notes.pbs");
                fire(fileActionDialog("move"), "code-file-move-confirm");
                await(() ->
                        Files.exists(renamed)
                                && !Files.exists(original)
                                && fx(() ->
                                        documentLocation(h.stage)
                                                        .equals("Project / src/renamed-notes.pbs")
                                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(text, Files.readString(renamed));
                await(() -> recoveryCheckpointConfirmed(h));

                fire(h.stage, "code-command-saveAll");
                await(() ->
                        Files.readString(renamed).equals(dirty)
                                && fx(() ->
                                        h.stage
                                                .getScene()
                                                .lookup("#code-command-saveAll")
                                                .isDisabled()));
                var reboundLinks = new AtomicReference<Stage>();
                await(() -> {
                    fireStructure(h.stage, "links");
                    return fx(() -> {
                        reboundLinks.set(
                                Window.getWindows().stream()
                                        .filter(Window::isShowing)
                                        .filter(window ->
                                                window.getScene() != null
                                                        && window.getScene()
                                                                        .lookup(
                                                                                "#code-document-links-dialog")
                                                                != null)
                                        .map(Stage.class::cast)
                                        .findFirst()
                                        .orElse(null));
                        return reboundLinks.get() != null;
                    });
                });
                fire(reboundLinks.get(), "code-structure-cancel");

                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertSame(
                            tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertEquals(dirty, editorText(editor));
                    assertNull(h.stage.getScene().lookup("#code-command-saveAs"));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    return null;
                });
            } catch (Exception | Error failure) {
                try {
                    cancelSourceActionDialogs(h);
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            cancelSourceActionDialogs(h);
        }
    }

    private static void cancelSourceActionDialogs(Harness h) throws Exception {
        for (String purpose : List.of("folder", "filename", "move")) {
            var dialog = fx(() -> findFileActionDialog(purpose));
            if (dialog != null) fire(dialog, "code-file-" + purpose + "-cancel");
        }
        discardDocumentsForTeardown(h);
    }

    private static void chooseSourceDestination(String path) throws Exception {
        var picker = fileActionDialog("folder");
        fx(() -> {
            @SuppressWarnings("unchecked")
            var tree = (TreeView<Object>) picker.getScene().lookup("#code-file-destination-tree");
            var branch = tree.getRoot();
            String directory = "";
            for (var segment : path.split("/")) {
                directory = directory.isEmpty() ? segment : directory + "/" + segment;
                String expected = "path=" + directory + "]";
                branch.setExpanded(true);
                branch =
                        branch.getChildren().stream()
                                .filter(child -> child.getValue().toString().contains(expected))
                                .findFirst()
                                .orElseThrow();
            }
            tree.getSelectionModel().select(branch);
            return null;
        });
        fire(picker, "code-file-folder-confirm");
    }

    private static void enterSourceFilename(String name) throws Exception {
        var dialog = fileActionDialog("filename");
        fx(() -> {
            ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
            return null;
        });
        fire(dialog, "code-file-filename-confirm");
    }

    @Test
    void codeHierarchyCreatesDeletesAndRestoresProjectFiles() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var ref =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "File action fixture",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var root = ref.rootPath();
        Files.writeString(
                root.resolve("src/main.pbs"),
                "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        var nested = Files.createDirectories(root.resolve("src/nested"));
        var protectedFolder = Files.createDirectories(root.resolve("nested-project"));
        Files.writeString(protectedFolder.resolve("prometeu.json"), "{}");
        var source = nested.resolve("created.pbs");
        var lsp =
                new LspLifecyclePort() {
                    public void boot(ProjectReference project) {}

                    public void shutdown(ProjectReference project) {}
                };
        try (var operations = Executors.newSingleThreadExecutor();
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        states,
                                        setups,
                                        lsp,
                                        new ProjectAccessRegistry(),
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
                openCode(h, ref);
                var files = showFilesForOpening(h);
                fire(h.stage, "code-files-expand-all");
                fx(() -> {
                    var protectedRow = fileRow(files, "nested-project");
                    double x = 12;
                    double y = protectedRow.getHeight() / 2;
                    var point = protectedRow.localToScreen(x, y);
                    protectedRow.fireEvent(
                            new ContextMenuEvent(
                                    ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                                    x,
                                    y,
                                    point.getX(),
                                    point.getY(),
                                    false,
                                    new PickResult(protectedRow, x, y)));
                    assertTrue(
                            Window.getWindows().stream()
                                    .noneMatch(window ->
                                            window instanceof ContextMenu menu
                                                    && "code-file-actions".equals(menu.getId())
                                                    && menu.isShowing()));
                    return null;
                });

                foreground(h.stage);
                fx(() -> {
                    var row = fileRow(files, "nested");
                    var position = row.localToScreen(row.getWidth() / 2, row.getHeight() / 2);
                    var robot = new javafx.scene.robot.Robot();
                    robot.mouseMove(position);
                    robot.mouseClick(MouseButton.SECONDARY);
                    return null;
                });
                await(() -> fx(() -> hierarchyMenu() != null));
                var nativeMenu = fx(StudioProjectFileOperationsDesktopTest::hierarchyMenu);
                capture(nativeMenu, "code-hierarchy-context-menu");
                fireFileHierarchyItem(nativeMenu, "code-file-create-source");
                var naming = fileActionDialog("name");
                assertTrue(
                        fx(() ->
                                ((DialogPane) naming.getScene().lookup("#code-file-name-dialog"))
                                        .getHeaderText()
                                        .contains("src/nested")));
                answerFileName("created", false);
                assertFalse(Files.exists(source));
                fileHierarchyCommand(() -> fileRow(files, "nested"), "code-file-create-source");
                answerFileName("created", true);
                await(() ->
                        Files.isRegularFile(source)
                                && fx(() -> activeDocumentIs(h.stage, "created.pbs", "Project /")));
                var original = Files.readAllBytes(source);
                assertTrue(Files.readString(source).contains("fn source_created()"));
                await(() -> fx(() -> !fileRow(files, "nested").getTreeItem().isLeaf()));
                fire(h.stage, "code-files-expand-all");
                await(() -> fx(() -> hasSourceRow(files, "created.pbs")));

                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    replaceEditorText(editor, 0, 0, "// edited\n");
                    return null;
                });
                fileHierarchyCommand(() -> fileRow(files, "created.pbs"), "code-file-delete");
                await(() ->
                        fx(() ->
                                ((Label) h.stage.getScene().lookup("#studio-notice"))
                                        .getText()
                                        .contains("Save or discard")));
                assertArrayEquals(original, Files.readAllBytes(source));
                fx(() -> {
                    editorCall(editor, "undo");
                    return null;
                });
                var deleteMenu = fx(() -> openContextMenu(fileRow(files, "created.pbs")));
                capture(deleteMenu, "code-hierarchy-delete-menu");
                fireFileHierarchyItem(deleteMenu, "code-file-delete");
                var deletion = fileActionDialog("delete");
                capture(deletion, "code-hierarchy-delete-confirmation");
                fire(deletion, "code-file-delete-cancel");
                assertTrue(Files.exists(source));
                fileHierarchyCommand(() -> fileRow(files, "created.pbs"), "code-file-delete");
                fire(fileActionDialog("delete"), "code-file-delete-confirm");
                await(() ->
                        !Files.exists(source)
                                && fx(() ->
                                        h.window
                                                .projectSession()
                                                .projectLocalStudioState()
                                                .codeDocumentsState()
                                                .ordered()
                                                .isEmpty()));
                await(() -> fx(() -> !hasSourceRow(files, "created.pbs")));

                var pickerFiles = showFilesForOpening(h);
                restoreFile(() -> fileRow(pickerFiles, "nested"), "src/nested/created.pbs");
                await(() ->
                        Files.exists(source) && fx(() -> hasSourceRow(pickerFiles, "created.pbs")));
                assertArrayEquals(original, Files.readAllBytes(source));
            } finally {
                for (String purpose : List.of("delete", "name", "folder")) {
                    var dialog = fx(() -> findFileActionDialog(purpose));
                    if (dialog != null) fire(dialog, "code-file-" + purpose + "-cancel");
                }
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void fileHierarchyCommand(Supplier<Node> owner, String id) throws Exception {
        fireFileHierarchyItem(fx(() -> openContextMenu(owner.get())), id);
    }

    private static void fireFileHierarchyItem(ContextMenu menu, String id) throws Exception {
        var selectedItem =
                fx(() -> {
                    assertEquals("code-file-actions", menu.getId());
                    menu.getItems().stream()
                            .filter(item ->
                                    item instanceof Menu group
                                            && group.getItems().stream()
                                                    .anyMatch(child -> id.equals(child.getId())))
                            .forEach(item -> assertFalse(item.isDisable(), id));
                    var choice =
                            menu.getItems().stream()
                                    .flatMap(candidate ->
                                            candidate instanceof Menu group
                                                    ? group.getItems().stream()
                                                    : Stream.of(candidate))
                                    .filter(candidate -> id.equals(candidate.getId()))
                                    .findFirst()
                                    .orElseThrow();
                    assertFalse(choice.isDisable(), id);
                    menu.hide();
                    return choice;
                });
        Platform.runLater(selectedItem::fire);
    }

    private static ContextMenu hierarchyMenu() {
        return Window.getWindows().stream()
                .filter(window ->
                        window instanceof ContextMenu menu
                                && "code-file-actions".equals(menu.getId())
                                && menu.isShowing())
                .map(ContextMenu.class::cast)
                .findFirst()
                .orElse(null);
    }

    private static void restoreFile(Supplier<Node> owner, String path) throws Exception {
        fx(() -> {
            var menu = openContextMenu(owner.get());
            var undo =
                    (Menu)
                            menu.getItems().stream()
                                    .filter(item -> "code-file-undo".equals(item.getId()))
                                    .findFirst()
                                    .orElseThrow();
            var restore =
                    undo.getItems().stream()
                            .filter(item -> item.getText().equals("Restore " + path))
                            .findFirst()
                            .orElseThrow();
            menu.hide();
            restore.fire();
            return null;
        });
    }

    private static Stage findFileActionDialog(String purpose) {
        return Window.getWindows().stream()
                .filter(window ->
                        window.isShowing()
                                && window.getScene() != null
                                && window.getScene().lookup("#code-file-" + purpose + "-dialog")
                                        != null)
                .map(Stage.class::cast)
                .findFirst()
                .orElse(null);
    }

    private static Stage fileActionDialog(String purpose) throws Exception {
        await(() -> fx(() -> findFileActionDialog(purpose) != null));
        return fx(() -> findFileActionDialog(purpose));
    }

    private static void answerFileName(String name, boolean confirm) throws Exception {
        var dialog = fileActionDialog("name");
        fx(() -> {
            ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
            return null;
        });
        fire(dialog, confirm ? "code-file-name-confirm" : "code-file-name-cancel");
    }
}
