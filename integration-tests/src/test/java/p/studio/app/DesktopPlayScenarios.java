package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.*;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.studio.api.automation.ControlDeniedException;
import p.studio.api.execution.*;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.*;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.api.shipper.Shipper;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.core.execution.DefaultExecutionControllerFactory;
import p.studio.core.project.*;
import p.studio.core.project.preferences.JsonRuntimeSettingsStore;
import p.studio.core.project.preferences.JsonWindowStateStore;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.play.ExecutionLogConsole;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

/** Actual new frontend, real compiler/packer and direct installed native process. */
public class DesktopPlayScenarios {
    public Path temporary;

    static <T> T fx(Callable<T> action) throws Exception {
        var future = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                future.complete(action.call());
            } catch (Throwable f) {
                future.completeExceptionally(f);
            }
        });
        return future.get(15, TimeUnit.SECONDS);
    }

    public static void toolkit() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
    }

    public static void stopToolkit() {
        Platform.exit();
    }

    private record AdmittedCartridge(
            Path directory, String preparedSha256, String verifiedSha256) {}

    private StudioWindowCoordinator projectWindow(
            ConfigurableApplicationContext app, Stage stage, Path root) throws Exception {
        return projectWindow(app, stage, root, ignored -> {});
    }

    private StudioWindowCoordinator projectWindow(
            ConfigurableApplicationContext app,
            Stage stage,
            Path root,
            Consumer<AdmittedCartridge> admitted)
            throws Exception {
        var initial = PresentationSettings.defaults(Locale.ENGLISH);
        var resources =
                new WindowResources(
                        initial,
                        new SettingsStore() {
                            public PresentationSettings load() {
                                return initial;
                            }

                            public void save(PresentationSettings value) {}
                        });
        var catalog = app.getBean(ProjectCatalog.class);
        var setups = app.getBean(ProjectLocalStudioSetupStore.class);
        var ref = catalog.openProject(root);
        setups.save(
                ref,
                new ProjectLocalStudioSetup(
                        System.getProperty("studio.test.runtimeInstall"), null));
        var access = app.getBean(ProjectAccessRegistry.class);
        var nativeGateway = new StudioRuntimeGateway(app.getBean(ObjectMapper.class));
        var gateway =
                new RuntimeGateway() {
                    @Override
                    public boolean interactive() {
                        return true;
                    }

                    @Override
                    public RuntimeConnection start(
                            ProjectReference project,
                            ProjectLocalStudioSetup setup,
                            Consumer<RuntimeLogEntry> logs)
                            throws Exception {
                        return nativeGateway.start(project, setup, logs);
                    }

                    @Override
                    public RuntimeConnection startCartridge(
                            Path cartridge,
                            ProjectReference project,
                            ProjectLocalStudioSetup setup,
                            Consumer<RuntimeLogEntry> logs,
                            PlayOptions options,
                            String runId,
                            ExecutionSources sources,
                            Consumer<RuntimeDiagnostic> diagnostics)
                            throws Exception {
                        var connection =
                                nativeGateway.startCartridge(
                                        cartridge,
                                        project,
                                        setup,
                                        logs,
                                        options,
                                        runId,
                                        sources,
                                        diagnostics);
                        admitted.accept(
                                new AdmittedCartridge(
                                        cartridge,
                                        sources.programSha256(),
                                        connection.verifiedProgramSha256()));
                        return connection;
                    }
                };
        var factory =
                new DefaultExecutionControllerFactory(
                        app.getBean(Shipper.class),
                        gateway,
                        app.getBean(OperationExecutor.class),
                        access);
        var known =
                new KnownProjects() {
                    public List<ProjectReference> listKnownProjects() {
                        return List.of(ref);
                    }

                    public void remember(ProjectReference r) {}

                    public void forget(ProjectReference r) {}
                };
        return fx(() ->
                new StudioWindowCoordinator(
                        stage,
                        catalog,
                        known,
                        app.getBean(ProjectSessionFactory.class),
                        factory,
                        setups::save,
                        app.getBean("studioExecutor", ExecutorService.class),
                        resources));
    }

    public void beaconInspectorChangeBuildsAndStartsTheCartridgeInPlay() throws Exception {
        var root = temporary.resolve("workshop");
        BeaconWorkshopFixture.extract(root, new ObjectMapper());
        try (var app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run()) {
            var stage = fx(Stage::new);
            var admitted = new AtomicReference<AdmittedCartridge>();
            var window = projectWindow(app, stage, root, admitted::set);
            try {
                fx(() -> {
                    window.showLauncher();
                    window.openProject(root);
                    return null;
                });
                desktopAwait(() -> fx(() -> window.projectSession() != null));
                var inspector = selectWorkshopRobot(stage);
                String selector = "#behaviour-RobotActor-inputBufferTicks";
                desktopAwait(() -> fx(() -> inspector.lookup(selector) != null));
                fx(() -> {
                    var field = (TextField) inspector.lookup(selector);
                    assertEquals("4", field.getText());
                    field.setText("8");
                    ((Button) inspector.lookup("#inspector-apply")).fire();
                    return null;
                });
                desktopAwait(() -> fx(() -> !inspector.isDisabled()));
                var pulse = new EditorScene.PropertyKey("RobotActor", "inputBufferTicks");
                assertEquals(
                        8,
                        ProjectSceneFiles.list(root)
                                .getFirst()
                                .load()
                                .getFirst()
                                .properties()
                                .get(pulse)
                                .value());
                focus(stage);
                fire(stage, "play");
                running(window, stage, () -> "Edited Beacon cartridge must enter Play");
                var cartridge = admitted.get();
                assertNotNull(cartridge, "Play must admit the prepared cartridge");
                var pbx = cartridge.directory().resolve("program.pbx");
                assertTrue(Files.isRegularFile(pbx), "The artifact admitted by Play must exist");
                assertFalse(
                        cartridge.verifiedSha256().isBlank(),
                        "Native READY must identify the loaded program");
                assertEquals(cartridge.preparedSha256(), cartridge.verifiedSha256());
                assertEquals(
                        cartridge.verifiedSha256(),
                        ExecutionSources.digest(Files.readAllBytes(pbx)));
                var evidence = Path.of("build/studio-play-qualification");
                Files.createDirectories(evidence);
                var copy =
                        Files.copy(
                                pbx,
                                evidence.resolve("beacon-inspector-8.pbx"),
                                StandardCopyOption.REPLACE_EXISTING);
                assertEquals(
                        cartridge.verifiedSha256(),
                        ExecutionSources.digest(Files.readAllBytes(copy)));
            } finally {
                fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            }
        }
    }

    public void realTrapShowsExecutedSourceAfterEditDeletionAndFailedPreparation()
            throws Exception {
        Path root = Files.createDirectories(temporary.resolve("diagnostic-project"));
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"diagnostic-project","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String original =
                "// execução 😀\r\n[Frame] fn frame() -> void { let zero = 0; let value = 123 / zero; }\r\n";
        Path source = root.resolve("src/main.pbs");
        Files.writeString(source, original);
        try (var app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run()) {
            Stage stage = fx(Stage::new);
            var window = projectWindow(app, stage, root);
            try {
                fx(() -> {
                    window.showLauncher();
                    window.openProject(root);
                    return null;
                });
                await(
                        () -> {
                            try {
                                return fx(() -> window.projectSession() != null);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        () -> "Diagnostic project did not open");
                focus(stage);
                fire(stage, "play");
                Supplier<String> facts =
                        () -> {
                            try {
                                return fx(() ->
                                        window.projectSession()
                                                .executionSession()
                                                .snapshot()
                                                .toString());
                            } catch (Exception e) {
                                return e.toString();
                            }
                        };
                await(
                        () -> {
                            try {
                                return fx(() ->
                                        window.projectSession()
                                                        .executionSession()
                                                        .snapshot()
                                                        .state()
                                                == ExecutionState.RUNTIME_FAILED);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                var diagnostic =
                        fx(() ->
                                window.projectSession()
                                        .executionSession()
                                        .snapshot()
                                        .diagnostics()
                                        .getFirst());
                assertEquals("vm_trap", diagnostic.fault().kind());
                assertNotNull(diagnostic.fault().pc());
                assertEquals("available", diagnostic.excerpt().availability());
                assertEquals(2, diagnostic.excerpt().line());
                assertEquals(
                        ExecutionSources.digest(original.getBytes(StandardCharsets.UTF_8)),
                        diagnostic.excerpt().revision());
                Files.writeString(source, "// edited after execution\n");
                Files.delete(source);
                await(
                        () -> {
                            try {
                                return fx(() ->
                                        stage.getScene().lookup("#runtime-diagnostic-source")
                                                != null);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                fx(() -> {
                    assertTrue(
                            ((Label) stage.getScene().lookup("#runtime-diagnostic-source"))
                                    .getText()
                                    .contains("123 / zero"));
                    assertTrue(
                            ((Label) stage.getScene().lookup("#runtime-diagnostic-location"))
                                    .getText()
                                    .contains(":2:"));
                    assertNull(stage.getScene().lookup("#code-editor"));
                    return null;
                });
                fx(() -> {
                    var scene = stage.getScene();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    var executionPanel = scene.lookup("#gameplay-execution-panel");
                    assertVisibleInExecutionPanel(
                            scene.lookup("#runtime-diagnostic-category"), executionPanel);
                    assertVisibleInExecutionPanel(
                            scene.lookup("#runtime-diagnostic-source"), executionPanel);
                    return null;
                });
                capture(stage, "diagnostic-default.png");
                dragGameplayDivider(stage, .4);
                fx(() -> {
                    var scene = stage.getScene();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    var sourceLabel = scene.lookup("#runtime-diagnostic-source");
                    var pane = scene.lookup("#runtime-diagnostics");
                    var search = scene.lookup("#execution-log-search");
                    var sourceBounds = sourceLabel.localToScene(sourceLabel.getBoundsInLocal());
                    var paneBounds = pane.localToScene(pane.getBoundsInLocal());
                    var searchBounds = search.localToScene(search.getBoundsInLocal());
                    assertTrue(
                            sourceBounds.getHeight() > 0
                                    && sourceBounds.getMaxY() <= paneBounds.getMaxY(),
                            "Executed source must fit inside the diagnostic pane");
                    assertTrue(
                            paneBounds.getMaxY() <= searchBounds.getMinY(),
                            "The log toolbar must follow the diagnostic pane");
                    return null;
                });
                capture(stage, "diagnostic-executed-source.png");
                // A later build fails; its message is shown alongside the retained execution.
                focus(stage);
                fire(stage, "play");
                await(
                        () -> {
                            try {
                                return fx(() ->
                                        window.projectSession()
                                                        .executionSession()
                                                        .snapshot()
                                                        .state()
                                                == ExecutionState.PREPARE_FAILED);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                var after =
                        fx(() ->
                                window.projectSession()
                                        .executionSession()
                                        .snapshot()
                                        .diagnostics());
                assertEquals(2, after.size());
                assertEquals("preparation", after.getFirst().fault().kind());
                assertEquals(diagnostic, after.getLast());
                fx(() -> {
                    var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                    tabs.getSelectionModel().select(0);
                    return null;
                });
                capture(stage, "diagnostic-retained-after-prepare-failure.png");
            } finally {
                fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            }
        }
    }

    private static void assertVisibleInExecutionPanel(Node diagnostic, Node panel) {
        assertNotNull(diagnostic);
        assertNotNull(panel);
        var bounds = diagnostic.localToScene(diagnostic.getBoundsInLocal());
        assertTrue(bounds.getWidth() > 0 && bounds.getHeight() > 0, diagnostic.getId());
        var ancestor = diagnostic.getParent();
        boolean foundViewport = false;
        while (ancestor != null && ancestor != panel) {
            if (ancestor.getStyleClass().contains("viewport")) {
                var viewport = ancestor.localToScene(ancestor.getBoundsInLocal());
                assertTrue(
                        viewport.contains(bounds),
                        () -> diagnostic.getId() + " bounds " + bounds + " clipped by " + viewport);
                foundViewport = true;
            }
            ancestor = ancestor.getParent();
        }
        assertSame(panel, ancestor);
        assertTrue(foundViewport, diagnostic.getId());
    }

    private static void await(BooleanSupplier condition, Supplier<String> failure)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        fail(failure.get());
    }

    public void realPongProjectPlayZoomPauseFocusStopAndClose() throws Exception {
        Path source = Path.of(System.getProperty("studio.test.pong")),
                root = temporary.resolve("Pong Project");
        try (var files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Path relative = source.relativize(file);
                if (relative.toString().startsWith(".") || relative.toString().startsWith("build"))
                    continue;
                Path target = root.resolve(relative);
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
        var initial = PresentationSettings.defaults(Locale.ENGLISH);
        var resources =
                new WindowResources(
                        initial,
                        new SettingsStore() {
                            public PresentationSettings load() {
                                return initial;
                            }

                            public void save(PresentationSettings value) {}
                        });
        try (var app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run()) {
            var catalog = app.getBean(ProjectCatalog.class);
            var setups = app.getBean(ProjectLocalStudioSetupStore.class);
            var ref = catalog.openProject(root);
            setups.save(
                    ref,
                    new ProjectLocalStudioSetup(
                            null,
                            null,
                            new ProjectLocalStudioSetup.AgentIntegrationSetup(1, false, "codex")));
            var access = app.getBean(ProjectAccessRegistry.class);
            var executor = app.getBean("studioExecutor", ExecutorService.class);
            var delayedPause = new AtomicBoolean();
            var oldPause = new AtomicReference<CompletableFuture<Void>>();
            var nativeGateway = new StudioRuntimeGateway(app.getBean(ObjectMapper.class));
            RuntimeGateway gateway =
                    new RuntimeGateway() {
                        public boolean interactive() {
                            return true;
                        }

                        public RuntimeConnection start(
                                ProjectReference p,
                                ProjectLocalStudioSetup s,
                                Consumer<RuntimeLogEntry> logs)
                                throws Exception {
                            return start(p, s, logs, PlayOptions.PERSISTENT);
                        }

                        public RuntimeConnection start(
                                ProjectReference p,
                                ProjectLocalStudioSetup s,
                                Consumer<RuntimeLogEntry> logs,
                                PlayOptions options)
                                throws Exception {
                            return start(
                                    p,
                                    s,
                                    logs,
                                    options,
                                    UUID.randomUUID().toString().replace("-", ""),
                                    ExecutionSources.EMPTY,
                                    d -> {});
                        }

                        public RuntimeConnection start(
                                ProjectReference p,
                                ProjectLocalStudioSetup s,
                                Consumer<RuntimeLogEntry> logs,
                                PlayOptions options,
                                String runId,
                                ExecutionSources sources,
                                Consumer<RuntimeDiagnostic> diagnostics)
                                throws Exception {
                            return wrap(
                                    nativeGateway.start(
                                            p, s, logs, options, runId, sources, diagnostics));
                        }

                        @Override
                        public RuntimeConnection startCartridge(
                                Path cartridge,
                                ProjectReference project,
                                ProjectLocalStudioSetup setup,
                                Consumer<RuntimeLogEntry> logs,
                                PlayOptions options,
                                String runId,
                                ExecutionSources sources,
                                Consumer<RuntimeDiagnostic> diagnostics)
                                throws Exception {
                            return wrap(
                                    nativeGateway.startCartridge(
                                            cartridge,
                                            project,
                                            setup,
                                            logs,
                                            options,
                                            runId,
                                            sources,
                                            diagnostics));
                        }

                        private RuntimeConnection wrap(RuntimeConnection actual) {
                            return new RuntimeConnection() {
                                public String verifiedProgramSha256() {
                                    return actual.verifiedProgramSha256();
                                }

                                public CompletableFuture<Integer> completion() {
                                    return actual.completion();
                                }

                                public CompletableFuture<Void> startExecution() {
                                    return actual.startExecution();
                                }

                                public CompletableFuture<Void> pause() {
                                    if (!delayedPause.getAndSet(false)) return actual.pause();
                                    var result = new CompletableFuture<Void>();
                                    oldPause.set(result);
                                    return actual.pause().thenCompose(v -> result);
                                }

                                public CompletableFuture<Void> resume() {
                                    return actual.resume();
                                }

                                public CompletableFuture<Void> stopAsync() {
                                    return actual.stopAsync();
                                }

                                public ExecutionFrame acquireLatestFrame() {
                                    return actual.acquireLatestFrame();
                                }

                                public GameplayTimingSummary gameplayTimingSummary() {
                                    return actual.gameplayTimingSummary();
                                }

                                public void input(ExecutionInput value) {
                                    actual.input(value);
                                }

                                public void close() {
                                    actual.close();
                                }
                            };
                        }
                    };
            var factory =
                    new DefaultExecutionControllerFactory(
                            app.getBean(Shipper.class),
                            gateway,
                            app.getBean(OperationExecutor.class),
                            access);
            var known =
                    new KnownProjects() {
                        public List<ProjectReference> listKnownProjects() {
                            return List.of(ref);
                        }

                        public void remember(ProjectReference r) {}

                        public void forget(ProjectReference r) {}
                    };
            var runtimeSettings =
                    new JsonRuntimeSettingsStore(
                            temporary.resolve("runtime-settings.json"), new ObjectMapper());
            runtimeSettings.save(System.getProperty("studio.test.runtimeInstall"));
            String globalRuntime = runtimeSettings.load();
            Stage stage = fx(Stage::new);
            var window =
                    fx(() ->
                            new StudioWindowCoordinator(
                                    stage,
                                    catalog,
                                    known,
                                    app.getBean(ProjectSessionFactory.class),
                                    factory,
                                    (project, setup) -> {
                                        try (var lease = access.enterManual(project.rootPath())) {
                                            setups.save(project, setup);
                                        }
                                    },
                                    executor,
                                    resources,
                                    app.getBean(ProjectLanguageCatalog.class),
                                    new JsonWindowStateStore(
                                            temporary.resolve("window-state.json"),
                                            new ObjectMapper()),
                                    runtimeSettings,
                                    globalRuntime));
            try {
                fx(() -> {
                    window.showLauncher();
                    stage.toFront();
                    stage.requestFocus();
                    assertNotNull(stage.getScene().lookup("#studio-shell"));
                    window.openProject(root);
                    return null;
                });
                await(
                        () -> {
                            try {
                                return fx(() -> window.projectSession() != null);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        () -> "Project did not open");
                assertFalse(
                        Files.exists(root.resolve(".codex")),
                        "Opening this project with AI integration disabled must leave the client absent");
                Supplier<String> facts =
                        () -> {
                            try {
                                capture(stage, "failure.png");
                                return fx(() ->
                                        "state="
                                                + window.projectSession()
                                                        .executionSession()
                                                        .snapshot()
                                                        .state()
                                                + " focused="
                                                + stage.isFocused()
                                                + " frames="
                                                + window.viewport().paintedFrames()
                                                + "\n"
                                                + ((Label)
                                                                stage.getScene()
                                                                        .lookup("#studio-notice"))
                                                        .getText()
                                                + "\n"
                                                + ((ExecutionLogConsole)
                                                                stage.getScene()
                                                                        .lookup("#execution-logs"))
                                                        .text());
                            } catch (Exception e) {
                                return e.toString();
                            }
                        };
                focus(stage);
                var probe = new Tab("Fixture view", new Label("Tab lifetime probe"));
                fx(() -> {
                    var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                    tabs.getTabs().add(probe);
                    tabs.getSelectionModel().select(probe);
                    assertNull(
                            tabs.lookup("#play"),
                            "Global execution control must be outside tab content");
                    return null;
                });
                fire(stage, "play");
                running(window, stage, facts);
                fx(() -> {
                    var toggle = (ToggleButton) stage.getScene().lookup("#gameplay-show-logs");
                    var split = (SplitPane) stage.getScene().lookup("#gameplay-split");
                    assertTrue(toggle.isSelected());
                    assertEquals(2, split.getItems().size());
                    toggle.fire();
                    assertFalse(toggle.isSelected());
                    assertEquals(1, split.getItems().size());
                    assertEquals(
                            ExecutionState.RUNNING,
                            window.projectSession().executionSession().snapshot().state());
                    toggle.fire();
                    assertTrue(toggle.isSelected());
                    assertEquals(2, split.getItems().size());
                    return null;
                });
                fx(() -> {
                    var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                    assertEquals(
                            "gameplay-tab", tabs.getSelectionModel().getSelectedItem().getId());
                    tabs.getSelectionModel().select(probe);
                    return null;
                });
                Thread.sleep(200);
                assertEquals(
                        ExecutionState.RUNNING,
                        fx(() -> window.projectSession().executionSession().snapshot().state()),
                        "Changing tabs must not stop or pause the project session");
                fx(() -> {
                    var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                    tabs.getSelectionModel().select(0);
                    tabs.getTabs().remove(probe);
                    return null;
                });
                await(
                        () -> {
                            try {
                                return fx(() -> window.viewport().paintedFrames() > 3);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                fx(() -> {
                    assertNull(stage.getScene().lookup("#runtime-path"));
                    assertTrue(projectSettings(stage).isDisable());
                    return null;
                });
                assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
                assertNull(
                        setups.load(ref).prometeuRuntimePath(),
                        "Inherited default must remain null in project storage");
                fx(() -> {
                    var scene = stage.getScene();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    var table = (TableView<?>) scene.lookup("#execution-log-table");
                    var viewport = table.lookup(".clipped-container");
                    var panel = scene.lookup("#gameplay-execution-panel").lookup(".viewport");
                    var health = scene.lookup("#execution-log-health");
                    assertNotNull(viewport);
                    assertNotNull(panel);
                    assertNotNull(health);
                    var visible = viewport.localToScene(viewport.getBoundsInLocal());
                    var panelBounds = panel.localToScene(panel.getBoundsInLocal());
                    assertFalse(
                            health.isManaged(), "Log statistics must not occupy the output area");
                    assertTrue(
                            table.lookupAll(".table-row-cell").stream()
                                    .anyMatch(node -> {
                                        if (!(node instanceof TableRow<?> row)
                                                || row.isEmpty()
                                                || row.getIndex() < 0) return false;
                                        var bounds = row.localToScene(row.getBoundsInLocal());
                                        return bounds.getHeight() > 0
                                                && bounds.getMinY()
                                                        >= Math.max(
                                                                visible.getMinY(),
                                                                panelBounds.getMinY())
                                                && bounds.getMaxY()
                                                        <= Math.min(
                                                                visible.getMaxY(),
                                                                panelBounds.getMaxY());
                                    }),
                            "Default Gameplay must show a complete log row in the output area");
                    return null;
                });
                await(
                        () -> {
                            try {
                                return fx(() ->
                                        window.viewport().gameplayTimingProperty().get() != null);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                fx(() -> {
                    var timing = window.viewport().gameplayTimingProperty().get();
                    assertNotNull(
                            timing,
                            "The packaged Studio host must report a completed timing window");
                    assertTrue(timing.frames() > 0 && timing.peak() >= timing.total());
                    assertTrue(timing.blit() > 0 && timing.preparation() > 0);
                    var bar = stage.getScene().lookup("#gameplay-frame-timing");
                    assertTrue(bar.isVisible());
                    var labels =
                            bar.lookupAll(".label").stream()
                                    .map(n -> ((Label) n).getText())
                                    .toList();
                    assertTrue(
                            labels.stream()
                                    .anyMatch(text ->
                                            text.startsWith("Frame mean ")
                                                    && text.contains("peak ")));
                    for (String phase : List.of("Command preparation", "Blit", "Remaining")) {
                        assertTrue(
                                labels.stream()
                                        .anyMatch(text ->
                                                text.startsWith(phase) && text.contains("%")));
                    }
                    var sound = (Label) bar.lookup("#gameplay-audio-timing");
                    assertTrue(sound.isVisible());
                    if (timing.audio() == null) {
                        assertEquals("Audio timing unavailable", sound.getText());
                    } else {
                        assertTrue(
                                sound.getText().contains("% of frame")
                                        && sound.getText().contains("% of deadline"));
                    }
                    return null;
                });
                capture(stage, "play-default.png");
                assertFalse(
                        fx(() ->
                                ((MenuBar) stage.getScene().lookup("#studio-menus"))
                                        .getMenus()
                                        .getFirst()
                                        .isShowing()),
                        "Native divider drag requires the menu to be closed");
                double fittedBefore = fx(() -> window.viewport().scale());
                double logsBefore =
                        fx(() ->
                                ((ExecutionLogConsole) stage.getScene().lookup("#execution-logs"))
                                        .getHeight());
                String footerBefore =
                        fx(() -> ((Label) stage.getScene().lookup("#studio-footer")).getText());
                dragGameplayDivider(stage, .35);
                await(
                        () -> {
                            try {
                                return fx(() ->
                                        window.viewport().scale() < fittedBefore
                                                && ((ExecutionLogConsole)
                                                                        stage.getScene()
                                                                                .lookup(
                                                                                        "#execution-logs"))
                                                                .getHeight()
                                                        > logsBefore);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                fx(() -> {
                    var image = (ImageView) stage.getScene().lookup("#game-image");
                    assertEquals(
                            window.viewport().scale(),
                            image.getFitWidth() / image.getImage().getWidth(),
                            .001);
                    assertEquals(
                            window.viewport().scale(),
                            image.getFitHeight() / image.getImage().getHeight(),
                            .001);
                    assertNotEquals(
                            footerBefore,
                            ((Label) stage.getScene().lookup("#studio-footer")).getText());
                    assertEquals(
                            ExecutionState.RUNNING,
                            window.projectSession().executionSession().snapshot().state());
                    return null;
                });
                capture(stage, "play-logs-expanded.png");
                fx(() -> {
                    var manual = (CheckBox) stage.getScene().lookup("#manual-scale");
                    manual.fire();
                    var slider = (Slider) stage.getScene().lookup("#game-scale");
                    slider.setValue(150);
                    var image = (ImageView) stage.getScene().lookup("#game-image");
                    assertEquals(960, image.getFitWidth(), 1);
                    assertFalse(image.isSmooth());
                    return null;
                });
                dragGameplayDivider(stage, .6);
                fx(() -> {
                    assertEquals(
                            1.5,
                            window.viewport().scale(),
                            .001,
                            "Divider drag must preserve manual scale");
                    var manual = (CheckBox) stage.getScene().lookup("#manual-scale");
                    var slider = (Slider) stage.getScene().lookup("#game-scale");
                    var image = (ImageView) stage.getScene().lookup("#game-image");
                    assertEquals(960, image.getFitWidth(), 1);
                    slider.setValue(400);
                    assertEquals(2560, image.getFitWidth(), 1);
                    manual.fire();
                    return null;
                });
                dragGameplayDivider(stage, .8);
                // Deliver a real key edge through the viewport; Pong leaves its static menu.
                // Zoom popup/native activation can transfer desktop focus. Establish the
                // input precondition explicitly; the later focus-loss checks never resume.
                running(window, stage, facts);
                long before = imageHash(stage);
                fx(() -> {
                    assertTrue(
                            stage.isFocused(),
                            "Keyboard qualification requires actual foreground focus");
                    assertEquals(
                            ExecutionState.RUNNING,
                            window.projectSession().executionSession().snapshot().state());
                    var surface = stage.getScene().lookup("#game-surface");
                    surface.requestFocus();
                    surface.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "a",
                                    "a",
                                    KeyCode.A,
                                    false,
                                    false,
                                    false,
                                    false));
                    return null;
                });
                try {
                    await(
                            () -> {
                                try {
                                    return imageHash(stage) != before;
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                            },
                            () -> "Keyboard A must move Pong out of its menu\n" + facts.get());
                } finally {
                    fx(() -> {
                        stage.getScene()
                                .lookup("#game-surface")
                                .fireEvent(
                                        new KeyEvent(
                                                KeyEvent.KEY_RELEASED,
                                                "a",
                                                "a",
                                                KeyCode.A,
                                                false,
                                                false,
                                                false,
                                                false));
                        return null;
                    });
                }
                fire(stage, "pause");
                state(window, ExecutionState.PAUSED, facts);
                fx(() -> {
                    var button = (ToggleButton) stage.getScene().lookup("#pause");
                    assertEquals("Resume", button.getText());
                    assertEquals(button.getText(), button.getAccessibleText());
                    assertEquals(button.getText(), button.getTooltip().getText());
                    return null;
                });
                long paused = fx(() -> window.viewport().lastFrameId());
                Thread.sleep(200);
                double pausedScale = fx(() -> window.viewport().scale());
                dragGameplayDivider(stage, .45);
                assertTrue(
                        fx(() -> window.viewport().scale() < pausedScale),
                        "Automatic fit must update even without new frames while paused");
                assertEquals(
                        ExecutionState.PAUSED,
                        fx(() -> window.projectSession().executionSession().snapshot().state()));
                capture(stage, "paused-logs-expanded.png");
                dragGameplayDivider(stage, .8);
                assertEquals(paused, fx(() -> window.viewport().lastFrameId()));
                fire(stage, "pause");
                running(window, stage, facts);
                fx(() -> {
                    assertEquals(
                            "Pause", ((ToggleButton) stage.getScene().lookup("#pause")).getText());
                    return null;
                });
                // A window owned by Studio is not an application switch.
                Stage owned =
                        fx(() -> {
                            var s = new Stage();
                            s.initOwner(stage);
                            s.setScene(new Scene(new Label("Studio dialog"), 240, 120));
                            s.show();
                            s.requestFocus();
                            return s;
                        });
                Thread.sleep(250);
                assertEquals(
                        ExecutionState.RUNNING,
                        fx(() -> window.projectSession().executionSession().snapshot().state()));
                fx(() -> {
                    owned.hide();
                    stage.requestFocus();
                    stage.setIconified(true);
                    return null;
                });
                state(window, ExecutionState.PAUSED, facts);
                fx(() -> {
                    stage.setIconified(false);
                    stage.requestFocus();
                    return null;
                });
                Thread.sleep(200);
                assertEquals(
                        ExecutionState.PAUSED,
                        fx(() -> window.projectSession().executionSession().snapshot().state()));
                fire(stage, "pause");
                running(window, stage, facts);
                Stage other =
                        fx(() -> {
                            var s = new Stage();
                            s.setTitle("Other application focus probe");
                            s.setScene(new Scene(new Label("Focus probe"), 300, 150));
                            s.show();
                            s.requestFocus();
                            return s;
                        });
                state(window, ExecutionState.PAUSED, facts);
                fx(() -> {
                    other.hide();
                    stage.requestFocus();
                    return null;
                });
                Thread.sleep(200);
                assertEquals(
                        ExecutionState.PAUSED,
                        fx(() -> window.projectSession().executionSession().snapshot().state()));
                fire(stage, "pause");
                running(window, stage, facts);
                capture(stage, "play.png");
                if (Boolean.getBoolean("studio.test.playStress")) {
                    long frame = fx(() -> window.viewport().lastFrameId());
                    fx(() -> {
                        Thread.sleep(500);
                        return null;
                    });
                    Thread.sleep(70);
                    long afterFreeze = fx(() -> window.viewport().lastFrameId());
                    System.out.println("FX_FREEZE_FRAME_IDS=" + frame + "," + afterFreeze);
                    assertTrue(
                            afterFreeze > frame + 15,
                            () ->
                                    "Runtime must advance while FX is blocked: "
                                            + frame
                                            + " -> "
                                            + afterFreeze
                                            + "\n"
                                            + facts.get());
                    for (int i = 0; i < 20; i++) {
                        fire(stage, "play");
                        state(window, ExecutionState.STOPPED, facts);
                        Thread.sleep(130);
                        assertEquals(0, runtimeCount());
                        assertEquals(0, heartbeatThreads());
                        fire(stage, "play");
                        running(window, stage, facts);
                        Thread.sleep(50);
                        assertEquals(1, runtimeCount());
                        assertEquals(1, heartbeatThreads());
                    }
                    System.out.println("PLAY_STOP_CYCLES=20");
                }
                fire(stage, "play");
                state(window, ExecutionState.STOPPED, facts);
                await(
                        () -> {
                            try {
                                return fx(() -> !projectSettings(stage).isDisable());
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                try (var lease = access.enterManual(root)) {}
                assertFalse(
                        Files.exists(root.resolve(".codex")), "Play must not prepare an AI client");
                assertFalse(Files.exists(root.resolve("build.pmc")));
                fire(stage, "play");
                running(window, stage, facts);
                delayedPause.set(true);
                fire(stage, "pause");
                await(() -> oldPause.get() != null, facts);
                fire(stage, "play");
                state(window, ExecutionState.STOPPED, facts);
                fire(stage, "play");
                running(window, stage, facts);
                oldPause.get().completeExceptionally(new IOException("obsolete-pause-result"));
                Thread.sleep(200);
                assertFalse(
                        fx(() ->
                                ((Label) stage.getScene().lookup("#studio-notice"))
                                        .getText()
                                        .contains("obsolete-pause-result")),
                        "An old command must not replace a new execution's feedback");
                runtime().destroyForcibly();
                state(window, ExecutionState.RUNTIME_FAILED, facts);
                await(
                        () -> {
                            try {
                                return fx(() -> !projectSettings(stage).isDisable());
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                assertTrue(
                        fx(() ->
                                ((ExecutionLogConsole) stage.getScene().lookup("#execution-logs"))
                                        .text()
                                        .contains("Runtime")));
                fire(stage, "play");
                running(window, stage, facts);
                fx(() -> {
                    window.requestCloseProject();
                    return null;
                });
                await(
                        () -> {
                            try {
                                return fx(() -> window.projectSession() == null);
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        },
                        facts);
                fx(() -> {
                    assertTrue(window.launcherStage().isShowing());
                    assertFalse(stage.isShowing());
                    assertNotNull(window.launcherStage().getScene().lookup("#open-project"));
                    return null;
                });
                capture(window.launcherStage(), "projects.png");
                assertEquals(0, runtimeCount());
                assertEquals(0, heartbeatThreads());
            } finally {
                fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            }
        }
    }

    static MenuItem projectSettings(Stage stage) {
        return ((MenuBar) stage.getScene().lookup("#studio-menus"))
                .getMenus().stream()
                        .flatMap(m -> m.getItems().stream())
                        .filter(i -> "project-settings".equals(i.getId()))
                        .findFirst()
                        .orElseThrow();
    }

    static void fire(Stage stage, String id) throws Exception {
        fx(() -> {
            ButtonBase button = (ButtonBase) stage.getScene().lookup("#" + id);
            assertFalse(button.isDisabled(), id + " disabled");
            button.fire();
            return null;
        });
    }

    static void state(StudioWindowCoordinator w, ExecutionState expected, Supplier<String> facts)
            throws Exception {
        await(
                () -> {
                    try {
                        return fx(() ->
                                w.projectSession().executionSession().snapshot().state()
                                        == expected);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                },
                facts);
        Thread.sleep(130);
    }

    static void running(StudioWindowCoordinator w, Stage stage, Supplier<String> facts)
            throws Exception {
        focus(stage);
        await(
                () -> {
                    try {
                        return fx(() -> {
                            var state = w.projectSession().executionSession().snapshot().state();
                            if (state == ExecutionState.PAUSED) {
                                stage.requestFocus();
                                ((ToggleButton) stage.getScene().lookup("#pause")).fire();
                            }
                            return state == ExecutionState.RUNNING && stage.isFocused();
                        });
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                },
                facts);
        Thread.sleep(150);
    }

    static void focus(Stage stage) throws Exception {
        fx(() -> {
            stage.setIconified(false);
            stage.toFront();
            stage.requestFocus();
            var header = stage.getScene().lookup("#studio-header");
            var bounds = header.getBoundsInLocal();
            var point = header.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            var robot = new Robot();
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
    }

    static void dragGameplayDivider(Stage stage, double fraction) throws Exception {
        var start =
                fx(() -> {
                    var split = (SplitPane) stage.getScene().lookup("#gameplay-split");
                    var divider = split.lookup(".split-pane-divider");
                    assertNotNull(divider);
                    assertTrue(
                            divider.getBoundsInLocal().getHeight() >= 6,
                            "Divider must have a usable drag target");
                    return divider.localToScreen(
                            divider.getBoundsInLocal().getCenterX(),
                            divider.getBoundsInLocal().getCenterY());
                });
        var end =
                fx(() -> {
                    var split = (SplitPane) stage.getScene().lookup("#gameplay-split");
                    return split.localToScreen(split.getWidth() / 2, split.getHeight() * fraction);
                });
        dragDivider(start, end);
    }

    static void dragDivider(Point2D start, Point2D end) throws Exception {
        // Drain the initial MOUSE_MOVED before pressing; a late move ends JavaFX's drag capture.
        var robot = fx(Robot::new);
        fx(() -> {
            robot.mouseMove(start);
            return null;
        });
        Thread.sleep(150);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        try {
            Thread.sleep(80);
            for (int i = 1; i <= 24; i++) {
                double t = i / 24.;
                fx(() -> {
                    robot.mouseMove(
                            start.getX() + (end.getX() - start.getX()) * t,
                            start.getY() + (end.getY() - start.getY()) * t);
                    return null;
                });
                Thread.sleep(15);
            }
        } finally {
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
        }
        Thread.sleep(150);
    }

    static void capture(Stage stage, String name) throws Exception {
        fx(() -> {
            writeCapture(readImage(stage.getScene().snapshot(null)), name);
            return null;
        });
    }

    private static BufferedImage readImage(Image image) {
        var output =
                new BufferedImage(
                        (int) image.getWidth(),
                        (int) image.getHeight(),
                        BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++)
            for (int x = 0; x < output.getWidth(); x++)
                output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        return output;
    }

    private static void writeCapture(BufferedImage image, String name) throws IOException {
        Path file = Path.of("build/studio-play-qualification", name);
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    static long imageHash(Stage stage) throws Exception {
        return fx(() -> {
            var image = ((ImageView) stage.getScene().lookup("#game-image")).getImage();
            long hash = 1;
            for (int y = 0; y < (int) image.getHeight(); y++)
                for (int x = 0; x < (int) image.getWidth(); x++)
                    hash = 31 * hash + image.getPixelReader().getArgb(x, y);
            return hash;
        });
    }

    static long runtimeCount() {
        return ProcessHandle.current()
                .children()
                .filter(p ->
                        p.isAlive() && p.info().command().orElse("").endsWith("/prometeu-runtime"))
                .count();
    }

    static ProcessHandle runtime() {
        return ProcessHandle.current()
                .children()
                .filter(p ->
                        p.isAlive() && p.info().command().orElse("").endsWith("/prometeu-runtime"))
                .findFirst()
                .orElseThrow();
    }

    static long heartbeatThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().equals("studio-play-heartbeat"))
                .count();
    }

    private static void desktopAwait(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        fail("Desktop condition timed out");
    }

    private static ScrollPane selectWorkshopRobot(Stage stage) throws Exception {
        var split =
                fx(() -> {
                    var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                    var tab =
                            tabs.getTabs().stream()
                                    .filter(t -> "arenas-tab".equals(t.getId()))
                                    .findFirst()
                                    .orElseThrow();
                    tabs.getSelectionModel().select(tab);
                    return (SplitPane) tab.getContent();
                });
        var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
        desktopAwait(() ->
                fx(() ->
                        tree.getRoot().getChildren().stream()
                                .anyMatch(i -> "Beacon Workshop".equals(i.getValue()))));
        var arena =
                fx(() ->
                        tree.getRoot().getChildren().stream()
                                .filter(i -> "Beacon Workshop".equals(i.getValue()))
                                .findFirst()
                                .orElseThrow());
        fx(() -> {
            arena.setExpanded(true);
            return null;
        });
        desktopAwait(() ->
                fx(() ->
                        gameplay(arena).getChildren().stream()
                                .anyMatch(i -> "Robot".equals(i.getValue()))));
        return fx(() -> {
            tree.getSelectionModel()
                    .select(
                            gameplay(arena).getChildren().stream()
                                    .filter(i -> "Robot".equals(i.getValue()))
                                    .findFirst()
                                    .orElseThrow());
            return (ScrollPane) split.lookup("#game-object-inspector");
        });
    }

    private static <T> TreeItem<T> gameplay(TreeItem<T> scene) {
        return scene.getChildren().stream()
                .filter(child -> "Arena".equals(child.getValue()))
                .findFirst()
                .orElse(scene);
    }
}
