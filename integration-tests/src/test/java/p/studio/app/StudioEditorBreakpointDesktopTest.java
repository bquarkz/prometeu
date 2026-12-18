package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import javafx.scene.control.Button;
import javafx.scene.input.MouseButton;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioEditorBreakpointDesktopTest extends StudioDesktopWindowSupport {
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
    void breakpointGutterPersistsIntentAndShowsChangedSource() throws Exception {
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
                                "Breakpoint fixture",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        Files.writeString(ref.rootPath().resolve("src/probe.pbs"), "\ufefffirst\r\nsecond\r\n");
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
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "probe.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "probe.pbs", "Project /")));
            await(() -> fx(() -> h.stage.getScene().lookup("#code-breakpoint-1") != null));
            fx(() -> {
                var button = h.stage.getScene().lookup("#code-breakpoint-1");
                var gutter = (javafx.scene.layout.HBox) button.getParent().getParent();
                assertEquals(
                        1,
                        gutter.getChildren().indexOf(button.getParent()),
                        "Breakpoint follows the line number");
                assertTrue(
                        button.getBoundsInParent().getWidth() >= 18,
                        "Breakpoint lane provides a generous target");
                assertEquals(
                        button.getParent().getBoundsInLocal().getHeight(),
                        button.getBoundsInParent().getHeight(),
                        0.5,
                        "Breakpoint target fills the height of the line");
                return null;
            });
            foreground(h.stage);
            fx(() -> {
                var button = h.stage.getScene().lookup("#code-breakpoint-1");
                var bounds = button.localToScreen(button.getBoundsInLocal());
                var robot = new javafx.scene.robot.Robot();
                robot.mouseMove(bounds.getMaxX() - 2, bounds.getMaxY() - 2);
                return null;
            });
            await(() ->
                    fx(() ->
                            h.stage.getScene().lookup("#code-breakpoint-1") instanceof Button button
                                    && button.getStyleClass().contains("breakpoint-empty")
                                    && button.isHover()));
            fx(() -> {
                new javafx.scene.robot.Robot().mouseClick(MouseButton.PRIMARY);
                return null;
            });
            await(() -> states.load(ref).codeEditorState().breakpoints().size() == 1);
            var point = states.load(ref).codeEditorState().breakpoints().getFirst();
            assertEquals(1, point.line());
            assertTrue(point.enabled());
            assertEquals(
                    p.studio.api.execution.ExecutionSources.digest(
                            Files.readAllBytes(ref.rootPath().resolve("src/probe.pbs"))),
                    point.revision());
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fx(() -> {
                replaceEditorText(editor, 0, 0, "x");
                return null;
            });
            await(() ->
                    fx(() ->
                            h.stage.getScene().lookup("#code-breakpoint-1") instanceof Button button
                                    && button.getStyleClass().contains("breakpoint-changed")));
            fire(h.stage, "code-command-save");
            await(() ->
                    Files.readString(ref.rootPath().resolve("src/probe.pbs"))
                            .startsWith("\ufeffx"));
            await(() -> fx(() -> !activeDocumentIs(h.stage, "probe.pbs", "Modified")));
        }
    }
}
