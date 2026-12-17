package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.TreeView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.LspLifecyclePort;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;

@Tag("integration")
class StudioEditorScrollDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeOpensLongFilesAtTopAndScrollsUnderThePointer() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Pointer scrolling", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var text = ("Long file with trailing LF " + "x".repeat(220) + "\n").repeat(180);
        for (int index = 0; index < 36; index++) {
            Files.writeString(project.rootPath().resolve("text-%02d.txt".formatted(index)), text);
        }
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference reference) {}
            public void shutdown(ProjectReference reference) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, project);
            var files = showFilesForOpening(h);
            foreground(h.stage);
            var robot = fx(javafx.scene.robot.Robot::new);
            var originalPointer = fx(robot::getMousePosition);
            var nativeWheel = new AtomicReference<ScrollEvent>();
            fx(() -> {
                h.stage.getScene().addEventFilter(ScrollEvent.SCROLL, event -> {
                    if (event.getTarget() == event.getPickResult().getIntersectedNode()) {
                        nativeWheel.set(event);
                    }
                });
                return null;
            });
            try {
                clickFileRow(robot, files, "text-00.txt", 2);
                await(() -> fx(() -> activeDocumentIs(h.stage, "text-00.txt", "Consultation")));
                var editor = fx(() -> {
                    var current = activeDocumentEditor(h.stage);
                    assertNewEditorAtTop(current, text);
                    return current;
                });
                clickFileRow(robot, files, "text-01.txt", 1);
                await(() -> fx(() -> files.isFocused() && files.getSelectionModel().getSelectedIndex()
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
                await(() -> fx(() -> editor.getScene() == h.stage.getScene()
                        && Math.abs(editorScrollY(editor) - firstScroll) < .5));
                assertEquals(firstScroll, -wheelOver(robot, editor, down, nativeWheel), .5);
                await(() -> fx(() -> Math.abs(editorScrollY(editor) - 2 * firstScroll) < .5));

                var scrollbar = fx(() -> files.lookupAll(".scroll-bar").stream()
                        .filter(ScrollBar.class::isInstance).map(ScrollBar.class::cast)
                        .filter(bar -> bar.isVisible() && bar.getOrientation() == Orientation.VERTICAL)
                        .findFirst().orElseThrow());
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
                fx(() -> { robot.mouseMove(originalPointer); return null; });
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

    private static void clickFileRow(javafx.scene.robot.Robot robot, TreeView<?> tree, String name, int count) throws Exception {
        var point = fx(() -> movePointerTo(robot, fileRow(tree, name)));
        await(() -> fx(() -> robot.getMousePosition().distance(point) <= 2));
        for (int index = 0; index < count; index++) {
            fx(() -> { robot.mouseClick(MouseButton.PRIMARY); return null; });
        }
    }

    private static double wheelOver(javafx.scene.robot.Robot robot, Node region, int amount,
                                    AtomicReference<ScrollEvent> received) throws Exception {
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

    @Test void codeKeepsNativeWheelInEditorAndTabsAfterSemanticPresentation() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = copyPongForConsultation(catalog);
        var root = project.rootPath();
        Files.writeString(root.resolve("src/game/main.pbs"),
                ("\n// scroll marker " + "x".repeat(220)).repeat(180) + "\n", StandardOpenOption.APPEND);
        var overflow = java.util.stream.IntStream.range(0, 14)
                .mapToObj(index -> "overflow-document-with-long-filename-%02d.txt".formatted(index)).toList();
        for (String name : overflow) {
            Files.writeString(root.resolve(name), "placeholder");
        }
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var release = new CompletableFuture<Void>();
        var ready = new CompletableFuture<ProjectLanguageService.ViewPresentation>();
        var openings = new AtomicInteger();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference ref) { backend.boot(ref); }
                @Override public void shutdown(ProjectReference ref) { backend.shutdown(ref); }
                @Override public void bindEditorDocuments(ProjectReference ref,
                        Supplier<List<ProjectDocuments.Document>> documents) {
                    backend.bindEditorDocuments(ref, documents);
                }
                @Override public ProjectLanguageService language(ProjectReference ref) {
                    var service = backend.language(ref);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) {
                            return service.query(request);
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openView(ProjectSourceReader.Request request,
                                ProjectSourceReader.Snapshot source, BooleanSupplier cancelled) {
                            return gated(source.path(), () -> service.openView(request, source, cancelled));
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document source, BooleanSupplier cancelled) {
                            return gated(source.path(), () -> service.openEditorView(source, cancelled));
                        }
                        private CompletionStage<Optional<ReadOnlyView>> gated(String path,
                                Supplier<CompletionStage<Optional<ReadOnlyView>>> open) {
                            int admission = openings.incrementAndGet();
                            if (path.endsWith("mod.barrel")) {
                                return CompletableFuture.completedFuture(Optional.empty());
                            }
                            if (admission == 1) {
                                return open.get();
                            }
                            return open.get().thenCompose(result -> {
                                result.ifPresent(view -> ready.complete(view.presentation()));
                                return release.thenApply(ignored -> result.map(view -> new ReadOnlyView() {
                                    @Override public ViewPresentation presentation() { return view.presentation(); }
                                    @Override public CompletionStage<Optional<String>> hover(Position position) {
                                        return CompletableFuture.completedFuture(Optional.empty());
                                    }
                                    @Override public void close() { view.close(); }
                                }));
                            });
                        }
                    };
                }
            };
            try (var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                         new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                         new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                         p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
                 var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
                openCode(h, project);
                fire(h.stage, "code-show-problems");
                await(() -> fx(() -> h.stage.getScene().lookup("#code-problems-list") instanceof ListView<?>));
                var files = showFilesForOpening(h);
                foreground(h.stage);
                for (String name : overflow) {
                    openDocumentLeaf(files, name);
                    await(() -> fx(() -> activeDocumentIs(h.stage, name, "Project /")));
                }
                filterDocumentTree(files, "src/game/main.pbs");
                selectDocumentLeafInFilteredTree(files, "main.pbs");
                var robot = fx(javafx.scene.robot.Robot::new);
                var originalPointer = fx(robot::getMousePosition);
                var nativeWheel = new AtomicReference<ScrollEvent>();
                fx(() -> {
                    h.stage.getScene().addEventFilter(ScrollEvent.SCROLL, event -> {
                        if (event.getTarget() == event.getPickResult().getIntersectedNode()) {
                            nativeWheel.set(event);
                        }
                    });
                    return null;
                });
                try {
                    var initial = firstTabStyles(h.stage, "main.pbs", 0);
                    clickFileRow(robot, files, "main.pbs", 2);
                    assertTrue(initial.get(10, TimeUnit.SECONDS).stream().anyMatch(style -> style.startsWith("code-token-")));
                    await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /")
                            && hasSemanticText(activeDocumentEditor(h.stage))));
                    var editor = fx(() -> activeDocumentEditor(h.stage));
                    fx(() -> {
                        var selection = openDocumentTabs(h.stage).getSelectionModel();
                        var main = selection.getSelectedItem();
                        selection.select(selection.getSelectedIndex() - 1);
                        selection.select(main);
                        assertSame(editor, activeDocumentEditor(h.stage));
                        assertTrue(visibleInWindow(editor), "A previously displayed tab stays visible on return");
                        return null;
                    });
                    await(() -> fx(() -> problemsPlaceholderText(h.stage).contains("Analyzing")));
                    fire(h.stage, "code-show-problems");
                    await(() -> fx(() -> h.stage.getScene().lookup("#code-problems-list") == null));
                    await(() -> fx(() -> !semanticCurrent(editor) && hasTokenPaint(editor, "import", "#7fb8ff")));
                    fx(() -> {
                        assertTokenPaint(editor, "import", "#7fb8ff");
                        assertTrue((Boolean) editorCall(editor, "isEditable"));
                        return null;
                    });
                    var header = fx(() -> openDocumentTabs(h.stage).lookup(".tab-header-area"));
                    var firstHeader = fx(() -> header.lookup(".headers-region").lookup(".tab"));
                    clickFileRow(robot, files, "main.pbs", 1);
                    await(() -> fx(() -> h.stage.isFocused() && files.isFocused()));
                    assertFalse(fx(() -> hasSemanticText(editor)));

                    // Resolve direction from the native event. Robot's wheel sign varies by platform.
                    int down = -3;
                    double delta = wheelOver(robot, editor, down, nativeWheel);
                    if (delta > 0) {
                        down = -down;
                        delta = wheelOver(robot, editor, down, nativeWheel);
                    }
                    assertTrue(delta < 0);
                    double initialY = -delta;
                    await(() -> fx(() -> Math.abs(editorScrollY(editor) - initialY) < .5));
                    // Set a position strictly inside the first paragraph while the semantic paint is held.
                    double fractionalY = 5;
                    fx(() -> {
                        editor.getClass().getMethod("scrollYToPixel", double.class).invoke(editor, fractionalY);
                        return null;
                    });
                    await(() -> fx(() -> Math.abs(editorScrollY(editor) - fractionalY) < .5));
                    int firstBeforePaint = fx(() -> (Integer) editorCall(editor, "firstVisibleParToAllParIndex"));
                    double topBeforePaint = fx(() -> editorParagraphTop(editor, firstBeforePaint));
                    assertEquals(0, firstBeforePaint);
                    assertTrue(topBeforePaint < fx(() -> ((Region) editor).getInsets().getTop()));
                    double initialHeader = fx(() -> headerX(firstHeader));
                    assertTrue(initialHeader < 0, "Headers are overflowing");
                    double headerDelta = wheelOver(robot, header, -down, nativeWheel);
                    assertTrue(headerDelta > 0);
                    double beforePaintHeader = initialHeader + headerDelta;
                    try {
                        await(() -> fx(() -> Math.abs(headerX(firstHeader) - beforePaintHeader) < .5));
                    } catch (AssertionError failure) {
                        double actualHeader = fx(() -> headerX(firstHeader));
                        throw new AssertionError("Native header scroll before semantic paint: initial=" + initialHeader
                                + ", deltaX=" + nativeWheel.get().getDeltaX() + ", deltaY=" + headerDelta
                                + ", expected=" + beforePaintHeader + ", actual=" + actualHeader, failure);
                    }

                    var actual = ready.get(15, TimeUnit.SECONDS);
                    assertFalse(actual.spans().isEmpty());
                    assertFalse(actual.themes().isEmpty());
                    release.complete(null);
                    // Observe natural pulses only. Forcing layout would hide the scroll regression.
                    await(() -> fx(() -> hasSemanticText(editor)));
                    assertTrue(fx(() -> h.stage.isFocused() && files.isFocused()));
                    assertEquals(fractionalY, fx(() -> editorScrollY(editor)), .5);
                    assertEquals(firstBeforePaint, fx(() -> editorCall(editor, "firstVisibleParToAllParIndex")));
                    assertEquals(topBeforePaint, fx(() -> editorParagraphTop(editor, firstBeforePaint)), .5);
                    assertEquals(beforePaintHeader, fx(() -> headerX(firstHeader)), .5);

                    double paintedHeader = beforePaintHeader + wheelOver(robot, header, -down, nativeWheel);
                    await(() -> fx(() -> Math.abs(headerX(firstHeader) - paintedHeader) < .5));
                    double reversedHeader = paintedHeader + wheelOver(robot, header, down, nativeWheel);
                    await(() -> fx(() -> Math.abs(headerX(firstHeader) - reversedHeader) < .5));
                    double paintedY = fractionalY - wheelOver(robot, editor, down, nativeWheel);
                    await(() -> fx(() -> Math.abs(editorScrollY(editor) - paintedY) < .5));
                    double reversedY = paintedY - wheelOver(robot, editor, -down, nativeWheel);
                    await(() -> fx(() -> Math.abs(editorScrollY(editor) - reversedY) < .5));
                    fx(() -> {
                        assertTrue(h.stage.isFocused() && files.isFocused());
                        assertSame(files, h.stage.getScene().getFocusOwner());
                        assertSame(editor, activeDocumentEditor(h.stage));
                        assertTrue(semanticCurrent(editor));
                        assertEquals(0, editorCall(editor, "getCaretPosition"));
                        assertTrue((Boolean) editorCall(editor, "isEditable"));
                        System.out.printf("Semantic wheel handoff: source focus retained, Y %.1f -> %.1f -> %.1f,"
                                        + " header X %.1f -> %.1f -> %.1f%n",
                                fractionalY, paintedY, reversedY, beforePaintHeader, paintedHeader, reversedHeader);
                        return null;
                    });
                    assertEquals(2, openings.get());

                    fire(h.stage, "code-show-problems");
                    filterDocumentTree(files, "src/game/mod.barrel");
                    selectDocumentLeafInFilteredTree(files, "mod.barrel");
                    var fallback = firstTabStyles(h.stage, "mod.barrel", 0);
                    fx(() -> { enterSource(files); return null; });
                    var lexical = fallback.get(10, TimeUnit.SECONDS);
                    assertTrue(lexical.stream().anyMatch(style -> style.startsWith("code-token-")));
                    await(() -> fx(() -> activeDocumentIs(h.stage, "mod.barrel", "Project /")
                            && problemsPlaceholderText(h.stage).equals("Diagnostics unavailable")
                            && visibleInWindow(activeDocumentEditor(h.stage))));
                    assertEquals(lexical, fx(() -> codeStylesAt(activeDocumentEditor(h.stage), 0)));
                    assertTrue(fx(() -> ((Label) h.stage.getScene().lookup("#code-document-access"))
                            .getText().contains("Basic highlighting")));
                    assertEquals(3, openings.get());
                } finally {
                    release.complete(null);
                    fx(() -> { robot.mouseMove(originalPointer); return null; });
                }
            }
        }
    }

    private static String problemsPlaceholderText(Stage stage) {
        return stage.getScene().lookup("#code-problems-list") instanceof ListView<?> list
                && list.getPlaceholder() instanceof Label label ? label.getText() : "";
    }

    private static double headerX(Node header) {
        return header.localToScene(header.getBoundsInLocal()).getMinX();
    }

    private static double editorParagraphTop(Node editor, int paragraph) throws Exception {
        var gutter = (Node) editor.getClass().getMethod("getParagraphGraphic", int.class).invoke(editor, paragraph);
        return editor.sceneToLocal(gutter.localToScene(0, 0)).getY();
    }
}
