package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.layout.Region;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Screen;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.session.*;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.*;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.studio.core.session.ProjectAgentConnection;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

import static p.studio.app.StudioProjectsDesktopTest.*;

/** Document editing, save and tab-close desktop scenarios. */
final class StudioCodeDocumentScenarios {
    private final StudioProjectsDesktopTest support;
    private final Path temporary;
    StudioCodeDocumentScenarios(StudioProjectsDesktopTest support, Path temporary) { this.support = support; this.temporary = temporary; }

    void codeEditsSavesReopensAndGuardsWindowAndTabClosure() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Edit and save", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var target = ref.rootPath().resolve("editor.txt");
        Files.writeString(target, "\uFEFFfirst\r\nsecond\r\n");
        Files.writeString(ref.rootPath().resolve("other.txt"), "other");
        var lsp = new LspLifecyclePort() {
            @Override public void boot(ProjectReference project) {}
            @Override public void shutdown(ProjectReference project) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = support.launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "other.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage(), "other.txt", "Project /")));
                openDocumentLeaf(files, "editor.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage(), "editor.txt", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage()));
                fx(() -> {
                    assertEquals("first\nsecond\n", editorText(editor));
                    assertTrue(h.stage().getScene().lookup("#code-command-save").isDisabled());
                    replaceEditorText(editor, 0, 5, "a😀z");
                    assertEquals("a😀z\nsecond\n", editorText(editor));
                    assertTrue(activeDocumentIs(h.stage(), "editor.txt", "Modified"));
                    editorCall(editor, "undo");
                    assertFalse(activeDocumentIs(h.stage(), "editor.txt", "Modified"));
                    assertTrue(h.stage().getScene().lookup("#code-command-save").isDisabled());
                    editorCall(editor, "redo");
                    assertTrue(activeDocumentIs(h.stage(), "editor.txt", "Modified"));
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                            false, true, false, false));
                    return null;
                });
                await(() -> Files.readString(target).equals("\uFEFFa😀z\r\nsecond\r\n"));
                await(() -> fx(() -> h.stage().getScene().lookup("#code-command-save").isDisabled()
                        && !activeDocumentIs(h.stage(), "editor.txt", "Saving")));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals("first\nsecond\n", editorText(editor));
                    assertTrue(activeDocumentIs(h.stage(), "editor.txt", "Modified"));
                    editorCall(editor, "redo");
                    assertFalse(activeDocumentIs(h.stage(), "editor.txt", "Modified"));
                    replaceEditorText(editor, 0, 4, "toolbar");
                    return null;
                });
                fx(() -> {
                    var save = (Button) h.stage().getScene().lookup("#code-command-save");
                    assertFalse(save.isDisabled());
                    save.fire();
                    // The worker can publish, but the queued presentation completion cannot run
                    // before this FX callback returns. Edit the same buffer in that interval.
                    await(() -> Files.readString(target).equals("\uFEFFtoolbar\r\nsecond\r\n"));
                    assertTrue((Boolean) editorCall(editor, "isEditable"));
                    replaceEditorText(editor, 0, 7, "kept");
                    return null;
                });
                await(() -> fx(() -> !h.stage().getScene().lookup("#code-command-save").isDisabled()
                        && activeDocumentIs(h.stage(), "editor.txt", "Modified")));
                assertEquals("\uFEFFtoolbar\r\nsecond\r\n", Files.readString(target));

                fx(() -> {
                    var tab = openDocumentTabs(h.stage()).getSelectionModel().getSelectedItem();
                    javafx.event.Event.fireEvent(tab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                    assertTrue(openDocumentTabs(h.stage()).getTabs().contains(tab));
                    return null;
                });
                answerDocumentClose("cancel");
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage()));
                    assertEquals("kept\nsecond\n", editorText(editor));
                    h.stage().fireEvent(new javafx.stage.WindowEvent(h.stage(), javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST));
                    return null;
                });

                var session = fx(h.window()::projectSession);
                var request = new ProjectSourceReader.FileEntry("other.txt");
                var otherSnapshot = (ProjectSourceReader.Snapshot) session.sourceReader().orElseThrow().read(request, () -> false);
                var documents = session.documents().orElseThrow();
                var other = documents.open((ProjectDocuments.Prepared) documents.prepare(request, otherSnapshot, () -> false));
                other.replace(other.snapshot().revision(), 0, 5, "now dirty");
                answerDocumentClose("discard");
                assertSame(session, fx(h.window()::projectSession), "A target that was initially clean changed during confirmation");
                assertEquals("kept\nsecond\n", fx(() -> editorText(editor)));
                other.replace(other.snapshot().revision(), 0, "now dirty".length(), "other");

                var canceled = fx(h.window()::closeAsync).toCompletableFuture();
                answerDocumentClose("cancel");
                assertThrows(CancellationException.class, canceled::join);
                assertSame(session, fx(h.window()::projectSession));
                fx(() -> {
                    var menu = (MenuBar) h.stage().getScene().lookup("#studio-menus");
                    menu.getMenus().getFirst().getItems().stream().filter(item -> "studio-quit".equals(item.getId()))
                            .findFirst().orElseThrow().fire();
                    return null;
                });
                answerDocumentClose("cancel");
                assertSame(session, fx(h.window()::projectSession));

                Files.writeString(target, "\uFEFFexternal\r\n");
                fx(() -> {
                    closeActiveDocument(h.stage());
                    return null;
                });
                answerDocumentClose("save");
                await(() -> fx(() -> activeDocumentIs(h.stage(), "editor.txt", "file changed on disk")));
                assertEquals("kept\nsecond\n", fx(() -> editorText(editor)));
                assertEquals("\uFEFFexternal\r\n", Files.readString(target));
                fx(() -> {
                    closeActiveDocument(h.stage());
                    return null;
                });
                answerDocumentClose("discard");
                await(() -> fx(() -> !documentTabNames(h.stage()).contains("editor.txt")));
                openDocumentLeaf(files, "editor.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage(), "editor.txt", "Project /")));
                fx(() -> {
                    var reopened = activeDocumentEditor(h.stage());
                    assertNotSame(editor, reopened);
                    assertEquals("external\n", editorText(reopened));
                    replaceEditorText(reopened, 0, 8, "saved on close");
                    closeActiveDocument(h.stage());
                    return null;
                });
                answerDocumentClose("save");
                await(() -> Files.readString(target).equals("\uFEFFsaved on close\r\n"));
                await(() -> fx(() -> !activeDocumentIs(h.stage(), "editor.txt", "Project /")));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    void codePersistsPinsAndClosesGroupsInVisualOrder() throws Exception {
        var mapper = new ObjectMapper();
        var states = new ProjectLocalStudioStateStore(mapper);
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var first = catalog.createProject(new ProjectCreationRequest("Authoring tabs", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var other = catalog.createProject(new ProjectCreationRequest("Other tabs", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var names = List.of("alpha.txt", "beta.txt", "prometeu.json", "gamma.txt");
        var original = "top\n    first\n        second\n\n        nested\n\twith tab\n \t    mixed 😀\n"
                + "        " + "wide ".repeat(100) + "\n" + "        continuing\n".repeat(90);
        for (String name : List.of("alpha.txt", "beta.txt", "gamma.txt")) {
            Files.writeString(first.rootPath().resolve(name), original);
        }
        var refAlpha = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "alpha.txt");
        var refManifest = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "prometeu.json");
        var refGamma = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "gamma.txt");
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, new LspLifecyclePort() {
                         @Override public void boot(ProjectReference project) {}
                         @Override public void shutdown(ProjectReference project) {}
                     }, new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations),
                     p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = support.launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, first);
                var files = showFilesForOpening(h);
                var alpha = openAuthoringDocument(h.stage(), files, "alpha.txt");
                openAuthoringDocument(h.stage(), files, "beta.txt");
                var readOnly = openAuthoringDocument(h.stage(), files, "prometeu.json");
                var gamma = openAuthoringDocument(h.stage(), files, "gamma.txt");
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage());
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "alpha.txt"), "code-pin-tab");
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "prometeu.json"), "code-pin-tab");
                    assertEquals(names, documentTabNames(h.stage()));
                    assertSame(gamma, activeDocumentEditor(h.stage()));
                    assertFalse((Boolean) editorCall(readOnly, "isEditable"));
                    var manifestText = editorText(readOnly);
                    pressEditorEnter(readOnly);
                    assertEquals(manifestText, editorText(readOnly));
                    assertTrue(documentTab(h.stage(), "prometeu.json").getGraphic().lookup(".code-document-dot").isVisible());
                    tabs.getSelectionModel().selectFirst();
                    return null;
                });
                verifyAuthoringEditor(h, alpha, original);
                var expected = fx(() -> {
                    openDocumentTabs(h.stage()).getSelectionModel().selectLast();
                    var state = h.window().projectSession().projectLocalStudioState().codeDocumentsState();
                    assertEquals(refGamma, state.active());
                    assertEquals(List.of(refAlpha, refManifest), state.pinned());
                    assertEquals(List.of(), states.load(other).codeDocumentsState().ordered());
                    return state;
                });
                closeProject(h);
                assertEquals(expected, states.load(first).codeDocumentsState());

                openCode(h, other);
                assertNull(fx(() -> openDocumentTabs(h.stage())));
                assertEquals(CodeDocumentsState.DEFAULT, states.load(other).codeDocumentsState());
                closeProject(h);

                openCode(h, first);
                await(() -> fx(() -> openDocumentTabs(h.stage()) != null && documentTabNames(h.stage()).equals(names)
                        && openDocumentTabs(h.stage()).getSelectionModel().getSelectedItem().getText().equals("gamma.txt")));
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage());
                    var manifest = documentTab(h.stage(), "prometeu.json");
                    assertTrue(documentTab(h.stage(), "alpha.txt").getGraphic().lookup(".code-document-pin").isVisible());
                    assertTrue(manifest.getGraphic().lookup(".code-document-pin").isVisible());
                    assertFalse(documentTab(h.stage(), "gamma.txt").getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "alpha.txt"), "code-move-tab-right");
                    assertEquals(List.of("beta.txt", "alpha.txt", "prometeu.json", "gamma.txt"), documentTabNames(h.stage()));
                    chooseDocumentMenuItem(h.stage(), manifest, "code-close-tabs-left");
                    assertEquals(List.of("prometeu.json", "gamma.txt"), documentTabNames(h.stage()));
                    assertEquals("gamma.txt", tabs.getSelectionModel().getSelectedItem().getText());
                    assertEquals(List.of(refManifest), h.window().projectSession().projectLocalStudioState().codeDocumentsState().pinned());
                    chooseDocumentMenuItem(h.stage(), manifest, "code-close-tabs-right");
                    assertEquals(List.of("prometeu.json"), documentTabNames(h.stage()));
                    assertSame(manifest, tabs.getSelectionModel().getSelectedItem());
                    return null;
                });

                var reopenedFiles = showFilesForOpening(h);
                openAuthoringDocument(h.stage(), reopenedFiles, "beta.txt");
                openAuthoringDocument(h.stage(), reopenedFiles, "alpha.txt");
                fx(() -> {
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "beta.txt"), "code-close-tabs-others");
                    assertEquals(List.of("beta.txt"), documentTabNames(h.stage()));
                    return null;
                });
                openAuthoringDocument(h.stage(), reopenedFiles, "prometeu.json");
                fx(() -> {
                    var manifest = documentTab(h.stage(), "prometeu.json");
                    var beta = documentTab(h.stage(), "beta.txt");
                    assertFalse(manifest.getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage(), manifest, "code-pin-tab");
                    chooseDocumentMenuItem(h.stage(), beta, "code-pin-tab");
                    chooseDocumentMenuItem(h.stage(), beta, "code-unpin-tab");
                    chooseDocumentMenuItem(h.stage(), manifest, "code-close-tabs-unpinned");
                    assertEquals(List.of("prometeu.json"), documentTabNames(h.stage()));
                    chooseDocumentMenuItem(h.stage(), manifest, "code-close-tabs-all");
                    assertNull(openDocumentTabs(h.stage()));
                    assertEquals(CodeDocumentsState.DEFAULT, h.window().projectSession().projectLocalStudioState().codeDocumentsState());
                    return null;
                });
                await(() -> fx(() -> h.stage().getScene().lookup("#code-documents-notice") != null));
                fx(() -> {
                    var scene = h.stage().getScene();
                    var notice = scene.lookup("#code-documents-notice");
                    assertNull(notice.getAccessibleText());
                    for (String selector : List.of(".code-notice-title", ".code-notice-detail")) {
                        var label = (Label) notice.lookup(selector);
                        assertFalse(label.isVisible());
                        assertFalse(label.isManaged());
                        assertNull(label.getText());
                    }
                    assertTrue(visibleInWindow(scene.lookup("#code-command-bar")));
                    return null;
                });
                capture(h.stage(), "code-usages-empty-editor");
                assertEquals(original, Files.readString(first.rootPath().resolve("alpha.txt")));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    void codeGroupCloseConfirmsDraftsAndKeepsTabsWhenSaveFails() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Close draft tabs", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var alpha = ref.rootPath().resolve("alpha.txt");
        var beta = ref.rootPath().resolve("beta.txt");
        var manifest = ref.rootPath().resolve("prometeu.json");
        Files.writeString(alpha, "original");
        Files.writeString(beta, "original");
        var manifestBytes = Files.readAllBytes(manifest);
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, new LspLifecyclePort() {
                         @Override public void boot(ProjectReference project) {}
                         @Override public void shutdown(ProjectReference project) {}
                     }, new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations),
                     p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = support.launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                var alphaEditor = openAuthoringDocument(h.stage(), files, "alpha.txt");
                var betaEditor = openAuthoringDocument(h.stage(), files, "beta.txt");
                var manifestEditor = openAuthoringDocument(h.stage(), files, "prometeu.json");
                fx(() -> {
                    replaceEditorText(alphaEditor, 0, "original".length(), "draft alpha");
                    replaceEditorText(betaEditor, 0, "original".length(), "draft beta");
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "alpha.txt"), "code-pin-tab");
                    chooseDocumentMenuItem(h.stage(), documentTab(h.stage(), "prometeu.json"), "code-pin-tab");
                    var pinnedDraft = documentTab(h.stage(), "alpha.txt");
                    assertTrue(pinnedDraft.getGraphic().lookup(".code-document-dot").isVisible());
                    assertTrue(pinnedDraft.getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage(), "code-close-tabs-unpinned");
                    return null;
                });
                assertCloseDrafts("beta.txt");
                answerDocumentClose("cancel");
                fx(() -> {
                    assertSame(manifestEditor, activeDocumentEditor(h.stage()));
                    assertEquals(List.of("alpha.txt", "beta.txt", "prometeu.json"), documentTabNames(h.stage()));
                    assertEquals("draft alpha", editorText(alphaEditor));
                    assertEquals("draft beta", editorText(betaEditor));
                    chooseDocumentMenuItem(h.stage(), "code-close-tabs-all");
                    return null;
                });
                assertCloseDrafts("alpha.txt\nbeta.txt");
                Files.writeString(beta, "external");
                answerDocumentClose("save");
                await(() -> fx(() -> documentTab(h.stage(), "beta.txt").getTooltip().getText().contains("file changed on disk")));
                assertEquals("draft alpha", Files.readString(alpha));
                assertEquals("external", Files.readString(beta));
                fx(() -> {
                    assertSame(manifestEditor, activeDocumentEditor(h.stage()));
                    assertEquals(List.of("alpha.txt", "beta.txt", "prometeu.json"), documentTabNames(h.stage()));
                    assertEquals("draft beta", editorText(betaEditor));
                    chooseDocumentMenuItem(h.stage(), "code-close-tabs-unpinned");
                    return null;
                });
                assertCloseDrafts("beta.txt");
                answerDocumentClose("discard");
                await(() -> fx(() -> documentTabNames(h.stage()).equals(List.of("alpha.txt", "prometeu.json"))));
                assertEquals("external", Files.readString(beta));
                var reopened = openAuthoringDocument(h.stage(), files, "beta.txt");
                fx(() -> {
                    assertEquals("external", editorText(reopened));
                    replaceEditorText(alphaEditor, 0, "draft alpha".length(), "saved alpha");
                    replaceEditorText(reopened, 0, "external".length(), "saved beta");
                    chooseDocumentMenuItem(h.stage(), "code-close-tabs-all");
                    return null;
                });
                assertCloseDrafts("alpha.txt\nbeta.txt");
                answerDocumentClose("save");
                await(() -> fx(() -> openDocumentTabs(h.stage()) == null));
                assertEquals("saved alpha", Files.readString(alpha));
                assertEquals("saved beta", Files.readString(beta));
                assertArrayEquals(manifestBytes, Files.readAllBytes(manifest));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

}
