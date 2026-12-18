package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.TreeView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.ScrollEvent;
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
class StudioEditorScrollDesktopTest extends StudioDesktopWindowSupport {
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
    void codeOpensLongFilesAtTopAndScrollsUnderThePointer() throws Exception {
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
                                "Pointer scrolling",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var text = ("Long file with trailing LF " + "x".repeat(220) + "\n").repeat(180);
        for (int index = 0; index < 36; index++) {
            Files.writeString(project.rootPath().resolve("text-%02d.txt".formatted(index)), text);
        }
        var lsp =
                new LspLifecyclePort() {
                    public void boot(ProjectReference reference) {}

                    public void shutdown(ProjectReference reference) {}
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
            openCode(h, project);
            var files = showFilesForOpening(h);
            foreground(h.stage);
            var robot = fx(javafx.scene.robot.Robot::new);
            var originalPointer = fx(robot::getMousePosition);
            var nativeWheel = new AtomicReference<ScrollEvent>();
            fx(() -> {
                h.stage
                        .getScene()
                        .addEventFilter(
                                ScrollEvent.SCROLL,
                                event -> {
                                    if (event.getTarget()
                                            == event.getPickResult().getIntersectedNode()) {
                                        nativeWheel.set(event);
                                    }
                                });
                return null;
            });
            try {
                clickFileRow(robot, files, "text-00.txt", 2);
                await(() -> fx(() -> activeDocumentIs(h.stage, "text-00.txt", "Consultation")));
                var editor =
                        fx(() -> {
                            var current = activeDocumentEditor(h.stage);
                            assertNewEditorAtTop(current, text);
                            return current;
                        });
                clickFileRow(robot, files, "text-01.txt", 1);
                await(() ->
                        fx(() ->
                                files.isFocused()
                                        && files.getSelectionModel().getSelectedIndex()
                                                == fileRow(files, "text-01.txt").getIndex()));

                // The native Robot wheel sign varies by platform. Use the actual JavaFX delta.
                int down = -3;
                double wheelDelta = wheelOver(robot, editor, down, nativeWheel);
                if (wheelDelta > 0) {
                    down = -down;
                    wheelDelta = wheelOver(robot, editor, down, nativeWheel);
                }
                assertTrue(wheelDelta < 0);
                double firstScroll = -wheelDelta;
                await(() -> fx(() -> Math.abs(editorScrollY(editor) - firstScroll) < .5));
                assertTrue(fx(files::isFocused));
                assertEquals(firstScroll, -wheelOver(robot, editor, down, nativeWheel), .5);
                await(() -> fx(() -> Math.abs(editorScrollY(editor) - 2 * firstScroll) < .5));
                assertEquals(firstScroll, wheelOver(robot, editor, -down, nativeWheel), .5);
                await(() -> fx(() -> Math.abs(editorScrollY(editor) - firstScroll) < .5));
                assertTrue(fx(files::isFocused));

                clickFileRow(robot, files, "text-01.txt", 2);
                await(() -> fx(() -> activeDocumentIs(h.stage, "text-01.txt", "Consultation")));
                fx(() -> {
                    assertNewEditorAtTop(activeDocumentEditor(h.stage), text);
                    openDocumentTabs(h.stage).getSelectionModel().selectFirst();
                    return null;
                });
                await(() ->
                        fx(() ->
                                editor.getScene() == h.stage.getScene()
                                        && Math.abs(editorScrollY(editor) - firstScroll) < .5));
                assertEquals(firstScroll, -wheelOver(robot, editor, down, nativeWheel), .5);
                await(() -> fx(() -> Math.abs(editorScrollY(editor) - 2 * firstScroll) < .5));

                var scrollbar =
                        fx(() ->
                                files.lookupAll(".scroll-bar").stream()
                                        .filter(ScrollBar.class::isInstance)
                                        .map(ScrollBar.class::cast)
                                        .filter(bar ->
                                                bar.isVisible()
                                                        && bar.getOrientation()
                                                                == Orientation.VERTICAL)
                                        .findFirst()
                                        .orElseThrow());
                double initialTreeScroll = fx(scrollbar::getValue);
                var focused = fx(() -> h.stage.getScene().getFocusOwner());
                assertTrue(wheelOver(robot, files, down, nativeWheel) < 0);
                await(() -> fx(() -> scrollbar.getValue() > initialTreeScroll));
                fx(() -> {
                    assertSame(focused, h.stage.getScene().getFocusOwner());
                    assertEquals(2 * firstScroll, editorScrollY(editor), .5);
                    assertEquals(0, editorCall(editor, "getCaretPosition"));
                    assertEquals(text, editorText(editor));
                    assertFalse((Boolean) editorCall(editor, "isEditable"));
                    return null;
                });
            } finally {
                fx(() -> {
                    robot.mouseMove(originalPointer);
                    return null;
                });
            }
        }
    }

    private static void assertNewEditorAtTop(Node editor, String text) throws Exception {
        editor.getScene().getRoot().layout();
        assertEquals(0, editorCall(editor, "firstVisibleParToAllParIndex"));
        assertEquals(0, editorScrollY(editor), .5);
        assertEquals(0, editorCall(editor, "getCaretPosition"));
        assertEquals(text, editorText(editor));
    }

    private static void clickFileRow(
            javafx.scene.robot.Robot robot, TreeView<?> tree, String name, int count)
            throws Exception {
        var point = fx(() -> movePointerTo(robot, fileRow(tree, name)));
        await(() -> fx(() -> robot.getMousePosition().distance(point) <= 2));
        for (int index = 0; index < count; index++) {
            fx(() -> {
                robot.mouseClick(MouseButton.PRIMARY);
                return null;
            });
        }
    }

    private static double wheelOver(
            javafx.scene.robot.Robot robot,
            Node region,
            int amount,
            AtomicReference<ScrollEvent> received)
            throws Exception {
        var point = fx(() -> movePointerTo(robot, region));
        await(() -> fx(() -> robot.getMousePosition().distance(point) <= 2));
        fx(() -> {
            received.set(null);
            robot.mouseWheel(amount);
            return null;
        });
        await(() -> received.get() != null);
        return fx(() -> {
            var event = received.get();
            Node hit = event.getPickResult().getIntersectedNode();
            while (hit != null && hit != region) {
                hit = hit.getParent();
            }
            assertSame(region, hit, "Native wheel picked " + event.getTarget());
            return event.getDeltaY();
        });
    }
}
