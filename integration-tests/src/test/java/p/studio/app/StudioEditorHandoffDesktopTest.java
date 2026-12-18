package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.AcpSettings;
import p.studio.api.ai.AgentConnection;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;
import p.studio.core.session.ProjectAgentConnection;

@Tag("integration")
class StudioEditorHandoffDesktopTest extends StudioDesktopWindowSupport {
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
    void codeRejectsNativeEditDuringHandoffAndReprojectsFastReclaim() throws Exception {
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
                                "Editing authority",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var source = ref.rootPath().resolve("notes.txt");
        Files.writeString(source, "original");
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
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "notes.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "notes.txt", "Project /")));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            var automation = fx(h.window::projectSession).automation();
            var blocker = new CompletableFuture<Boolean>();
            try (var registered =
                    automation.registerDocuments(
                            new p.studio.api.automation.DocumentHandoff() {
                                @Override
                                public CompletionStage<Boolean> hasUnsavedChanges() {
                                    return blocker;
                                }

                                @Override
                                public CompletionStage<Void> saveAll() {
                                    return CompletableFuture.completedFuture(null);
                                }

                                @Override
                                public CompletionStage<Void> refreshFromDisk() {
                                    return CompletableFuture.completedFuture(null);
                                }
                            })) {
                var grant =
                        fx(() -> {
                            var waiting = automation.grant(false);
                            assertTrue(automation.snapshot().handoffPending());
                            assertTrue(
                                    (Boolean) editorCall(editor, "isEditable"),
                                    "The queued automation notification has not reached the editor");
                            replaceEditorText(editor, 0, 8, "rejected");
                            return waiting;
                        });
                blocker.complete(true);
                assertFalse(grant.toCompletableFuture().get(10, TimeUnit.SECONDS).success());
            } finally {
                blocker.complete(true);
            }
            await(() ->
                    fx(() ->
                            editorText(editor).equals("original")
                                    && (Boolean) editorCall(editor, "isEditable")));
            fx(() -> {
                assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                assertFalse((Boolean) editorCall(editor, "isRedoAvailable"));
                return null;
            });

            // Delay the FX publication callback until the complete grant/reclaim cycle is over.
            fx(() -> {
                var granted =
                        automation.grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(granted.success(), granted.diagnostic());
                Files.writeString(source, "from automation");
                var reclaimed = automation.reclaim().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(reclaimed.success(), reclaimed.diagnostic());
                assertEquals("original", editorText(editor));
                return null;
            });
            await(() ->
                    fx(() ->
                            editorText(editor).equals("from automation")
                                    && (Boolean) editorCall(editor, "isEditable")));
            assertFalse(fx(() -> (Boolean) editorCall(editor, "isUndoAvailable")));
        }
    }

    @Test
    void integratedAgentReturnsReconciledEditorsAfterTheWorkerActuallyStops() throws Exception {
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
                                "Integrated handoff",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var source = ref.rootPath().resolve("src/main.pbs");
        var empty = ref.rootPath().resolve("src/empty.txt");
        String original = "fn main() -> int { return 12345; }\n";
        String changed = "// agent edit\n";
        Files.writeString(source, original);
        var peer = new HandoffAgentPeer();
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
                                        AutomationConnectionLifecycle.none(),
                                        AgentIntegrationPreparation.unavailable(),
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
            var connection = new AtomicReference<ProjectAgentConnection>();
            fx(() -> {
                h.window.setAgentConnections(root -> {
                    var agent =
                            new ProjectAgentConnection(
                                    peer,
                                    access.requireAutomation(root),
                                    () -> new AgentIntegrationPreparation.Result(true, "ready"),
                                    h.worker);
                    connection.set(agent);
                    return agent;
                });
                return null;
            });
            openCode(h, ref);
            var project = fx(h.window::projectSession);
            var automation = project.automation();
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "main.pbs");
            await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
            var documentTabs = fx(() -> openDocumentTabs(h.stage));
            var mainTab = fx(() -> documentTabs.getSelectionModel().getSelectedItem());
            var editor = fx(() -> activeDocumentEditor(h.stage));
            var projectTabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            var code = fx(() -> tabWithId(projectTabs, "code-tab"));
            var ai = fx(() -> tabWithId(projectTabs, "ai-tab"));
            var commands =
                    fx(() ->
                            List.of("new", "save", "saveAll", "format").stream()
                                    .map(command ->
                                            (Button)
                                                    h.stage
                                                            .getScene()
                                                            .lookup("#code-command-" + command))
                                    .toList());
            Callable<Void> selectsCode =
                    () -> {
                        projectTabs.getSelectionModel().select(code);
                        return null;
                    };

            try {
                fx(() -> {
                    replaceEditorText(editor, 0, 0, "// local edit\n");
                    return null;
                });
                fire(h.stage, "code-command-new");
                var emptyEditor = fx(() -> activeDocumentEditor(h.stage));
                fire(h.stage, "ai-prompt-toggle");
                fire(h.stage, "ai-compact-new-chat");
                var prompt = fx(() -> (TextArea) h.stage.getScene().lookup("#ai-prompt"));
                fx(() -> {
                    prompt.setText("Update the project");
                    return null;
                });
                await(() -> fx(() -> !h.stage.getScene().lookup("#ai-send").isDisabled()));
                fire(h.stage, "ai-send");
                await(() ->
                        fx(() ->
                                ((Label) h.stage.getScene().lookup("#ai-activity"))
                                        .getText()
                                        .contains("Save or cancel unsaved edits")));
                assertFalse(connection.get().busy());
                assertNull(peer.delivered.poll());
                assertEquals(original, Files.readString(source));
                assertEquals("Update the project", fx(prompt::getText));

                fx(selectsCode);
                assertEquals("", fx(() -> editorText(emptyEditor)));
                assertTrue(fx(() -> activeDocumentIs(h.stage, "Untitled", "Modified")));
                beginDraftSave(h.stage, "code-command-saveAll");
                answerDraftDestination("src/empty.txt");
                await(() ->
                        fx(() ->
                                activeDocumentIs(h.stage, "empty.txt", "Project /")
                                        && !mainTab.getTooltip().getText().contains("Modified")));
                assertEquals("// local edit\n" + original, Files.readString(source));
                assertEquals("", Files.readString(empty));
                fx(() -> {
                    documentTabs.getSelectionModel().select(mainTab);
                    selectEditorRange(editor, 2, editorText(editor).length());
                    projectTabs.getSelectionModel().select(ai);
                    return null;
                });

                fire(h.stage, "ai-send");
                var turn = peer.delivered.poll(10, TimeUnit.SECONDS);
                assertNotNull(turn);
                await(() ->
                        fx(() -> code.isDisable() && !(Boolean) editorCall(editor, "isEditable")));
                var started = new CompletableFuture<Void>();
                var release = new CompletableFuture<Void>();
                try {
                    var task = automation.acquire().task();
                    assertNotNull(task);
                    var operation =
                            automation.submit(
                                    task,
                                    "write source",
                                    () -> {
                                        started.complete(null);
                                        release.join();
                                        Files.writeString(source, changed);
                                        return new AutomationOutcome(
                                                AutomationOutcome.Kind.SUCCEEDED,
                                                0,
                                                0,
                                                List.of(),
                                                null);
                                    });
                    started.get(10, TimeUnit.SECONDS);
                    fire(h.stage, "ai-cancel");
                    await(() -> automation.snapshot().state() == ControlState.RETURNING_CONTROL);
                    assertFalse(operation.termination().toCompletableFuture().isDone());
                    assertTrue(turn.isDone(), "The agent has acknowledged cancellation");
                    fx(() -> {
                        assertTrue(code.isDisable());
                        assertFalse((Boolean) editorCall(editor, "isEditable"));
                        assertFalse(mainTab.isClosable());
                        mainTab.getOnCloseRequest()
                                .handle(new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                        for (var command : commands) {
                            assertTrue(command.isDisabled(), command.getId());
                            command.getOnAction().handle(new javafx.event.ActionEvent());
                        }
                        editor.fireEvent(
                                new KeyEvent(
                                        KeyEvent.KEY_TYPED,
                                        "x",
                                        "x",
                                        KeyCode.UNDEFINED,
                                        false,
                                        false,
                                        false,
                                        false));
                        assertEquals(2, documentTabs.getTabs().size());
                        assertEquals("// local edit\n" + original, editorText(editor));
                        return null;
                    });
                } finally {
                    release.complete(null);
                }
                await(() ->
                        fx(() -> !code.isDisable() && (Boolean) editorCall(editor, "isEditable")));
                fx(selectsCode);
                await(() ->
                        fx(() ->
                                activeDocumentReady(h.stage, "main.pbs", "Project /")
                                        && !codeStylesAt(editor, 1).isEmpty()));
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(changed, editorText(editor));
                    assertEquals(2, editorCall(editor, "getAnchor"));
                    assertEquals(changed.length(), editorCall(editor, "getCaretPosition"));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    return null;
                });
                assertEquals("", fx(() -> editorText(emptyEditor)));

                fx(() -> {
                    prompt.setText("Remove the old source");
                    projectTabs.getSelectionModel().select(ai);
                    return null;
                });
                fire(h.stage, "ai-send");
                var removing = peer.delivered.poll(10, TimeUnit.SECONDS);
                assertNotNull(removing);
                Files.move(source, source.resolveSibling("moved.pbs"));
                Files.writeString(source, original);
                removing.complete("end_turn");
                await(() ->
                        fx(() ->
                                !code.isDisable()
                                        && mainTab.getText().equals("Recovered: src/main.pbs")));
                fx(selectsCode);
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(changed, editorText(editor));
                    return null;
                });
                openDocumentLeaf(files, "main.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                var replacementEditor = fx(() -> activeDocumentEditor(h.stage));
                var replacementTab = fx(() -> documentTabs.getSelectionModel().getSelectedItem());
                fx(() -> {
                    assertNotSame(editor, replacementEditor);
                    assertEquals(original, editorText(replacementEditor));
                    assertEquals(3, documentTabs.getTabs().size());
                    documentTabs.getSelectionModel().select(mainTab);
                    return null;
                });
                beginDraftSave(h.stage, "code-command-save");
                await(() ->
                        fx(() ->
                                Window.getWindows().stream()
                                        .anyMatch(window ->
                                                window.isShowing()
                                                        && window.getScene()
                                                                        .lookup(
                                                                                "#code-document-recovery-dialog")
                                                                != null)));
                var review = chatDialog("code-document-recovery-dialog");
                fx(() -> {
                    var versions = (TabPane) review.getScene().lookup(".tab-pane");
                    assertEquals(
                            changed, ((TextArea) versions.getTabs().get(0).getContent()).getText());
                    assertEquals(
                            original,
                            ((TextArea) versions.getTabs().get(2).getContent()).getText());
                    return null;
                });
                fire(review, "code-document-recovery-save-copy");
                answerDraftDestination("src/copy.pbs");
                await(() ->
                        fx(() ->
                                activeDocumentIs(h.stage, "copy.pbs", "Project /")
                                        && (Boolean) editorCall(editor, "isEditable")
                                        && (Boolean) editorCall(replacementEditor, "isEditable")));
                assertSame(editor, fx(() -> activeDocumentEditor(h.stage)));
                assertEquals(changed, Files.readString(ref.rootPath().resolve("src/copy.pbs")));
                assertEquals(original, Files.readString(source));

                String copyDraft = changed + "// local copy edit\n";
                String replacementDraft = "// local replacement edit\n" + original;
                String disk = "// external modification\n" + original;
                fx(() -> {
                    replaceEditorText(editor, 0, editorText(editor).length(), copyDraft);
                    replaceEditorText(
                            replacementEditor,
                            0,
                            editorText(replacementEditor).length(),
                            replacementDraft);
                    assertTrue(mainTab.getTooltip().getText().contains("Modified"));
                    assertTrue(replacementTab.getTooltip().getText().contains("Modified"));
                    return null;
                });
                // Rebinding the copy starts language preparation. Save All captures only
                // editors that are ready to save at the moment it collects the batch.
                await(() ->
                        fx(() -> !h.stage.getScene().lookup("#code-command-save").isDisabled()));
                Files.writeString(source, disk);
                fire(h.stage, "code-command-saveAll");
                try {
                    await(() ->
                            Files.readString(ref.rootPath().resolve("src/copy.pbs"))
                                            .equals(copyDraft)
                                    && fx(() ->
                                            replacementTab
                                                            .getTooltip()
                                                            .getText()
                                                            .contains("Modified")
                                                    && replacementTab
                                                            .getTooltip()
                                                            .getText()
                                                            .contains("changed on disk")));
                } catch (AssertionError timedOut) {
                    var tabStates =
                            fx(() ->
                                    List.of(
                                            mainTab.getTooltip().getText(),
                                            replacementTab.getTooltip().getText(),
                                            ((Label) h.stage.getScene().lookup("#studio-notice"))
                                                    .getText()));
                    throw new AssertionError(
                            "Save All did not finish with both expected outcomes. "
                                    + "Copy on disk: "
                                    + Files.readString(ref.rootPath().resolve("src/copy.pbs"))
                                    + " Tab states and feedback: "
                                    + tabStates,
                            timedOut);
                }
                fx(() -> {
                    assertEquals(replacementDraft, editorText(replacementEditor));
                    projectTabs.getSelectionModel().select(ai);
                    prompt.setText("Update after Save All");
                    return null;
                });
                fire(h.stage, "ai-send");
                await(() ->
                        fx(() ->
                                ((Label) h.stage.getScene().lookup("#ai-activity"))
                                        .getText()
                                        .contains("Save or cancel unsaved edits")));
                assertNull(peer.delivered.poll());
                assertEquals(disk, Files.readString(source));
                assertEquals("Update after Save All", fx(prompt::getText));
            } finally {
                peer.closeAsync();
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static final class HandoffAgentPeer implements AgentConnection {
        final BlockingQueue<CompletableFuture<String>> delivered = new LinkedBlockingQueue<>();
        private volatile CompletableFuture<String> active =
                CompletableFuture.completedFuture("end_turn");

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public Status status() {
            return new Status(State.READY, "");
        }

        @Override
        public AutoCloseable observe(Consumer<Status> listener) {
            listener.accept(status());
            return () -> {};
        }

        @Override
        public void events(Consumer<Event> listener) {}

        @Override
        public void permissions(Function<Permission, CompletionStage<String>> handler) {}

        @Override
        public CompletionStage<Void> connect(AcpSettings settings) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> login() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<String> newSession() {
            return CompletableFuture.completedFuture("handoff");
        }

        @Override
        public Turn prompt(String sessionId, String text) {
            var result = new CompletableFuture<String>();
            active = result;
            delivered.add(result);
            return new Turn(CompletableFuture.completedFuture(null), result);
        }

        @Override
        public CompletionStage<Void> cancel(String sessionId) {
            active.complete("cancelled");
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> closeAsync() {
            return cancel("handoff");
        }
    }
}
