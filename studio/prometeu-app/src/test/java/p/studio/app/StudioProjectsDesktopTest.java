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

/** Real stages and filesystem catalogue, isolated preferences/projects, no native execution. */
@Tag("integration")
class StudioProjectsDesktopTest {
    @TempDir Path temporary;
    static <T>T fx(Callable<T> action)throws Exception {
        var task=new FutureTask<>(action);Platform.runLater(task);return task.get(15,TimeUnit.SECONDS);
    }
    static void await(Callable<Boolean> condition)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<end){if(condition.call())return;Thread.sleep(20);}fail("Desktop condition timed out");
    }
    @BeforeAll static void start()throws Exception {var ready=new CompletableFuture<Void>();Platform.startup(()->{Platform.setImplicitExit(false);ready.complete(null);});ready.get(15,TimeUnit.SECONDS);}
    @AfterAll static void end(){Platform.exit();}
    static void fire(Stage stage,String id)throws Exception {fx(()->{var b=(ButtonBase)stage.getScene().lookup("#"+id);assertNotNull(b,id);assertFalse(b.isDisabled(),id);b.fire();return null;});}
    @Test void dataEditsThroughTheFormAndKeepsTheSavedValueOnCancel() throws Exception {
        var root = Files.createDirectory(temporary.resolve("pong-data"));
        DataProbeFixture.copyTo(root);
        try (var app = new org.springframework.boot.builder.SpringApplicationBuilder(StudioApplicationConfiguration.class)
                     .web(org.springframework.boot.WebApplicationType.NONE).headless(false).run();
             var workers = Executors.newFixedThreadPool(2);
             var session = app.getBean(ProjectSessionFactory.class).open(app.getBean(ProjectCatalog.class).openProject(root))) {
            var errors = new CopyOnWriteArrayList<Throwable>();
            var appearance = fx(() -> new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
                    p.studio.ui.javafx.i18n.Messages.load(message -> errors.add(new AssertionError(message))), FontResources.load(message -> errors.add(new AssertionError(message))), ignored -> {}));
            var stage = fx(Stage::new);
            try {
                var tab = fx(() -> {
                    var data = new p.studio.ui.javafx.data.DataTab(appearance, session, workers, errors::add);
                    var tabs = new p.studio.ui.javafx.components.StudioTabs(new Tab("Other"),data);
                    appearance.attach(tabs);
                    stage.setScene(new javafx.scene.Scene(tabs,960,600));
                    stage.show();
                    tabs.getSelectionModel().select(data);
                    return data;
                });
                await(() -> fx(() -> ((ListView<?>)stage.getScene().lookup("#data-hierarchy")).getItems().size() == 2));
                fx(() -> { ((ListView<?>)stage.getScene().lookup("#data-hierarchy")).getSelectionModel().selectLast(); return null; });
                await(() -> fx(() -> stage.getScene().lookup("#data-field-hp") instanceof TextField field && field.getText().equals("2")));
                await(() -> fx(() -> ((ListView<?>)stage.getScene().lookup("#data-uses")).getItems().stream()
                        .anyMatch(value -> value.toString().contains("Exemplo.json"))));
                fx(() -> { ((TextField)stage.getScene().lookup("#data-field-hp")).setText("19"); return null; });
                fire(stage, "data-cancel");
                await(() -> fx(() -> stage.getScene().lookup("#data-field-hp") instanceof TextField field && field.getText().equals("2")));
                fx(() -> { ((TextField)stage.getScene().lookup("#data-field-hp")).setText("14"); return null; });
                fire(stage,"data-save");
                await(() -> fx(() -> stage.getScene().lookup("#data-field-hp") instanceof TextField field && field.getText().equals("14")
                        && !field.isDisabled() && stage.getScene().lookup("#data-save").isDisabled()));
                assertEquals(14, new ObjectMapper().readTree(root.resolve("assets/data/turtle/asset.json").toFile()).at("/values/hp").asInt());
                fx(() -> {
                    Platform.runLater(() -> {
                        var pane = (DialogPane)Window.getWindows().stream().filter(Window::isShowing)
                                .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                                .findFirst().orElseThrow();
                        var name = (TextField)pane.lookup("#data-new-name");
                        name.setText("enemies.moblin");
                        ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    });
                    ((Button)stage.getScene().lookup("#data-new")).fire();
                    return null;
                });
                await(() -> fx(() -> stage.getScene().lookup("#data-field-hp") instanceof TextField field && field.getText().equals("8")));
                assertFalse(Files.exists(root.resolve("assets/data/enemies/moblin/asset.json")));
                fire(stage, "data-save");
                await(() -> fx(() -> ((ListView<?>)stage.getScene().lookup("#data-hierarchy")).getItems().size() == 3));
                assertTrue(tab.footerInformationProperty().get().endsWith("assets.data.enemies.moblin"));
                assertTrue(errors.isEmpty(), errors.toString());
            } finally { fx(() -> { appearance.close(); stage.close(); return null; }); }
        }
    }

    static Stage wizard()throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#wizard-name")!=null).findFirst().orElseThrow());}
    static Stage shield()throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#loading-phase")!=null).findFirst().orElseThrow());}
    static Stage settings()throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#settings-dialog")!=null).findFirst().orElseThrow());}
    static void foreground(Stage stage)throws Exception {
        for(int attempt=0;attempt<3;attempt++) {
            if(fx(stage::isFocused))return;
            fx(()->{stage.toFront();stage.requestFocus();return null;});
            Thread.sleep(150);
            if(fx(stage::isFocused))return;
            StudioPlayDesktopTest.focus(stage);
        }
        long focusDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!fx(stage::isFocused) && System.nanoTime() < focusDeadline) Thread.sleep(100);
        assertTrue(fx(stage::isFocused),"Desktop qualification requires the project window in the foreground");
    }
    static Stage chatDialog(String id)throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#"+id)!=null).findFirst().orElseThrow());}
    static void chatAction(Stage stage,String id)throws Exception {
        fx(()->{var menu=(MenuButton)stage.getScene().lookup("#ai-chat-actions");
            assertFalse(menu.isDisabled());var item=menu.getItems().stream().filter(i->id.equals(i.getId())).findFirst().orElseThrow();
            assertFalse(item.isDisable());item.fire();return null;});
    }

    record Harness(StudioWindowCoordinator window,Stage stage,ExecutorService worker) implements AutoCloseable {
        @Override public void close()throws Exception {fx(window::closeAsync).toCompletableFuture().get(15,TimeUnit.SECONDS);worker.shutdown();assertTrue(worker.awaitTermination(10,TimeUnit.SECONDS));}
    }
    private Harness harness(ProjectCatalog catalog,KnownProjects known,ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,RuntimeSettingsStore runtimes)throws Exception {
        return harness(catalog,known,setups,windows,runtimes,null);
    }
    private Harness harness(ProjectCatalog catalog,KnownProjects known,ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,RuntimeSettingsStore runtimes,ExecutionControllerFactory executions)throws Exception {
        return harness(catalog,known,setups,windows,runtimes,executions,ref -> Optional.empty());
    }
    private Harness harness(ProjectCatalog catalog,KnownProjects known,ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,RuntimeSettingsStore runtimes,ExecutionControllerFactory executions,
            Function<ProjectReference,Optional<ProjectFiles>> projectFiles)throws Exception {
        return harness(catalog, known, setups, windows, runtimes, executions, projectFiles, ref -> Optional.empty());
    }

    private Harness harness(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
            WindowStateStore windows, RuntimeSettingsStore runtimes, ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions) throws Exception {
        return harness(catalog, known, setups, windows, runtimes, executions, projectFiles, solutions, ref -> Optional.empty());
    }

    private Harness harness(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
            WindowStateStore windows, RuntimeSettingsStore runtimes, ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources) throws Exception {
        return harness(catalog, known, setups, windows, runtimes, executions, projectFiles,
                solutions, bundledSources, ref -> Optional.empty(), Executors.newFixedThreadPool(3));
    }

    private Harness harness(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
            WindowStateStore windows, RuntimeSettingsStore runtimes, ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders, ExecutorService executor) throws Exception {
        return harness(catalog, known, setups, windows, runtimes, executions, projectFiles, solutions, bundledSources,
                sourceReaders, executor, ProjectLanguageService.unavailable());
    }

    private Harness harness(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
            WindowStateStore windows, RuntimeSettingsStore runtimes, ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders, ExecutorService executor,
            ProjectLanguageService language) throws Exception {
        ProjectSessionFactory sessions=new ProjectSessionFactory(){
            public ProjectSession open(ProjectReference ref){throw new AssertionError("editor");}
            public ProjectSession openForPlay(ProjectReference ref){
                assertFalse(Platform.isFxApplicationThread());var state=new DefaultExecutionSession();var setup=setups.load(ref);
                var localStore = new ProjectLocalStudioStateStore(new ObjectMapper());
                var localState = new AtomicReference<>(localStore.load(ref));
                return (ProjectSession)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{ProjectSession.class},(proxy,method,args)->switch(method.getName()){
                    case "projectReference"->ref;case "projectLocalStudioSetup"->setup;case "executionSession"->state;
                    case "listScenes"->{assertFalse(Platform.isFxApplicationThread());yield ProjectSceneFiles.list(ref.rootPath());}
                    case "createScene"->{assertFalse(Platform.isFxApplicationThread());yield ProjectSceneFiles.create(ref.rootPath(), (String) args[0]);}
                    case "configuredScenePlay"->{
                        assertFalse(Platform.isFxApplicationThread());
                        var root = ref.rootPath();
                        yield ScenePlayCompositionFiles.configured(root) ? Optional.of(ScenePlayCompositionFiles.read(root)) : Optional.empty();
                    }
                    case "saveScenePlay"->{
                        assertFalse(Platform.isFxApplicationThread());
                        ScenePlayCompositionFiles.save(ref.rootPath(), (ScenePlayComposition) args[0]);
                        yield null;
                    }
                    case "prefabs"->{assertFalse(Platform.isFxApplicationThread());yield new ProjectPrefabFiles(ref.rootPath());}
                    case "files"->{assertFalse(Platform.isFxApplicationThread());yield projectFiles.apply(ref);}
                    case "solution" -> solutions.apply(ref);
                    case "bundledSources" -> bundledSources.apply(ref);
                    case "sourceReader" -> sourceReaders.apply(ref);
                    case "documents", "images", "glyphBanks", "waves", "soundBanks", "data" -> Optional.empty();
                    case "language" -> language;
                    case "projectLocalStudioState"->localState.get();
                    case "replaceProjectLocalStudioState"->{localState.set((ProjectLocalStudioState) args[0]);yield null;}
                    case "saveProjectLocalStudioState"->{assertFalse(Platform.isFxApplicationThread());localStore.save(ref, localState.get());yield null;}
                    case "close"->{localStore.save(ref, localState.get());state.close();yield null;}default->throw new AssertionError(method.getName());
                });
            }
        };
        return launch(catalog, known, setups, windows, runtimes, executions, sessions, executor);
    }

    Harness launch(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
                           WindowStateStore windows, RuntimeSettingsStore runtimes,
                           ExecutionControllerFactory executions, ProjectSessionFactory sessions) throws Exception {
        return launch(catalog, known, setups, windows, runtimes, executions, sessions, Executors.newFixedThreadPool(3));
    }

    private Harness launch(ProjectCatalog catalog, KnownProjects known, ProjectLocalStudioSetupStore setups,
                           WindowStateStore windows, RuntimeSettingsStore runtimes,
                           ExecutionControllerFactory executions, ProjectSessionFactory sessions,
                           ExecutorService executor) throws Exception {
        var initial=PresentationSettings.defaults(Locale.ENGLISH);
        var resources=new WindowResources(initial,new SettingsStore(){public PresentationSettings load(){return initial;}public void save(PresentationSettings value){assertFalse(Platform.isFxApplicationThread());}});
        String global=runtimes.load();Stage stage=fx(Stage::new);
        var window=fx(()->new StudioWindowCoordinator(stage,catalog,known,sessions,executions,setups::save,executor,resources,()->List.of(),windows,runtimes,global));
        fx(()->{window.showLauncher();return null;});await(()->fx(()->window.launcherStage().isShowing()));
        return new Harness(window,stage,executor);
    }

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

    private static double editorScrollY(Node editor) throws Exception {
        return (Double) editorCall(editor, "getEstimatedScrollY");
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

    private static javafx.geometry.Point2D movePointerTo(javafx.scene.robot.Robot robot, Node node) {
        var bounds = node.getBoundsInLocal();
        var point = node.localToScreen(bounds.getCenterX(), bounds.getCenterY());
        assertNotNull(point);
        robot.mouseMove(point);
        return point;
    }

    @Test void codeEditsSavesReopensAndGuardsWindowAndTabClosure() throws Exception {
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
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "other.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "other.txt", "Project /")));
                openDocumentLeaf(files, "editor.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "editor.txt", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    assertEquals("first\nsecond\n", editorText(editor));
                    assertTrue(h.stage.getScene().lookup("#code-command-save").isDisabled());
                    replaceEditorText(editor, 0, 5, "a😀z");
                    assertEquals("a😀z\nsecond\n", editorText(editor));
                    assertTrue(activeDocumentIs(h.stage, "editor.txt", "Modified"));
                    editorCall(editor, "undo");
                    assertFalse(activeDocumentIs(h.stage, "editor.txt", "Modified"));
                    assertTrue(h.stage.getScene().lookup("#code-command-save").isDisabled());
                    editorCall(editor, "redo");
                    assertTrue(activeDocumentIs(h.stage, "editor.txt", "Modified"));
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.S,
                            false, true, false, false));
                    return null;
                });
                await(() -> Files.readString(target).equals("\uFEFFa😀z\r\nsecond\r\n"));
                await(() -> fx(() -> h.stage.getScene().lookup("#code-command-save").isDisabled()
                        && !activeDocumentIs(h.stage, "editor.txt", "Saving")));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals("first\nsecond\n", editorText(editor));
                    assertTrue(activeDocumentIs(h.stage, "editor.txt", "Modified"));
                    editorCall(editor, "redo");
                    assertFalse(activeDocumentIs(h.stage, "editor.txt", "Modified"));
                    replaceEditorText(editor, 0, 4, "toolbar");
                    return null;
                });
                fx(() -> {
                    var save = (Button) h.stage.getScene().lookup("#code-command-save");
                    assertFalse(save.isDisabled());
                    save.fire();
                    // The worker can publish, but the queued presentation completion cannot run
                    // before this FX callback returns. Edit the same buffer in that interval.
                    await(() -> Files.readString(target).equals("\uFEFFtoolbar\r\nsecond\r\n"));
                    assertTrue((Boolean) editorCall(editor, "isEditable"));
                    replaceEditorText(editor, 0, 7, "kept");
                    return null;
                });
                await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-save").isDisabled()
                        && activeDocumentIs(h.stage, "editor.txt", "Modified")));
                assertEquals("\uFEFFtoolbar\r\nsecond\r\n", Files.readString(target));

                fx(() -> {
                    var tab = openDocumentTabs(h.stage).getSelectionModel().getSelectedItem();
                    javafx.event.Event.fireEvent(tab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                    assertTrue(openDocumentTabs(h.stage).getTabs().contains(tab));
                    return null;
                });
                answerDocumentClose("cancel");
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals("kept\nsecond\n", editorText(editor));
                    h.stage.fireEvent(new javafx.stage.WindowEvent(h.stage, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST));
                    return null;
                });

                var session = fx(h.window::projectSession);
                var request = new ProjectSourceReader.FileEntry("other.txt");
                var otherSnapshot = (ProjectSourceReader.Snapshot) session.sourceReader().orElseThrow().read(request, () -> false);
                var documents = session.documents().orElseThrow();
                var other = documents.open((ProjectDocuments.Prepared) documents.prepare(request, otherSnapshot, () -> false));
                other.replace(other.snapshot().revision(), 0, 5, "now dirty");
                answerDocumentClose("discard");
                assertSame(session, fx(h.window::projectSession), "A target that was initially clean changed during confirmation");
                assertEquals("kept\nsecond\n", fx(() -> editorText(editor)));
                other.replace(other.snapshot().revision(), 0, "now dirty".length(), "other");

                var canceled = fx(h.window::closeAsync).toCompletableFuture();
                answerDocumentClose("cancel");
                assertThrows(CancellationException.class, canceled::join);
                assertSame(session, fx(h.window::projectSession));
                fx(() -> {
                    var menu = (MenuBar) h.stage.getScene().lookup("#studio-menus");
                    menu.getMenus().getFirst().getItems().stream().filter(item -> "studio-quit".equals(item.getId()))
                            .findFirst().orElseThrow().fire();
                    return null;
                });
                answerDocumentClose("cancel");
                assertSame(session, fx(h.window::projectSession));

                Files.writeString(target, "\uFEFFexternal\r\n");
                fx(() -> {
                    closeActiveDocument(h.stage);
                    return null;
                });
                answerDocumentClose("save");
                await(() -> fx(() -> activeDocumentIs(h.stage, "editor.txt", "file changed on disk")));
                assertEquals("kept\nsecond\n", fx(() -> editorText(editor)));
                assertEquals("\uFEFFexternal\r\n", Files.readString(target));
                fx(() -> {
                    closeActiveDocument(h.stage);
                    return null;
                });
                answerDocumentClose("discard");
                await(() -> fx(() -> !documentTabNames(h.stage).contains("editor.txt")));
                openDocumentLeaf(files, "editor.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "editor.txt", "Project /")));
                fx(() -> {
                    var reopened = activeDocumentEditor(h.stage);
                    assertNotSame(editor, reopened);
                    assertEquals("external\n", editorText(reopened));
                    replaceEditorText(reopened, 0, 8, "saved on close");
                    closeActiveDocument(h.stage);
                    return null;
                });
                answerDocumentClose("save");
                await(() -> Files.readString(target).equals("\uFEFFsaved on close\r\n"));
                await(() -> fx(() -> !activeDocumentIs(h.stage, "editor.txt", "Project /")));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void codePersistsPinsAndClosesGroupsInVisualOrder() throws Exception {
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
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, first);
                var files = showFilesForOpening(h);
                var alpha = openAuthoringDocument(h.stage, files, "alpha.txt");
                openAuthoringDocument(h.stage, files, "beta.txt");
                var readOnly = openAuthoringDocument(h.stage, files, "prometeu.json");
                var gamma = openAuthoringDocument(h.stage, files, "gamma.txt");
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "alpha.txt"), "code-pin-tab");
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "prometeu.json"), "code-pin-tab");
                    assertEquals(names, documentTabNames(h.stage));
                    assertSame(gamma, activeDocumentEditor(h.stage));
                    assertFalse((Boolean) editorCall(readOnly, "isEditable"));
                    var manifestText = editorText(readOnly);
                    pressEditorEnter(readOnly);
                    assertEquals(manifestText, editorText(readOnly));
                    assertTrue(documentTab(h.stage, "prometeu.json").getGraphic().lookup(".code-document-dot").isVisible());
                    tabs.getSelectionModel().selectFirst();
                    return null;
                });
                verifyAuthoringEditor(h, alpha, original);
                var expected = fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().selectLast();
                    var state = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
                    assertEquals(refGamma, state.active());
                    assertEquals(List.of(refAlpha, refManifest), state.pinned());
                    assertEquals(List.of(), states.load(other).codeDocumentsState().ordered());
                    return state;
                });
                closeProject(h);
                assertEquals(expected, states.load(first).codeDocumentsState());

                openCode(h, other);
                assertNull(fx(() -> openDocumentTabs(h.stage)));
                assertEquals(CodeDocumentsState.DEFAULT, states.load(other).codeDocumentsState());
                closeProject(h);

                openCode(h, first);
                await(() -> fx(() -> openDocumentTabs(h.stage) != null && documentTabNames(h.stage).equals(names)
                        && openDocumentTabs(h.stage).getSelectionModel().getSelectedItem().getText().equals("gamma.txt")));
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    var manifest = documentTab(h.stage, "prometeu.json");
                    assertTrue(documentTab(h.stage, "alpha.txt").getGraphic().lookup(".code-document-pin").isVisible());
                    assertTrue(manifest.getGraphic().lookup(".code-document-pin").isVisible());
                    assertFalse(documentTab(h.stage, "gamma.txt").getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "alpha.txt"), "code-move-tab-right");
                    assertEquals(List.of("beta.txt", "alpha.txt", "prometeu.json", "gamma.txt"), documentTabNames(h.stage));
                    chooseDocumentMenuItem(h.stage, manifest, "code-close-tabs-left");
                    assertEquals(List.of("prometeu.json", "gamma.txt"), documentTabNames(h.stage));
                    assertEquals("gamma.txt", tabs.getSelectionModel().getSelectedItem().getText());
                    assertEquals(List.of(refManifest), h.window.projectSession().projectLocalStudioState().codeDocumentsState().pinned());
                    chooseDocumentMenuItem(h.stage, manifest, "code-close-tabs-right");
                    assertEquals(List.of("prometeu.json"), documentTabNames(h.stage));
                    assertSame(manifest, tabs.getSelectionModel().getSelectedItem());
                    return null;
                });

                var reopenedFiles = showFilesForOpening(h);
                openAuthoringDocument(h.stage, reopenedFiles, "beta.txt");
                openAuthoringDocument(h.stage, reopenedFiles, "alpha.txt");
                fx(() -> {
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "beta.txt"), "code-close-tabs-others");
                    assertEquals(List.of("beta.txt"), documentTabNames(h.stage));
                    return null;
                });
                openAuthoringDocument(h.stage, reopenedFiles, "prometeu.json");
                fx(() -> {
                    var manifest = documentTab(h.stage, "prometeu.json");
                    var beta = documentTab(h.stage, "beta.txt");
                    assertFalse(manifest.getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage, manifest, "code-pin-tab");
                    chooseDocumentMenuItem(h.stage, beta, "code-pin-tab");
                    chooseDocumentMenuItem(h.stage, beta, "code-unpin-tab");
                    chooseDocumentMenuItem(h.stage, manifest, "code-close-tabs-unpinned");
                    assertEquals(List.of("prometeu.json"), documentTabNames(h.stage));
                    chooseDocumentMenuItem(h.stage, manifest, "code-close-tabs-all");
                    assertNull(openDocumentTabs(h.stage));
                    assertEquals(CodeDocumentsState.DEFAULT, h.window.projectSession().projectLocalStudioState().codeDocumentsState());
                    return null;
                });
                await(() -> fx(() -> h.stage.getScene().lookup("#code-documents-notice") != null));
                fx(() -> {
                    var scene = h.stage.getScene();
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
                capture(h.stage, "code-usages-empty-editor");
                assertEquals(original, Files.readString(first.rootPath().resolve("alpha.txt")));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void codeGroupCloseConfirmsDraftsAndKeepsTabsWhenSaveFails() throws Exception {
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
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                var alphaEditor = openAuthoringDocument(h.stage, files, "alpha.txt");
                var betaEditor = openAuthoringDocument(h.stage, files, "beta.txt");
                var manifestEditor = openAuthoringDocument(h.stage, files, "prometeu.json");
                fx(() -> {
                    replaceEditorText(alphaEditor, 0, "original".length(), "draft alpha");
                    replaceEditorText(betaEditor, 0, "original".length(), "draft beta");
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "alpha.txt"), "code-pin-tab");
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "prometeu.json"), "code-pin-tab");
                    var pinnedDraft = documentTab(h.stage, "alpha.txt");
                    assertTrue(pinnedDraft.getGraphic().lookup(".code-document-dot").isVisible());
                    assertTrue(pinnedDraft.getGraphic().lookup(".code-document-pin").isVisible());
                    chooseDocumentMenuItem(h.stage, "code-close-tabs-unpinned");
                    return null;
                });
                assertCloseDrafts("beta.txt");
                answerDocumentClose("cancel");
                fx(() -> {
                    assertSame(manifestEditor, activeDocumentEditor(h.stage));
                    assertEquals(List.of("alpha.txt", "beta.txt", "prometeu.json"), documentTabNames(h.stage));
                    assertEquals("draft alpha", editorText(alphaEditor));
                    assertEquals("draft beta", editorText(betaEditor));
                    chooseDocumentMenuItem(h.stage, "code-close-tabs-all");
                    return null;
                });
                assertCloseDrafts("alpha.txt\nbeta.txt");
                Files.writeString(beta, "external");
                answerDocumentClose("save");
                await(() -> fx(() -> documentTab(h.stage, "beta.txt").getTooltip().getText().contains("file changed on disk")));
                assertEquals("draft alpha", Files.readString(alpha));
                assertEquals("external", Files.readString(beta));
                fx(() -> {
                    assertSame(manifestEditor, activeDocumentEditor(h.stage));
                    assertEquals(List.of("alpha.txt", "beta.txt", "prometeu.json"), documentTabNames(h.stage));
                    assertEquals("draft beta", editorText(betaEditor));
                    chooseDocumentMenuItem(h.stage, "code-close-tabs-unpinned");
                    return null;
                });
                assertCloseDrafts("beta.txt");
                answerDocumentClose("discard");
                await(() -> fx(() -> documentTabNames(h.stage).equals(List.of("alpha.txt", "prometeu.json"))));
                assertEquals("external", Files.readString(beta));
                var reopened = openAuthoringDocument(h.stage, files, "beta.txt");
                fx(() -> {
                    assertEquals("external", editorText(reopened));
                    replaceEditorText(alphaEditor, 0, "draft alpha".length(), "saved alpha");
                    replaceEditorText(reopened, 0, "external".length(), "saved beta");
                    chooseDocumentMenuItem(h.stage, "code-close-tabs-all");
                    return null;
                });
                assertCloseDrafts("alpha.txt\nbeta.txt");
                answerDocumentClose("save");
                await(() -> fx(() -> openDocumentTabs(h.stage) == null));
                assertEquals("saved alpha", Files.readString(alpha));
                assertEquals("saved beta", Files.readString(beta));
                assertArrayEquals(manifestBytes, Files.readAllBytes(manifest));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static Node openAuthoringDocument(Stage stage, TreeView<?> files, String name) throws Exception {
        openDocumentLeaf(files, name);
        await(() -> fx(() -> openDocumentTabs(stage) != null
                && openDocumentTabs(stage).getSelectionModel().getSelectedItem().getText().equals(name)));
        return fx(() -> activeDocumentEditor(stage));
    }

    static Tab documentTab(Stage stage, String name) {
        return openDocumentTabs(stage).getTabs().stream().filter(tab -> name.equals(tab.getText())).findFirst().orElseThrow();
    }

    private static List<String> documentTabNames(Stage stage) {
        return openDocumentTabs(stage).getTabs().stream().map(Tab::getText).toList();
    }

    private static void assertCloseDrafts(String expected) throws Exception {
        await(() -> fx(() -> documentCloseDialog() != null));
        fx(() -> {
            var pane = (DialogPane) documentCloseDialog().getScene().lookup("#code-document-close-dialog");
            assertEquals(expected, pane.getContentText());
            return null;
        });
    }

    private static void verifyAuthoringEditor(Harness h, Node editor, String original) throws Exception {
        await(() -> fx(() -> guideColumns(editor, 3).size() == 2));
        double gutterX = fx(() -> {
            assertEquals(List.of(0, 1, 2, 2, 2, 2, 3), java.util.stream.IntStream.rangeClosed(1, 7)
                    .mapToObj(line -> guideColumns(editor, line).size()).toList());
            var number = authoringLineNumber(editor, 3);
            assertNotNull(number);
            var gutter = number.getParent();
            var lane = (Region) gutter.lookup(".code-editor-indicator-lane");
            var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
            assertFalse(canvas.isManaged());
            assertTrue(canvas.isMouseTransparent());
            assertFalse(lane.isFocusTraversable());
            assertTrue(lane.getWidth() > number.getFont().getSize());
            var gutterRight = gutter.localToScene(gutter.getBoundsInLocal()).getMaxX();
            var laneRight = lane.localToScene(lane.getBoundsInLocal()).getMaxX();
            assertTrue(gutterRight > laneRight + number.getFont().getSize() / 2);
            return gutter.localToScene(0, 0).getX();
        });
        capture(h.stage, "authoring-editor-dark");
        verifyColumnZeroCaret(h.stage, editor, "code-usages-caret-column-zero-dark");
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "initial layout");

        var unscrolled = fx(() -> guideColumns(editor, 3));
        fx(() -> {
            editor.getClass().getMethod("scrollXToPixel", double.class).invoke(editor, 12.);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 2 && columns.getFirst() <= unscrolled.getFirst() - 10;
        }));
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "after horizontal scroll");
        double gutterEdge = fx(() -> {
            var gutter = authoringLineNumber(editor, 3).getParent();
            var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
            return canvas.sceneToLocal(gutter.localToScene(gutter.getBoundsInLocal())).getMaxX();
        });
        fx(() -> {
            editor.getClass().getMethod("scrollXToPixel", double.class)
                    .invoke(editor, unscrolled.getFirst() - gutterEdge + 3);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 1 && columns.getFirst() >= gutterEdge;
        }));
        fx(() -> {
            var gutter = authoringLineNumber(editor, 3).getParent();
            assertEquals(gutterX, gutter.localToScene(0, 0).getX(), 1);
            editor.getClass().getMethod("scrollXToPixel", double.class).invoke(editor, 0.);
            editor.getClass().getMethod("scrollYToPixel", double.class).invoke(editor, 480.);
            return null;
        });
        await(() -> fx(() -> editorScrollY(editor) > 400
                && guideColumns(editor, (Integer) editorCall(editor, "firstVisibleParToAllParIndex") + 2).size() == 2));
        fx(() -> {
            editor.getClass().getMethod("scrollYToPixel", double.class).invoke(editor, 0.);
            scrollCodeFont(editor, 40);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 2 && columns.getLast() > unscrolled.getLast() + 4;
        }));
        changeFilesAppearance(h, Theme.LIGHT, 1.25);
        await(() -> fx(() -> guideColumns(editor, 7).size() == 3));
        capture(h.stage, "authoring-editor-light-125");
        verifyColumnZeroCaret(h.stage, editor, "code-usages-caret-column-zero-light");
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "zoomed light layout");

        foreground(h.stage);
        int insertion = original.indexOf('\n', original.indexOf("mixed"));
        String prefix = " \t    ";
        var typed = new StringBuilder(original).insert(insertion, 'x');
        var indented = new StringBuilder(typed).insert(insertion + 1, "\n" + prefix);
        var trailing = new StringBuilder(indented).insert(insertion + 2 + prefix.length(), 'z');
        fx(() -> {
            editor.requestFocus();
            selectEditorRange(editor, insertion, insertion);
            return null;
        });
        await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
        var robot = fx(javafx.scene.robot.Robot::new);
        typeControllerInput(editor, robot, KeyCode.X, typed.toString());
        typeControllerInput(editor, robot, KeyCode.ENTER, indented.toString());
        typeControllerInput(editor, robot, KeyCode.Z, trailing.toString());
        fx(() -> {
            editorCall(editor, "undo");
            assertEquals(indented.toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(typed.toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(original, editorText(editor));

            int partial = original.indexOf("    first") + 2;
            selectEditorRange(editor, partial, partial);
            pressEditorEnter(editor);
            assertEquals(new StringBuilder(original).insert(partial, "\n  ").toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(original, editorText(editor));

            int start = original.indexOf("second");
            int end = original.indexOf("with tab") + 4;
            var expected = original.substring(0, start) + "\n        " + original.substring(end);
            for (boolean reversed : List.of(false, true)) {
                selectEditorRange(editor, reversed ? end : start, reversed ? start : end);
                pressEditorEnter(editor);
                assertEquals(expected, editorText(editor));
                assertEquals(start + 9, editorCall(editor, "getCaretPosition"));
                editorCall(editor, "undo");
                assertEquals(original, editorText(editor));
            }
            return null;
        });
    }

    private static void verifyColumnZeroCaret(Stage stage, Node editor, String captureName) throws Exception {
        foreground(stage);
        var robot = fx(javafx.scene.robot.Robot::new);
        await(() -> fx(() -> visibleInWindow(editor) && !editor.isDisabled()
                && definitionClickBounds(editor, 0).isPresent()));
        fx(() -> {
            var firstGlyph = definitionClickBounds(editor, 0).orElseThrow();
            robot.mouseMove(firstGlyph.getMinX() + firstGlyph.getWidth() / 4, firstGlyph.getCenterY());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        await(() -> fx(() -> {
            var caret = editor.lookup(".caret");
            return editor.isFocused() && hasCollapsedCaretAt(editor, 0) && caret != null && caret.isVisible();
        }));
        fx(() -> {
            var caret = (javafx.scene.shape.Shape) editor.lookup(".caret");
            var bounds = caret.localToScreen(caret.getBoundsInLocal());
            var flowLeft = caret.getParent().localToScreen(0, 0).getX();
            var glyph = definitionClickBounds(editor, 0).orElseThrow();
            assertEquals(3, caret.getStrokeWidth(), .01);
            assertTrue(bounds.getWidth() >= 3, () -> "Caret bounds " + bounds);
            assertTrue(bounds.getMinX() > flowLeft, () -> "Caret " + bounds + " crosses text-flow edge " + flowLeft);
            assertEquals(glyph.getMinX(), bounds.getCenterX(), 1.01);
            for (Node ancestor = caret; ancestor != null; ancestor = ancestor.getParent()) {
                var clip = ancestor.getClip();
                if (clip != null) {
                    var clipBounds = ancestor.localToScreen(clip.getBoundsInParent());
                    assertTrue(bounds.getMinX() >= clipBounds.getMinX() && bounds.getMaxX() <= clipBounds.getMaxX(),
                            () -> "Caret " + bounds + " crosses horizontal clip " + clipBounds);
                }
            }
            var gutter = authoringLineNumber(editor, 1).getParent();
            var gutterBounds = gutter.localToScreen(gutter.getBoundsInLocal());
            assertTrue(bounds.getMinX() > gutterBounds.getMaxX());
            var crop = robot.getScreenCapture(null, gutterBounds.getMinX(), Math.floor(bounds.getMinY() - 3),
                    Math.ceil(glyph.getMaxX() - gutterBounds.getMinX() + 85), Math.ceil(bounds.getHeight() + 18), false);
            writeCapture(stage, captureName, crop);
            return null;
        });
    }

    private static void verifyIndentGuideAlignment(Node editor, int firstNonSpace, String phase) throws Exception {
        var observed = new AtomicReference<>("code glyph or guides unavailable");
        var firstMismatch = new AtomicReference<String>();
        try {
            await(() -> fx(() -> {
                var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
                var glyph = definitionClickBounds(editor, firstNonSpace).orElse(null);
                var columns = guideColumns(editor, 3);
                if (canvas == null || glyph == null || columns.isEmpty()) {
                    observed.set("code glyph or guides unavailable, guide columns=" + columns);
                    return false;
                }
                var edge = canvas.screenToLocal(glyph.getMinX(), glyph.getCenterY()).getX();
                observed.set("glyph edge=" + edge + ", guide columns=" + columns);
                boolean aligned = Math.abs(edge - columns.getLast()) <= 2;
                if (!aligned) firstMismatch.compareAndSet(null, observed.get());
                return aligned;
            }));
        } catch (AssertionError timeout) {
            throw new AssertionError("Indentation guide alignment " + phase + " did not settle: " + observed.get(), timeout);
        }
        if (firstMismatch.get() != null) {
            System.out.println("Indentation guide alignment " + phase + " settled from "
                    + firstMismatch.get() + " to " + observed.get());
        }
    }

    private static void pressEditorEnter(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    private static Label authoringLineNumber(Node editor, int line) {
        return editor.lookupAll(".lineno").stream().filter(Label.class::isInstance).map(Label.class::cast)
                .filter(number -> number.getText().strip().equals(Integer.toString(line))).findFirst().orElse(null);
    }

    private static List<Integer> guideColumns(Node editor, int line) {
        var number = authoringLineNumber(editor, line);
        var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
        if (number == null || canvas == null || canvas.getWidth() == 0 || canvas.getHeight() == 0) {
            return List.of();
        }
        var position = canvas.sceneToLocal(number.localToScene(number.getBoundsInLocal()));
        int y = (int) position.getCenterY();
        if (y < 0 || y >= canvas.getHeight()) {
            return List.of();
        }
        var parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        var image = canvas.snapshot(parameters, null);
        var pixels = image.getPixelReader();
        var columns = new ArrayList<Integer>();
        boolean previous = false;
        for (int x = 0; x < (int) image.getWidth(); x++) {
            boolean painted = pixels.getArgb(x, y) >>> 24 > 4;
            if (painted && !previous) {
                columns.add(x);
            }
            previous = painted;
        }
        return columns;
    }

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

    @Test void codeRejectsNativeEditDuringHandoffAndReprojectsFastReclaim() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Editing authority", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = ref.rootPath().resolve("notes.txt");
        Files.writeString(source, "original");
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
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "notes.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "notes.txt", "Project /")));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            var automation = fx(h.window::projectSession).automation();
            var blocker = new CompletableFuture<Boolean>();
            try (var registered = automation.registerDocuments(new p.studio.api.automation.DocumentHandoff() {
                @Override public CompletionStage<Boolean> hasUnsavedChanges() { return blocker; }
                @Override public CompletionStage<Void> saveAll() { return CompletableFuture.completedFuture(null); }
                @Override public CompletionStage<Void> refreshFromDisk() { return CompletableFuture.completedFuture(null); }
            })) {
                var grant = fx(() -> {
                    var waiting = automation.grant(false);
                    assertTrue(automation.snapshot().handoffPending());
                    assertTrue((Boolean) editorCall(editor, "isEditable"),
                            "The queued automation notification has not reached the editor");
                    replaceEditorText(editor, 0, 8, "rejected");
                    return waiting;
                });
                blocker.complete(true);
                assertFalse(grant.toCompletableFuture().get(10, TimeUnit.SECONDS).success());
            } finally {
                blocker.complete(true);
            }
            await(() -> fx(() -> editorText(editor).equals("original")
                    && (Boolean) editorCall(editor, "isEditable")));
            fx(() -> {
                assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                assertFalse((Boolean) editorCall(editor, "isRedoAvailable"));
                return null;
            });

            // Delay the FX publication callback until the complete grant/reclaim cycle is over.
            fx(() -> {
                var granted = automation.grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(granted.success(), granted.diagnostic());
                Files.writeString(source, "from automation");
                var reclaimed = automation.reclaim().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(reclaimed.success(), reclaimed.diagnostic());
                assertEquals("original", editorText(editor));
                return null;
            });
            await(() -> fx(() -> editorText(editor).equals("from automation")
                    && (Boolean) editorCall(editor, "isEditable")));
            assertFalse(fx(() -> (Boolean) editorCall(editor, "isUndoAvailable")));
        }
    }

    @Test void integratedAgentReturnsReconciledEditorsAfterTheWorkerActuallyStops() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Integrated handoff", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = ref.rootPath().resolve("src/main.pbs");
        var empty = ref.rootPath().resolve("src/empty.txt");
        String original = "fn main() -> int { return 12345; }\n";
        String changed = "// agent edit\n";
        Files.writeString(source, original);
        var peer = new HandoffAgentPeer();
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var lsp = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                     new ExecutorOperationExecutor(operations), AutomationConnectionLifecycle.none(),
                     AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            var connection = new AtomicReference<ProjectAgentConnection>();
            fx(() -> {
                h.window.setAgentConnections(root -> {
                    var agent = new ProjectAgentConnection(peer, access.requireAutomation(root),
                            () -> new AgentIntegrationPreparation.Result(true, "ready"), h.worker);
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
            var commands = fx(() -> List.of("new", "save", "saveAll", "format").stream()
                    .map(command -> (Button) h.stage.getScene().lookup("#code-command-" + command)).toList());
            Callable<Void> selectsCode = () -> {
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
                await(() -> fx(() -> ((Label) h.stage.getScene().lookup("#ai-activity")).getText()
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
                await(() -> fx(() -> activeDocumentIs(h.stage, "empty.txt", "Project /")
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
                await(() -> fx(() -> code.isDisable() && !(Boolean) editorCall(editor, "isEditable")));
                var started = new CompletableFuture<Void>();
                var release = new CompletableFuture<Void>();
                try {
                    var task = automation.acquire().task();
                    assertNotNull(task);
                    var operation = automation.submit(task, "write source", () -> {
                        started.complete(null);
                        release.join();
                        Files.writeString(source, changed);
                        return new AutomationOutcome(AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null);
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
                        mainTab.getOnCloseRequest().handle(new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                        for (var command : commands) {
                            assertTrue(command.isDisabled(), command.getId());
                            command.getOnAction().handle(new javafx.event.ActionEvent());
                        }
                        editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, "x", "x", KeyCode.UNDEFINED,
                                false, false, false, false));
                        assertEquals(2, documentTabs.getTabs().size());
                        assertEquals("// local edit\n" + original, editorText(editor));
                        return null;
                    });
                } finally {
                    release.complete(null);
                }
                await(() -> fx(() -> !code.isDisable() && (Boolean) editorCall(editor, "isEditable")));
                fx(selectsCode);
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")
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
                await(() -> fx(() -> !code.isDisable() && mainTab.getText().equals("Recovered: src/main.pbs")));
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
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene().lookup("#code-document-recovery-dialog") != null)));
                var review = chatDialog("code-document-recovery-dialog");
                fx(() -> {
                    var versions = (TabPane) review.getScene().lookup(".tab-pane");
                    assertEquals(changed, ((TextArea) versions.getTabs().get(0).getContent()).getText());
                    assertEquals(original, ((TextArea) versions.getTabs().get(2).getContent()).getText());
                    return null;
                });
                fire(review, "code-document-recovery-save-copy");
                answerDraftDestination("src/copy.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "copy.pbs", "Project /")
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
                    replaceEditorText(replacementEditor, 0, editorText(replacementEditor).length(), replacementDraft);
                    assertTrue(mainTab.getTooltip().getText().contains("Modified"));
                    assertTrue(replacementTab.getTooltip().getText().contains("Modified"));
                    return null;
                });
                // Rebinding the copy starts language preparation. Save All captures only
                // editors that are ready to save at the moment it collects the batch.
                await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-save").isDisabled()));
                Files.writeString(source, disk);
                fire(h.stage, "code-command-saveAll");
                try {
                    await(() -> Files.readString(ref.rootPath().resolve("src/copy.pbs")).equals(copyDraft)
                            && fx(() -> replacementTab.getTooltip().getText().contains("Modified")
                            && replacementTab.getTooltip().getText().contains("changed on disk")));
                } catch (AssertionError timedOut) {
                    var tabStates = fx(() -> List.of(mainTab.getTooltip().getText(),
                            replacementTab.getTooltip().getText(),
                            ((Label) h.stage.getScene().lookup("#studio-notice")).getText()));
                    throw new AssertionError("Save All did not finish with both expected outcomes. "
                            + "Copy on disk: " + Files.readString(ref.rootPath().resolve("src/copy.pbs"))
                            + " Tab states and feedback: " + tabStates, timedOut);
                }
                fx(() -> {
                    assertEquals(replacementDraft, editorText(replacementEditor));
                    projectTabs.getSelectionModel().select(ai);
                    prompt.setText("Update after Save All");
                    return null;
                });
                fire(h.stage, "ai-send");
                await(() -> fx(() -> ((Label) h.stage.getScene().lookup("#ai-activity")).getText()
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
        private volatile CompletableFuture<String> active = CompletableFuture.completedFuture("end_turn");

        @Override public boolean available() { return true; }
        @Override public Status status() { return new Status(State.READY, ""); }
        @Override public AutoCloseable observe(Consumer<Status> listener) {
            listener.accept(status());
            return () -> {};
        }
        @Override public void events(Consumer<Event> listener) {}
        @Override public void permissions(Function<Permission, CompletionStage<String>> handler) {}
        @Override public CompletionStage<Void> connect(AcpSettings settings) { return CompletableFuture.completedFuture(null); }
        @Override public CompletionStage<Void> login() { return CompletableFuture.completedFuture(null); }
        @Override public CompletionStage<String> newSession() { return CompletableFuture.completedFuture("handoff"); }
        @Override public Turn prompt(String sessionId, String text) {
            var result = new CompletableFuture<String>();
            active = result;
            delivered.add(result);
            return new Turn(CompletableFuture.completedFuture(null), result);
        }
        @Override public CompletionStage<Void> cancel(String sessionId) {
            active.complete("cancelled");
            return CompletableFuture.completedFuture(null);
        }
        @Override public CompletionStage<Void> closeAsync() { return cancel("handoff"); }
    }

    @Test void breakpointGutterPersistsIntentAndShowsChangedSource() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Breakpoint fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        Files.writeString(ref.rootPath().resolve("src/probe.pbs"), "\ufefffirst\r\nsecond\r\n");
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
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "probe.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "probe.pbs", "Project /")));
            await(() -> fx(() -> h.stage.getScene().lookup("#code-breakpoint-1") != null));
            fx(() -> {
                var button = h.stage.getScene().lookup("#code-breakpoint-1");
                var gutter = (javafx.scene.layout.HBox) button.getParent().getParent();
                assertEquals(1, gutter.getChildren().indexOf(button.getParent()), "Breakpoint follows the line number");
                assertTrue(button.getBoundsInParent().getWidth() >= 18, "Breakpoint lane provides a generous target");
                assertEquals(button.getParent().getBoundsInLocal().getHeight(), button.getBoundsInParent().getHeight(), 0.5,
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
            await(() -> fx(() -> h.stage.getScene().lookup("#code-breakpoint-1") instanceof Button button
                    && button.getStyleClass().contains("breakpoint-empty") && button.isHover()));
            fx(() -> { new javafx.scene.robot.Robot().mouseClick(MouseButton.PRIMARY); return null; });
            await(() -> states.load(ref).codeEditorState().breakpoints().size() == 1);
            var point = states.load(ref).codeEditorState().breakpoints().getFirst();
            assertEquals(1, point.line());assertTrue(point.enabled());
            assertEquals(p.studio.api.execution.ExecutionSources.digest(Files.readAllBytes(ref.rootPath().resolve("src/probe.pbs"))), point.revision());
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fx(() -> { replaceEditorText(editor, 0, 0, "x"); return null; });
            await(() -> fx(() -> h.stage.getScene().lookup("#code-breakpoint-1") instanceof Button button
                    && button.getStyleClass().contains("breakpoint-changed")));
            fire(h.stage, "code-command-save");
            await(() -> Files.readString(ref.rootPath().resolve("src/probe.pbs")).startsWith("\ufeffx"));
            await(() -> fx(() -> !activeDocumentIs(h.stage, "probe.pbs", "Modified")));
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
                capture(fx(StudioProjectsDesktopTest::draftDestinationDialog), "code-untitled-save-as");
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
                var destination = fx(StudioProjectsDesktopTest::draftDestinationDialog);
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
                assertNull(fx(StudioProjectsDesktopTest::draftDestinationDialog));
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

    private static boolean recoveryCheckpointConfirmed(Harness h) throws Exception {
        return fx(() -> h.stage.getScene().lookup("#code-document-recovery-status") instanceof Label status
                && status.getAccessibleText().equals("Recovery checkpoint confirmed"));
    }

    @Test void codeQuickOpensAndRelocatesTheSameBoundEditor() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Source actions", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var root = project.rootPath();
        var original = root.resolve("src/source-notes.pbs");
        var folder = Files.createDirectories(root.resolve("src/destination"));
        var moved = folder.resolve("source-notes.pbs");
        var renamed = root.resolve("src/renamed-notes.pbs");
        String text = "// one\n// two 😀\n// three\nfn notes() -> void {}\n";
        String dirty = text + "// unsaved\n";
        Files.writeString(original, text);
        Files.writeString(folder.resolve("mod.barrel"), "// Destination module\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var lsp = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                var reader = fx(h.window::projectSession).sourceReader().orElseThrow();
                var admitted = reader.read(new ProjectSourceReader.FileEntry("src/source-notes.pbs"), () -> false);
                assertEquals("pbs", assertInstanceOf(ProjectSourceReader.Snapshot.class, admitted).languageId());
                fire(h.stage, "code-files-expand-all");
                fire(h.stage, "code-command-open");
                var quick = chatDialog("code-quick-open-dialog");
                fx(() -> {
                    ((TextField) quick.getScene().lookup("#code-quick-open-query")).setText("source-notes");
                    assertEquals(List.of("src/source-notes.pbs"), ((ListView<?>) quick.getScene()
                            .lookup("#code-quick-open-results")).getItems());
                    return null;
                });
                fire(quick, "code-quick-open-source");
                await(() -> fx(() -> activeDocumentReady(h.stage, "source-notes.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var tab = fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                fireStructure(h.stage, "goToLine");
                var gotoLine = chatDialog("code-go-to-line-dialog");
                fx(() -> {
                    var value = (TextField) gotoLine.getScene().lookup("#code-go-to-line-value");
                    value.setText("999");
                    assertTrue(gotoLine.getScene().lookup("#code-go-to-line-confirm").isDisabled());
                    value.setText("3");
                    return null;
                });
                fire(gotoLine, "code-go-to-line-confirm");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(text.indexOf("// three"))));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(0)));

                fx(() -> {
                    replaceEditorText(editor, text.length(), text.length(), "// unsaved\n");
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-move");
                chooseSourceDestination("src/destination");
                var preview = fileActionDialog("move");
                assertTrue(fx(() -> ((DialogPane) preview.getScene().lookup("#code-file-move-dialog"))
                        .getContentText().contains("Unsaved")));
                fire(preview, "code-file-move-cancel");
                assertFalse(Files.exists(moved));

                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-move");
                chooseSourceDestination("src/destination");
                fire(fileActionDialog("move"), "code-file-move-confirm");
                await(() -> Files.exists(moved) && !Files.exists(original)
                        && fx(() -> documentLocation(h.stage).equals("Project / src/destination/source-notes.pbs")
                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(text, Files.readString(moved));
                fx(() -> {
                    assertSame(tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(dirty, editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(dirty, editorText(editor));
                    return null;
                });
                await(() -> recoveryCheckpointConfirmed(h));
                fileHierarchyCommand(() -> fileRow(files, "destination"), "code-file-undo");
                await(() -> Files.exists(original) && !Files.exists(moved)
                        && fx(() -> documentLocation(h.stage).equals("Project / src/source-notes.pbs")
                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(dirty, fx(() -> editorText(editor)));
                await(() -> fx(() -> hasSourceRow(files, "source-notes.pbs")));

                fileHierarchyCommand(() -> fileRow(files, "source-notes.pbs"), "code-file-rename");
                enterSourceFilename("renamed-notes.pbs");
                fire(fileActionDialog("move"), "code-file-move-confirm");
                await(() -> Files.exists(renamed) && !Files.exists(original)
                        && fx(() -> documentLocation(h.stage).equals("Project / src/renamed-notes.pbs")
                                && (Boolean) editorCall(editor, "isEditable")));
                assertEquals(text, Files.readString(renamed));
                await(() -> recoveryCheckpointConfirmed(h));

                fire(h.stage, "code-command-saveAll");
                await(() -> Files.readString(renamed).equals(dirty)
                        && fx(() -> h.stage.getScene().lookup("#code-command-saveAll").isDisabled()));
                var reboundLinks = new AtomicReference<Stage>();
                await(() -> {
                    fireStructure(h.stage, "links");
                    return fx(() -> {
                        reboundLinks.set(Window.getWindows().stream().filter(Window::isShowing)
                                .filter(window -> window.getScene() != null
                                        && window.getScene().lookup("#code-document-links-dialog") != null)
                                .map(Stage.class::cast).findFirst().orElse(null));
                        return reboundLinks.get() != null;
                    });
                });
                fire(reboundLinks.get(), "code-structure-cancel");

                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertSame(tab, openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                    assertEquals(dirty, editorText(editor));
                    assertNull(h.stage.getScene().lookup("#code-command-saveAs"));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    return null;
                });
            } catch (Exception | Error failure) {
                try {
                    cancelSourceActionDialogs(h);
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            cancelSourceActionDialogs(h);
        }
    }

    private static void cancelSourceActionDialogs(Harness h) throws Exception {
        for (String purpose : List.of("folder", "filename", "move")) {
            var dialog = fx(() -> findFileActionDialog(purpose));
            if (dialog != null) fire(dialog, "code-file-" + purpose + "-cancel");
        }
        discardDocumentsForTeardown(h);
    }

    private static void chooseSourceDestination(String path) throws Exception {
        var picker = fileActionDialog("folder");
        fx(() -> {
            @SuppressWarnings("unchecked")
            var tree = (TreeView<Object>) picker.getScene().lookup("#code-file-destination-tree");
            var branch = tree.getRoot();
            String directory = "";
            for (var segment : path.split("/")) {
                directory = directory.isEmpty() ? segment : directory + "/" + segment;
                String expected = "path=" + directory + "]";
                branch.setExpanded(true);
                branch = branch.getChildren().stream().filter(child -> child.getValue().toString().contains(expected))
                        .findFirst().orElseThrow();
            }
            tree.getSelectionModel().select(branch);
            return null;
        });
        fire(picker, "code-file-folder-confirm");
    }

    private static void enterSourceFilename(String name) throws Exception {
        var dialog = fileActionDialog("filename");
        fx(() -> {
            ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
            return null;
        });
        fire(dialog, "code-file-filename-confirm");
    }

    @Test void codeHierarchyCreatesDeletesAndRestoresProjectFiles() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("File action fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var root = ref.rootPath();
        Files.writeString(root.resolve("src/main.pbs"), "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        var nested = Files.createDirectories(root.resolve("src/nested"));
        var empty = Files.createDirectories(root.resolve("src/empty"));
        var protectedFolder = Files.createDirectories(root.resolve("nested-project"));
        Files.writeString(protectedFolder.resolve("prometeu.json"), "{}");
        var source = nested.resolve("created.pbs");
        var service = empty.resolve("system.pbs");
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference project) {}
            public void shutdown(ProjectReference project) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, lsp, new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations),
                     p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, ref);
                var files = showFilesForOpening(h);
                fire(h.stage, "code-files-expand-all");
                fx(() -> {
                    var protectedRow = fileRow(files, "nested-project");
                    double x = 12;
                    double y = protectedRow.getHeight() / 2;
                    var point = protectedRow.localToScreen(x, y);
                    protectedRow.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                            x, y, point.getX(), point.getY(), false, new PickResult(protectedRow, x, y)));
                    assertTrue(Window.getWindows().stream().noneMatch(window ->
                            window instanceof ContextMenu menu && "code-file-actions".equals(menu.getId()) && menu.isShowing()));
                    return null;
                });

                foreground(h.stage);
                fx(() -> {
                    var row = fileRow(files, "nested");
                    var position = row.localToScreen(row.getWidth() / 2, row.getHeight() / 2);
                    var robot = new javafx.scene.robot.Robot();
                    robot.mouseMove(position);
                    robot.mouseClick(MouseButton.SECONDARY);
                    return null;
                });
                await(() -> fx(() -> hierarchyMenu() != null));
                var nativeMenu = fx(StudioProjectsDesktopTest::hierarchyMenu);
                capture(nativeMenu, "code-hierarchy-context-menu");
                fireFileHierarchyItem(nativeMenu, "code-file-create-source");
                var naming = fileActionDialog("name");
                assertTrue(fx(() -> ((DialogPane) naming.getScene().lookup("#code-file-name-dialog"))
                        .getHeaderText().contains("src/nested")));
                answerFileName("created", false);
                assertFalse(Files.exists(source));
                fileHierarchyCommand(() -> fileRow(files, "nested"), "code-file-create-source");
                answerFileName("created", true);
                await(() -> Files.isRegularFile(source) && fx(() -> activeDocumentIs(h.stage, "created.pbs", "Project /")));
                var original = Files.readAllBytes(source);
                assertTrue(Files.readString(source).contains("fn source_created()"));
                await(() -> fx(() -> !fileRow(files, "nested").getTreeItem().isLeaf()));
                fire(h.stage, "code-files-expand-all");
                await(() -> fx(() -> hasSourceRow(files, "created.pbs")));

                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> { replaceEditorText(editor, 0, 0, "// edited\n"); return null; });
                fileHierarchyCommand(() -> fileRow(files, "created.pbs"), "code-file-delete");
                await(() -> fx(() -> ((Label) h.stage.getScene().lookup("#studio-notice")).getText().contains("Save or discard")));
                assertArrayEquals(original, Files.readAllBytes(source));
                fx(() -> { editorCall(editor, "undo"); return null; });
                var deleteMenu = fx(() -> openContextMenu(fileRow(files, "created.pbs")));
                capture(deleteMenu, "code-hierarchy-delete-menu");
                fireFileHierarchyItem(deleteMenu, "code-file-delete");
                var deletion = fileActionDialog("delete");
                capture(deletion, "code-hierarchy-delete-confirmation");
                fire(deletion, "code-file-delete-cancel");
                assertTrue(Files.exists(source));
                fileHierarchyCommand(() -> fileRow(files, "created.pbs"), "code-file-delete");
                fire(fileActionDialog("delete"), "code-file-delete-confirm");
                await(() -> !Files.exists(source) && fx(() -> h.window.projectSession()
                        .projectLocalStudioState().codeDocumentsState().ordered().isEmpty()));
                await(() -> fx(() -> !hasSourceRow(files, "created.pbs")));

                fire(h.stage, "code-show-solution");
                var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
                fileHierarchyCommand(() -> fileRow(solution, hasSourceRow(solution, "src/main.pbs")
                        ? "src/main.pbs" : "main.pbs"), "code-file-create-service");
                var picker = fileActionDialog("folder");
                capture(picker, "code-hierarchy-create-folder-picker");
                fx(() -> {
                    @SuppressWarnings("unchecked")
                    var tree = (TreeView<Object>) picker.getScene().lookup("#code-file-destination-tree");
                    var project = tree.getRoot();
                    assertTrue(project.getChildren().stream().noneMatch(branch -> branch.getValue().toString().contains("nested-project")));
                    var src = project.getChildren().stream().filter(branch -> branch.getValue().toString().contains("path=src]"))
                            .findFirst().orElseThrow();
                    src.setExpanded(true);
                    var destination = src.getChildren().stream()
                            .filter(branch -> branch.getValue().toString().contains("path=src/empty]")).findFirst().orElseThrow();
                    tree.getSelectionModel().select(tree.getRow(destination));
                    return null;
                });
                fire(picker, "code-file-folder-confirm");
                answerFileName("system", true);
                await(() -> Files.isRegularFile(service) && fx(() -> activeDocumentIs(h.stage, "system.pbs", "Project /")));
                assertTrue(Files.readString(service).contains("declare service Service_system"));

                var pickerFiles = showFilesForOpening(h);
                Files.writeString(source, "external occupant");
                restoreFile(() -> fileRow(pickerFiles, "nested"), "src/nested/created.pbs");
                await(() -> fx(() -> ((Label) h.stage.getScene().lookup("#studio-notice")).getText()
                        .startsWith("The file action could not be completed.")));
                assertEquals("external occupant", Files.readString(source));
                Files.delete(source);
                restoreFile(() -> fileRow(pickerFiles, "nested"), "src/nested/created.pbs");
                await(() -> Files.exists(source) && fx(() -> hasSourceRow(pickerFiles, "created.pbs")));
                assertArrayEquals(original, Files.readAllBytes(source));
                assertTrue(Files.isRegularFile(service));
            } finally {
                for (String purpose : List.of("delete", "name", "folder")) {
                    var dialog = fx(() -> findFileActionDialog(purpose));
                    if (dialog != null) fire(dialog, "code-file-" + purpose + "-cancel");
                }
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void fileHierarchyCommand(Supplier<Node> owner, String id) throws Exception {
        fireFileHierarchyItem(fx(() -> openContextMenu(owner.get())), id);
    }

    private static void fireFileHierarchyItem(ContextMenu menu, String id) throws Exception {
        var selectedItem = fx(() -> {
            assertEquals("code-file-actions", menu.getId());
            menu.getItems().stream().filter(item -> item instanceof Menu group
                            && group.getItems().stream().anyMatch(child -> id.equals(child.getId())))
                    .forEach(item -> assertFalse(item.isDisable(), id));
            var choice = menu.getItems().stream().flatMap(candidate -> candidate instanceof Menu group
                            ? group.getItems().stream() : Stream.of(candidate))
                    .filter(candidate -> id.equals(candidate.getId())).findFirst().orElseThrow();
            assertFalse(choice.isDisable(), id);
            menu.hide();
            return choice;
        });
        Platform.runLater(selectedItem::fire);
    }

    private static ContextMenu hierarchyMenu() {
        return Window.getWindows().stream().filter(window -> window instanceof ContextMenu menu
                        && "code-file-actions".equals(menu.getId()) && menu.isShowing())
                .map(ContextMenu.class::cast).findFirst().orElse(null);
    }

    private static void restoreFile(Supplier<Node> owner, String path) throws Exception {
        fx(() -> {
            var menu = openContextMenu(owner.get());
            var undo = (Menu) menu.getItems().stream().filter(item -> "code-file-undo".equals(item.getId()))
                    .findFirst().orElseThrow();
            var restore = undo.getItems().stream().filter(item -> item.getText().equals("Restore " + path))
                    .findFirst().orElseThrow();
            menu.hide();
            restore.fire();
            return null;
        });
    }

    private static Stage findFileActionDialog(String purpose) {
        return Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                        && window.getScene().lookup("#code-file-" + purpose + "-dialog") != null)
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    private static Stage fileActionDialog(String purpose) throws Exception {
        await(() -> fx(() -> findFileActionDialog(purpose) != null));
        return fx(() -> findFileActionDialog(purpose));
    }

    private static void answerFileName(String name, boolean confirm) throws Exception {
        var dialog = fileActionDialog("name");
        fx(() -> {
            ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
            return null;
        });
        fire(dialog, confirm ? "code-file-name-confirm" : "code-file-name-cancel");
    }

    private static void beginDraftSave(Stage stage, String command) {
        Platform.runLater(() -> ((Button) stage.getScene().lookup("#" + command)).fire());
    }

    private static Stage draftDestinationDialog() {
        return Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                        && window.getScene().lookup("#code-document-save-as-dialog") != null)
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    private static void answerDraftDestination(String path) throws Exception {
        await(() -> fx(() -> draftDestinationDialog() != null));
        var dialog = fx(StudioProjectsDesktopTest::draftDestinationDialog);
        if (path == null) {
            fire(dialog, "code-document-save-as-cancel");
        } else {
            fx(() -> {
                ((TextField) dialog.getScene().lookup(".text-field")).setText(path);
                return null;
            });
            fire(dialog, "code-document-save-as-confirm");
        }
    }

    private static void answerDocumentClose(String choice) throws Exception {
        await(() -> fx(() -> documentCloseDialog() != null));
        var dialog = fx(StudioProjectsDesktopTest::documentCloseDialog);
        fire(dialog, "code-document-close-" + choice);
    }

    private static Stage documentCloseDialog() {
        return Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                        && window.getScene().lookup("#code-document-close-dialog") != null)
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    static void discardDocumentsForTeardown(Harness h) throws Exception {
        if (fx(h.window::projectSession) == null) {
            return;
        }
        fx(() -> {
            if (documentCloseDialog() == null) {
                h.window.requestCloseProject();
            }
            var dialog = documentCloseDialog();
            if (dialog != null) {
                ((Button) dialog.getScene().lookup("#code-document-close-discard")).fire();
            }
            return null;
        });
        await(() -> fx(() -> h.window.projectSession() == null));
    }

    @Test void codeOpensEditableProjectAndProtectedInstalledDocuments() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Source consultation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var other = catalog.createProject(new ProjectCreationRequest("Other consultation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var projectSource = ref.rootPath().resolve("src/main.pbs");
        var projectText = "// project consultation\n// preserve the caret and this line\n";
        Files.writeString(projectSource, projectText);
        var managed = ref.rootPath().resolve("prometeu.json");
        var manifestBytes = Files.readAllBytes(managed);
        var binary = ref.rootPath().resolve("raw.bin");
        var invalid = ref.rootPath().resolve("invalid.txt");
        var missing = ref.rootPath().resolve("missing.txt");
        var longName = "a-deliberately-long-document-name-that-must-not-change-project-tab-widths.txt";
        Files.writeString(ref.rootPath().resolve(longName), "Long-name geometry fixture");
        Files.write(binary, new byte[] {0, 1, 2});
        Files.write(invalid, new byte[] {(byte) 0xc3, 0x28});
        Files.writeString(missing, "removed after Files lists this path");
        var lspOperations = new AtomicInteger();
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference project) {}
            public void shutdown(ProjectReference project) {}
            @Override public ProjectLanguageService language(ProjectReference project) {
                return new ProjectLanguageService() {
                    @Override public CompletionStage<Result> query(Request request) {
                        lspOperations.incrementAndGet();
                        return CompletableFuture.completedFuture(new Result(Map.of()));
                    }
                    @Override public void closeDocument(String uri) { lspOperations.incrementAndGet(); }
                };
            }
        };

        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            var solutionLeaf = selectDocumentLeaf(solution, "main.pbs");
            var workspaceTabs = fx(() -> projectTabGeometry(h.stage));
            assertNull(fx(() -> openDocumentTabs(h.stage)), "Selection alone must not open the editor");
            assertTrue(fx(() -> h.stage.getScene().lookup("#code-command-bar")
                    .lookup("#code-reveal-source").isDisabled()));
            fx(() -> { enterSource(solution); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
            var editor = fx(() -> {
                var active = activeDocumentEditor(h.stage);
                assertEquals(projectText, editorText(active));
                assertTrue((Boolean) editorCall(active, "isEditable"));
                selectEditorRange(active, 2, 12);
                assertEquals("Project / src/main.pbs", documentLocation(h.stage));
                assertTrue(codeFooter(h.stage.getScene()).getText().startsWith("Project / src/main.pbs"));
                assertFalse(codeFooter(h.stage.getScene()).getText().contains("Read only"));
                assertCentralToolbar(h.stage.getScene(), true);
                assertTrue(solutionLeaf.getAccessibleText().contains("src/main.pbs"));
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                return active;
            });
            capture(h.stage, "code-open-project-editable-dark");
            fx(() -> {
                var base = renderedCodeFont(h.stage, editor);
                scrollCodeFont(editor, 80);
                assertEquals(1.21, h.window.projectSession().projectLocalStudioState().codeEditorState().fontScale(), .001);
                assertEquals(base * 1.21, renderedCodeFont(h.stage, editor), .1);
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertEquals(12, editorCall(editor, "getCaretPosition"));
                assertEquals(2, editorCall(editor, "getAnchor"));
                return null;
            });

            fx(() -> { h.window.openPreferences(); return null; });
            var fonts = settings();
            fx(() -> {
                editorTypefaceControl(fonts).getSelectionModel().select(EditorTypeface.JETBRAINS);
                return null;
            });
            fire(fonts, "settings-apply");
            await(() -> fx(() -> !fonts.isShowing()
                    && renderedCodeFamily(h.stage, editor).equals(EditorTypeface.JETBRAINS.family())));

            filterDocumentTree(solution, "source excluded by the current filter");
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, solution, "src/main.pbs", editor, 12, 2, 1, true);
            capture(h.stage, "code-reveal-solution-dark");

            fire(h.stage, "code-show-sources");
            var files = awaitDocumentTree(h, "code-sources-tree", "files");
            var fileLeaf = selectDocumentLeaf(files, "main.pbs");
            fx(() -> { doubleClickSource(fileLeaf); return null; });
            await(() -> fx(() -> h.stage.getScene().getFocusOwner() == editor));
            fx(() -> {
                assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                assertEquals(12, editorCall(editor, "getCaretPosition"));
                assertEquals(2, editorCall(editor, "getAnchor"));
                assertTrue((Boolean) editorCall(editor, "isEditable"));
                return null;
            });

            selectDocumentLeaf(files, longName);
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> activeDocumentIs(h.stage, longName, "Project /")));
            fx(() -> {
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                closeActiveDocument(h.stage);
                return null;
            });
            assertEquals(workspaceTabs, fx(() -> projectTabGeometry(h.stage)));

            var failureViewport = fx(() -> editor.getParent().localToScene(editor.getParent().getLayoutBounds()));
            for (var failure : Map.of("raw.bin", "unsupported characters",
                    "invalid.txt", "valid UTF-8", "missing.txt", "no longer available").entrySet()) {
                selectDocumentLeaf(files, failure.getKey());
                if (failure.getKey().equals("missing.txt")) {
                    Files.delete(missing);
                }
                fx(() -> { enterSource(files); return null; });
                await(() -> fx(() -> documentNoticeContains(h.stage, failure.getValue())));
                fx(() -> {
                    h.stage.getScene().getRoot().layout();
                    assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(failureViewport, editor.getParent().localToScene(editor.getParent().getLayoutBounds()));
                    assertNull(h.stage.getScene().lookup("#code-documents-notice"));
                    assertEquals(projectText, editorText(editor));
                    assertEquals(12, editorCall(editor, "getCaretPosition"));
                    return null;
                });
            }

            selectDocumentLeaf(files, "prometeu.json");
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> activeDocumentIs(h.stage, "prometeu.json", "Read only")));
            fx(() -> {
                assertTrue(documentLocation(h.stage).startsWith("Studio-managed / "));
                assertEditorResistsPaste(activeDocumentEditor(h.stage), new String(manifestBytes,
                        java.nio.charset.StandardCharsets.UTF_8));
                return null;
            });

            var managedEditor = fx(() -> activeDocumentEditor(h.stage));
            fire(h.stage, "code-show-solution");
            awaitDocumentTree(h, "code-sources-tree", "solution");
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, files, "prometeu.json", managedEditor, 0, 0, 2, false);
            assertTrue(fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-sources")).isSelected()));
            capture(h.stage, "code-reveal-files-dark");

            var installed = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            filterDocumentTree(installed, "SDK/gfx");
            var sdkLeaf = selectDocumentLeafInFilteredTree(installed, "main.pbs");
            fx(() -> { doubleClickSource(sdkLeaf); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                    && visibleInWindow(activeDocumentEditor(h.stage))));
            var sdkText = installedResource("sdk/gfx/main.pbs");
            assertTrue(sdkText.contains("declare host LowGfx"));
            fx(() -> {
                assertTrue(activeDocumentIs(h.stage, "main.pbs", "Read only"));
                var tabs = openDocumentTabs(h.stage);
                assertEquals(3, tabs.getTabs().size());
                var homonyms = tabs.getTabs().stream().filter(tab -> tab.getText().equals("main.pbs")).toList();
                assertEquals(2, homonyms.size());
                assertEquals(List.of("Project / src/main.pbs", "SDK / gfx/main.pbs · Read only"),
                        homonyms.stream().map(tab -> tab.getTooltip().getText()).toList());
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(tabs);
                assertEditorResistsPaste(activeDocumentEditor(h.stage), sdkText);
                assertEquals(16.5 * .93 * 1.21, renderedCodeFont(h.stage, activeDocumentEditor(h.stage)), .15);
                return null;
            });
            capture(h.stage, "code-open-sdk-dark");
            var sdkEditor = fx(() -> {
                var active = activeDocumentEditor(h.stage);
                selectEditorRange(active, 3, 10);
                return active;
            });
            filterDocumentTree(installed, "Core/color");
            fire(h.stage, "code-show-dependencies");
            assertNull(fx(() -> h.stage.getScene().lookup("#code-bundled-sources-tree")));
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, installed, "SDK/gfx/main.pbs", sdkEditor, 10, 3, 3, false);
            capture(h.stage, "code-reveal-dependencies-sdk-dark");

            changeFilesAppearance(h, Theme.LIGHT, 1.5);
            changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
            var columns = fx(() -> (SplitPane) h.stage.getScene().lookup("#code-split"));
            var sidebar = fx(() -> (SplitPane) h.stage.getScene().lookup("#code-sidebar"));
            var originalColumns = fx(columns::getDividerPositions);
            var originalSidebar = fx(sidebar::getDividerPositions);
            try {
                fx(() -> {
                    columns.setDividerPosition(0, .35);
                    sidebar.setDividerPosition(0, .35);
                    return null;
                });
                var enlargedWorkspaceTabs = fx(() -> projectTabGeometry(h.stage));
                filterDocumentTree(installed, "Core/color");
                await(() -> fx(() -> {
                    if (!hasSourceRow(installed, "mod.barrel")) {
                        return false;
                    }
                    var cell = fileRow(installed, "mod.barrel");
                    var clip = installed.lookup(".clipped-container");
                    return cell.isVisible() && clip != null && clip.getClip() != null
                            && cell.localToScene(cell.getBoundsInLocal())
                                    .intersects(clip.localToScene(clip.getClip().getBoundsInParent()));
                }));
                selectDocumentLeafInFilteredTree(installed, "mod.barrel");
                fx(() -> { enterSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("Core / color/mod.barrel")
                        && visibleInWindow(activeDocumentEditor(h.stage))));
                var coreText = installedResource("core/color/mod.barrel");
                assertTrue(coreText.contains("pub struct Color;"));
                fx(() -> {
                    assertEquals(4, openDocumentTabs(h.stage).getTabs().size());
                    var coreEditor = activeDocumentEditor(h.stage);
                    assertSame(coreEditor, h.stage.getScene().getFocusOwner());
                    assertEditorResistsPaste(coreEditor, coreText);
                    assertTrue(activeDocumentIs(h.stage, "mod.barrel", "Somente leitura"));
                    assertEquals(enlargedWorkspaceTabs, projectTabGeometry(h.stage));
                    assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                    closeActiveDocument(h.stage);
                    assertEquals(3, openDocumentTabs(h.stage).getTabs().size());
                    return null;
                });
                assertEquals(enlargedWorkspaceTabs, fx(() -> projectTabGeometry(h.stage)));
                // Reopen explicitly after exercising the close path for the LSP spy.
                fx(() -> { enterSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("Core / color/mod.barrel")
                        && visibleInWindow(activeDocumentEditor(h.stage))));
                capture(h.stage, "code-open-core-light-150-pt-adjusted-dependencies");
                var coreEditor = fx(() -> activeDocumentEditor(h.stage));
                filterDocumentTree(installed, "SDK/gfx");
                fire(h.stage, "code-reveal-source");
                assertSourceRevealed(h, installed, "Core/color/mod.barrel", coreEditor, 0, 0, 4, false);
                capture(h.stage, "code-reveal-dependencies-core-light-150-pt");
            } finally {
                fx(() -> {
                    columns.setDividerPositions(originalColumns);
                    sidebar.setDividerPositions(originalSidebar);
                    return null;
                });
            }
            closeProject(h);
            assertRestoredConsultationTabs(h, states, ref, other);
        }
        assertEquals(0, lspOperations.get());
        assertEquals(projectText, Files.readString(projectSource));
        assertArrayEquals(manifestBytes, Files.readAllBytes(managed));
        assertArrayEquals(new byte[] {0, 1, 2}, Files.readAllBytes(binary));
        assertArrayEquals(new byte[] {(byte) 0xc3, 0x28}, Files.readAllBytes(invalid));
        assertFalse(Files.exists(missing));
    }

    @Test void codeSharesProjectIndentationAcrossTypingFormattingWarningsAndRecovery() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var heldFormat = new AtomicReference<CompletableFuture<Void>>();
        var computedFormat = new LinkedBlockingQueue<String>();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference ref) { backend.boot(ref); }
                @Override public void shutdown(ProjectReference ref) { backend.shutdown(ref); }
                @Override public void bindEditorDocuments(ProjectReference ref, Supplier<List<ProjectDocuments.Document>> docs) {
                    backend.bindEditorDocuments(ref, docs);
                }
                @Override public ProjectLanguageService language(ProjectReference ref) {
                    var provider = backend.language(ref);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) { return provider.query(request); }
                        @Override public Optional<ViewPresentation> editorLexicalPresentation(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            return provider.editorLexicalPresentation(revision, cancelled);
                        }
                        @Override public Optional<EditorLayout> editorLayout(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            assertFalse(Platform.isFxApplicationThread());
                            return provider.editorLayout(revision, cancelled);
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            return provider.openEditorView(revision, cancelled);
                        }
                        @Override public CompletionStage<Optional<String>> formatEditor(
                                ProjectDocuments.Document revision, EditorIndentationSetup indentation, BooleanSupplier cancelled) {
                            assertFalse(Platform.isFxApplicationThread());
                            var hold = heldFormat.get();
                            var result = provider.formatEditor(revision, indentation, cancelled);
                            return hold == null ? result : result.thenCompose(formatted -> {
                                computedFormat.add(formatted.orElseThrow());
                                return hold.thenApply(ignored -> formatted);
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
                try {
                    for (var indentation : List.of(new EditorIndentationSetup("spaces", 2),
                            new EditorIndentationSetup("spaces", 8), new EditorIndentationSetup("tabs", 5))) {
                        int width = indentation.width();
                        String prefix = indentation.tabInsertion();
                        var ref = catalog.createProject(new ProjectCreationRequest("Indentation " + width, catalog.projectsRoot(),
                                "pbs", 1, ProjectTarget.Game, "src", width, null));
                        if (indentation.usesTabs()) {
                            setups.save(ref, new ProjectLocalStudioSetup(null, indentation));
                        }
                        var file = ref.rootPath().resolve("src/main.pbs");
                        String original = "fn main() -> int {\nreturn 1;\n}\n[Frame] fn frame() -> void {}\n";
                        String formatted = original.replace("return 1;", prefix + "return 1;");
                        Files.writeString(file, original);
                        Files.writeString(file.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
                        String burstSource = "fn burst() ";
                        String closeSource = "fn closes() {\n" + prefix;
                        Files.writeString(file.resolveSibling("burst.pbs"), burstSource);
                        Files.writeString(file.resolveSibling("closes.pbs"), closeSource);
                        openCode(h, ref);
                        fire(h.stage, "code-show-problems");
                        var files = showFilesForOpening(h);
                        var editor = openAuthoringDocument(h.stage, files, "main.pbs");
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()
                                && codeProblemsCount(h.stage, 1)));
                        if (width == 2) {
                            capture(h.stage, "code-project-indentation-warning-before");
                            var hold = new CompletableFuture<Void>();
                            heldFormat.set(hold);
                            fire(h.stage, "code-command-format");
                            assertEquals(formatted, computedFormat.poll(8, TimeUnit.SECONDS));
                            fx(() -> {
                                replaceEditorText(editor, 0, 0, "// accepted later\n");
                                editorCall(editor, "undo");
                                assertEquals(original, editorText(editor));
                                return null;
                            });
                            heldFormat.set(null);
                            hold.complete(null);
                            await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()
                                    && codeProblemsCount(h.stage, 1)));
                            assertEquals(original, fx(() -> editorText(editor)));

                            var caretHold = new CompletableFuture<Void>();
                            heldFormat.set(caretHold);
                            fire(h.stage, "code-command-format");
                            assertEquals(formatted, computedFormat.poll(8, TimeUnit.SECONDS));
                            fx(() -> { selectEditorRange(editor, 1, 1); return null; });
                            heldFormat.set(null);
                            caretHold.complete(null);
                            await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()));
                            assertEquals(original, fx(() -> editorText(editor)));
                        }
                        int selected = original.indexOf("return");
                        fx(() -> { selectEditorRange(editor, selected + 6, selected); return null; });
                        fire(h.stage, "code-command-format");
                        await(() -> fx(() -> formatted.equals(editorText(editor)) && codeProblemsCount(h.stage, 0)));
                        fx(() -> {
                            assertEquals(selected + prefix.length(), editorCall(editor, "getCaretPosition"));
                            assertEquals(selected + prefix.length() + 6, editorCall(editor, "getAnchor"));
                            editorCall(editor, "undo");
                            assertEquals(original, editorText(editor));
                            editorCall(editor, "redo");
                            assertEquals(formatted, editorText(editor));
                            return null;
                        });
                        if (width == 2) {
                            await(() -> fx(() -> codeProblemsCount(h.stage, 0)));
                            capture(h.stage, "code-project-indentation-formatted-after");
                        }
                        if (indentation.usesTabs()) {
                            await(() -> fx(() -> {
                                var flows = editor.lookupAll(".paragraph-text").stream()
                                        .filter(javafx.scene.text.TextFlow.class::isInstance)
                                        .map(javafx.scene.text.TextFlow.class::cast)
                                        .filter(Node::isVisible)
                                        .toList();
                                return !flows.isEmpty() && flows.stream().allMatch(flow -> flow.getTabSize() == width);
                            }));
                            capture(h.stage, "code-project-indentation-tabs");
                        }

                        var burst = openAuthoringDocument(h.stage, files, "burst.pbs");
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()));
                        var closer = openAuthoringDocument(h.stage, files, "closes.pbs");
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()));
                        fx(() -> {
                            selectEditorRange(closer, closeSource.length(), closeSource.length());
                            typeEditorCharacter(closer, "}");
                            assertEquals("fn closes() {\n}", editorText(closer));
                            editorCall(closer, "undo");
                            assertEquals(closeSource, editorText(closer));
                            editorCall(closer, "redo");
                            assertEquals("fn closes() {\n}", editorText(closer));
                            openDocumentTabs(h.stage).getSelectionModel().select(1);
                            assertSame(burst, activeDocumentEditor(h.stage));
                            selectEditorRange(burst, burstSource.length(), burstSource.length());
                            typeEditorCharacter(burst, "{");
                            pressEditorEnter(burst);
                            assertEquals(burstSource + "{\n" + prefix, editorText(burst));
                            editorCall(burst, "undo");
                            assertEquals(burstSource + "{", editorText(burst));
                            editorCall(burst, "redo");
                            assertEquals(burstSource + "{\n" + prefix, editorText(burst));
                            return null;
                        });
                        var dependencies = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
                        filterDocumentTree(dependencies, "SDK/gfx");
                        var installed = selectDocumentLeafInFilteredTree(dependencies, "main.pbs");
                        fx(() -> { doubleClickSource(installed); return null; });
                        await(() -> fx(() -> documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                                && visibleInWindow(activeDocumentEditor(h.stage))));
                        String installedText = installedResource("sdk/gfx/main.pbs");
                        fx(() -> {
                            var readOnly = activeDocumentEditor(h.stage);
                            assertTrue(h.stage.getScene().lookup("#code-command-format").isDisabled());
                            assertEditorResistsPaste(readOnly, installedText);
                            return null;
                        });
                        if (width == 2) capture(h.stage, "code-project-indentation-readonly");

                        fire(h.stage, "code-command-new");
                        var draft = fx(() -> activeDocumentEditor(h.stage));
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()));
                        fx(() -> {
                            replaceEditorText(draft, 0, 0, "fn draft() {\nreturn;\n}");
                            return null;
                        });
                        await(() -> fx(() -> codeProblemsCount(h.stage, 1)));
                        if (width == 2) capture(h.stage, "code-project-indentation-draft-warning");
                        fx(() -> {
                            draft.fireEvent(new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                                    List.of(new InputMethodTextRun("compose", InputMethodHighlight.UNSELECTED_RAW)), "", 7));
                            assertTrue(h.stage.getScene().lookup("#code-command-format").isDisabled());
                            draft.fireEvent(new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, List.of(), "", 0));
                            return null;
                        });
                        await(() -> fx(() -> !h.stage.getScene().lookup("#code-command-format").isDisabled()));
                        String draftBefore = fx(() -> editorText(draft));
                        fire(h.stage, "code-command-format");
                        await(() -> fx(() -> editorText(draft).contains("\n" + prefix + "return;") && codeProblemsCount(h.stage, 0)));
                        assertNotEquals(draftBefore, fx(() -> editorText(draft)));
                        String formattedDraft = fx(() -> editorText(draft));
                        await(() -> recoveryCheckpointConfirmed(h));
                        assertEquals(original, Files.readString(file));
                        var checkpoint = ref.rootPath().resolve(".studio/document-recovery-v1.bin");
                        var recovery = Files.readAllBytes(checkpoint);
                        discardDocumentsForTeardown(h);
                        if (width == 2) {
                            Files.write(checkpoint, recovery);
                            openCode(h, ref);
                            await(() -> fx(() -> activeDocumentEditor(h.stage) != null
                                    && formattedDraft.equals(editorText(activeDocumentEditor(h.stage)))));
                            assertEquals(original, Files.readString(file));
                            discardDocumentsForTeardown(h);
                        }
                    }
                } finally {
                    var hold = heldFormat.getAndSet(null);
                    if (hold != null) hold.complete(null);
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private static void typeEditorCharacter(Node editor, String character) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, character, character, KeyCode.UNDEFINED,
                false, false, false, false));
    }

    private static boolean codeProblemsCount(Stage stage, int count) {
        return ("Problems: " + count).equals(stage.getScene().lookup("#code-show-problems").getAccessibleText());
    }

    @Test void builtinDocumentationHoverFollowsStudioLanguage() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Localized hover", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        String text = "import { Color } from @core:color;\nfn bad() -> int { return true; }\nfn localExample() -> int { let local: int = 1; return local; }\n"
                + "[Doc(markdown = \"\"\"" + "long ".repeat(900) + "end-marker-visible\"\"\")] fn lengthy() -> int { return 1; }\n"
                + "[Frame] fn frame() -> void { Color.rgb(1, 2, 3); }\n";
        Files.writeString(ref.rootPath().resolve("src/main.pbs"), text);
        Files.writeString(ref.rootPath().resolve("src/mod.barrel"), "pub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "main.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /") && hasSemanticText(activeDocumentEditor(h.stage))));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fire(h.stage, "code-show-problems");
            await(() -> fx(() -> problemRowContains(h.stage, "The return value of 'Color.rgb' is unused")));
            await(() -> fx(() -> problemRowContains(h.stage, "Returned value does not match the declared result type")));
            fx(() -> { sendLanguageHover(editor, text.indexOf("rgb(")); return null; });
            await(() -> fx(() -> markdownHoverContains("opaque color")));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> problemRowContains(h.stage, "O valor de retorno de 'Color.rgb' não é utilizado")));
            await(() -> fx(() -> problemRowContains(h.stage, "O valor retornado não corresponde ao tipo de retorno declarado")));
            assertTrue(fx(() -> problemRowContains(h.stage, "W_SEM_IGNORED_VALUE")));
            fx(() -> { sendLanguageHover(editor, text.indexOf("rgb(")); return null; });
            await(() -> fx(() -> markdownHoverContains("cor opaca") && markdownHoverContains("rgb(")));
            fx(() -> {
                int declaration = text.indexOf("bad()");
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(declaration, declaration);
                javafx.event.Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                ((Button) h.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                int usage = text.indexOf("return local;") + "return ".length();
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(usage, usage);
                javafx.event.Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")
                    && !helperContains("Documentação indisponível:")));
            fx(() -> { h.window.openPreferences(); return null; });
            var englishLocal = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) englishLocal.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(englishLocal, "settings-apply");
            await(() -> fx(() -> helperContains("This symbol has no documentation.")));
            fx(() -> { h.window.openPreferences(); return null; });
            var portugueseLocal = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) portugueseLocal.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(portugueseLocal, "settings-apply");
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                var area = (org.fxmisc.richtext.CodeArea) editor;
                int rgb = text.indexOf("rgb(");
                area.selectRange(rgb, rgb);
                javafx.event.Event.fireEvent(area, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("cor opaca")));
            fx(() -> {
                var area = (org.fxmisc.richtext.CodeArea) editor;
                int caret = text.indexOf("bad()");
                area.selectRange(caret, caret);
                ((Button) h.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                int rgb = text.indexOf("rgb(");
                var bounds = area.getCharacterBoundsOnScreen(rgb, rgb + 1).orElseThrow();
                double screenX = bounds.getMinX() + bounds.getWidth() / 2;
                double screenY = bounds.getMinY() + bounds.getHeight() / 2;
                var local = area.screenToLocal(screenX, screenY);
                javafx.event.Event.fireEvent(area, new MouseEvent(MouseEvent.MOUSE_PRESSED,
                        local.getX(), local.getY(), screenX, screenY, MouseButton.PRIMARY, 1,
                        false, false, true, false, true, false, false, false, false, false, null));
                return null;
            });
            await(() -> fx(() -> helperContains("cor opaca")));
            assertEquals(text.indexOf("bad()"), fx(() -> ((org.fxmisc.richtext.CodeArea) editor).getCaretPosition()));
            fx(() -> { sendLanguageHover(editor, text.indexOf("lengthy()")); return null; });
            await(() -> fx(() -> helperContains("end-marker-visible")));
        }
    }

    private static boolean problemRowContains(Stage stage, String text) {
        var list = stage.getScene().lookup("#code-problems-list");
        return list != null && list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                .map(ListCell.class::cast).filter(cell -> !cell.isEmpty())
                .map(ListCell::getAccessibleText).filter(Objects::nonNull).anyMatch(value -> value.contains(text));
    }

    private static boolean markdownHoverContains(String text) {
        return Window.getWindows().stream().filter(Window::isShowing).map(Window::getScene).filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-language-hover")).filter(Objects::nonNull)
                .anyMatch(node -> node.lookupAll(".markdown-text").stream().filter(Text.class::isInstance)
                        .map(Text.class::cast).map(Text::getText).collect(java.util.stream.Collectors.joining()).contains(text));
    }

    @Test void standaloneLibraryHelpFollowsStudioLanguage() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Library help", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            fire(h.stage, "code-show-right-top");
            await(() -> fx(() -> {
                var sdk = (ToggleButton) h.stage.getScene().lookup("#code-documentation-group-sdk");
                if (sdk == null) return false;
                sdk.fire();
                return true;
            }));
            await(() -> fx(() -> {
                var scene = h.stage.getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var groups = (javafx.scene.layout.VBox) scene.lookup("#code-documentation-groups");
                var list = (ListView<?>) groups.lookup("#code-documentation-learn");
                var project = (ToggleButton) groups.lookup("#code-documentation-group-project");
                assertTrue(list.getItems().stream().anyMatch(item -> item.toString().startsWith("Assets.load ")));
                assertTrue(list.getItems().stream().anyMatch(item -> item.toString().strip().matches("Assets\\s+— sdk")));
                var projectBounds = project.localToScene(project.getLayoutBounds());
                var panelBounds = groups.localToScene(groups.getLayoutBounds());
                assertEquals(panelBounds.getMaxY(), projectBounds.getMaxY(), 5,
                        "A long SDK list should fill the panel above the Core and Project folders");
                project.fire();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var projectList = (ListView<?>) scene.lookup("#code-documentation-learn");
                assertTrue(projectList.getItems().isEmpty());
                return true;
            }));
            await(() -> fx(() -> {
                var core = (ToggleButton) h.stage.getScene().lookup("#code-documentation-group-core");
                if (core == null) return false;
                core.fire();
                return true;
            }));
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-learn");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("Color"));
            }));
            fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-learn");
                assertTrue(list.getItems().stream().noneMatch(item -> item.toString().contains("Mixing colors")));
                var tabs = (TabPane) h.stage.getScene().lookup("#code-documentation-tabs");
                tabs.getSelectionModel().select(tabs.getTabs().stream()
                        .filter(tab -> tab.getId().equals("code-documentation-trails-tab")).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-trails");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("Mixing colors"));
            }));
            fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-trails");
                for (int i = 0; i < list.getItems().size(); i++) {
                    if (list.getItems().get(i).toString().contains("Mixing colors")) {
                        list.getSelectionModel().select(i);
                        javafx.event.Event.fireEvent(list, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                                false, false, false, false));
                        break;
                    }
                }
                return null;
            });
            await(() -> fx(() -> helperContains("Mixing colors")));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> helperContains("Misturando cores")));
            fx(() -> { h.window.openPreferences(); return null; });
            var english = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) english.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(english, "settings-apply");
            await(() -> fx(() -> helperContains("Mixing colors")));
        }
    }

    private static boolean helperContains(String text) {
        return Window.getWindows().stream().filter(Window::isShowing).map(Window::getScene).filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-right-top")).filter(Objects::nonNull)
                .anyMatch(node -> node.lookupAll(".markdown-text").stream().filter(Text.class::isInstance)
                        .map(Text.class::cast).map(Text::getText).collect(java.util.stream.Collectors.joining()).contains(text));
    }

    @Test void codePresentsStaticAndProjectLanguageAssistanceForEditAndConsultation() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Language presentation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var contents = new LinkedHashMap<String, String>();
        contents.put("settings.JSON", "{\"color\": \"green\", \"size\": 4, \"enabled\": true}\n");
        contents.put("events.ndjson", "{\"name\": \"first\"}\r\n{\"name\": \"second\"}\r");
        contents.put("README.md", "# Read-only sources\n\nUse **colors**, `fields` and [links](https://example.test).\n");
        for (var entry : contents.entrySet()) {
            Files.writeString(ref.rootPath().resolve(entry.getKey()), entry.getValue());
        }
        Files.writeString(ref.rootPath().resolve("plain.txt"), "plain fallback");
        var code = "fn helper() -> int { let _note = \"theme\"; return 1; }\n"
                + "fn main() -> int { return helper() + missing; }\n"
                + "[Frame] fn frame() -> void {}\n// canonical theme\n";
        Files.writeString(ref.rootPath().resolve("src/main.pbs"), code);
        Files.writeString(ref.rootPath().resolve("src/mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\npub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            fire(h.stage, "code-show-problems");
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "plain.txt");
            await(() -> fx(() -> activeDocumentReady(h.stage, "plain.txt", "Project /")));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                assertEquals("plain fallback", editorText(editor));
                assertTrue(codeStylesAt(editor, 0).isEmpty());
                assertNull(h.stage.getScene().lookup("#code-document-preparation"));
                return null;
            });
            for (var entry : contents.entrySet()) {
                var name = entry.getKey();
                boolean markdown = name.endsWith(".md");
                boolean mixed = name.endsWith(".ndjson");
                var palette = markdown ? "code-token-heading" : "code-token-property";
                var initial = firstTabStyles(h.stage, name, markdown ? 0 : 1);
                openDocumentLeaf(files, name);
                assertTrue(initial.get(10, TimeUnit.SECONDS).contains(palette));
                await(() -> fx(() -> activeDocumentReady(h.stage, name, mixed ? "mixed line endings" : "Project /")
                        && activeDocumentEditor(h.stage).lookup("." + palette) != null));
                fx(() -> {
                    var editor = activeDocumentEditor(h.stage);
                    assertEquals(entry.getValue().replace("\r\n", "\n").replace('\r', '\n'), editorText(editor));
                    assertEquals(!mixed, editorCall(editor, "isEditable"));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    assertNull(h.stage.getScene().lookup("#code-language-diagnostics"));
                    assertEquals("Diagnostics unavailable", diagnosticsLabel(h.stage).getText());
                    var accessLabel = (Label) h.stage.getScene().lookup("#code-document-access");
                    assertTrue(accessLabel.getText().startsWith(markdown ? "Markdown" : "JSON"));
                    assertDistinctTokenPaint(editor, palette);
                    return null;
                });
                if (!name.endsWith(".ndjson")) {
                    capture(h.stage, markdown ? "code-language-markdown-dark" : "code-language-json-dark");
                }
                if (markdown) {
                    var editor = fx(() -> activeDocumentEditor(h.stage));
                    fx(() -> {
                        replaceEditorText(editor, 0, 2, "");
                        return null;
                    });
                    await(() -> fx(() -> !codeStylesAt(editor, 0).contains("code-token-heading")));
                    fx(() -> {
                        editorCall(editor, "undo");
                        return null;
                    });
                    await(() -> fx(() -> codeStylesAt(editor, 0).contains("code-token-heading")));
                }
            }

            openDocumentLeaf(files, "main.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            var editor = fx(() -> {
                var current = activeDocumentEditor(h.stage);
                assertEquals(code, editorText(current));
                assertFalse((Boolean) editorCall(current, "isUndoAvailable"));
                var scene = h.stage.getScene();
                assertNull(scene.lookup("#code-language-diagnostics"));
                assertTrue(((ToggleButton) scene.lookup("#code-show-problems")).getAccessibleText().contains("1"));
                var list = (ListView<?>) scene.lookup("#code-problems-list");
                assertEquals(1, list.getItems().size());
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var row = list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast).filter(cell -> !cell.isEmpty())
                        .findFirst().orElseThrow();
                assertTrue(row.getAccessibleText().contains("src/main.pbs:2:27"), row.getAccessibleText());
                assertTrue(row.getAccessibleText().contains("Error · Returned value does not match the declared result type"),
                        row.getAccessibleText());
                assertTrue(row.getAccessibleText().lines().findFirst().orElseThrow().contains(" · "), "Diagnostic code is shown");
                row.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                        false, false, false, false, false, false, false, false, false, true, null));
                assertEquals("helper() + missing", editorCall(current, "getSelectedText"));
                selectEditorRange(current, 2, 8);
                list.getSelectionModel().clearAndSelect(0);
                list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                        false, false, false, false));
                assertEquals("helper() + missing", editorCall(current, "getSelectedText"));
                assertTrue((Boolean) editorCall(current, "isEditable"));
                selectEditorRange(current, 2, 8);
                assertNotNull(current.lookup(".code-diagnostic-error"));
                assertTrue(semanticPaints(current).size() > 1, semanticPaints(current).toString());
                selectEditorRange(current, 0, 2);
                assertEditorPalette(current, "#d9e2ec", "#2f3f5b", "#6b7f99");
                assertTokenPaint(current, "// canonical theme", "#8b949e");
                assertTokenPaint(current, "fn", "#7fb8ff");
                assertTokenPaint(current, "\"theme\"", "#d8b86a");
                assertTrue(semanticPaints(current).contains(javafx.scene.paint.Color.web("#8fd9ac")));
                assertEquals(EditorTypeface.DEPARTURE.family(), renderedCodeFamily(h.stage, current));
                selectEditorRange(current, 2, 8);
                return current;
            });
            assertLanguageHover(h.stage, editor, code.indexOf("helper"), "helper");
            fx(() -> {
                var paragraph = editor.lookupAll(".paragraph-text").stream()
                        .filter(javafx.scene.text.TextFlow.class::isInstance)
                        .map(javafx.scene.text.TextFlow.class::cast)
                        .filter(flow -> flow.prefWidth(-1) > 80).findFirst().orElseThrow();
                paragraph.resize(20, paragraph.getHeight());
                ((javafx.scene.Parent) editor).requestLayout();
                return null;
            });
            await(() -> fx(() -> {
                try { assertEditorParagraphLayout(editor); return true; }
                catch (AssertionError notLaidOutYet) { return false; }
            }));
            capture(h.stage, "code-pbs-theme-diagnostic-dark");
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));
            fx(() -> {
                var folder = fileRow(files, "src");
                assertTrue(visibleStatuses(folder).contains("error"));
                assertTrue(folder.getAccessibleText().contains("Descendant errors in last analysis: 1"));
                return null;
            });
            fire(h.stage, "code-show-solution");
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            filterDocumentTree(solution, "main.pbs");
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", true)));
            fx(() -> {
                assertEquals(2, editorCall(editor, "getAnchor"));
                assertEquals(8, editorCall(editor, "getCaretPosition"));
                replaceEditorText(editor, 0, code.length(), "// shifted draft\n" + code.replace(" + missing", ""));
                assertFalse(hasLanguageHover(h.stage, "helper"));
                return null;
            });
            await(() -> fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-problems"))
                    .getAccessibleText().equals("Problems: 0")));
            var cleanDraft = fx(() -> editorText(editor));
            var malformedFor = cleanDraft + "\nfn loop() {\n    for i: int from 0 : 4 { }\n}\n";
            fx(() -> { replaceEditorText(editor, 0, cleanDraft.length(), malformedFor); return null; });
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-problems-list");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("E_PARSE_INVALID_FOR_FORM"));
            }));
            fx(() -> { replaceEditorText(editor, 0, malformedFor.length(), cleanDraft); return null; });
            await(() -> fx(() -> codeProblemsCount(h.stage, 0)));
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", false)));
            assertSame(files, showFilesForOpening(h));
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
            assertLanguageHover(h.stage, editor, fx(() -> editorText(editor).indexOf("helper")), "helper");
            assertEquals(code, Files.readString(ref.rootPath().resolve("src/main.pbs")));
            fx(() -> {
                clearLanguageHover(editor);
                editorCall(editor, "undo");
                return null;
            });
            await(() -> fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-problems"))
                    .getAccessibleText().equals("Problems: 1")));
            openDocumentLeaf(files, "plain.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "plain.txt", "Project /")));
            filterDocumentTree(files, "main.pbs");
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));

            fire(h.stage, "code-show-solution");
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", true)));
            var priorSolutionRoot = fx(solution::getRoot);
            fx(() -> { refreshCodeFrom(solution); return null; });
            await(() -> fx(() -> solution.getRoot() != priorSolutionRoot
                    && sourceAnalysisError(solution, "main.pbs", true)));
            openDocumentLeaf(solution, "main.pbs");
            await(() -> fx(() -> activeDocumentEditor(h.stage) == editor));
            fx(() -> { closeActiveDocument(h.stage); return null; });
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", false)));
            assertSame(files, showFilesForOpening(h));
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));

            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            for (var member : List.of("SDK/gfx", "Core/color")) {
                filterDocumentTree(deps, member);
                selectDocumentLeafInFilteredTree(deps, "mod.barrel");
                fx(() -> { enterSource(deps); return null; });
                var path = member.replace("/", " / ") + "/mod.barrel";
                await(() -> fx(() -> documentLocation(h.stage).equals(path)
                        && hasSemanticText(activeDocumentEditor(h.stage))));
                var installed = fx(() -> activeDocumentEditor(h.stage));
                String symbol = member.startsWith("SDK") ? "LowGfx" : "Color";
                assertLanguageHover(h.stage, installed, fx(() -> editorText(installed).indexOf(symbol)), symbol);
                fx(() -> {
                    assertFalse((Boolean) editorCall(installed, "isEditable"));
                    assertFalse((Boolean) editorCall(installed, "isUndoAvailable"));
                    clearLanguageHover(installed);
                    return null;
                });
            }
            var darkPaints = fx(() -> semanticPaints(activeDocumentEditor(h.stage)));
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            await(() -> fx(() -> {
                var painted = semanticPaints(activeDocumentEditor(h.stage));
                return !painted.isEmpty() && !painted.equals(darkPaints);
            }));
            capture(h.stage, "code-language-core-barrel-light-125");
        }
    }

    @Test void codeCompletesPbsFromNativeTypingAndAppliesOneUndoableReplacement() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Completion", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/main.pbs");
        var original = """
                import { Pad, Button } from @sdk:input;
                fn main() -> bool { let caption = "😀"; return Pad; }
                """;
        Files.writeString(source, original);
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> bool;");
        Files.writeString(project.rootPath().resolve("second.txt"), "Second editor");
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
                openDocumentLeaf(files, "main.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                openDocumentLeaf(files, "second.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "second.txt", "Project /")));
                int position = original.indexOf("Pad;") + "Pad".length();
                foreground(h.stage);
                fx(() -> {
                    var tabs = openDocumentTabs(h.stage);
                    tabs.getSelectionModel().select(tabs.getTabs().stream().filter(tab -> tab.getText().equals("main.pbs"))
                            .findFirst().orElseThrow());
                    editor.requestFocus();
                    selectEditorRange(editor, position, position);
                    return null;
                });
                await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
                var robot = fx(javafx.scene.robot.Robot::new);
                var dot = original.substring(0, position) + "." + original.substring(position);
                typeControllerInput(editor, robot, KeyCode.PERIOD, dot);
                await(() -> fx(() -> h.stage.isFocused() && editor.isFocused()
                        && completionLabels().containsAll(Set.of("down", "pressed"))));
                fx(() -> {
                    var list = completionList();
                    var bounds = ((Optional<Bounds>) editorCall(editor, "getCaretBounds")).orElseThrow();
                    var popup = list.getScene().getWindow();
                    assertEquals(bounds.getMinX(), popup.getX(), 3);
                    assertEquals(bounds.getMaxY() + 2, popup.getY(), 3);
                    assertSame(editor, h.stage.getScene().getFocusOwner());
                    writeCapture(popup, "code-completion-dark", list.getScene().snapshot(null));
                    return null;
                });
                fx(() -> { robot.keyType(KeyCode.DOWN); return null; });
                await(() -> fx(() -> isCompletionSelection(1)));
                fx(() -> { robot.keyType(KeyCode.UP); return null; });
                await(() -> fx(() -> isCompletionSelection(0)));
                assertEquals(position + 1, fx(() -> editorCall(editor, "getCaretPosition")));
                assertSame(editor, fx(() -> h.stage.getScene().getFocusOwner()));
                var prefix = dot.substring(0, position + 1) + "d" + dot.substring(position + 1);
                typeControllerInput(editor, robot, KeyCode.D, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, dot);
                await(() -> fx(() -> completionLabels().containsAll(Set.of("down", "pressed"))));
                typeControllerInput(editor, robot, KeyCode.D, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                var completed = prefix.substring(0, position + 2) + "own" + prefix.substring(position + 2);
                typeControllerInput(editor, robot, KeyCode.TAB, completed);
                assertNull(fx(StudioProjectsDesktopTest::completionList));
                assertEquals(original, Files.readString(source));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(prefix, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(completed, editorText(editor));
                    return null;
                });

                changeFilesAppearance(h, Theme.LIGHT, 1.25);
                foreground(h.stage);
                var draft = completed.replace("Pad.down", "Pad.draft");
                fx(() -> {
                    int from = position + 1;
                    replaceEditorText(editor, from, from + "down".length(), "draft");
                    selectEditorRange(editor, from + 1, from + 1);
                    editor.requestFocus();
                    return null;
                });
                await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
                var manualSamples = new ArrayList<Double>();
                for (int i = 0; i < 6; i++) {
                    long start = fx(() -> {
                        assertEquals(draft, editorText(editor));
                        long requested = System.nanoTime();
                        invokeEditorCompletion(editor);
                        return requested;
                    });
                    var displayed = new AtomicLong();
                    await(() -> fx(() -> {
                        if (!draft.equals(editorText(editor)) || !completionLabels().equals(Set.of("down"))) return false;
                        displayed.set(System.nanoTime());
                        return true;
                    }));
                    manualSamples.add((displayed.get() - start) / 1_000_000.0);
                    if (i < 5) {
                        typeControllerInput(editor, robot, KeyCode.ESCAPE, draft);
                        await(() -> fx(() -> completionList() == null));
                    }
                }
                manualSamples.sort(Double::compare);
                System.out.printf(Locale.ROOT,
                        "Completion qualification PBS manual requested=6 displayed=6 current=6 p50=%.2fms p95=%.2fms max=%.2fms (FX observation polling up to 20ms)%n",
                        manualSamples.get(2), manualSamples.get(5), manualSamples.get(5));
                fx(() -> {
                    var list = completionList();
                    writeCapture(list.getScene().getWindow(), "code-completion-light-125", list.getScene().snapshot(null));
                    return null;
                });
                typeControllerInput(editor, robot, KeyCode.ESCAPE, draft);
                await(() -> fx(() -> completionList() == null));
                fx(() -> { invokeEditorCompletion(editor); return null; });
                await(() -> fx(() -> completionLabels().equals(Set.of("down"))));
                typeControllerInput(editor, robot, KeyCode.ENTER, completed);
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(draft, editorText(editor));
                    return null;
                });
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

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

    @Test void codeUsesProviderFoldsSelectionsLinksAndCallHierarchy() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("app", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var origin = project.rootPath().resolve("src/main.pbs");
        var library = Files.createDirectories(origin.getParent().resolve("library"));
        String source = """
                import { helper } from @app:library;

                fn leaf() -> int { return 1; }

                fn caller() -> int {
                    let external = helper(); return leaf();
                }

                [Frame]
                fn frame() -> void {}
                """;
        Files.writeString(origin, source);
        Files.writeString(origin.resolveSibling("mod.barrel"), """
                pub fn frame() -> void;
                pub fn caller() -> int;
                pub fn leaf() -> int;
                """);
        Files.writeString(library.resolve("main.pbs"), "fn helper() -> int { return 3; }\n");
        Files.writeString(library.resolve("mod.barrel"), "pub fn helper() -> int;\n");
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
                var sourcePicker = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(sourcePicker, "caller");
                awaitSymbolResults(sourcePicker);
                fire(sourcePicker, "code-symbol-open");
                await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/main.pbs")
                        && activeDocumentReady(h.stage, "main.pbs", "Project /")
                        && h.stage.getScene().lookup("#code-fold-line-5") instanceof Button));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    var number = authoringLineNumber(editor, 5);
                    var refresh = editor.getClass().getDeclaredMethod("refreshFoldGraphics");
                    refresh.setAccessible(true);
                    refresh.invoke(editor);
                    assertSame(number, authoringLineNumber(editor, 5), "Refreshing folds should preserve line number graphics");
                    assertNotNull(h.stage.getScene().lookup("#code-fold-line-5"));
                    return null;
                });
                var existingNumber = fx(() -> authoringLineNumber(editor, 5));
                fx(() -> {
                    int digit = source.indexOf("return 1") + "return ".length();
                    replaceEditorText(editor, digit, digit + 1, "2");
                    return null;
                });
                await(() -> fx(() -> h.stage.getScene().lookup("#code-fold-line-5") instanceof Button));
                fx(() -> {
                    assertSame(existingNumber, authoringLineNumber(editor, 5), "Typing should keep the gutter visible");
                    editorCall(editor, "undo");
                    return null;
                });
                await(() -> fx(() -> h.stage.getScene().lookup("#code-fold-line-5") instanceof Button
                        && source.equals(editorText(editor))));
                fire(h.stage, "code-fold-line-5");
                fx(() -> {
                    assertTrue((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    assertEquals(source, editorText(editor));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    return null;
                });
                capture(h.stage, "qualification-code-folding");
                fireStructure(h.stage, "unfoldAll");
                fx(() -> {
                    assertFalse((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    int leaf = source.indexOf("leaf();");
                    selectEditorRange(editor, leaf + 4, leaf);
                    return null;
                });

                fireStructure(h.stage, "expandSelection");
                await(() -> fx(() -> ((String) editorCall(editor, "getSelectedText")).length() > 4));
                fireStructure(h.stage, "shrinkSelection");
                fx(() -> {
                    int leaf = source.indexOf("leaf();");
                    assertEquals(leaf + 4, editorCall(editor, "getAnchor"));
                    assertEquals(leaf, editorCall(editor, "getCaretPosition"));
                    assertEquals(source, editorText(editor));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    int call = source.indexOf("caller()");
                    selectEditorRange(editor, call, call);
                    return null;
                });

                fireStructure(h.stage, "calls");
                var calls = chatDialog("code-call-hierarchy-dialog");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=caller,")));
                fire(calls, "code-structure-outgoing");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=leaf,")));
                capture(calls, "qualification-code-call-hierarchy");
                fire(calls, "code-structure-incoming");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=caller,")));
                fireStructure(h.stage, "foldAll");
                fire(calls, "code-structure-sites");
                await(() -> fx(() -> structureRows(calls).contains("call=null")));
                fire(calls, "code-structure-open");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(source.indexOf("leaf();"))));
                fx(() -> {
                    assertFalse((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    return null;
                });

                fireStructure(h.stage, "links");
                var links = chatDialog("code-document-links-dialog");
                fx(() -> {
                    assertTrue(structureRows(links).contains("src/library/main.pbs"), structureRows(links));
                    return null;
                });
                fire(links, "code-structure-open");
                await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/library/main.pbs")));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editor == activeDocumentEditor(h.stage)));

                fireStructure(h.stage, "foldAll");
                fx(() -> {
                    replaceEditorText(editor, 0, 0, "// change after folding\n");
                    return null;
                });
                await(() -> fx(() -> !((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 6))));
                assertEquals(source, Files.readString(origin));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void fireStructure(Stage stage, String key) throws Exception {
        fx(() -> {
            var menu = (MenuButton) stage.getScene().lookup("#code-structure-menu");
            assertFalse(menu.isDisabled());
            var entry = menu.getItems().stream().filter(item -> ("code-structure-" + key).equals(item.getId()))
                    .findFirst().orElseThrow();
            entry.fire();
            return null;
        });
    }

    private static String structureRows(Stage dialog) {
        return ((ListView<?>) dialog.getScene().lookup("#code-structure-results")).getItems().toString();
    }

    @Test void codeNavigatesFileAndProjectSymbolsWithExactHistoryAndDirtyOverlays() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Symbol navigation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var origin = project.rootPath().resolve("src/main.pbs");
        var helper = origin.resolveSibling("helper.pbs");
        String original = """
                declare struct Pilot(speed: int) {
                    fn steer() -> void { return; }
                }

                fn pilot_entry() -> int { return 1; }

                [Frame]
                fn frame() -> void {}
                """;
        String dirty = "// unsaved 😀\n" + original.replace("steer", "navigate");
        String helperText = "fn unique_helper() -> int { return 1; }\n";
        Files.writeString(origin, original);
        Files.writeString(helper, helperText);
        Files.writeString(origin.resolveSibling("mod.barrel"), """
                pub struct Pilot;
                pub fn pilot_entry() -> int;
                pub fn frame() -> void;
                pub fn unique_helper() -> int;
                """);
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
                var fromEmpty = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(fromEmpty, "pilot_entry");
                awaitSymbolResults(fromEmpty);
                fire(fromEmpty, "code-symbol-open");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    assertEquals(original.indexOf("pilot_entry"), editorCall(editor, "getCaretPosition"));
                    replaceEditorText(editor, 0, original.length(), dirty);
                    selectEditorRange(editor, 1, 3);
                    return null;
                });

                fx(() -> {
                    boolean mac = System.getProperty("os.name").startsWith("Mac");
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.O, true, !mac, false, mac));
                    return null;
                });
                var file = chatDialog("code-symbol-picker");
                enterSymbolQuery(file, "navigate");
                awaitSymbolResults(file);
                fx(() -> {
                    file.getScene().getRoot().applyCss();
                    file.getScene().getRoot().layout();
                    var picked = file.getScene().lookup("#code-symbol-results").lookupAll(".list-cell").stream()
                            .filter(ListCell.class::isInstance).map(ListCell.class::cast).filter(row -> !row.isEmpty())
                            .findFirst().orElseThrow().getAccessibleText();
                    assertTrue(picked.contains("navigate") && picked.contains("Method") && picked.contains("Pilot"), picked);
                    return null;
                });
                fire(file, "code-symbol-open");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(dirty.indexOf("navigate"))));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editorCall(editor, "getAnchor").equals(1) && editorCall(editor, "getCaretPosition").equals(3)));
                fire(h.stage, "code-command-forward");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(dirty.indexOf("navigate"))));

                var invalidated = openSymbolPicker(h.stage, "fileSymbols");
                awaitSymbolResults(invalidated);
                fx(() -> {
                    replaceEditorText(editor, dirty.length(), dirty.length(), "// changed after lookup\n");
                    return null;
                });
                await(() -> fx(() -> ((Label) invalidated.getScene().lookup("#code-symbol-status"))
                        .getText().contains("source changed")));
                assertTrue(fx(() -> invalidated.getScene().lookup("#code-symbol-open").isDisabled()));
                fire(invalidated, "code-symbol-cancel");
                fx(() -> {
                    assertEquals(dirty + "// changed after lookup\n", editorText(editor));
                    replaceEditorText(editor, dirty.length(), editorText(editor).length(), "");
                    return null;
                });

                var outdated = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(outdated, "unique_helper");
                awaitSymbolResults(outdated);
                Files.writeString(helper, "// disk changed\n" + helperText);
                fire(outdated, "code-symbol-open");
                await(() -> fx(() -> ((Label) h.stage.getScene().lookup("#code-document-access")).getText().contains("changed")));
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertFalse(documentTabNames(h.stage).contains("helper.pbs"));
                    assertEquals(dirty, editorText(editor));
                    return null;
                });
                Files.writeString(helper, helperText);

                var projectSymbols = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(projectSymbols, "not_a_real_symbol");
                await(() -> fx(() -> ((Label) projectSymbols.getScene().lookup("#code-symbol-status"))
                        .getText().contains("No matching symbols")));
                enterSymbolQuery(projectSymbols, "still_no_symbol");
                enterSymbolQuery(projectSymbols, "unique_helper");
                awaitSymbolResults(projectSymbols);
                fire(projectSymbols, "code-symbol-open");
                await(() -> fx(() -> activeDocumentReady(h.stage, "helper.pbs", "Project /")));
                fx(() -> {
                    assertEquals(helperText.indexOf("unique_helper"),
                            editorCall(activeDocumentEditor(h.stage), "getCaretPosition"));
                    return null;
                });
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editor == activeDocumentEditor(h.stage)));
                assertEquals(dirty, fx(() -> editorText(editor)));

                var dependencies = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
                filterDocumentTree(dependencies, "SDK/gfx");
                var installed = selectDocumentLeafInFilteredTree(dependencies, "main.pbs");
                fx(() -> { doubleClickSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                        && visibleInWindow(activeDocumentEditor(h.stage))));
                var sdk = fx(() -> activeDocumentEditor(h.stage));
                var readOnly = openSymbolPicker(h.stage, "fileSymbols");
                enterSymbolQuery(readOnly, "Gfx");
                awaitSymbolResults(readOnly);
                fire(readOnly, "code-symbol-open");
                fx(() -> {
                    assertFalse((Boolean) editorCall(sdk, "isEditable"));
                    assertSame(sdk, activeDocumentEditor(h.stage));
                    return null;
                });

                assertEquals(original, Files.readString(origin));
                assertEquals(helperText, Files.readString(helper));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static Stage openSymbolPicker(Stage owner, String command) throws Exception {
        await(() -> fx(() -> !owner.getScene().lookup("#code-command-" + command).isDisabled()));
        fire(owner, "code-command-" + command);
        return chatDialog("code-symbol-picker");
    }

    private static void enterSymbolQuery(Stage picker, String text) throws Exception {
        fx(() -> {
            ((TextField) picker.getScene().lookup("#code-symbol-query")).setText(text);
            return null;
        });
    }

    private static void awaitSymbolResults(Stage picker) throws Exception {
        await(() -> fx(() -> {
            var list = (ListView<?>) picker.getScene().lookup("#code-symbol-results");
            if (!list.getItems().isEmpty()) return true;
            String message = ((Label) list.getPlaceholder()).getText();
            assertTrue(message.contains("Looking up symbols"), () -> "Expected symbols: " + message);
            return false;
        }));
    }

    @Test void codeNavigatesFromNativeControlClickAndRestoresHistory() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Definition navigation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/main.pbs");
        var helper = source.resolveSibling("helper.pbs");
        var original = "import { Gfx } from @sdk:gfx;\n" + "// before\n".repeat(45) + """
                fn main() -> bool {
                    let caption = "😀"; let number = helper();
                    Gfx.clear(0);
                    return true;
                }
                """ + "// after\n".repeat(45);
        var helperText = "fn helper() -> int { return 1; }\n";
        var mainDraft = original.replace("helper();", "draft_only();");
        var helperDraft = """
                // draft only

                fn draft_only() -> int { return draft_only(); }
                fn unused() -> int { return 1; }
                """;
        Files.writeString(source, original);
        Files.writeString(helper, helperText);
        Files.writeString(source.resolveSibling("mod.barrel"), """
                pub fn main() -> bool;
                pub fn helper() -> int;
                pub fn draft_only() -> int;
                """);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            var robot = fx(javafx.scene.robot.Robot::new);
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                var helperEditor = openAuthoringDocument(h.stage, files, "helper.pbs");
                var mainEditor = openAuthoringDocument(h.stage, files, "main.pbs");
                var mainTab = fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem());
                foreground(h.stage);
                int anchor = mainDraft.indexOf("number");
                int caret = mainDraft.indexOf("caption");
                int call = mainDraft.indexOf("draft_only()");
                fx(() -> {
                    replaceEditorText(helperEditor, 0, helperText.length(), helperDraft);
                    replaceEditorText(mainEditor, 0, original.length(), mainDraft);
                    mainEditor.requestFocus();
                    selectEditorRange(mainEditor, anchor, caret);
                    mainEditor.getClass().getMethod("showParagraphAtTop", int.class).invoke(mainEditor, 40);
                    return null;
                });
                await(() -> fx(() -> editorScrollY(mainEditor) > 400 && definitionClickBounds(mainEditor, call).isPresent()));
                double originScroll = fx(() -> editorScrollY(mainEditor));
                controlClickCharacter(robot, mainEditor, call + 2);
                await(() -> fx(() -> activeDocumentEditor(h.stage) == helperEditor
                        && hasCollapsedCaretAt(helperEditor, helperDraft.indexOf("fn draft_only"))));
                fx(() -> {
                    assertEquals(2, openDocumentTabs(h.stage).getTabs().size());
                    assertEquals(helperDraft, editorText(helperEditor));
                    assertTrue(Window.getWindows().stream().noneMatch(window -> window.isShowing() && window instanceof ContextMenu));
                    return null;
                });
                capture(h.stage, "code-navigation-project-definition");
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == mainEditor
                        && (Integer) editorCall(mainEditor, "getAnchor") == anchor
                        && (Integer) editorCall(mainEditor, "getCaretPosition") == caret
                        && Math.abs(editorScrollY(mainEditor) - originScroll) < .5));
                fire(h.stage, "code-command-forward");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == helperEditor
                        && hasCollapsedCaretAt(helperEditor, helperDraft.indexOf("fn draft_only"))));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == mainEditor
                        && Math.abs(editorScrollY(mainEditor) - originScroll) < .5));
                int gfxCall = mainDraft.indexOf("clear(0)");
                controlClickCharacter(robot, mainEditor, gfxCall + 1);
                var installed = installedResource("sdk/gfx/main.pbs");
                await(() -> fx(() -> editorText(activeDocumentEditor(h.stage)).equals(installed)));
                var sdkEditor = fx(() -> activeDocumentEditor(h.stage));
                int sdkDeclaration = installed.lastIndexOf("fn clear(color: Color)");
                int sdkCall = installed.indexOf("LowGfx.clear(color)", sdkDeclaration) + "LowGfx.".length();
                await(() -> fx(() -> visibleInWindow(sdkEditor) && !sdkEditor.isDisabled()
                        && hasCollapsedCaretAt(sdkEditor, sdkDeclaration)
                        && definitionClickBounds(sdkEditor, sdkDeclaration + 3).isPresent()
                        && definitionClickBounds(sdkEditor, sdkCall + 1).isPresent()));
                fx(() -> {
                    assertEditorResistsPaste(sdkEditor, installed);
                    assertTrue(((ButtonBase) h.stage.getScene().lookup("#code-command-forward")).isDisabled());
                    return null;
                });
                capture(h.stage, "code-navigation-sdk-definition");
                controlClickCharacter(robot, sdkEditor, sdkCall + 1);
                int sdkLowDeclaration = installed.indexOf("fn clear(color: Color)");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == sdkEditor
                        && hasCollapsedCaretAt(sdkEditor, sdkLowDeclaration)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == sdkEditor
                        && hasCollapsedCaretAt(sdkEditor, sdkDeclaration)));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == mainEditor
                        && (Integer) editorCall(mainEditor, "getCaretPosition") == caret));

                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(documentTab(h.stage, "helper.pbs"));
                    int previousCaret = helperDraft.indexOf("fn unused");
                    selectEditorRange(helperEditor, previousCaret, previousCaret);
                    return null;
                });
                int declaration = helperDraft.indexOf("draft_only");
                int recursion = helperDraft.lastIndexOf("draft_only");
                controlClickCharacter(robot, helperEditor, recursion + 2);
                await(() -> fx(() -> hasCollapsedCaretAt(helperEditor, helperDraft.indexOf("fn draft_only"))));
                assertNull(fx(StudioProjectsDesktopTest::usageChooser));
                controlClickCharacter(robot, helperEditor, declaration + 2);
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    var chooser = usageChooser();
                    assertEquals("Usages", chooser.getItems().getFirst().getText());
                    assertTrue(chooser.getItems().getFirst().isDisable());
                    var rows = usageRows(chooser);
                    assertEquals(2, rows.size());
                    for (var row : rows) {
                        assertFalse(row.isMnemonicParsing());
                        var label = (Label) row.getStyleableNode().lookup(".label");
                        assertEquals(row.getText(), label.getText());
                        assertFalse(label.isMnemonicParsing());
                        assertTrue(visibleInWindow(label));
                    }
                    assertTrue(rows.stream().anyMatch(row -> row.getText().contains("src/helper.pbs")
                            && row.getText().contains("return draft_only();")));
                    assertTrue(rows.stream().anyMatch(row -> row.getText().contains("src/main.pbs")
                            && row.getText().contains("let number = draft_only();")));
                    return null;
                });
                capture(fx(StudioProjectsDesktopTest::usageChooser), "code-usages-project-dark");
                clickUsageRow(robot, "src/main.pbs");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == mainEditor && hasCollapsedCaretAt(mainEditor, call)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == helperEditor
                        && hasCollapsedCaretAt(helperEditor, helperDraft.indexOf("fn draft_only"))));

                controlClickCharacter(robot, helperEditor, helperDraft.indexOf("unused") + 2);
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    var chooser = usageChooser();
                    assertTrue(usageRows(chooser).isEmpty());
                    assertTrue(chooser.getItems().stream().anyMatch(row ->
                            row.isDisable() && row.getText().equals("No usages found")));
                    robot.keyType(KeyCode.ESCAPE);
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertTrue(fx(() -> hasCollapsedCaretAt(helperEditor, helperDraft.indexOf("fn draft_only"))));

                await(() -> fx(() -> visibleInWindow(mainTab.getGraphic())));
                fx(() -> {
                    movePointerTo(robot, mainTab.getGraphic());
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() -> fx(() -> h.stage.isFocused() && activeDocumentEditor(h.stage) == mainEditor
                        && openDocumentTabs(h.stage).getSelectionModel().getSelectedItem() == mainTab));
                assertNativeNavigation(h.stage, robot, mainEditor, gfxCall + 1, "SDK revisit",
                        () -> activeDocumentEditor(h.stage) == sdkEditor && hasCollapsedCaretAt(sdkEditor, sdkDeclaration));
                int sdkName = installed.indexOf("clear", sdkDeclaration);
                assertNativeNavigation(h.stage, robot, sdkEditor, sdkName + 1, "Read-only SDK declaration",
                        () -> usageChooser() != null);
                fx(() -> {
                    var rows = usageRows(usageChooser());
                    assertEquals(1, rows.size());
                    assertTrue(rows.getFirst().getText().contains("src/main.pbs"));
                    assertTrue(rows.getFirst().getText().contains("Gfx.clear(0);"));
                    return null;
                });
                capture(fx(StudioProjectsDesktopTest::usageChooser), "code-usages-sdk-declaration");
                clickUsageRow(robot, "src/main.pbs");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == mainEditor && hasCollapsedCaretAt(mainEditor, gfxCall)));
                assertEquals(3, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
                assertEquals(original, Files.readString(source));
                assertEquals(helperText, Files.readString(helper));
            } finally {
                try {
                    fx(() -> {
                        robot.keyRelease(KeyCode.CONTROL);
                        return null;
                    });
                } finally {
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private static void assertNativeNavigation(Stage stage, javafx.scene.robot.Robot robot, Node origin, int offset,
            String gesture, Callable<Boolean> settled) throws Exception {
        var presses = new ArrayList<MouseEvent>();
        javafx.event.EventHandler<MouseEvent> observePress = presses::add;
        var scene = fx(stage::getScene);
        fx(() -> {
            scene.addEventFilter(MouseEvent.MOUSE_PRESSED, observePress);
            return null;
        });
        try {
            controlClickCharacter(robot, origin, offset);
            await(() -> fx(settled));
            assertEquals(1L, fx(() -> presses.stream().filter(MouseEvent::isControlDown).count()).longValue());
        } catch (AssertionError failure) {
            throw fx(() -> {
                var status = (Label) scene.lookup("#code-document-access");
                var selected = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
                var menus = Window.getWindows().stream().filter(Window::isShowing).filter(ContextMenu.class::isInstance)
                        .map(ContextMenu.class::cast).map(ContextMenu::getId).toList();
                var nativePresses = presses.stream().map(event -> event.getButton() + " at " + event.getScreenX() + ","
                        + event.getScreenY() + " on " + event.getTarget().getClass().getSimpleName()
                        + " with Control=" + event.isControlDown()).toList();
                return new AssertionError(gesture + ": presses=" + nativePresses
                        + ", stage focused=" + stage.isFocused() + ", scene focus=" + scene.getFocusOwner()
                        + ", selected=" + selected.getId() + ", origin focused=" + origin.isFocused()
                        + ", origin caret=" + editorCall(origin, "getCaretPosition")
                        + ", origin semantic presentation=" + semanticCurrent(origin)
                        + ", origin character bounds=" + definitionClickBounds(origin, offset)
                        + ", menus=" + menus + ", access=" + status.getText() + ", notice="
                        + (status.getTooltip() == null ? "" : status.getTooltip().getText()), failure);
            });
        } finally {
            fx(() -> {
                scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, observePress);
                return null;
            });
        }
    }

    private static boolean hasCollapsedCaretAt(Node editor, int offset) throws Exception {
        return (Integer) editorCall(editor, "getAnchor") == offset
                && (Integer) editorCall(editor, "getCaretPosition") == offset;
    }

    @SuppressWarnings("unchecked")
    private static Optional<Bounds> definitionClickBounds(Node editor, int offset) throws Exception {
        return (Optional<Bounds>) editor.getClass().getMethod("getCharacterBoundsOnScreen", int.class, int.class)
                .invoke(editor, offset, offset + 1);
    }

    private static void controlClickCharacter(javafx.scene.robot.Robot robot, Node editor, int offset) throws Exception {
        await(() -> fx(() -> visibleInWindow(editor) && !editor.isDisabled()
                && definitionClickBounds(editor, offset).isPresent()));
        fx(() -> {
            var bounds = definitionClickBounds(editor, offset).orElseThrow();
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            nativeControlClick(robot);
            return null;
        });
    }

    private static void nativeControlClick(javafx.scene.robot.Robot robot) {
        robot.keyPress(KeyCode.CONTROL);
        try {
            robot.mouseClick(MouseButton.PRIMARY);
        } finally {
            robot.keyRelease(KeyCode.CONTROL);
        }
    }

    @Test void codeKeepsTabsAndCaretWhenDefinitionsAreStaleOrInvalid() throws Exception {
        record Admission(ProjectDocuments.Document document, ProjectLanguageService.Position position, BooleanSupplier cancelled,
                         CompletableFuture<ProjectLanguageService.DefinitionResult> reply) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Stale definition", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var originPath = project.rootPath().resolve("src/main.pbs");
        var targetPath = project.rootPath().resolve("src/target.pbs");
        var originText = "fn main() -> int { let caption = \"😀\"; return target(); }\n";
        var targetText = "// 😀\nfn target() -> int { return 1; }\n";
        Files.writeString(originPath, originText);
        Files.writeString(targetPath, targetText);
        var requests = new LinkedBlockingQueue<Admission>();
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request.operation());
            }

            @Override public CompletionStage<DefinitionResult> definitionEditor(ProjectDocuments.Document document,
                    Position position, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                var reply = new CompletableFuture<DefinitionResult>() {
                    @Override public boolean cancel(boolean interrupt) { return false; }
                };
                requests.add(new Admission(document, position, cancelled, reply));
                return reply;
            }
        };
        var lsp = new LspLifecyclePort() {
            @Override public void boot(ProjectReference reference) {}
            @Override public void shutdown(ProjectReference reference) {}
            @Override public ProjectLanguageService language(ProjectReference reference) { return language; }
        };
        var valid = projectDefinition(targetPath, targetText, 1, 0, 1, 9);
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                var origin = openAuthoringDocument(h.stage, files, "main.pbs");
                foreground(h.stage);
                var robot = fx(javafx.scene.robot.Robot::new);
                int call = originText.indexOf("target()");
                var contextShows = new AtomicInteger();
                var secondaryPress = new AtomicReference<MouseEvent>();
                var ordinaryContext = fx(() -> {
                    var menu = new ContextMenu(new MenuItem("Editor context"));
                    menu.setOnShowing(event -> contextShows.incrementAndGet());
                    origin.getClass().getMethod("setContextMenu", ContextMenu.class).invoke(origin, menu);
                    origin.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
                        if (event.getButton() == MouseButton.SECONDARY) secondaryPress.set(event);
                    });
                    origin.requestFocus();
                    selectEditorRange(origin, 6, 3);
                    return menu;
                });
                await(() -> fx(() -> visibleInWindow(origin) && !origin.isDisabled()
                        && definitionClickBounds(origin, call + 2).isPresent()));
                fx(() -> {
                    var token = definitionClickBounds(origin, call + 2).orElseThrow();
                    robot.mouseMove(token.getCenterX(), token.getCenterY());
                    return null;
                });
                fx(() -> {
                    robot.mouseClick(MouseButton.SECONDARY);
                    return null;
                });
                await(() -> secondaryPress.get() != null);
                assertFalse(secondaryPress.get().isControlDown(), () -> "Expected unmodified native press: " + secondaryPress.get());
                assertTrue(requests.isEmpty());
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                int ordinaryContextShows = fx(() -> {
                    ordinaryContext.hide();
                    assertSame(ordinaryContext, openContextMenu(origin));
                    ordinaryContext.hide();
                    return contextShows.get();
                });
                fx(() -> {
                    var gutter = authoringLineNumber(origin, 1);
                    movePointerTo(robot, gutter);
                    nativeControlClick(robot);
                    return null;
                });
                assertNull(requests.poll(350, TimeUnit.MILLISECONDS));
                fx(() -> {
                    var firstGlyph = definitionClickBounds(origin, 0).orElseThrow();
                    var emptyLine = authoringLineNumber(origin, 2);
                    var emptyLineBounds = emptyLine.localToScreen(emptyLine.getBoundsInLocal());
                    robot.mouseMove(firstGlyph.getCenterX() + 40, emptyLineBounds.getCenterY());
                    nativeControlClick(robot);
                    return null;
                });
                assertNull(requests.poll(350, TimeUnit.MILLISECONDS));
                fx(() -> {
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                controlClickCharacter(robot, origin, call + 2);
                var edited = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(edited);
                assertEquals(originText, edited.document().text());
                assertEquals(0, edited.position().line());
                assertTrue(edited.position().character() >= call && edited.position().character() < call + "target".length());
                fx(() -> {
                    replaceEditorText(origin, 0, 0, "// draft\n");
                    replaceEditorText(origin, 0, "// draft\n".length(), "");
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                assertTrue(edited.cancelled().getAsBoolean());
                assertTrue(edited.reply().complete(valid));
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);

                for (var rejection : List.of(
                        new ProjectLanguageService.DefinitionResult(ProjectLanguageService.DefinitionStatus.NO_RESULT),
                        new ProjectLanguageService.DefinitionResult(ProjectLanguageService.DefinitionStatus.UNSUPPORTED),
                        projectDefinition(targetPath, targetText, 0, 4, 1, 9),
                        projectDefinition(targetPath, targetText, 1, 40, 1, 42),
                        projectDefinition(targetPath, "\ufeff" + targetText, 1, 0, 1, 9),
                        projectDefinition(targetPath, targetText.replace("\n", "\r\n"), 1, 0, 1, 9),
                        projectDefinition(targetPath, "// outdated\n" + targetText, 2, 0, 2, 9))) {
                    controlClickCharacter(robot, origin, call + 2);
                    var pending = requests.poll(10, TimeUnit.SECONDS);
                    assertNotNull(pending);
                    assertTrue(pending.reply().complete(rejection));
                    awaitDefinitionNotice(h.stage);
                    assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                }

                var target = openAuthoringDocument(h.stage, files, "target.pbs");
                fx(() -> {
                    replaceEditorText(target, 0, 0, "// target draft\n");
                    openDocumentTabs(h.stage).getSelectionModel().select(documentTab(h.stage, "main.pbs"));
                    origin.requestFocus();
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                controlClickCharacter(robot, origin, call + 2);
                var changedTarget = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(changedTarget);
                assertTrue(changedTarget.reply().complete(valid));
                awaitDefinitionNotice(h.stage);
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                assertEquals("// target draft\n" + targetText, fx(() -> editorText(target)));

                controlClickCharacter(robot, origin, call + 2);
                var switched = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(switched);
                fx(() -> {
                    openDocumentTabs(h.stage).getSelectionModel().select(documentTab(h.stage, "target.pbs"));
                    return null;
                });
                assertTrue(switched.cancelled().getAsBoolean());
                assertTrue(switched.reply().complete(valid));
                assertSame(target, fx(() -> activeDocumentEditor(h.stage)));
                fx(() -> {
                    replaceEditorText(target, 0, "// target draft\n".length(), "");
                    openDocumentTabs(h.stage).getSelectionModel().select(documentTab(h.stage, "main.pbs"));
                    origin.requestFocus();
                    return null;
                });

                controlClickCharacter(robot, origin, call + 2);
                var navigatorFocus = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(navigatorFocus);
                var filter = fx(() -> {
                    var field = (TextField) files.getParent().lookup(".text-field");
                    field.requestFocus();
                    return field;
                });
                await(() -> fx(() -> h.stage.getScene().getFocusOwner() == filter));
                assertTrue(navigatorFocus.cancelled().getAsBoolean());
                assertTrue(navigatorFocus.reply().complete(valid));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                assertSame(filter, fx(() -> h.stage.getScene().getFocusOwner()));
                fx(() -> {
                    origin.requestFocus();
                    return null;
                });

                var alternate = projectDefinition(targetPath, targetText, 1, 3, 1, 9);
                var choices = new ProjectLanguageService.DefinitionResult(ProjectLanguageService.DefinitionStatus.FOUND,
                        List.of(valid.targets().getFirst(), alternate.targets().getFirst()));
                controlClickCharacter(robot, origin, call + 2);
                var cancelledChoice = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(cancelledChoice);
                assertTrue(cancelledChoice.reply().complete(choices));
                await(() -> fx(() -> definitionChooser() != null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                capture(fx(StudioProjectsDesktopTest::definitionChooser), "code-navigation-definition-chooser");
                fx(() -> {
                    definitionChooser().hide();
                    return null;
                });
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                fx(() -> { h.window.openPreferences(); return null; });
                var preferences = settings();
                fx(() -> {
                    ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                    ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                            .setValue(StudioLanguage.PORTUGUESE);
                    selectLayoutFixtureScale(preferences, 1.25);
                    return null;
                });
                fire(preferences, "settings-apply");
                await(() -> fx(() -> !preferences.isShowing()));
                foreground(h.stage);

                var usage = new ProjectLanguageService.DefinitionResult(ProjectLanguageService.DefinitionStatus.FOUND,
                        alternate.targets(), ProjectLanguageService.NavigationIntent.USAGES);
                controlClickCharacter(robot, origin, call + 2);
                var staleUsage = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(staleUsage);
                assertTrue(staleUsage.reply().complete(usage));
                await(() -> fx(() -> usageChooser() != null));
                capture(fx(StudioProjectsDesktopTest::usageChooser), "code-usages-light-125-pt");
                fx(() -> {
                    var chooser = usageChooser();
                    var staleRow = usageRows(chooser).getFirst();
                    replaceEditorText(origin, 0, 0, "// revised\n");
                    replaceEditorText(origin, 0, "// revised\n".length(), "");
                    selectEditorRange(origin, 6, 3);
                    staleRow.fire();
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                controlClickCharacter(robot, origin, call + 2);
                var dismissedUsage = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(dismissedUsage);
                assertTrue(dismissedUsage.reply().complete(usage));
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    movePointerTo(robot, h.stage.getScene().lookup("#code-command-bar"));
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                controlClickCharacter(robot, origin, call + 2);
                var selectedChoice = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(selectedChoice);
                assertTrue(selectedChoice.reply().complete(choices));
                await(() -> fx(() -> definitionChooser() != null));
                capture(fx(StudioProjectsDesktopTest::definitionChooser), "code-navigation-definition-chooser-light-125-pt");
                fx(() -> {
                    var chooser = definitionChooser();
                    assertEquals(2, chooser.getItems().size());
                    chooser.getItems().get(1).fire();
                    chooser.hide();
                    return null;
                });
                int selectedStart = targetText.indexOf("target()");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == target
                        && hasCollapsedCaretAt(target, selectedStart)));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == origin));
                fx(() -> {
                    chooseDocumentMenuItem(h.stage, documentTab(h.stage, "target.pbs"), "code-close-tab");
                    return null;
                });
                await(() -> fx(() -> openDocumentTabs(h.stage).getTabs().size() == 1));
                fire(h.stage, "code-command-forward");
                await(() -> fx(() -> openDocumentTabs(h.stage).getSelectionModel().getSelectedItem().getText().equals("target.pbs")
                        && hasCollapsedCaretAt(activeDocumentEditor(h.stage), selectedStart)));
                assertNotSame(target, fx(() -> activeDocumentEditor(h.stage)));
                assertEquals(ordinaryContextShows, contextShows.get(), "Control-click must leave the editor context menu hidden");
                assertEquals(originText, Files.readString(originPath));
                assertEquals(targetText, Files.readString(targetPath));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void awaitDefinitionNotice(Stage stage) throws Exception {
        await(() -> fx(() -> ((Label) stage.getScene().lookup("#code-document-access")).getTooltip() != null));
    }

    private static ContextMenu definitionChooser() {
        return navigationChooser("code-definition-targets");
    }

    private static ContextMenu usageChooser() {
        return navigationChooser("code-usage-targets");
    }

    private static ContextMenu navigationChooser(String id) {
        return Window.getWindows().stream().filter(Window::isShowing).filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast).filter(menu -> id.equals(menu.getId()))
                .findFirst().orElse(null);
    }

    private static List<MenuItem> usageRows(ContextMenu chooser) {
        return chooser.getItems().stream().filter(row -> !row.isDisable() && !(row instanceof SeparatorMenuItem)).toList();
    }

    private static void clickUsageRow(javafx.scene.robot.Robot robot, String path) throws Exception {
        fx(() -> {
            var row = usageRows(usageChooser()).stream()
                    .filter(item -> item.getText().contains(path)).findFirst().orElseThrow();
            movePointerTo(robot, row.getStyleableNode());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
    }

    private static ProjectLanguageService.DefinitionResult projectDefinition(Path target, String text,
            int startLine, int startCharacter, int endLine, int endCharacter) throws Exception {
        var path = "src/" + target.getFileName();
        var location = new ProjectLanguageService.DefinitionTarget("local:" + target.toRealPath(), path,
                new ProjectSourceReader.SolutionSource(target.toRealPath().toString()), text,
                new ProjectLanguageService.Position(startLine, startCharacter),
                new ProjectLanguageService.Position(endLine, endCharacter));
        return new ProjectLanguageService.DefinitionResult(ProjectLanguageService.DefinitionStatus.FOUND, List.of(location));
    }

    private static void assertUnchangedDefinitionAttempt(Stage stage, Node origin, int tabs) throws Exception {
        fx(() -> {
            assertSame(origin, activeDocumentEditor(stage));
            assertEquals(6, editorCall(origin, "getAnchor"));
            assertEquals(3, editorCall(origin, "getCaretPosition"));
            assertEquals(tabs, openDocumentTabs(stage).getTabs().size());
            assertTrue(((ButtonBase) stage.getScene().lookup("#code-command-back")).isDisabled());
            return null;
        });
    }

    @Test void codeDiscardsLateCompletionAndProtectsReadonlyDocuments() throws Exception {
        record Admission(ProjectDocuments.Document document, ProjectLanguageService.Position caret, BooleanSupplier cancelled,
                         CompletableFuture<List<ProjectLanguageService.CompletionSuggestion>> reply) {}
        record SignatureAdmission(BooleanSupplier cancelled,
                                  CompletableFuture<Optional<ProjectLanguageService.SignatureHelp>> reply) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Stale completion", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var text = "😀word";
        Files.writeString(project.rootPath().resolve("draft.txt"), text);
        var requests = new LinkedBlockingQueue<Admission>();
        var signatures = new LinkedBlockingQueue<SignatureAdmission>();
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request.operation());
            }

            @Override public CompletionStage<List<CompletionSuggestion>> completeEditor(ProjectDocuments.Document document,
                    Position caret, String trigger, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                assertEquals("", trigger);
                var reply = new CompletableFuture<List<CompletionSuggestion>>() {
                    @Override public boolean cancel(boolean interrupt) { return false; }
                };
                requests.add(new Admission(document, caret, cancelled, reply));
                return reply;
            }

            @Override public CompletionStage<Optional<SignatureHelp>> signatureHelpEditor(ProjectDocuments.Document document,
                    Position caret, Set<String> triggers, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                assertTrue(triggers.isEmpty());
                var reply = new CompletableFuture<Optional<SignatureHelp>>() {
                    @Override public boolean cancel(boolean interrupt) { return false; }
                };
                signatures.add(new SignatureAdmission(cancelled, reply));
                return reply;
            }
        };
        var lsp = new LspLifecyclePort() {
            @Override public void boot(ProjectReference reference) {}
            @Override public void shutdown(ProjectReference reference) {}
            @Override public ProjectLanguageService language(ProjectReference reference) { return language; }
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "draft.txt");
                await(() -> fx(() -> activeDocumentIs(h.stage, "draft.txt", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                foreground(h.stage);
                fx(() -> {
                    editor.requestFocus();
                    selectEditorRange(editor, text.length(), text.length());
                    invokeEditorCompletion(editor);
                    return null;
                });
                var stale = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(stale);
                var eof = new ProjectLanguageService.Position(0, text.length());
                assertEquals(eof, stale.caret());
                assertEquals(text, stale.document().text());
                var fullDetail = "Worker result " + "with a long signature detail ".repeat(10);
                var valid = new ProjectLanguageService.CompletionSuggestion("Candidate", fullDetail,
                        new ProjectLanguageService.Position(0, 2), eof, "candidate");
                fx(() -> {
                    selectEditorRange(editor, 0, 0);
                    selectEditorRange(editor, text.length(), text.length());
                    return null;
                });
                assertTrue(stale.cancelled().getAsBoolean());
                assertTrue(stale.reply().complete(List.of(valid)));
                fx(() -> {
                    assertNull(completionList());
                    assertEquals(text, editorText(editor));
                    invokeEditorCompletion(editor);
                    return null;
                });
                var next = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(next);
                var split = new ProjectLanguageService.CompletionSuggestion("Invalid", "",
                        new ProjectLanguageService.Position(0, 1), eof, "invalid");
                assertTrue(next.reply().complete(List.of(split, valid)));
                await(() -> fx(() -> completionLabels().equals(Set.of("Candidate"))));
                fx(() -> {
                    verifyCompletionRow("Candidate", fullDetail, true);
                    editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                            false, false, false, false));
                    assertEquals("😀candidate", editorText(editor));
                    editorCall(editor, "undo");
                    assertEquals(text, editorText(editor));
                    invokeEditorCompletion(editor);
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                var switched = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(switched);
                var switchedSignature = signatures.poll(10, TimeUnit.SECONDS);
                assertNotNull(switchedSignature);
                openDocumentLeaf(files, "prometeu.json");
                await(() -> fx(() -> activeDocumentIs(h.stage, "prometeu.json", "Read only")));
                assertTrue(switched.cancelled().getAsBoolean());
                assertTrue(switched.reply().complete(List.of(valid)));
                assertTrue(switchedSignature.cancelled().getAsBoolean());
                assertTrue(switchedSignature.reply().complete(Optional.of(new ProjectLanguageService.SignatureHelp(
                        List.of(new ProjectLanguageService.Signature("call()", List.of())), 0, 0))));
                fx(() -> {
                    var readonly = activeDocumentEditor(h.stage);
                    assertFalse((Boolean) editorCall(readonly, "isEditable"));
                    readonly.requestFocus();
                    invokeEditorCompletion(readonly);
                    invokeEditorSignatureHelp(readonly);
                    assertNull(completionList());
                    assertNull(signaturePopup());
                    assertEquals(text, editorText(editor));
                    return null;
                });
                assertNull(requests.poll(400, TimeUnit.MILLISECONDS));
                assertTrue(signatures.isEmpty());
                System.out.println("Completion qualification controlled provider requested=3 displayed=1 staleDiscarded=2"
                        + " readonlyDispatch=0 residualRequests=0");
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    @Test void controllerCompletionAndSignatureHelpUseTheRealSdkInTheDesktopEditor() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Beacon Workshop Controller", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/control.pbs");
        var fixture = GameProjectFixture.sample("beacon-workshop").resolve("src/game/control.pbs");
        Files.copy(fixture, source);
        Files.writeString(source.resolveSibling("main.pbs"), "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var original = Files.readString(source);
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
                openDocumentLeaf(files, "control.pbs");
                await(() -> fx(() -> activeDocumentReady(h.stage, "control.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                foreground(h.stage);
                var robot = fx(javafx.scene.robot.Robot::new);
                String originalCall = "Pad.pressed(Button.A)";
                String hint = "released(button: Button) -> bool";
                int start = original.indexOf(originalCall);
                int end = start + originalCall.length();
                var before = original.substring(0, start);
                var after = original.substring(end);
                fx(() -> {
                    editor.requestFocus();
                    selectEditorRange(editor, start + "Pad".length(), end);
                    return null;
                });
                await(() -> fx(() -> editor.isFocused()));
                typeControllerInput(editor, robot, KeyCode.PERIOD, before + "Pad." + after);
                typeControllerInput(editor, robot, KeyCode.R, before + "Pad.r" + after);
                typeControllerInput(editor, robot, KeyCode.E, before + "Pad.re" + after);
                typeControllerInput(editor, robot, KeyCode.L, before + "Pad.rel" + after);
                var prefix = before + "Pad.rele" + after;
                typeControllerInput(editor, robot, KeyCode.E, prefix);
                await(() -> fx(() -> completionLabels().equals(Set.of("released"))));
                var completed = before + "Pad.released" + after;
                var label = fx(() -> verifyCompletionRow("released", hint, false));
                capturePopupAndOwner(h.stage, robot, StudioProjectsDesktopTest::completionList, "controller-completion-dark");
                fx(() -> {
                    var bounds = label.localToScreen(label.getBoundsInLocal());
                    robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() -> fx(() -> completed.equals(editorText(editor))));
                fx(() -> {
                    editorCall(editor, "undo");
                    assertEquals(prefix, editorText(editor));
                    editorCall(editor, "redo");
                    assertEquals(completed, editorText(editor));
                    int caret = start + "Pad.released".length();
                    System.out.println("Completion redo caret=" + editorCall(editor, "getCaretPosition")
                            + ", anchor=" + editorCall(editor, "getAnchor") + ", call end=" + caret);
                    selectEditorRange(editor, caret, caret);
                    return null;
                });
                var unknown = before + "Pad.release" + after;
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, unknown);
                typeControllerSymbol(editor, robot, KeyCode.DIGIT9, before + "Pad.release(" + after);
                fx(() -> {
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, unknown);
                typeControllerInput(editor, robot, KeyCode.D, completed);
                typeControllerSymbol(editor, robot, KeyCode.DIGIT9, before + "Pad.released(" + after);
                await(() -> fx(() -> signatureText(".code-signature-label").equals(hint)));
                fx(() -> {
                    assertEquals("button: Button", signatureText(".code-signature-parameter"));
                    assertEquals("", signatureText(".code-signature-overload"));
                    var bounds = ((Optional<Bounds>) editorCall(editor, "getCaretBounds")).orElseThrow();
                    var popup = signaturePopup();
                    assertTrue(popup.localToScreen(popup.getBoundsInLocal()).getMaxY() <= bounds.getMinY() + 1);
                    assertSame(editor, h.stage.getScene().getFocusOwner());
                    return null;
                });
                capturePopupAndOwner(h.stage, robot, StudioProjectsDesktopTest::signaturePopup, "controller-signature-dark");
                typeControllerInput(editor, robot, KeyCode.COMMA, before + "Pad.released(," + after);
                await(() -> fx(() -> signatureText(".code-signature-label").equals(hint)
                        && signatureText(".code-signature-parameter").isEmpty()));
                typeControllerInput(editor, robot, KeyCode.BACK_SPACE, before + "Pad.released(" + after);
                await(() -> fx(() -> signatureText(".code-signature-parameter").equals("button: Button")));
                typeControllerSymbol(editor, robot, KeyCode.DIGIT0, before + "Pad.released()" + after);
                await(() -> fx(() -> signaturePopup() == null));

                changeFilesAppearance(h, Theme.LIGHT, 1.25);
                foreground(h.stage);
                fx(() -> {
                    replaceEditorText(editor, start, start + "Pad.released()".length(), "Pad.rele");
                    editor.requestFocus();
                    invokeEditorCompletion(editor);
                    return null;
                });
                await(() -> fx(() -> completionLabels().equals(Set.of("released"))));
                fx(() -> verifyCompletionRow("released", hint, false));
                capturePopupAndOwner(h.stage, robot, StudioProjectsDesktopTest::completionList, "controller-completion-light-125");
                typeControllerInput(editor, robot, KeyCode.ESCAPE, prefix);
                var math = "math.clamp(1, math.min(2, 3), 9) > 0";
                int outer = start + "math.clamp(".length();
                fx(() -> {
                    replaceEditorText(editor, start, start + "Pad.rele".length(), math);
                    selectEditorRange(editor, outer, outer);
                    invokeEditorSignatureHelp(editor);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("clamp(value: int")));
                fx(() -> {
                    assertEquals("value: int", signatureText(".code-signature-parameter"));
                    assertTrue(signatureText(".code-signature-overload").contains("1 of 2"));
                    invokeEditorSignatureHelp(editor);
                    assertTrue(signatureText(".code-signature-label").startsWith("clamp(value: long"));
                    assertEquals("value: long", signatureText(".code-signature-parameter"));
                    assertTrue(signatureText(".code-signature-overload").contains("2 of 2"));
                    return null;
                });
                capturePopupAndOwner(h.stage, robot, StudioProjectsDesktopTest::signaturePopup, "controller-signature-light-125");
                fx(() -> {
                    int inner = start + math.indexOf(" 3");
                    selectEditorRange(editor, inner, inner);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("min(a: int")));
                assertEquals("b: int", fx(() -> signatureText(".code-signature-parameter")));
                fx(() -> {
                    int outerAgain = start + math.indexOf("), 9") + 1;
                    selectEditorRange(editor, outerAgain, outerAgain);
                    return null;
                });
                await(() -> fx(() -> signatureText(".code-signature-label").startsWith("clamp(value: int")));
                assertEquals("min: int", fx(() -> signatureText(".code-signature-parameter")));
                typeControllerInput(editor, robot, KeyCode.ESCAPE, before + math + after);
                await(() -> fx(() -> signaturePopup() == null));
                assertEquals(original, Files.readString(source));
                assertEquals(-1L, Files.mismatch(source, fixture));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static void invokeEditorSignatureHelp(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, true, true, false, false));
    }

    private static Node signaturePopup() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().lookup("#code-signature-help"))
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static String signatureText(String selector) {
        var popup = signaturePopup();
        if (popup == null) return "";
        var label = (Label) popup.lookup(selector);
        return label != null && label.isVisible() ? label.getText() : "";
    }

    private static void typeControllerSymbol(Node editor, javafx.scene.robot.Robot robot, KeyCode key, String expected)
            throws Exception {
        fx(() -> {
            assertSame(editor, editor.getScene().getFocusOwner());
            robot.keyPress(KeyCode.SHIFT);
            try {
                robot.keyType(key);
            } finally {
                robot.keyRelease(KeyCode.SHIFT);
            }
            return null;
        });
        await(() -> fx(() -> expected.equals(editorText(editor))));
    }

    private static Label verifyCompletionRow(String expected, String fullDetail, boolean elided) {
        var list = completionList();
        assertNotNull(list);
        list.applyCss();
        list.layout();
        assertEquals(1, list.getItems().size());
        var cell = list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                .map(node -> (ListCell<?>) node).filter(item -> item.getIndex() == 0 && item.getItem() != null)
                .findFirst().orElseThrow();
        var label = (Label) cell.lookup(".code-completion-label");
        var detail = (Label) cell.lookup(".code-completion-detail");
        var labelText = (Text) label.lookup(".text");
        var detailText = (Text) detail.lookup(".text");
        assertEquals(expected, labelText.getText());
        assertEquals(fullDetail, detail.getText());
        assertEquals(expected + ", " + fullDetail, cell.getAccessibleText());
        assertEquals(cell.getAccessibleText(), cell.getTooltip().getText());
        if (elided) {
            assertTrue(detailText.getText().startsWith("Worker result"), detailText::getText);
            assertNotEquals(fullDetail, detailText.getText());
        } else {
            assertEquals(fullDetail, detailText.getText());
        }
        var viewport = list.lookup(".clipped-container");
        var visible = viewport.localToScreen(viewport.getClip().getBoundsInParent());
        var labelBounds = labelText.localToScreen(labelText.getBoundsInLocal());
        var detailBounds = detailText.localToScreen(detailText.getBoundsInLocal());
        assertTrue(visible.contains(labelBounds), () -> "Viewport " + visible + " clips label " + labelBounds);
        assertTrue(visible.contains(detailBounds), () -> "Viewport " + visible + " clips detail " + detailBounds);
        var row = cell.localToScreen(cell.getBoundsInLocal());
        assertTrue(row.contains(labelBounds));
        assertTrue(row.contains(detailBounds));
        assertTrue(visible.getHeight() >= list.getFixedCellSize());
        assertFalse(list.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                .map(node -> (ScrollBar) node).anyMatch(bar -> bar.isVisible() && bar.getOrientation() == Orientation.HORIZONTAL));
        System.out.println("Completion " + expected + ": row=" + row + ", viewport=" + visible
                + ", label=" + labelBounds + ", detail=" + detailBounds + ", elided=" + elided);
        return label;
    }

    private static void capturePopupAndOwner(Stage stage, javafx.scene.robot.Robot robot, Supplier<Node> popup, String name)
            throws Exception {
        // Let the OS composite the selection change before taking its screen image.
        Thread.sleep(150);
        fx(() -> {
            var scene = Objects.requireNonNull(popup.get()).getScene();
            var window = scene.getWindow();
            var surface = new Rectangle2D(window.getX(), window.getY(), window.getWidth(), window.getHeight());
            var owner = new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
            var display = Screen.getScreens().stream().map(Screen::getVisualBounds)
                    .filter(bounds -> bounds.contains(surface.getMinX() + 1, surface.getMinY() + 1,
                            surface.getWidth() - 2, surface.getHeight() - 2))
                    .findFirst().orElseThrow(() -> new AssertionError("Popup exceeds visible display " + surface));
            double x = Math.max(display.getMinX(), Math.min(surface.getMinX(), owner.getMinX()));
            double y = Math.max(display.getMinY(), Math.min(surface.getMinY(), owner.getMinY()));
            double width = Math.min(display.getMaxX(), Math.max(surface.getMaxX(), owner.getMaxX())) - x;
            double height = Math.min(display.getMaxY(), Math.max(surface.getMaxY(), owner.getMaxY())) - y;
            var desktop = robot.getScreenCapture(null, x, y, width, height, false);
            // Transparent pixels keep unrelated windows outside both captured surfaces private.
            if (!owner.contains(surface)) {
                var pixels = desktop.getPixelWriter();
                for (int row = 0; row < desktop.getHeight(); row++) {
                    for (int column = 0; column < desktop.getWidth(); column++) {
                        double screenX = x + (column + .5) * width / desktop.getWidth();
                        double screenY = y + (row + .5) * height / desktop.getHeight();
                        if (!owner.contains(screenX, screenY) && !surface.contains(screenX, screenY)) {
                            pixels.setArgb(column, row, 0);
                        }
                    }
                }
            }
            writeCapture(window, name, scene.snapshot(null));
            writeCapture(stage, name + "-desktop", desktop);
            System.out.println("Capture " + name + ": popup=" + surface + ", owner=" + owner + ", display=" + display);
            return null;
        });
    }

    private static void invokeEditorCompletion(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, false, true, false, false));
    }

    private static ListView<?> completionList() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().lookup("#code-completion"))
                .filter(ListView.class::isInstance).map(node -> (ListView<?>) node).findFirst().orElse(null);
    }

    private static boolean isCompletionSelection(int index) {
        var list = completionList();
        return list != null && list.getSelectionModel().getSelectedIndex() == index;
    }

    private static Set<String> completionLabels() {
        var list = completionList();
        if (list == null) return Set.of();
        return list.lookupAll(".code-completion-label").stream().filter(Label.class::isInstance).map(Label.class::cast)
                .map(Label::getText).collect(java.util.stream.Collectors.toSet());
    }

    @Test void codeRefreshesLexicalColorsAndSchedulesSemanticWorkDuringContinuousTyping() throws Exception {
        record Admission(int revision, long at, CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>> result) {}
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Live input", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var target = ref.rootPath().resolve("src/main.pbs");
        var code = "fn main() -> int { return 1 + missing; }\n[Frame] fn frame() -> void {}\n";
        var missing = " + missing";
        var comment = "// new comment ";
        Files.writeString(target, code);
        Files.writeString(target.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var admissions = new LinkedBlockingQueue<Admission>();
        var held = new CopyOnWriteArrayList<Admission>();
        var editTimes = new CopyOnWriteArrayList<Long>();
        var staleClosed = new CountDownLatch(1);
        var admitRealAnalysis = new AtomicBoolean();
        var retainNextAdmission = new AtomicBoolean();
        var baselineRevision = new AtomicInteger(-1);
        var typingFinished = new CompletableFuture<Long>();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference project) { backend.boot(project); }
                @Override public void shutdown(ProjectReference project) { backend.shutdown(project); }
                @Override public void bindEditorDocuments(ProjectReference project,
                        Supplier<List<ProjectDocuments.Document>> documents) {
                    backend.bindEditorDocuments(project, documents);
                }
                @Override public ProjectLanguageService language(ProjectReference project) {
                    var service = backend.language(project);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) {
                            return service.query(request);
                        }
                        @Override public Optional<ViewPresentation> editorLexicalPresentation(
                                ProjectDocuments.Document source, BooleanSupplier cancelled) {
                            assertFalse(Platform.isFxApplicationThread());
                            return service.editorLexicalPresentation(source, cancelled);
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document source, BooleanSupplier cancelled) {
                            if (baselineRevision.compareAndSet(-1, source.revision()) || admitRealAnalysis.get()) {
                                return service.openEditorView(source, cancelled);
                            }
                            var reply = retainNextAdmission.getAndSet(false)
                                    ? new CompletableFuture<Optional<ReadOnlyView>>() {
                                        @Override public boolean cancel(boolean interrupt) { return false; }
                                    }
                                    : new CompletableFuture<Optional<ReadOnlyView>>();
                            var admission = new Admission(source.revision(), System.nanoTime(), reply);
                            held.add(admission);
                            admissions.add(admission);
                            return admission.result();
                        }
                    };
                }
            };
            try (var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                         new ProjectLocalStudioStateStore(mapper), setups, lsp, access,
                         new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                         p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
                 var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
                openCode(h, ref);
                fire(h.stage, "code-show-problems");
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "main.pbs");
                var diagnosticsCurrent = javafx.css.PseudoClass.getPseudoClass("diagnostics-current");
                await(() -> fx(() -> {
                    if (!activeDocumentIs(h.stage, "main.pbs", "Project /")) {
                        return false;
                    }
                    var editor = activeDocumentEditor(h.stage);
                    return editor != null && editor.getPseudoClassStates().contains(diagnosticsCurrent)
                            && ((ToggleButton) h.stage.getScene().lookup("#code-show-problems")).getAccessibleText()
                                    .equals("Problems: 1");
                }));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var commentOffset = code.length() - missing.length();
                var input = fx(() -> {
                    assertTrue((Boolean) editorCall(editor, "isEditable"));
                    var timeline = new javafx.animation.Timeline();
                    int start = code.indexOf(missing);
                    timeline.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(40), event -> {
                        try {
                            if (editTimes.isEmpty()) {
                                replaceEditorText(editor, start, start + missing.length(), "");
                                replaceEditorText(editor, commentOffset, commentOffset, comment);
                                assertFalse(editor.getPseudoClassStates().contains(diagnosticsCurrent));
                                assertTrue(diagnosticsLabel(h.stage).getText().contains("Analyzing"));
                            } else {
                                int end = editorText(editor).length();
                                replaceEditorText(editor, end, end, "x");
                            }
                            assertFalse(codeStylesAt(editor, 0).isEmpty(), "Existing foreground survives text input");
                            editTimes.add(System.nanoTime());
                        } catch (Throwable failure) {
                            timeline.stop();
                            typingFinished.completeExceptionally(failure);
                        }
                    }));
                    timeline.setCycleCount(45);
                    timeline.setOnFinished(event -> typingFinished.complete(System.nanoTime()));
                    timeline.play();
                    return timeline;
                });
                try {
                    var first = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(first, "Input must admit a semantic request");
                    long latestBeforeAdmission = editTimes.stream().filter(time -> time <= first.at())
                            .mapToLong(Long::longValue).max().orElseThrow();
                    assertTrue(first.at() - latestBeforeAdmission < TimeUnit.MILLISECONDS.toNanos(130),
                            "A restarting 160 ms idle debounce never runs this close to an accepted edit");
                    await(() -> fx(() -> !typingFinished.isDone()
                            && !semanticCurrent(editor)
                            && editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                                    && token.getText().startsWith("// new comment ")
                                    && javafx.scene.paint.Color.web("#8b949e").equals(token.getFill()))
                            && diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    assertFalse(first.result().isDone(), "Fresh lexical colors appeared while the semantic request waited");
                    await(() -> editTimes.size() >= 10);
                    var stale = new ProjectLanguageService.ReadOnlyView() {
                        @Override public ProjectLanguageService.ViewPresentation presentation() {
                            return new ProjectLanguageService.ViewPresentation(List.of(), List.of(), true);
                        }
                        @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                            return CompletableFuture.completedFuture(Optional.empty());
                        }
                        @Override public void close() { staleClosed.countDown(); }
                    };
                    boolean delivered = first.result().complete(Optional.of(stale));
                    if (!delivered) {
                        stale.close();
                    }
                    assertTrue(delivered, "Typing supersedes the result without cancelling the in-flight full view");
                    var second = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(second, "Completion must admit another revision while typing continues");
                    assertTrue(second.revision() > first.revision());
                    assertTrue(staleClosed.await(5, TimeUnit.SECONDS));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));
                    var stoppedAt = typingFinished.get(5, TimeUnit.SECONDS);
                    assertTrue(first.at() < stoppedAt && second.at() < stoppedAt);
                    assertEquals(45, editTimes.size());
                    for (int index = 1; index < editTimes.size(); index++) {
                        assertTrue(editTimes.get(index) - editTimes.get(index - 1) < TimeUnit.MILLISECONDS.toNanos(160),
                                "The Timeline must type faster than the previous idle debounce");
                    }
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    admitRealAnalysis.set(true);
                    second.result().complete(Optional.empty());
                    await(() -> fx(() -> editor.getPseudoClassStates().contains(diagnosticsCurrent)
                            && ((ToggleButton) h.stage.getScene().lookup("#code-show-problems")).getAccessibleText()
                                    .equals("Problems: 0")));
                    assertTrue(fx(() -> hasSemanticText(editor)));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    assertEquals(code, Files.readString(target));

                    // Hold an error response from the old binding until the same file has a new tab.
                    admitRealAnalysis.set(false);
                    retainNextAdmission.set(true);
                    fx(() -> {
                        int end = editorText(editor).length();
                        replaceEditorText(editor, end, end, "x");
                        return null;
                    });
                    var retired = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(retired);
                    fx(() -> { closeActiveDocument(h.stage); return null; });
                    answerDocumentClose("discard");
                    await(() -> fx(() -> !activeDocumentIs(h.stage, "main.pbs", "Project /")));
                    openDocumentLeaf(files, "main.pbs");
                    await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /")
                            && activeDocumentEditor(h.stage) != editor));
                    var retiredClosed = new CountDownLatch(1);
                    var position = new ProjectLanguageService.Position(0, 0);
                    var error = new ProjectLanguageService.ViewDiagnostic(position, position,
                            ProjectLanguageService.Severity.ERROR, "retired", "Retired binding");
                    assertTrue(retired.result().complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                        @Override public ProjectLanguageService.ViewPresentation presentation() {
                            return new ProjectLanguageService.ViewPresentation(List.of(), List.of(error), true);
                        }
                        @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position ignored) {
                            return CompletableFuture.completedFuture(Optional.empty());
                        }
                        @Override public void close() { retiredClosed.countDown(); }
                    })));
                    assertTrue(retiredClosed.await(5, TimeUnit.SECONDS));
                    var reopened = admissions.poll(5, TimeUnit.SECONDS);
                    assertNotNull(reopened);
                    assertFalse(reopened.result().isDone());
                    assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
                    await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
                    reopened.result().complete(Optional.empty());
                } finally {
                    fx(() -> { input.stop(); return null; });
                    admitRealAnalysis.set(true);
                    held.forEach(admission -> admission.result().complete(Optional.empty()));
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    @Test void codeKeepsControllerViewportAndPadColorAcrossNativeEdits() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var fixture = GameProjectFixture.sample("beacon-workshop");
        var project = catalog.createProject(new ProjectCreationRequest("Controller rendering", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var source = project.rootPath().resolve("src/control.pbs");
        Files.copy(fixture.resolve("src/game/control.pbs"), source);
        Files.writeString(source.resolveSibling("main.pbs"), "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var original = Files.readString(source);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        var heldReview = new AtomicReference<CompletableFuture<Void>>();
        var lexicalText = new AtomicReference<String>();
        var pendingReviews = new LinkedBlockingQueue<ProjectDocuments.Document>();
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper)) {
            var lsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference ref) { backend.boot(ref); }
                @Override public void shutdown(ProjectReference ref) { backend.shutdown(ref); }
                @Override public void bindEditorDocuments(ProjectReference ref, Supplier<List<ProjectDocuments.Document>> docs) {
                    backend.bindEditorDocuments(ref, docs);
                }
                @Override public ProjectLanguageService language(ProjectReference ref) {
                    var provider = backend.language(ref);
                    return new ProjectLanguageService() {
                        @Override public CompletionStage<Result> query(Request request) {
                            return provider.query(request);
                        }
                        @Override public Optional<ViewPresentation> editorLexicalPresentation(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            var lexical = provider.editorLexicalPresentation(revision, cancelled);
                            lexical.ifPresent(result -> lexicalText.set(revision.text()));
                            return lexical;
                        }
                        @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                                ProjectDocuments.Document revision, BooleanSupplier cancelled) {
                            var hold = heldReview.get();
                            if (hold == null) {
                                return provider.openEditorView(revision, cancelled);
                            }
                            pendingReviews.add(revision);
                            return hold.thenCompose(ignored -> provider.openEditorView(revision, cancelled));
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
                openDocumentLeaf(showFilesForOpening(h), "control.pbs");
                await(() -> fx(() -> activeDocumentIs(h.stage, "control.pbs", "Project /")
                        && hasSemanticText(activeDocumentEditor(h.stage))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                var robot = fx(javafx.scene.robot.Robot::new);
                var semanticPad = javafx.scene.paint.Color.web("#ff8e7a");
                var gray = javafx.scene.paint.Color.web("#d4d4d4");
                int intent = original.indexOf("fn intent");
                int endOfIntent = original.indexOf('\n', intent);
                var indentation = original.substring(original.lastIndexOf('\n', intent) + 1, intent);
                var frames = new ArrayList<ControllerFrame>();
                var samplingFailure = new AtomicReference<Exception>();
                Runnable sample = () -> {
                    try {
                        frames.add(controllerFrame(editor));
                    } catch (Exception failure) {
                        samplingFailure.compareAndSet(null, failure);
                    }
                };
                foreground(h.stage);
                fx(() -> {
                    editor.requestFocus();
                    h.stage.getScene().addPostLayoutPulseListener(sample);
                    return null;
                });
                try {
                    for (String addition : List.of("fn ", ";")) {
                        var hold = new CompletableFuture<Void>();
                        heldReview.set(hold);
                        pendingReviews.clear();
                        boolean function = addition.startsWith("fn");
                        int sameToken = function ? original.indexOf("fn intent") : endOfIntent - 1;
                        var expectedStyle = fx(() -> codeStylesAt(editor, sameToken));
                        assertFalse(expectedStyle.isEmpty());
                        fx(() -> {
                            selectEditorRange(editor, endOfIntent, endOfIntent);
                            frames.clear();
                            Platform.requestNextPulse();
                            return null;
                        });
                        await(() -> fx(() -> !frames.isEmpty() && frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, endOfIntent);
                        var expected = new StringBuilder(original).insert(endOfIntent, "\n" + indentation);
                        int caret = endOfIntent + 1 + indentation.length();
                        typeControllerInput(editor, robot, KeyCode.ENTER, expected.toString());
                        await(() -> expected.toString().equals(lexicalText.get()));
                        int afterEnter = caret;
                        await(() -> fx(() -> frames.getLast().caret() == afterEnter && !frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        for (char key : addition.toCharArray()) {
                            expected.insert(caret++, key);
                            var code = switch (key) {
                                case 'f' -> KeyCode.F;
                                case 'n' -> KeyCode.N;
                                case ' ' -> KeyCode.SPACE;
                                case ';' -> KeyCode.SEMICOLON;
                                default -> throw new AssertionError(key);
                            };
                            typeControllerInput(editor, robot, code, expected.toString());
                            int position = caret;
                            await(() -> fx(() -> frames.getLast().caret() == position && !frames.getLast().semantic()));
                            assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        }
                        assertNotNull(pendingReviews.poll(10, TimeUnit.SECONDS));
                        await(() -> expected.toString().equals(lexicalText.get()) && fx(() -> !semanticCurrent(editor)
                                && codeStylesAt(editor, afterEnter).equals(expectedStyle)));
                        var heldPhase = function ? "fn-space" : "enter-semicolon";
                        capture(h.stage, "beacon-controller-" + heldPhase + "-lexical");
                        assertFalse(fx(() -> semanticCurrent(editor)));
                        assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                        heldReview.set(null);
                        hold.complete(null);
                        await(() -> fx(() -> semanticCurrent(editor) && frames.getLast().semantic()));
                        assertControllerFrame(fx(() -> frames.getLast()), semanticPad, caret);
                        assertNull(samplingFailure.get());
                        var evidence = fx(() -> List.copyOf(frames));
                        assertTrue(evidence.stream().anyMatch(frame -> !frame.semantic()));
                        assertTrue(evidence.stream().allMatch(frame -> frame.firstLine() == 0
                                && Math.abs(frame.scrollY()) < .5 && frame.padPaints().equals(Set.of(semanticPad))),
                                evidence::toString);
                        System.out.println("Controller " + heldPhase + " natural pulse samples: "
                                + evidence.stream().distinct().toList());
                        restoreControllerText(editor, original);
                    }

                    // A surrogate pair shifts all following UTF-16 offsets. Turning one use into a comment
                    // then removes it from the exact lexical token map while other Pad uses retain their roles.
                    var hold = new CompletableFuture<Void>();
                    heldReview.set(hold);
                    var prefix = "// 🧭\n";
                    int firstUse = original.indexOf("if Pad.down");
                    var commented = prefix + original.substring(0, firstUse) + "//" + original.substring(firstUse);
                    fx(() -> {
                        replaceEditorText(editor, 0, 0, prefix);
                        replaceEditorText(editor, prefix.length() + firstUse, prefix.length() + firstUse, "//");
                        return null;
                    });
                    await(() -> commented.equals(lexicalText.get()) && fx(() -> hasControllerComment(editor)));
                    assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                    int quotedPad = commented.indexOf("Pad.down(Button.Left)");
                    var quoted = commented.substring(0, quotedPad) + "\"Pad\"" + commented.substring(quotedPad + 3);
                    fx(() -> {
                        replaceEditorText(editor, quotedPad + 3, quotedPad + 3, "\"");
                        replaceEditorText(editor, quotedPad, quotedPad, "\"");
                        return null;
                    });
                    var stringPaint = javafx.scene.paint.Color.web("#d8b86a");
                    await(() -> quoted.equals(lexicalText.get()) && fx(() -> editor.lookupAll(".paragraph-text .text").stream()
                            .anyMatch(node -> node instanceof Text token && token.getText().equals("\"Pad\"")
                                    && stringPaint.equals(token.getFill()))));
                    assertEquals(Set.of(semanticPad), fx(() -> controllerPadPaints(editor)));
                    heldReview.set(null);
                    hold.complete(null);
                    await(() -> fx(() -> semanticCurrent(editor)));
                    restoreControllerText(editor, original);

                    // A current semantic result can change a surviving token's role when its import is removed.
                    var withoutImport = original.substring(original.indexOf('\n') + 1);
                    fx(() -> {
                        replaceEditorText(editor, 0, original.length() - withoutImport.length(), "");
                        return null;
                    });
                    await(() -> fx(() -> semanticCurrent(editor) && controllerPadPaints(editor).equals(Set.of(gray))));
                    restoreControllerText(editor, original);

                    // Caret following still brings offscreen native input into view.
                    fx(() -> {
                        selectEditorRange(editor, original.length(), original.length());
                        return null;
                    });
                    typeControllerInput(editor, robot, KeyCode.SPACE, original + " ");
                    await(() -> fx(() -> (Integer) editorCall(editor, "firstVisibleParToAllParIndex") > 0
                            && Objects.equals(editorCall(editor, "getCurrentParagraph"),
                                    editorCall(editor, "lastVisibleParToAllParIndex"))));
                    assertEquals(original, Files.readString(source));
                } finally {
                    var held = heldReview.getAndSet(null);
                    if (held != null) {
                        held.complete(null);
                    }
                    fx(() -> {
                        h.stage.getScene().removePostLayoutPulseListener(sample);
                        return null;
                    });
                    discardDocumentsForTeardown(h);
                }
            }
        }
    }

    private record ControllerFrame(int firstLine, double scrollY, int caret, int anchor, boolean semantic,
                                   Set<javafx.scene.paint.Paint> padPaints) {}

    private static ControllerFrame controllerFrame(Node editor) throws Exception {
        return new ControllerFrame((Integer) editorCall(editor, "firstVisibleParToAllParIndex"), editorScrollY(editor),
                (Integer) editorCall(editor, "getCaretPosition"), (Integer) editorCall(editor, "getAnchor"),
                semanticCurrent(editor), controllerPadPaints(editor));
    }

    private static void assertControllerFrame(ControllerFrame frame, javafx.scene.paint.Paint expected, int caret) {
        assertEquals(0, frame.firstLine(), frame.toString());
        assertEquals(0, frame.scrollY(), .5, frame.toString());
        assertEquals(caret, frame.caret(), frame.toString());
        assertEquals(caret, frame.anchor(), frame.toString());
        assertEquals(Set.of(expected), frame.padPaints(), frame.toString());
    }

    private static Set<javafx.scene.paint.Paint> controllerPadPaints(Node editor) {
        var colors = new HashSet<javafx.scene.paint.Paint>();
        for (var node : editor.lookupAll(".paragraph-text .text")) {
            if (node instanceof Text token && token.getText().equals("Pad")
                    && token.getParent().getChildrenUnmodifiable().stream().anyMatch(sibling ->
                            sibling instanceof Text text && (text.getText().equals("down") || text.getText().equals("pressed")))) {
                colors.add(token.getFill());
            }
        }
        return colors;
    }

    private static boolean hasControllerComment(Node editor) {
        var color = javafx.scene.paint.Color.web("#8b949e");
        return editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                && token.getText().startsWith("//if Pad.down(") && color.equals(token.getFill()));
    }

    private static void typeControllerInput(Node editor, javafx.scene.robot.Robot robot, KeyCode key, String expected)
            throws Exception {
        fx(() -> {
            assertSame(editor, editor.getScene().getFocusOwner());
            robot.keyType(key);
            return null;
        });
        await(() -> fx(() -> editorText(editor).equals(expected)));
    }

    private static void restoreControllerText(Node editor, String original) throws Exception {
        fx(() -> {
            replaceEditorText(editor, 0, editorText(editor).length(), original);
            editor.getClass().getMethod("showParagraphAtTop", int.class).invoke(editor, 0);
            return null;
        });
        await(() -> fx(() -> semanticCurrent(editor)
                && controllerPadPaints(editor).equals(Set.of(javafx.scene.paint.Color.web("#ff8e7a")))));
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

    private static CompletableFuture<List<String>> firstTabStyles(Stage stage, String name, int offset)
            throws Exception {
        var styles = new CompletableFuture<List<String>>();
        fx(() -> {
            var tabs = openDocumentTabs(stage).getTabs();
            tabs.addListener(new javafx.collections.ListChangeListener<Tab>() {
                @Override public void onChanged(Change<? extends Tab> change) {
                    while (change.next()) {
                        for (var tab : change.getAddedSubList()) {
                            if (name.equals(tab.getText())) {
                                try {
                                    var editor = tab.getContent().lookup(".code-editor");
                                    styles.complete(codeStylesAt(editor, offset));
                                } catch (Exception failure) {
                                    styles.completeExceptionally(failure);
                                }
                                tabs.removeListener(this);
                                return;
                            }
                        }
                    }
                }
            });
            return null;
        });
        return styles;
    }

    private static List<String> codeStylesAt(Node editor, int offset) throws Exception {
        var styles = (Collection<?>) editor.getClass().getMethod("getStyleOfChar", int.class).invoke(editor, offset);
        return styles.stream().map(String.class::cast).toList();
    }

    private static double headerX(Node header) {
        return header.localToScene(header.getBoundsInLocal()).getMinX();
    }

    private static double editorParagraphTop(Node editor, int paragraph) throws Exception {
        var gutter = (Node) editor.getClass().getMethod("getParagraphGraphic", int.class).invoke(editor, paragraph);
        return editor.sceneToLocal(gutter.localToScene(0, 0)).getY();
    }

    private static void writeInspectorProbes(Path root) throws Exception {
        var lights = Files.createDirectories(root.resolve("src/lights"));
        Files.writeString(lights.resolve("main.pbs"), """
                [Behaviour(name="BlinkLight")]
                rom BlinkLightDef {
                    [Field(name="halfPeriodTicks")]
                    [Range(min=1, max=60)]
                    [Stepper]
                    [Tip(code="blink.tip", text="Time between changes")]
                    [Label(code="blink.ticks", text="Ticks per change")]
                    halfPeriod: int = 30;
                }
                """);
        var menu = Files.createDirectories(root.resolve("src/menu"));
        Files.writeString(menu.resolve("main.pbs"), "[Behaviour(name=\"TitleMenu\")] rom TitleMenuDef {}");
    }

    private static ProjectReference copyPongForConsultation(ProjectCatalogService catalog) throws Exception {
        var sample = GameProjectFixture.sample("pong");
        var copy = catalog.projectsRoot().resolve("pong");
        GameProjectFixture.copy(sample, copy);
        return catalog.openProject(copy);
    }

    @Test void codeRestoresDiagnosticsWhenAuthoredDataSourceHasSyntaxErrors() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var created = catalog.createProject(new ProjectCreationRequest("Data syntax", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var project = catalog.openProject(created.rootPath().toRealPath());
        var root = project.rootPath();
        Files.createDirectories(root.resolve("src/enemy"));
        var path = project.rootPath().resolve("src/enemy/main.pbs");
        Files.writeString(path, """
                [Data] rom EnemyDef { hp: int = 8; }
                declare struct EnemyBehaviour() {
                    fn tick() {
                        let numbers = new list<int>();
                        numbers.add(1);
                        numbers.
                        for i: int from 0 until 4 { }
                        let fields = new array<str>(2);
                        fields[0] = "value";
                    }
                }
                """);
        Files.writeString(path.resolveSibling("mod.barrel"), "pub rom EnemyDef;\npub struct EnemyBehaviour;\n");
        Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.createDirectories(root.resolve("assets/data/enemy"));
        Files.writeString(root.resolve("assets/.prometeu/index.json"), """
                {"schema_version":1,"next_asset_id":2,"assets":[{"asset_id":1,"root":"data/enemy","included_in_build":true}]}
                """);
        Files.writeString(root.resolve("assets/data/enemy/asset.json"), """
                {"schema_version":1,"type":"rom","name":"enemy","model":"EnemyDef","authoring":{"hp":8}}
                """);
        var reference = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, path.toString());
        states.save(project, states.load(project).withCodeDocumentsState(new CodeDocumentsState(List.of(reference), reference)));
        var access = new ProjectAccessRegistry();
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {}); var operations = Executors.newSingleThreadExecutor()) {
            var configuration = new StudioApplicationConfiguration();
            var layouts = configuration.glyphBankLayoutSource(packer.workspaceService(), mapper);
            var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper, layouts);
            try (var language = new p.studio.app.lsp.InProcessLanguageWorkspace(layouts, null, catalog, knowledge, mapper);
                 var sessions = configuration.projectSessionFactory(states, setups, language, access,
                         new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                         p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
                 var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
                openCode(h, project);
                await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "src/enemy/main.pbs")));
                fire(h.stage, "code-show-problems");
                await(() -> fx(() -> semanticCurrent(activeDocumentEditor(h.stage))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                assertFalse(fx(() -> codeStylesAt(editor, 0)).isEmpty());
                assertFalse(fx(() -> ((ListView<?>) h.stage.getScene().lookup("#code-problems-list")).getItems().isEmpty()));
            }
        }
    }

    @Test void codeRestoresWorkshopSemanticColorsAfterTheSavedTabsSettle() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = catalog.projectsRoot().resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var project = catalog.openProject(root.toRealPath());
        var files = List.of("workshop.pbs", "motion.pbs", "mod.barrel", "main.pbs");
        var paths = files.stream().map(name -> "src/game/" + name).toList();
        var references = paths.stream().map(path -> new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION,
                project.rootPath().resolve(path).toString())).toList();
        var saved = new CodeDocumentsState(references, references.getFirst());
        var original = Files.readString(root.resolve(paths.getFirst()));
        var access = new ProjectAccessRegistry();
        var reader = new p.studio.app.compiler.CompilerProjectSourceReader(project);
        for (var reference : references) {
            assertInstanceOf(ProjectSourceReader.Snapshot.class,
                    reader.read(new ProjectSourceReader.SolutionSource(reference.value()), () -> false), reference.value());
        }
        var holdNextMain = new AtomicReference<HeldSourceRead>();
        var heldReader = new ProjectSourceReader() {
            @Override public Result read(Request request, BooleanSupplier cancelled) {
                return reader.read(request, cancelled);
            }

            @Override public Prepared readPrepared(Request request, BooleanSupplier cancelled) {
                var prepared = reader.readPrepared(request, cancelled);
                if (request.equals(new SolutionSource(references.getLast().value()))) {
                    var hold = holdNextMain.getAndSet(null);
                    if (hold != null) {
                        hold.cancelled.set(cancelled);
                        hold.started.countDown();
                        try {
                            assertTrue(hold.release.await(10, TimeUnit.SECONDS), "Release the held Workshop source read");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(interrupted);
                        }
                    }
                }
                return prepared;
            }
        };
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {});
             var operations = Executors.newSingleThreadExecutor()) {
            var configuration = new StudioApplicationConfiguration();
            var layouts = configuration.glyphBankLayoutSource(packer.workspaceService(), mapper);
            var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper, layouts);
            try (var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(layouts, null, catalog, knowledge, mapper)) {
                var language = new WorkshopRestoreLanguage(backend);
                try (var sessions = new DefaultProjectSessionFactory(states, setups, language, access,
                        new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                        p.studio.api.automation.AgentIntegrationPreparation.unavailable(),
                        ref -> Optional.of(new CompilerProjectSolution(ref)),
                        ref -> Optional.of(new CompilerProjectBundledSources(ref)), ref -> Optional.of(heldReader));
                     var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions,
                             Executors.newSingleThreadExecutor())) {
                    var scene = h.stage.getScene();
                    var frames = new ArrayList<WorkshopFrame>();
                    Runnable sample = () -> {
                        if (activeDocumentIs(h.stage, "workshop.pbs", "src/game/workshop.pbs")) {
                            var frame = workshopFrame(h.stage);
                            if (frame != null) {
                                frames.add(frame);
                            }
                        }
                    };
                    fx(() -> { scene.addPostLayoutPulseListener(sample); return null; });
                    try {
                        openCode(h, project);
                        var tree = showFilesForOpening(h);
                        var manual = language.holdWorkshopView();
                        try {
                            openDocumentLeaf(tree, "workshop.pbs");
                            manual.ready.get(10, TimeUnit.SECONDS);
                            awaitPreparingWorkshop(h, frames);
                            captureNaturalScene(h.stage, "first-paint-workshop-manual-preparing");
                        } finally {
                            manual.release.complete(null);
                        }
                        awaitWorkshopFirstFrame(frames, "manual open");
                        awaitWorkshopSemanticColors(h, List.of(files.getFirst()), original);
                        assertEquals(List.of(Set.of(paths.getFirst())), language.workshopRequests);
                        capture(h.stage, "first-paint-workshop-manual-ready");
                        closeProject(h);

                        states.save(project, states.load(project).withCodeDocumentsState(saved));
                        language.workshopRequests.clear();
                        fx(() -> { frames.clear(); return null; });
                        var heldMain = new HeldSourceRead();
                        var restore = language.holdWorkshopView();
                        holdNextMain.set(heldMain);
                        try {
                            openCode(h, project);
                            heldMain.awaitStart();
                            awaitPreparingWorkshop(h, frames);
                            // The serial coordinator has already dispatched any request queued by Workshop's activation.
                            assertTrue(language.workshopRequests.isEmpty(), "Editable semantic requests must wait for main.pbs");
                            heldMain.release.countDown();
                            restore.ready.get(10, TimeUnit.SECONDS);
                            awaitPreparingWorkshop(h, frames);
                            captureNaturalScene(h.stage, "first-paint-workshop-restore-preparing");
                        } finally {
                            heldMain.release.countDown();
                            restore.release.complete(null);
                        }
                        awaitWorkshopFirstFrame(frames, "saved tab restore");
                        awaitWorkshopSemanticColors(h, files, original);
                        assertEquals(List.of(Set.copyOf(paths)), language.workshopRequests);
                        capture(h.stage, "first-paint-workshop-restore-ready");
                        closeProject(h);
                        assertEquals(saved, states.load(project).codeDocumentsState());
                    } finally {
                        fx(() -> { scene.removePostLayoutPulseListener(sample); return null; });
                    }

                    language.workshopRequests.clear();
                    var cancelledMain = new HeldSourceRead();
                    holdNextMain.set(cancelledMain);
                    try {
                        openCode(h, project);
                        cancelledMain.awaitStart();
                        fx(() -> { h.window.requestCloseProject(); return null; });
                        await(() -> cancelledMain.cancelled.get().getAsBoolean());
                    } finally {
                        cancelledMain.release.countDown();
                    }
                    await(() -> fx(() -> h.window.projectSession() == null && h.window.launcherStage().isShowing()));
                    assertTrue(language.workshopRequests.isEmpty(), "Closing the project must not start old presentation work");

                    var missing = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION,
                            project.rootPath().resolve("src/missing.pbs").toString());
                    var withMissing = new ArrayList<>(references);
                    withMissing.add(missing);
                    states.save(project, states.load(project).withCodeDocumentsState(
                            new CodeDocumentsState(withMissing, saved.active())));
                    openCode(h, project);
                    awaitWorkshopSemanticColors(h, files, original);
                    assertEquals(List.of(Set.copyOf(paths)), language.workshopRequests);
                    assertEquals(original, Files.readString(root.resolve(paths.getFirst())));
                }
            }
        }
    }

    private record WorkshopFrame(Bounds bounds, boolean preparing, boolean codeVisible, boolean semantic,
                                 boolean importedType, boolean factory) {}

    private static void assertEditorParagraphLayout(Node editor) {
        var paragraphs = editor.lookupAll(".paragraph-text").stream()
                .filter(javafx.scene.text.TextFlow.class::isInstance)
                .map(javafx.scene.text.TextFlow.class::cast)
                .filter(StudioProjectsDesktopTest::visibleInWindow).toList();
        assertFalse(paragraphs.isEmpty());
        for (var paragraph : paragraphs) {
            assertTrue(paragraph.getWidth() + 1 >= paragraph.prefWidth(-1),
                    () -> "Paragraph unexpectedly wrapped: width=" + paragraph.getWidth()
                            + ", preferred=" + paragraph.prefWidth(-1));
            assertTrue(paragraph.getBoundsInParent().getMaxY() <= paragraph.getParent().getLayoutBounds().getMaxY() + 2,
                    () -> "Paragraph overflows its line: " + paragraph.getBoundsInParent());
        }
    }

    private static WorkshopFrame workshopFrame(Stage stage) {
        var tab = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
        var content = tab.getContent();
        if (!visibleInWindow(content)) {
            return null;
        }
        var editor = activeDocumentEditor(stage);
        var codeBounds = editor.localToScene(editor.getLayoutBounds());
        var glyphs = editor.lookupAll(".paragraph-text .text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast).filter(token -> !token.getText().isBlank() && visibleInWindow(token))
                .filter(token -> codeBounds.intersects(token.localToScene(token.getBoundsInLocal()))).toList();
        return new WorkshopFrame(content.localToScene(content.getLayoutBounds()),
                visibleInWindow(content.lookup("#code-document-preparation")), !glyphs.isEmpty(), semanticCurrent(editor),
                glyphsHavePaint(glyphs, "AnimationError", Color.web("#ff7b72")),
                glyphsHavePaint(glyphs, "create_robot", Color.web("#7ee787")));
    }

    private static boolean glyphsHavePaint(List<Text> glyphs, String text, Color fill) {
        var matches = glyphs.stream().filter(token -> token.getText().equals(text)).toList();
        return !matches.isEmpty() && matches.stream().allMatch(token -> fill.equals(token.getFill()));
    }

    private static boolean visibleInWindow(Node node) {
        if (node == null || node.getScene() == null || node.getScene().getWindow() == null
                || !node.getScene().getWindow().isShowing() || node.getBoundsInLocal().isEmpty()) {
            return false;
        }
        var bounds = node.localToScene(node.getBoundsInLocal());
        for (Node ancestor = node; ancestor != null; ancestor = ancestor.getParent()) {
            if (!ancestor.isVisible() || ancestor.getOpacity() <= 0) {
                return false;
            }
            var clip = ancestor.getClip();
            if (clip != null && !bounds.intersects(ancestor.localToScene(clip.getBoundsInParent()))) {
                return false;
            }
        }
        return true;
    }

    private static void awaitPreparingWorkshop(Harness h, List<WorkshopFrame> frames) throws Exception {
        int previous = fx(() -> {
            Platform.requestNextPulse();
            return frames.size();
        });
        await(() -> fx(() -> frames.size() > previous && frames.getLast().preparing()));
        fx(() -> {
            assertTrue(frames.stream().noneMatch(WorkshopFrame::codeVisible), frames::toString);
            var editor = activeDocumentEditor(h.stage);
            assertFalse(visibleInWindow(editor));
            assertTrue(editor.isDisabled());
            assertFalse((Boolean) editorCall(editor, "isEditable"));
            editor.requestFocus();
            assertFalse(editor.isFocused(), "Preparation must keep the hidden editor out of the focus chain");
            return null;
        });
    }

    private static void awaitWorkshopFirstFrame(List<WorkshopFrame> frames, String opening) throws Exception {
        await(() -> fx(() -> frames.stream().anyMatch(WorkshopFrame::codeVisible)));
        var observed = fx(() -> List.copyOf(frames));
        var firstPaint = observed.stream().filter(WorkshopFrame::codeVisible).findFirst().orElseThrow();
        assertTrue(firstPaint.semantic() && firstPaint.importedType() && firstPaint.factory() && !firstPaint.preparing(),
                () -> "First visible glyphs must have exact semantic colors on " + opening + ": "
                        + observed.stream().distinct().toList());
        var prior = observed.subList(0, observed.indexOf(firstPaint)).stream()
                .filter(WorkshopFrame::preparing).reduce((before, after) -> after).orElseThrow();
        assertEquals(prior.bounds(), firstPaint.bounds(), "Preparation and the editor must occupy the same geometry");
        System.out.println("Workshop " + opening + " natural presentation pulses (" + observed.size() + "): "
                + observed.stream().distinct().toList());
    }

    private static void captureNaturalScene(Stage stage, String name) throws Exception {
        Thread.sleep(120);
        fx(() -> {
            var scene = stage.getScene();
            var screen = scene.getRoot().localToScreen(0, 0);
            var image = new javafx.scene.robot.Robot().getScreenCapture(null, screen.getX(), screen.getY(),
                    scene.getWidth(), scene.getHeight(), true);
            writeCapture(stage, name, image);
            return null;
        });
    }

    private static void awaitWorkshopSemanticColors(Harness h, List<String> files, String original) throws Exception {
        await(() -> fx(() -> activeDocumentIs(h.stage, "workshop.pbs", "src/game/workshop.pbs")
                && semanticCurrent(activeDocumentEditor(h.stage))));
        fx(() -> {
            var editor = activeDocumentEditor(h.stage);
            h.stage.getScene().getRoot().applyCss();
            h.stage.getScene().getRoot().layout();
            assertTokenPaint(editor, "AnimationError", "#ff7b72");
            assertTokenPaint(editor, "create_robot", "#7ee787");
            assertEquals(files, openDocumentTabs(h.stage).getTabs().stream().map(Tab::getText).toList());
            assertEquals(original, editorText(editor));
            assertEquals(0, editorCall(editor, "getCaretPosition"));
            assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
            assertEquals("Problems: 0", h.stage.getScene().lookup("#code-show-problems").getAccessibleText());
            return null;
        });
    }

    private static final class WorkshopRestoreLanguage implements LspLifecyclePort {
        private final LspLifecyclePort backend;
        private final AtomicReference<HeldWorkshopView> nextView = new AtomicReference<>();
        private volatile Supplier<List<ProjectDocuments.Document>> editors;
        final List<Set<String>> workshopRequests = new CopyOnWriteArrayList<>();

        WorkshopRestoreLanguage(LspLifecyclePort backend) {
            this.backend = backend;
        }

        HeldWorkshopView holdWorkshopView() {
            var held = new HeldWorkshopView();
            assertTrue(nextView.compareAndSet(null, held));
            return held;
        }

        @Override public void boot(ProjectReference project) { backend.boot(project); }

        @Override public void shutdown(ProjectReference project) { backend.shutdown(project); }

        @Override public void bindEditorDocuments(ProjectReference project, Supplier<List<ProjectDocuments.Document>> documents) {
            editors = documents;
            backend.bindEditorDocuments(project, documents);
        }

        @Override public ProjectLanguageService language(ProjectReference project) {
            var language = backend.language(project);
            var liveEditors = editors;
            return new ProjectLanguageService() {
                @Override public CompletionStage<Result> query(Request request) {
                    return language.query(request);
                }

                @Override public Optional<ViewPresentation> editorLexicalPresentation(ProjectDocuments.Document document,
                        BooleanSupplier cancelled) {
                    return language.editorLexicalPresentation(document, cancelled);
                }

                @Override public CompletionStage<Optional<ReadOnlyView>> openEditorView(ProjectDocuments.Document document,
                        BooleanSupplier cancelled) {
                    HeldWorkshopView held = null;
                    if (document.path().equals("src/game/workshop.pbs")) {
                        workshopRequests.add(liveEditors.get().stream().map(ProjectDocuments.Document::path)
                                .collect(java.util.stream.Collectors.toUnmodifiableSet()));
                        held = nextView.getAndSet(null);
                    }
                    var actual = language.openEditorView(document, cancelled);
                    return held == null ? actual : held.delay(actual);
                }
            };
        }
    }

    private static final class HeldWorkshopView {
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();

        CompletionStage<Optional<ProjectLanguageService.ReadOnlyView>> delay(
                CompletionStage<Optional<ProjectLanguageService.ReadOnlyView>> actual) {
            var result = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
            actual.whenComplete((view, failure) -> {
                if (failure != null) {
                    ready.completeExceptionally(failure);
                    result.completeExceptionally(failure);
                    return;
                }
                if (view.isEmpty()) {
                    ready.completeExceptionally(new AssertionError("Expected the real Workshop semantic view"));
                } else {
                    ready.complete(null);
                }
                release.thenRun(() -> {
                    if (!result.complete(view)) {
                        view.ifPresent(ProjectLanguageService.ReadOnlyView::close);
                    }
                });
            });
            return result;
        }
    }

    @Test void codeShowsProgressWhileReadOnlyHighlightingWaits() throws Exception {
        var reader = new ControlledSourceReader();
        reader.languageId = "fixture-language";
        var requested = new CountDownLatch(1);
        var response = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request);
            }

            @Override public CompletionStage<Optional<ReadOnlyView>> openView(ProjectSourceReader.Request request,
                    ProjectSourceReader.Snapshot snapshot, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                requested.countDown();
                return response;
            }
        };
        try (var fixture = sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan, language)) {
            var h = fixture.harness();
            try {
                openCode(h, fixture.first());
                foreground(h.stage);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "queue-00.txt");
                assertTrue(requested.await(10, TimeUnit.SECONDS));
                await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")
                        && visibleInWindow(h.stage.getScene().lookup("#code-document-preparation"))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    var scene = h.stage.getScene();
                    var preparation = scene.lookup("#code-document-preparation");
                    assertSame(preparation, scene.getFocusOwner());
                    assertFalse(visibleInWindow(editor));
                    assertTrue(editor.isDisabled());
                    var progress = (ProgressIndicator) preparation.lookup("#code-document-preparation-progress");
                    assertTrue(visibleInWindow(progress) && progress.isIndeterminate());
                    return null;
                });
                captureNaturalScene(h.stage, "highlight-spinner-consultation-pending");
                captureNaturalScene(h.stage, "highlight-spinner-consultation-pending-next");
                response.complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                    @Override public ProjectLanguageService.ViewPresentation presentation() {
                        return new ProjectLanguageService.ViewPresentation(List.of(new ProjectLanguageService.StyledSpan(
                                new ProjectLanguageService.Position(0, 0), new ProjectLanguageService.Position(0, 5),
                                new ProjectLanguageService.TokenStyle("#7ee787", false, false, false))), List.of(), true);
                    }
                    @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                        return CompletableFuture.completedFuture(Optional.empty());
                    }
                    @Override public void close() {}
                }));
                await(() -> fx(() -> visibleInWindow(editor) && semanticCurrent(editor)
                        && hasTokenPaint(editor, "first", "#7ee787")));
                fx(() -> {
                    var scene = h.stage.getScene();
                    assertSame(editor, scene.getFocusOwner());
                    assertFalse(visibleInWindow(scene.lookup("#code-document-preparation-progress")));
                    assertFalse(editor.isDisabled());
                    assertFalse((Boolean) editorCall(editor, "isEditable"));
                    assertEquals("first version\n", editorText(editor));
                    assertEquals(0, editorCall(editor, "getCaretPosition"));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    assertFalse(((Label) scene.lookup("#code-document-access")).getText().contains("Basic highlighting"));
                    return null;
                });
                capture(h.stage, "highlight-spinner-consultation-ready");
            } finally {
                response.complete(Optional.empty());
            }
        }
    }

    @Test void codeConsultationShowsOfficialInputWithoutReservedDeclarationProblems() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = copyPongForConsultation(catalog);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            filterDocumentTree(deps, "SDK/input");
            selectDocumentLeafInFilteredTree(deps, "main.pbs");
            fx(() -> { enterSource(deps); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("SDK / input/main.pbs")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            fire(h.stage, "code-show-problems");
            await(() -> fx(() -> h.stage.getScene().lookup("#code-problems-list") instanceof ListView<?>));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("No problems reported.")));
            assertEquals("Problems: 0", fx(() -> h.stage.getScene().lookup("#code-show-problems").getAccessibleText()));
            capture(h.stage, "code-sdk-input-problems");
        }
    }

    @Test void codeConsultationColorsImportedInstalledSourcesInPong() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = copyPongForConsultation(catalog);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            fire(h.stage, "code-show-problems");
            var files = showFilesForOpening(h);
            filterDocumentTree(files, "src/game/court.pbs");
            selectDocumentLeafInFilteredTree(files, "court.pbs");
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/game/court.pbs")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            fx(() -> {
                var stage = h.stage;
                assertEquals("Problems: 0", stage.getScene().lookup("#code-show-problems").getAccessibleText());
                var list = (ListView<?>) stage.getScene().lookup("#code-problems-list");
                assertTrue(list.getItems().isEmpty(), () -> list.getItems().toString());
                return null;
            });
            assertEquals("No problems reported.", fx(() -> diagnosticsLabel(h.stage).getText()));
            capture(h.stage, "code-pbs-theme-pong-dark");
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            var flow = fx(() -> activeDocumentEditor(h.stage));
            preparePaletteSelection(flow, 0, 6);
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                assertSame(flow, editor);
                assertEditorPalette(editor, "#302a3b", "#e6dbed", "#5f536a");
                assertTokenPaint(editor, "import", "#155c9e");
                assertTokenPaint(editor, "gfx", "#226081");
                assertTrue(semanticPaints(editor).contains(javafx.scene.paint.Color.web("#543b7e")),
                        "An attribute argument has its authored light role");
                assertEquals(PresentationSettings.defaults(Locale.ENGLISH).editorTypeface().family(), renderedCodeFamily(h.stage, editor));
                return null;
            });
            capture(h.stage, "code-pbs-theme-pong-light");
            changeFilesAppearance(h, Theme.DARK, 1);
            fire(h.stage, "code-show-problems");

            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            for (var member : List.of("SDK/gfx", "Core/color")) {
                if (member.startsWith("Core")) {
                    changeFilesAppearance(h, Theme.LIGHT, 1.25);
                }
                for (String file : List.of("main.pbs", "mod.barrel")) {
                    filterDocumentTree(deps, member);
                    selectDocumentLeafInFilteredTree(deps, file);
                    var initial = firstTabStyles(h.stage, file, 0);
                    fx(() -> { enterSource(deps); return null; });
                    assertTrue(initial.get(10, TimeUnit.SECONDS).stream().anyMatch(style -> style.startsWith("code-token-")));
                    var path = member.replace("/", " / ") + "/" + file;
                    await(() -> fx(() -> documentLocation(h.stage).equals(path)
                            && semanticPaints(activeDocumentEditor(h.stage)).size() > 1));
                    fx(() -> {
                        var editor = activeDocumentEditor(h.stage);
                        assertFalse((Boolean) editorCall(editor, "isEditable"));
                        assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                        assertNull(h.stage.getScene().lookup("#code-language-diagnostics"));
                        return null;
                    });
                    if (file.equals("main.pbs")) {
                        capture(h.stage, member.startsWith("SDK")
                                ? "code-pbs-theme-sdk-dark" : "code-pbs-theme-core-light");
                    }
                }
            }
        }
    }

    @Test void codeConsultationReleasesSupersededViewAndSuppressesLateHover() throws Exception {
        var reader = new ControlledSourceReader();
        reader.languageId = "fixture-language";
        var firstResponse = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
        var hoverResponse = new CompletableFuture<Optional<String>>();
        var admissions = new LinkedBlockingQueue<BooleanSupplier>();
        var hoverRequests = new LinkedBlockingQueue<ProjectLanguageService.Position>();
        var retired = new CountDownLatch(1);
        var activeClosed = new CountDownLatch(1);
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request);
            }

            @Override public CompletionStage<Optional<ReadOnlyView>> openView(ProjectSourceReader.Request request,
                    ProjectSourceReader.Snapshot source, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                admissions.add(cancelled);
                return switch (source.path()) {
                    case "queue-00.txt" -> firstResponse;
                    case "queue-01.txt" -> CompletableFuture.completedFuture(Optional.of(new ReadOnlyView() {
                        @Override public ViewPresentation presentation() {
                            var same = new TokenStyle("#8b949e", false, false, false);
                            return new ViewPresentation(List.of(
                                    new StyledSpan(new Position(0, 0), new Position(0, 2), same, "first"),
                                    new StyledSpan(new Position(0, 2), new Position(0, 4), same, "second")),
                                    List.of(), true, List.of(
                                            new ViewTheme("dark", ThemeTone.DARK,
                                                    new EditorPalette("#d9e2ec", "#2f3f5b", "#6b7f99"),
                                                    Map.of("first", same, "second", same)),
                                            new ViewTheme("light", ThemeTone.LIGHT,
                                                    new EditorPalette("#302a3b", "#e6dbed", "#5f536a"),
                                                    Map.of("first", new TokenStyle("#155c9e", false, false, false),
                                                            "second", new TokenStyle("#754a21", false, false, false)))),
                                    "dark");
                        }
                        @Override public CompletionStage<Optional<String>> hover(Position position) {
                            assertFalse(Platform.isFxApplicationThread());
                            hoverRequests.add(position);
                            return hoverResponse;
                        }
                        @Override public void close() { activeClosed.countDown(); }
                    }));
                    default -> CompletableFuture.completedFuture(Optional.empty());
                };
            }
        };
        try (var fixture = sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan, language)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            fire(h.stage, "code-show-problems");
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            var old = admissions.poll(10, TimeUnit.SECONDS);
            assertNotNull(old);
            assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
            openDocumentLeaf(files, "queue-01.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-01.txt", "Consultation")));
            assertTrue(old.getAsBoolean());
            assertTrue(admissions.isEmpty(), "Only one language open can be outstanding");
            firstResponse.complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                @Override public ProjectLanguageService.ViewPresentation presentation() {
                    throw new AssertionError("A retired view must not paint");
                }
                @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                    throw new AssertionError(position);
                }
                @Override public void close() { retired.countDown(); }
            }));
            assertTrue(retired.await(10, TimeUnit.SECONDS));
            assertNotNull(admissions.poll(10, TimeUnit.SECONDS));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("No problems reported.")));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fx(() -> {
                selectEditorRange(editor, 0, 2);
                assertEditorPalette(editor, "#d9e2ec", "#2f3f5b", "#6b7f99");
                assertTokenPaint(editor, "qu", "#8b949e");
                assertTokenPaint(editor, "eu", "#8b949e");
                return null;
            });
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            awaitPaletteCaret(editor);
            fx(() -> {
                assertSame(editor, activeDocumentEditor(h.stage));
                assertEditorPalette(editor, "#302a3b", "#e6dbed", "#5f536a");
                assertTokenPaint(editor, "qu", "#155c9e");
                assertTokenPaint(editor, "eu", "#754a21");
                assertEquals(2, editorCall(editor, "getCaretPosition"));
                assertEquals("No problems reported.", diagnosticsLabel(h.stage).getText());
                sendLanguageHover(editor, 2);
                return null;
            });
            assertTrue(admissions.isEmpty(), "Changing skin must not open another language view");
            assertEquals(1, activeClosed.getCount(), "Changing skin must keep the active hover lease");
            assertEquals(new ProjectLanguageService.Position(0, 2), hoverRequests.poll(10, TimeUnit.SECONDS));
            openDocumentLeaf(files, "queue-02.txt");
            assertTrue(activeClosed.await(10, TimeUnit.SECONDS));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("Diagnostics unavailable")));
            hoverResponse.complete(Optional.of("old hover must not appear"));
            fx(() -> {
                assertFalse(hasLanguageHover(h.stage, "old hover must not appear"));
                assertTrue(activeDocumentIs(h.stage, "queue-02.txt", "Consultation"));
                return null;
            });
        }
    }

    private static Label diagnosticsLabel(Stage stage) {
        return (Label) ((ListView<?>) stage.getScene().lookup("#code-problems-list")).getPlaceholder();
    }

    private static boolean semanticCurrent(Node editor) {
        return editor != null && editor.getPseudoClassStates()
                .contains(javafx.css.PseudoClass.getPseudoClass("semantic-current"));
    }

    private static boolean hasSemanticText(Node editor) {
        return semanticCurrent(editor) && editor.lookupAll(".paragraph-text .text").stream()
                .filter(Text.class::isInstance).anyMatch(node -> node.getStyleClass().stream()
                        .anyMatch(style -> style.startsWith("code-token-")));
    }

    private static boolean hasTokenPaint(Node editor, String content, String color) {
        var expected = javafx.scene.paint.Color.web(color);
        return editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                && token.getText().equals(content) && expected.equals(token.getFill()));
    }

    private static void assertTokenPaint(Node editor, String content, String color) {
        var expected = javafx.scene.paint.Color.web(color);
        var text = editor.lookupAll(".paragraph-text .text").stream()
                .filter(Text.class::isInstance).map(Text.class::cast)
                .filter(token -> token.getText().equals(content)).toList();
        assertFalse(text.isEmpty(), "Rendered token: " + content);
        assertTrue(text.stream().allMatch(token -> token.getFill().equals(expected)),
                () -> content + " actual colors " + text.stream().map(Text::getFill).toList());
    }

    private static void preparePaletteSelection(Node editor, int anchor, int caret) throws Exception {
        fx(() -> {
            selectEditorRange(editor, anchor, caret);
            return null;
        });
        awaitPaletteCaret(editor);
    }

    private static void awaitPaletteCaret(Node editor) throws Exception {
        fx(() -> {
            showPaletteCaret(editor);
            editor.getClass().getMethod("requestFollowCaret").invoke(editor);
            return null;
        });
        await(() -> fx(() -> {
            editor.getScene().getRoot().applyCss();
            editor.getScene().getRoot().layout();
            return editor.lookup(".caret") != null;
        }));
    }

    private static void showPaletteCaret(Node editor) throws Exception {
        var visibility = Class.forName("org.fxmisc.richtext.Caret$CaretVisibility");
        editor.getClass().getMethod("setShowCaret", visibility).invoke(editor, visibility.getField("ON").get(null));
        editor.requestFocus();
    }

    private static void assertEditorPalette(Node editor, String foreground, String selection, String lineNumber) throws Exception {
        // A read-only caret can be hidden by default. Keep the actual node visible for evidence.
        showPaletteCaret(editor);
        var scene = editor.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var caret = (javafx.scene.shape.Shape) editor.lookup(".caret");
        assertNotNull(caret, "Editor caret node");
        assertEquals(javafx.scene.paint.Color.web(foreground), caret.getStroke());
        var selected = editor.lookupAll(".selection").stream().filter(javafx.scene.shape.Shape.class::isInstance)
                .map(javafx.scene.shape.Shape.class::cast).filter(shape -> !shape.getBoundsInLocal().isEmpty())
                .findFirst().orElseThrow();
        assertEquals(javafx.scene.paint.Color.web(selection), selected.getFill());
        var gutter = (Label) editor.lookup(".lineno");
        var expectedNumber = javafx.scene.paint.Color.web(lineNumber);
        assertEquals(expectedNumber, gutter.getTextFill());
        assertFalse(gutter.getText().isBlank(), "Rendered line number");
        var glyph = gutter.lookupAll(".text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast)
                .filter(text -> text.getParent() == gutter && gutter.getText().equals(text.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing number glyph: " + gutter.getText()));
        assertEquals(expectedNumber, glyph.getFill(), "Paint used by the rendered line number");
    }

    private static Set<javafx.scene.paint.Paint> semanticPaints(Node editor) {
        if (!semanticCurrent(editor)) {
            return Set.of();
        }
        var result = new HashSet<javafx.scene.paint.Paint>();
        for (var node : editor.lookupAll(".paragraph-text .text")) {
            if (node instanceof Text text && node.getStyleClass().stream()
                    .anyMatch(style -> style.startsWith("code-token-"))) {
                result.add(text.getFill());
            }
        }
        return result;
    }

    private static void assertDistinctTokenPaint(Node editor, String palette) {
        var role = (Text) editor.lookup("." + palette);
        var defaultText = (Text) editor.lookupAll(".paragraph-text .text").stream()
                .filter(node -> node.getStyleClass().stream().noneMatch(style -> style.startsWith("code-token-")))
                .findFirst().orElseThrow();
        assertNotEquals(defaultText.getFill(), role.getFill());
    }

    private static void assertLanguageHover(Stage stage, Node editor, int offset, String expected) throws Exception {
        assertTrue(offset >= 0);
        fx(() -> { sendLanguageHover(editor, offset); return null; });
        await(() -> fx(() -> hasLanguageHover(stage, expected)));
    }

    private static void sendLanguageHover(Node editor, int offset) throws Exception {
        var point = editor.localToScreen(40, 35);
        var type = Class.forName("org.fxmisc.richtext.event.MouseOverTextEvent");
        editor.fireEvent((javafx.event.Event) type.getMethod("beginAt", javafx.geometry.Point2D.class, int.class)
                .invoke(null, point, offset));
    }

    private static boolean hasLanguageHover(Stage stage, String expected) {
        return Window.getWindows().stream().filter(Tooltip.class::isInstance).map(Tooltip.class::cast)
                .anyMatch(tip -> "code-language-hover".equals(tip.getId()) && tip.isShowing()
                        && tip.getOwnerWindow() == stage && tip.getText().contains(expected));
    }

    private static void clearLanguageHover(Node editor) throws Exception {
        var type = Class.forName("org.fxmisc.richtext.event.MouseOverTextEvent");
        editor.fireEvent((javafx.event.Event) type.getMethod("end").invoke(null));
    }

    private static void assertSourceRevealed(Harness h, TreeView<?> tree, String path, Node editor,
                                             int caret, int anchor, int tabCount, boolean editable) throws Exception {
        await(() -> fx(() -> {
            var selection = tree.getSelectionModel().getSelectedItem();
            return h.stage.getScene().getFocusOwner() == tree && selection != null
                    && tree.getSelectionModel().getSelectedIndex() >= 0 && codeFooter(h.stage.getScene()).getText().contains(path);
        }));
        fx(() -> {
            assertEquals("", ((TextField) tree.getParent().lookup(".text-field")).getText());
            assertSame(editor, activeDocumentEditor(h.stage));
            assertEquals(caret, editorCall(editor, "getCaretPosition"));
            assertEquals(anchor, editorCall(editor, "getAnchor"));
            assertEquals(editable, editorCall(editor, "isEditable"));
            assertEquals(tabCount, openDocumentTabs(h.stage).getTabs().size());
            return null;
        });
    }

    private static void assertRestoredConsultationTabs(Harness h, ProjectLocalStudioStateStore states,
                                                       ProjectReference first, ProjectReference other) throws Exception {
        var previous = states.load(first);
        var saved = previous.codeDocumentsState();
        assertEquals(1.21, previous.codeEditorState().fontScale(), .001);
        assertEquals(List.of(CodeDocumentRef.Kind.SOLUTION, CodeDocumentRef.Kind.FILE,
                CodeDocumentRef.Kind.INSTALLED, CodeDocumentRef.Kind.INSTALLED),
                saved.ordered().stream().map(CodeDocumentRef::kind).toList());
        assertEquals(saved.ordered().getLast(), saved.active());
        var augmented = new ArrayList<>(saved.ordered());
        var missing = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "missing.txt");
        augmented.add(2, missing);
        for (int index = 0; index < 8; index++) {
            var name = "saved-" + index + ".txt";
            Files.writeString(first.rootPath().resolve(name), "Current " + name);
            augmented.add(new CodeDocumentRef(CodeDocumentRef.Kind.FILE, name));
        }
        var state = new CodeDocumentsState(augmented, saved.active());
        states.save(first, previous.withCodeDocumentsState(state));

        openCode(h, other);
        fx(() -> {
            assertNull(openDocumentTabs(h.stage));
            assertEquals(CodeDocumentsState.DEFAULT, h.window.projectSession().projectLocalStudioState().codeDocumentsState());
            assertEquals(CodeEditorState.DEFAULT, h.window.projectSession().projectLocalStudioState().codeEditorState());
            return null;
        });
        closeProject(h);

        openCode(h, first);
        var source = "Core / color/mod.barrel";
        await(() -> fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            return tabs != null && tabs.getTabs().size() == 12 && documentLocation(h.stage).equals(source)
                    && visibleInWindow(activeDocumentEditor(h.stage));
        }));
        fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            var expected = new ArrayList<>(List.of("main.pbs", "prometeu.json", "main.pbs", "mod.barrel"));
            for (int index = 0; index < 8; index++) {
                expected.add("saved-" + index + ".txt");
            }
            assertEquals(expected, tabs.getTabs().stream().map(Tab::getText).toList());
            assertEquals(installedResource("core/color/mod.barrel"), editorText(activeDocumentEditor(h.stage)));
            assertEquals(previous.codeEditorState(), h.window.projectSession().projectLocalStudioState().codeEditorState());
            assertEquals(16.5 * 1.5 * .93 * 1.21, renderedCodeFont(h.stage, activeDocumentEditor(h.stage)), .15);
            assertEquals(EditorTypeface.JETBRAINS.family(), renderedCodeFamily(h.stage, activeDocumentEditor(h.stage)));
            assertNotSame(activeDocumentEditor(h.stage), h.stage.getScene().getFocusOwner());
            assertTrue(documentNoticeContains(h.stage, "reopen")
                    || documentNoticeContains(h.stage, "reabertas"));
            assertEquals(state, h.window.projectSession().projectLocalStudioState().codeDocumentsState());
            return null;
        });
        capture(h.stage, "code-zoom-restored-core-light-150-pt");
        fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            tabs.getSelectionModel().select(2);
            assertEquals("SDK / gfx/main.pbs", documentLocation(h.stage));
            assertEquals(installedResource("sdk/gfx/main.pbs"), editorText(activeDocumentEditor(h.stage)));
            assertFalse((Boolean) editorCall(activeDocumentEditor(h.stage), "isEditable"));
            tabs.getSelectionModel().select(3);
            assertFalse((Boolean) editorCall(activeDocumentEditor(h.stage), "isEditable"));
            return null;
        });
        var closed = fx(() -> {
            scrollCodeFont(activeDocumentEditor(h.stage), -40);
            assertEquals(1.1, h.window.projectSession().projectLocalStudioState().codeEditorState().fontScale(), .001);
            assertEquals(previous.codeEditorState(), states.load(first).codeEditorState());
            chooseDocumentMenuItem(h.stage, "code-move-tab-left");
            var moved = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
            assertEquals(saved.active(), moved.ordered().get(3));
            assertEquals(missing, moved.ordered().get(2));
            assertEquals(saved.active(), moved.active());
            closeActiveDocument(h.stage);
            var latest = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
            assertFalse(latest.ordered().contains(saved.active()));
            assertTrue(latest.ordered().contains(missing));
            assertEquals(state, states.load(first).codeDocumentsState());
            h.window.requestCloseProject();
            return latest;
        });
        await(() -> fx(() -> h.window.projectSession() == null));
        assertEquals(closed, states.load(first).codeDocumentsState());
        assertEquals(1.1, states.load(first).codeEditorState().fontScale(), .001);
        assertEquals(CodeDocumentsState.DEFAULT, states.load(other).codeDocumentsState());
        assertEquals(CodeEditorState.DEFAULT, states.load(other).codeEditorState());
    }

    private static void scrollCodeFont(Node editor, double deltaY) {
        editor.fireEvent(new ScrollEvent(ScrollEvent.SCROLL, 0, 0, 0, 0,
                false, true, false, false, false, false, 0, deltaY, 0, deltaY,
                ScrollEvent.HorizontalTextScrollUnits.NONE, 0, ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0, null));
    }

    private static double renderedCodeFont(Stage stage, Node editor) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        return editor.lookupAll(".paragraph-text .text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast).findFirst().orElseThrow().getFont().getSize();
    }

    private static String renderedCodeFamily(Stage stage, Node editor) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        var glyph = editor.lookupAll(".paragraph-text .text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast).findFirst().orElseThrow();
        var family = glyph.getFont().getFamily();
        assertEquals(family, ((Label) editor.lookup(".lineno")).getFont().getFamily());
        return family;
    }

    @SuppressWarnings("unchecked")
    private static ComboBox<EditorTypeface> editorTypefaceControl(Stage preferences) {
        return (ComboBox<EditorTypeface>) preferences.getScene().lookup("#editor-typeface-select");
    }

    @Test void codePreferencesOfferTextSizesAndRetainLegacySelectionUntilApply() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var initial = PresentationSettings.defaults(Locale.ENGLISH).withScale(.75);
        var saved = new AtomicReference<>(initial);
        var resources = new WindowResources(initial, new SettingsStore() {
            @Override public PresentationSettings load() { return saved.get(); }
            @Override public void save(PresentationSettings value) {
                assertFalse(Platform.isFxApplicationThread());
                saved.set(value);
            }
        });
        var executor = Executors.newSingleThreadExecutor();
        var stage = fx(Stage::new);
        var sessions = new ProjectSessionFactory() {
            @Override public ProjectSession open(ProjectReference project) { throw new AssertionError(project); }
            @Override public ProjectSession openForPlay(ProjectReference project) { throw new AssertionError(project); }
        };
        var window = fx(() -> new StudioWindowCoordinator(stage, catalog, known, sessions, null,
                setups::save, executor, resources));
        try (var h = new Harness(window, stage, executor)) {
            fx(() -> { window.showLauncher(); window.openPreferences(); return null; });
            var first = settings();
            fx(() -> {
                var size = textSizeControl(first);
                assertEquals(List.of(1.0, 1.25, 1.5, .75), List.copyOf(size.getItems()));
                assertEquals(.75, size.getValue());
                assertEquals(List.of("Small", "Medium", "Large", "Custom (75%)"),
                        size.getItems().stream().map(size.getConverter()::toString).toList());
                size.getSelectionModel().select(1.5);
                var font = editorTypefaceControl(first);
                assertEquals(List.of(EditorTypeface.values()), List.copyOf(font.getItems()));
                assertEquals(EditorTypeface.DEPARTURE, font.getValue());
                font.getSelectionModel().select(EditorTypeface.ROBOTO);
                first.getScene().getRoot().applyCss();
                var sample = (TextArea) first.getScene().lookup("#editor-typeface-preview");
                assertEquals(EditorTypeface.ROBOTO.family(), sample.getFont().getFamily());
                assertFalse(sample.isEditable());
                return null;
            });
            fire(first, "settings-cancel");
            assertEquals(initial, saved.get());

            fx(() -> { window.openPreferences(); return null; });
            var next = settings();
            fx(() -> {
                var size = textSizeControl(next);
                assertEquals(.75, size.getValue());
                size.getSelectionModel().select(1.25);
                assertEquals("Medium", size.getConverter().toString(size.getValue()));
                var font = editorTypefaceControl(next);
                assertEquals(EditorTypeface.DEPARTURE, font.getValue());
                font.getSelectionModel().select(EditorTypeface.JETBRAINS);
                next.getScene().getRoot().applyCss();
                var sample = (TextArea) next.getScene().lookup("#editor-typeface-preview");
                assertEquals(EditorTypeface.JETBRAINS.family(), sample.getFont().getFamily());
                var page = (ScrollPane) ((javafx.scene.layout.BorderPane) next.getScene().getRoot()).getCenter();
                page.setVvalue(.45);
                return null;
            });
            capture(next, "code-editor-typeface-preferences");
            fire(next, "settings-apply");
            await(() -> fx(() -> !next.isShowing()) && saved.get().scale() == 1.25);
            assertEquals(EditorTypeface.JETBRAINS, saved.get().editorTypeface());
            assertEquals(initial.typeface(), saved.get().typeface());
            fx(() -> { window.openPreferences(); return null; });
            var applied = settings();
            fx(() -> {
                var size = textSizeControl(applied);
                assertEquals(1.25, size.getValue());
                assertEquals(EditorTypeface.JETBRAINS, editorTypefaceControl(applied).getValue());
                assertEquals(List.of(1.0, 1.25, 1.5), List.copyOf(size.getItems()));
                return null;
            });
            fire(applied, "settings-cancel");
        }
    }

    @SuppressWarnings("unchecked")
    private static ComboBox<Double> textSizeControl(Stage preferences) {
        return (ComboBox<Double>) preferences.getScene().lookup("#scale-select");
    }

    private static void selectLayoutFixtureScale(Stage preferences, double scale) {
        var control = textSizeControl(preferences);
        // Keep exercising legacy layout sizes that are supported but no longer offered as new presets.
        if (!control.getItems().contains(scale)) {
            control.getItems().add(scale);
        }
        control.getSelectionModel().select(Double.valueOf(scale));
    }

    static RuntimeSettingsStore noRuntimeSettings() {
        return new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String value) {}
        };
    }

    private static String installedResource(String path) throws Exception {
        try (var stream = StudioProjectsDesktopTest.class.getResourceAsStream("/game/stdlib/1/" + path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void filterDocumentTree(TreeView<?> tree, String query) throws Exception {
        fx(() -> {
            var filter = (TextField) tree.getParent().lookup(".text-field");
            assertNotNull(filter);
            filter.setText(query);
            tree.scrollTo(0);
            return null;
        });
    }

    static TreeCell<?> selectDocumentLeaf(TreeView<?> tree, String name) throws Exception {
        filterDocumentTree(tree, name);
        return selectDocumentLeafInFilteredTree(tree, name);
    }

    private static TreeCell<?> selectDocumentLeafInFilteredTree(TreeView<?> tree, String name) throws Exception {
        await(() -> fx(() -> hasSourceRow(tree, name) || hasSourceRow(tree, "src/" + name)));
        return fx(() -> {
            var label = hasSourceRow(tree, name) ? name : "src/" + name;
            var cell = fileRow(tree, label);
            tree.getSelectionModel().select(cell.getIndex());
            tree.requestFocus();
            return cell;
        });
    }

    static void enterSource(TreeView<?> tree) {
        tree.requestFocus();
        tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    private static void doubleClickSource(TreeCell<?> cell) {
        cell.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 2,
                false, false, false, false, false, false, false, false, false, true, null));
    }

    static TabPane openDocumentTabs(Stage stage) {
        return (TabPane) stage.getScene().lookup("#code-document-tabs");
    }

    static Node activeDocumentEditor(Stage stage) {
        var selected = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
        return selected.getContent().lookup(".code-editor");
    }

    private static boolean activeDocumentIs(Stage stage, String name, String access) {
        var tabs = openDocumentTabs(stage);
        var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
        return selected != null && selected.getText().equals(name) && selected.getTooltip().getText().contains(access);
    }

    private static boolean activeDocumentReady(Stage stage, String name, String access) {
        return activeDocumentIs(stage, name, access) && visibleInWindow(activeDocumentEditor(stage));
    }

    private record ProjectTabGeometry(double minWidth, double maxWidth, List<Bounds> headers) {}

    private static ProjectTabGeometry projectTabGeometry(Stage stage) {
        var scene = stage.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var tabs = (TabPane) scene.lookup("#project-tabs");
        var headers = nativeTabHeaders(tabs);
        assertEquals(5, headers.size());
        assertTrue(headers.stream().allMatch(header -> header.getShape() instanceof Polygon));
        var bounds = headers.stream().map(header -> header.localToScene(header.getLayoutBounds())).toList();
        return new ProjectTabGeometry(tabs.getTabMinWidth(), tabs.getTabMaxWidth(), bounds);
    }

    private static void assertDocumentHeaderOwnership(TabPane tabs) {
        tabs.getScene().getRoot().applyCss();
        tabs.getScene().getRoot().layout();
        var headers = nativeTabHeaders(tabs);
        assertEquals(tabs.getTabs().size(), headers.size());
        assertTrue(headers.stream().noneMatch(header -> header.getShape() instanceof Polygon),
                "Workspace tab geometry must not be applied to document headers");
        double width = headers.getFirst().getWidth();
        assertTrue(width > 0);
        for (var header : headers) {
            assertEquals(width, header.getWidth(), .01, header.getId());
        }
    }

    private static List<Region> nativeTabHeaders(TabPane tabs) {
        var area = (Parent) tabs.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("tab-header-area")).findFirst().orElseThrow();
        var region = (Parent) area.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("headers-region")).findFirst().orElseThrow();
        return region.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("tab")).map(Region.class::cast).toList();
    }

    private static String documentLocation(Stage stage) {
        var tabs = openDocumentTabs(stage);
        var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return "";
        }
        var context = selected.getTooltip().getText();
        assertEquals(context, tabs.getAccessibleHelp());
        int status = context.indexOf(" · ");
        return status < 0 ? context : context.substring(0, status);
    }

    private static void assertCentralToolbar(javafx.scene.Scene scene, boolean hasTabs) {
        var canvas = scene.lookup("#code-canvas");
        var toolbar = canvas.lookup(".code-document-toolbar");
        assertNotNull(toolbar);
        assertSame(scene.lookup("#code-command-bar"), toolbar.lookup("#code-command-bar"));
        assertEquals(1, scene.getRoot().lookupAll("#code-command-bar").size());
        assertNull(scene.lookup("#code-document-location"));
        assertNull(toolbar.lookup("#code-document-overflow"));
        assertEquals(!hasTabs, toolbar.lookup("#code-reveal-source").isDisabled());
    }

    static boolean documentNoticeContains(Stage stage, String reason) {
        var scene = stage.getScene();
        var notice = scene.lookup("#code-documents-notice");
        if (notice != null) {
            return notice.getAccessibleText() != null && notice.getAccessibleText().contains(reason);
        }
        var status = (Label) scene.lookup("#code-document-access");
        return status != null && status.getText().contains(reason);
    }

    static Object editorCall(Node editor, String method) throws Exception {
        return editor.getClass().getMethod(method).invoke(editor);
    }

    static void selectEditorRange(Node editor, int anchor, int caret) throws Exception {
        editor.getClass().getMethod("selectRange", int.class, int.class).invoke(editor, anchor, caret);
    }

    static void replaceEditorText(Node editor, int start, int end, String text) throws Exception {
        editor.getClass().getMethod("replaceText", int.class, int.class, String.class).invoke(editor, start, end, text);
    }

    static String editorText(Node editor) throws Exception {
        return (String) editorCall(editor, "getText");
    }

    private static void assertEditorResistsPaste(Node editor, String expected) throws Exception {
        assertFalse((Boolean) editorCall(editor, "isEditable"));
        var clipboard = Clipboard.getSystemClipboard();
        var prior = new ClipboardContent();
        clipboard.getContentTypes().forEach(type -> prior.put(type, clipboard.getContent(type)));
        try {
            var content = new ClipboardContent();
            content.putString("inserted text");
            assertTrue(clipboard.setContent(content));
            editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, "!", "!", KeyCode.UNDEFINED,
                    false, false, false, false));
            editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.V,
                    false, true, false, false));
            editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.V,
                    false, false, false, true));
            assertEquals(expected, editorText(editor));
        } finally {
            clipboard.setContent(prior);
        }
    }

    private static void closeActiveDocument(Stage stage) {
        chooseDocumentMenuItem(stage, "code-close-tab");
    }

    private static void chooseDocumentMenuItem(Stage stage, String id) {
        chooseDocumentMenuItem(stage, openDocumentTabs(stage).getSelectionModel().getSelectedItem(), id);
    }

    private static void chooseDocumentMenuItem(Stage stage, Tab target, String id) {
        var tabs = openDocumentTabs(stage);
        var menu = target.getContextMenu();
        menu.show(tabs, javafx.geometry.Side.TOP, 0, 0);
        assertTrue(menu.isShowing());
        var action = menu.getItems().stream().filter(item -> id.equals(item.getId()))
                .findFirst().orElseThrow();
        assertFalse(action.isDisable(), id);
        menu.hide();
        action.fire();
    }

    @Test void codeSourcePumpCoalescesLatestIntentAndRespectsManualSelection() throws Exception {
        var reader = new ControlledSourceReader();
        reader.firstDocumentText.set("Rendered source text\n".repeat(150));
        try (var fixture = sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            var first = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            first.awaitStart();
            var second = reader.holdNext();
            openDocumentLeaf(files, "queue-01.txt");
            openDocumentLeaf(files, "queue-00.txt");
            assertEquals(1, reader.requests.size());
            first.release.countDown();
            second.awaitStart();
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")));
            fx(() -> {
                var scene = h.stage.getScene();
                var editor = activeDocumentEditor(h.stage);
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertSame(editor, scene.getFocusOwner());
                assertTrue(editor.getLayoutBounds().getHeight() > 0);
                assertTrue(editor.lookupAll(".paragraph-text .text").stream()
                        .anyMatch(node -> node instanceof Text text && text.getText().contains("Rendered source text")));
                return null;
            });
            second.release.countDown();
            await(() -> fx(() -> openDocumentTabs(h.stage).getTabs().size() == 2));
            assertTrue(fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")));
            assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-00.txt"),
                    new ProjectSourceReader.FileEntry("queue-01.txt")), reader.requests);

            var original = fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                selectEditorRange(editor, 2, 8);
                return editor;
            });
            var viewport = fx(() -> original.getParent());
            fx(() -> {
                h.stage.getScene().getRoot().layout();
                original.getClass().getMethod("showParagraphAtTop", int.class).invoke(original, 12);
                return null;
            });
            await(() -> fx(() -> editorScrollY(original) > 20));
            var before = fx(() -> {
                h.stage.getScene().getRoot().layout();
                return viewport.localToScene(viewport.getLayoutBounds());
            });
            double scroll = fx(() -> editorScrollY(original));
            assertTrue(scroll > 20);
            var third = reader.holdNext();
            openDocumentLeaf(files, "queue-02.txt");
            third.awaitStart();
            fx(() -> {
                var scene = h.stage.getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertSame(original, activeDocumentEditor(h.stage));
                assertSame(viewport, original.getParent());
                assertSame(scene, viewport.getScene());
                assertEquals(before, viewport.localToScene(viewport.getLayoutBounds()));
                assertEquals(2, editorCall(original, "getAnchor"));
                assertEquals(8, editorCall(original, "getCaretPosition"));
                assertEquals(scroll, editorScrollY(original), .5);
                assertTrue(documentNoticeContains(h.stage, "Opening document"));
                assertNull(scene.lookup("#code-documents-notice"));
                var tabs = openDocumentTabs(h.stage);
                tabs.getSelectionModel().select(tabs.getTabs().stream()
                        .filter(tab -> tab.getText().equals("queue-01.txt")).findFirst().orElseThrow());
                return null;
            });
            third.release.countDown();
            await(() -> fx(() -> openDocumentTabs(h.stage).getTabs().size() == 3));
            assertTrue(fx(() -> activeDocumentIs(h.stage, "queue-01.txt", "Consultation")));
        }
    }

    @Test void codeSourcePumpDiscardsClosedAliasesAndRereadsOnExplicitReopen() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")));
            var editor = fx(() -> {
                var active = activeDocumentEditor(h.stage);
                selectEditorRange(active, 1, 4);
                return active;
            });
            fire(h.stage, "code-show-solution");
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            filterDocumentTree(solution, "queue-00.txt");
            await(() -> fx(() -> hasSourceRow(solution, "queue-00.txt")));
            fx(() -> {
                var occurrences = solution.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                        .map(node -> (TreeCell<?>) node).filter(cell -> "queue-00.txt".equals(cell.getText()))
                        .map(TreeCell::getIndex).sorted().toList();
                assertEquals(2, occurrences.size());
                solution.getSelectionModel().select(occurrences.getFirst().intValue());
                enterSource(solution);
                return null;
            });
            await(() -> fx(() -> h.stage.getScene().getFocusOwner() == editor));
            fx(() -> {
                assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                assertEquals(4, editorCall(editor, "getCaretPosition"));
                return null;
            });

            var oldAlias = reader.holdNext();
            fx(() -> {
                var secondOccurrence = solution.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                        .map(node -> (TreeCell<?>) node).filter(cell -> "queue-00.txt".equals(cell.getText()))
                        .mapToInt(TreeCell::getIndex).max().orElseThrow();
                solution.getSelectionModel().select(secondOccurrence);
                enterSource(solution);
                return null;
            });
            oldAlias.awaitStart();
            assertEquals(new ProjectSourceReader.SolutionSource("admitted-source"), reader.requests.getLast());
            fx(() -> { closeActiveDocument(h.stage); return null; });
            files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-01.txt");
            oldAlias.release.countDown();
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-01.txt", "Consultation")));
            fx(() -> {
                assertEquals(1, openDocumentTabs(h.stage).getTabs().size(), "Closed alias must stay closed");
                return null;
            });

            openDocumentLeaf(files, "queue-00.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")));
            var oldVersion = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            oldVersion.awaitStart();
            fx(() -> { closeActiveDocument(h.stage); return null; });
            reader.firstDocumentText.set("fresh after close\n");
            long readsBeforeReopen = reader.requests.stream()
                    .filter(new ProjectSourceReader.FileEntry("queue-00.txt")::equals).count();
            openDocumentLeaf(files, "queue-00.txt");
            oldVersion.release.countDown();
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")
                    && editorText(activeDocumentEditor(h.stage)).equals("fresh after close\n")));
            assertEquals(readsBeforeReopen + 1, reader.requests.stream()
                    .filter(new ProjectSourceReader.FileEntry("queue-00.txt")::equals).count());
            assertEquals(2, fx(() -> openDocumentTabs(h.stage).getTabs().size()));
        }
    }

    @Test void codeRestoringTabsPromotesManualOpenAndRejectsLateAliasOfClosedTab() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = sourcePumpFixture(reader)) {
            var h = fixture.harness();
            var states = new ProjectLocalStudioStateStore(new ObjectMapper());
            var file = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-00.txt");
            var alias = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, "admitted-source");
            var savedActive = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-01.txt");
            var local = states.load(fixture.first());
            states.save(fixture.first(), local.withCodeDocumentsState(
                    new CodeDocumentsState(List.of(file, alias, savedActive), savedActive)));

            open(h, fixture.first());
            var projectTabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            fx(() -> {
                assertNotEquals("code-tab", projectTabs.getSelectionModel().getSelectedItem().getId());
                assertNull(openDocumentTabs(h.stage));
                assertTrue(reader.requests.isEmpty());
                return null;
            });
            var first = reader.holdNext();
            fx(() -> {
                h.stage.setWidth(1250);
                h.stage.setHeight(960);
                projectTabs.getSelectionModel().select(tabWithId(projectTabs, "code-tab"));
                return null;
            });
            first.awaitStart();
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            var heldAlias = reader.holdNext();
            first.release.countDown();
            heldAlias.awaitStart();
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")
                    && h.stage.getScene().getFocusOwner() == activeDocumentEditor(h.stage)));
            assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-00.txt"),
                    new ProjectSourceReader.SolutionSource("admitted-source")), reader.requests);
            fx(() -> { closeActiveDocument(h.stage); return null; });
            openDocumentLeaf(files, "queue-02.txt");
            heldAlias.release.countDown();
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-02.txt", "Consultation")
                    && openDocumentTabs(h.stage).getTabs().size() == 2));
            fx(() -> {
                assertEquals(List.of("queue-01.txt", "queue-02.txt"),
                        openDocumentTabs(h.stage).getTabs().stream().map(Tab::getText).toList());
                assertEquals(new CodeDocumentsState(List.of(savedActive,
                                new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-02.txt")),
                                new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-02.txt")),
                        h.window.projectSession().projectLocalStudioState().codeDocumentsState());
                return null;
            });
            assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-00.txt"),
                    new ProjectSourceReader.SolutionSource("admitted-source"),
                    new ProjectSourceReader.FileEntry("queue-02.txt"),
                    new ProjectSourceReader.FileEntry("queue-01.txt")), reader.requests);
        }
    }

    @Test void codeRestoresPinFromEquivalentSavedAlias() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = sourcePumpFixture(reader)) {
            var h = fixture.harness();
            var states = new ProjectLocalStudioStateStore(new ObjectMapper());
            var file = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-00.txt");
            var alias = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, "admitted-source");
            var local = states.load(fixture.first());
            states.save(fixture.first(), local.withCodeDocumentsState(
                    new CodeDocumentsState(List.of(file, alias), alias, List.of(alias))));

            openCode(h, fixture.first());
            var expected = new CodeDocumentsState(List.of(file), file, List.of(file));
            await(() -> fx(() -> expected.equals(h.window.projectSession().projectLocalStudioState().codeDocumentsState())));
            fx(() -> {
                assertEquals(List.of("queue-00.txt"), documentTabNames(h.stage));
                assertTrue(documentTab(h.stage, "queue-00.txt").getGraphic().lookup(".code-document-pin").isVisible());
                return null;
            });
            assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-00.txt"),
                    new ProjectSourceReader.SolutionSource("admitted-source")), reader.requests);
            closeProject(h);
            assertEquals(expected, states.load(fixture.first()).codeDocumentsState());
        }
    }

    @Test void codeSourcePumpBoundsPendingReadsAndDropsResultsFromAClosedProject() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            var retired = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            retired.awaitStart();
            for (int i = 1; i <= 8; i++) {
                openDocumentLeaf(files, "queue-0" + i + ".txt");
                assertTrue(fx(() -> documentNoticeContains(h.stage, "Opening document")));
            }
            openDocumentLeaf(files, "queue-09.txt");
            assertTrue(fx(() -> documentNoticeContains(h.stage, "opening queue is full")));
            assertEquals(1, reader.requests.size());
            var oldCanvas = fx(() -> h.stage.getScene().lookup("#code-canvas"));
            closeProject(h);
            assertTrue(retired.cancelled.get().getAsBoolean());

            openCode(h, fixture.second());
            var current = showFilesForOpening(h);
            openDocumentLeaf(current, "second.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "second.txt", "Consultation")));
            retired.release.countDown();
            assertTrue(retired.completionPosted.await(10, TimeUnit.SECONDS));
            fx(() -> {
                assertTrue(activeDocumentIs(h.stage, "second.txt", "Consultation"));
                assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                assertNull(oldCanvas.lookup("#code-document-tabs"));
                return null;
            });
            closeProject(h);
            assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-00.txt"),
                    new ProjectSourceReader.FileEntry("second.txt")), reader.requests);
        }
    }

    @Test void codeRevealWaitsForLazyFilesAndYieldsWhenUserChangesNavigator() throws Exception {
        var reader = new ControlledSourceReader();
        var scanStarted = new CountDownLatch(1);
        var releaseScan = new CountDownLatch(1);
        try (var fixture = sourcePumpFixture(reader, ref -> cancelled -> {
            scanStarted.countDown();
            try {
                assertTrue(releaseScan.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return new ProjectFileTree(ref.rootPath()).scan(cancelled);
        })) {
            try {
                var h = fixture.harness();
                var states = new ProjectLocalStudioStateStore(new ObjectMapper());
                var ref = fixture.first();
                var target = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-01.txt");
                states.save(ref, states.load(ref).withCodeDocumentsState(new CodeDocumentsState(List.of(target), target)));
                openCode(h, ref);
                var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
                await(() -> fx(() -> activeDocumentIs(h.stage, "queue-01.txt", "Consultation")));
                var editor = fx(() -> {
                    var active = activeDocumentEditor(h.stage);
                    selectEditorRange(active, 1, 5);
                    return active;
                });

                fire(h.stage, "code-reveal-source");
                assertTrue(scanStarted.await(10, TimeUnit.SECONDS));
                var filesRefresh = fx(() -> h.stage.getScene().lookup("#code-files-refresh"));
                assertTrue(fx(filesRefresh::isDisabled));
                fire(h.stage, "code-show-solution");
                var selected = selectDocumentLeaf(solution, "queue-00.txt");
                releaseScan.countDown();
                await(() -> fx(() -> !filesRefresh.isDisabled()));
                fx(() -> {
                    assertSame(solution, h.stage.getScene().getFocusOwner());
                    assertSame(selected.getTreeItem(), solution.getSelectionModel().getSelectedItem());
                    assertTrue(((ToggleButton) h.stage.getScene().lookup("#code-show-solution")).isSelected());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    return null;
                });

                fire(h.stage, "code-reveal-source");
                var files = awaitDocumentTree(h, "code-sources-tree", "files");
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 1, false);
                assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-01.txt")), reader.requests);

                var heldOpen = reader.holdNext();
                openDocumentLeaf(files, "queue-02.txt");
                heldOpen.awaitStart();
                fire(h.stage, "code-reveal-source");
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 1, false);
                heldOpen.release.countDown();
                await(() -> fx(() -> openDocumentTabs(h.stage).getTabs().size() == 2));
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 2, false);

                Files.delete(ref.rootPath().resolve("queue-01.txt"));
                fire(h.stage, "code-files-refresh");
                await(() -> fx(() -> !filesRefresh.isDisabled()));
                fire(h.stage, "code-reveal-source");
                fx(() -> {
                    assertTrue(documentNoticeContains(h.stage, "could not locate this source"));
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(5, editorCall(editor, "getCaretPosition"));
                    assertEquals(2, openDocumentTabs(h.stage).getTabs().size());
                    return null;
                });
                assertEquals(List.of(new ProjectSourceReader.FileEntry("queue-01.txt"),
                        new ProjectSourceReader.FileEntry("queue-02.txt")), reader.requests);
            } finally {
                releaseScan.countDown();
            }
        }
    }

    private SourcePumpFixture sourcePumpFixture(ControlledSourceReader reader) throws Exception {
        return sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan);
    }

    private SourcePumpFixture sourcePumpFixture(ControlledSourceReader reader,
                                                Function<ProjectReference, ProjectFiles> files) throws Exception {
        return sourcePumpFixture(reader, files, ProjectLanguageService.unavailable());
    }

    private SourcePumpFixture sourcePumpFixture(ControlledSourceReader reader,
                                                Function<ProjectReference, ProjectFiles> files,
                                                ProjectLanguageService language) throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var first = catalog.createProject(new ProjectCreationRequest("Read pump first", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var second = catalog.createProject(new ProjectCreationRequest("Read pump second", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        for (int i = 0; i <= 9; i++) {
            Files.writeString(first.rootPath().resolve("queue-0" + i + ".txt"), "reader fixture");
        }
        Files.writeString(second.rootPath().resolve("second.txt"), "second project");
        var source = new ProjectSolution.Source("admitted-source", "queue-00.txt", "queue-00.txt");
        var groups = List.of(
                new ProjectSolution.Group("one", Optional.empty(), "Placement one", ProjectSolution.GroupKind.UNIT),
                new ProjectSolution.Group("two", Optional.empty(), "Placement two", ProjectSolution.GroupKind.UNIT));
        var occurrences = groups.stream().map(group ->
                new ProjectSolution.Occurrence(Optional.of(group.id()), source, List.of())).toList();
        var snapshot = new ProjectSolution.Snapshot(Optional.empty(), "Read pump first", ProjectSolution.State.COMPLETE,
                List.of(), groups, occurrences, List.of(), Optional.empty());
        var h = harness(catalog, known, setups, windows, noRuntimeSettings(), null,
                ref -> Optional.of(files.apply(ref)),
                ref -> ref.rootPath().equals(first.rootPath()) ? Optional.of(cancelled -> snapshot) : Optional.empty(),
                ref -> Optional.empty(), ref -> Optional.of(reader), reader.executor, language);
        return new SourcePumpFixture(h, first, second, reader);
    }

    private record SourcePumpFixture(Harness harness, ProjectReference first, ProjectReference second,
                                     ControlledSourceReader reader) implements AutoCloseable {
        @Override public void close() throws Exception {
            reader.holds.forEach(hold -> hold.release.countDown());
            harness.close();
        }
    }

    private static final class ControlledSourceReader implements ProjectSourceReader {
        final List<Request> requests = new CopyOnWriteArrayList<>();
        String languageId = "text";
        final List<HeldSourceRead> holds = new ArrayList<>();
        final AtomicReference<HeldSourceRead> nextHold = new AtomicReference<>();
        final AtomicReference<String> firstDocumentText = new AtomicReference<>("first version\n");
        final ThreadLocal<HeldSourceRead> heldReadOnWorker = new ThreadLocal<>();
        final ExecutorService executor = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()) {
            @Override protected void afterExecute(Runnable command, Throwable error) {
                var held = heldReadOnWorker.get();
                if (held != null) {
                    heldReadOnWorker.remove();
                    // The coordinator posts its FX completion before this executor task returns.
                    held.completionPosted.countDown();
                }
            }
        };

        HeldSourceRead holdNext() {
            var hold = new HeldSourceRead();
            assertTrue(nextHold.compareAndSet(null, hold));
            holds.add(hold);
            return hold;
        }

        @Override public Result read(Request request, BooleanSupplier cancelled) {
            assertFalse(Platform.isFxApplicationThread());
            requests.add(request);
            String path = switch (request) {
                case FileEntry file -> file.relativePath();
                case SolutionSource source -> {
                    assertEquals("admitted-source", source.sourceId());
                    yield "queue-00.txt";
                }
                case InstalledSource ignored -> throw new AssertionError(request);
            };
            var text = path.equals("queue-00.txt") ? firstDocumentText.get() : path + "\n";
            var hold = nextHold.getAndSet(null);
            if (hold != null) {
                heldReadOnWorker.set(hold);
                hold.cancelled.set(cancelled);
                hold.started.countDown();
                try {
                    assertTrue(hold.release.await(10, TimeUnit.SECONDS), "Release the held read");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            return new Snapshot(path, path, Origin.PROJECT, languageId, text,
                    new Format(false, LineEndings.LF, true, "fixture", text.length()));
        }
    }

    private static final class HeldSourceRead {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch completionPosted = new CountDownLatch(1);
        final AtomicReference<BooleanSupplier> cancelled = new AtomicReference<>();

        void awaitStart() throws InterruptedException {
            assertTrue(started.await(10, TimeUnit.SECONDS), "Expected an off-FX source read");
        }
    }

    static TreeView<?> showFilesForOpening(Harness h) throws Exception {
        if (!fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-sources")).isSelected())) {
            fire(h.stage, "code-show-sources");
        }
        return awaitDocumentTree(h, "code-sources-tree", "files");
    }

    private static TreeView<?> awaitDocumentTree(Harness h, String treeId, String navigator) throws Exception {
        await(() -> fx(() -> {
            var tree = expansionTree(h.stage, treeId);
            return tree != null && tree.getRoot() != null && !tree.getRoot().getChildren().isEmpty()
                    && h.stage.getScene().lookup("#code-" + navigator + "-expand-all") != null;
        }));
        return fx(() -> expansionTree(h.stage, treeId));
    }

    private static void openDocumentLeaf(TreeView<?> tree, String name) throws Exception {
        selectDocumentLeaf(tree, name);
        fx(() -> { enterSource(tree); return null; });
    }

    @Test void codeTreePreferencesRestorePerProjectAndFlushOnClose() throws Exception {
        final var mapper = new ObjectMapper();
        final var setups = new ProjectLocalStudioSetupStore(mapper);
        final var states = new ProjectLocalStudioStateStore(mapper);
        final var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        final var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        final var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        final var runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String value) {}
        };
        final var first = createExpansionProject(catalog, "Expansion alpha");
        final var second = createExpansionProject(catalog, "Expansion beta");
        final var omitCore = new AtomicBoolean();
        final var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference ref) {}
            public void shutdown(ProjectReference ref) {}
        };

        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new DefaultProjectSessionFactory(states, setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(),
                     ref -> Optional.of(new CompilerProjectSolution(ref)), ref -> Optional.of(cancelled -> {
                         var scanned = new CompilerProjectBundledSources(ref).scan(cancelled);
                         if (omitCore.get() && ref.rootPath().equals(first.rootPath())) {
                             return new ProjectBundledSources.Snapshot(scanned.selection(), scanned.roots().stream()
                                     .filter(root -> root.family() == ProjectBundledSources.Family.SDK).toList());
                         }
                         return scanned;
                     }));
             var h = launch(catalog, known, setups, windows, runtimes, null, sessions)) {
            openCode(h, first);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                assertEquals(ProjectLocalStudioState.CodeTreeState.DEFAULT,
                        h.window.projectSession().projectLocalStudioState().codeTreeState());
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                assertCollapsedBranches(expansionTree(h.stage, "code-bundled-sources-tree").getRoot());
                return null;
            });
            capture(h.stage, "code-tree-first-open-collapsed-dark");
            fire(h.stage, "code-solution-expand-all");
            fire(h.stage, "code-dependencies-expand-all");
            fx(() -> {
                var stage = h.stage;
                var tree = expansionTree(stage, "code-sources-tree");
                assertTrue(expandedBranches(tree.getRoot()));
                assertTrue(expandedBranches(expansionTree(stage, "code-bundled-sources-tree").getRoot()));
                var solution = h.window.projectSession().projectLocalStudioState().codeTreeState().solution();
                var filter = (TextField) stage.getScene().lookup("#code-sources-filter");
                filter.setText("nested");
                ((Button) stage.getScene().lookup("#code-solution-collapse-all")).fire();
                assertFalse(tree.getRoot().getChildren().getFirst().isExpanded());
                assertEquals(solution, h.window.projectSession().projectLocalStudioState().codeTreeState().solution());
                filter.clear();
                assertTrue(expandedBranches(tree.getRoot()));
                return null;
            });
            capture(h.stage, "code-tree-expansion-solution-dependencies-dark");

            fire(h.stage, "code-show-sources");
            awaitExpansionControl(h, "files");
            fx(() -> {
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                return null;
            });
            capture(h.stage, "code-files-first-open-collapsed-dark");
            fire(h.stage, "code-files-expand-all");
            final var files = fx(() -> {
                var src = fileRow(expansionTree(h.stage, "code-sources-tree"), "src").getTreeItem();
                var nested = src.getChildren().getFirst();
                assertTrue(nested.isExpanded());
                src.setExpanded(false);
                assertTrue(nested.isExpanded());
                return h.window.projectSession().projectLocalStudioState().codeTreeState().files();
            });
            assertTrue(files.contains("src/shape"));
            assertFalse(files.contains("src"));
            changeFilesAppearance(h, Theme.LIGHT, 1.5);
            changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
            fx(() -> {
                var expand = (Button) h.stage.getScene().lookup("#code-files-expand-all");
                assertEquals("Abrir tudo", expand.getAccessibleText());
                assertTrue(expand.getTooltip().getText().contains("temporariamente"));
                return null;
            });
            capture(h.stage, "code-tree-expansion-files-light-150-pt");

            fire(h.stage, "code-show-solution");
            awaitExpansionControl(h, "solution");
            final var saved = fx(() -> {
                assertFalse(states.load(first).codeTreeState().solution().isEmpty());
                ((Button) h.stage.getScene().lookup("#code-solution-collapse-all")).fire();
                var latest = h.window.projectSession().projectLocalStudioState().codeTreeState();
                assertEquals(List.of(), latest.solution());
                assertFalse(states.load(first).codeTreeState().solution().isEmpty());
                h.window.requestCloseProject();
                return latest;
            });
            await(() -> fx(() -> h.window.projectSession() == null));
            assertEquals(saved, states.load(first).codeTreeState());
            assertEquals(files, saved.files());
            assertTrue(saved.dependencies().containsAll(List.of("family:SDK", "family:CORE")));

            openCode(h, second);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                assertEquals(ProjectLocalStudioState.CodeTreeState.DEFAULT,
                        h.window.projectSession().projectLocalStudioState().codeTreeState());
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                assertCollapsedBranches(expansionTree(h.stage, "code-bundled-sources-tree").getRoot());
                return null;
            });
            closeProject(h);
            assertEquals(ProjectLocalStudioState.CodeTreeState.DEFAULT, states.load(second).codeTreeState());

            omitCore.set(true);
            openCode(h, first);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                var tree = expansionTree(h.stage, "code-bundled-sources-tree");
                assertTrue(tree.getRoot().getChildren().getFirst().isExpanded());
                assertTrue(tree.getRoot().getChildren().getLast().isLeaf());
                assertTrue(expansionTree(h.stage, "code-sources-tree").getRoot().getChildren().stream()
                        .noneMatch(TreeItem::isExpanded));
                assertEquals(saved, h.window.projectSession().projectLocalStudioState().codeTreeState());
                return null;
            });
            closeProject(h);
            assertEquals(saved, states.load(first).codeTreeState());

            omitCore.set(false);
            openCode(h, first);
            awaitExpansionControl(h, "dependencies");
            fire(h.stage, "code-show-sources");
            awaitExpansionControl(h, "files");
            fx(() -> {
                var src = fileRow(expansionTree(h.stage, "code-sources-tree"), "src").getTreeItem();
                assertFalse(src.isExpanded());
                assertTrue(src.getChildren().getFirst().isExpanded());
                assertTrue(expansionTree(h.stage, "code-bundled-sources-tree").getRoot().getChildren().getLast().isExpanded());
                assertEquals(saved, h.window.projectSession().projectLocalStudioState().codeTreeState());
                return null;
            });
        }
    }

    private static ProjectReference createExpansionProject(ProjectCatalogService catalog, String name) throws Exception {
        final var ref = catalog.createProject(new ProjectCreationRequest(name, catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        final var nested = Files.createDirectories(ref.rootPath().resolve("src/shape/nested"));
        Files.writeString(nested.resolve("sample.pbs"), "// source for expansion");
        return ref;
    }

    static void openCode(Harness harness, ProjectReference ref) throws Exception {
        open(harness, ref);
        fx(() -> {
            harness.stage.setWidth(1250);
            harness.stage.setHeight(960);
            final var tabs = (TabPane) harness.stage.getScene().lookup("#project-tabs");
            tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
            return null;
        });
    }

    private static void awaitExpansionControl(Harness harness, String navigator) throws Exception {
        await(() -> fx(() -> harness.stage.getScene().lookup("#code-" + navigator + "-expand-all")
                instanceof Button button && !button.isDisabled()));
    }

    private static TreeView<?> expansionTree(Stage stage, String id) {
        return (TreeView<?>) stage.getScene().lookup("#" + id);
    }

    private static void assertCollapsedBranches(TreeItem<?> root) {
        for (final var child : root.getChildren()) {
            assertFalse(child.isExpanded(), "A branch without an expansion preference starts collapsed");
            assertCollapsedBranches(child);
        }
    }

    private static boolean expandedBranches(TreeItem<?> item) {
        return item.isLeaf() || item.isExpanded() && item.getChildren().stream()
                .allMatch(StudioProjectsDesktopTest::expandedBranches);
    }

    @Test void unavailableDependenciesKeepsFilesRowsVisibleAtNarrowHighScale() throws Exception {
        try (var fixture = sourcePumpFixture(new ControlledSourceReader())) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var tree = showFilesForOpening(h);
            for (double scale : List.of(1.0, 1.5)) {
                changeFilesAppearance(h, Theme.LIGHT, scale);
                fx(() -> {
                    var scene = h.stage.getScene();
                    assertTrue(((ToggleButton) scene.lookup("#code-show-dependencies")).isSelected());
                    h.stage.setWidth(1250);
                    h.stage.setHeight(921);
                    ((SplitPane) scene.lookup("#code-split")).setDividerPosition(0, .15);
                    return null;
                });
                await(() -> fx(() -> {
                    var scene = h.stage.getScene();
                    var dependencies = (TreeView<?>) scene.lookup("#code-bundled-sources-tree");
                    return dependencies != null && visibleInWindow(dependencies) && dependencies.getRoot() != null
                            && dependencies.getRoot().getChildren().size() == 2
                            && dependencies.getRoot().getChildren().stream()
                                    .allMatch(row -> row.getValue().toString().contains("status=UNAVAILABLE"))
                            && tree.getHeight() >= 32
                            && tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                            .map(TreeCell.class::cast).anyMatch(cell -> !cell.isEmpty() && visibleInWindow(cell));
                }));
                capture(h.stage, scale == 1.5 ? "qualification-dsc0142-dependencies-150"
                        : "qualification-dsc0142-dependencies-100");
                fx(() -> {
                    var split = (SplitPane) h.stage.getScene().lookup("#code-split");
                    var left = (Region) h.stage.getScene().lookup("#code-sidebar");
                    double effective = left.getWidth() / split.getWidth();
                    System.out.printf(Locale.ROOT,
                            "Dependencies narrow qualification scale=%.2f requested=0.15 effective=%.4f sidebar=%.1f filesHeight=%.1f%n",
                            scale, effective, left.getWidth(), tree.getHeight());
                    if (scale >= 1.5) assertTrue(effective > .15, "High-scale sidebar did not reserve extra width");
                    return null;
                });
            }
        }
    }

    @Test void codeFilesBrowseRefreshAndStayScopedToTheOpenProject() throws Exception {
        String longName = "a-managed-unavailable-file-with-a-name-that-overflows-the-filesystem-panel.png";
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Files first", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var second = catalog.createProject(new ProjectCreationRequest("Files second", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var old = first.rootPath().resolve("src/obsolete.pbs");
        Files.writeString(old, "// obsolete");
        Files.writeString(first.rootPath().resolve("src/main.pbs"), "// keep");
        var asset = first.rootPath().resolve("assets/icon.png");
        Files.writeString(asset, "asset fixture");
        var manifest = first.rootPath().resolve("prometeu.json");
        byte[] manifestBefore = Files.readAllBytes(manifest);
        Files.writeString(first.rootPath().resolve("cartridge/manifest.json"), "{}");
        Files.writeString(Files.createDirectories(first.rootPath().resolve("docs")).resolve("guide.md"), "# Guide");
        Files.writeString(first.rootPath().resolve("build/generated.pbx"), "generated fixture");
        Files.writeString(second.rootPath().resolve("src/only-second.pbs"), "// second");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) { }
        };
        var holdNext = new AtomicBoolean();
        var failNext = new AtomicBoolean();
        var priorCancel = new AtomicReference<BooleanSupplier>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        try (var h = harness(catalog, known, setups, windows, runtimes, null, ref -> Optional.of(cancelled -> {
            assertFalse(Platform.isFxApplicationThread());
            if (failNext.compareAndSet(true, false)) {
                throw new java.io.IOException("Test source scan unavailable");
            }
            var actual = new ProjectFileTree(ref.rootPath()).scan(cancelled);
            if (ref.rootPath().equals(first.rootPath()) && holdNext.compareAndSet(true, false)) {
                priorCancel.set(cancelled);
                started.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new java.io.IOException("Test did not release the older scan");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(interrupted);
                }
                returned.countDown();
            }
            return actual.stream().map(entry -> entry.relativePath().equals("assets")
                    ? assetsWithUnavailableEntries(entry, longName) : entry).toList();
        }))) {
            try {
                open(h, first);
                showCodeDividers(h.stage);
                await(() -> fx(() -> h.stage.getScene().lookup("#code-sources-tree") instanceof TreeView<?> tree
                        && tree.getRoot() != null && tree.getRoot().getChildren().size() == 6));
                var scene = fx(h.stage::getScene);
                var tree = fx(() -> (TreeView<?>) scene.lookup("#code-sources-tree"));
                var filter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                var canvas = fx(() -> scene.lookup("#code-canvas"));
                var logs = fx(() -> scene.lookup("#code-logs-scroll"));
                assertNotNull(logs);
                var layout = fx(() -> h.window.projectSession().projectLocalStudioState().codeLayout());
                fx(() -> {
                    assertNull(scene.lookup("#code-file-selection"));
                    assertEquals("Files", codeFooter(scene).getText());
                    tree.getRoot().getChildren().get(0).setExpanded(true);
                    tree.getSelectionModel().select(0);
                    assertEquals("assets · Folder · Managed by Studio, read only in Code", codeFooter(scene).getText());
                    tree.getSelectionModel().select(1);
                    assertEquals("assets/icon.png · File · Managed by Studio, read only in Code",
                            codeFooter(scene).getAccessibleText());
                    var folderGlyphs = fileRowGlyphs(tree, "assets");
                    var iconGlyphs = fileRowGlyphs(tree, "icon.png");
                    assertEquals(3, folderGlyphs.size());
                    assertEquals(2, iconGlyphs.size());
                    assertEquals(List.of("error", "read-only"), visibleStatuses(fileRow(tree, "assets")));
                    var folder = fileRow(tree, "assets");
                    assertTrue(folder.getTooltip().getText().contains("Descendant errors: 2"));
                    assertFalse(folder.getAccessibleText().contains("This entry has an error"));
                    filter.setText("icon.png");
                    assertTrue(fileRow(tree, "assets").getAccessibleText().contains("Descendant errors: 2"));
                    assertFalse(hasSourceRow(tree, "unavailable.png"));
                    filter.clear();
                    tree.getSelectionModel().select(1);
                    assertEquals(1, folderGlyphs.stream().filter(iconGlyphs::contains).count());
                    assertEquals(codeFooter(scene).getAccessibleText(), codeFooter(scene).getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertNotSame(fileRow(tree, "icon.png").getGraphic(), codeFooter(scene).getGraphic());
                    return null;
                });
                capture(h.stage, "code-project-files-tree");
                fx(() -> {
                    tree.getSelectionModel().select(2);
                    assertEquals("assets/unavailable.png · File · Managed by Studio, read only in Code · Branch unavailable (Entry unavailable)",
                            codeFooter(scene).getAccessibleText());
                    var unavailable = fileRow(tree, "unavailable.png");
                    assertTrue(unavailable.getAccessibleText().contains("Managed by Studio, read only in Code"));
                    assertTrue(unavailable.getTooltip().getText().contains("This entry has an error: Branch unavailable (Entry unavailable)"));
                    assertFalse(unavailable.getAccessibleText().contains("Descendant errors"));
                    assertEquals(List.of("error", "read-only"), visibleStatuses(unavailable));
                    var glyphs = fileRowGlyphs(tree, "unavailable.png");
                    assertEquals(3, glyphs.size());
                    assertTrue(glyphs.containsAll(fileRowGlyphs(tree, "icon.png")));
                    assertEquals(3, footerGlyphs(scene).size());
                    return null;
                });
                capture(h.stage, "code-project-files-managed-error");
                fx(() -> {
                    var split = (SplitPane) scene.lookup("#code-split");
                    double[] original = split.getDividerPositions();
                    var assets = tree.getRoot().getChildren().getFirst();
                    var nested = assets.getChildren().getLast();
                    nested.setExpanded(true);
                    try {
                        split.setDividerPosition(0, .30);
                        double wideRight = assertFilesystemRowLayout(tree, longName, 1);
                        split.setDividerPosition(0, .15);
                        double narrowRight = assertFilesystemRowLayout(tree, longName, 1);
                        assertTrue(narrowRight < wideRight);
                        var name = (Label) fileRow(tree, longName).lookup(".code-file-name");
                        assertEquals(longName, name.getText());
                        String renderedName = ((Text) name.lookup(".text")).getText();
                        assertTrue(renderedName.endsWith("…"), () -> "Expected truncated name, got: " + renderedName);
                        assertTrue(fileRow(tree, longName).getTooltip().getText().contains(longName));
                        writeCapture(h.stage, "code-project-files-narrow-statuses", scene.snapshot(null));
                    } finally {
                        nested.setExpanded(false);
                        split.setDividerPositions(original);
                    }
                    return null;
                });
                changeFilesAppearance(h, Theme.LIGHT, 1.5);
                fx(() -> {
                    var split = (SplitPane) scene.lookup("#code-split");
                    var dependencies = (ToggleButton) scene.lookup("#code-show-dependencies");
                    double[] original = split.getDividerPositions();
                    var assets = tree.getRoot().getChildren().getFirst();
                    var nested = assets.getChildren().getLast();
                    assertTrue(dependencies.isSelected());
                    double originalWidth = h.stage.getWidth();
                    double originalHeight = h.stage.getHeight();
                    h.stage.setWidth(1250);
                    h.stage.setHeight(921);
                    assets.setExpanded(true);
                    nested.setExpanded(true);
                    try {
                        split.setDividerPosition(0, .15);
                        tree.scrollTo(0);
                        scene.getRoot().applyCss();
                        scene.getRoot().layout();
                        writeCapture(h.stage, "code-project-files-narrow-statuses-light-150", scene.snapshot(null));
                        assertTrue(tree.getHeight() > Math.max(1, tree.getFixedCellSize()), "Files rows require a positive viewport");
                        assertFilesystemRowLayout(tree, longName, 1.5);
                    } finally {
                        nested.setExpanded(false);
                        h.stage.setWidth(originalWidth);
                        h.stage.setHeight(originalHeight);
                        split.setDividerPositions(original);
                    }
                    return null;
                });
                changeFilesAppearance(h, Theme.DARK, 1);
                changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
                assertEquals("assets/unavailable.png · Arquivo · Gerenciado pelo Studio, somente leitura em Código · Ramo indisponível (Sem acesso à entrada)",
                        fx(() -> codeFooter(scene).getAccessibleText()));
                changeFilesLanguage(h, StudioLanguage.ENGLISH);
                fx(() -> {
                    filter.setText("build/generated.pbx");
                    assertTrue(tree.getRoot().getChildren().isEmpty());
                    assertEquals("Files", codeFooter(scene).getText());
                    filter.setText("src/obsolete.pbs");
                    assertEquals(1, tree.getRoot().getChildren().size());
                    tree.getSelectionModel().select(1);
                    assertEquals("src/obsolete.pbs · File", codeFooter(scene).getAccessibleText());
                    assertEquals(1, fileRowGlyphs(tree, "obsolete.pbs").size());
                    tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
                    assertSame(canvas, scene.lookup("#code-canvas"));
                    assertNotNull(scene.lookup("#code-documents-notice"));
                    return null;
                });
                Files.delete(old);
                Files.writeString(first.rootPath().resolve("src/added.barrel"), "// added");
                fx(() -> {
                    filter.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F5, false, false, false, false));
                    return null;
                });
                await(() -> fx(() -> tree.getRoot().getChildren().isEmpty()));
                fx(() -> {
                    assertEquals("Files", codeFooter(scene).getText());
                    filter.setText("src/added.barrel");
                    tree.getSelectionModel().select(1);
                    assertEquals("src/added.barrel · File", codeFooter(scene).getAccessibleText());
                    return null;
                });
                capture(h.stage, "code-project-files");
                fire(h.stage, "code-show-solution");
                assertNull(fx(() -> scene.lookup("#code-sources-tree")));
                assertTrue(fx(() -> scene.lookup("#code-sources-notice").getAccessibleText().contains("Solution grouping")));
                assertNotNull(fx(() -> scene.lookup("#code-bundled-sources-tree")));
                assertEquals("Solution is unavailable", fx(() -> codeFooter(scene).getText()));
                fire(h.stage, "code-show-sources");
                assertEquals("src/added.barrel · File", fx(() -> codeFooter(scene).getText()));
                assertSame(tree, fx(() -> scene.lookup("#code-sources-tree")));
                assertSame(canvas, fx(() -> scene.lookup("#code-canvas")));
                assertSame(logs, fx(() -> scene.lookup("#code-logs-scroll")));
                assertEquals(layout, fx(() -> h.window.projectSession().projectLocalStudioState().codeLayout()));
                assertEquals("// keep", Files.readString(first.rootPath().resolve("src/main.pbs")));
                assertEquals("asset fixture", Files.readString(asset));
                assertArrayEquals(manifestBefore, Files.readAllBytes(manifest));

                failNext.set(true);
                fire(h.stage, "code-files-refresh");
                await(() -> fx(() -> codeFooter(scene).getText().contains("Sources could not be shown")));
                assertNull(fx(() -> scene.lookup("#code-sources-tree")));
                assertFalse(fx(() -> codeFooter(scene).getAccessibleText().contains("added.barrel")));
                fire(h.stage, "code-files-refresh");
                await(() -> fx(() -> scene.lookup("#code-sources-tree") == tree));

                holdNext.set(true);
                fire(h.stage, "code-files-refresh");
                assertTrue(started.await(5, TimeUnit.SECONDS));
                closeProject(h);
                assertTrue(priorCancel.get().getAsBoolean());
                open(h, second);
                showCodeDividers(h.stage);
                await(() -> fx(() -> h.stage.getScene().lookup("#code-sources-tree") instanceof TreeView<?> next
                        && next.getRoot() != null && next != tree));
                release.countDown();
                assertTrue(returned.await(5, TimeUnit.SECONDS));
                capture(h.stage, "code-project-files-second");
                fx(() -> {
                    var newScene = h.stage.getScene();
                    var next = (TreeView<?>) newScene.lookup("#code-sources-tree");
                    var nextFilter = (TextField) newScene.lookup("#code-sources-filter");
                    nextFilter.setText("src/only-second.pbs");
                    next.getSelectionModel().select(1);
                    assertEquals("src/only-second.pbs · File", codeFooter(newScene).getAccessibleText());
                    nextFilter.setText("src/added.barrel");
                    assertTrue(next.getRoot().getChildren().isEmpty());
                    assertEquals("Files", codeFooter(newScene).getText());
                    return null;
                });
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void codeSolutionShowsLocalLanguageGroupsAndDiscardsAnOlderRefresh() throws Exception {
        final var mapper = new ObjectMapper();
        final var setups = new ProjectLocalStudioSetupStore(mapper);
        final var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        final var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        final var first = catalog.createProject(new ProjectCreationRequest("Solution first", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        final var second = catalog.createProject(new ProjectCreationRequest("Solution second", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        final var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        final RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) {}
        };
        Files.writeString(first.rootPath().resolve("src/main.pbs"), "// root source");
        Files.writeString(first.rootPath().resolve("src/mod.barrel"), "// root surface");
        Files.writeString(first.rootPath().resolve("src/root-extra.pbs"), "// other root source");
        final var support = Files.createDirectories(first.rootPath().resolve("support"));
        Files.writeString(support.resolve("main.pbs"), "// support homonym");
        final var module = Files.createDirectories(first.rootPath().resolve("src/combat"));
        Files.writeString(module.resolve("hit.pbs"), "// source kept");
        Files.writeString(module.resolve("mod.barrel"), "// surface kept");
        Files.writeString(Files.createDirectories(first.rootPath().resolve("tests/combat")).resolve("check.pbs"), "// entry");
        Files.writeString(Files.createDirectories(first.rootPath().resolve("support/combat")).resolve("helper.pbs"), "// support");
        final var optionalRoot = Files.createDirectories(first.rootPath().resolve("tests/optional"));
        Files.writeString(second.rootPath().resolve("src/second-only.pbs"), "// other project");
        final var manifest = first.rootPath().resolve("prometeu.json");
        final var document = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest.toFile());
        document.set("testTargets", mapper.readTree("""
                {"schemaVersion":1,"targets":[{"id":"checks","entrypoint":"tests/combat/check.pbs",
                 "sourceRoots":["src","tests","tests/optional"],"supportRoots":["support"],"exclusions":[],"cases":[],"logTag":1}]}
                """));
        Files.writeString(manifest, document.toString());
        final var originalManifest = Files.readAllBytes(manifest);

        record HeldScan(CountDownLatch started, CountDownLatch release, CountDownLatch returned,
                        AtomicReference<BooleanSupplier> cancellation) {
            HeldScan() { this(new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new AtomicReference<>()); }
        }
        final var nextHold = new AtomicReference<HeldScan>();
        final var older = new HeldScan();
        final var closing = new HeldScan();
        try (var h = harness(catalog, known, setups, windows, runtimes, null,
                ref -> Optional.of(new ProjectFileTree(ref.rootPath())::scan), ref -> Optional.of(cancelled -> {
                    assertFalse(Platform.isFxApplicationThread());
                    final var hold = nextHold.getAndSet(null);
                    final var snapshot = new CompilerProjectSolution(ref).scan(cancelled);
                    if (ref.rootPath().equals(second.rootPath())) {
                        return new ProjectSolution.Snapshot(snapshot.observationId(), snapshot.projectName(), snapshot.state(),
                                snapshot.targets(), List.of(), snapshot.occurrences().stream().map(occurrence ->
                                new ProjectSolution.Occurrence(Optional.empty(), occurrence.source(), occurrence.participations())).toList(),
                                snapshot.diagnostics(), Optional.empty());
                    }
                    if (hold != null) {
                        hold.cancellation().set(cancelled);
                        hold.started().countDown();
                        try {
                            assertTrue(hold.release().await(10, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            throw new AssertionError(interrupted);
                        } finally {
                            hold.returned().countDown();
                        }
                    }
                    return snapshot;
                }))) {
            try {
                open(h, first);
                showCodeDividers(h.stage);
                await(() -> fx(() -> h.stage.getScene().lookup("#code-sources-tree") instanceof TreeView<?>));
                final var scene = fx(h.stage::getScene);
                final var tree = fx(() -> (TreeView<?>) scene.lookup("#code-sources-tree"));
                final var filter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                final var canvas = fx(() -> scene.lookup("#code-canvas"));
                fx(() -> {
                    assertTrue(((ToggleButton) scene.lookup("#code-show-solution")).isSelected());
                    assertNull(scene.lookup("#code-file-selection"));
                    assertEquals("Solution · Solution first", codeFooter(scene).getText());
                    final var roots = tree.getRoot().getChildren();
                    assertEquals(5, roots.size());
                    final var expected = List.of("combat", "src/main.pbs", "src/mod.barrel",
                            "src/root-extra.pbs", "support/main.pbs");
                    for (int i = 0; i < roots.size(); i++) {
                        selectSourceRoot(tree, i);
                        final var footer = codeFooter(scene);
                        assertTrue(footer.getText().startsWith(expected.get(i)), footer.getText());
                        if (i > 0) {
                            assertTrue(footer.getAccessibleText().contains("Group Solution first"), footer.getAccessibleText());
                        }
                    }
                    assertTrue(codeFooter(scene).getAccessibleText().contains("Support"));
                    assertTrue(hasSourceRow(tree, "src/main.pbs"));
                    assertFalse(hasSourceRow(tree, "Solution first"));
                    selectSourceRoot(tree, 2);
                    assertTrue(codeFooter(scene).getAccessibleText().contains("Module surface"));
                    return null;
                });
                capture(h.stage, "code-solution-root-sources-dark");
                fx(() -> {
                    filter.setText("combat");
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(tree, "helper.pbs") && hasSourceRow(tree, "mod.barrel")));
                fx(() -> {
                    assertTrue(fileRow(tree, "hit.pbs").getAccessibleText().contains("Production"));
                    assertTrue(fileRow(tree, "hit.pbs").getAccessibleText().contains("Test target checks"));
                    assertTrue(fileRow(tree, "helper.pbs").getAccessibleText().contains("Support"));
                    assertTrue(fileRow(tree, "check.pbs").getAccessibleText().contains("Entry point"));
                    assertEquals(1, fileRowGlyphs(tree, "mod.barrel").size());
                    assertNotNull(fileRow(tree, "mod.barrel").lookup(".code-tree-icon-surface-file"));
                    assertNotNull(fileRow(tree, "helper.pbs").lookup(".code-tree-icon-support-file"));
                    assertNotNull(fileRow(tree, "check.pbs").lookup(".code-tree-icon-entrypoint-file"));
                    assertEquals(1, tree.getRoot().getChildren().size());
                    assertTrue(fileRow(tree, "combat").isVisible());
                    assertFalse(hasSourceRow(tree, "Solution first"));
                    assertFalse(hasSourceRow(tree, "Local project"));
                    tree.getSelectionModel().select(fileRow(tree, "combat").getIndex());
                    assertTrue(codeFooter(scene).getText().contains("combat"));
                    assertTrue(codeFooter(scene).getText().contains("Language unit"));
                    tree.getSelectionModel().clearSelection();
                    assertEquals("Solution · Solution first", codeFooter(scene).getText());
                    tree.getSelectionModel().select(fileRow(tree, "mod.barrel").getIndex());
                    final var footer = codeFooter(scene);
                    assertTrue(footer.getText().startsWith("src/combat/mod.barrel"));
                    assertTrue(footer.getAccessibleText().contains("Group combat"));
                    assertTrue(footer.getAccessibleText().contains("Production"));
                    assertTrue(footer.getAccessibleText().contains("Test target checks"));
                    assertTrue(footer.getAccessibleText().contains("Module surface"));
                    assertEquals(footer.getAccessibleText(), footer.getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertFalse(footer.isWrapText());
                    tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
                    assertSame(canvas, scene.lookup("#code-canvas"));
                    assertNotNull(scene.lookup("#code-documents-notice"));
                    return null;
                });
                capture(h.stage, "code-footer-solution-dark");

                fx(() -> {
                    final var tabs = (TabPane) scene.lookup("#project-tabs");
                    final var code = tabs.getSelectionModel().getSelectedItem();
                    final var footer = (p.studio.ui.javafx.shell.TabStatusFooter) codeFooter(scene);
                    final var unknown = new Tab("Unknown");
                    tabs.getTabs().add(unknown);
                    tabs.getSelectionModel().select(unknown);
                    assertEquals("", footer.getText());
                    assertEquals("", footer.getAccessibleText());
                    assertNull(footer.getGraphic());
                    final var status = new javafx.beans.property.SimpleStringProperty("Fixture");
                    footer.information(unknown, status);
                    status.set("Updated fixture");
                    assertEquals("Updated fixture", footer.getText());
                    assertEquals("Updated fixture", footer.getTooltip().getText());
                    tabs.getSelectionModel().selectFirst();
                    assertTrue(footer.getText().startsWith("Gameplay"));
                    assertNull(footer.getGraphic());
                    tabs.getSelectionModel().select(tabWithId(tabs, "ai-tab"));
                    assertTrue(footer.getText().startsWith("AI"));
                    assertNull(footer.getGraphic());
                    tabs.getTabs().remove(unknown);
                    tabs.getSelectionModel().select(code);
                    assertTrue(footer.getText().startsWith("src/combat/mod.barrel"));
                    assertEquals(2, footerGlyphs(scene).size());
                    return null;
                });

                fire(h.stage, "code-show-sources");
                await(() -> fx(() -> scene.lookup("#code-sources-tree") instanceof TreeView<?> files && files != tree));
                final var filesFilter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                fx(() -> {
                    filesFilter.setText("src/combat/hit.pbs");
                    final var files = (TreeView<?>) scene.lookup("#code-sources-tree");
                    files.getSelectionModel().select(2);
                    assertEquals("src/combat/hit.pbs · File", codeFooter(scene).getText());
                    return null;
                });
                fire(h.stage, "code-show-solution");
                assertEquals("combat", fx(filter::getText));
                assertTrue(fx(() -> codeFooter(scene).getText().startsWith("src/combat/mod.barrel")));

                nextHold.set(older);
                fx(() -> { filter.requestFocus(); refreshCodeFrom(filter); return null; });
                assertTrue(older.started().await(5, TimeUnit.SECONDS));
                fx(() -> {
                    assertSame(tree, scene.lookup("#code-sources-tree"));
                    assertSame(filter, scene.getFocusOwner());
                    final var status = (Label) scene.lookup("#code-sources-status");
                    assertTrue(status.getAccessibleText().contains("previous result"));
                    assertTrue(status.getTooltip().getText().contains("previous result"));
                    assertTrue(codeFooter(scene).getTooltip().getText().contains("previous result"));
                    assertTrue(codeFooter(scene).getText().startsWith("src/combat/mod.barrel"));
                    return null;
                });
                Files.delete(optionalRoot);
                Files.writeString(module.resolve("new-on-refresh.pbs"), "// added by fixture");
                fx(() -> { refreshCodeFrom(filter); return null; });
                await(() -> fx(() -> hasSourceRow(tree, "new-on-refresh.pbs")));
                assertTrue(older.cancellation().get().getAsBoolean());
                older.release().countDown();
                assertTrue(older.returned().await(5, TimeUnit.SECONDS));

                changeFilesAppearance(h, Theme.LIGHT, 1.5);
                changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
                fire(h.stage, "code-show-dependencies");
                fx(() -> { filter.setText("new-on-refresh"); return null; });
                await(() -> fx(() -> hasSourceRow(tree, "new-on-refresh.pbs")));
                fx(() -> { filter.setText("combat"); return null; });
                await(() -> fx(() -> hasSourceRow(tree, "helper.pbs")));
                fx(() -> {
                    final var status = (Label) scene.lookup("#code-sources-status");
                    assertEquals("Fontes parciais", status.getText());
                    assertFalse(status.isWrapText());
                    assertTrue(status.getAccessibleText().contains("Algumas fontes do projeto estão indisponíveis."));
                    assertTrue(status.getAccessibleText().contains("optional"));
                    assertEquals(status.getAccessibleText(), status.getTooltip().getText());
                    tree.getSelectionModel().select(fileRow(tree, "helper.pbs").getIndex());
                    final var footer = codeFooter(scene);
                    assertTrue(footer.getText().startsWith("support/combat/helper.pbs"));
                    assertTrue(footer.getAccessibleText().contains("Grupo combat"));
                    assertTrue(footer.getAccessibleText().contains("Alvo de teste checks · Suporte"));
                    assertEquals(footer.getAccessibleText(), footer.getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertNull(scene.lookup("#code-file-selection"));
                    return null;
                });
                capture(h.stage, "code-footer-solution-partial-light-150-pt");
                final var columns = fx(() -> (SplitPane) scene.lookup("#code-split"));
                final var proportions = fx(columns::getDividerPositions);
                try {
                    fx(() -> { columns.setDividerPosition(0, .48); return null; });
                    capture(h.stage, "code-footer-solution-partial-wide-light-150-pt");
                } finally {
                    fx(() -> { columns.setDividerPositions(proportions); return null; });
                }

                fire(h.stage, "code-show-sources");
                assertSame(filesFilter, fx(() -> scene.lookup("#code-sources-filter")));
                assertEquals("src/combat/hit.pbs", fx(filesFilter::getText));
                assertEquals("src/combat/hit.pbs · Arquivo", fx(() -> codeFooter(scene).getText()));
                fire(h.stage, "code-show-solution");
                assertSame(filter, fx(() -> scene.lookup("#code-sources-filter")));
                assertTrue(fx(() -> codeFooter(scene).getText().startsWith("support/combat/helper.pbs")));
                assertArrayEquals(originalManifest, Files.readAllBytes(manifest));
                assertEquals("// source kept", Files.readString(module.resolve("hit.pbs")));
                try (var outputs = Files.list(first.rootPath().resolve("build"))) {
                    assertTrue(outputs.findAny().isEmpty());
                }

                nextHold.set(closing);
                fire(h.stage, "code-solution-refresh");
                assertTrue(closing.started().await(5, TimeUnit.SECONDS));
                closeProject(h);
                assertTrue(closing.cancellation().get().getAsBoolean());
                open(h, second);
                showCodeDividers(h.stage);
                closing.release().countDown();
                assertTrue(closing.returned().await(5, TimeUnit.SECONDS));
                await(() -> fx(() -> h.stage.getScene().lookup("#code-sources-filter") instanceof TextField));
                fx(() -> {
                    final var otherScene = h.stage.getScene();
                    final var otherFilter = (TextField) otherScene.lookup("#code-sources-filter");
                    assertNotSame(filter, otherFilter);
                    otherFilter.setText("second-only");
                    return null;
                });
                await(() -> fx(() -> hasSourceRow((TreeView<?>) h.stage.getScene().lookup("#code-sources-tree"), "src/second-only.pbs")));
                fx(() -> {
                    final var otherScene = h.stage.getScene();
                    final var otherTree = (TreeView<?>) otherScene.lookup("#code-sources-tree");
                    assertFalse(hasSourceRow(otherTree, "Solution second"));
                    assertTrue(codeFooter(otherScene).getText().contains("Solution second"));
                    otherTree.getSelectionModel().select(fileRow(otherTree, "src/second-only.pbs").getIndex());
                    assertTrue(codeFooter(otherScene).getText().startsWith("src/second-only.pbs"));
                    assertTrue(codeFooter(otherScene).getAccessibleText().contains("Fontes sem grupo"));
                    assertFalse(codeFooter(otherScene).getAccessibleText().contains("Solution first"));
                    return null;
                });
            } finally {
                older.release().countDown();
                closing.release().countDown();
            }
        }
    }

    @Test
    void codeDependenciesBrowseInstalledSourcesWithFixedReadOnlyRoots() throws Exception {
        final var mapper = new ObjectMapper();
        final var setups = new ProjectLocalStudioSetupStore(mapper);
        final var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        final var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        final var ref = catalog.createProject(new ProjectCreationRequest("Installed sources", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        final var sample = GameProjectFixture.sample("pong");
        final var manifest = ref.rootPath().resolve("prometeu.json");
        final byte[] manifestBytes = Files.readAllBytes(sample.resolve("prometeu.json"));
        Files.write(manifest, manifestBytes);
        Files.deleteIfExists(ref.rootPath().resolve("src/main.pbs"));
        Files.deleteIfExists(ref.rootPath().resolve("src/mod.barrel"));
        try (var sourceFiles = Files.walk(sample.resolve("src"))) {
            for (final var source : sourceFiles.filter(Files::isRegularFile).toList()) {
                final var target = ref.rootPath().resolve(sample.relativize(source));
                Files.createDirectories(target.getParent());
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        final var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        final RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) {}
        };
        final var holdFirst = new AtomicBoolean(true);
        final var started = new CountDownLatch(1);
        final var released = new CountDownLatch(1);
        final var returned = new CountDownLatch(1);
        final var oldCancellation = new AtomicReference<BooleanSupplier>();
        try (var h = harness(catalog, known, setups, windows, runtimes, null, refIgnored -> Optional.empty(),
                opened -> Optional.of(new CompilerProjectSolution(opened)), opened -> Optional.of(cancelled -> {
                    assertFalse(Platform.isFxApplicationThread());
                    if (holdFirst.getAndSet(false)) {
                        oldCancellation.set(cancelled);
                        started.countDown();
                        try {
                            assertTrue(released.await(10, TimeUnit.SECONDS));
                            return new ProjectBundledSources.Snapshot(new ProjectBundledSources.Selection(
                                    opened.languageId(), opened.stdlibVersion(), opened.target()), List.of());
                        } catch (InterruptedException interrupted) {
                            throw new AssertionError(interrupted);
                        } finally {
                            returned.countDown();
                        }
                    }
                    return new CompilerProjectBundledSources(opened).scan(cancelled);
                }))) {
            try {
                open(h, ref);
                showCodeDividers(h.stage);
                assertTrue(started.await(5, TimeUnit.SECONDS));
                await(() -> fx(() -> h.stage.getScene().lookup("#code-sources-tree") instanceof TreeView<?>));
                final var scene = fx(h.stage::getScene);
                final var dependencies = fx(() -> (TreeView<?>) scene.lookup("#code-bundled-sources-tree"));
                final var sources = fx(() -> (TreeView<?>) scene.lookup("#code-sources-tree"));
                final var filter = fx(() -> (TextField) scene.lookup("#code-bundled-sources-filter"));
                fx(() -> {
                    assertEquals("Solution · pong", codeFooter(scene).getText());
                    assertEquals(1, sources.getRoot().getChildren().size());
                    assertEquals(2, dependencies.getRoot().getChildren().size());
                    assertTrue(scene.lookup("#code-bundled-sources-status").isVisible());
                    for (String name : List.of("add", "remove")) {
                        final var control = (Button) scene.lookup("#code-dependencies-" + name);
                        assertTrue(control.isDisabled());
                        assertNull(control.getOnAction());
                        assertTrue(control.getTooltip().getText().contains("SDK and Core are built in"));
                    }
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(sources, "game")));
                fire(h.stage, "code-show-dependencies");
                assertTrue(oldCancellation.get().getAsBoolean());
                fire(h.stage, "code-show-dependencies");
                fx(() -> { filter.setText("SDK/gfx"); return null; });
                await(() -> fx(() -> hasSourceRow(dependencies, "gfx")));
                released.countDown();
                assertTrue(returned.await(5, TimeUnit.SECONDS));

                fx(() -> {
                    assertEquals(2, dependencies.getRoot().getChildren().size());
                    dependencies.getSelectionModel().select(fileRow(dependencies, "main.pbs").getIndex());
                    assertEquals("Solution · pong", codeFooter(scene).getText());
                    dependencies.requestFocus();
                    final var footer = codeFooter(scene);
                    assertSame(dependencies, scene.getFocusOwner());
                    assertTrue(footer.getText().startsWith("SDK/gfx/main.pbs"));
                    assertTrue(footer.getAccessibleText().contains("Read-only"));
                    assertTrue(footer.getAccessibleText().contains("Installed pbs · Version 1 · Game"));
                    assertEquals(2, footerGlyphs(scene).size());
                    refreshCodeFrom(dependencies);
                    assertTrue(footer.getText().startsWith("SDK/gfx/main.pbs"));
                    dependencies.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                            false, false, false, false));
                    assertNotNull(scene.lookup("#code-documents-notice"));

                    filter.requestFocus();
                    final var tabs = (TabPane) scene.lookup("#project-tabs");
                    final var activeTab = tabs.getSelectionModel().getSelectedItem();
                    filter.fireEvent(new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                            List.of(new InputMethodTextRun("compose", InputMethodHighlight.UNSELECTED_RAW)), "", 7));
                    filter.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, true, false, false));
                    filter.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F6, false, false, false, false));
                    assertSame(activeTab, tabs.getSelectionModel().getSelectedItem());
                    assertSame(filter, scene.getFocusOwner());
                    filter.fireEvent(new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, List.of(), "", 0));
                    filter.setText("Core/scene");
                    final var arena = dependencies.getRoot().getChildren().getLast().getChildren().getFirst();
                    assertTrue(arena.getChildren().stream().anyMatch(TreeItem::isLeaf));
                    assertTrue(arena.getChildren().stream().anyMatch(item -> !item.isLeaf()));
                    filter.setText("missing-search");
                    assertEquals(2, dependencies.getRoot().getChildren().size());
                    assertTrue(dependencies.getRoot().getChildren().stream().allMatch(TreeItem::isLeaf));
                    var sdk = fileRow(dependencies, "SDK");
                    var core = fileRow(dependencies, "Core");
                    assertNull(sdk.lookup(".code-tree-disclosure"));
                    assertEquals(left(sdk.lookup(".code-tree-type")), left(core.lookup(".code-tree-type")), 1);
                    assertNotNull(sdk.lookup(".code-tree-icon-dependency-sdk"));
                    assertNotNull(core.lookup(".code-tree-icon-dependency-core"));
                    assertEquals(List.of("read-only"), visibleStatuses(sdk));
                    assertEquals(List.of("read-only"), visibleStatuses(core));
                    filter.setText("SDK/gfx");
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(dependencies, "mod.barrel")));
                fx(() -> {
                    final var surface = fileRow(dependencies, "mod.barrel");
                    dependencies.getSelectionModel().select(surface.getIndex());
                    assertNotNull(surface.lookup(".code-tree-icon-surface-file"));
                    assertEquals(List.of("read-only"), visibleStatuses(surface));
                    assertTrue(codeFooter(scene).getAccessibleText().contains("Module surface"));
                    assertEquals(codeFooter(scene).getAccessibleText(), codeFooter(scene).getTooltip().getText());
                    return null;
                });
                capture(h.stage, "code-bundled-sdk-dark");

                changeFilesAppearance(h, Theme.LIGHT, 1.5);
                changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
                final var columns = fx(() -> (SplitPane) scene.lookup("#code-split"));
                final var sidebar = fx(() -> (SplitPane) scene.lookup("#code-sidebar"));
                final var ratios = fx(columns::getDividerPositions);
                final var sidebarRatios = fx(sidebar::getDividerPositions);
                try {
                    fx(() -> {
                        columns.setDividerPosition(0, .35);
                        sidebar.setDividerPosition(0, .35);
                        filter.setText("Core/color");
                        dependencies.scrollTo(0);
                        return null;
                    });
                    await(() -> fx(() -> hasSourceRow(dependencies, "main.pbs")));
                    fx(() -> {
                        dependencies.requestFocus();
                        dependencies.getSelectionModel().select(fileRow(dependencies, "main.pbs").getIndex());
                        assertTrue(codeFooter(scene).getText().startsWith("Core/color/main.pbs"));
                        assertTrue(codeFooter(scene).getAccessibleText().contains("Somente leitura"));
                        assertEquals(2, footerGlyphs(scene).size());
                        return null;
                    });
                    capture(h.stage, "code-bundled-core-light-150-pt");
                } finally {
                    fx(() -> {
                        columns.setDividerPositions(ratios);
                        sidebar.setDividerPositions(sidebarRatios);
                        return null;
                    });
                }
                fire(h.stage, "code-show-dependencies");
                assertFalse(fx(() -> codeFooter(scene).getText().contains("Core/color")));
                assertArrayEquals(manifestBytes, Files.readAllBytes(manifest));
            } finally {
                released.countDown();
            }
        }
    }

    private static Label codeFooter(javafx.scene.Scene scene) {
        return (Label) scene.lookup("#studio-footer");
    }

    private static Set<Node> footerGlyphs(javafx.scene.Scene scene) {
        return codeFooter(scene).getGraphic().lookupAll(".code-glyph");
    }

    private static void refreshCodeFrom(Node node) {
        node.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F5, false, false, false, false));
    }

    private static <T> void selectSourceRoot(TreeView<T> tree, int index) {
        tree.getSelectionModel().select(tree.getRoot().getChildren().get(index));
    }

    private static boolean hasSourceRow(TreeView<?> tree, String name) {
        if (tree == null || tree.getScene() == null) {
            return false;
        }
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                .map(node -> ((TreeCell<?>) node).getText()).anyMatch(name::equals);
    }

    private static ProjectFiles.Entry assetsWithUnavailableEntries(ProjectFiles.Entry assets, String longName) {
        var children = new ArrayList<>(assets.children());
        children.add(new ProjectFiles.Entry("unavailable.png", "assets/unavailable.png", ProjectFiles.Kind.FILE,
                true, true, List.of()));
        var nestedFiles = new ArrayList<ProjectFiles.Entry>();
        nestedFiles.add(new ProjectFiles.Entry(longName, "assets/nested/" + longName, ProjectFiles.Kind.FILE,
                true, true, List.of()));
        for (int i = 0; i < 30; i++) {
            String name = "fixture-" + i + ".png";
            nestedFiles.add(new ProjectFiles.Entry(name, "assets/nested/" + name, ProjectFiles.Kind.FILE,
                    false, true, List.of()));
        }
        children.add(new ProjectFiles.Entry("nested", "assets/nested", ProjectFiles.Kind.DIRECTORY,
                false, true, nestedFiles));
        return new ProjectFiles.Entry(assets.name(), assets.relativePath(), assets.kind(), assets.unreadable(),
                assets.studioManaged(), children);
    }

    private static double assertFilesystemRowLayout(TreeView<?> tree, String longName, double scale) {
        var folder = visibleFileRowGlyphs(fileRow(tree, "assets"));
        var file = visibleFileRowGlyphs(fileRow(tree, "icon.png"));
        var unavailable = fileRow(tree, longName);
        var unavailableGlyphs = visibleFileRowGlyphs(unavailable);
        assertEquals(3, folder.size());
        assertEquals(2, file.size());
        assertEquals(3, unavailableGlyphs.size());
        var clip = tree.lookup(".clipped-container");
        Bounds viewport = clip.localToScene(clip.getClip().getBoundsInParent());
        assertTrue(tree.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                .map(ScrollBar.class::cast).anyMatch(bar -> bar.isVisible()
                        && bar.getOrientation() == Orientation.VERTICAL));

        final var parent = fileRow(tree, "assets");
        final var branch = fileRow(tree, "nested");
        final var leaf = fileRow(tree, "icon.png");
        final var disclosure = branch.lookup(".code-tree-disclosure");
        assertNotNull(disclosure);
        assertEquals(left(parent.lookup(".code-tree-type")), left(disclosure), 1);
        assertEquals(left(branch.lookup(".code-tree-type")), left(leaf.lookup(".code-tree-type")), 1);
        assertEquals(left(branch.lookup(".code-file-name")), left(leaf.lookup(".code-file-name")), 1);
        assertNull(leaf.lookup(".code-tree-disclosure"));
        assertTrue(folder.getFirst().getMinX() < file.getFirst().getMinX());
        Bounds type = unavailableGlyphs.getFirst();
        assertTrue(file.getFirst().getMinX() < type.getMinX());
        var name = unavailable.lookup(".code-file-name");
        Bounds label = name.localToScene(name.getLayoutBounds());
        Bounds error = unavailableGlyphs.get(1);
        Bounds lock = unavailableGlyphs.getLast();
        assertTrue(type.getMaxX() < label.getMinX(), () -> "Type bounds " + type + " overlap label " + label);
        assertTrue(label.getMaxX() < error.getMinX(), () -> "Label bounds " + label + " overlap error " + error);
        assertTrue(error.getMaxX() < lock.getMinX(), () -> "Error bounds " + error + " overlap lock " + lock);
        assertEquals(List.of("error", "read-only"), visibleStatuses(unavailable));
        double right = lock.getMaxX();
        assertEquals(right, folder.getLast().getMaxX(), 4 * scale);
        assertEquals(right, file.getLast().getMaxX(), 4 * scale);
        assertTrue(right <= viewport.getMaxX());
        assertTrue(viewport.getMaxX() - right < 12 * scale);
        assertTrue(error.getMinY() >= viewport.getMinY() && error.getMaxY() <= viewport.getMaxY());
        return right;
    }

    private static TreeCell<?> fileRow(TreeView<?> tree, String name) {
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                .map(node -> (TreeCell<?>) node).filter(cell -> name.equals(cell.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing Files row " + name
                        + " in " + tree.getWidth() + "×" + tree.getHeight() + " tree. Materialized rows: "
                        + tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                                .map(node -> ((TreeCell<?>) node).getText()).toList()));
    }

    private static boolean sourceAnalysisError(TreeView<?> tree, String name, boolean expected) {
        var label = hasSourceRow(tree, name) ? name : "src/" + name;
        if (!hasSourceRow(tree, label)) {
            return false;
        }
        var row = fileRow(tree, label);
        return visibleStatuses(row).contains("error") == expected
                && row.getAccessibleText().contains("Errors in last analysis: 1") == expected;
    }

    private static double left(Node node) {
        return node.localToScene(node.getLayoutBounds()).getMinX();
    }

    private static List<String> visibleStatuses(TreeCell<?> row) {
        return row.getGraphic().lookupAll(".code-tree-status").stream().filter(Node::isVisible)
                .sorted(Comparator.comparingDouble(StudioProjectsDesktopTest::left))
                .map(node -> node.getStyleClass().stream()
                        .filter(style -> style.startsWith("code-tree-") && !style.equals("code-tree-status"))
                        .map(style -> style.substring("code-tree-".length())).findFirst().orElseThrow())
                .toList();
    }

    private static List<String> fileRowGlyphs(TreeView<?> tree, String name) {
        return visibleFileGlyphs(fileRow(tree, name)).map(SVGPath::getContent).toList();
    }

    private static Stream<SVGPath> visibleFileGlyphs(TreeCell<?> row) {
        return row.getGraphic().lookupAll(".code-glyph").stream().map(SVGPath.class::cast)
                .filter(glyph -> glyph.getParent().isVisible());
    }

    private static List<Bounds> visibleFileRowGlyphs(TreeCell<?> row) {
        return visibleFileGlyphs(row).map(glyph -> glyph.localToScene(glyph.getBoundsInLocal()))
                .sorted(Comparator.comparingDouble(Bounds::getMinX)).toList();
    }

    private static void changeFilesLanguage(Harness h, StudioLanguage language) throws Exception {
        fx(() -> { h.window.openPreferences(); return null; });
        Stage preferences = settings();
        fx(() -> {
            ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(language);
            return null;
        });
        fire(preferences, "settings-apply");
        await(() -> fx(() -> !preferences.isShowing()));
    }

    @SuppressWarnings("unchecked")
    private static void changeFilesAppearance(Harness h, Theme theme, double scale) throws Exception {
        fx(() -> { h.window.openPreferences(); return null; });
        Stage preferences = settings();
        fx(() -> {
            ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(theme);
            ((ComboBox<Double>) preferences.getScene().lookup("#scale-select")).setValue(scale);
            return null;
        });
        fire(preferences, "settings-apply");
        await(() -> fx(() -> !preferences.isShowing()));
    }

    private static void open(Harness harness,ProjectReference project)throws Exception {
        fx(()->{harness.window.openProject(project.rootPath());return null;});await(()->fx(()->harness.window.projectSession()!=null));
    }
    private static void closeProject(Harness harness)throws Exception {
        fx(()->{harness.window.requestCloseProject();return null;});await(()->fx(()->harness.window.projectSession()==null&&harness.window.launcherStage().isShowing()));
    }
    private static void altEnter(TextArea prompt){
        prompt.requestFocus();
        prompt.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,true,false));
    }
    @Test void acpSettingsLoginSendPermissionsDeleteAndCloseFollowTheSelectedChat()throws Exception {
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var project=catalog.createProject(new ProjectCreationRequest("ACP Game",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));known.remember(project);
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"),mapper);
        RuntimeSettingsStore runtimes=new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        var connection=new AtomicReference<p.studio.app.acp.CodexAcpConnection>();
        Path globalFile=temporary.resolve("ai-settings.json");
        var globals=new p.studio.core.project.preferences.JsonAgentSettingsStore(globalFile,mapper);
        var command=List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",System.getProperty("studio.test.classpath"),
                p.studio.app.acp.AcpFixture.class.getName(),"login-delayed-cancel");
        var legacy=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(project.rootPath().resolve(".studio/setup.json").toFile());
        legacy.putObject("acp").put("executable","/obsolete/npx").putArray("arguments");
        mapper.writeValue(project.rootPath().resolve(".studio/setup.json").toFile(),legacy);
        try(var h=harness(catalog,known,setups,windows,runtimes)){
            var initial=globals.load();
            fx(()->{h.window.setAgentSettings(globals,initial);h.window.setAgentConnections(root->{var c=new p.studio.app.acp.CodexAcpConnection(root,mapper);connection.set(c);return c;});
                h.window.openPreferences();return null;});var cancelled=settings();
            fx(()->{assertTrue(cancelled.getScene().lookup("#ai-connect").isDisabled());
                ((TextField)cancelled.getScene().lookup("#ai-executable")).setText("do-not-save");return null;});
            fire(cancelled,"settings-cancel");assertEquals(initial,globals.load());
            fx(()->{h.window.openPreferences();return null;});var draft=settings();
            fx(()->{((TextField)draft.getScene().lookup("#ai-executable")).setText(command.getFirst());
                ((TextArea)draft.getScene().lookup("#ai-arguments")).setText(String.join("\n",command.subList(1,command.size())));return null;});
            fire(draft,"settings-apply");await(()->fx(()->!draft.isShowing()));
            open(h,project);await(()->connection.get().status().state()==p.studio.api.ai.AgentConnection.State.CONNECTED);
            fx(()->{h.window.openProjectSettings(false);return null;});var projectSettings=settings();
            assertNull(fx(()->projectSettings.getScene().lookup("#ai-executable")),"ACP must not be configured per project");fire(projectSettings,"settings-cancel");
            fx(()->{h.window.openPreferences();return null;});var configuration=settings();
            await(()->fx(()->!configuration.getScene().lookup("#ai-login").isDisabled()));fire(configuration,"ai-login");
            await(()->connection.get().status().state()==p.studio.api.ai.AgentConnection.State.READY);
            assertEquals(command.getFirst(),globals.load().executable());
            fx(()->{((ScrollPane)((javafx.scene.layout.BorderPane)configuration.getScene().getRoot()).getCenter()).setVvalue(1);return null;});
            capture(configuration,"acp-connected-settings");fire(configuration,"settings-cancel");
            fire(h.stage,"ai-prompt-toggle");fire(h.stage,"ai-compact-new-chat");
            var selector=fx(()->(ComboBox<Object>)h.stage.getScene().lookup("#ai-chat-select"));var a=fx(selector::getValue);
            var prompt=fx(()->(TextArea)h.stage.getScene().lookup("#ai-prompt"));
            fx(()->{
                prompt.setText("first line");prompt.positionCaret(prompt.getLength());
                prompt.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
                assertEquals("first line\n",prompt.getText(),"Enter remains a newline");
                assertTrue(((Button)h.stage.getScene().lookup("#ai-send")).getTooltip().getText().contains("Alt+Enter"));
                prompt.setText("draft A · personagem");return null;
            });fire(h.stage,"ai-compact-new-chat");var b=fx(selector::getValue);
            fx(()->{prompt.setText("hold");altEnter(prompt);return null;});
            var tabs=fx(()->(TabPane)h.stage.getScene().lookup("#project-tabs"));
            await(()->fx(()->"ai-tab".equals(tabs.getSelectionModel().getSelectedItem().getId())&&prompt.getText().isEmpty()));
            fx(()->{selector.setValue(a);return null;});assertEquals("draft A · personagem",fx(prompt::getText));
            fx(()->{altEnter(prompt);assertEquals("draft A · personagem",prompt.getText(),"Unavailable send must preserve the draft without a newline");return null;});
            assertTrue(fx(()->((p.studio.ui.javafx.components.StudioConversation)h.stage.getScene().lookup("#ai-conversation")).conversation().items().isEmpty()));
            assertTrue(fx(()->((Label)h.stage.getScene().lookup("#ai-connection-status")).getText().contains("Chat 2")));
            fire(h.stage,"ai-cancel");await(()->Files.exists(project.rootPath().resolve("cancel.requested")));
            assertFalse(fx(()->h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            Files.writeString(project.rootPath().resolve("release.cancel"),"continue");
            await(()->fx(()->h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            fx(()->{selector.setValue(b);return null;});assertEquals("",fx(prompt::getText));
            assertTrue(fx(()->((p.studio.ui.javafx.components.StudioConversation)h.stage.getScene().lookup("#ai-conversation")).conversation().items().stream().anyMatch(i->i.state().equals("cancelled"))));
            fx(()->{
                altEnter(prompt);assertEquals("",prompt.getText(),"Empty prompt stays empty");
                assertTrue(h.stage.getScene().lookup("#ai-cancel").isDisabled());
                prompt.setText("reject");altEnter(prompt);return null;
            });
            await(()->fx(()->((Label)h.stage.getScene().lookup("#ai-activity")).getText().contains("fixture rejection")));
            assertEquals("reject",fx(prompt::getText));
            fx(()->{prompt.setText("permission");return null;});fire(h.stage,"ai-send");
            await(()->fx(()->Window.getWindows().stream().anyMatch(w->w.isShowing()&&w.getScene().lookup("#ai-permission-dialog")!=null)));
            var permission=chatDialog("ai-permission-dialog");capture(permission,"acp-explicit-permission");
            fx(()->{var pane=(DialogPane)permission.getScene().lookup("#ai-permission-dialog");
                ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();return null;});
            await(()->fx(()->h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            assertTrue(Files.readString(project.rootPath().resolve("permission.json")).contains("cancelled"));
            fx(()->{prompt.setText("tools");return null;});fire(h.stage,"ai-send");
            await(()->fx(()->h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            await(()->fx(()->{
                var conversation=(p.studio.ui.javafx.components.StudioConversation)h.stage.getScene().lookup("#ai-conversation");
                return conversation.conversation().items().stream().anyMatch(i->i.toolId().equals("t1")&&i.state().equals("completed")&&i.title().equals("Read config")&&i.text().equals("configuration"));
            }));
            capture(h.stage,"acp-structured-conversation-fixture");
            fx(()->{prompt.setText("hold");return null;});fire(h.stage,"ai-send");await(()->fx(()->prompt.getText().isEmpty()));
            chatAction(h.stage,"ai-compact-delete-chat");fire(chatDialog("ai-delete-dialog"),"ai-dialog-confirm");
            await(()->Files.exists(project.rootPath().resolve("cancel.requested")));
            assertEquals(2,fx(()->selector.getItems().size()),"Delete must wait for cancellation to finish");
            Files.writeString(project.rootPath().resolve("release.cancel"),"continue");await(()->fx(()->selector.getItems().size()==1));
            assertEquals(a,fx(selector::getValue));assertEquals("draft A · personagem",fx(prompt::getText));
            fx(()->{prompt.setText("hold");return null;});fire(h.stage,"ai-send");await(()->fx(()->prompt.getText().isEmpty()));
            capture(h.stage,"acp-live-conversation-fixture");
            fx(()->{h.window.requestCloseProject();return null;});await(()->Files.exists(project.rootPath().resolve("cancel.requested")));
            assertNotNull(fx(h.window::projectSession),"Project stays owned until the agent stops");
            Files.writeString(project.rootPath().resolve("release.cancel"),"continue");
            await(()->fx(()->h.window.projectSession()==null&&h.window.launcherStage().isShowing()));
            assertEquals(p.studio.api.ai.AgentConnection.State.CLOSED,connection.get().status().state());
            assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(project.rootPath().resolve("parent.pid")))).map(ProcessHandle::isAlive).orElse(false));
            open(h,project);fire(h.stage,"ai-prompt-toggle");
            assertEquals(0,fx(()->((ComboBox<?>)h.stage.getScene().lookup("#ai-chat-select")).getItems().size()));
            assertEquals(command.getFirst(),globals.load().executable());closeProject(h);
            var second=catalog.createProject(new ProjectCreationRequest("Second ACP Game",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
            open(h,second);await(()->connection.get().status().state()==p.studio.api.ai.AgentConnection.State.CONNECTED);
            assertFalse(mapper.readTree(second.rootPath().resolve(".studio/setup.json").toFile()).has("acp"));
            assertEquals(command.getFirst(),globals.load().executable());
        }
        try(var restarted=harness(catalog,known,setups,windows,runtimes)){
            var reloaded=new p.studio.core.project.preferences.JsonAgentSettingsStore(globalFile,mapper);var initial=reloaded.load();
            fx(()->{restarted.window.setAgentSettings(reloaded,initial);restarted.window.setAgentConnections(root->{var c=new p.studio.app.acp.CodexAcpConnection(root,mapper);connection.set(c);return c;});return null;});
            open(restarted,project);await(()->connection.get().status().state()==p.studio.api.ai.AgentConnection.State.CONNECTED);
            assertEquals(command.getFirst(),reloaded.load().executable());
        }
    }
    @Test void codeWorkspaceBelongsToTheOpenProjectWindow() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Code window", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var second = catalog.createProject(new ProjectCreationRequest("Another code window", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) { }
        };
        Path source = first.rootPath().resolve("src/probe.pbs");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// untouched");
        var manifest = first.rootPath().resolve("prometeu.json");
        var before = Files.readString(manifest);
        var generated = first.rootPath().resolve(".workspace");
        List<Path> workspaceBefore;
        try (var entries = Files.walk(generated)) {
            workspaceBefore = entries.sorted().toList();
        }
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            assertNull(fx(() -> h.window.launcherStage().getScene().lookup("#code-workspace")));
            open(h, first);
            fx(() -> {
                final var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                return null;
            });
            await(() -> fx(() -> codeFooter(h.stage.getScene()).getText().equals("Files · Sources unavailable")));
            var original = fx(() -> {
                var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                var code = tabWithId(tabs, "code-tab");
                assertEquals("CODE", code.getUserData());
                for (String id : List.of("code-tab", "arenas-tab", "prefabs-tab", "ai-tab", "gameplay-tab", "code-tab")) {
                    var tab = tabWithId(tabs, id);
                    tabs.getSelectionModel().select(tab);
                    assertSame(tab, tabs.getSelectionModel().getSelectedItem());
                }
                assertSame(code.getContent(), h.stage.getScene().lookup("#code-workspace"));
                var workspace = code.getContent();
                var canvas = workspace.lookup("#code-canvas");
                assertNotNull(workspace.lookup("#code-sources-notice"));
                assertNotNull(workspace.lookup("#code-documents-notice"));
                assertEquals(2, ((TreeView<?>) workspace.lookup("#code-bundled-sources-tree")).getRoot().getChildren().size());
                assertEquals("Files · Sources unavailable", codeFooter(h.stage.getScene()).getText());
                assertCentralToolbar(h.stage.getScene(), false);
                var commands = workspace.lookup("#code-command-bar");
                for (String name : List.of("open", "save", "saveAll", "copy", "paste", "clipboard", "format", "debug")) {
                    var button = (Button) commands.lookup("#code-command-" + name);
                    assertNotNull(button, name);
                    assertTrue(button.isDisabled(), name);
                    assertTrue(button.getText().isEmpty(), name);
                    assertNotNull(button.getGraphic(), name);
                    String help = switch (name) {
                        case "save" -> "Ctrl+S";
                        case "saveAll" -> "Ctrl+Shift+S";
                        default -> "currently unavailable";
                    };
                    assertTrue(button.getTooltip().getText().contains(help), name);
                }
                var columns = (SplitPane) workspace.lookup("#code-split");
                var left = (SplitPane) workspace.lookup("#code-sidebar");
                var editor = columns.getItems().get(1);
                var files = (ToggleButton) workspace.lookup("#code-show-sources");
                var dependencies = (ToggleButton) workspace.lookup("#code-show-dependencies");
                files.fire();
                assertEquals(List.of("code-dependencies-panel"), left.getItems().stream().map(Node::getId).toList());
                dependencies.fire();
                assertEquals(List.of(editor), columns.getItems());
                assertNotNull(workspace.lookup("#code-left-rail"));
                assertNotNull(workspace.lookup("#code-right-rail"));
                files.fire();
                dependencies.fire();
                assertEquals(List.of("code-sources-panel", "code-dependencies-panel"),
                        left.getItems().stream().map(Node::getId).toList());
                ((ToggleButton) workspace.lookup("#code-show-right-top")).fire();
                ((ToggleButton) workspace.lookup("#code-show-right-bottom")).fire();
                var right = (SplitPane) columns.getItems().getLast();
                assertEquals(List.of("code-right-top", "code-right-bottom"),
                        right.getItems().stream().map(Node::getId).toList());
                ((ToggleButton) workspace.lookup("#code-show-right-top")).fire();
                assertEquals(List.of("code-right-bottom"), right.getItems().stream().map(Node::getId).toList());
                ((ToggleButton) workspace.lookup("#code-show-right-bottom")).fire();
                assertFalse(columns.getItems().contains(right));
                assertSame(canvas, workspace.lookup("#code-canvas"));
                return code.getContent();
            });
            capture(h.stage, "code-project-unavailable");
            fx(() -> { h.window.openPreferences(); return null; });
            Stage preferences = settings();
            fx(() -> {
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                selectLayoutFixtureScale(preferences, 2.0);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            fx(() -> {
                h.stage.setWidth(680);
                h.stage.setHeight(480);
                var scene = h.stage.getScene();
                var sidebarButton = (ToggleButton) scene.lookup("#code-show-dependencies");
                assertTrue(sidebarButton.isSelected());
                assertEquals("Dependências", sidebarButton.getAccessibleText());
                assertEquals("Dependências", sidebarButton.getTooltip().getText());
                assertEquals(2, ((TreeView<?>) scene.lookup("#code-bundled-sources-tree")).getRoot().getChildren().size());
                return null;
            });
            capture(h.stage, "code-project-unavailable-light-pt-compact");
            fx(() -> {
                var scene = h.stage.getScene();
                var columns = (SplitPane) scene.lookup("#code-split");
                assertEquals(.15, columns.getDividerPositions()[0], .02, "Compact Code uses the 15% default too");
                dragCodeDivider(h.stage, "code-split", 0, .43);
                return null;
            });
            fx(() -> {
                var scene = h.stage.getScene();
                var scroll = (ScrollPane) scene.lookup("#ai-tab-page");
                assertTrue(scroll.getContent().getLayoutBounds().getHeight() > scroll.getViewportBounds().getHeight(),
                        "A compact 200% window must give Code vertical scrolling");
                {
                    var detail = (Label) scene.lookup("#code-documents-notice").lookup(".code-notice-detail");
                    var bounds = detail.localToScene(detail.getLayoutBounds());
                    assertTrue(bounds.getWidth() > 0 && bounds.getHeight() > 0);
                    assertTrue(bounds.getMaxX() <= scene.getWidth() + 1);
                    assertTrue(detail.getText().contains("ainda não está ativa"));
                    var renderedText = (javafx.scene.text.Text) detail.lookup(".text");
                    assertEquals(detail.getText(), renderedText.getText(),
                            "The label skin must retain the complete bound text");
                    assertTrue(detail.getHeight() + 1 >= detail.prefHeight(detail.getWidth()),
                            "Wrapping must retain the full notice text without ellipsis");
                }
                assertTrue(scene.lookup("#studio-footer-bar").isVisible());
                return null;
            });
            captureCodeNoticeLine(h.stage, "code-documents-notice", false, "code-project-unavailable-light-pt-compact-scrolled");
            captureCodeNoticeLine(h.stage, "code-documents-notice", true, "code-project-unavailable-light-pt-compact-end");
            closeProject(h);
            assertNull(fx(() -> original.getScene()));
            assertEquals("// untouched", Files.readString(source));
            assertEquals(before, Files.readString(manifest));
            try (var entries = Files.walk(generated)) {
                assertEquals(workspaceBefore, entries.sorted().toList());
            }
            open(h, second);
            fx(() -> {
                var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                var code = tabWithId(tabs, "code-tab");
                tabs.getSelectionModel().select(code);
                assertNotSame(original, code.getContent());
                return null;
            });
        }
    }

    @Test void codeLayoutPersistsAllAdjustableDividersPerProject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Code layout alpha", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var second = catalog.createProject(new ProjectCreationRequest("Code layout beta", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var store = new ProjectLocalStudioStateStore(mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) { }
        };
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(ProjectLocalStudioState.CodeLayout.DEFAULT, h.stage);
            capture(h.stage, "code-project-layout-default");

            var firstLayout = fx(() -> {
                dragCodeDivider(h.stage, "code-split", 0, .25);
                assertEquals(.15, h.window.projectSession().projectLocalStudioState().codeLayout().rightWidth(), 0);
                dragCodeDivider(h.stage, "code-split", 1, .77);
                dragCodeDivider(h.stage, "code-sidebar", 0, .59);
                dragCodeDivider(h.stage, "code-right-sidebar", 0, .63);
                dragCodeDivider(h.stage, "code-editor-dock", 0, .63);
                dragCodeDivider(h.stage, "code-lower-dock", 0, .43);
                double lower = h.window.projectSession().projectLocalStudioState().codeLayout().lowerDivider();
                dragCodeDivider(h.stage, "code-analysis-panel", 0, .38);
                assertEquals(lower, h.window.projectSession().projectLocalStudioState().codeLayout().lowerDivider(), 0);
                dragCodeDivider(h.stage, "code-problems-dock", 0, .66);
                assertEquals(lower, h.window.projectSession().projectLocalStudioState().codeLayout().lowerDivider(), 0);
                return h.window.projectSession().projectLocalStudioState().codeLayout();
            });
            assertCodeLayoutNear(new ProjectLocalStudioState.CodeLayout(.25, .23, .59, .63, .63, .43, .38, .66),
                    firstLayout, .04);
            await(() -> firstLayout.equals(store.load(first).codeLayout()));
            fx(() -> {
                h.stage.setWidth(680);
                h.stage.setHeight(480);
                h.stage.getScene().getRoot().layout();
                for (String view : List.of("sources", "dependencies", "right-top", "right-bottom", "analysis", "logs", "problems")) {
                    ((ToggleButton) h.stage.getScene().lookup("#code-show-" + view)).fire();
                }
                assertEquals(firstLayout, h.window.projectSession().projectLocalStudioState().codeLayout(),
                        "Window constraints and removed docks are not divider gestures");
                return null;
            });
            closeProject(h);
            assertEquals(firstLayout, store.load(first).codeLayout());
            open(h, first);
            fx(() -> {
                h.stage.setWidth(1250);
                h.stage.setHeight(960);
                return null;
            });
            // A reopened project starts at the saved compact width before the native resize settles.
            await(() -> fx(() -> h.stage.getScene().getWidth() >= 1200 && h.stage.getScene().getHeight() >= 850));
            showCodeDividers(h.stage);
            try {
                await(() -> fx(() -> {
                    final var columns = (SplitPane) h.stage.getScene().lookup("#code-split");
                    return Math.abs(firstLayout.leftWidth() - columns.getDividerPositions()[0]) <= .035;
                }));
            } catch (AssertionError timeout) {
                final var rendered = fx(() -> {
                    final var scene = h.stage.getScene();
                    final var columns = (SplitPane) scene.lookup("#code-split");
                    return "scene " + scene.getWidth() + "×" + scene.getHeight() + ", panel " + columns.getWidth()
                            + "×" + columns.getHeight() + " with dividers " + Arrays.toString(columns.getDividerPositions());
                });
                throw new AssertionError("Saved Code layout did not return after reopening at desktop size: " + rendered, timeout);
            }
            assertRenderedCodeLayout(firstLayout, h.stage);
            capture(h.stage, "code-project-layout-restored");
            closeProject(h);

            open(h, second);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(ProjectLocalStudioState.CodeLayout.DEFAULT, h.stage);
            var secondLayout = fx(() -> {
                dragCodeDivider(h.stage, "code-split", 1, .81);
                dragCodeDivider(h.stage, "code-analysis-panel", 0, .61);
                dragCodeDivider(h.stage, "code-problems-dock", 0, .52);
                var preferred = h.window.projectSession().projectLocalStudioState().codeLayout();
                var workspace = h.stage.getScene().lookup("#code-workspace");
                assertEquals(.19, preferred.rightWidth(), .02);
                assertEquals(.15, preferred.leftWidth(), 0);
                assertEquals(.61, preferred.stackMemoryDivider(), .02);
                assertEquals(.52, preferred.problemsDivider(), .02);
                h.window.requestCloseProject();
                assertTrue(workspace.isDisabled(), "Closing disables new divider gestures before the save");
                return preferred;
            });
            await(() -> fx(() -> h.window.projectSession() == null && h.window.launcherStage().isShowing()));
            assertEquals(secondLayout, store.load(second).codeLayout(), "Close saves a gesture before autosave fires");
            assertEquals(firstLayout, store.load(first).codeLayout());
            open(h, second);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(secondLayout, h.stage);
        }
    }

    @Test void codeAndGameplayShowTheSameProjectLogsWithIndependentFilters() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Shared logs", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var second = catalog.createProject(new ProjectCreationRequest("Separate logs", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return null; }
            public void save(String path) { }
        };
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            var execution = fx(() -> h.window.projectSession().executionSession());
            execution.appendRuntimeLog(ExecutionLogSeverity.INFO, "retained first message");
            execution.appendRuntimeLog(ExecutionLogSeverity.WARN, "different message");
            var gameplayTable = fx(() -> {
                var scene = h.stage.getScene();
                var table = (TableView<?>) scene.lookup("#execution-log-table");
                assertNotNull(table);
                assertNull(scene.lookup("#code-execution-logs"));
                return table;
            });
            await(() -> fx(() -> logMessages(gameplayTable).equals(List.of("retained first message", "different message"))));
            fx(() -> {
                h.stage.setWidth(1250);
                h.stage.setHeight(960);
                var scene = h.stage.getScene();
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                ((ToggleButton) scene.lookup("#code-show-analysis")).fire();
                return null;
            });
            fire(h.stage, "code-show-logs");
            await(() -> fx(() -> {
                var root = h.stage.getScene().getRoot();
                root.applyCss();
                root.layout();
                return root.lookup("#code-execution-log-table") != null;
            }));
            var codeTable = fx(() -> {
                var scene = h.stage.getScene();
                var game = tabWithId((TabPane) scene.lookup("#project-tabs"), "gameplay-tab").getContent();
                var gameConsole = game.lookup("#execution-logs");
                var codeConsole = scene.lookup("#code-execution-logs");
                assertNotNull(gameConsole);
                assertNotNull(codeConsole);
                assertNotSame(gameConsole, codeConsole);
                assertSame(gameConsole.getClass(), codeConsole.getClass());
                assertSame(codeConsole, ((ScrollPane) scene.lookup("#code-logs-scroll")).getContent());
                return (TableView<?>) codeConsole.lookup("#code-execution-log-table");
            });
            await(() -> fx(() -> logMessages(codeTable).equals(logMessages(gameplayTable))));
            capture(h.stage, "code-shared-logs-and-analysis");
            fx(() -> {
                codeTable.scrollToColumnIndex(4);
                return null;
            });
            captureLogTable(h.stage, "code-logs-scroll", codeTable, "code-shared-logs-table");
            fx(() -> {
                var scene = h.stage.getScene();
                var analysis = (SplitPane) scene.lookup("#code-analysis-panel");
                assertEquals(List.of("code-stack-panel", "code-memory-panel"),
                        analysis.getItems().stream().map(Node::getId).toList());
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "gameplay-tab"));
                return null;
            });
            captureLogTable(h.stage, "gameplay-execution-panel", gameplayTable, "gameplay-shared-logs-table");
            fx(() -> {
                var scene = h.stage.getScene();
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                ((TextField) scene.lookup("#code-execution-log-search")).setText("retained");
                return null;
            });
            await(() -> fx(() -> logMessages(codeTable).equals(List.of("retained first message"))));
            assertEquals(List.of("retained first message", "different message"), fx(() -> logMessages(gameplayTable)));
            fire(h.stage, "code-show-logs");
            assertNull(fx(() -> h.stage.getScene().lookup("#code-execution-logs")));
            execution.appendRuntimeLog(ExecutionLogSeverity.INFO, "retained while hidden");
            await(() -> fx(() -> logMessages(gameplayTable)
                    .equals(List.of("retained first message", "different message", "retained while hidden"))));
            assertEquals(List.of("retained first message"), fx(() -> logMessages(codeTable)));
            fire(h.stage, "code-show-logs");
            await(() -> fx(() -> logMessages(codeTable).equals(List.of("retained first message", "retained while hidden"))));
            closeProject(h);

            open(h, second);
            showCodeDividers(h.stage);
            await(() -> fx(() -> h.stage.getScene().lookup("#code-execution-log-health") instanceof Label health
                    && !health.getText().isBlank()));
            fx(() -> {
                var scene = h.stage.getScene();
                var clean = (TableView<?>) scene.lookup("#code-execution-log-table");
                assertNotSame(codeTable, clean);
                assertTrue(logMessages(clean).isEmpty());
                assertTrue(((TextField) scene.lookup("#code-execution-log-search")).getText().isEmpty());
                return null;
            });
        }
    }

    private static void captureLogTable(Stage stage, String scrollId, TableView<?> table, String filename)
            throws Exception {
        for (int attempt = 0; attempt < 8; attempt++) {
            boolean reached = fx(() -> {
                var scene = stage.getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var scroll = (ScrollPane) scene.lookup("#" + scrollId);
                var viewport = scroll.lookup(".viewport");
                var viewBounds = viewport.localToScene(viewport.getLayoutBounds());
                var tableBounds = table.localToScene(table.getLayoutBounds());
                double visibleHeight = Math.min(viewBounds.getMaxY(), tableBounds.getMaxY())
                        - Math.max(viewBounds.getMinY(), tableBounds.getMinY());
                if (visibleHeight >= 80) {
                    writeCapture(stage, filename, scene.snapshot(null));
                    return true;
                }
                double excess = scroll.getContent().getLayoutBounds().getHeight() - scroll.getViewportBounds().getHeight();
                assertTrue(excess > 0, "The log table must fit or the scroll panel must permit scrolling");
                double distance = tableBounds.getCenterY() - viewBounds.getCenterY();
                double delta = distance / excess * (scroll.getVmax() - scroll.getVmin());
                scroll.setVvalue(Math.clamp(scroll.getVvalue() + delta, scroll.getVmin(), scroll.getVmax()));
                return false;
            });
            if (reached) {
                return;
            }
            Thread.sleep(100);
        }
        fail("At least 80px of the log table must be reachable inside " + scrollId);
    }

    private static List<String> logMessages(TableView<?> table) {
        var message = table.getColumns().stream().filter(column -> "Message".equals(column.getText()))
                .findFirst().orElseThrow();
        var messages = new ArrayList<String>();
        for (int i = 0; i < table.getItems().size(); i++) {
            messages.add((String) message.getCellData(i));
        }
        return messages;
    }

    private static void showCodeDividers(Stage stage) throws Exception {
        fx(() -> {
            stage.setWidth(1250);
            stage.setHeight(960);
            var scene = stage.getScene();
            var tabs = (TabPane) scene.lookup("#project-tabs");
            tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
            for (String view : List.of("right-top", "right-bottom", "analysis", "logs", "problems")) {
                ((ToggleButton) scene.lookup("#code-show-" + view)).fire();
            }
            return null;
        });
        await(() -> fx(() -> {
            var root = stage.getScene().getRoot();
            root.applyCss();
            root.layout();
            return ((SplitPane) root.lookup("#code-lower-dock")).getWidth() > 0;
        }));
    }

    private static void assertRenderedCodeLayout(ProjectLocalStudioState.CodeLayout expected, Stage stage) throws Exception {
        var rendered = fx(() -> {
            var scene = stage.getScene();
            double[] positions = ((SplitPane) scene.lookup("#code-split")).getDividerPositions();
            return new ProjectLocalStudioState.CodeLayout(positions[0], 1 - positions[1],
                    ((SplitPane) scene.lookup("#code-sidebar")).getDividerPositions()[0],
                    ((SplitPane) scene.lookup("#code-right-sidebar")).getDividerPositions()[0],
                    ((SplitPane) scene.lookup("#code-editor-dock")).getDividerPositions()[0],
                    ((SplitPane) scene.lookup("#code-lower-dock")).getDividerPositions()[0],
                    ((SplitPane) scene.lookup("#code-analysis-panel")).getDividerPositions()[0],
                    ((SplitPane) scene.lookup("#code-problems-dock")).getDividerPositions()[0]);
        });
        assertCodeLayoutNear(expected, rendered, .035);
    }

    private static void assertCodeLayoutNear(ProjectLocalStudioState.CodeLayout expected,
            ProjectLocalStudioState.CodeLayout actual, double tolerance) {
        assertAll(
                () -> assertEquals(expected.leftWidth(), actual.leftWidth(), tolerance, "Left width"),
                () -> assertEquals(expected.rightWidth(), actual.rightWidth(), tolerance, "Right width"),
                () -> assertEquals(expected.leftDivider(), actual.leftDivider(), tolerance, "Left upper/lower"),
                () -> assertEquals(expected.rightDivider(), actual.rightDivider(), tolerance, "Right upper/lower"),
                () -> assertEquals(expected.editorDivider(), actual.editorDivider(), tolerance, "Editor/lower"),
                () -> assertEquals(expected.lowerDivider(), actual.lowerDivider(), tolerance, "Analysis/logs"),
                () -> assertEquals(expected.stackMemoryDivider(), actual.stackMemoryDivider(), tolerance, "Stack/memory"),
                () -> assertEquals(expected.problemsDivider(), actual.problemsDivider(), tolerance, "Problems width"));
    }

    private static void dragCodeDivider(Stage stage, String id, int index, double fraction) {
        var root = stage.getScene().getRoot();
        root.applyCss();
        root.layout();
        var split = (SplitPane) root.lookup("#" + id);
        boolean horizontal = split.getOrientation() == javafx.geometry.Orientation.HORIZONTAL;
        var divider = split.lookupAll(".split-pane-divider").stream()
                .filter(node -> node.getParent() == split)
                .sorted(Comparator.comparingDouble(node -> horizontal
                        ? node.getBoundsInParent().getCenterX() : node.getBoundsInParent().getCenterY()))
                .skip(index).findFirst().orElseThrow();
        var start = divider.localToScene(divider.getBoundsInLocal().getCenterX(), divider.getBoundsInLocal().getCenterY());
        var end = split.localToScene(horizontal ? split.getWidth() * fraction : split.getWidth() / 2,
                horizontal ? split.getHeight() / 2 : split.getHeight() * fraction);
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_PRESSED, start, true));
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_DRAGGED, end, true));
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_RELEASED, end, false));
    }

    private static MouseEvent codeDividerEvent(javafx.event.EventType<MouseEvent> type,
            javafx.geometry.Point2D position, boolean pressed) {
        return new MouseEvent(type, position.getX(), position.getY(), position.getX(), position.getY(),
                MouseButton.PRIMARY, 1, false, false, false, false, pressed, false, false, true, false, false, null);
    }

    private static void captureCodeNoticeLine(Stage stage, String id, boolean last, String file) throws Exception {
        String[] geometry = {""};
        for (int attempt = 0; attempt < 8; attempt++) {
            boolean diagnostic = attempt == 7;
            boolean reached = fx(() -> {
                var scene = stage.getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var scroll = (ScrollPane) scene.lookup("#ai-tab-page");
                var viewport = scroll.lookup(".viewport");
                var visible = viewport.localToScene(viewport.getBoundsInLocal());
                var label = (Label) scene.lookup("#" + id).lookup(".code-notice-detail");
                var text = (javafx.scene.text.Text) label.lookup(".text");
                assertNotNull(text, "The notice label must render text");
                var bounds = text.localToScene(text.getBoundsInLocal());
                double lineHeight = text.getFont().getSize() * 1.3;
                double from = last ? bounds.getMaxY() - lineHeight : bounds.getMinY();
                double to = last ? bounds.getMaxY() : bounds.getMinY() + lineHeight;
                var workspace = (javafx.scene.layout.Region) scene.lookup("#code-workspace");
                var wrapper = (javafx.scene.layout.Region) workspace.getParent();
                var tabs = (TabPane) scene.lookup("#project-tabs");
                geometry[0] = id + " line " + from + ".." + to + ", viewport " + visible + ", scroll " + scroll.getVvalue()
                        + ", workspace height/min " + workspace.getHeight() + "/" + workspace.getMinHeight()
                        + ", wrapper height/min " + wrapper.getHeight() + "/" + wrapper.minHeight(-1)
                        + ", tabs height/min " + tabs.getHeight() + "/" + tabs.minHeight(-1);
                if (from >= visible.getMinY() && to <= visible.getMaxY()) {
                    var image = scene.snapshot(null);
                    if (containsNoticeInk(image, bounds, from, to, (javafx.scene.paint.Color) text.getFill())) {
                        writeCapture(stage, file, image);
                        return true;
                    }
                    geometry[0] += ", no rendered text in expected line";
                }
                if (diagnostic) {
                    var clips = new ArrayList<String>();
                    for (Node owner = text; owner != null; owner = owner.getParent()) {
                        if (owner.getClip() != null) {
                            var clip = owner.localToScene(owner.getClip().getBoundsInParent());
                            clips.add(owner.getClass().getSimpleName() + "/" + owner.getId() + ": " + clip);
                        }
                    }
                    geometry[0] += ", clips=" + clips;
                    writeCapture(stage, file + "-diagnostic", scene.snapshot(null));
                }
                double excess = tabs.getHeight() - scroll.getViewportBounds().getHeight();
                assertTrue(excess > 0, geometry[0]);
                double distance = (from + to) / 2 - visible.getCenterY();
                scroll.setVvalue(Math.clamp(scroll.getVvalue() + distance / excess, 0, 1));
                return false;
            });
            if (reached) {
                return;
            }
            Thread.sleep(100);
        }
        fail((last ? "Last" : "First") + " line must be rendered inside the scroll viewport. " + geometry[0]);
    }

    private static boolean containsNoticeInk(javafx.scene.image.WritableImage image, javafx.geometry.Bounds text,
            double from, double to, javafx.scene.paint.Color expected) {
        var pixels = image.getPixelReader();
        int matches = 0;
        for (int y = Math.max(0, (int) Math.ceil(from)); y < Math.min(to, image.getHeight()); y++) {
            for (int x = Math.max(0, (int) Math.ceil(text.getMinX())); x < Math.min(text.getMaxX(), image.getWidth()); x++) {
                var pixel = pixels.getColor(x, y);
                if (Math.abs(pixel.getRed() - expected.getRed()) < .025
                        && Math.abs(pixel.getGreen() - expected.getGreen()) < .025
                        && Math.abs(pixel.getBlue() - expected.getBlue()) < .025 && ++matches >= 12) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test void codePreviewShowsItsPresentationStates() throws Exception {
        fx(() -> {
            var stage = new Stage();
            try (var appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
                    p.studio.ui.javafx.i18n.Messages.load(System.err::println),
                    FontResources.load(System.err::println), value -> { })) {
                var preview = new p.studio.ui.javafx.code.CodeWorkspacePreview(appearance);
                appearance.attach(preview);
                stage.setScene(new javafx.scene.Scene(preview, 680, 480));
                stage.show();
                preview.applyCss();
                preview.layout();
                var states = (ComboBox<?>) preview.lookup("#code-preview-state");
                var documents = preview.lookup("#code-documents-notice");
                var toolbar = preview.lookup("#code-command-bar");
                String[] expected = {"No documents open", "Opening document",
                        "Document could not be opened", "No documents open"};
                for (int i = 0; i < expected.length; i++) {
                    states.getSelectionModel().select(i);
                    assertSame(documents, preview.lookup("#code-documents-notice"));
                    assertSame(toolbar, preview.lookup("#code-command-bar"));
                    assertCentralToolbar(stage.getScene(), false);
                    assertTrue(documents.lookupAll(".label").stream()
                            .filter(Label.class::isInstance).map(Label.class::cast)
                            .anyMatch(label -> label.getText().equals(expected[states.getSelectionModel().getSelectedIndex()])));
                    assertEquals(i == 1, documents.lookup(".progress-indicator").isVisible());
                }
            } finally {
                stage.hide();
            }
            return null;
        });
    }

    private static Tab tabWithId(TabPane tabs, String id) {
        return tabs.getTabs().stream().filter(tab -> id.equals(tab.getId())).findFirst().orElseThrow();
    }

    @Test void projectChromeKeepsEqualStripsAndContextualFooterAcrossThemesAndScales()throws Exception{
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var project=catalog.createProject(new ProjectCreationRequest("A long project name to exercise ellipsis",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));known.remember(project);
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"),mapper);
        RuntimeSettingsStore runtimes=new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        try(var h=harness(catalog,known,setups,windows,runtimes)){
            open(h,project);
            for(Theme theme:Theme.values())for(StudioLanguage language:StudioLanguage.values())for(double scale:new double[]{1,2}){
                fx(()->{h.window.openPreferences();return null;});Stage preferences=settings();
                fx(()->{((ComboBox<Theme>)preferences.getScene().lookup("#theme-select")).setValue(theme);
                    ((ComboBox<StudioLanguage>)preferences.getScene().lookup("#language-select")).setValue(language);
                    selectLayoutFixtureScale(preferences, scale);return null;});
                fire(preferences,"settings-apply");await(()->fx(()->!preferences.isShowing()));
                for(double width:new double[]{1200,680}){
                    fx(()->{h.stage.setWidth(width);h.stage.setHeight(width==680?480:850);return null;});
                    capture(h.stage,"chrome-"+theme+"-"+language+"-"+scale+"-"+width);
                    fx(()->{var scene=h.stage.getScene();var header=(javafx.scene.layout.Region)scene.lookup("#studio-header");var footer=(javafx.scene.layout.Region)scene.lookup("#studio-footer-bar");
                        assertEquals(header.getHeight(),footer.getHeight(),.1);
                        assertEquals(scene.getHeight(),footer.localToScene(0,footer.getHeight()).getY(),1);
                        var play=scene.lookup("#play").localToScene(scene.lookup("#play").getBoundsInLocal());
                        var pause=scene.lookup("#pause").localToScene(scene.lookup("#pause").getBoundsInLocal());
                        assertEquals(scene.getWidth()-12,pause.getMaxX(),1);
                        var navigation=scene.lookup("#studio-menus").localToScene(scene.lookup("#studio-menus").getBoundsInLocal());
                        assertTrue(navigation.getMaxY()<=play.getMinY()||navigation.getMaxX()+12<=play.getMinX(),"Menus and execution must not overlap");
                        assertTrue(play.getMinX()>=0&&pause.getMaxX()<=scene.getWidth());
                        assertTrue(header.localToScene(0,0).getY()>=play.getMaxY());
                        var workspace=(javafx.scene.layout.Region)scene.lookup("#empty-workspace");
                        var workspaceBounds=workspace.localToScene(workspace.getBoundsInLocal());
                        double above=workspaceBounds.getMinY()-header.localToScene(0,header.getHeight()).getY();
                        double below=footer.localToScene(0,0).getY()-workspaceBounds.getMaxY();
                        assertTrue(above>0&&below>0,"Workspace needs breathing room above and below");
                        assertEquals(above,below,1,"Workspace must have balanced vertical spacing");
                        assertNull(workspace.getShape(),"Workspace must not have the outer decorative silhouette");
                        assertTrue(workspace.getBorder()==null||workspace.getBorder().getStrokes().isEmpty(),"Workspace must not draw an outer border");
                        assertTrue(workspace.getBackground()==null||workspace.getBackground().getFills().size()<=1,"Workspace must not retain the layered panel bevel");
                        var menu=((MenuBar)scene.lookup("#studio-menus")).getMenus().getFirst();assertEquals("Prometeu Studio",menu.getText());assertNotNull(menu.getGraphic());
                        var tabs=(TabPane)scene.lookup("#project-tabs");assertTrue(tabs.getStyleClass().contains("studio-tabs"));
                        assertUniformTabs(tabs);
                        assertTrue(tabs.lookupAll(".tab").stream().filter(n->n instanceof javafx.scene.layout.Region).allMatch(n->((javafx.scene.layout.Region)n).getShape()!=null));
                        var split=(SplitPane)scene.lookup("#gameplay-split");assertSame(split,tabs.getTabs().getFirst().getContent());
                        assertEquals(javafx.geometry.Orientation.VERTICAL,split.getOrientation());
                        assertNotNull(split.lookup("#execution-logs"));assertNotNull(split.lookup("#play-viewport"));
                        var outline=scene.lookup("#tab-content-outline");assertTrue(outline.isVisible());
                        assertTrue(outline.isMouseTransparent());assertFalse(outline.isManaged());
                        var frame=outline.localToScene(outline.getBoundsInLocal());
                        var contents=split.localToScene(split.getLayoutBounds());
                        assertTrue(frame.getMinX()<=contents.getMinX()&&frame.getMaxX()>=contents.getMaxX(),"Frame must span the content width");
                        assertTrue(frame.getMinY()<=contents.getMinY()&&frame.getMaxY()>=contents.getMaxY(),"Frame must enclose game and logs");
                        return null;});
                    if ((width == 1200 && scale == 1 && language == StudioLanguage.ENGLISH && theme == Theme.DARK)
                            || (language == StudioLanguage.PORTUGUESE && theme == Theme.LIGHT &&
                                (width == 1200 && scale == 1 || width == 680 && scale == 2))) {
                        verifyArenasTab(h.stage, language, width == 680);
                    }
                }
            }
            var unknown=fx(()->{var tabs=(TabPane)h.stage.getScene().lookup("#project-tabs");var footer=(p.studio.ui.javafx.shell.TabStatusFooter)h.stage.getScene().lookup("#studio-footer");
                var empty=new Tab("Fixture view");tabs.getTabs().add(empty);tabs.getSelectionModel().select(empty);assertEquals("",footer.getText());
                var information=new javafx.beans.property.SimpleStringProperty("Fixture status");footer.information(empty,information);assertEquals("Fixture status",footer.getText());
                information.set("Updated status");assertEquals("Updated status",footer.getText());return empty;});
            capture(h.stage,"empty-tab");
            fx(()->{assertFalse(h.stage.getScene().lookup("#tab-content-outline").isVisible(),"Empty tab must not keep the previous outline");
                ((TabPane)h.stage.getScene().lookup("#project-tabs")).getTabs().remove(unknown);
                ((TabPane)h.stage.getScene().lookup("#project-tabs")).getSelectionModel().selectFirst();
                assertTrue(((Label)h.stage.getScene().lookup("#studio-footer")).getText().startsWith("Gameplay"));return null;});
            capture(h.stage,"restored-gameplay-tab");
            assertTrue(fx(()->h.stage.getScene().lookup("#tab-content-outline").isVisible()));
            var execution=fx(()->h.window.projectSession().executionSession());
            fx(()->{execution.beginPreparationCycle();execution.transitionToConnecting();execution.transitionToRunning();return null;});
            await(()->fx(()->((ToggleButton)h.stage.getScene().lookup("#pause")).getText().equals("Pause")));
            var before=fx(()->h.stage.getScene().lookup("#pause").localToScene(h.stage.getScene().lookup("#pause").getBoundsInLocal()));
            fx(()->{execution.transitionToPausing();execution.transitionToPaused();return null;});await(()->fx(()->((ToggleButton)h.stage.getScene().lookup("#pause")).getText().equals("Resume")));
            var after=fx(()->h.stage.getScene().lookup("#pause").localToScene(h.stage.getScene().lookup("#pause").getBoundsInLocal()));
            assertEquals(before.getMinX(),after.getMinX(),.1);assertEquals(before.getWidth(),after.getWidth(),.1);
            fx(()->{execution.transitionToResuming();execution.transitionToRunning();execution.transitionToStopping();execution.transitionToStopped();return null;});
        }
    }
    private static void verifyArenasTab(Stage stage, StudioLanguage language, boolean minimumSize) throws Exception {
        var tabs = fx(() -> (TabPane) stage.getScene().lookup("#project-tabs"));
        var arenas = fx(() -> tabs.getTabs().stream().filter(t -> "arenas-tab".equals(t.getId())).findFirst().orElseThrow());
        var scroll = fx(() -> (ScrollPane) stage.getScene().lookup("#ai-tab-page"));
        fx(() -> {
            tabs.getSelectionModel().select(arenas);
            if (minimumSize) {
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                var heading = arenas.getContent().lookup(".studio-arenas-panel-title");
                var viewport = scroll.lookup(".viewport");
                double bottom = viewport.localToScene(viewport.getLayoutBounds()).getMaxY();
                double overflow = scroll.getContent().getLayoutBounds().getHeight() - scroll.getViewportBounds().getHeight();
                double clipped = heading.localToScene(heading.getLayoutBounds()).getMaxY() - bottom;
                if (clipped > 0 && overflow > 0) scroll.setVvalue(Math.min(1, scroll.getVvalue() + (clipped + 8) / overflow));
            }
            return null;
        });
        capture(stage, "arenas-" + language + (minimumSize ? "-minimum" : ""));
        fx(() -> {
            assertEquals("Arenas", arenas.getText());
            var layout = (SplitPane) arenas.getContent();
            assertEquals(2, layout.getDividers().size());
            var area = (javafx.scene.layout.Region) layout.getItems().getFirst();
            assertTrue(area.getChildrenUnmodifiable().isEmpty());
            assertTrue(area.getWidth() > 0 && area.getHeight() > 0);
            double right = area.localToScene(area.getLayoutBounds()).getMaxX();
            var headings = language == StudioLanguage.ENGLISH ? List.of("Hierarchy", "Inspector") : List.of("Hierarquia", "Inspetor");
            for (int i = 0; i < headings.size(); i++) {
                var panel = (javafx.scene.layout.VBox) layout.getItems().get(i + 1);
                assertEquals(2, panel.getChildren().size());
                var heading = (Label) panel.lookup(".studio-arenas-panel-title");
                assertEquals(headings.get(i), heading.getText());
                assertTrue(heading.getWidth() >= heading.prefWidth(-1) - 1);
                var visible = scroll.lookup(".viewport");
                assertTrue(visible.localToScene(visible.getLayoutBounds()).contains(heading.localToScene(heading.getLayoutBounds())),
                        () -> "Title " + heading.localToScene(heading.getLayoutBounds()) + " outside viewport " + visible.localToScene(visible.getLayoutBounds()) + " scroll " + scroll.getVvalue() + " max " + scroll.getVmax() + " content " + scroll.getContent().getLayoutBounds());
                var bounds = panel.localToScene(panel.getLayoutBounds());
                assertTrue(bounds.getMinX() >= right + 5, "Each panel has its own draggable divider");
                assertEquals(area.getHeight(), bounds.getHeight(), 1);
                right = bounds.getMaxX();
            }
            assertTrue(right <= stage.getScene().getWidth());
            assertEquals("", ((Label) stage.getScene().lookup("#studio-footer")).getText());
            tabs.getSelectionModel().selectFirst();
            scroll.setVvalue(0);
            return null;
        });
    }

    private static List<String> behaviourNames(ScrollPane inspector) {
        var list = (javafx.scene.layout.VBox) inspector.getContent().lookupAll(".arena-section").stream()
                .map(TitledPane.class::cast).map(TitledPane::getContent)
                .filter(content -> "inspected-behaviours".equals(content.getId())).findFirst().orElseThrow();
        return list.getChildren().stream().filter(n -> n instanceof javafx.scene.layout.HBox)
                .map(n -> ((Label) n.lookup(".label")).getText()).toList();
    }

    private static SplitPane openPrefabWorkspace(Stage stage) throws Exception {
        var tabs = fx(() -> (TabPane) stage.getScene().lookup("#project-tabs"));
        await(() -> fx(() -> "prefabs-tab".equals(tabs.getSelectionModel().getSelectedItem().getId())));
        return fx(() -> (SplitPane) tabs.getSelectionModel().getSelectedItem().getContent());
    }

    private static SplitPane selectArenas(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab = tabs.getTabs().stream().filter(t -> "arenas-tab".equals(t.getId())).findFirst().orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    @Test void spriteChooserSelectsVisualMembersAndCancelKeepsDraftUnchanged() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = temporary.resolve("beacon-sprite-chooser");
        BeaconWorkshopFixture.extract(root, mapper);
        Files.writeString(root.resolve("src/game/vector_fixture.pbs"), """
                import { Vec2Def } from @core:math;
                [Behaviour(name="OffsetFixture")] rom OffsetFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                [BehaviourUI(name="OffsetUIFixture")] rom OffsetUIFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                """);
        var path = root.resolve("scenes/Beacon Workshop.json");
        var scene = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var added = scene.withArray("gameObjects").addObject();
        added.put("id", "chooser-test").put("name", "Chooser test");
        added.putArray("behaviours").add("SpriteRenderer");
        added.withArray("behaviours").add("OffsetFixture");
        var legacySprite = added.putObject("behaviourProperties").putObject("SpriteRenderer");
        legacySprite.putObject("tile").put("bank", "baec0001-2026-4000-8000-000000000004").put("member", "floor");
        legacySprite.putObject("palette").put("bank", "baec0001-2026-4000-8000-000000000004").put("member", "original:workshop");
        var indicator = scene.withArray("ui").get(0).withArray("children").get(0);
        var vectorUI = ((com.fasterxml.jackson.databind.node.ObjectNode) indicator).withArray("behaviours").addObject();
        vectorUI.put("id", "vector-ui-test").put("type", "OffsetUIFixture");
        vectorUI.putObject("properties"); vectorUI.putObject("references");
        mapper.writeValue(path.toFile(), scene);
        var project = catalog.openProject(root);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {});
             var operations = Executors.newSingleThreadExecutor()) {
            var executor = new ExecutorOperationExecutor(operations);
            var workspace = new p.studio.app.assets.FileAssetBatchWorkspace(mapper, packer.workspaceService(),
                    new p.studio.app.assets.AssetBudgetInspection(mapper, packer.workspaceService(), setups::load)::inspect);
            var authoring = new p.studio.core.assets.DefaultAssetAuthoringService(access, catalog, workspace, executor);
            try (var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     executor, p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, authoring);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage, "Beacon Workshop", "Chooser test");
            await(() -> fx(() -> inspector.lookup("#sprite-choose") instanceof Button button && !button.isDisabled()));
            fx(() -> {
                assertBehaviourAddHeader(inspector);
                var pane = (TitledPane) inspector.lookup("#behaviours-section");
                boolean expanded = pane.isExpanded();
                var add = (Button) inspector.lookup("#attach-behaviour");
                add.fire();
                add.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                        false, false, false, false, false, false, false, false, false, true, null));
                assertEquals(expanded, pane.isExpanded());
                var picker = Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow();
                picker.hide();
                return null;
            });
            var arenaSplit = selectArenas(h.stage);
            var initialDividers = fx(arenaSplit::getDividerPositions);
            fx(() -> { arenaSplit.setDividerPositions(.45, .68); return null; });
            await(() -> fx(() -> inspector.getWidth() > 260));
            fx(() -> { assertBehaviourAddHeader(inspector); arenaSplit.setDividerPositions(initialDividers); return null; });
            foreground(h.stage);
            var addPoint = fx(() -> {
                inspector.setVvalue(0);
                var button = (Button) inspector.lookup("#attach-behaviour");
                var bounds = button.localToScreen(button.getBoundsInLocal());
                return new javafx.geometry.Point2D(bounds.getCenterX(), bounds.getCenterY());
            });
            fx(() -> { var robot = new javafx.scene.robot.Robot(); robot.mouseMove(addPoint); robot.mouseClick(MouseButton.PRIMARY); return null; });
            await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene() != null
                    && w.getScene().lookup("#behaviour-search") != null)));
            fx(() -> {
                assertTrue(((TitledPane) inspector.lookup("#behaviours-section")).isExpanded());
                Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow().hide();
                return null;
            });
            for (boolean confirm : new boolean[] {false, true}) {
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-selection-dialog") != null)));
                var pane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-selection-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                await(() -> fx(() -> pane.lookup("#sprite-selection-bank") instanceof ComboBox<?> bank && !bank.isDisabled()));
                fx(() -> {
                    var bank = (ComboBox<p.studio.api.project.GameObjectDocument.BankOption>) pane.lookup("#sprite-selection-bank");
                    assertEquals(1, bank.getItems().size(), "Only published sprite banks are offered");
                    assertNull(bank.getValue(), "Legacy tileset selection is not offered or silently replaced");
                    assertTrue(pane.lookupButton(ButtonType.OK).isDisabled());
                    bank.setValue(bank.getItems().stream().filter(item -> item.id().toString().equals("baec0001-2026-4000-8000-000000000001")).findFirst().orElseThrow());
                    return null;
                });
                await(() -> fx(() -> pane.lookup("#sprite-selection-atlas") != null
                        && pane.lookupAll(".toggle-button").stream().anyMatch(node -> "sprite-selection-palette-original:workshop".equals(node.getId()))));
                fx(() -> {
                    ((ToggleButton) pane.lookupAll(".toggle-button").stream()
                            .filter(node -> "sprite-selection-palette-original:workshop".equals(node.getId())).findFirst().orElseThrow()).fire();
                    var atlas = (javafx.scene.canvas.Canvas) pane.lookup("#sprite-selection-atlas");
                    atlas.getOnMouseClicked().handle(new MouseEvent(MouseEvent.MOUSE_CLICKED, 500, 400, 500, 400, MouseButton.PRIMARY, 1,
                            false, false, false, false, false, false, false, false, false, true, null));
                    assertTrue(pane.lookupButton(ButtonType.OK).isDisabled(), "empty atlas space cannot be confirmed");
                    atlas.getOnMouseClicked().handle(new MouseEvent(MouseEvent.MOUSE_CLICKED, 260, 200, 260, 200, MouseButton.PRIMARY, 1,
                            false, false, false, false, false, false, false, false, false, true, null));
                    assertFalse(pane.lookupButton(ButtonType.OK).isDisabled(), "lower part of the 64×256 rack must be selectable");
                    var buttonType = pane.getButtonTypes().stream().filter(type -> type.getButtonData() ==
                            (confirm ? ButtonBar.ButtonData.OK_DONE : ButtonBar.ButtonData.CANCEL_CLOSE)).findFirst().orElseThrow();
                    ((Button) pane.lookupButton(buttonType)).fire();
                    return null;
                });
                await(() -> fx(() -> pane.getScene() == null || !pane.getScene().getWindow().isShowing()));
                if (!confirm) {
                    fx(() -> { assertFalse(inspector.lookup("#inspector-apply").isVisible()); return null; });
                    var unchanged = java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                            .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                            .path("behaviourProperties").path("SpriteRenderer");
                    assertEquals("baec0001-2026-4000-8000-000000000004", unchanged.path("tile").path("bank").asText());
                    assertEquals("floor", unchanged.path("tile").path("member").asText());
                }
            }
            await(() -> fx(() -> inspector.lookup("#inspector-apply").isVisible()));
            fx(() -> { ((Button) inspector.lookup("#inspector-apply")).fire(); return null; });
            await(() -> java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .anyMatch(object -> object.path("id").asText().equals("chooser-test")
                            && object.path("behaviourProperties").path("SpriteRenderer").path("tile").path("member").asText().equals("equipment_rack")));
            var saved = mapper.readTree(path.toFile()).path("gameObjects");
            var chosen = java.util.stream.StreamSupport.stream(saved.spliterator(), false)
                    .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                    .path("behaviourProperties").path("SpriteRenderer");
            assertEquals("equipment_rack", chosen.path("tile").path("member").asText());
            assertEquals("original:workshop", chosen.path("palette").path("member").asText());
            await(() -> fx(() -> inspector.lookup("#sprite-pivot") instanceof Button button && !button.isDisabled()));
            fx(() -> {
                var pivotX = (TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x");
                pivotX.setText("-1");
                assertTrue(((Button) inspector.lookup("#inspector-apply")).isDisabled(), "Pivot coordinates must be nonnegative");
                pivotX.setText("0");
                return null;
            });
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                changeFilesAppearance(h, theme, 1);
                fx(() -> {
                    var copyId = (Button) inspector.lookup("#inspected-copy-id");
                    assertEquals("chooser-test", copyId.getTooltip().getText());
                    copyId.fire();
                    assertEquals("chooser-test", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                    assertNull(inspector.lookup("#inspected-id"));
                    assertNull(inspector.lookup("#inspected-arena"));
                    assertNull(inspector.lookup("#inspected-children"));
                    var sample = (Button) inspector.lookup("#sprite-choose");
                    assertEquals(sample.getWidth(), sample.getHeight(), 1.0);
                    assertTrue(sample.getWidth() <= 184);
                    var axisX = inspector.lookup("#behaviour-SpriteRenderer-pivot-x-axis");
                    var axisY = inspector.lookup("#behaviour-SpriteRenderer-pivot-y-axis");
                    assertNotNull(axisX); assertNotNull(axisY);
                    assertTrue(((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x")).getWidth() >= 30);
                    assertTrue(((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y")).getWidth() >= 30);
                    assertTrue(((TextField) inspector.lookup("#transform-x")).getWidth() >= 30);
                    assertEquals(((TextField) inspector.lookup("#transform-x")).getWidth(),
                            ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x")).getWidth(), 1.0);
                    assertEquals(((TextField) inspector.lookup("#transform-y")).getWidth(),
                            ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y")).getWidth(), 1.0);
                    assertEquals(axisX.localToScene(axisX.getBoundsInLocal()).getMinY(), axisY.localToScene(axisY.getBoundsInLocal()).getMinY(), 1);
                    assertTrue(inspector.lookup("#sprite-pivot").localToScene(inspector.lookup("#sprite-pivot").getBoundsInLocal()).getMinY()
                            > axisX.localToScene(axisX.getBoundsInLocal()).getMaxY());
                    return null;
                });
                fx(() -> { inspector.setVvalue(0); return null; });
                capture(h.stage, "sprite-inspector-header-" + theme.name().toLowerCase());
                fx(() -> { inspector.setVvalue(1); return null; });
                capture(h.stage, "sprite-inspector-" + theme.name().toLowerCase());
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-selection-dialog") != null)));
                var selectionPane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-selection-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                await(() -> fx(() -> selectionPane.lookupAll(".toggle-button").stream().anyMatch(node -> "sprite-selection-palette-original:workshop".equals(node.getId()))));
                capture(fx(() -> selectionPane.getScene().getWindow()), "sprite-atlas-" + theme.name().toLowerCase());
                fx(() -> {
                    assertTrue(selectionPane.getStyleClass().contains("studio-root"));
                    assertTrue(selectionPane.getStylesheets().stream().anyMatch(css -> css.endsWith(theme.dark() ? "dark.css" : "light.css")));
                    ((Button) selectionPane.lookupButton(ButtonType.CANCEL)).fire();
                    return null;
                });
                await(() -> fx(() -> selectionPane.getScene() == null || !selectionPane.getScene().getWindow().isShowing()));
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-pivot")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-pivot-dialog") != null)));
                var pivotPane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-pivot-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                capture(fx(() -> pivotPane.getScene().getWindow()), "sprite-pivot-" + theme.name().toLowerCase());
                fx(() -> {
                    assertTrue(pivotPane.getStyleClass().contains("studio-root"));
                    assertTrue(pivotPane.getStylesheets().stream().anyMatch(css -> css.endsWith(theme.dark() ? "dark.css" : "light.css")));
                    assertNotNull(pivotPane.lookup("#sprite-pivot-marker"));
                    return null;
                });
                await(() -> fx(() -> ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).getValue() < 4));
                fx(() -> { ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).setValue(4); return null; });
                await(() -> fx(() -> {
                    var scroll = (ScrollPane) pivotPane.lookup("#sprite-pivot-scroll");
                    return scroll.getContent().getLayoutBounds().getHeight() > scroll.getViewportBounds().getHeight() + 100;
                }));
                for (var corner : List.of("topLeft", "topRight", "bottomLeft", "bottomRight")) {
                    int expectedX = corner.endsWith("Right") ? 63 : 0;
                    int expectedY = corner.startsWith("bottom") ? 255 : 0;
                    fx(() -> {
                        ((Button) pivotPane.lookup("#sprite-pivot-" + corner)).fire();
                        var text = ((Label) pivotPane.lookup("#sprite-pivot-position")).getText();
                        assertTrue(text.contains("(" + expectedX + ", " + expectedY + ")"), text);
                        return null;
                    });
                    if (expectedY == 255) await(() -> fx(() -> ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll")).getVvalue() > 0.9));
                    else await(() -> fx(() -> ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll")).getVvalue() < 0.1));
                }
                fx(() -> { ((Button) pivotPane.lookupButton(ButtonType.OK)).fire(); return null; });
                await(() -> fx(() -> pivotPane.getScene() == null || !pivotPane.getScene().getWindow().isShowing()));
            }
            await(() -> fx(() -> inspector.lookup("#behaviour-OffsetFixture-displacement-x") != null));
            fx(() -> {
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x")).setText("1.5");
                assertTrue(((Button) inspector.lookup("#inspector-apply")).isDisabled(), "Vec2 authoring accepts integers only");
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x")).setText("7");
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-y")).setText("9");
                ((Button) inspector.lookup("#inspector-apply")).fire(); return null;
            });
            await(() -> java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .anyMatch(object -> object.path("id").asText().equals("chooser-test")
                            && object.path("behaviourProperties").path("SpriteRenderer").path("pivot").path("x").asInt() == 63
                            && object.path("behaviourProperties").path("SpriteRenderer").path("pivot").path("y").asInt() == 255));
            var savedOffset = java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                    .path("behaviourProperties").path("OffsetFixture").path("displacement");
            assertEquals(7, savedOffset.path("x").asInt()); assertEquals(9, savedOffset.path("y").asInt());
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> {
                var sceneNode = tree.getRoot().getChildren().stream().filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow();
                sceneNode.setExpanded(true);
                var ui = sceneNode.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream().filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream().filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-inspected-copy-id") != null
                    && split.lookup("#behaviours-section-title") != null));
            await(() -> fx(() -> split.lookup("#ui-behaviour-vector-ui-test-displacement-x") != null));
            fx(() -> {
                var copyId = (Button) split.lookup("#ui-inspected-copy-id");
                assertEquals("beacon_status_1", copyId.getTooltip().getText());
                copyId.fire();
                assertEquals("beacon_status_1", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                assertNull(split.lookup("#ui-inspected-id"));
                assertBehaviourAddHeader(split);
                var pane = (TitledPane) split.lookup("#behaviours-section");
                boolean expanded = pane.isExpanded();
                ((Button) split.lookup("#attach-behaviour")).fire();
                assertEquals(expanded, pane.isExpanded());
                var picker = Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow();
                picker.hide();
                return null;
            });
            fx(() -> {
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x")).setText("2.5");
                assertTrue(((Button) split.lookup("#inspector-apply")).isDisabled(), "UI Vec2 authoring accepts integers only");
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x")).setText("3");
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-y")).setText("4");
                ((Button) split.lookup("#inspector-apply")).fire(); return null;
            });
            await(() -> mapper.readTree(path.toFile()).path("ui").get(0).path("children").get(0).path("behaviours").toString().contains("\"displacement\""));
            var savedUI = mapper.readTree(path.toFile()).path("ui").get(0).path("children").get(0).path("behaviours");
            var savedUIVector = java.util.stream.StreamSupport.stream(savedUI.spliterator(), false)
                    .filter(item -> item.path("id").asText().equals("vector-ui-test")).findFirst().orElseThrow()
                    .path("vectors").path("displacement");
            assertEquals(3, savedUIVector.path("x").asInt()); assertEquals(4, savedUIVector.path("y").asInt());
            }
        }
    }

    private static void assertBehaviourAddHeader(javafx.scene.Parent root) {
        var add = (Button) root.lookup("#attach-behaviour");
        var title = root.lookup("#behaviours-section-title");
        assertNotNull(add); assertNotNull(title);
        assertTrue(add.getText() == null || add.getText().isEmpty());
        assertNotNull(add.getTooltip()); assertFalse(add.getAccessibleText().isBlank());
        var header = (HBox) add.getParent();
        assertEquals(header.getWidth(), add.getBoundsInParent().getMaxX(), 1.0, "Add is anchored to the right of the header");
        assertTrue(add.localToScene(add.getBoundsInLocal()).getMinX() >= title.localToScene(title.getBoundsInLocal()).getMaxX());
    }

    @Test void beaconWorkshopOpensBehaviourSourcesFromInspector() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = temporary.resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var project = catalog.openProject(root);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            open(h, project);
            var inspector = selectWorkshopRobot(h.stage);
            await(() -> fx(() -> inspector.lookup("#open-behaviour-source-RobotActor") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> { assertDangerIcon(inspector, "#remove-behaviour-RobotActor"); return null; });
            fx(() -> { ((Button) inspector.lookup("#open-behaviour-source-RobotActor")).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage, "actors.pbs", "Project /")));
            var actors = Files.readString(root.resolve("src/game/actors.pbs"));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                assertEquals(actors.indexOf("RobotActor", actors.indexOf("declare struct RobotActor")),
                        editorCall(editor, "getCaretPosition"));
                return null;
            });

            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            var arena = fx(() -> tree.getRoot().getChildren().stream()
                    .filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { arena.setExpanded(true); return null; });
            await(() -> fx(() -> arena.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream().filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream()
                        .filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            var workshopUI = ProjectSceneFiles.list(root).getFirst().composition().ui().getFirst().children().getFirst();
            String indicatorId = workshopUI.behaviours().stream().filter(behaviour -> "BeaconIndicatorUI".equals(behaviour.type()))
                    .findFirst().orElseThrow().id();
            String indicatorButton = "#open-behaviour-ui-source-" + indicatorId;
            await(() -> fx(() -> split.lookup(indicatorButton) instanceof Button button && !button.isDisabled()));
            fx(() -> { assertDangerIcon(split, "#remove-behaviour-ui-" + indicatorId); return null; });
            fx(() -> { ((Button) split.lookup(indicatorButton)).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
            var main = Files.readString(root.resolve("src/game/main.pbs"));
            fx(() -> {
                assertEquals(main.indexOf("BeaconIndicatorUI", main.indexOf("declare struct BeaconIndicatorUI")),
                        editorCall(activeDocumentEditor(h.stage), "getCaretPosition"));
                return null;
            });

            selectArenas(h.stage);
            String glyphButton = "#open-behaviour-ui-source-2cfb2ae5-af3c-3f56-8f21-9c2ea953474d";
            await(() -> fx(() -> split.lookup(glyphButton) instanceof Button button && !button.isDisabled()));
            fx(() -> { ((Button) split.lookup(glyphButton)).fire(); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("Core / scene/ui/main.pbs")
                    && visibleInWindow(activeDocumentEditor(h.stage))));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                var text = editorText(editor);
                assertEquals(text.indexOf("GlyphUI", text.indexOf("declare struct GlyphUI")),
                        editorCall(editor, "getCaretPosition"));
                assertFalse((Boolean) editorCall(editor, "isEditable"));
                return null;
            });

            var terminal = selectArenaObject(h.stage, "Beacon Workshop", "Beacon 1");
            await(() -> fx(() -> terminal.lookup("#open-prefab") instanceof Button button && button.isVisible()));
            fx(() -> { ((Button) terminal.lookup("#open-prefab")).fire(); return null; });
            var prefab = openPrefabWorkspace(h.stage);
            await(() -> fx(() -> prefab.lookup("#open-behaviour-source-BeaconActor") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> { ((Button) prefab.lookup("#open-behaviour-source-BeaconActor")).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage, "actors.pbs", "Project /")
                    && hasCollapsedCaretAt(activeDocumentEditor(h.stage),
                            actors.indexOf("BeaconActor", actors.indexOf("declare struct BeaconActor")))));
            fx(() -> {
                assertEquals(actors.indexOf("BeaconActor", actors.indexOf("declare struct BeaconActor")),
                        editorCall(activeDocumentEditor(h.stage), "getCaretPosition"));
                return null;
            });
        }
    }

    @Test void inspectorReordersAndCollapsesBehaviours() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Ordering", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/ordering.pbs"), """
                [Behaviour(name="First")] rom FirstDef { [Field(initial=4)] value: int; }
                [Behaviour(name="Second")] rom SecondDef { [Field(initial=5)] value: int; }
                [Behaviour(name="Third")] rom ThirdDef { [Field(initial=6)] value: int; }
                [BehaviourUI(name="OneUI")] rom OneUIDef { [Field(initial=4)] value: int; }
                [BehaviourUI(name="TwoUI")] rom TwoUIDef { [Field(initial=5)] value: int; }
                [BehaviourUI(name="ThreeUI")] rom ThreeUIDef { [Field(initial=6)] value: int; }
                """);
        var scene = ProjectSceneFiles.create(project.rootPath(), "Board");
        scene.add(null, "board", "Board object");
        for (String name : List.of("First", "Second", "Third")) scene.attach("board", name);
        var prefabs = new ProjectPrefabFiles(project.rootPath());
        var prefab = prefabs.create("Fixture");
        var prefabDocument = prefabs.open(prefab);
        var prefabRootId = prefabDocument.load().getFirst().id();
        for (String name : List.of("First", "Second", "Third")) prefabDocument.attach(prefabRootId, name);
        var attachments = List.of(
                new EditorScene.BehaviourUI("one", "OneUI", null, Map.of(), Map.of()),
                new EditorScene.BehaviourUI("two", "TwoUI", null, Map.of(), Map.of()),
                new EditorScene.BehaviourUI("three", "ThreeUI", null, Map.of(), Map.of()));
        scene.setUI(List.of(new EditorScene.GameObjectUI("panel", "Panel", 0, 0, 40, 40,
                EditorScene.UIPoint.TOP_LEFT, EditorScene.UIPoint.TOP_LEFT, attachments, List.of())));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage, "Board", "Board object");
            var split = selectArenas(h.stage);
            fx(() -> { split.setDividerPositions(.40, .65); return null; });
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-First") instanceof Button
                    && inspector.lookup("#behaviour-First-value") instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup("#behaviour-First-value");
                input.setText("9");
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertFalse(input.getParent().isVisible());
                assertEquals("+", ((Button) inspector.lookup("#toggle-behaviour-First")).getText());
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("9", input.getText());
                assertNotNull(inspector.lookup("#open-behaviour-source-First"));
                assertNotNull(inspector.lookup("#remove-behaviour-First"));
                for (String type : List.of("First", "Second", "Third"))
                    ((Button) inspector.lookup("#toggle-behaviour-" + type)).fire();
                return null;
            });
            dragBehaviour(h.stage, inspector, "#drag-behaviour-header-First", "#behaviour-header-Third", true);
            assertEquals(List.of("First", "Second", "Third"), scene.load().getFirst().behaviours());
            fx(() -> {
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("9", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                ((TextField) inspector.lookup("#behaviour-First-value")).setText("4");
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                return null;
            });
            dragBehaviour(h.stage, inspector, "#drag-behaviour-header-First", "#behaviour-header-Third", true);
            await(() -> scene.load().getFirst().behaviours().equals(List.of("Second", "Third", "First")));
            await(() -> fx(() -> behaviourNames(inspector).equals(List.of("Second", "Third", "First"))));
            fx(() -> {
                assertEquals("+", ((Button) inspector.lookup("#toggle-behaviour-First")).getText());
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("4", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                return null;
            });

            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> {
                var arena = tree.getRoot().getChildren().stream().filter(item -> "Board".equals(item.getValue())).findFirst().orElseThrow();
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-ui-one") instanceof Button
                    && inspector.lookup("#ui-behaviour-one-value") instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup("#ui-behaviour-one-value");
                input.setText("9");
                ((Button) inspector.lookup("#toggle-behaviour-ui-one")).fire();
                assertFalse(input.getParent().getParent().isVisible());
                ((Button) inspector.lookup("#toggle-behaviour-ui-one")).fire();
                assertEquals("9", input.getText());
                input.setText("4");
                for (String id : List.of("one", "two", "three"))
                    ((Button) inspector.lookup("#toggle-behaviour-ui-" + id)).fire();
                return null;
            });
            dragBehaviour(h.stage, inspector, "#drag-behaviour-ui-header-one", "#behaviour-ui-header-three", true);
            await(() -> scene.composition().ui().getFirst().behaviours().stream().map(EditorScene.BehaviourUI::id)
                    .toList().equals(List.of("two", "three", "one")));
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-ui-one") instanceof Button button
                    && "+".equals(button.getText())));

            var prefabSplit = selectPrefabs(h.stage);
            await(() -> fx(() -> prefabSplit.lookup("#toggle-behaviour-Third") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> {
                prefabSplit.setDividerPositions(.40, .65);
                for (String type : List.of("First", "Second", "Third"))
                    ((Button) prefabSplit.lookup("#toggle-behaviour-" + type)).fire();
                return null;
            });
            dragBehaviour(h.stage, prefabSplit, "#drag-behaviour-header-Third", "#behaviour-header-First", false);
            await(() -> prefabDocument.load().getFirst().behaviours().equals(List.of("Third", "First", "Second")));
            closeProject(h);
            open(h, project);
            assertEquals(List.of("Second", "Third", "First"), scene.load().getFirst().behaviours());
            assertEquals(List.of("two", "three", "one"),
                    scene.composition().ui().getFirst().behaviours().stream().map(EditorScene.BehaviourUI::id).toList());
            assertEquals(List.of("Third", "First", "Second"), prefabs.open(prefab).load().getFirst().behaviours());
        }
    }

    private static void dragBehaviour(Stage stage, Parent inspector, String handleSelector, String targetSelector,
                                      boolean after) throws Exception {
        foreground(stage);
        var points = fx(() -> {
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var handle = inspector.lookup(handleSelector);
            var target = inspector.lookup(targetSelector);
            assertNotNull(handle, handleSelector);
            assertNotNull(target, targetSelector);
            var handleBounds = handle.localToScreen(handle.getBoundsInLocal());
            var targetBounds = target.localToScreen(target.getBoundsInLocal());
            assertNotNull(handleBounds, handleSelector);
            assertNotNull(targetBounds, targetSelector);
            return List.of(new javafx.geometry.Point2D(handleBounds.getCenterX(), handleBounds.getCenterY()),
                    new javafx.geometry.Point2D(targetBounds.getCenterX(),
                            after ? targetBounds.getMaxY() - 3 : targetBounds.getMinY() + 3));
        });
        StudioPlayDesktopTest.dragDivider(points.getFirst(), points.getLast());
    }

    @Test void beaconWorkshopValidatesUIReferencesAtTheirFields() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("workshop-validation");
        BeaconWorkshopFixture.extract(root, mapper);
        var source = root.resolve("src/game/main.pbs");
        var text = Files.readString(source);
        var glyphReference = "[BehaviourRef(target=\"GlyphUI\")] glyph: int;";
        assertTrue(text.contains(glyphReference));
        Files.writeString(source, text.replace(glyphReference, glyphReference
                + "\n    [BehaviourRef(target=\"GlyphUI\", allowMissing=true)] peer: int;"));
        var scenePath = root.resolve("scenes/Beacon Workshop.json");
        var json = mapper.readTree(scenePath.toFile());
        var firstStatus = json.path("ui").get(0).path("children").get(0);
        var indicator = firstStatus.path("behaviours").findValuesAsText("type");
        assertTrue(indicator.contains("BeaconIndicatorUI"));
        for (var behaviour : firstStatus.path("behaviours")) {
            if ("BeaconIndicatorUI".equals(behaviour.path("type").asText())) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) behaviour).putObject("references");
            }
        }
        mapper.writeValue(scenePath.toFile(), json);
        var scene = ProjectSceneFiles.list(root).getFirst();
        var component = scene.composition().ui().getFirst().children().getFirst();
        var attachment = component.behaviours().stream().filter(behaviour -> "BeaconIndicatorUI".equals(behaviour.type()))
                .findFirst().orElseThrow();
        String id = attachment.id();
        String glyphId = component.behaviours().stream().filter(behaviour -> "GlyphUI".equals(behaviour.type()))
                .findFirst().orElseThrow().id();
        String indicatorBlock = "#ui-behaviour-block-" + id;
        String glyphBlock = "#ui-behaviour-block-" + glyphId;
        String terminal = "#ui-behaviour-" + id + "-terminal";
        String glyph = "#ui-behaviour-" + id + "-glyph";
        String terminalError = "#ui-error-" + id + "-terminal";
        String glyphError = "#ui-error-" + id + "-glyph";
        String peerError = "#ui-error-" + id + "-peer";
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().stream()
                    .anyMatch(item -> "Beacon Workshop".equals(item.getValue()))));
            var arena = fx(() -> tree.getRoot().getChildren().stream()
                    .filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { arena.setExpanded(true); return null; });
            await(() -> fx(() -> arena.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream()
                        .filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream()
                        .filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> split.lookup(terminalError) != null && split.lookup(glyphError) != null
                    && split.lookup(peerError) != null));
            fx(() -> {
                assertTrue(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                assertFalse(split.lookup(peerError).isVisible());
                assertFalse(split.lookup("#ui-error-x").isVisible());
                assertFalse(split.lookup("#ui-error-y").isVisible());
                assertFalse(split.lookup("#ui-error-width").isVisible());
                assertFalse(split.lookup("#ui-error-height").isVisible());
                assertHatchedBehaviour(split, indicatorBlock, true);
                assertHatchedBehaviour(split, glyphBlock, false);
                assertFalse(((Button) split.lookup("#attach-behaviour")).isDisabled());
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(split.lookup("#ui-error-width").isVisible());
                assertTrue(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                ((TextField) split.lookup("#ui-width")).setText(Integer.toString(component.width()));
                assertFalse(split.lookup("#ui-error-width").isVisible());
                selectReference((ComboBox<?>) split.lookup(terminal), "[beacon1]");
                assertFalse(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                assertHatchedBehaviour(split, indicatorBlock, true);
                assertTrue(((Button) split.lookup("#inspector-apply")).isDisabled());
                selectReference((ComboBox<?>) split.lookup(glyph), "[beacon_status_1]");
                assertFalse(split.lookup(glyphError).isVisible());
                assertHatchedBehaviour(split, indicatorBlock, false);
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(split.lookup("#ui-error-width").isVisible());
                assertHatchedBehaviour(split, indicatorBlock, false);
                assertHatchedBehaviour(split, glyphBlock, false);
                ((TextField) split.lookup("#ui-width")).setText(Integer.toString(component.width()));
                assertFalse(((Button) split.lookup("#inspector-apply")).isDisabled());
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> {
                var saved = scene.composition().ui().getFirst().children().getFirst().behaviours().stream()
                        .filter(behaviour -> behaviour.id().equals(id)).findFirst().orElseThrow();
                return "beacon1".equals(saved.references().getOrDefault("terminal",
                        new EditorScene.BehaviourReferenceTarget(null)).objectId())
                        && "beacon_status_1".equals(saved.references().getOrDefault("glyph",
                        new EditorScene.BehaviourReferenceTarget(null)).objectId());
            });
            closeProject(h);
            open(h, project);
            var saved = ProjectSceneFiles.list(root).getFirst().composition().ui().getFirst().children().getFirst().behaviours().stream()
                    .filter(behaviour -> behaviour.id().equals(id)).findFirst().orElseThrow();
            assertEquals("beacon1", saved.references().get("terminal").objectId());
            assertEquals("beacon_status_1", saved.references().get("glyph").objectId());
            assertFalse(saved.references().containsKey("peer"));
        }
    }

    private static void assertHatchedBehaviour(javafx.scene.Parent container, String selector, boolean expected) {
        container.applyCss();
        var block = (javafx.scene.layout.Region) container.lookup(selector);
        assertNotNull(block, selector);
        var invalid = javafx.css.PseudoClass.getPseudoClass("invalid");
        assertEquals(expected, block.getPseudoClassStates().contains(invalid), selector);
        if (expected) {
            assertNotNull(block.getBackground(), selector);
            var paint = block.getBackground().getFills().getFirst().getFill();
            var gradient = assertInstanceOf(javafx.scene.paint.LinearGradient.class, paint, selector);
            assertEquals(javafx.scene.paint.CycleMethod.REPEAT, gradient.getCycleMethod(), selector);
            assertTrue(gradient.getStops().stream().map(javafx.scene.paint.Stop::getColor)
                    .anyMatch(color -> color.getRed() > color.getGreen() && color.getRed() > color.getBlue()), selector);
        }
    }

    private static void selectReference(ComboBox<?> choice, String suffix) {
        for (int i = 0; i < choice.getItems().size(); i++) {
            if (choice.getItems().get(i).toString().contains(suffix)) {
                choice.getSelectionModel().select(i);
                return;
            }
        }
        fail("Reference not found " + suffix + " in " + choice.getItems());
    }

    private static void assertDangerIcon(javafx.scene.Parent container, String selector) {
        container.applyCss();
        var button = (Button) container.lookup(selector);
        assertNotNull(button, selector);
        var icon = (javafx.scene.layout.Region) button.lookup(".arena-icon");
        assertNotNull(icon);
        var color = (javafx.scene.paint.Color) icon.getBackground().getFills().getFirst().getFill();
        assertTrue(color.getRed() > color.getGreen() && color.getRed() > color.getBlue(), color.toString());
    }

    @Test void beaconWorkshopShowsRobotBehavioursBeforePlay() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var inspector = selectWorkshopRobot(h.stage);
            String selector = "#behaviour-RobotActor-inputBufferTicks";
            await(() -> fx(() -> inspector.lookup(selector) instanceof TextField));
            fx(() -> {
                assertEquals(List.of("RobotActor"), behaviourNames(inspector));
                var field = (TextField) inspector.lookup(selector);
                assertEquals("4", field.getText());
                field.setText("8");
                ((Button) inspector.lookup("#inspector-apply")).fire();
                return null;
            });
            var scene = ProjectSceneFiles.list(root).getFirst();
            var key = new EditorScene.PropertyKey("RobotActor", "inputBufferTicks");
            await(() -> scene.load().stream().filter(o -> o.id().equals("robot")).findFirst().orElseThrow()
                    .properties().get(key).value() == 8);
            closeProject(h);
            open(h, project);
            var reopened = selectWorkshopRobot(h.stage);
            await(() -> fx(() -> reopened.lookup(selector) instanceof TextField field && "8".equals(field.getText())));
        }
    }

    static ScrollPane selectWorkshopRobot(Stage stage) throws Exception {
        return selectArenaObject(stage, "Beacon Workshop", "Robot");
    }

    private static void addOnlyAvailableBehaviour(ScrollPane inspector) throws Exception {
        var picker = openBehaviourPicker(inspector);
        await(() -> fx(() -> ((ListView<?>) picker.getScene().lookup("#behaviour-results")).getItems().size() == 1));
        fx(() -> { ((Button) picker.getScene().lookup("#behaviour-confirm")).fire(); return null; });
    }

    private static Window openBehaviourPicker(ScrollPane inspector) throws Exception {
        await(() -> fx(() -> inspector.lookup("#attach-behaviour") instanceof Button button && !button.isDisabled()));
        return fx(() -> {
            inspector.setVvalue(1);
            inspector.layout();
            ((Button) inspector.lookup("#attach-behaviour")).fire();
            return Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene().lookup("#behaviour-search") != null)
                    .findFirst().orElseThrow();
        });
    }

    private static <T> TreeItem<T> gameplay(TreeItem<T> scene) {
        return scene.getChildren().stream().filter(child -> "Arena".equals(child.getValue())).findFirst().orElse(scene);
    }

    @Test void createsAndReopensAUIOnlySceneComponent() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("UI fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/status.pbs"), """
                [BehaviourUI(name="Status")] rom StatusDef {
                    [Stepper] [Field(initial=4)] value: int;
                    [BehaviourRef(target="Status", allowMissing=true)] peer: int;
                    [BehaviourRef(target="ArenaOnly", allowMissing=true)] terminal: int;
                }
                [Behaviour(name="ArenaOnly")] rom ArenaOnlyDef {}
                """);
        var scene = ProjectSceneFiles.create(project.rootPath(), "HUD");
        scene.add(null, "arena-object", "Arena object");
        scene.attach("arena-object", "ArenaOnly");
        var assets = Files.createDirectories(project.rootPath().resolve("assets"));
        Files.writeString(Files.createDirectories(assets.resolve(".prometeu")).resolve("index.json"), """
                {"assets":[{"asset_id":3,"asset_uuid":"00000000-0000-0000-0000-000000000001","root":"hud","included_in_build":true},
                {"asset_id":4,"asset_uuid":"00000000-0000-0000-0000-000000000002","root":"alternate","included_in_build":true}]}
                """);
        Files.writeString(Files.createDirectories(assets.resolve("hud")).resolve("asset.json"), """
                {"type":"glyph_bank","asset_uuid":"00000000-0000-0000-0000-000000000001",
                 "artifacts":[{"index":0,"artifact_id":"tile-id"}],
                 "output":{"pipeline":{"palettes":[{"index":0,"palette_id":"palette-id"}]}}}
                """);
        Files.writeString(Files.createDirectories(assets.resolve("alternate")).resolve("asset.json"), """
                {"type":"glyph_bank","asset_uuid":"00000000-0000-0000-0000-000000000002",
                 "artifacts":[{"index":0,"artifact_id":"other-tile"}],
                 "output":{"pipeline":{"palettes":[{"index":0,"palette_id":"other-palette"}]}}}
                """);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().stream().anyMatch(item -> "HUD".equals(item.getValue()))));
            var row = fx(() -> tree.getRoot().getChildren().stream().filter(item -> "HUD".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { row.setExpanded(true); return null; });
            await(() -> fx(() -> row.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> { tree.getSelectionModel().select(row.getChildren().stream()
                    .filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow()); return null; });
            hierarchyCommand(split, "newGameObjectUI");
            var dialog = chatDialog("ui-component-name");
            fx(() -> {
                ((TextField) dialog.getScene().lookup("#ui-component-name")).setText("Score");
                ((TextField) dialog.getScene().lookup("#ui-component-x")).setText("-4");
                ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
                return null;
            });
            await(() -> scene.composition().ui().size() == 1);
            assertEquals("Score", ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst().name());
            assertEquals(-4, scene.composition().ui().getFirst().x());
            assertFalse(scene.deleteIfEmpty());
            await(() -> fx(() -> row.getChildren().stream().filter(item -> "UI".equals(item.getValue()))
                    .anyMatch(ui -> ui.getChildren().stream().anyMatch(item -> "Score".equals(item.getValue())))));
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-transform-x") != null));
            fx(() -> {
                assertNull(split.lookup("#ui-layout-surface"));
                assertNull(split.lookup("#ui-layout-component"));
                var apply = (Button) split.lookup("#inspector-apply");
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(apply.isDisabled());
                ((TextField) split.lookup("#ui-width")).setText("12");
                ((TextField) split.lookup("#ui-height")).setText("14");
                ((TextField) split.lookup("#ui-transform-x")).setText("6");
                ((TextField) split.lookup("#ui-transform-y")).setText("6");
                ((ComboBox<EditorScene.UIPoint>) split.lookup("#ui-anchor")).setValue(EditorScene.UIPoint.BOTTOM_RIGHT);
                ((ComboBox<EditorScene.UIPoint>) split.lookup("#ui-pivot")).setValue(EditorScene.UIPoint.CENTER);
                apply.fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().x() == 6 && scene.composition().ui().getFirst().y() == 6);
            await(() -> fx(() -> !tree.isDisabled()));
            assertEquals(12, scene.composition().ui().getFirst().width());
            assertEquals(14, scene.composition().ui().getFirst().height());
            assertEquals(EditorScene.UIPoint.BOTTOM_RIGHT, scene.composition().ui().getFirst().anchor());
            assertEquals(EditorScene.UIPoint.CENTER, scene.composition().ui().getFirst().pivot());
            assertTrue(fx(() -> selectedName(tree, "Score")));
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            var uiInspector = fx(() -> (ScrollPane) split.lookup("#game-object-inspector"));
            var behaviourPicker = openBehaviourPicker(uiInspector);
            await(() -> fx(() -> ((ListView<?>) behaviourPicker.getScene().lookup("#behaviour-results")).getItems().size() > 0));
            fx(() -> {
                ((TextField) behaviourPicker.getScene().lookup("#behaviour-search")).setText("GlyphUI");
                ((Button) behaviourPicker.getScene().lookup("#behaviour-confirm")).fire();
                return null;
            });
            for (var id : List.of("ui-choice-uiBank", "ui-choice-uiTile")) {
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#" + id) != null)));
                var choice = chatDialog(id);
                fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            }
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 1);
            var glyph = scene.composition().ui().getFirst().behaviours().getFirst().glyph();
            assertEquals("tile-id", glyph.tile());
            assertEquals("palette-id", glyph.palette());
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-glyph-0-bank") instanceof ComboBox<?> choice && !choice.isDisabled()));
            fx(() -> {
                var bank = (ComboBox<p.studio.api.project.GameObjectDocument.BankOption>) split.lookup("#ui-glyph-0-bank");
                assertEquals("tile-id", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) split.lookup("#ui-glyph-0-tile")).getValue()).id());
                assertEquals("palette-id", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) split.lookup("#ui-glyph-0-palette")).getValue()).id());
                bank.setValue(bank.getItems().stream().filter(item -> item.id().toString().endsWith("0002")).findFirst().orElseThrow());
                var tile = (ComboBox<?>) split.lookup("#ui-glyph-0-tile");
                tile.getSelectionModel().selectFirst();
                assertNull(split.lookup("#ui-glyph-0-anchor"));
                assertNull(split.lookup("#ui-glyph-0-pivot"));
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().getFirst().glyph().tile().equals("other-tile"));
            await(() -> fx(() -> !tree.isDisabled()));
            var statusPicker = openBehaviourPicker(uiInspector);
            await(() -> fx(() -> ((ListView<?>) statusPicker.getScene().lookup("#behaviour-results")).getItems().size() >= 2));
            fx(() -> {
                var search = (TextField) statusPicker.getScene().lookup("#behaviour-search");
                search.setText("ArenaOnly");
                assertTrue(((ListView<?>) statusPicker.getScene().lookup("#behaviour-results")).getItems().isEmpty());
                search.setText("Status");
                ((Button) statusPicker.getScene().lookup("#behaviour-confirm")).fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 2);
            var statusId = scene.composition().ui().getFirst().behaviours().get(1).id();
            await(() -> fx(() -> split.lookup("#ui-behaviour-" + statusId + "-value") instanceof TextField));
            fx(() -> {
                ((TextField) split.lookup("#ui-behaviour-" + statusId + "-value")).setText("8");
                ((Button) split.lookup("#ui-behaviour-" + statusId + "-value-increase")).fire();
                var peer = (ComboBox<?>) split.lookup("#ui-behaviour-" + statusId + "-peer");
                assertEquals(2, peer.getItems().size());
                assertTrue(peer.getItems().get(1).toString().contains("Score"));
                peer.getSelectionModel().select(1);
                var terminal = (ComboBox<?>) split.lookup("#ui-behaviour-" + statusId + "-terminal");
                assertEquals(2, terminal.getItems().size());
                assertTrue(terminal.getItems().get(1).toString().contains("[arena-object]"));
                terminal.getSelectionModel().select(1);
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> Integer.valueOf(9).equals(scene.composition().ui().getFirst().behaviours().get(1).properties().get("value")));
            closeProject(h);
            var parentUI = scene.composition().ui().getFirst();
            var point = EditorScene.UIPoint.TOP_LEFT;
            var childGlyph = new EditorScene.BehaviourUI("child-glyph", "GlyphUI", parentUI.behaviours().getFirst().glyph(), Map.of(), Map.of());
            var childUI = new EditorScene.GameObjectUI("child-ui", "Nested UI", 0, 0, 8, 8, point, point, List.of(childGlyph), List.of());
            scene.setUI(List.of(new EditorScene.GameObjectUI(parentUI.id(), parentUI.name(), parentUI.x(), parentUI.y(),
                    parentUI.width(), parentUI.height(), parentUI.anchor(), parentUI.pivot(), parentUI.behaviours(), List.of(childUI))));
            open(h, project);
            var reopened = ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst();
            assertEquals(6, reopened.x());
            assertEquals(EditorScene.UIPoint.CENTER, reopened.pivot());
            assertEquals("other-tile", reopened.behaviours().getFirst().glyph().tile());
            assertEquals("other-palette", reopened.behaviours().getFirst().glyph().palette());
            assertTrue(reopened.behaviours().getFirst().glyph().bank().toString().endsWith("0002"));
            assertEquals(statusId, reopened.behaviours().get(1).id());
            assertEquals(9, reopened.behaviours().get(1).properties().get("value"));
            assertEquals(reopened.id(), reopened.behaviours().get(1).references().get("peer").objectId());
            assertEquals("arena-object", reopened.behaviours().get(1).references().get("terminal").objectId());
            var reopenedSplit = selectArenas(h.stage);
            var reopenedTree = fx(() -> (TreeView<String>) reopenedSplit.lookup("#arena-hierarchy"));
            await(() -> fx(() -> reopenedTree.getRoot().getChildren().stream().anyMatch(item -> "HUD".equals(item.getValue()))));
            var reopenedRow = fx(() -> reopenedTree.getRoot().getChildren().stream().filter(item -> "HUD".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { reopenedRow.setExpanded(true); return null; });
            await(() -> fx(() -> reopenedRow.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var parent = ui.getChildren().getFirst(); parent.setExpanded(true);
                assertEquals(List.of("Nested UI"), parent.getChildren().stream().map(TreeItem::getValue).toList());
                assertTrue(parent.getChildren().getFirst().isLeaf());
                reopenedTree.getSelectionModel().select(parent); return null;
            });
            await(() -> fx(() -> reopenedTree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                    .map(TreeCell.class::cast).anyMatch(cell -> "Nested UI".equals(cell.getText()) && cell.getGraphic() != null)));
            fx(() -> {
                for (var entry : Map.of("UI", "arena-icon-arena", "Score", "arena-icon-object", "Nested UI", "arena-icon-object").entrySet()) {
                    var cell = reopenedTree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance).map(TreeCell.class::cast)
                            .filter(c -> entry.getKey().equals(c.getText())).findFirst().orElseThrow();
                    assertTrue(cell.getGraphic().getStyleClass().contains(entry.getValue()));
                }
                return null;
            });
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                reopenedTree.getSelectionModel().select(ui.getChildren().getFirst().getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-child-glyph") instanceof Button));
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                reopenedTree.getSelectionModel().select(ui.getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#ui-transform-x") instanceof TextField field && "6".equals(field.getText())));
            await(() -> fx(() -> reopenedSplit.lookup("#ui-glyph-0-bank") instanceof ComboBox<?> choice && !choice.isDisabled()));
            fx(() -> {
                assertEquals("other-tile", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) reopenedSplit.lookup("#ui-glyph-0-tile")).getValue()).id());
                assertEquals("other-palette", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) reopenedSplit.lookup("#ui-glyph-0-palette")).getValue()).id());
                return null;
            });
            var originalGlyphId = reopened.behaviours().getFirst().id();
            var reopenedInspector = fx(() -> (ScrollPane) reopenedSplit.lookup("#game-object-inspector"));
            var addSecond = openBehaviourPicker(reopenedInspector);
            await(() -> fx(() -> ((ListView<?>) addSecond.getScene().lookup("#behaviour-results")).getItems().size() > 0));
            fx(() -> {
                ((TextField) addSecond.getScene().lookup("#behaviour-search")).setText("GlyphUI");
                ((Button) addSecond.getScene().lookup("#behaviour-confirm")).fire(); return null;
            });
            for (var id : List.of("ui-choice-uiBank", "ui-choice-uiTile")) {
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#" + id) != null)));
                var choice = chatDialog(id);
                fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            }
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 3);
            var addedId = scene.composition().ui().getFirst().behaviours().get(2).id();
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-" + addedId) instanceof Button b && !b.isDisabled()));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId);
                var menu = openContextMenu(action.getParent());
                menu.getItems().stream().filter(item -> ("move-behaviour-ui-up-" + addedId).equals(item.getId())).findFirst().orElseThrow().fire();
                menu.hide(); return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().get(1).id().equals(addedId));
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-" + addedId) instanceof Button b && !b.isDisabled()));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId);
                assertTrue(action.getStyleClass().contains("arena-behaviour-remove"));
                var header = action.getParent(); assertTrue(header.getStyleClass().contains("arena-behaviour"));
                assertNotNull(header.lookup("#open-behaviour-ui-source-" + addedId));
                var name = (TextField) reopenedSplit.lookup("#ui-inspected-name");
                name.setText("Edited"); assertTrue(action.isDisabled()); name.setText("Score"); assertFalse(action.isDisabled());
                action.fire(); return null;
            });
            var cancel = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) cancel.getScene().getRoot()).lookupButton(ButtonType.CANCEL)).fire(); return null; });
            assertEquals(3, scene.composition().ui().getFirst().behaviours().size());
            fx(() -> { ((Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId)).fire(); return null; });
            var confirm = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) confirm.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 2);
            assertEquals(originalGlyphId, scene.composition().ui().getFirst().behaviours().getFirst().id());
            assertEquals(statusId, scene.composition().ui().getFirst().behaviours().get(1).id());
            assertTrue(fx(() -> selectedName(reopenedTree, "Score")));
            fx(() -> {
                var gameplay = gameplay(reopenedRow); gameplay.setExpanded(true);
                reopenedTree.getSelectionModel().select(gameplay.getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ArenaOnly") instanceof Button));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ArenaOnly");
                assertTrue(action.getParent().getStyleClass().contains("arena-behaviour"));
                assertTrue(action.getStyleClass().contains("arena-behaviour-remove"));
                assertNotNull(action.getParent().lookup("#open-behaviour-source-ArenaOnly"));
                return null;
            });
            closeProject(h); open(h, project);
            var finalAttachments = ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst().behaviours();
            assertEquals(List.of(originalGlyphId, statusId), finalAttachments.stream().map(EditorScene.BehaviourUI::id).toList());
        }
    }

    private static ScrollPane selectArenaObject(Stage stage, String arenaName, String objectName) throws Exception {
        var split = selectArenas(stage);
        var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
        await(() -> fx(() -> tree.getRoot().getChildren().stream().anyMatch(item -> arenaName.equals(item.getValue()))));
        var arena = fx(() -> tree.getRoot().getChildren().stream()
                .filter(item -> arenaName.equals(item.getValue())).findFirst().orElseThrow());
        fx(() -> { arena.setExpanded(true); return null; });
        await(() -> fx(() -> gameplay(arena).getChildren().stream().anyMatch(item -> objectName.equals(item.getValue()))));
        return fx(() -> {
            tree.getSelectionModel().select(gameplay(arena).getChildren().stream().filter(item -> objectName.equals(item.getValue())).findFirst().orElseThrow());
            return (ScrollPane) split.lookup("#game-object-inspector");
        });
    }

    @Test void selectsOneTypedReferenceAcrossIdenticallyNamedPrefabOccurrences() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("References", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/references.pbs"), """
                [Behaviour(name="Reader")]
                rom ReaderDef {
                    [BehaviourRef(target="Peer", allowMissing=true)]
                    peer: int;
                    [BehaviourRef(target="Peer")]
                    required: int;
                }
                [Behaviour(name="Peer")]
                rom PeerDef {}
                """);
        var board = ProjectSceneFiles.create(project.rootPath(), "Board");
        board.add(null, "reader", "Reader");
        board.attach("reader", "Reader");
        board.add(null, "left", "Lamp");
        board.attach("left", "Peer");
        var prefab = board.createPrefab("left", "Lamp").getLast().prefab().asset();
        board.instantiatePrefab(null, "right", prefab);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var pane = selectArenaObject(h.stage, "Board", "Reader");
            String id = "#reference-Reader-peer";
            await(() -> fx(() -> pane.lookup(id) instanceof ComboBox<?>));
            fx(() -> {
                var choice = (ComboBox<?>) pane.lookup(id);
                assertEquals(List.of("No target", "Lamp [left]", "Lamp [right]"),
                        choice.getItems().stream().map(Object::toString).toList());
                var invalid = javafx.css.PseudoClass.getPseudoClass("invalid");
                var reader = pane.lookup("#remove-behaviour-Reader").getParent();
                assertTrue(reader.getPseudoClassStates().contains(invalid));
                var required = (ComboBox<?>) pane.lookup("#reference-Reader-required");
                required.getSelectionModel().select(0);
                assertFalse(reader.getPseudoClassStates().contains(invalid));
                choice.getSelectionModel().select(2);
                ((Button) pane.lookup("#inspector-apply")).fire();
                return null;
            });
            var key = new EditorScene.PropertyKey("Reader", "peer");
            await(() -> "right".equals(board.load().getFirst().references().get(key).value().objectId()));
            await(() -> fx(() -> pane.lookup(id) instanceof ComboBox<?> box && box.getValue() != null
                    && box.getValue().toString().equals("Lamp [right]") && !pane.lookup("#inspector-apply").isVisible()));
            var split = selectArenas(h.stage);
            fx(() -> { split.setDividerPositions(.45, .68); return null; });
            capture(h.stage, "arena-behaviour-reference");
        }
    }

    @Test void composesBehaviourControlsAndPersistsTheSliderByItsSerializedKey() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("lights");
        Files.createDirectories(root.resolve("src/lights"));
        Files.copy(GameProjectFixture.sample("pong").resolve("prometeu.json"), root.resolve("prometeu.json"));
        writeInspectorProbes(root);
        var moduleCatalog = Files.createDirectories(root.resolve("src/lights/i18n")).resolve("pt-BR.properties");
        Files.writeString(moduleCatalog, "blink.ticks=Ticks por mudança\nblink.tip=Tempo entre mudanças\n");
        Files.writeString(root.resolve("src/controls.pbs"), """
                [Behaviour(name="Controls")]
                rom ControlsDef {
                    [Stepper] [Range(min=-5,max=5)] reversed: int = -1;
                    [Stepper] stepped: int = 3;
                    plain: int;
                }
                """);
        var arena = ProjectSceneFiles.create(root, "Board");
        arena.add(null, "lamp", "Lamp");
        arena.attach("lamp", "BlinkLight");
        arena.attach("lamp", "Controls");
        var location = root.resolve("scenes/Board.json").toFile();
        var schema = arena.behaviourCatalog().get("BlinkLight").fields().get("halfPeriodTicks");
        assertEquals("Ticks por mudança", schema.label(Locale.forLanguageTag("pt-BR"), "halfPeriodTicks"));
        assertEquals("Ticks per change", schema.label(Locale.FRENCH, "halfPeriodTicks"));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var pane = selectArenaObject(h.stage, "Board", "Lamp");
            String blink = "#behaviour-BlinkLight-halfPeriodTicks";
            await(() -> fx(() -> pane.lookup(blink + "-slider") instanceof Slider));
            fx(() -> {
                assertNull(pane.lookup(blink + "-increase"));
                assertInstanceOf(Slider.class, pane.lookup("#behaviour-Controls-reversed-slider"));
                assertNull(pane.lookup("#behaviour-Controls-reversed-increase"));
                assertNull(pane.lookup("#behaviour-Controls-plain-slider"));
                assertNull(pane.lookup("#behaviour-Controls-plain-increase"));
                ((Button) pane.lookup("#behaviour-Controls-stepped-increase")).fire();
                assertEquals("4", ((TextField) pane.lookup("#behaviour-Controls-stepped")).getText());
                var slider = (Slider) pane.lookup(blink + "-slider");
                var field = (TextField) pane.lookup(blink);
                assertEquals(30, slider.getValue());
                var apply = (Button) pane.lookup("#inspector-apply");
                field.setText("61");
                assertTrue(apply.isDisabled());
                field.setText("12");
                assertEquals(12, slider.getValue());
                slider.setValue(46.75);
                assertEquals("47", field.getText());
                assertEquals(47, slider.getValue());
                apply.fire();
                return null;
            });
            await(() -> mapper.readTree(location).at("/gameObjects/0/behaviourProperties/BlinkLight/halfPeriodTicks").asInt() == 47);
            closeProject(h);
            open(h, project);
            var reopened = selectArenaObject(h.stage, "Board", "Lamp");
            await(() -> fx(() -> reopened.lookup(blink + "-slider") instanceof Slider s && s.getValue() == 47));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> "Ticks por mudança".equals(reopened.lookup(blink + "-slider").getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Tempo entre mudanças", input.getTooltip().getText());
                h.window.openPreferences();
                return null;
            });
            var englishPreferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) englishPreferences.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(englishPreferences, "settings-apply");
            await(() -> fx(() -> "Ticks per change".equals(reopened.lookup(blink + "-slider").getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Time between changes", input.getTooltip().getText());
                return null;
            });
            var split = selectArenas(h.stage);
            fx(() -> { split.setDividerPositions(.52, .72); reopened.setVvalue(1); return null; });
            capture(h.stage, "arena-configurable-fields");
        }
    }

    @Test void authorsGameObjectsAndRestoresPanelWidthsByProject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Workshop", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var second = catalog.createProject(new ProjectCreationRequest("Other project", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "No Scenes in this project".equals(tree.getRoot().getChildren().getFirst().getValue())));
            assertArrayEquals(new double[]{.70, .85}, fx(split::getDividerPositions), .012);
            createInHierarchy(split, "newArena", "Arena A");
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            await(() -> fx(() -> !tree.getRoot().getChildren().getFirst().getChildren().isEmpty()
                    && "Arena".equals(tree.getRoot().getChildren().getFirst().getChildren().getFirst().getValue())));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null; });
            createInHierarchy(split, "newObject", "Room");
            await(() -> fx(() -> selectedName(tree, "Room")));
            fx(() -> {tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null;});
            createInHierarchy(split, "newObject", "Robot");
            await(() -> fx(() -> selectedName(tree, "Robot")));
            String robotId = fx(() -> ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
            hierarchyCommand(split, "moveUp");
            await(() -> fx(() -> "Robot".equals(tree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().getFirst().getValue())));
            foreground(h.stage);
            fx(() -> {
                tree.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> System.out.println("NATIVE PRESS " + event.getTarget()));
                tree.addEventFilter(MouseEvent.DRAG_DETECTED, event -> System.out.println("NATIVE DRAG " + event.getTarget()));
                tree.addEventFilter(DragEvent.DRAG_DROPPED, event -> System.out.println("NATIVE DROP " + event.getTarget()));
                tree.applyCss(); tree.layout();
                return null;
            });
            var nativeStart = cellCenter(tree, "Robot");
            var nativeEnd = cellCenter(tree, "Room");
            System.out.println("NATIVE COORDINATES " + nativeStart + " -> " + nativeEnd);
            StudioPlayDesktopTest.dragDivider(nativeStart, nativeEnd);
            System.out.println("NATIVE POINTER " + fx(() -> new javafx.scene.robot.Robot().getMousePosition()));
            await(() -> fx(() -> selectedName(tree, "Robot") && "Room".equals(tree.getSelectionModel().getSelectedItem().getParent().getValue())));
            exercisePositionEditor(split);
            capture(h.stage, "arena-position-editor");
            fx(() -> {
                assertEquals(robotId, ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
                ((TextField) split.lookup("#inspected-name")).setText("Repair robot");
                ((TextField) split.lookup("#transform-rotation")).setText("45");
                ((TextField) split.lookup("#transform-scale-y")).setText("2");
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> fx(() -> selectedName(tree, "Repair robot")));
            var dividerStart = fx(() -> {
                var divider = split.lookupAll(".split-pane-divider").stream()
                        .min(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
                var bounds = divider.getBoundsInLocal();
                return divider.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            });
            StudioPlayDesktopTest.dragDivider(dividerStart, dividerStart.subtract(100, 0));
            var positions = fx(split::getDividerPositions);
            assertTrue(positions[0] < .65);
            var store = new ProjectLocalStudioStateStore(mapper);
            await(() -> Math.abs(store.load(first).arenaLayout().firstDivider() - positions[0]) < .012);
            closeProject(h);
            open(h, second);
            var other = selectArenas(h.stage);
            await(() -> fx(() -> other.getWidth() > 0));
            assertArrayEquals(new double[]{.70, .85}, fx(other::getDividerPositions), .012);
            closeProject(h);
            open(h, first);
            var reopened = selectArenas(h.stage);
            await(() -> fx(() -> reopened.getWidth() > 0));
            assertArrayEquals(positions, fx(reopened::getDividerPositions), .012);
            var saved = ProjectSceneFiles.list(first.rootPath()).getFirst().load().getFirst();
            assertEquals("Room", saved.name());
            var robot = saved.children().getFirst();
            assertEquals(robotId, robot.id());
            assertEquals("Repair robot", robot.name());
            assertEquals(new EditorScene.Transform(13, -4, 45, 1, 2), robot.transform());
            var reopenedTree = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            fx(() -> {
                var sceneRow = reopenedTree.getRoot().getChildren().getFirst();
                sceneRow.setExpanded(true);
                sceneRow.getChildren().getFirst().setExpanded(true);
                return null;
            });
            await(() -> fx(() -> !reopenedTree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().isEmpty()));
            fx(() -> { reopenedTree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().getFirst().setExpanded(true); return null; });
            foreground(h.stage);
            StudioPlayDesktopTest.dragDivider(cellCenter(reopenedTree, "Repair robot"), cellCenter(reopenedTree, "Arena"));
            await(() -> fx(() -> selectedName(reopenedTree, "Repair robot")
                    && "Arena".equals(reopenedTree.getSelectionModel().getSelectedItem().getParent().getValue())));
            closeProject(h);
            open(h, first);
            selectArenas(h.stage);
            var roots = ProjectSceneFiles.list(first.rootPath()).getFirst().load();
            assertEquals(List.of("Room", "Repair robot"), roots.stream().map(EditorScene.GameObject::name).toList());
            assertTrue(roots.getFirst().children().isEmpty());
            assertEquals(robotId, roots.getLast().id());
            assertEquals(new EditorScene.Transform(13, -4, 45, 1, 2), roots.getLast().transform());
        }
    }

    private static void exercisePositionEditor(SplitPane split) throws Exception {
        var dragStart = fx(() -> {
            var x = (TextField) split.lookup("#transform-x");
            var plus = (Button) split.lookup("#transform-x-increase");
            var minus = (Button) split.lookup("#transform-x-decrease");
            var apply = (Button) split.lookup("#inspector-apply");
            var top = plus.localToScene(plus.getBoundsInLocal());
            var bottom = minus.localToScene(minus.getBoundsInLocal());
            assertTrue(top.getHeight() > 0 && top.getMaxY() <= bottom.getMinY() + 1);
            if (plus.getParent().isVisible()) assertTrue(top.getMaxX() <= x.localToScene(x.getBoundsInLocal()).getMinX());
            x.setText("12.5");
            assertTrue(apply.isDisabled());
            x.setText(Integer.toString(Integer.MAX_VALUE));
            assertTrue(plus.isDisabled());
            x.setText(Integer.toString(Integer.MIN_VALUE));
            assertTrue(minus.isDisabled());
            x.setText("12");
            minus.fire();
            assertEquals("11", x.getText());
            plus.fire();
            x.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            assertEquals("11", x.getText());
            x.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
            plus.fire();
            assertEquals("13", x.getText());
            var axis = split.lookup("#transform-y-axis");
            var bounds = axis.getBoundsInLocal();
            return axis.localToScreen(bounds.getCenterX(), bounds.getCenterY());
        });
        StudioPlayDesktopTest.dragDivider(dragStart, dragStart.subtract(18, 0));
        assertEquals("-4", fx(() -> ((TextField) split.lookup("#transform-y")).getText()));
    }

    @Test void pongScenePreservesPrefabOverrideAcrossUnloadAndReopen() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = copyPongForConsultation(catalog);
        var copy = project.rootPath();
        ProjectSceneFiles.create(copy, "Secondary");
        ScenePlayCompositionFiles.save(copy, new p.studio.api.project.ScenePlayComposition(List.of(
                new p.studio.api.project.ScenePlayComposition.Row("Pong", false),
                new p.studio.api.project.ScenePlayComposition.Row("Secondary", true))));
        var scenePath = copy.resolve("scenes/Pong.json");
        var original = mapper.readTree(scenePath.toFile());
        var play = mapper.readTree(copy.resolve("scenes/.play.json").toFile());
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            var row = fx(() -> tree.getRoot().getChildren().stream().filter(n -> "Pong".equals(n.getValue())).findFirst().orElseThrow());
            fx(() -> { tree.getSelectionModel().select(row); return null; });
            hierarchyCommand(split, "load");
            await(() -> fx(() -> !row.getChildren().isEmpty()));
            var inspector = selectArenaObject(h.stage, "Pong", "CPU paddle");
            String field = "#behaviour-PaddleActor-side";
            await(() -> fx(() -> inspector.lookup(field) instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup(field);
                input.setText("0");
                input.fireEvent(new javafx.event.ActionEvent());
                return null;
            });
            await(() -> mapper.readTree(scenePath.toFile()).at("/gameObjects/2/fieldOverrides/paddle/PaddleActor/side").asInt(-1) == 0);
            var expected = original.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) expected.at("/gameObjects/2/fieldOverrides/paddle/PaddleActor")).put("side", 0);
            assertEquals(expected, mapper.readTree(scenePath.toFile()));
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage);
            var nextTree = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> nextTree.getRoot().getChildren().size() == 2));
            fx(() -> {
                nextTree.getSelectionModel().select(nextTree.getRoot().getChildren().stream()
                        .filter(n -> "Pong".equals(n.getValue())).findFirst().orElseThrow());
                return null;
            });
            hierarchyCommand(reopened, "unload");
            await(() -> mapper.readTree(copy.resolve("scenes/.play.json").toFile()).equals(play));
            assertEquals(expected, mapper.readTree(scenePath.toFile()));
        }
    }

    @Test void scenePlayOrdersLoadedRowsAndPreservesManualEntryAcrossReopen() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Play", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var titleArena = ProjectSceneFiles.create(project.rootPath(), "Apresentação");
        titleArena.add(null, "prompt", "Start prompt");
        titleArena.add(null, "long", "Navigation instructions for the second controller");
        var oficina = ProjectSceneFiles.create(project.rootPath(), "Oficina");
        oficina.add(null, "bench", "Workbench");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getLast()); return null; });
            await(() -> fx(() -> split.lookup("#arena-entry-mode") instanceof ComboBox<?>));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedAuto")));
            fx(() -> { ((ComboBox<?>) split.lookup("#arena-entry-mode")).getSelectionModel().select(1); return null; });
            await(() -> !oficina.autoEnter() && fx(() -> !tree.isDisabled()));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedManual")));
            hierarchyCommand(split, "moveUp");
            await(() -> fx(() -> tree.getRoot().getChildren().getFirst().getValue().equals("Oficina")
                    && split.lookup("#arena-entry-mode") != null && split.lookup("#arena-entry-mode").isDisabled()));
            assertFalse(oficina.autoEnter());
            hierarchyCommand(split, "unload");
            await(() -> fx(() -> !tree.isDisabled() && split.lookup("#arena-entry-mode") != null
                    && !split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getLast()); return null; });
            await(() -> fx(() -> split.lookup("#arena-entry-mode") != null && split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> {
                split.setDividerPositions(.58, .82);
                tree.getRoot().getChildren().getLast().setExpanded(true);
                return null;
            });
            await(() -> fx(() -> tree.lookup(".arena-icon-object") != null));
            var popup = fx(() -> {
                var cell = (TreeCell<?>) tree.lookup(".tree-cell:selected");
                assertEquals("Apresentação", cell.getText());
                Node star = cell.lookup(".arena-icon-loadedInitial");
                assertNotNull(star);
                double right = tree.localToScene(tree.getLayoutBounds()).getMaxX();
                double gap = right - star.localToScene(star.getBoundsInLocal()).getMaxX();
                assertTrue(gap >= 0 && gap < 18, "Trailing star gap " + gap);
                var horizontal = tree.lookupAll(".scroll-bar").stream().map(ScrollBar.class::cast)
                        .filter(bar -> bar.isVisible() && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL)
                        .findFirst().orElseThrow();
                horizontal.setValue(horizontal.getMax());
                assertEquals(right - gap, star.localToScene(star.getBoundsInLocal()).getMaxX(), 1);
                horizontal.setValue(0);
                assertTrue(cell.getAccessibleText().contains("Loaded · Initial · Auto"));
                assertEquals(cell.getAccessibleText(), cell.getTooltip().getText());
                assertNotNull(tree.lookup(".arena-icon-unloaded"));
                var menu = openContextMenu(cell);
                menu.getScene().getRoot().applyCss();
                for (var item : menu.getItems()) {
                    if (item instanceof SeparatorMenuItem) continue;
                    assertNotNull(item.getGraphic(), item.getText());
                    assertTrue(item.getGraphic().getBoundsInLocal().getWidth() > 0, item.getText());
                }
                var label = (Label) menu.getScene().lookup("#arena-newArena .label");
                var objectCell = tree.lookup(".arena-icon-object").getParent();
                assertTrue(label.getFont().getSize() > ((TreeCell<?>) objectCell).getFont().getSize());
                var moveIcon = (javafx.scene.layout.Region) menu.getScene().lookup(".arena-icon-moveUp");
                var moveLabel = (Label) menu.getScene().lookup("#arena-moveUp .label");
                assertEquals(moveLabel.getTextFill(), moveIcon.getBackground().getFills().getFirst().getFill());
                return menu;
            });
            capture(popup, "arena-hierarchy-menu");
            var propertyMenu = fx(() -> {
                var menuFont = ((Label) popup.getScene().lookup("#arena-newArena .label")).getFont().getSize();
                popup.hide();
                var objectCell = (TreeCell<?>) tree.lookup(".arena-icon-object").getParent();
                var objectMenu = openContextMenu(objectCell);
                assertEquals(menuFont, ((Label) objectMenu.getScene().lookup("#arena-newArena .label")).getFont().getSize(), .01);
                objectMenu.hide();
                var copyId = (Button) split.lookup("#inspected-copy-id");
                assertNotNull(copyId.getTooltip().getText());
                copyId.fire();
                assertEquals(copyId.getTooltip().getText(), javafx.scene.input.Clipboard.getSystemClipboard().getString());
                var field = (TextField) split.lookup("#inspected-name");
                field.selectAll();
                var editMenu = openContextMenu(field);
                for (var item : editMenu.getItems()) {
                    if (item instanceof SeparatorMenuItem) continue;
                    assertEquals(menuFont, ((Label) editMenu.getScene().lookup("#" + item.getId() + " .label")).getFont().getSize(), .01);
                    assertNotNull(((javafx.scene.layout.Region) item.getGraphic()).getShape(), item.getText());
                }
                assertFalse(editMenu.getItems().stream().filter(i -> "arena-copy".equals(i.getId())).findFirst().orElseThrow().isDisable());
                return editMenu;
            });
            capture(propertyMenu, "arena-inspector-property-menu");
            fx(() -> {
                propertyMenu.hide();
                tree.getSelectionModel().select(tree.getRoot().getChildren().getLast());
                return null;
            });
            capture(h.stage, "arena-hierarchy-states");
            var saved = ScenePlayCompositionFiles.read(project.rootPath());
            assertEquals(List.of("Oficina", "Apresentação"), saved.scenes().stream().map(r -> r.name()).toList());
            assertEquals(Map.of("Oficina", false, "Apresentação", true), saved.selection());
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage);
            var again = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> again.getRoot().getChildren().size() == 2));
            assertEquals(List.of("Oficina", "Apresentação"),
                    fx(() -> again.getRoot().getChildren().stream().map(TreeItem::getValue).toList()));
            foreground(h.stage);
            var point = cellCenter(again, "Oficina");
            fx(() -> {
                var mouse = new javafx.scene.robot.Robot();
                mouse.mouseMove(point);
                mouse.mouseClick(MouseButton.PRIMARY);
                mouse.mouseClick(MouseButton.PRIMARY);
                return null;
            });
            await(() -> fx(() -> {
                var row = again.getRoot().getChildren().getFirst();
                return selectedName(again, "Oficina") && row.isExpanded()
                        && row.getChildren().stream().anyMatch(child -> "Workbench".equals(child.getValue()));
            }));
            assertEquals(List.of(new ScenePlayComposition.Row("Oficina", true), new ScenePlayComposition.Row("Apresentação", true)),
                    ScenePlayCompositionFiles.read(project.rootPath()).scenes());
            assertFalse(oficina.autoEnter());
            hierarchyCommand(reopened, "removeFromPlay");
            await(() -> fx(() -> again.getRoot().getChildren().size() == 1));
            assertTrue(Files.isRegularFile(project.rootPath().resolve("scenes/Oficina.json")));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            var headerPopup = fx(() -> {
                again.getSelectionModel().select(again.getRoot().getChildren().getFirst());
                assertTrue(((TreeCell<?>) again.lookup(".tree-cell:selected")).getAccessibleText().contains("Carregada · Inicial · Auto"));
                var menu = (MenuButton) reopened.lookup("#arena-commands");
                menu.show();
                for (String id : List.of("arena-unload", "arena-removeFromPlay"))
                    assertTrue(menu.getItems().stream().filter(item -> id.equals(item.getId())).findFirst().orElseThrow().isDisable());
                var add = menu.getItems().stream().filter(Menu.class::isInstance).map(Menu.class::cast).findFirst().orElseThrow();
                assertNotNull(add.getItems().getFirst().getGraphic());
                return add.getParentPopup();
            });
            capture(headerPopup, "arena-hierarchy-menu-light");
            fx(() -> { headerPopup.hide(); return null; });
        }
    }

    private static boolean alignedArenaMarker(TreeView<?> tree, String state) {
        var marker = tree.lookup(".arena-icon-" + state);
        var star = tree.lookup(".arena-icon-loadedInitial");
        if (marker == null || star == null) return false;
        double x = marker.localToScene(marker.getBoundsInLocal()).getMaxX();
        double gap = tree.localToScene(tree.getLayoutBounds()).getMaxX() - x;
        return gap >= 0 && gap < 18 && Math.abs(star.localToScene(star.getBoundsInLocal()).getMaxX() - x) <= 1;
    }

    private static ContextMenu openContextMenu(Node owner) {
        double x = Math.min(24, owner.getLayoutBounds().getWidth() / 2);
        double y = owner.getLayoutBounds().getHeight() / 2;
        var point = owner.localToScreen(x, y);
        owner.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                x, y, point.getX(), point.getY(), false, new PickResult(owner, x, y)));
        var menu = Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast).filter(ContextMenu::isShowing).findFirst().orElseThrow();
        menu.getScene().getRoot().applyCss();
        return menu;
    }

    @Test void prefabCatalogueCreatesSearchesAndDeletesWithoutAnArena() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var otherProject = catalog.createProject(new ProjectCreationRequest("Other Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var store = new ProjectLocalStudioStateStore(mapper);
        var arenaLayout = new ProjectLocalStudioState.ArenaLayout(.58, .80);
        store.save(project, ProjectLocalStudioState.defaults().withArenaLayout(arenaLayout));
        var library = new ProjectPrefabFiles(project.rootPath());
        library.create("Lamp");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var area = selectPrefabs(h.stage);
            var list = fx(() -> (ListView<EditorScene.Prefab>) area.lookup("#prefab-list"));
            var tree = fx(() -> (TreeView<EditorScene.GameObject>) area.lookup("#prefab-source-tree"));
            var search = fx(() -> (TextField) area.lookup("#prefab-search"));
            await(() -> fx(() -> tree.getRoot() != null && "Lamp".equals(tree.getRoot().getValue().name())));
            assertArrayEquals(new double[]{.70, .85}, fx(area::getDividerPositions), .012);
            fx(() -> { ((Button) area.lookup("#prefab-create")).fire(); return null; });
            var dialog = chatDialog("prefab-create-dialog");
            fx(() -> {
                ((TextField) dialog.getScene().lookup("#prefab-new-name")).setText("Beacon");
                ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
                return null;
            });
            await(() -> fx(() -> list.getItems().size() == 2 && tree.getRoot() != null && tree.getRoot().getValue().name().equals("Beacon")));
            fx(() -> {
                search.setText("aMp");
                assertEquals(List.of("Lamp"), list.getItems().stream().map(EditorScene.Prefab::name).toList());
                assertNull(list.getSelectionModel().getSelectedItem());
                assertEquals("Beacon", tree.getRoot().getValue().name());
                list.getSelectionModel().selectFirst();
                return null;
            });
            await(() -> fx(() -> tree.getRoot() != null && tree.getRoot().getValue().name().equals("Lamp")));
            fx(() -> { search.clear(); ((Button) area.lookup("#prefab-remove")).fire(); return null; });
            var confirm = chatDialog("prefab-delete-dialog");
            fx(() -> { ((Button)((DialogPane)confirm.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> list.getItems().size() == 1 && tree.getRoot() != null && tree.getRoot().getValue().name().equals("Beacon")));
            assertEquals(List.of("Beacon"), library.list().stream().map(EditorScene.Prefab::name).toList());
            assertTrue(ProjectSceneFiles.list(project.rootPath()).isEmpty());
            foreground(h.stage);
            capture(h.stage, "prefabs-default-widths");
            var dividerStart = fx(() -> {
                var divider = area.lookupAll(".split-pane-divider").stream()
                        .filter(node -> node.getParent() == area)
                        .max(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
                var bounds = divider.getBoundsInLocal();
                return divider.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            });
            StudioPlayDesktopTest.dragDivider(dividerStart, dividerStart.subtract(55, 0));
            var positions = fx(area::getDividerPositions);
            assertTrue(positions[1] < .83);
            await(() -> Math.abs(store.load(project).prefabLayout().secondDivider() - positions[1]) < .012);
            assertEquals(arenaLayout, store.load(project).arenaLayout());
            closeProject(h);
            open(h, otherProject);
            var other = selectPrefabs(h.stage);
            await(() -> fx(() -> other.getWidth() > 0));
            assertArrayEquals(new double[]{.70, .85}, fx(other::getDividerPositions), .012);
            closeProject(h);
            open(h, project);
            var reopened = selectPrefabs(h.stage);
            await(() -> fx(() -> reopened.getWidth() > 0));
            assertArrayEquals(positions, fx(reopened::getDividerPositions), .012);
        }
    }

    private static SplitPane selectPrefabs(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab = tabs.getTabs().stream().filter(t -> "prefabs-tab".equals(t.getId())).findFirst().orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    @Test void hierarchyExtractsInstantiatesAndOpensTheSharedPrefabSource() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        writeInspectorProbes(project.rootPath());
        var board = ProjectSceneFiles.create(project.rootPath(), "Board");
        board.add(null, "left", "Left Lamp");
        board.add("left", "lens", "Lens");
        new ProjectPrefabFiles(project.rootPath()).create("Spare");
        board.attach("left", "BlinkLight");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage, "Board", "Left Lamp");
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> { split.setDividerPositions(.48, .70); return null; });
            createInHierarchy(split, "createPrefab", "Lamp");
            await(() -> fx(() -> inspector.lookup("#open-prefab") instanceof Button b && b.isVisible()
                    && "Lamp".equals(((Label) inspector.lookup("#inspected-prefab")).getText())));
            assertNotNull(fx(() -> inspector.lookup("#remove-behaviour-BlinkLight")));
            assertEquals("left", board.load().getFirst().id());
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null; });
            hierarchyCommand(split, "instantiatePrefab");
            await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#instantiate-prefab-dialog") != null)));
            var choice = chatDialog("instantiate-prefab-dialog");
            fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> selectedName(tree, "Lamp") && tree.lookupAll(".arena-icon-prefab").size() >= 2));
            fx(() -> { ((Button) inspector.lookup("#open-prefab")).fire(); return null; });
            var editor = openPrefabWorkspace(h.stage);
            String fieldId = "#behaviour-BlinkLight-halfPeriodTicks";
            await(() -> fx(() -> editor.lookup(fieldId) instanceof TextField));
            fx(() -> {
                var input = (TextField) editor.lookup(fieldId);
                assertFalse(input.isDisabled());
                assertNotNull(editor.lookup("#remove-behaviour-BlinkLight"));
                input.setText("17");
                ((Button) editor.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> fx(() -> inspector.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())));
            assertSame(editor, openPrefabWorkspace(h.stage));
            selectArenas(h.stage);
            var period = new EditorScene.PropertyKey("BlinkLight", "halfPeriodTicks");
            for (var object : board.load()) assertEquals(17, object.properties().get(period).value());
            fx(() -> {
                var input = (TextField) inspector.lookup(fieldId);
                var reset = (Button) inspector.lookup(fieldId + "-reset");
                assertTrue(reset.isDisabled());
                input.setText("100");
                assertTrue(inspector.lookup("#inspector-apply").isDisabled());
                assertFalse(reset.isDisabled());
                assertEquals("Restore value from Lamp (17)", reset.getTooltip().getText());
                reset.fire();
                assertEquals("17", input.getText());
                assertTrue(reset.isDisabled());
                assertFalse(inspector.lookup("#inspector-apply").isVisible());
                ((Slider) inspector.lookup(fieldId + "-slider")).setValue(20);
                input.fireEvent(new javafx.event.ActionEvent());
                return null;
            });
            await(() -> board.load().getLast().properties().get(period).overridden() && fx(() -> !inspector.isDisabled()));
            assertEquals(17, board.load().getFirst().properties().get(period).value());
            assertEquals(20, board.load().getLast().properties().get(period).value());
            capture(h.stage, "arena-prefab-instances");
            closeProject(h);
            open(h, project);
            var reopened = selectArenaObject(h.stage, "Board", "Lamp");
            await(() -> fx(() -> reopened.lookup(fieldId) instanceof TextField field && "20".equals(field.getText())));
            fx(() -> {
                ((Button) reopened.lookup(fieldId + "-reset")).fire();
                assertEquals("17", ((TextField) reopened.lookup(fieldId)).getText());
                ((Button) reopened.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> !board.load().getLast().properties().get(period).overridden());
            await(() -> fx(() -> reopened.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())));
            fx(() -> { ((Button) reopened.lookup("#remove-behaviour-BlinkLight")).fire(); return null; });
            var removal = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) removal.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> reopened.lookup(".arena-behaviour-removed") != null && reopened.lookup(fieldId) == null));
            assertEquals(List.of("BlinkLight"), fx(() -> behaviourNames(reopened)));
            assertNull(fx(() -> reopened.lookup("#remove-behaviour-BlinkLight")));
            capture(h.stage, "arena-prefab-removed-behaviour");
            closeProject(h);
            open(h, project);
            var hidden = selectArenaObject(h.stage, "Board", "Lamp");
            await(() -> fx(() -> hidden.lookup("#restore-behaviour-BlinkLight") instanceof Button));
            fx(() -> { ((Button) hidden.lookup("#restore-behaviour-BlinkLight")).fire(); return null; });
            await(() -> fx(() -> hidden.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())
                    && hidden.lookup("#remove-behaviour-BlinkLight") != null));

            addOnlyAvailableBehaviour(hidden);
            await(() -> fx(() -> behaviourNames(hidden).equals(List.of("BlinkLight", "TitleMenu"))));
            assertEquals(List.of("BlinkLight"), board.load().getFirst().behaviours());
            fx(() -> { ((Button) hidden.lookup("#open-prefab")).fire(); return null; });
            var workspace = openPrefabWorkspace(h.stage);
            var sourceInspector = fx(() -> (ScrollPane) workspace.lookup("#game-object-inspector"));
            await(() -> fx(() -> sourceInspector.lookup(fieldId) != null));
            fx(() -> {
                assertEquals(3, workspace.getItems().size());
                assertEquals("prefab-work-area", workspace.getItems().getFirst().getId());
                assertTrue(workspace.getItems().getFirst().getBoundsInParent().getWidth() > 0);
                var column = (SplitPane) workspace.getItems().get(1);
                assertEquals(javafx.geometry.Orientation.VERTICAL, column.getOrientation());
                assertNotNull(column.getItems().getFirst().lookup("#prefab-source-tree"));
                assertEquals("prefab-catalogue", column.getItems().getLast().getId());
                return null;
            });
            addOnlyAvailableBehaviour(sourceInspector);
            await(() -> fx(() -> behaviourNames(sourceInspector).equals(List.of("BlinkLight", "TitleMenu"))));
            fx(() -> { sourceInspector.setVvalue(1); return null; });
            capture(h.stage, "prefabs-tab");
            selectArenas(h.stage);
            await(() -> fx(() -> behaviourNames(hidden).equals(List.of("BlinkLight", "TitleMenu", "TitleMenu"))));
            fx(() -> {
                var local = hidden.lookup("#remove-local-behaviour-TitleMenu").getParent();
                assertTrue(local.getStyleClass().contains("arena-behaviour-removed"));
                assertFalse(hidden.lookup("#remove-behaviour-TitleMenu").getParent().getStyleClass().contains("arena-behaviour-removed"));
                hidden.setVvalue(1);
                return null;
            });
            var currentSplit = selectArenas(h.stage);
            fx(() -> { currentSplit.setDividerPositions(.46, .66); hidden.setVvalue(1); return null; });
            capture(h.stage, "prefab-shadowed-behaviour");
            fx(() -> { ((Button) hidden.lookup("#open-prefab")).fire(); return null; });
            openPrefabWorkspace(h.stage);
            await(() -> fx(() -> sourceInspector.lookup("#remove-behaviour-TitleMenu") instanceof Button));
            for (var answer : List.of(ButtonType.CANCEL, ButtonType.OK)) {
                fx(() -> { ((Button) sourceInspector.lookup("#remove-behaviour-TitleMenu")).fire(); return null; });
                var confirm = chatDialog("arena-remove-behaviour-dialog");
                fx(() -> { ((Button) ((DialogPane) confirm.getScene().getRoot()).lookupButton(answer)).fire(); return null; });
                if (answer == ButtonType.CANCEL) assertTrue(board.load().getFirst().behaviours().contains("TitleMenu"));
            }
            await(() -> fx(() -> sourceInspector.lookup("#remove-behaviour-TitleMenu") == null));
            selectArenas(h.stage);
            await(() -> fx(() -> hidden.lookup("#remove-local-behaviour-TitleMenu") instanceof Button local
                    && !local.getParent().getStyleClass().contains("arena-behaviour-removed")));
            assertEquals(List.of("BlinkLight"), board.load().getFirst().behaviours());
            var arenaTree = fx(() -> (TreeView<String>) currentSplit.lookup("#arena-hierarchy"));
            fx(() -> {
                var lamp = arenaTree.getSelectionModel().getSelectedItem();
                lamp.setExpanded(true);
                arenaTree.getSelectionModel().select(lamp.getChildren().getFirst());
                ((Button) hidden.lookup("#open-prefab")).fire();
                return null;
            });
            openPrefabWorkspace(h.stage);
            await(() -> fx(() -> sourceInspector.lookup("#inspected-copy-id") instanceof Button id && "lens".equals(id.getTooltip().getText())));
            selectArenas(h.stage);
            assertTrue(fx(() -> selectedName(arenaTree, "Lens")));
        }
    }

    @Test void hierarchyDeletesSubtreesAndOnlyEmptyArenasAfterConfirmation() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Workshop", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        ProjectSceneFiles.create(project.rootPath(), "Spare");
        var stored = ProjectSceneFiles.create(project.rootPath(), "Arena A");
        stored.add(null, "room", "Room");
        stored.add("room", "robot", "Robot");
        stored.add("robot", "tool", "Tool");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "Arena A".equals(tree.getRoot().getChildren().getFirst().getValue())));
            var arena = fx(() -> tree.getRoot().getChildren().getFirst());
            fx(() -> { tree.getSelectionModel().select(arena); return null; });
            await(() -> fx(() -> "Room".equals(gameplay(arena).getChildren().getFirst().getValue())));
            fx(() -> {
                var menu = (MenuButton) split.lookup("#arena-commands");
                menu.show();
                assertTrue(menu.getItems().stream().filter(i -> "arena-delete".equals(i.getId())).findFirst().orElseThrow().isDisable());
                menu.hide();
                arena.setExpanded(true);
                var room = gameplay(arena).getChildren().getFirst();
                room.setExpanded(true);
                tree.getSelectionModel().select(room.getChildren().getFirst());
                return null;
            });
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.CANCEL);
            assertEquals("tool", stored.load().getFirst().children().getFirst().children().getFirst().id());
            fx(() -> {
                tree.requestFocus();
                tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DELETE, false, false, false, false));
                return null;
            });
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Room")));
            assertTrue(stored.load().getFirst().children().isEmpty());
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            assertTrue(stored.load().isEmpty());

            // Another author adds a root after the dialog opens.
            hierarchyCommand(split, "delete");
            stored.add(null, "late", "Late arrival");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> "Late arrival".equals(gameplay(arena).getChildren().getFirst().getValue())));
            assertEquals("late", stored.load().getFirst().id());
            fx(() -> { tree.getSelectionModel().select(gameplay(arena).getChildren().getFirst()); return null; });
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.CANCEL);
            assertTrue(Files.exists(project.rootPath().resolve("scenes/Arena A.json")));
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> "Spare".equals(tree.getRoot().getChildren().getFirst().getValue())));
            assertNull(fx(() -> ((ScrollPane) split.lookup("#game-object-inspector")).getContent()));
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage);
            var reopenedTree = fx(() -> (TreeView<?>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "Spare".equals(reopenedTree.getRoot().getChildren().getFirst().getValue())));
        }
    }

    private static void dismissHierarchyDelete(ButtonType choice) throws Exception {
        var stage = chatDialog("arena-delete-dialog");
        fx(() -> {
            var pane = (DialogPane) stage.getScene().getRoot();
            ((Button) pane.lookupButton(choice)).fire();
            return null;
        });
    }

    private static boolean selectedName(TreeView<String> tree, String name) {
        var selected = tree.getSelectionModel().getSelectedItem();
        return !tree.isDisabled() && selected != null && name.equals(selected.getValue());
    }

    private static javafx.geometry.Point2D cellCenter(TreeView<String> tree, String name) throws Exception {
        var point = new AtomicReference<javafx.geometry.Point2D>();
        await(() -> fx(() -> {
            for (var node : tree.lookupAll(".tree-cell")) {
                if (!(node instanceof TreeCell<?> cell) || cell.isEmpty() || !cell.isVisible()
                        || !name.equals(cell.getText())) {
                    continue;
                }
                var bounds = cell.getBoundsInLocal();
                if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                    var center = cell.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                    if (center != null) {
                        point.set(center);
                        return true;
                    }
                }
            }
            return false;
        }));
        return point.get();
    }

    private static void hierarchyCommand(SplitPane split, String command) throws Exception {
        fx(() -> {
            var menu = (MenuButton) split.lookup("#arena-commands");
            menu.show();
            var item = menu.getItems().stream().filter(i -> ("arena-" + command).equals(i.getId())).findFirst().orElseThrow();
            assertFalse(item.isDisable(), "Hierarchy command disabled: " + command);
            menu.hide();
            item.fire();
            return null;
        });
    }

    private static void createInHierarchy(SplitPane split, String command, String name) throws Exception {
        hierarchyCommand(split, command);
        var dialog = chatDialog("arena-new-name");
        fx(() -> {
            ((TextField) dialog.getScene().lookup("#arena-new-name")).setText(name);
            ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
            return null;
        });
    }

    @Test void arenasLoadIndependentlyAndInspectOneGameObject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Arena fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var directory = Files.createDirectory(project.rootPath().resolve("scenes"));
        Files.writeString(directory.resolve("Empty Arena.json"), "{\"gameObjects\":[]}");
        var fixture = directory.resolve("Test Arena.json");
        Files.writeString(fixture, "{}");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage);
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            var inspector = fx(() -> (ScrollPane) split.lookup("#game-object-inspector"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            var empty = fx(() -> tree.getRoot().getChildren().getFirst());
            var arena = fx(() -> tree.getRoot().getChildren().getLast());
            fx(() -> {
                assertEquals("Empty Arena", empty.getValue());
                assertFalse(empty.isExpanded());
                assertEquals("Test Arena", arena.getValue());
                assertNull(inspector.getContent());
                empty.setExpanded(true);
                arena.setExpanded(true);
                return null;
            });
            await(() -> fx(() -> "Arena".equals(empty.getChildren().getFirst().getValue()) && empty.getChildren().getFirst().getChildren().isEmpty()
                    && gameplay(arena).getChildren().getFirst().getValue().startsWith("Could not load")));
            String longName = "A long object name ".repeat(90).strip();
            var document = mapper.createObjectNode();
            var parent = document.putArray("gameObjects").addObject().put("id", "sensor-rig").put("name", "Sensor rig");
            parent.putArray("behaviours").add("Scanner").add("Diagnostics");
            var children = parent.putArray("children");
            children.addObject().put("id", "left").put("name", "Left sensor");
            var readings = children.addObject().put("id", "right").put("name", "Right sensor").putArray("children");
            var manyBehaviours = readings.addObject().put("id", "selected").put("name", longName).putArray("behaviours");
            for (int i = 0; i < 48; i++) manyBehaviours.add("Module" + i);
            for (int i = 0; i < 100; i++) readings.addObject().put("id", "reading-" + i).put("name", "Reading " + i);
            mapper.writeValue(fixture.toFile(), document);
            fx(() -> {arena.setExpanded(false); arena.setExpanded(true); return null;});
            await(() -> fx(() -> "Sensor rig".equals(gameplay(arena).getChildren().getFirst().getValue())));
            fx(() -> {
                var rootObject = gameplay(arena).getChildren().getFirst();
                rootObject.setExpanded(true);
                tree.getSelectionModel().select(rootObject);
                assertEquals("sensor-rig", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                assertEquals(List.of("Scanner", "Diagnostics"), behaviourNames(inspector));
                var rightSensor = rootObject.getChildren().getLast();
                rightSensor.setExpanded(true);
                tree.getSelectionModel().select(rightSensor.getChildren().getFirst());
                assertEquals(1, tree.getSelectionModel().getSelectedItems().size());
                assertEquals("selected", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                assertEquals(48, behaviourNames(inspector).size());
                assertEquals(longName, ((TextField) inspector.getContent().lookup("#inspected-name")).getText());
                return null;
            });
            foreground(h.stage);
            for (int index = 0; index < 2; index++) {
                int divider = index;
                var start = fx(() -> {
                    var node = split.lookupAll(".split-pane-divider").stream()
                            .sorted(Comparator.comparingDouble(Node::getLayoutX)).toList().get(divider);
                    var bounds = node.getBoundsInLocal();
                    return node.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                });
                double initial = fx(() -> split.getDividerPositions()[divider]);
                StudioPlayDesktopTest.dragDivider(start, start.subtract(45, 0));
                assertTrue(fx(() -> split.getDividerPositions()[divider] < initial - .015));
            }
            await(() -> fx(() -> tree.lookupAll(".scroll-bar").stream().filter(Node::isVisible).count() == 2));
            assertTrue(fx(() -> inspector.lookupAll(".scroll-bar").stream().map(ScrollBar.class::cast)
                    .anyMatch(bar -> bar.isVisible() && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL)));
            assertEquals(ScrollPane.ScrollBarPolicy.NEVER, fx(inspector::getHbarPolicy));
            capture(h.stage, "arenas-scroll-overflow");
            fx(() -> {
                tree.getSelectionModel().select(empty);
                assertNotNull(((TitledPane) inspector.getContent()).getContent().lookup("#arena-entry-mode"));
                var rig = gameplay(arena).getChildren().getFirst();
                rig.getChildren().getLast().setExpanded(false);
                tree.getSelectionModel().select(rig);
                assertEquals("sensor-rig", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                return null;
            });
            capture(h.stage, "arenas-inspect-object");
            fx(() -> {
                tree.getSelectionModel().clearSelection();
                assertNull(inspector.getContent());
                return null;
            });
        }
    }

    @Test void aiVisualSharesOnePromptAndDiscardsItOnProjectClose()throws Exception {
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var project=catalog.createProject(new ProjectCreationRequest("AI presentation",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"),mapper);
        RuntimeSettingsStore runtimes=new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        try(var h=harness(catalog,known,setups,windows,runtimes)) {
            open(h,project);await(()->fx(h.stage::isShowing));
            var tabs=fx(()->(TabPane)h.stage.getScene().lookup("#project-tabs"));
            var ai=fx(()->tabs.getTabs().stream().filter(t->"ai-tab".equals(t.getId())).findFirst().orElseThrow());
            var surface=fx(()->h.stage.getScene().lookup("#game-surface"));
            foreground(h.stage);
            fx(()->{surface.requestFocus();return null;});
            var access=fx(()->(ToggleButton)h.stage.getScene().lookup("#ai-prompt-toggle"));
            assertFalse(fx(access::isSelected));
            var inactiveBackground=fx(()->access.getBackground());
            fire(h.stage,"ai-prompt-toggle");
            var prompt=fx(()->(TextArea)h.stage.getScene().lookup("#ai-prompt"));
            assertNotNull(prompt);
            assertTrue(fx(prompt::isDisabled));
            fire(h.stage,"ai-compact-new-chat");
            capture(h.stage,"ai-drawer-initial-focus");
            assertTrue(fx(access::isSelected));
            assertNotEquals(inactiveBackground,fx(access::getBackground),"An open prompt needs a distinct footer control background");
            assertNull(fx(()->h.stage.getScene().lookup("#ai-prompt-collapse")));
            assertSame(prompt,fx(()->h.stage.getScene().getFocusOwner()),"Opening the drawer must move keyboard focus to the prompt");
            await(()->fx(prompt::isFocused));assertFalse(fx(surface::isFocused));
            fx(()->{prompt.setText("Draft across views · personagem");return null;});
            capture(h.stage,"ai-drawer-dark-en");
            fx(()->{
                var scene=h.stage.getScene();
                var host=(SplitPane)scene.lookup("#ai-workspace-host");
                var drawer=(ScrollPane)scene.lookup("#ai-prompt-drawer");
                var upper=host.getItems().getFirst();
                assertTrue(upper.localToScene(upper.getBoundsInLocal()).getMaxY()<=drawer.localToScene(0,0).getY());
                var footer=scene.lookup("#studio-footer-bar");
                assertTrue(drawer.localToScene(drawer.getBoundsInLocal()).getMaxY()<=footer.localToScene(0,0).getY());
                host.setDividerPositions(.45);return null;
            });
            capture(h.stage,"ai-drawer-resized");
            fire(h.stage,"ai-prompt-toggle");
            await(()->fx(surface::isFocused));
            assertFalse(fx(access::isSelected));
            assertNull(fx(()->h.stage.getScene().lookup("#ai-prompt")));
            fire(h.stage,"ai-prompt-toggle");
            assertSame(prompt,fx(()->h.stage.getScene().lookup("#ai-prompt")));
            assertEquals("Draft across views · personagem",fx(prompt::getText));

            fx(()->{tabs.getSelectionModel().select(ai);return null;});
            capture(h.stage,"ai-workspace-dark-en");
            fx(()->{
                var scene=h.stage.getScene();
                assertSame(prompt,scene.lookup("#ai-prompt"));
                assertEquals(1,scene.getRoot().lookupAll("#ai-prompt").size());
                assertNull(scene.lookup("#ai-prompt-drawer"));
                assertTrue(((SplitPane)scene.lookup("#ai-workspace-host")).getItems().size()==1);
                for(String id:List.of("ai-load-chat","ai-attach","ai-send"))
                    assertTrue(scene.lookup("#"+id).isDisabled(),id);
                assertEquals(1,((ListView<?>)scene.lookup("#ai-chats")).getItems().size());
                return null;
            });
            fire(h.stage,"ai-prompt-toggle");await(()->fx(prompt::isFocused));
            assertTrue(fx(access::isSelected),"The inline composer remains visible when its footer icon is clicked");
            assertEquals("Draft across views · personagem",fx(prompt::getText));
            fx(()->{tabs.getSelectionModel().selectFirst();return null;});
            assertSame(prompt,fx(()->h.stage.getScene().lookup("#ai-prompt")));

            // Theme/language/scale changes preserve the one draft and keep constrained layouts scrollable.
            for(Theme theme:Theme.values())for(StudioLanguage language:StudioLanguage.values()) {
                fx(()->{h.window.openPreferences();return null;});var preferences=settings();
                fx(()->{
                    ((ComboBox<Theme>)preferences.getScene().lookup("#theme-select")).setValue(theme);
                    ((ComboBox<StudioLanguage>)preferences.getScene().lookup("#language-select")).setValue(language);
                    selectLayoutFixtureScale(preferences, 2.0);
                    return null;
                });
                fire(preferences,"settings-apply");await(()->fx(()->!preferences.isShowing()));
                fx(()->{h.stage.setWidth(680);h.stage.setHeight(480);return null;});
                capture(h.stage,"ai-drawer-min-200-"+theme+"-"+language);
                fx(()->{
                    var scene=h.stage.getScene();
                    var drawer=(ScrollPane)scene.lookup("#ai-prompt-drawer");
                    var host=(SplitPane)scene.lookup("#ai-workspace-host");
                    assertTrue(drawer.getHeight()>=90);
                    assertTrue(((javafx.scene.layout.Region)host.getItems().getFirst()).getHeight()>=80);
                    assertEquals(1,scene.getRoot().lookupAll("#ai-prompt").size());
                    assertEquals("Draft across views · personagem",prompt.getText());
                    assertEquals(language==StudioLanguage.PORTUGUESE?"IA":"AI",ai.getText());
                    assertUniformTabs(tabs);
                    ((ScrollPane)scene.lookup("#project-workspace-scroll")).setVvalue(1);
                    drawer.setVvalue(1);
                    return null;
                });
                capture(h.stage,"ai-drawer-min-200-bottom-"+theme+"-"+language);
                fx(()->{
                    var scene=h.stage.getScene();
                    var drawer=(ScrollPane)scene.lookup("#ai-prompt-drawer");
                    var visible=drawer.lookup(".viewport");
                    var viewport=visible.localToScene(visible.getBoundsInLocal());
                    var send=scene.lookup("#ai-send");
                    var command=send.localToScene(send.getBoundsInLocal());
                    assertTrue(command.getMaxY()<=viewport.getMaxY()+1,"Scrolling must reveal the bottom prompt controls");
                    tabs.getSelectionModel().select(ai);return null;
                });
                capture(h.stage,"ai-workspace-min-200-"+theme+"-"+language);
                fx(()->{tabs.getSelectionModel().selectFirst();return null;});
            }
            fx(()->{h.stage.setWidth(1200);h.stage.setHeight(850);h.window.openPreferences();return null;});
            var finalPreferences=settings();
            fx(()->{
                ((ComboBox<StudioLanguage>)finalPreferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                ((ComboBox<Double>)finalPreferences.getScene().lookup("#scale-select")).setValue(1.);
                return null;
            });
            fire(finalPreferences,"settings-apply");await(()->fx(()->!finalPreferences.isShowing()));
            fx(()->{tabs.getSelectionModel().select(ai);return null;});
            capture(h.stage,"ai-workspace-light-pt");
            fx(()->{h.window.openPreferences();return null;});var configuration=settings();
            capture(configuration,"ai-settings-chatgpt-only");
            fx(()->{
                var scene=configuration.getScene();
                assertEquals("Codex",((Label)scene.lookup("#ai-agent")).getText());
                assertEquals("Login ChatGPT",((Label)scene.lookup("#ai-authentication")).getText());
                assertTrue(scene.lookup("#ai-login").isDisabled());
                assertNull(scene.lookup("#ai-api-key"));return null;
            });
            fire(configuration,"settings-cancel");
            closeProject(h);
            assertEquals("",fx(prompt::getText),"Closing a project must discard its transient prompt");
            open(h,project);await(()->fx(h.stage::isShowing));fire(h.stage,"ai-prompt-toggle");
            assertNotSame(prompt,fx(()->h.stage.getScene().lookup("#ai-prompt")));
            assertEquals("",fx(()->((TextArea)h.stage.getScene().lookup("#ai-prompt")).getText()));
        }
    }
    @Test void playConfirmsAndSavesAllEditedDocumentsBeforeStarting() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("Play saves", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var first = project.rootPath().resolve("src/first.pbs");
        var second = project.rootPath().resolve("src/second.pbs");
        Files.writeString(first, "fn first() {}\n");
        Files.writeString(second, "fn second() {}\n");
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore() {
            public String load() { return "/fixture/runtime"; }
            public void save(String path) {}
        };
        var starts = new AtomicInteger();
        var observed = new AtomicReference<List<String>>();
        ExecutionControllerFactory executions = (ref, setup, session) -> new ExecutionController() {
            @SuppressWarnings("unchecked") public p.studio.api.operation.OperationHandle<ExecutionSnapshot> play() {
                try { observed.set(List.of(Files.readString(first), Files.readString(second))); }
                catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                starts.incrementAndGet();
                return (p.studio.api.operation.OperationHandle<ExecutionSnapshot>) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class[]{p.studio.api.operation.OperationHandle.class}, (proxy, method, args) -> {
                            if (method.getName().equals("completion")) return CompletableFuture.completedFuture(session.snapshot());
                            throw new AssertionError(method.getName());
                        });
            }
            public void stop() {} public void close() {}
        };
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference ref) {} public void shutdown(ProjectReference ref) {}
        };
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, runtimes, executions, sessions)) {
            openCode(h, project);
            var files = showFilesForOpening(h);
            var one = openAuthoringDocument(h.stage, files, "first.pbs");
            fx(() -> { replaceEditorText(one, 0, 0, "// edited first\n"); return null; });
            var two = openAuthoringDocument(h.stage, files, "second.pbs");
            fx(() -> { replaceEditorText(two, 0, 0, "// edited second\n"); return null; });
            fire(h.stage, "play");
            var dialog = chatDialog("code-document-play-dialog");
            assertEquals(0, starts.get());
            fire(dialog, "code-document-play-cancel");
            await(() -> fx(() -> !dialog.isShowing()));
            assertEquals("fn first() {}\n", Files.readString(first));
            assertEquals(0, starts.get());
            fire(h.stage, "play");
            var saveDialog = chatDialog("code-document-play-dialog");
            fire(saveDialog, "code-document-play-save");
            await(() -> starts.get() == 1);
            assertEquals(List.of("// edited first\nfn first() {}\n", "// edited second\nfn second() {}\n"), observed.get());
        }
    }

    @Test void startingPlayCollapsesThePromptWithoutDiscardingTheText()throws Exception {
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var project=catalog.createProject(new ProjectCreationRequest("Play navigation",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"),mapper);
        RuntimeSettingsStore runtimes=new RuntimeSettingsStore(){public String load(){return "/fixture/runtime";}public void save(String path){}};
        var starts=new AtomicInteger();
        ExecutionControllerFactory executions=(ref,setup,session)->new ExecutionController(){
            @SuppressWarnings("unchecked") public p.studio.api.operation.OperationHandle<ExecutionSnapshot> play(){
                starts.incrementAndGet();
                return (p.studio.api.operation.OperationHandle<ExecutionSnapshot>)Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class[]{p.studio.api.operation.OperationHandle.class},(proxy,method,args)->{
                            if(method.getName().equals("completion"))return CompletableFuture.completedFuture(session.snapshot());
                            throw new AssertionError(method.getName());
                        });
            }
            public void stop(){} public void close(){}
        };
        try(var h=harness(catalog,known,setups,windows,runtimes,executions)) {
            open(h,project);await(()->fx(h.stage::isShowing));StudioPlayDesktopTest.focus(h.stage);
            var tabs=fx(()->(TabPane)h.stage.getScene().lookup("#project-tabs"));
            fire(h.stage,"ai-prompt-toggle");
            fire(h.stage,"ai-compact-new-chat");
            var prompt=fx(()->(TextArea)h.stage.getScene().lookup("#ai-prompt"));
            fx(()->{prompt.setText("Keep this draft while playing");tabs.getSelectionModel().selectLast();return null;});
            // Exercise starting from the AI tab, and then from Gameplay with an open drawer.
            for(int expected=1;expected<=2;expected++) {
                fire(h.stage,"play");int count=expected;await(()->starts.get()==count);
                await(()->fx(()->"game-surface".equals(h.stage.getScene().getFocusOwner().getId())));
                fx(()->{
                    assertEquals("gameplay-tab",tabs.getSelectionModel().getSelectedItem().getId());
                    assertNull(h.stage.getScene().lookup("#ai-prompt-drawer"));
                    assertFalse(((ToggleButton)h.stage.getScene().lookup("#ai-prompt-toggle")).isSelected());
                    assertEquals("Keep this draft while playing",prompt.getText());return null;
                });
                fire(h.stage,"ai-prompt-toggle");
                assertSame(prompt,fx(()->h.stage.getScene().lookup("#ai-prompt")));
            }
            capture(h.stage,"ai-footer-active-uniform-tabs");
        }
    }
    private static void assertUniformTabs(TabPane tabs) {
        var headers=tabs.lookupAll(".tab").stream().filter(javafx.scene.layout.Region.class::isInstance)
                .map(javafx.scene.layout.Region.class::cast).toList();
        assertTrue(headers.size()>=2);
        double width=headers.getFirst().getWidth();
        for(var header:headers)assertEquals(width,header.getWidth(),1,"All tab headers must have equal width");
    }
    @Test @SuppressWarnings("unchecked") void localChatsSynchronizeDraftsDialogsAndProjectLifetime()throws Exception {
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var project=catalog.createProject(new ProjectCreationRequest("Local chats",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
        var other=catalog.createProject(new ProjectCreationRequest("Another project",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"),mapper);
        RuntimeSettingsStore runtimes=new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        try(var h=harness(catalog,known,setups,windows,runtimes)) {
            open(h,project);await(()->fx(h.stage::isShowing));StudioPlayDesktopTest.focus(h.stage);
            var tabs=fx(()->(TabPane)h.stage.getScene().lookup("#project-tabs"));
            fire(h.stage,"ai-prompt-toggle");
            var prompt=fx(()->(TextArea)h.stage.getScene().lookup("#ai-prompt"));
            var selector=fx(()->(ComboBox<Object>)h.stage.getScene().lookup("#ai-chat-select"));
            assertTrue(fx(prompt::isDisabled));assertTrue(fx(selector::isDisabled));
            fire(h.stage,"ai-compact-new-chat");
            var a=fx(selector::getValue);
            assertNotNull(a);assertEquals("gameplay-tab",fx(()->tabs.getSelectionModel().getSelectedItem().getId()));
            String draftA="A\ntexto com espaços  ",draftB="B · personagem";
            fx(()->{prompt.setText(draftA);tabs.getSelectionModel().selectLast();return null;});
            var list=fx(()->(ListView<Object>)h.stage.getScene().lookup("#ai-chats"));
            fire(h.stage,"ai-new-chat");var b=fx(selector::getValue);assertNotEquals(a,b);
            fx(()->{assertEquals("",prompt.getText());prompt.setText(draftB);list.getSelectionModel().select(a);return null;});
            assertEquals(draftA,fx(prompt::getText));assertEquals(a,fx(selector::getValue));
            fx(()->{tabs.getSelectionModel().selectFirst();selector.setValue(b);return null;});
            assertEquals(draftB,fx(prompt::getText));assertEquals(b,fx(()->list.getSelectionModel().getSelectedItem()));
            fx(()->{list.getSelectionModel().clearSelection();selector.setValue(null);return null;});
            await(()->fx(()->b.equals(selector.getValue())&&b.equals(list.getSelectionModel().getSelectedItem())));
            assertEquals(draftB,fx(prompt::getText));

            chatAction(h.stage,"ai-compact-rename-chat");Stage rename=chatDialog("ai-rename-dialog");
            fx(()->{((TextField)rename.getScene().lookup("#ai-rename-title")).setText(" \n ");return null;});
            fire(rename,"ai-dialog-confirm");
            assertTrue(fx(rename::isShowing));assertTrue(fx(()->rename.getScene().lookup("#ai-rename-error").isVisible()));
            assertEquals(b,fx(selector::getValue));assertEquals(draftB,fx(prompt::getText));
            fx(()->{((TextField)rename.getScene().lookup("#ai-rename-title")).setText("  Sprite work  ");return null;});
            fire(rename,"ai-dialog-confirm");await(()->fx(()->!rename.isShowing()));
            var renamedB=fx(selector::getValue);
            fx(()->{assertEquals("Sprite work",((Labeled)selector.getButtonCell()).getText());
                assertEquals(renamedB,list.getSelectionModel().getSelectedItem());
                assertTrue(((Label)h.stage.getScene().lookup("#ai-chat-title")).getText().contains("Sprite work"));
                assertEquals(draftB,prompt.getText());tabs.getSelectionModel().selectLast();return null;});
            fire(h.stage,"ai-rename-chat");Stage cancelledRename=chatDialog("ai-rename-dialog");
            fx(()->{((TextField)cancelledRename.getScene().lookup("#ai-rename-title")).setText("Do not apply");return null;});
            fire(cancelledRename,"ai-dialog-cancel");assertEquals(renamedB,fx(selector::getValue));
            fx(()->{tabs.getSelectionModel().selectFirst();return null;});
            chatAction(h.stage,"ai-compact-delete-chat");Stage cancelledDelete=chatDialog("ai-delete-dialog");
            assertTrue(fx(()->((DialogPane)cancelledDelete.getScene().lookup("#ai-delete-dialog")).getContentText().contains("Sprite work")));
            fire(cancelledDelete,"ai-dialog-cancel");assertEquals(2,fx(()->list.getItems().size()));assertEquals(draftB,fx(prompt::getText));
            capture(h.stage,"ai-local-chats-footer");

            fx(()->{tabs.getSelectionModel().selectLast();return null;});
            fire(h.stage,"ai-delete-chat");fire(chatDialog("ai-delete-dialog"),"ai-dialog-confirm");
            assertEquals(a,fx(selector::getValue));assertEquals(draftA,fx(prompt::getText));
            fire(h.stage,"ai-new-chat");var c=fx(selector::getValue);
            fx(()->{prompt.setText("C");list.getSelectionModel().select(a);return null;});
            fire(h.stage,"ai-delete-chat");fire(chatDialog("ai-delete-dialog"),"ai-dialog-confirm");
            assertEquals(c,fx(selector::getValue));assertEquals("C",fx(prompt::getText));
            fire(h.stage,"ai-delete-chat");fire(chatDialog("ai-delete-dialog"),"ai-dialog-confirm");
            assertTrue(fx(()->list.getItems().isEmpty()));assertNull(fx(selector::getValue));assertTrue(fx(prompt::isDisabled));
            assertTrue(fx(()->h.stage.getScene().lookup("#ai-rename-chat").isDisabled()));
            assertTrue(fx(()->h.stage.getScene().lookup("#ai-delete-chat").isDisabled()));
            fire(h.stage,"ai-new-chat");
            fx(()->{prompt.setText("Discard on close");h.window.openPreferences();return null;});Stage preferences=settings();
            fx(()->{((ComboBox<Theme>)preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>)preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);return null;});
            fire(preferences,"settings-apply");await(()->fx(()->!preferences.isShowing()));
            assertEquals("Discard on close",fx(prompt::getText));
            fire(h.stage,"ai-rename-chat");Stage portugueseRename=chatDialog("ai-rename-dialog");
            assertEquals("Renomear chat",fx(portugueseRename::getTitle));
            fx(()->{((TextField)portugueseRename.getScene().lookup("#ai-rename-title")).setText("Trabalho local");return null;});
            fire(portugueseRename,"ai-dialog-confirm");capture(h.stage,"ai-local-chats-light-pt");
            fire(h.stage,"ai-rename-chat");Stage pending=chatDialog("ai-rename-dialog");
            // Closing with a dialog open must discard it without applying its edited title.
            closeProject(h);assertFalse(fx(pending::isShowing));
            assertEquals("",fx(prompt::getText));assertTrue(fx(()->list.getItems().isEmpty()));
            open(h,project);await(()->fx(h.stage::isShowing));fire(h.stage,"ai-prompt-toggle");
            var reopenedSelector=fx(()->(ComboBox<?>)h.stage.getScene().lookup("#ai-chat-select"));
            assertTrue(fx(()->reopenedSelector.getItems().isEmpty()));
            fire(h.stage,"ai-compact-new-chat");
            fx(()->{((TextArea)h.stage.getScene().lookup("#ai-prompt")).setText("First project only");return null;});
            closeProject(h);open(h,other);await(()->fx(h.stage::isShowing));fire(h.stage,"ai-prompt-toggle");
            assertTrue(fx(()->((ComboBox<?>)h.stage.getScene().lookup("#ai-chat-select")).getItems().isEmpty()));
            assertEquals("",fx(()->((TextArea)h.stage.getScene().lookup("#ai-prompt")).getText()));
        }
    }
    @Test void geometryAndSettingsSurviveCoordinatorRestartAndKeepScopesSeparate()throws Exception {
        var mapper=new ObjectMapper();var setups=new ProjectLocalStudioSetupStore(mapper);
        var catalog=new ProjectCatalogService(temporary.resolve("projects"),mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known.txt"),catalog);
        var a=catalog.createProject(new ProjectCreationRequest("A",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));
        var b=catalog.createProject(new ProjectCreationRequest("B",catalog.projectsRoot(),"pbs",1,ProjectTarget.Game,"src",4,null));known.remember(a);known.remember(b);
        var manifest=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(a.rootPath().resolve("prometeu.json").toFile());
        manifest.put("memcard_slots",1);mapper.writeValue(a.rootPath().resolve("prometeu.json").toFile(),manifest);
        Path file=temporary.resolve("windows.json");
        var windows=new p.studio.core.project.preferences.JsonWindowStateStore(file,mapper);
        var runtimes=new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"),mapper);
        Path installation=Files.createDirectories(temporary.resolve("runtime"));
        assertTrue(Files.writeString(installation.resolve(System.getProperty("os.name").startsWith("Windows")?"prometeu-runtime.exe":"prometeu-runtime"),"fixture").toFile().setExecutable(true));
        try(var first=harness(catalog,known,setups,windows,runtimes)){
            fx(()->{first.window.launcherStage().setWidth(880);first.window.launcherStage().setHeight(610);first.window.openPreferences();return null;});
            Stage draft=settings();fx(()->{((TextField)draft.getScene().lookup("#global-runtime-path")).setText(installation.toString());return null;});
            fire(draft,"settings-cancel");assertNull(runtimes.load(),"Cancel must not publish the runtime");
            fx(()->{first.window.openPreferences();return null;});Stage applied=settings();
            fx(()->{((TextField)applied.getScene().lookup("#global-runtime-path")).setText(installation.toString());return null;});
            fire(applied,"settings-apply");await(()->fx(()->!applied.isShowing()));assertEquals(installation.toString(),runtimes.load());
            open(first,a);fx(()->{first.stage.setWidth(1040);first.stage.setHeight(730);first.window.openProjectSettings(false);return null;});
            Stage config=settings();fx(()->{assertTrue(((CheckBox)config.getScene().lookup("#runtime-inherit")).isSelected());
                assertTrue(((Label)config.getScene().lookup("#effective-runtime")).getText().contains(installation.toString()));return null;});
            fire(config,"settings-apply");await(()->fx(()->!config.isShowing()));assertNull(setups.load(a).prometeuRuntimePath());
            fire(first.stage,"play");assertTrue(fx(()->first.stage.getScene().lookup("#configure-action").isVisible()),"Missing save must lead to settings before starting execution");
            fire(first.stage,"configure-action");Stage saving=settings();
            fx(()->{var discard=(CheckBox)saving.getScene().lookup("#disposable-save");assertFalse(discard.isSelected());discard.setSelected(true);return null;});
            fire(saving,"settings-apply");await(()->fx(()->!saving.isShowing()));assertNull(setups.load(a).memcardPath());
            closeProject(first);open(first,b);fx(()->{first.stage.setWidth(820);first.stage.setHeight(620);return null;});closeProject(first);
            capture(first.window.launcherStage(),"settings-launcher");
        }
        var reopened=new p.studio.core.project.preferences.JsonWindowStateStore(file,mapper);
        try(var second=harness(catalog,known,setups,reopened,runtimes)){
            assertEquals(880,fx(()->second.window.launcherStage().getWidth()),3);assertEquals(610,fx(()->second.window.launcherStage().getHeight()),3);
            open(second,a);assertEquals(1040,fx(second.stage::getWidth),3);assertEquals(730,fx(second.stage::getHeight),3);
            fire(second.stage,"play");assertTrue(fx(()->second.stage.getScene().lookup("#configure-action").isVisible()),"Disposable choice must reset on project reopening");
            Thread.sleep(350);fx(()->{second.stage.toFront();second.stage.setMaximized(true);return null;});
            try{await(()->reopened.load(a).map(WindowGeometry::maximized).orElse(false));}
            catch(AssertionError failure){fail("maximized="+fx(second.stage::isMaximized)+" geometry="+reopened.load(a),failure);}
        }
        try(var third=harness(catalog,known,setups,new p.studio.core.project.preferences.JsonWindowStateStore(file,mapper),runtimes)){
            open(third,a);await(()->fx(third.stage::isMaximized));Thread.sleep(350);
            fx(()->{third.stage.setMaximized(false);return null;});
            try{await(()->fx(()->Math.abs(third.stage.getWidth()-1040)<3&&Math.abs(third.stage.getHeight()-730)<3));}
            catch(AssertionError failure){fail("restored="+fx(()->third.stage.getWidth()+"x"+third.stage.getHeight()+" maximized="+third.stage.isMaximized())+" saved="+reopened.load(a),failure);}
            closeProject(third);open(third,b);assertEquals(820,fx(third.stage::getWidth),3);assertEquals(620,fx(third.stage::getHeight),3);
            fx(()->{third.window.openProjectSettings(false);return null;});Stage config=settings();
            fx(()->{((CheckBox)config.getScene().lookup("#runtime-inherit")).setSelected(false);((TextField)config.getScene().lookup("#runtime-path")).setText(temporary.resolve("invalid").toString());return null;});
            fire(config,"settings-apply");await(()->fx(()->!((Label)config.getScene().lookup("#settings-feedback")).getText().isBlank()));
            assertNull(setups.load(b).prometeuRuntimePath(),"Invalid override must not be saved");fire(config,"settings-cancel");
            capture(third.stage,"iteration-project");
        }
    }

    @Test void completeProjectFlowWindowsAppearanceWizardAndRecovery()throws Exception {
        var mapper=new ObjectMapper();Path projects=Files.createDirectories(temporary.resolve("projects"));
        var setups=new ProjectLocalStudioSetupStore(mapper);var catalog=new ProjectCatalogService(projects,mapper,setups);
        var known=new KnownProjectsService(temporary.resolve("known-projects.txt"),catalog);
        var template=new ProjectLanguageTemplate("pbs",List.of(new ProjectLanguageTemplate.StdlibOption(1,ProjectLanguageTemplate.Stability.DEFAULT)),
                new ProjectLanguageTemplate.StdlibOption(1,ProjectLanguageTemplate.Stability.DEFAULT),List.of("src"),"src");
        var seed=catalog.createProject(new ProjectCreationRequest("Existing Game",projects,"pbs",1,ProjectTarget.Game,"src",4,null));
        var initial=PresentationSettings.defaults(Locale.ENGLISH);
        var resources=new WindowResources(initial,new SettingsStore(){public PresentationSettings load(){return initial;}public void save(PresentationSettings value){assertFalse(Platform.isFxApplicationThread());}});
        var worker=Executors.newFixedThreadPool(3);var sessionsOpened=new AtomicInteger();var sessionsClosed=new AtomicInteger();
        var failOpen=new AtomicBoolean();var hold=new AtomicReference<CountDownLatch>();
        var localStore = new ProjectLocalStudioStateStore(mapper);
        ProjectSessionFactory sessions=new ProjectSessionFactory(){
            public ProjectSession open(ProjectReference ref){throw new AssertionError("editor session must not start");}
            public ProjectSession openForPlay(ProjectReference ref){
                assertFalse(Platform.isFxApplicationThread());var latch=hold.getAndSet(null);
                if(latch!=null)try{assertTrue(latch.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}
                if(failOpen.get())throw new IllegalStateException("session-fixture-failure");
                sessionsOpened.incrementAndGet();var execution=new DefaultExecutionSession();var setup=setups.load(ref);
                var localState = new AtomicReference<>(localStore.load(ref));
                return (ProjectSession)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{ProjectSession.class},(proxy,method,args)->switch(method.getName()){
                    case "projectReference"->ref;
                    case "projectLocalStudioSetup"->setup;
                    case "executionSession"->execution;
                    case "solution", "bundledSources", "sourceReader", "documents", "images", "glyphBanks" -> Optional.empty();
                    case "projectLocalStudioState" -> localState.get();
                    case "replaceProjectLocalStudioState" -> {
                        localState.set((ProjectLocalStudioState) args[0]);
                        yield null;
                    }
                    case "saveProjectLocalStudioState" -> {
                        assertFalse(Platform.isFxApplicationThread());
                        localStore.save(ref, localState.get());
                        yield null;
                    }
                    case "close" -> {
                        assertFalse(Platform.isFxApplicationThread());
                        localStore.save(ref, localState.get());
                        execution.close();
                        sessionsClosed.incrementAndGet();
                        yield null;
                    }
                    default -> {
                        if (method.isDefault()) yield java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                        throw new AssertionError(method.getName());
                    }
                });
            }
        };
        var geometries=new ConcurrentHashMap<Path,WindowGeometry>();
        WindowStateStore windows=new WindowStateStore(){
            public Optional<WindowGeometry> load(ProjectReference ref){assertFalse(Platform.isFxApplicationThread());return Optional.ofNullable(geometries.get(ref.rootPath()));}
            public void save(ProjectReference ref,WindowGeometry geometry){assertFalse(Platform.isFxApplicationThread());geometries.put(ref.rootPath(),geometry);}
        };
        Stage stage=fx(Stage::new);
        var window=fx(()->new StudioWindowCoordinator(stage,catalog,known,sessions,null,(p,s)->{},worker,resources,()->List.of(template),windows));
        try {
            fx(()->{window.showLauncher();return null;});Stage launcher=fx(window::launcherStage);
            fx(()->{for(String id:List.of("studio-shell","theme-select","language-select","typeface-select","scale-select"))
                assertNull(launcher.getScene().lookup("#"+id),"Project selection must not contain "+id);
                var menu=((MenuBar)launcher.getScene().lookup("#studio-menus")).getMenus().getFirst();
                assertEquals("Prometeu Studio",menu.getText());assertNotNull(menu.getGraphic());
                var chooser=launcher.getScene().lookup("#project-chooser");
                assertTrue(chooser.lookupAll(".label").stream().filter(n->n instanceof Label).noneMatch(n->"Prometeu Studio".equals(((Label)n).getText())),"Brand must appear once, in the menu");
                return null;});
            await(()->fx(()->!launcher.getScene().lookup("#open-project").isDisabled()));
            assertFalse(fx(stage::isShowing));capture(launcher,"launcher-dark");
            double[] before=launcherLayout(launcher);
            assertTrue(before[0]>=900,"The default chooser should provide a wider project list");
            fx(()->{launcher.setWidth(launcher.getWidth()+140);launcher.setHeight(launcher.getHeight()+80);return null;});
            capture(launcher,"launcher-expanded");double[] expanded=launcherLayout(launcher);
            assertEquals(expanded[0]-before[0],expanded[2]-before[2],3,"Frame must follow viewport width");
            assertEquals(expanded[1]-before[1],expanded[3]-before[3],3,"Frame must follow viewport height");
            assertTrue(expanded[4]>before[4]+40,"Additional window height must reach the project list");
            fx(()->{launcher.setWidth(launcher.getWidth()-140);launcher.setHeight(launcher.getHeight()-80);return null;});
            capture(launcher,"launcher-restored");double[] restored=launcherLayout(launcher);
            assertEquals(before[2],restored[2],3,"Frame must shrink with the window");
            assertEquals(before[3],restored[3],3,"Frame must shrink with the window");
            System.out.println("launcher layout [viewportW, viewportH, frameW, frameH, listH]: default="+Arrays.toString(before)+", expanded="+Arrays.toString(expanded)+", restored="+Arrays.toString(restored));
            double[] normalWindow=fx(()->new double[]{launcher.getWidth(),launcher.getHeight()});
            fx(()->{launcher.setWidth(600);launcher.setHeight(440);return null;});capture(launcher,"launcher-minimum");
            fx(()->{((ScrollPane)launcher.getScene().lookup("#launcher-scroll")).setVvalue(1);return null;});capture(launcher,"launcher-minimum-actions");
            fx(()->{
                var page=(ScrollPane)launcher.getScene().lookup("#launcher-scroll");var viewport=page.lookup(".viewport");
                var bounds=viewport.localToScene(viewport.getBoundsInLocal());
                for(String id:List.of("open-project","add-project","new-project","forget-project")){
                    var button=launcher.getScene().lookup("#"+id);var area=button.localToScene(button.getBoundsInLocal());
                    assertTrue(bounds.contains(area.getCenterX(),area.getCenterY()),id+" must remain reachable in a small window");
                }
                launcher.setWidth(normalWindow[0]);launcher.setHeight(normalWindow[1]);page.setVvalue(0);return null;
            });
            // Add remembers and selects without opening. Forget removes only the persisted reference.
            fx(()->{window.addProjectManifest(seed.rootPath().resolve("prometeu.json"));return null;});
            await(()->fx(()->!launcher.getScene().lookup("#forget-project").isDisabled()));
            assertEquals(0,sessionsOpened.get());fire(launcher,"forget-project");
            await(()->fx(()->launcher.getScene().lookup("#open-project").isDisabled()&&!launcher.getScene().lookup("#add-project").isDisabled()));
            assertTrue(Files.isRegularFile(seed.rootPath().resolve("prometeu.json")));assertTrue(known.listKnownProjects().isEmpty());
            fx(()->{window.addProjectManifest(seed.rootPath().resolve("prometeu.json"));return null;});
            await(()->fx(()->!launcher.getScene().lookup("#open-project").isDisabled()));
            long started=System.nanoTime();fire(launcher,"open-project");capture(shield(),"shield-ready");
            assertFalse(fx(stage::isShowing));assertFalse(fx(launcher::isShowing));
            await(()->fx(()->window.projectSession()!=null));assertTrue(System.nanoTime()-started>=TimeUnit.SECONDS.toNanos(1));
            assertTrue(fx(stage::isShowing));capture(stage,"project-ready");
            fx(()->{stage.setWidth(1040);stage.setHeight(730);window.requestCloseProject();return null;});
            await(()->fx(()->launcher.isShowing()&&!launcher.getScene().lookup("#open-project").isDisabled()));
            // Keyboard opening uses the selected project and restores its geometry.
            fx(()->{Node list=launcher.getScene().lookup("#known-projects");list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));return null;});
            await(()->fx(()->window.projectSession()!=null));assertEquals(1040,fx(stage::getWidth),3);assertEquals(730,fx(stage::getHeight),3);
            fx(()->{assertNull(stage.getScene().lookup("#runtime-path"));assertNull(stage.getScene().lookup("#theme-select"));
                assertNotNull(stage.getScene().lookup("#project-tabs"));window.openPreferences();return null;});
            Stage preferences=settings();
            fx(()->{((ComboBox<Theme>)preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>)preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);return null;});
            fire(preferences,"settings-apply");await(()->fx(()->!preferences.isShowing()));
            fx(()->{window.requestCloseProject();return null;});await(()->fx(()->launcher.isShowing()&&!launcher.getScene().lookup("#new-project").isDisabled()));
            // A wizard cancellation does not leave a stale wizard owner behind.
            fire(launcher,"new-project");await(()->fx(()->Window.getWindows().stream().anyMatch(w->w.isShowing()&&w.getScene().lookup("#wizard-name")!=null)));
            fire(wizard(),"wizard-cancel");fire(launcher,"new-project");
            await(()->fx(()->Window.getWindows().stream().anyMatch(w->w.isShowing()&&w.getScene().lookup("#wizard-name")!=null)));
            Stage wizard=wizard();fire(wizard,"wizard-next");
            assertFalse(fx(()->((Label)wizard.getScene().lookup("#wizard-feedback")).getText().isBlank()));
            fx(()->{((TextField)wizard.getScene().lookup("#wizard-name")).setText("New Adventure");return null;});
            fire(wizard,"wizard-next");fire(wizard,"wizard-back");
            assertEquals("New Adventure",fx(()->((TextField)wizard.getScene().lookup("#wizard-name")).getText()));
            fire(wizard,"wizard-next");fire(wizard,"wizard-next");fire(wizard,"wizard-next");fire(wizard,"wizard-next");
            // The selector and wizard inherit presentation chosen in the project window.
            assertTrue(fx(()->((Label)wizard.getScene().lookup("#wizard-summary")).getText().contains("Nome: New Adventure")));
            capture(wizard,"wizard-confirm-light-pt");fire(wizard,"wizard-create");
            await(()->fx(()->window.projectSession()!=null));assertEquals("New Adventure",fx(()->window.projectSession().projectReference().name()));
            Path created=projects.resolve("new-adventure");assertTrue(Files.isRegularFile(created.resolve("prometeu.json")));assertTrue(Files.isDirectory(created.resolve("src")));
            fx(()->{window.openPreferences();return null;});Stage scalePreferences=settings();
            fx(()->{((ComboBox<Double>)scalePreferences.getScene().lookup("#scale-select")).setValue(1.5);return null;});
            fire(scalePreferences,"settings-apply");await(()->fx(()->!scalePreferences.isShowing()));
            fx(()->{window.requestCloseProject();return null;});
            await(()->fx(()->launcher.isShowing()&&!launcher.getScene().lookup("#open-project").isDisabled()));capture(launcher,"launcher-light-pt-150");
            fx(()->{((ScrollPane)launcher.getScene().lookup("#launcher-scroll")).setVvalue(1);return null;});capture(launcher,"launcher-light-pt-150-actions");
            failOpen.set(true);fire(launcher,"open-project");
            await(()->fx(()->launcher.isShowing()&&((Label)launcher.getScene().lookup("#launcher-notice")).getText().contains("log do Studio")));assertFalse(fx(()->((Label)launcher.getScene().lookup("#launcher-notice")).getText().contains("session-fixture-failure")));
            assertNull(fx(window::projectSession));assertTrue(fx(()->!launcher.getScene().lookup("#open-project").isDisabled()));capture(launcher,"open-failure");
            failOpen.set(false);var latch=new CountDownLatch(1);hold.set(latch);fire(launcher,"open-project");
            await(()->hold.get()==null);var stopped=fx(window::closeAsync).toCompletableFuture();assertFalse(stopped.isDone());
            latch.countDown();stopped.get(15,TimeUnit.SECONDS);Thread.sleep(1100);
            assertFalse(fx(stage::isShowing));assertFalse(fx(launcher::isShowing));assertEquals(sessionsOpened.get(),sessionsClosed.get());
            assertTrue(fx(()->Window.getWindows().stream().noneMatch(Window::isShowing)));
            System.out.println("project desktop: sessions="+sessionsOpened.get()+", closed="+sessionsClosed.get()+", os="+System.getProperty("os.name")+", java="+System.getProperty("java.version"));
        } finally {fx(window::closeAsync).toCompletableFuture().get(15,TimeUnit.SECONDS);worker.shutdown();assertTrue(worker.awaitTermination(15,TimeUnit.SECONDS));}
    }
    static double[] launcherLayout(Stage launcher)throws Exception {
        return fx(()->{
            var page=(ScrollPane)launcher.getScene().lookup("#launcher-scroll");
            var frame=(javafx.scene.layout.Region)launcher.getScene().lookup("#projects-frame");
            var list=(ListView<?>)launcher.getScene().lookup("#known-projects");
            return new double[]{page.getViewportBounds().getWidth(),page.getViewportBounds().getHeight(),frame.getWidth(),frame.getHeight(),list.getHeight()};
        });
    }
    static void capture(Window stage,String name)throws Exception {
        Thread.sleep(120);
        fx(()->{
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            writeCapture(stage, name, stage.getScene().snapshot(null));
            return null;
        });
    }

    private static void writeCapture(Window stage, String name, javafx.scene.image.WritableImage image) throws Exception {
        var output = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(),
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++) {
            for (int x = 0; x < output.getWidth(); x++) {
                output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            }
        }
        Path directory = Path.of(System.getProperty("studio.test.projectsCaptures"));
        Files.createDirectories(directory);
        javax.imageio.ImageIO.write(output, "png", directory.resolve(name + ".png").toFile());
        Files.writeString(directory.resolve(name + ".txt"), "os=" + System.getProperty("os.name")
                + "\njava=" + System.getProperty("java.version") + "\noutputScale=" + stage.getOutputScaleX()
                + "x" + stage.getOutputScaleY() + "\nscene=" + image.getWidth() + "x" + image.getHeight() + "\n");
    }

}
