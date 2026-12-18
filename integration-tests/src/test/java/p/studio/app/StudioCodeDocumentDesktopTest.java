package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import javafx.scene.control.Button;
import javafx.scene.control.MenuBar;
import javafx.scene.control.Tab;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;
import p.studio.api.session.ProjectDocuments;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioCodeDocumentDesktopTest extends StudioDesktopWindowSupport {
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
    void codeEditsSavesReopensAndGuardsWindowAndTabClosure() throws Exception {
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
                                "Edit and save",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var target = ref.rootPath().resolve("editor.txt");
        Files.writeString(target, "\uFEFFfirst\r\nsecond\r\n");
        Files.writeString(ref.rootPath().resolve("other.txt"), "other");
        var lsp =
                new LspLifecyclePort() {
                    @Override
                    public void boot(ProjectReference project) {}

                    @Override
                    public void shutdown(ProjectReference project) {}
                };
        try (var operations = Executors.newSingleThreadExecutor();
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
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
                    editor.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.S,
                                    false,
                                    true,
                                    false,
                                    false));
                    return null;
                });
                await(() -> Files.readString(target).equals("\uFEFFa😀z\r\nsecond\r\n"));
                await(() ->
                        fx(() ->
                                h.stage().getScene().lookup("#code-command-save").isDisabled()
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
                await(() ->
                        fx(() ->
                                !h.stage().getScene().lookup("#code-command-save").isDisabled()
                                        && activeDocumentIs(h.stage(), "editor.txt", "Modified")));
                assertEquals("\uFEFFtoolbar\r\nsecond\r\n", Files.readString(target));

                fx(() -> {
                    var tab = openDocumentTabs(h.stage()).getSelectionModel().getSelectedItem();
                    javafx.event.Event.fireEvent(
                            tab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                    assertTrue(openDocumentTabs(h.stage()).getTabs().contains(tab));
                    return null;
                });
                answerDocumentClose("cancel");
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage()));
                    assertEquals("kept\nsecond\n", editorText(editor));
                    h.stage()
                            .fireEvent(
                                    new javafx.stage.WindowEvent(
                                            h.stage(),
                                            javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST));
                    return null;
                });

                var session = fx(h.window()::projectSession);
                var request = new ProjectSourceReader.FileEntry("other.txt");
                var otherSnapshot =
                        (ProjectSourceReader.Snapshot)
                                session.sourceReader().orElseThrow().read(request, () -> false);
                var documents = session.documents().orElseThrow();
                var other =
                        documents.open(
                                (ProjectDocuments.Prepared)
                                        documents.prepare(request, otherSnapshot, () -> false));
                other.replace(other.snapshot().revision(), 0, 5, "now dirty");
                answerDocumentClose("discard");
                assertSame(
                        session,
                        fx(h.window()::projectSession),
                        "A target that was initially clean changed during confirmation");
                assertEquals("kept\nsecond\n", fx(() -> editorText(editor)));
                other.replace(other.snapshot().revision(), 0, "now dirty".length(), "other");

                var canceled = fx(h.window()::closeAsync).toCompletableFuture();
                answerDocumentClose("cancel");
                assertThrows(CancellationException.class, canceled::join);
                assertSame(session, fx(h.window()::projectSession));
                fx(() -> {
                    var menu = (MenuBar) h.stage().getScene().lookup("#studio-menus");
                    menu.getMenus().getFirst().getItems().stream()
                            .filter(item -> "studio-quit".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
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
                await(() ->
                        fx(() ->
                                activeDocumentIs(h.stage(), "editor.txt", "file changed on disk")));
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
}
