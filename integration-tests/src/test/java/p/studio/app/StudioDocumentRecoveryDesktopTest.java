package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.shape.SVGPath;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

@Tag("integration")
class StudioDocumentRecoveryDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeSaveAllCapturesRevisionsAndContinuesAfterStaleAndConflictingWrites() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Save all", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var dirtyFiles = List.of("first.txt", "queued.txt", "conflict.txt", "last.txt");
        var names = Stream.concat(dirtyFiles.stream(), Stream.of("clean.txt", "prometeu.json")).toList();
        var root = ref.rootPath();
        byte[] manifest = Files.readAllBytes(root.resolve("prometeu.json"));
        for (String name : names.subList(0, names.size() - 1)) {
            Files.writeString(root.resolve(name), "original");
        }
        var lsp = new LspLifecyclePort() {
            @Override public void boot(ProjectReference project) {}
            @Override public void shutdown(ProjectReference project) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                var editors = new LinkedHashMap<String, Node>();
                for (String name : names) {
                    openDocumentLeaf(files, name);
                    await(() -> fx(() -> activeDocumentIs(h.stage, name, name.equals("prometeu.json") ? "Read only" : "Project /")));
                    editors.put(name, fx(() -> activeDocumentEditor(h.stage)));
                }
                var selected = editors.get("prometeu.json");
                var first = editors.get("first.txt");
                var queued = editors.get("queued.txt");
                var button = fx(() -> (Button) h.stage.getScene().lookup("#code-command-saveAll"));
                Files.writeString(root.resolve("conflict.txt"), "external");
                fx(() -> {
                    var save = h.stage.getScene().lookup("#code-command-save");
                    var singleDisk = (javafx.scene.shape.SVGPath) save.lookup(".studio-icon-glyph");
                    var stackedDisks = (javafx.scene.shape.SVGPath) button.lookup(".studio-icon-glyph");
                    assertNotEquals(singleDisk.getContent(), stackedDisks.getContent());
                    assertTrue(button.isDisabled());
                    assertFalse((Boolean) editorCall(selected, "isEditable"));
                    for (String name : dirtyFiles) {
                        replaceEditorText(editors.get(name), 0, "original".length(), "captured " + name);
                    }
                    assertFalse(button.isDisabled(), "Inactive modified documents can be saved");
                    assertTrue(h.stage.getScene().lookup("#code-command-save").isDisabled());
                    button.fire();
                    assertTrue(button.isDisabled());
                    button.fire();
                    // The first write can reach disk while its FX completion and the next
                    // scheduled write still wait for this event handler to return.
                    await(() -> Files.readString(root.resolve("first.txt")).equals("captured first.txt"));
                    assertEquals("original", Files.readString(root.resolve("queued.txt")));
                    replaceEditorText(first, 0, "captured first.txt".length(), "new first");
                    replaceEditorText(queued, 0, "captured queued.txt".length(), "new queued");
                    return null;
                });
                await(() -> Files.readString(root.resolve("last.txt")).equals("captured last.txt"));
                await(() -> fx(() -> !button.isDisabled()));
                assertEquals("captured first.txt", Files.readString(root.resolve("first.txt")));
                assertEquals("original", Files.readString(root.resolve("queued.txt")));
                assertEquals("external", Files.readString(root.resolve("conflict.txt")));
                fx(() -> {
                    assertSame(selected, activeDocumentEditor(h.stage));
                    var tabs = openDocumentTabs(h.stage).getTabs();
                    assertEquals(names, tabs.stream().map(Tab::getText).toList());
                    assertTrue(tabs.get(0).getTooltip().getText().contains("Modified"));
                    assertTrue(tabs.get(1).getTooltip().getText().contains("before the save started"));
                    assertTrue(tabs.get(2).getTooltip().getText().contains("file changed on disk"));
                    assertFalse(tabs.get(3).getTooltip().getText().contains("Modified"));
                    assertEquals("new first", editorText(first));
                    assertEquals("new queued", editorText(queued));
                    assertTrue((Boolean) editorCall(first, "isUndoAvailable"));
                    selected.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                            true, true, false, false));
                    return null;
                });
                await(() -> Files.readString(root.resolve("first.txt")).equals("new first")
                        && Files.readString(root.resolve("queued.txt")).equals("new queued"));
                await(() -> fx(() -> !button.isDisabled()));
                if (System.getProperty("os.name").startsWith("Mac")) {
                    fx(() -> {
                        replaceEditorText(first, 0, "new first".length(), "platform shortcut");
                        selected.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                                true, false, false, true));
                        return null;
                    });
                    await(() -> Files.readString(root.resolve("first.txt")).equals("platform shortcut"));
                    await(() -> fx(() -> !button.isDisabled()));
                }
                assertEquals("external", Files.readString(root.resolve("conflict.txt")));
                assertEquals("original", Files.readString(root.resolve("clean.txt")));
                assertArrayEquals(manifest, Files.readAllBytes(root.resolve("prometeu.json")));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void codeBindsUntitledDocumentsOnFirstSaveAndKeepsTheEditor() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Draft lifecycle", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var root = ref.rootPath();
        var heldPath = root.resolve("src/held.txt");
        Files.writeString(heldPath, "Line one\r\nLine two\n");
        var target = root.resolve("src/new-source.pbs");
        var createOnClose = root.resolve("src/close-source.pbs");
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference project) {}
            public void shutdown(ProjectReference project) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "held.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "held.txt", "Project /")));
                var held = fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                Files.delete(heldPath);

                fire(h.stage, "code-command-new");
                var tab = fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                var editor = fx(() -> activeDocumentEditor(h.stage));
                String text = "// commentary for draft\n".repeat(90);
                int anchor = text.indexOf("draft", text.length() / 2);
                fx(() -> {
                    assertEquals("", editorText(editor));
                    assertTrue(activeDocumentIs(h.stage, "Untitled", "Modified"));
                    assertTrue(h.stage.getScene().lookup("#code-reveal-source").isDisabled());
                    replaceEditorText(editor, 0, 0, text);
                    selectEditorRange(editor, anchor, anchor + 5);
                    editor.getClass().getMethod("showParagraphAtTop", int.class).invoke(editor, 35);
                    chooseDocumentMenuItem(h.stage, tab, "code-pin-tab");
                    return null;
                });
                await(() -> fx(() -> (Integer) editorCall(editor, "firstVisibleParToAllParIndex") > 0));
                capture(h.stage, "code-untitled-draft");
                var firstLine = fx(() -> editorCall(editor, "firstVisibleParToAllParIndex"));
                beginDraftSave(h.stage, "code-command-save");
                await(() -> fx(() -> draftDestinationDialog() != null));
                capture(fx(StudioDesktopEditorSupport::draftDestinationDialog), "code-untitled-save-as");
                answerDraftDestination(null);
                fx(() -> {
                    assertSame(tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(text, editorText(editor));
                    assertEquals(anchor, editorCall(editor, "getAnchor"));
                    assertEquals(anchor + 5, editorCall(editor, "getCaretPosition"));
                    assertTrue(activeDocumentIs(h.stage, "Untitled", "Modified"));
                    return null;
                });
                assertFalse(Files.exists(target));

                beginDraftSave(h.stage, "code-command-save");
                answerDraftDestination("src/held.txt");
                fx(() -> {
                    assertEquals(List.of(held, tab), openDocumentTabs(h.stage).getTabs());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertTrue(activeDocumentIs(h.stage, "Untitled", "Modified"));
                    assertTrue(((Label) h.stage.getScene().lookup("#studio-notice")).getText().contains("open in another tab"));
                    return null;
                });
                assertFalse(Files.exists(heldPath), "A destination held by another tab must be rejected before publication");

                beginDraftSave(h.stage, "code-command-save");
                answerDraftDestination("src/new-source.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "new-source.pbs", "Project /")));
                assertEquals(text, Files.readString(target));
                var fileRef = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "src/new-source.pbs");
                capture(h.stage, "code-first-save-bound");
                fx(() -> {
                    assertSame(tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(List.of(held, tab), openDocumentTabs(h.stage).getTabs());
                    assertEquals(anchor, editorCall(editor, "getAnchor"));
                    assertEquals(anchor + 5, editorCall(editor, "getCaretPosition"));
                    assertEquals(firstLine, editorCall(editor, "firstVisibleParToAllParIndex"));
                    assertTrue((Boolean) editorCall(editor, "isUndoAvailable"));
                    assertEquals("", ((Label) h.stage.getScene().lookup("#studio-notice")).getText());
                    var state = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
                    assertEquals(fileRef, state.active());
                    assertEquals(List.of(fileRef), state.pinned());
                    assertEquals(List.of(new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "src/held.txt"), fileRef),
                            state.ordered());
                    editorCall(editor, "undo");
                    assertEquals("", editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(text, editorText(editor));
                    replaceEditorText(editor, 0, 2, "// saved again");
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                            false, true, false, false));
                    return null;
                });
                await(() -> Files.readString(target).startsWith("// saved again"));
                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(held);
                    assertSame(files, h.stage.getScene().lookup("#code-sources-tree"));
                    return null;
                });
                openDocumentLeaf(files, "new-source.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "new-source.pbs", "Project /")));
                fire(h.stage, "code-show-solution");
                fx(() -> { openDocumentTabs(h.stage).getSelectionModel().select(held); return null; });
                openDocumentLeaf(awaitDocumentTree(h, "code-sources-tree", "solution"), "new-source.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "new-source.pbs", "Project /")));
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(List.of(held, tab), openDocumentTabs(h.stage).getTabs());
                    return null;
                });

                fire(h.stage, "code-command-new");
                var firstDraft = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> { replaceEditorText(firstDraft, 0, 0, "// keep this on cancel\n"); return null; });
                fx(() -> {
                    boolean mac = System.getProperty("os.name").startsWith("Mac");
                    firstDraft.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.N,
                            false, !mac, false, mac));
                    return null;
                });
                var lastDraft = fx(() -> activeDocumentEditor(h.stage));
                assertNotSame(firstDraft, lastDraft);
                beginDraftSave(h.stage, "code-command-saveAll");
                answerDraftDestination("src/close-source.pbs");
                answerDraftDestination(null);
                assertFalse(Files.exists(createOnClose), "Canceling a later chooser must leave the entire batch unwritten");
                fx(() -> {
                    closeActiveDocument(h.stage);
                    return null;
                });
                answerDocumentClose("save");
                answerDraftDestination(null);
                fx(() -> {
                    assertSame(lastDraft, activeDocumentEditor(h.stage));
                    assertTrue(activeDocumentIs(h.stage, "Untitled", "Modified"));
                    closeActiveDocument(h.stage);
                    return null;
                });
                answerDocumentClose("discard");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == firstDraft));
                fx(() -> {
                    assertSame(firstDraft, activeDocumentEditor(h.stage));
                    h.window.requestCloseProject();
                    return null;
                });
                answerDocumentClose("save");
                answerDraftDestination("src/close-source.pbs");
                await(() -> fx(() -> h.window.projectSession() == null));
                assertEquals("// keep this on cancel\n", Files.readString(createOnClose));
            } finally {
                var destination = fx(StudioDesktopEditorSupport::draftDestinationDialog);
                if (destination != null) {
                    fire(destination, "code-document-save-as-cancel");
                }
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void codeRecoveryRestoresCheckpointAndReviewsDivergentSource() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Recovery", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var root = ref.rootPath();
        var file = root.resolve("src/recovery.txt");
        var cleanFile = root.resolve("src/clean.txt");
        var checkpoint = root.resolve(".studio/document-recovery-v1.bin");
        String base = "Original line\n".repeat(150);
        String changed = "Private named revision\n" + base;
        String draftText = "Private unnamed revision\n".repeat(150);
        String external = "External disk version\n";
        Files.writeString(file, base);
        Files.writeString(cleanFile, base);
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference project) {}
            public void shutdown(ProjectReference project) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                var named = openAuthoringDocument(h.stage, files, "recovery.txt");
                fx(() -> {
                    replaceEditorText(named, 0, base.length(), changed);
                    chooseDocumentMenuItem(h.stage, "code-pin-tab");
                    return null;
                });
                var clean = openAuthoringDocument(h.stage, files, "clean.txt");
                fx(() -> {
                    replaceEditorText(clean, 0, "Original".length(), "Saved");
                    selectEditorRange(clean, 65, 73);
                    return null;
                });
                fire(h.stage, "code-command-save");
                await(() -> Files.readString(cleanFile).startsWith("Saved")
                        && fx(() -> h.stage.getScene().lookup("#code-command-save").isDisabled()));
                fire(h.stage, "code-command-new");
                var unnamed = fx(() -> activeDocumentEditor(h.stage));
                int anchor = draftText.indexOf("Private", draftText.length() / 3);
                fx(() -> {
                    replaceEditorText(unnamed, 0, 0, draftText);
                    chooseDocumentMenuItem(h.stage, "code-move-tab-left");
                    chooseDocumentMenuItem(h.stage, "code-move-tab-left");
                    selectEditorRange(unnamed, anchor + 7, anchor);
                    unnamed.getClass().getMethod("showParagraphAtTop", int.class).invoke(unnamed, 40);
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                var savedOrder = fx(() -> openDocumentTabs(h.stage).getTabs().stream().map(Tab::getId).toList());
                var savedViewport = fx(() -> recoveryViewport(unnamed));
                assertTrue(savedViewport.firstParagraph() > 0);
                assertEquals(base, Files.readString(file));
                var beforeInterruption = Files.readAllBytes(checkpoint);
                var state = root.resolve(".studio/state.json");
                await(() -> Files.isRegularFile(state));
                assertFalse(Files.readString(state).contains("Private named revision"));

                // Replay the exact bytes acknowledged while both drafts were open. The
                // controlled desktop teardown releases the lock; process-kill coverage
                // for this journal boundary lives in the Core recovery suite.
                discardDocumentsForTeardown(h);
                Files.write(checkpoint, beforeInterruption);
                openCode(h, ref);
                await(() -> fx(() -> openDocumentTabs(h.stage) != null
                        && documentTabNames(h.stage).equals(List.of("Untitled", "recovery.txt", "clean.txt"))
                        && !h.stage.getScene().lookup("#code-command-new").isDisabled()));
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    assertEquals(savedOrder, tabs.getTabs().stream().map(Tab::getId).toList());
                    assertSame(tabs.getTabs().getFirst(), tabs.getSelectionModel().getSelectedItem());
                    assertTrue(tabs.getTabs().get(1).getGraphic().lookup(".code-document-pin").isVisible());
                    var restored = activeDocumentEditor(h.stage);
                    assertEquals(draftText, editorText(restored));
                    assertEquals(anchor + 7, editorCall(restored, "getAnchor"));
                    assertEquals(anchor, editorCall(restored, "getCaretPosition"));
                    assertFalse((Boolean) editorCall(restored, "isUndoAvailable"));
                    return null;
                });
                try {
                    await(() -> fx(() -> Math.abs(recoveryViewport(activeDocumentEditor(h.stage)).firstParagraph()
                            - savedViewport.firstParagraph()) <= 2));
                } catch (AssertionError failure) {
                    var recoveredViewport = fx(() -> recoveryViewport(activeDocumentEditor(h.stage)));
                    throw new AssertionError("Recovery viewport differed. Saved " + savedViewport
                            + ", reopened " + recoveredViewport, failure);
                }
                capture(h.stage, "code-recovery-restored-layout");
                fx(() -> { openDocumentTabs(h.stage).getSelectionModel().select(1); return null; });
                await(() -> fx(() -> activeDocumentEditor(h.stage) != null
                        && (Boolean) editorCall(activeDocumentEditor(h.stage), "isEditable")));
                fx(() -> {
                    var restored = activeDocumentEditor(h.stage);
                    assertEquals(changed, editorText(restored));
                    openDocumentTabs(h.stage).getSelectionModel().selectLast();
                    var reopenedClean = activeDocumentEditor(h.stage);
                    assertEquals(65, editorCall(reopenedClean, "getAnchor"));
                    assertEquals(73, editorCall(reopenedClean, "getCaretPosition"));
                    return null;
                });

                discardDocumentsForTeardown(h);
                Files.write(checkpoint, beforeInterruption);
                Files.writeString(file, external);
                openCode(h, ref);
                await(() -> fx(() -> openDocumentTabs(h.stage) != null
                        && documentTabNames(h.stage).equals(List.of("Untitled", "Recovered: src/recovery.txt", "clean.txt"))
                        && !h.stage.getScene().lookup("#code-command-new").isDisabled()));
                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(1);
                    assertEquals(changed, editorText(activeDocumentEditor(h.stage)));
                    return null;
                });
                fx(() -> {
                    var editor = activeDocumentEditor(h.stage);
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                            false, true, false, false));
                    return null;
                });
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene().lookup("#code-document-recovery-dialog") != null)));
                assertNull(fx(StudioDesktopEditorSupport::draftDestinationDialog));
                var review = chatDialog("code-document-recovery-dialog");
                fx(() -> {
                    var versions = (TabPane) ((DialogPane) review.getScene().lookup("#code-document-recovery-dialog")).getContent();
                    assertEquals(List.of(changed, base, external),
                            versions.getTabs().stream().map(tab -> ((TextArea) tab.getContent()).getText()).toList());
                    return null;
                });
                capture(review, "code-recovery-conflict-review");
                fx(() -> {
                    var pane = (DialogPane) review.getScene().lookup("#code-document-recovery-dialog");
                    var cancel = pane.getButtonTypes().stream().filter(type -> type.getButtonData().isCancelButton())
                            .findFirst().orElseThrow();
                    ((Button) pane.lookupButton(cancel)).fire();
                    return null;
                });
                assertEquals(external, Files.readString(file));
                discardDocumentsForTeardown(h);
                openCode(h, ref);
                await(() -> fx(() -> openDocumentTabs(h.stage) != null
                        && !h.stage.getScene().lookup("#code-command-new").isDisabled()));
                assertEquals(List.of("clean.txt"), fx(() -> documentTabNames(h.stage)),
                        "Confirmed discard must retire both detached drafts");
            } finally {
                var review = fx(() -> Window.getWindows().stream().filter(window -> window.isShowing()
                        && window.getScene().lookup("#code-document-recovery-dialog") != null).findFirst().orElse(null));
                if (review != null) fx(() -> { review.hide(); return null; });
                discardDocumentsForTeardown(h);
            }
        }
    }

    private record RecoveryViewport(int firstParagraph, double scrollX, double scrollY, double width, double height) {}

    private static RecoveryViewport recoveryViewport(Node editor) throws Exception {
        var x = (javafx.beans.value.ObservableValue<?>) editorCall(editor, "estimatedScrollXProperty");
        var y = (javafx.beans.value.ObservableValue<?>) editorCall(editor, "estimatedScrollYProperty");
        var bounds = editor.getLayoutBounds();
        return new RecoveryViewport((Integer) editorCall(editor, "firstVisibleParToAllParIndex"),
                (Double) x.getValue(), (Double) y.getValue(), bounds.getWidth(), bounds.getHeight());
    }
}
