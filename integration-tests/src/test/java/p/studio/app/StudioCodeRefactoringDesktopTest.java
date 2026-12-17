package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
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

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;

@Tag("integration")
class StudioCodeRefactoringDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeReviewsQuickFixForCurrentProblemAndPreservesEarlierEdits() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Diagnostic fixes", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/main.pbs");
        String duplicate = """
                [Doc(markdown = \"""
                Second.
                \""")]""";
        String original = """
                [Doc(markdown = \"""
                First.
                \""")]
                """ + duplicate + """

                fn documented() -> void {
                return;
                }

                [Doc(text = \"""
                Wrong argument.
                \""")]
                fn invalid() -> void { return; }
                [Frame]
                fn frame() -> void {}
                """;
        Files.writeString(source, original);
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            String duplicateCode = "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE";
            String errorCode = "E_SEM_MALFORMED_RESERVED_ATTRIBUTE";
            String command = "code-problems-quick-fix";
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                var editor = openAuthoringDocument(h.stage, files, "main.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                fire(h.stage, "code-show-problems");
                selectProblem(h.stage, errorCode);
                fire(h.stage, command);
                await(() -> fx(() -> quickFixStatus(h.stage).contains("No quick fixes")));

                var authorityPreview = quickFixPreview(h.stage, duplicateCode);
                var automation = fx(h.window::projectSession).automation();
                assertTrue(automation.grant(false).toCompletableFuture().get(10, TimeUnit.SECONDS).success());
                try {
                    await(() -> fx(() -> h.stage.getScene().lookup("#" + command).isDisabled()));
                    fire(authorityPreview, "code-quick-fix-apply");
                    assertEquals(original, fx(() -> editorText(editor)));
                    assertEquals(original, Files.readString(source));
                } finally {
                    assertTrue(automation.reclaim().toCompletableFuture().get(10, TimeUnit.SECONDS).success());
                }
                await(() -> fx(() -> (Boolean) editorCall(editor, "isEditable")));

                String earlierEdit = "// earlier edit 😀\n";
                String before = earlierEdit + original;
                String after = before.replace(duplicate, "");
                fx(() -> {
                    replaceEditorText(editor, 0, 0, earlierEdit);
                    return null;
                });
                var cancelled = quickFixPreview(h.stage, duplicateCode);
                fx(() -> {
                    assertEquals(before, ((TextArea) cancelled.getScene().lookup("#code-quick-fix-before")).getText());
                    assertEquals(after, ((TextArea) cancelled.getScene().lookup("#code-quick-fix-after")).getText());
                    return null;
                });
                fire(cancelled, "code-quick-fix-cancel");
                assertEquals(before, fx(() -> editorText(editor)));
                assertEquals(original, Files.readString(source));

                var caretPreview = quickFixPreview(h.stage, duplicateCode);
                fx(() -> {
                    selectEditorRange(editor, 1, 1);
                    return null;
                });
                fire(caretPreview, "code-quick-fix-apply");
                await(() -> fx(() -> quickFixStatus(h.stage).contains("was not applied")));
                assertEquals(before, fx(() -> editorText(editor)));

                var selectionPreview = quickFixPreview(h.stage, duplicateCode);
                selectProblem(h.stage, errorCode);
                fire(selectionPreview, "code-quick-fix-apply");
                await(() -> fx(() -> quickFixStatus(h.stage).contains("was not applied")));
                assertEquals(before, fx(() -> editorText(editor)));

                var changedPreview = quickFixPreview(h.stage, duplicateCode);
                fx(() -> {
                    replaceEditorText(editor, before.length(), before.length(), "// changed after review\n");
                    return null;
                });
                fire(changedPreview, "code-quick-fix-apply");
                await(() -> fx(() -> quickFixStatus(h.stage).contains("was not applied")));
                fx(() -> {
                    assertEquals(before + "// changed after review\n", editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(before, editorText(editor));
                    return null;
                });

                fire(quickFixPreview(h.stage, duplicateCode), "code-quick-fix-apply");
                await(() -> fx(() -> after.equals(editorText(editor)) && problemIndex(h.stage, errorCode) >= 0));
                fx(() -> {
                    assertEquals(-1, problemIndex(h.stage, duplicateCode));
                    editorCall(editor, "undo");
                    assertEquals(before, editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(original, editorText(editor));
                    editorCall(editor, "redo");
                    editorCall(editor, "redo");
                    assertEquals(after, editorText(editor));
                    return null;
                });
                assertEquals(original, Files.readString(source));

                var formatting = quickFixPreview(h.stage, "style.indentation");
                String formatted = fx(() -> ((TextArea) formatting.getScene().lookup("#code-quick-fix-after")).getText());
                assertNotEquals(after, formatted);
                fire(formatting, "code-quick-fix-apply");
                await(() -> fx(() -> {
                    String status = quickFixStatus(h.stage);
                    assertFalse(status.contains("was not applied"), status);
                    return formatted.equals(editorText(editor)) && problemIndex(h.stage, errorCode) >= 0;
                }));
                assertEquals(original, Files.readString(source));
                fire(h.stage, "code-command-saveAll");
                await(() -> Files.readString(source).equals(formatted));

                var dependencies = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
                filterDocumentTree(dependencies, "SDK/gfx");
                var installed = selectDocumentLeafInFilteredTree(dependencies, "main.pbs");
                fx(() -> { doubleClickSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("SDK / gfx/main.pbs")));
                fx(() -> {
                    var button = (Button) h.stage.getScene().lookup("#" + command);
                    assertTrue(button.isDisabled());
                    assertTrue(button.getAccessibleHelp().contains("writable project document"));
                    return null;
                });

                fire(h.stage, "code-command-new");
                fx(() -> {
                    replaceEditorText(activeDocumentEditor(h.stage), 0, 0, "fn draft() {\nreturn;\n}");
                    return null;
                });
                selectProblem(h.stage, "style.indentation");
                fx(() -> {
                    var button = (Button) h.stage.getScene().lookup("#" + command);
                    assertTrue(button.isDisabled());
                    assertTrue(button.getAccessibleHelp().contains("Save this document"));
                    return null;
                });
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void selectProblem(Stage owner, String code) throws Exception {
        await(() -> fx(() -> problemIndex(owner, code) >= 0));
        fx(() -> {
            var list = (ListView<?>) owner.getScene().lookup("#code-problems-list");
            list.getSelectionModel().clearAndSelect(problemIndex(owner, code));
            return null;
        });
    }

    private static int problemIndex(Stage owner, String code) {
        if (!(owner.getScene().lookup("#code-problems-list") instanceof ListView<?> list)) return -1;
        for (int i = 0; i < list.getItems().size(); i++) {
            if (list.getItems().get(i).toString().contains("code=" + code + ",")) return i;
        }
        return -1;
    }

    private static Stage quickFixPreview(Stage owner, String code) throws Exception {
        selectProblem(owner, code);
        fire(owner, "code-problems-quick-fix");
        var actions = awaitQuickFixDialog(owner, "code-quick-fix-actions-dialog");
        fx(() -> {
            var choices = (ListView<?>) actions.getScene().lookup("#code-quick-fix-actions");
            assertEquals(1, choices.getItems().size());
            assertNotNull(choices.getSelectionModel().getSelectedItem());
            return null;
        });
        fire(actions, "code-quick-fix-review");
        return awaitQuickFixDialog(owner, "code-quick-fix-preview-dialog");
    }

    private static Stage awaitQuickFixDialog(Stage owner, String id) throws Exception {
        var found = new AtomicReference<Stage>();
        await(() -> fx(() -> {
            found.set(Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                            && window.getScene().lookup("#" + id) != null)
                    .map(Stage.class::cast).findFirst().orElse(null));
            if (found.get() == null) {
                String status = quickFixStatus(owner);
                assertTrue(status.contains("Checking available"), () -> "Expected " + id + ": " + status);
            }
            return found.get() != null;
        }));
        return found.get();
    }

    private static String quickFixStatus(Stage owner) {
        return ((Label) owner.getScene().lookup("#code-problems-quick-fix-status")).getText();
    }

    @Test void codePreviewsSymbolRenameAndAppliesOneUndoPerAffectedBuffer() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Symbol rename", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var main = project.rootPath().resolve("src/main.pbs");
        var helper = main.resolveSibling("helper.pbs");
        var caller = main.resolveSibling("caller.pbs");
        var plain = main.getParent().resolve("plain.txt");
        var barrel = main.resolveSibling("mod.barrel");
        String mainText = """
                fn main() -> int { let caption = "😀 helper"; return helper(); }
                fn unrelated() -> int { let helper = 1; return helper; }
                [Frame]
                fn frame() -> void {}
                """;
        String mainDisk = mainText.replace("\n", "\r\n");
        String helperText = "fn helper() -> int { return 1; }\n";
        String callerText = "fn other() -> int { return helper(); }\n";
        String dirtyComment = "// unsaved 😀 helper\n";
        String barrelText = "pub fn main() -> int;\npub fn helper() -> int;\npub fn frame() -> void;\n";
        Files.writeString(main, mainDisk);
        Files.writeString(helper, helperText);
        Files.writeString(caller, callerText);
        Files.writeString(plain, "helper");
        Files.writeString(barrel, barrelText);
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
                var plainEditor = openAuthoringDocument(h.stage, files, "plain.txt");
                await(() -> fx(() -> activeDocumentReady(h.stage, "plain.txt", "Project /")));
                fire(h.stage, "code-command-renameSymbol");
                await(() -> fx(() -> renameStatus(h.stage).contains("does not support")
                        || renameStatus(h.stage).contains("currently unavailable")));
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
                    assertEquals(List.of("plain.txt", "caller.pbs", "main.pbs"), documentTabNames(h.stage));
                    return null;
                });

                fx(() -> {
                    mainEditor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F2,
                            false, false, false, false));
                    return null;
                });
                var preview = reviewRename(h.stage, "calculate");
                fx(() -> {
                    var choices = (ComboBox<?>) preview.getScene().lookup("#code-rename-files");
                    assertEquals(4, choices.getItems().size());
                    int callerChoice = java.util.stream.IntStream.range(0, choices.getItems().size())
                            .filter(i -> choices.getItems().get(i).toString().contains("caller.pbs")).findFirst().orElseThrow();
                    choices.getSelectionModel().select(callerChoice);
                    assertEquals(dirtyComment + callerText,
                            ((TextArea) preview.getScene().lookup("#code-rename-before")).getText());
                    assertEquals(dirtyComment + callerText.replace("helper()", "calculate()"),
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
                await(() -> fx(() -> renameStatus(h.stage).contains("was not applied")
                        && !h.stage.getScene().lookup("#code-command-renameSymbol").isDisabled()));
                fx(() -> {
                    assertEquals(mainText, editorText(mainEditor));
                    assertEquals(dirtyComment + callerText + "// typed after review\n", editorText(callerEditor));
                    assertFalse(documentTabNames(h.stage).contains("helper.pbs"));
                    editorCall(callerEditor, "undo");
                    assertEquals(dirtyComment + callerText, editorText(callerEditor));
                    return null;
                });

                var diskPreview = previewRename(h.stage, "calculate");
                Files.writeString(helper, helperText + "// external change\n");
                fire(diskPreview, "code-rename-apply");
                await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-renameSymbol").isDisabled()));
                assertTrue(fx(() -> renameStatus(h.stage).contains("was not applied")));
                assertEquals(mainText, fx(() -> editorText(mainEditor)));
                assertEquals(dirtyComment + callerText, fx(() -> editorText(callerEditor)));
                assertEquals(mainDisk, Files.readString(main));
                Files.writeString(helper, helperText);

                var posix = Files.getFileAttributeView(helper, java.nio.file.attribute.PosixFileAttributeView.class);
                if (posix != null) {
                    var protectedPreview = previewRename(h.stage, "calculate");
                    var permissions = posix.readAttributes().permissions();
                    try {
                        posix.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"));
                        fire(protectedPreview, "code-rename-apply");
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-renameSymbol").isDisabled()));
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
                    assertEquals(name + "calculate".length(), editorCall(mainEditor, "getCaretPosition"));
                    assertEquals(renamedMain, editorText(mainEditor));
                    assertEquals(renamedCaller, editorText(callerEditor));
                    var names = documentTabNames(h.stage);
                    assertEquals(List.of("plain.txt", "caller.pbs", "main.pbs"), names.subList(0, 3));
                    assertEquals(Set.of("helper.pbs", "mod.barrel"), Set.copyOf(names.subList(3, names.size())));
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
                await(() -> Files.readString(main).equals(renamedMain.replace("\n", "\r\n"))
                        && Files.readString(caller).equals(renamedCaller) && Files.readString(helper).equals(renamedHelper)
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
        await(() -> fx(() -> {
            found.set(Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                            && window.getScene().lookup("#" + id) != null)
                    .map(Stage.class::cast).findFirst().orElse(null));
            if (found.get() == null) {
                var command = owner.getScene().lookup("#code-command-renameSymbol");
                var status = (Label) owner.getScene().lookup("#code-document-access");
                assertTrue(command.isDisabled(), () -> "Expected " + id + ": " + status.getText()
                        + (status.getTooltip() == null ? "" : " / " + status.getTooltip().getText()));
            }
            return found.get() != null;
        }));
        return found.get();
    }

    private static String renameStatus(Stage stage) {
        return ((Label) stage.getScene().lookup("#code-document-access")).getText();
    }
}
