package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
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
class StudioCodeRefactoringDesktopTest extends StudioDesktopWindowSupport {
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
    void codePreviewsSymbolRenameAndAppliesOneUndoPerAffectedBuffer() throws Exception {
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
                                "Symbol rename",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var main = project.rootPath().resolve("src/main.pbs");
        var helper = main.resolveSibling("helper.pbs");
        var caller = main.resolveSibling("caller.pbs");
        var plain = main.getParent().resolve("plain.txt");
        var barrel = main.resolveSibling("mod.barrel");
        String mainText =
                """
                fn main() -> int { let caption = "😀 helper"; return helper(); }
                fn unrelated() -> int { let helper = 1; return helper; }
                [Frame]
                fn frame() -> void {}
                """;
        String mainDisk = mainText.replace("\n", "\r\n");
        String helperText = "fn helper() -> int { return 1; }\n";
        String callerText = "fn other() -> int { return helper(); }\n";
        String dirtyComment = "// unsaved 😀 helper\n";
        String barrelText =
                "pub fn main() -> int;\npub fn helper() -> int;\npub fn frame() -> void;\n";
        Files.writeString(main, mainDisk);
        Files.writeString(helper, helperText);
        Files.writeString(caller, callerText);
        Files.writeString(plain, "helper");
        Files.writeString(barrel, barrelText);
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
                var plainEditor = openAuthoringDocument(h.stage, files, "plain.txt");
                await(() -> fx(() -> activeDocumentReady(h.stage, "plain.txt", "Project /")));
                fire(h.stage, "code-command-renameSymbol");
                await(() ->
                        fx(() ->
                                renameStatus(h.stage).contains("does not support")
                                        || renameStatus(h.stage)
                                                .contains("currently unavailable")));
                assertEquals("helper", fx(() -> editorText(plainEditor)));

                var callerEditor = openAuthoringDocument(h.stage, files, "caller.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "caller.pbs", "Project /")));
                fx(() -> {
                    replaceEditorText(callerEditor, 0, 0, dirtyComment);
                    return null;
                });
                var mainEditor = openAuthoringDocument(h.stage, files, "main.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                int name = mainText.indexOf("helper()");
                fx(() -> {
                    selectEditorRange(mainEditor, name, name + "helper".length());
                    assertEquals(
                            List.of("plain.txt", "caller.pbs", "main.pbs"),
                            documentTabNames(h.stage));
                    return null;
                });

                fx(() -> {
                    mainEditor.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.F2,
                                    false,
                                    false,
                                    false,
                                    false));
                    return null;
                });
                var preview = reviewRename(h.stage, "calculate");
                fx(() -> {
                    var choices = (ComboBox<?>) preview.getScene().lookup("#code-rename-files");
                    assertEquals(4, choices.getItems().size());
                    int callerChoice =
                            java.util.stream.IntStream.range(0, choices.getItems().size())
                                    .filter(i ->
                                            choices.getItems()
                                                    .get(i)
                                                    .toString()
                                                    .contains("caller.pbs"))
                                    .findFirst()
                                    .orElseThrow();
                    choices.getSelectionModel().select(callerChoice);
                    assertEquals(
                            dirtyComment + callerText,
                            ((TextArea) preview.getScene().lookup("#code-rename-before"))
                                    .getText());
                    assertEquals(
                            dirtyComment + callerText.replace("helper()", "calculate()"),
                            ((TextArea) preview.getScene().lookup("#code-rename-after")).getText());
                    return null;
                });
                fire(preview, "code-rename-cancel");
                assertEquals(mainDisk, Files.readString(main));
                assertEquals(dirtyComment + callerText, fx(() -> editorText(callerEditor)));

                var stalePreview = previewRename(h.stage, "calculate");
                fx(() -> {
                    int end = editorText(callerEditor).length();
                    replaceEditorText(callerEditor, end, end, "// typed after review\n");
                    return null;
                });
                fire(stalePreview, "code-rename-apply");
                await(() ->
                        fx(() ->
                                renameStatus(h.stage).contains("was not applied")
                                        && !h.stage
                                                .getScene()
                                                .lookup("#code-command-renameSymbol")
                                                .isDisabled()));
                fx(() -> {
                    assertEquals(mainText, editorText(mainEditor));
                    assertEquals(
                            dirtyComment + callerText + "// typed after review\n",
                            editorText(callerEditor));
                    assertFalse(documentTabNames(h.stage).contains("helper.pbs"));
                    editorCall(callerEditor, "undo");
                    assertEquals(dirtyComment + callerText, editorText(callerEditor));
                    return null;
                });

                var diskPreview = previewRename(h.stage, "calculate");
                Files.writeString(helper, helperText + "// external change\n");
                fire(diskPreview, "code-rename-apply");
                await(() ->
                        fx(() ->
                                !h.stage
                                        .getScene()
                                        .lookup("#code-command-renameSymbol")
                                        .isDisabled()));
                assertTrue(fx(() -> renameStatus(h.stage).contains("was not applied")));
                assertEquals(mainText, fx(() -> editorText(mainEditor)));
                assertEquals(dirtyComment + callerText, fx(() -> editorText(callerEditor)));
                assertEquals(mainDisk, Files.readString(main));
                Files.writeString(helper, helperText);

                var posix =
                        Files.getFileAttributeView(
                                helper, java.nio.file.attribute.PosixFileAttributeView.class);
                if (posix != null) {
                    var protectedPreview = previewRename(h.stage, "calculate");
                    var permissions = posix.readAttributes().permissions();
                    try {
                        posix.setPermissions(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "r--r--r--"));
                        fire(protectedPreview, "code-rename-apply");
                        await(() ->
                                fx(() ->
                                        !h.stage
                                                .getScene()
                                                .lookup("#code-command-renameSymbol")
                                                .isDisabled()));
                        assertTrue(fx(() -> renameStatus(h.stage).contains("was not applied")));
                        assertEquals(mainText, fx(() -> editorText(mainEditor)));
                        assertEquals(dirtyComment + callerText, fx(() -> editorText(callerEditor)));
                        assertFalse(fx(() -> documentTabNames(h.stage).contains("helper.pbs")));
                    } finally {
                        posix.setPermissions(permissions);
                    }
                }

