package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioDocumentRecoveryDesktopTest extends StudioDesktopWindowSupport {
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
    void codeRecoveryRestoresCheckpointAndReviewsDivergentSource() throws Exception {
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
                                "Recovery",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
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
                await(() ->
                        Files.readString(cleanFile).startsWith("Saved")
                                && fx(() ->
                                        h.stage
                                                .getScene()
                                                .lookup("#code-command-save")
                                                .isDisabled()));
                fire(h.stage, "code-command-new");
                var unnamed = fx(() -> activeDocumentEditor(h.stage));
                int anchor = draftText.indexOf("Private", draftText.length() / 3);
                fx(() -> {
                    replaceEditorText(unnamed, 0, 0, draftText);
                    chooseDocumentMenuItem(h.stage, "code-move-tab-left");
                    chooseDocumentMenuItem(h.stage, "code-move-tab-left");
                    selectEditorRange(unnamed, anchor + 7, anchor);
                    unnamed.getClass()
                            .getMethod("showParagraphAtTop", int.class)
                            .invoke(unnamed, 40);
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                var savedOrder =
                        fx(() ->
                                openDocumentTabs(h.stage).getTabs().stream()
                                        .map(Tab::getId)
                                        .toList());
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
                await(() ->
                        fx(() ->
                                openDocumentTabs(h.stage) != null
                                        && documentTabNames(h.stage)
                                                .equals(
                                                        List.of(
                                                                "Untitled",
                                                                "recovery.txt",
                                                                "clean.txt"))
                                        && !h.stage
                                                .getScene()
                                                .lookup("#code-command-new")
                                                .isDisabled()));
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    assertEquals(savedOrder, tabs.getTabs().stream().map(Tab::getId).toList());
                    assertSame(
                            tabs.getTabs().getFirst(), tabs.getSelectionModel().getSelectedItem());
                    assertTrue(
                            tabs.getTabs()
                                    .get(1)
                                    .getGraphic()
                                    .lookup(".code-document-pin")
                                    .isVisible());
                    var restored = activeDocumentEditor(h.stage);
                    assertEquals(draftText, editorText(restored));
                    assertEquals(anchor + 7, editorCall(restored, "getAnchor"));
                    assertEquals(anchor, editorCall(restored, "getCaretPosition"));
                    assertFalse((Boolean) editorCall(restored, "isUndoAvailable"));
                    return null;
                });
                try {
                    await(() ->
                            fx(() ->
                                    Math.abs(
                                                    recoveryViewport(activeDocumentEditor(h.stage))
                                                                    .firstParagraph()
                                                            - savedViewport.firstParagraph())
                                            <= 2));
                } catch (AssertionError failure) {
                    var recoveredViewport =
                            fx(() -> recoveryViewport(activeDocumentEditor(h.stage)));
                    throw new AssertionError(
                            "Recovery viewport differed. Saved "
                                    + savedViewport
                                    + ", reopened "
                                    + recoveredViewport,
                            failure);
                }
                capture(h.stage, "code-recovery-restored-layout");
                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(1);
                    return null;
                });
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) != null
                                        && (Boolean)
                                                editorCall(
                                                        activeDocumentEditor(h.stage),
                                                        "isEditable")));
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
                await(() ->
                        fx(() ->
                                openDocumentTabs(h.stage) != null
                                        && documentTabNames(h.stage)
                                                .equals(
                                                        List.of(
                                                                "Untitled",
                                                                "Recovered: src/recovery.txt",
                                                                "clean.txt"))
                                        && !h.stage
                                                .getScene()
                                                .lookup("#code-command-new")
                                                .isDisabled()));
                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(1);
                    assertEquals(changed, editorText(activeDocumentEditor(h.stage)));
                    return null;
                });
                fx(() -> {
                    var editor = activeDocumentEditor(h.stage);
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
                await(() ->
                        fx(() ->
                                Window.getWindows().stream()
                                        .anyMatch(window ->
                                                window.isShowing()
                                                        && window.getScene()
                                                                        .lookup(
                                                                                "#code-document-recovery-dialog")
                                                                != null)));
                assertNull(fx(StudioDesktopEditorSupport::draftDestinationDialog));
                var review = chatDialog("code-document-recovery-dialog");
                fx(() -> {
                    var versions =
                            (TabPane)
                                    ((DialogPane)
                                                    review.getScene()
                                                            .lookup(
                                                                    "#code-document-recovery-dialog"))
                                            .getContent();
                    assertEquals(
                            List.of(changed, base, external),
                            versions.getTabs().stream()
                                    .map(tab -> ((TextArea) tab.getContent()).getText())
                                    .toList());
                    return null;
                });
                capture(review, "code-recovery-conflict-review");
                fx(() -> {
                    var pane =
                            (DialogPane) review.getScene().lookup("#code-document-recovery-dialog");
                    var cancel =
                            pane.getButtonTypes().stream()
                                    .filter(type -> type.getButtonData().isCancelButton())
                                    .findFirst()
                                    .orElseThrow();
                    ((Button) pane.lookupButton(cancel)).fire();
                    return null;
                });
                assertEquals(external, Files.readString(file));
                discardDocumentsForTeardown(h);
                openCode(h, ref);
                await(() ->
                        fx(() ->
                                openDocumentTabs(h.stage) != null
                                        && !h.stage
                                                .getScene()
                                                .lookup("#code-command-new")
                                                .isDisabled()));
                assertEquals(
                        List.of("clean.txt"),
                        fx(() -> documentTabNames(h.stage)),
                        "Confirmed discard must retire both detached drafts");
            } finally {
                var review =
                        fx(() ->
                                Window.getWindows().stream()
                                        .filter(window ->
                                                window.isShowing()
                                                        && window.getScene()
                                                                        .lookup(
                                                                                "#code-document-recovery-dialog")
                                                                != null)
                                        .findFirst()
                                        .orElse(null));
                if (review != null)
                    fx(() -> {
                        review.hide();
                        return null;
                    });
                discardDocumentsForTeardown(h);
            }
        }
    }

    private record RecoveryViewport(
            int firstParagraph, double scrollX, double scrollY, double width, double height) {}

    private static RecoveryViewport recoveryViewport(Node editor) throws Exception {
        var x =
                (javafx.beans.value.ObservableValue<?>)
                        editorCall(editor, "estimatedScrollXProperty");
        var y =
                (javafx.beans.value.ObservableValue<?>)
                        editorCall(editor, "estimatedScrollYProperty");
        var bounds = editor.getLayoutBounds();
        return new RecoveryViewport(
                (Integer) editorCall(editor, "firstVisibleParToAllParIndex"),
                (Double) x.getValue(),
                (Double) y.getValue(),
                bounds.getWidth(),
                bounds.getHeight());
    }
}