                fire(previewRename(h.stage, "calculate"), "code-rename-apply");
                await(() -> fx(() -> renameStatus(h.stage).contains("Rename applied")));
                String renamedMain = mainText.replace("helper()", "calculate()");
                String renamedCaller = dirtyComment + callerText.replace("helper()", "calculate()");
                String renamedHelper = helperText.replace("helper()", "calculate()");
                String renamedBarrel = barrelText.replace("helper()", "calculate()");
                fx(() -> {
                    assertSame(mainEditor, activeDocumentEditor(h.stage));
                    assertEquals(
                            name + "calculate".length(),
                            editorCall(mainEditor, "getCaretPosition"));
                    assertEquals(renamedMain, editorText(mainEditor));
                    assertEquals(renamedCaller, editorText(callerEditor));
                    var names = documentTabNames(h.stage);
                    assertEquals(
                            List.of("plain.txt", "caller.pbs", "main.pbs"), names.subList(0, 3));
                    assertEquals(
                            Set.of("helper.pbs", "mod.barrel"),
                            Set.copyOf(names.subList(3, names.size())));
                    editorCall(mainEditor, "undo");
                    assertEquals(mainText, editorText(mainEditor));
                    editorCall(mainEditor, "redo");
                    editorCall(callerEditor, "undo");
                    assertEquals(dirtyComment + callerText, editorText(callerEditor));
                    editorCall(callerEditor, "undo");
                    assertEquals(callerText, editorText(callerEditor));
                    editorCall(callerEditor, "redo");
                    editorCall(callerEditor, "redo");
                    assertEquals(renamedCaller, editorText(callerEditor));

                    var tabs = openDocumentTabs(h.stage);
                    tabs.getSelectionModel().select(documentTab(h.stage, "helper.pbs"));
                    var helperEditor = activeDocumentEditor(h.stage);
                    assertEquals(renamedHelper, editorText(helperEditor));
                    editorCall(helperEditor, "undo");
                    assertEquals(helperText, editorText(helperEditor));
                    editorCall(helperEditor, "redo");
                    assertEquals(renamedHelper, editorText(helperEditor));
                    tabs.getSelectionModel().select(documentTab(h.stage, "mod.barrel"));
                    var barrelEditor = activeDocumentEditor(h.stage);
                    assertEquals(renamedBarrel, editorText(barrelEditor));
                    editorCall(barrelEditor, "undo");
                    assertEquals(barrelText, editorText(barrelEditor));
                    editorCall(barrelEditor, "redo");
                    assertEquals(renamedBarrel, editorText(barrelEditor));
                    assertEquals(renamedMain, editorText(mainEditor));
                    return null;
                });
                assertEquals(mainDisk, Files.readString(main));
                assertEquals(callerText, Files.readString(caller));
                assertEquals(helperText, Files.readString(helper));
                assertEquals(barrelText, Files.readString(barrel));
                fire(h.stage, "code-command-saveAll");
                await(() ->
                        Files.readString(main).equals(renamedMain.replace("\n", "\r\n"))
                                && Files.readString(caller).equals(renamedCaller)
                                && Files.readString(helper).equals(renamedHelper)
                                && Files.readString(barrel).equals(renamedBarrel));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static Stage previewRename(Stage owner, String name) throws Exception {
        fire(owner, "code-command-renameSymbol");
        return reviewRename(owner, name);
    }

    private static Stage reviewRename(Stage owner, String name) throws Exception {
        var dialog = awaitRenameDialog(owner, "code-rename-name-dialog");
        fx(() -> {
            ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
            return null;
        });
        fire(dialog, "code-rename-review");
        return awaitRenameDialog(owner, "code-rename-preview-dialog");
    }

    private static Stage awaitRenameDialog(Stage owner, String id) throws Exception {
        var found = new AtomicReference<Stage>();
        await(() ->
                fx(() -> {
                    found.set(
                            Window.getWindows().stream()
                                    .filter(window ->
                                            window.isShowing()
                                                    && window.getScene() != null
                                                    && window.getScene().lookup("#" + id) != null)
                                    .map(Stage.class::cast)
                                    .findFirst()
                                    .orElse(null));
                    if (found.get() == null) {
                        var command = owner.getScene().lookup("#code-command-renameSymbol");
                        var status = (Label) owner.getScene().lookup("#code-document-access");
                        assertTrue(
                                command.isDisabled(),
                                () ->
                                        "Expected "
                                                + id
                                                + ": "
                                                + status.getText()
                                                + (status.getTooltip() == null
                                                        ? ""
                                                        : " / " + status.getTooltip().getText()));
                    }
                    return found.get() != null;
                }));
        return found.get();
    }

    private static String renameStatus(Stage stage) {
        return ((Label) stage.getScene().lookup("#code-document-access")).getText();
    }
}
