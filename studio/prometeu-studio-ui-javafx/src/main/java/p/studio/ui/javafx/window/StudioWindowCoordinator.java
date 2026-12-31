package p.studio.ui.javafx.window;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.stage.*;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.session.*;
import p.studio.ui.javafx.ai.AiWorkspace;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.arenas.ArenasTab;
import p.studio.ui.javafx.arenas.PrefabsTab;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.code.CodeWorkspace;
import p.studio.ui.javafx.code.DefinitionStatus;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.play.ExecutionLogConsole;
import p.studio.ui.javafx.play.GameplayTimingBar;
import p.studio.ui.javafx.play.PlaybackViewport;
import p.studio.ui.javafx.play.RuntimeDiagnosticsPane;
import p.studio.ui.javafx.shell.ExecutionBar;
import p.studio.ui.javafx.shell.MinimalShell;
import p.studio.ui.javafx.shell.TabStatusFooter;

/** The normal Studio product: one project and one owned interactive execution. */
public final class StudioWindowCoordinator implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(StudioWindowCoordinator.class);
    private final Stage stage;
    private final Stage launcherStage = new Stage();
    private Stage loadingStage;
    private final ProjectLanguageCatalog languages;
    private p.studio.language.api.LanguageCatalog editorLanguages;
    private final WindowStateStore windows;
    private final RuntimeSettingsStore runtimeSettings;
    private String defaultRuntime;
    private ProjectLocalStudioSetup localSetup;
    private boolean disposableSave;
    private final ExecutorService geometryWorker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "studio-window-state"));
    private final java.util.concurrent.atomic.AtomicReference<Throwable> geometryFailure =
            new java.util.concurrent.atomic.AtomicReference<>();
    private WindowGeometryBinding launcherGeometry, projectGeometry;
    private boolean launcherLoading;
    private Stage settingsStage;
    private final AppearanceContext launcherContext;
    private AppearanceContext loadingContext;
    private final ProjectChooser chooser;
    private final ProjectOpening opening;
    private ProjectOpening.Phase loadingPhase;
    private Label loadingStatus;
    private Label loadingProject;
    private StudioFeedback loadingFeedback;
    private Path initialDirectory;
    private Path createdProject;
    private NewProjectWizard2 wizard;
    private final CompletableFuture<Void> shutdown = new CompletableFuture<>();
    private boolean exitPlatform;
    private boolean documentClosePending;
    private Runnable refreshSceneDocuments = () -> {};
    private SourceReadPump activeDocumentRequests;
    private CompletableFuture<Void> exitAttempt;
    private final ProjectCatalog catalog;
    private final KnownProjects known;
    private final ProjectSessionFactory sessions;
    private final ExecutionControllerFactory executions;
    private final BiConsumer<ProjectReference, ProjectLocalStudioSetup> saveSetup;
    private final Executor executor;
    private final WindowResources resources;
    private final AppearanceContext context;
    private AppearanceContext viewContext;
    private final MinimalShell shell;
    private final Label notice = new Label();
    private VBox feedback;
    private final VBox bottom = new VBox();
    private final AnimationTimer lifecycle;
    private ProjectSession project;
    private p.studio.api.shipper.Shipper shipper;

    public void setShipper(p.studio.api.shipper.Shipper shipper) {
        this.shipper = Objects.requireNonNull(shipper);
    }

    private ExecutionController controller;
    private PlaybackViewport viewport;
    private Button play;
    private boolean playConfirmationPending;
    private ToggleButton pause;
    private ToggleButton debug;
    private MenuItem closeProject, projectSettings;
    private Button configurationAction;
    private TabPane tabs;
    private Tab gameplay;
    private AiWorkspace aiWorkspace;
    private CodeWorkspace activeCodeWorkspace;
    private p.studio.ui.javafx.assets.BanksTab activeBanks;
    private p.studio.ui.javafx.data.DataTab activeData;
    private PauseTransition codeStateSave;
    private p.studio.api.ai.AgentConnectionFactory agentConnections =
            root -> p.studio.api.ai.AgentConnection.unavailable();
    private p.studio.api.ai.AgentConnection agent;
    private p.studio.api.ai.AcpSettings globalAgent = p.studio.api.ai.AcpSettings.defaults();
    private AgentSettingsStore agentSettings =
            new AgentSettingsStore() {
                private p.studio.api.ai.AcpSettings value = p.studio.api.ai.AcpSettings.defaults();

                public p.studio.api.ai.AcpSettings load() {
                    return value;
                }

                public void save(p.studio.api.ai.AcpSettings settings) {
                    value = settings;
                }
            };

    public void setAgentSettings(AgentSettingsStore settings, p.studio.api.ai.AcpSettings initial) {
        if (project != null)
            throw new IllegalStateException("Configure Studio before opening a project");
        agentSettings = Objects.requireNonNull(settings);
        globalAgent = Objects.requireNonNull(initial);
    }

    public void setAgentConnections(p.studio.api.ai.AgentConnectionFactory factory) {
        if (project != null)
            throw new IllegalStateException("Configure agents before opening a project");
        agentConnections = Objects.requireNonNull(factory);
    }

    private Label stateLabel;
    private ExecutionLogConsole logs;
    private ExecutionLogConsole codeLogs;
    private String lastAutomaticBreakpoint;
    private RuntimeDiagnosticsPane diagnostics;
    private long operationSequence;
    private ExecutionState displayedState;
    private boolean busy, closing, projectCloseRequested, exitRequested, closed, focusPauseArmed;

    public StudioWindowCoordinator(
            Stage stage,
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectSessionFactory sessions,
            ExecutionControllerFactory executions,
            BiConsumer<ProjectReference, ProjectLocalStudioSetup> saveSetup,
            Executor executor,
            WindowResources resources) {
        this(
                stage,
                catalog,
                known,
                sessions,
                executions,
                saveSetup,
                executor,
                resources,
                () -> List.of(),
                new WindowStateStore() {
                    public Optional<WindowGeometry> load(ProjectReference project) {
                        return Optional.empty();
                    }

                    public void save(ProjectReference project, WindowGeometry geometry) {}
                });
    }

    public StudioWindowCoordinator(
            Stage stage,
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectSessionFactory sessions,
            ExecutionControllerFactory executions,
            BiConsumer<ProjectReference, ProjectLocalStudioSetup> saveSetup,
            Executor executor,
            WindowResources resources,
            ProjectLanguageCatalog languages,
            WindowStateStore windows) {
        this(
                stage,
                catalog,
                known,
                sessions,
                executions,
                saveSetup,
                executor,
                resources,
                languages,
                windows,
                new RuntimeSettingsStore() {
                    private String value;

                    public String load() {
                        return value;
                    }

                    public void save(String path) {
                        value = path;
                    }
                },
                null);
    }

    public StudioWindowCoordinator(
            Stage stage,
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectSessionFactory sessions,
            ExecutionControllerFactory executions,
            BiConsumer<ProjectReference, ProjectLocalStudioSetup> saveSetup,
            Executor executor,
            WindowResources resources,
            ProjectLanguageCatalog languages,
            WindowStateStore windows,
            RuntimeSettingsStore runtimeSettings,
            String initialRuntime) {
        this.stage = stage;
        this.catalog = catalog;
        this.known = known;
        this.sessions = sessions;
        this.executions = executions;
        this.languages = languages;
        this.windows = windows;
        this.runtimeSettings = runtimeSettings;
        this.defaultRuntime = initialRuntime;
        this.saveSetup = saveSetup;
        this.executor = executor;
        this.resources = resources;
        context = resources.context();
        shell = new MinimalShell(context, false);
        notice.setWrapText(true);
        notice.setId("studio-notice");
        context.observe(() ->
                shell.workspace()
                        .setAccessibleText(
                                project == null
                                        ? context.text("projects.title")
                                        : project.projectReference().name()));
        configurationAction = button(context, "settings.open", "configure-action", () -> {});
        configurationAction.setVisible(false);
        configurationAction.setManaged(false);
        configurationAction.textProperty().unbind();
        feedback = new VBox(8, notice, configurationAction);
        feedback.setPadding(new Insets(8, 18, 12, 18));
        bottom.getChildren().add(feedback);
        shell.setBottom(bottom);
        feedback.visibleProperty()
                .bind(notice.textProperty().isNotEmpty().or(configurationAction.visibleProperty()));
        feedback.managedProperty().bind(feedback.visibleProperty());
        shell.setTop(menus(context, false));
        stage.setScene(new Scene(shell, 1200, 850));
        stage.setTitle("Prometeu Studio");
        stage.setMinWidth(680);
        stage.setMinHeight(480);
        stage.getScene()
                .addEventFilter(
                        KeyEvent.KEY_PRESSED,
                        event -> {
                            if (project == null
                                    || controller == null
                                    || debug == null
                                    || !debug.isSelected()
                                    || project.executionSession().snapshot().state()
                                            != ExecutionState.PAUSED
                                    || event.isAltDown()
                                    || event.isControlDown()
                                    || event.isMetaDown()) return;
                            if (event.getCode() == KeyCode.F9 && !event.isShiftDown()) {
                                if (pause != null && !pause.isDisabled()) {
                                    pause.fire();
                                    event.consume();
                                }
                                return;
                            }
                            if (activeCodeWorkspace == null) return;
                            if (event.isShiftDown()) return;
                            DebugInspection.Step step =
                                    event.getCode() == KeyCode.F6
                                            ? DebugInspection.Step.OVER
                                            : event.getCode() == KeyCode.F7
                                                    ? DebugInspection.Step.INTO
                                                    : event.getCode() == KeyCode.F8
                                                            ? DebugInspection.Step.OUT
                                                            : null;
                            if (step != null && activeCodeWorkspace.debugStepShortcut(step))
                                event.consume();
                        });
        Platform.setImplicitExit(false);
        stage.setOnCloseRequest(e -> {
            e.consume();
            requestCloseProject();
        });
        launcherContext = resources.child(context);
        chooser =
                new ProjectChooser(
                        launcherContext,
                        p -> safe(() -> openProject(p)),
                        () -> safe(this::addExisting),
                        () -> safe(this::newProject),
                        ref -> safe(() -> forget(ref)),
                        () -> openingRetry());
        var launcherRoot = new BorderPane(chooser, menus(launcherContext, false), null, null, null);
        launcherContext.attach(launcherRoot);
        launcherStage.setScene(new Scene(launcherRoot, 960, 720));
        launcherStage.setMinWidth(600);
        launcherStage.setMinHeight(440);
        context.observe(() -> {
            launcherStage.setTitle(context.text("brand"));
            stage.setTitle(
                    project == null
                            ? context.text("brand")
                            : project.projectReference().name() + " · " + context.text("brand"));
        });
        launcherStage.setOnCloseRequest(e -> {
            e.consume();
            requestExit();
        });
        opening =
                new ProjectOpening(
                        catalog,
                        known,
                        sessions,
                        windows,
                        executor,
                        Platform::runLater,
                        System::nanoTime,
                        (nanos, action) -> {
                            PauseTransition delay =
                                    new PauseTransition(Duration.millis(nanos / 1_000_000.));
                            delay.setOnFinished(e -> action.run());
                            delay.play();
                            return delay::stop;
                        },
                        new ProjectOpening.View() {
                            public void phase(ProjectOpening.Phase phase) {
                                loadingPhase = phase;
                                updateLoadingText();
                            }

                            public void resolved(ProjectReference reference) {
                                loadingProject.setText(reference.name());
                            }

                            public void prepare(ProjectSession session, WindowGeometry geometry) {
                                project = session;
                                showProject();
                                restoreGeometry(geometry);
                            }

                            public void present() {
                                stage.setTitle(
                                        project.projectReference().name()
                                                + " · "
                                                + context.text("brand"));
                                stage.show();
                                stage.toFront();
                                hideLoading();
                                createdProject = null;
                                refresh();
                                connectAgent();
                            }

                            public void discard() {
                                if (projectGeometry != null) {
                                    projectGeometry.close();
                                    projectGeometry = null;
                                }
                                stage.hide();
                                project = null;
                                play = null;
                                clearDiagnostics();
                                if (viewport != null) {
                                    viewport.close();
                                    viewport = null;
                                }
                                if (viewContext != null) {
                                    viewContext.close();
                                    viewContext = null;
                                }
                                shell.workspace().getChildren().clear();
                            }

                            public void failed(Throwable failure, boolean cleanupRequired) {
                                hideLoading();
                                showChooser();
                                LOG.error("Failed to open project", failure);
                                String detail = context.text("feedback.errorLogDetail");
                                chooser.feedback(
                                        cleanupRequired
                                                ? "projects.cleanupFailed"
                                                : failure
                                                                        instanceof
                                                                        p.studio.api.session
                                                                                        .ProjectDocumentStorageException
                                                                                storage
                                                                && storage.unsupportedPlatform()
                                                        ? "projects.documentStorageUnsupported"
                                                        : createdProject == null
                                                                ? "projects.openFailed"
                                                                : "projects.createdOpenFailed",
                                        cleanupRequired,
                                        detail);
                                chooser.busy(cleanupRequired);
                            }
                        });
        stage.iconifiedProperty()
                .addListener((o, a, b) -> {
                    if (b) pauseForFocus();
                });
        lifecycle =
                new AnimationTimer() {
                    long previous;

                    @Override
                    public void handle(long now) {
                        if (project != null && logs != null && !closed) {
                            logs.refresh();
                            var selected =
                                    tabs == null
                                            ? null
                                            : tabs.getSelectionModel().getSelectedItem();
                            if (codeLogs != null
                                    && activeCodeWorkspace != null
                                    && selected != null
                                    && selected.getContent() == activeCodeWorkspace
                                    && activeCodeWorkspace.logsSelected()) {
                                codeLogs.refresh();
                            }
                        }
                        if (now - previous < 100_000_000) return;
                        previous = now;
                        boolean ours =
                                Window.getWindows().stream()
                                        .anyMatch(w -> w.isFocused() && belongsToStudio(w));
                        if (!ours) pauseForFocus();
                        else focusPauseArmed = false;
                        refresh();
                    }
                };
        lifecycle.start();
    }

    public void showLauncher() {
        showChooser();
    }

    private boolean belongsToStudio(Window window) {
        if (window == stage || window == launcherStage || window == loadingStage) return true;
        if (window instanceof Stage s && s.getOwner() != null) return belongsToStudio(s.getOwner());
        return window instanceof PopupWindow p
                && p.getOwnerWindow() != null
                && belongsToStudio(p.getOwnerWindow());
    }

    private AppearanceContext beginView() {
        if (viewport != null) {
            viewport.close();
            viewport = null;
        }
        if (viewContext != null) viewContext.close();
        viewContext = resources.child(context);
        return viewContext;
    }

    private Button button(AppearanceContext c, String key, String id, Runnable action) {
        Button b = new StudioButton(c, key, false);
        b.setId(id);
        b.setOnAction(e -> safe(action));
        return b;
    }

    private void safe(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            error(failure);
        }
    }

    private void error(Throwable failure) {
        LOG.error("Studio operation failed", failure);
        notice.setText(context.text("feedback.errorLogged"));
        if (launcherStage.isShowing()) chooser.feedback("feedback.errorLogged", false);
    }

    private <T> void background(Supplier<T> work, BiConsumer<T, Throwable> result) {
        try {
            CompletableFuture.supplyAsync(work, executor)
                    .whenComplete((value, failure) ->
                            Platform.runLater(() -> {
                                if (!closed) result.accept(value, failure);
                            }));
        } catch (RuntimeException failure) {
            if (!closed) result.accept(null, failure);
        }
    }

    private void showChooser() {
        stage.hide();
        if (launcherGeometry == null) {
            if (launcherLoading) return;
            launcherLoading = true;
            background(
                    () -> windows.loadLauncher().orElse(null),
                    (saved, failure) -> {
                        launcherLoading = false;
                        if (exitRequested) return;
                        launcherGeometry =
                                new WindowGeometryBinding(
                                        launcherStage,
                                        saved,
                                        960,
                                        720,
                                        geometryWorker,
                                        windows::saveLauncher,
                                        this::geometryError);
                        if (project == null && !opening.busy()) {
                            launcherStage.show();
                            launcherStage.toFront();
                            reloadProjects(null);
                            if (failure != null) error(failure);
                        }
                    });
        } else {
            launcherStage.show();
            launcherStage.toFront();
            reloadProjects(null);
        }
    }

    private void geometryError(Throwable failure) {
        geometryFailure.set(failure);
        if (Platform.isFxApplicationThread()) {
            if (!closed) error(failure);
        } else
            Platform.runLater(() -> {
                if (!closed) error(failure);
            });
    }

    private void reloadProjects(Path selection) {
        chooser.busy(true);
        background(
                () ->
                        new ProjectList(
                                known.listKnownProjects(),
                                catalog.existingProjectsRoot().orElse(null)),
                (result, failure) -> {
                    if (project != null) return;
                    chooser.busy(busy || opening.busy());
                    if (failure != null) {
                        error(failure);
                        return;
                    }
                    initialDirectory = result.root();
                    chooser.projects(result.projects(), selection);
                });
    }

    private record ProjectList(List<ProjectReference> projects, Path root) {}

    private void addExisting() {
        if (busy || opening.busy()) return;
        FileChooser picker = new FileChooser();
        picker.setTitle(context.text("projects.add"));
        picker.getExtensionFilters()
                .add(
                        new FileChooser.ExtensionFilter(
                                context.text("projects.manifest"), "prometeu.json"));
        if (initialDirectory != null) picker.setInitialDirectory(initialDirectory.toFile());
        var file = picker.showOpenDialog(launcherStage);
        if (file != null) addProjectManifest(file.toPath());
    }

    public void addProjectManifest(Path path) {
        if (closed || exitRequested || busy || opening.busy() || project != null) return;
        busy = true;
        chooser.busy(true);
        chooser.message("", false);
        background(
                () -> {
                    var ref = catalog.openProjectManifest(path);
                    known.remember(ref);
                    return ref;
                },
                (ref, failure) -> {
                    busy = false;
                    if (exitRequested) {
                        finishExit();
                        return;
                    }
                    if (failure != null) {
                        chooser.busy(false);
                        error(failure);
                    } else reloadProjects(ref.rootPath());
                });
    }

    private void forget(ProjectReference reference) {
        if (busy || opening.busy()) return;
        busy = true;
        chooser.busy(true);
        chooser.message("", false);
        background(
                () -> {
                    known.forget(reference);
                    return true;
                },
                (v, failure) -> {
                    busy = false;
                    if (exitRequested) {
                        finishExit();
                        return;
                    }
                    if (failure != null) {
                        chooser.busy(false);
                        error(failure);
                    } else reloadProjects(null);
                });
    }

    private void newProject() {
        if (busy || opening.busy() || wizard != null) return;
        busy = true;
        chooser.busy(true);
        background(
                () ->
                        new LanguageOptions(
                                catalog.projectsRoot(),
                                languages.listLanguageTemplates(),
                                languages.defaultTemplate().languageId()),
                (options, failure) -> {
                    busy = false;
                    if (exitRequested) {
                        finishExit();
                        return;
                    }
                    chooser.busy(false);
                    if (failure != null) {
                        error(failure);
                        return;
                    }
                    wizard =
                            new NewProjectWizard2(
                                    launcherStage,
                                    resources.child(context),
                                    options.root(),
                                    options.templates(),
                                    options.defaultId(),
                                    executor,
                                    request -> {
                                        var ref = catalog.createProject(request);
                                        known.remember(ref);
                                        return ref;
                                    },
                                    (ref, open) -> {
                                        wizard = null;
                                        if (exitRequested) {
                                            finishExit();
                                            return;
                                        }
                                        reloadProjects(ref.rootPath());
                                        if (open) {
                                            createdProject = ref.rootPath();
                                            openProject(ref.rootPath());
                                        }
                                    });
                    wizard.dismissed()
                            .whenComplete((v, f) -> {
                                wizard = null;
                            });
                    wizard.show();
                });
    }

    private record LanguageOptions(
            Path root, List<ProjectLanguageTemplate> templates, String defaultId) {}

    private void openingRetry() {
        opening.retryCleanup();
    }

    private void showLoading(Path path) {
        loadingContext = resources.child(context);
        loadingStage = new Stage(StageStyle.UNDECORATED);
        loadingStatus = new Label();
        loadingStatus.setWrapText(true);
        loadingStatus.setId("loading-phase");
        loadingFeedback = new StudioFeedback(loadingContext);
        loadingFeedback.setProgress(-1);
        String versionText = System.getProperty("prometeu.studio.version", productVersion());
        Label version = new Label();
        loadingContext.observe(
                () -> version.setText(context.text("projects.version", versionText)));
        loadingProject =
                new Label(
                        path.getFileName() == null
                                ? path.toString()
                                : path.getFileName().toString());
        loadingProject.setWrapText(true);
        var identity =
                new HBox(12, new StudioIcon(), new StudioText(loadingContext, "brand").title());
        identity.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox body = new VBox(18, identity, version, loadingProject, loadingStatus, loadingFeedback);
        body.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        StudioPanel frame = new StudioPanel(body);
        frame.getStyleClass().add("studio-window-panel");
        loadingContext.attach(frame);
        VBox layout = new VBox(frame);
        layout.setPadding(new Insets(18));
        layout.setMinHeight(Region.USE_PREF_SIZE);
        VBox.setVgrow(frame, Priority.ALWAYS);
        ScrollPane page = new ScrollPane(layout);
        page.setFitToWidth(true);
        page.setFitToHeight(true);
        loadingContext.attach(page);
        double scale = context.settings().scale();
        var bounds = Screen.getPrimary().getVisualBounds();
        loadingStage.setScene(
                new Scene(
                        page,
                        Math.min(bounds.getWidth() * .9, 560 * scale),
                        Math.min(bounds.getHeight() * .85, 340 * scale)));
        loadingStage.setResizable(false);
        loadingStage.setOnCloseRequest(e -> {
            e.consume();
            requestExit();
        });
        loadingContext.observe(this::updateLoadingText);
        loadingStage.show();
        loadingStage.centerOnScreen();
        loadingStage.toFront();
        launcherStage.hide();
    }

    private String productVersion() {
        try (var input = getClass().getResourceAsStream("/product-version.txt")) {
            if (input != null)
                return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                        .trim();
        } catch (java.io.IOException ignored) {
        }
        return Optional.ofNullable(getClass().getPackage().getImplementationVersion())
                .orElse("dev");
    }

    private void updateLoadingText() {
        if (loadingStatus != null && loadingPhase != null) {
            loadingStatus.setText(context.text("loading." + loadingPhase.name()));
            loadingFeedback.setProgress(loadingPhase == ProjectOpening.Phase.READY ? 1 : -1);
        }
    }

    private void hideLoading() {
        if (loadingStage != null) {
            loadingStage.hide();
            loadingStage.setOnCloseRequest(null);
            loadingStage = null;
        }
        if (loadingContext != null) {
            loadingContext.close();
            loadingContext = null;
        }
        loadingStatus = null;
        loadingProject = null;
        loadingFeedback = null;
    }

    private void restoreGeometry(WindowGeometry geometry) {
        if (projectGeometry != null) projectGeometry.close();
        var reference = project.projectReference();
        projectGeometry =
                new WindowGeometryBinding(
                        stage,
                        geometry,
                        1200,
                        850,
                        geometryWorker,
                        g -> windows.save(reference, g),
                        this::geometryError);
    }

    private MenuBar menus(AppearanceContext c, boolean withProject) {
        var studio = new Menu();
        studio.setGraphic(new StudioIcon());
        var preferences = new MenuItem();
        preferences.setId("studio-preferences");
        var quit = new MenuItem();
        quit.setId("studio-quit");
        quit.setAccelerator(new KeyCodeCombination(KeyCode.Q, KeyCombination.SHORTCUT_DOWN));
        quit.setOnAction(event -> requestExit());
        c.observe(() -> {
            studio.setText(c.text("menu.studio"));
            preferences.setText(c.text("preferences.title"));
            quit.setText(c.text("menu.quit"));
        });
        preferences.setOnAction(e -> safe(this::openPreferences));
        studio.getItems().addAll(preferences, new SeparatorMenuItem(), quit);
        var bar = new MenuBar(studio);
        bar.setId("studio-menus");
        bar.getStyleClass().add("studio-navigation");
        if (withProject) {
            var menu = new Menu();
            projectSettings = new MenuItem();
            projectSettings.setId("project-settings");
            closeProject = new MenuItem();
            closeProject.setId("close-project");
            c.observe(() -> {
                menu.setText(c.text("menu.project"));
                projectSettings.setText(c.text("project.settings.title"));
                closeProject.setText(c.text("projects.close"));
            });
            projectSettings.setOnAction(e -> safe(() -> openProjectSettings(false)));
            closeProject.setOnAction(e -> requestCloseProject());
            menu.getItems().addAll(projectSettings, new SeparatorMenuItem(), closeProject);
            bar.getMenus().add(menu);
        }
        return bar;
    }

    private void settingsWorking(boolean working) {
        busy = working;
        refresh();
        if (!working && (projectCloseRequested || exitRequested)) requestCloseProject();
    }

    public void openPreferences() {
        if (closed || closing || busy) return;
        if (settingsStage != null && settingsStage.isShowing()) {
            settingsStage.toFront();
            return;
        }
        Stage owner = launcherStage.isShowing() ? launcherStage : stage;
        settingsStage =
                SettingsDialogs.preferences(
                        owner,
                        resources,
                        context,
                        defaultRuntime,
                        controller != null && controller.ownsExecution(),
                        runtimeSettings,
                        executor,
                        value -> defaultRuntime = value,
                        this::settingsWorking,
                        globalAgent,
                        agentSettings,
                        agent == null ? p.studio.api.ai.AgentConnection.unavailable() : agent,
                        value -> globalAgent = value);
    }

    public void openProjectSettings(boolean savingSection) {
        if (project == null
                || closed
                || closing
                || busy
                || controller != null && controller.ownsExecution()) return;
        if (settingsStage != null && settingsStage.isShowing()) {
            settingsStage.toFront();
            return;
        }
        var owner = project;
        settingsStage =
                SettingsDialogs.project(
                        stage,
                        resources,
                        context,
                        project.projectReference(),
                        localSetup,
                        disposableSave,
                        defaultRuntime,
                        runtimeSettings,
                        saveSetup,
                        executor,
                        value -> {
                            if (project == owner) {
                                localSetup = value.setup();
                                disposableSave = value.disposable();
                                notice.setText("");
                                configurationAction.setVisible(false);
                                configurationAction.setManaged(false);
                            }
                        },
                        this::settingsWorking,
                        savingSection);
    }

    private void connectAgent() {
        if (agent.available()) {
            var origin = agent;
            var owner = project;
            agent.connect(globalAgent)
                    .whenComplete((v, f) ->
                            Platform.runLater(() -> {
                                if (f != null
                                        && project == owner
                                        && agent == origin
                                        && !closing
                                        && !closed) {
                                    LOG.error("Failed to connect agent", f);
                                    configurationNeeded(
                                            context.text("feedback.errorLogged"), true, false);
                                }
                            }));
        }
    }

    private void configurationNeeded(String message, boolean global, boolean savingSection) {
        notice.setText(message);
        configurationAction.setVisible(true);
        configurationAction.setManaged(true);
        configurationAction.setText(
                context.text(global ? "settings.open.preferences" : "settings.open.project"));
        configurationAction.setOnAction(e ->
                safe(() -> {
                    if (global) openPreferences();
                    else openProjectSettings(savingSection);
                }));
    }

    public void openProject(Path path) {
        if (closed || exitRequested || busy || project != null || closing || opening.busy()) return;
        if (!path.equals(createdProject)) createdProject = null;
        chooser.message("", false);
        chooser.busy(true);
        showLoading(path);
        opening.start(path);
    }

    private void showProject() {
        var c = beginView();
        var ref = project.projectReference();
        localSetup = project.projectLocalStudioSetup();
        disposableSave = false;
        shell.workspace().setAccessibleText(ref.name());
        notice.setText("");
        configurationAction.setVisible(false);
        configurationAction.setManaged(false);
        play =
                button(
                        c,
                        "play.start",
                        "play",
                        () -> {
                            if (controller != null && controller.ownsExecution()) {
                                viewport.neutralize();
                                observe(controller.stopAsync());
                            } else play();
                        });
        play.textProperty().unbind();
        debug = new ToggleButton();
        debug.setId("play-debug");
        StudioIconButton.configure(debug, CodeIcon.DEBUG, c, "play.debug");
        pause = new StudioToggle(c, "play.pause");
        pause.setId("pause");
        pause.textProperty().unbind();
        var playTip = new Tooltip();
        playTip.textProperty().bind(play.textProperty());
        play.setTooltip(playTip);
        var pauseTip = new Tooltip();
        pauseTip.textProperty()
                .bind(
                        Bindings.createStringBinding(
                                () ->
                                        pause.getText()
                                                + (pause.isSelected() && debug.isSelected()
                                                        ? " (F9)"
                                                        : ""),
                                pause.textProperty(),
                                pause.selectedProperty(),
                                debug.selectedProperty()));
        pause.setTooltip(pauseTip);
        c.onClose(() -> {
            playTip.hide();
            pauseTip.hide();
            playTip.textProperty().unbind();
            pauseTip.textProperty().unbind();
        });
        pause.setOnAction(e ->
                safe(() -> {
                    var state = project.executionSession().snapshot().state();
                    if (state == ExecutionState.RUNNING) {
                        viewport.neutralize();
                        observe(controller.pause().completion());
                    } else if (state == ExecutionState.PAUSED) {
                        observe(controller.resume().completion());
                        viewport.focusGame();
                    }
                    refresh();
                }));
        stateLabel = new Label();
        stateLabel.setId("execution-state");
        stateLabel.setWrapText(false);
        var identity = new Label(ref.name() + " · " + ref.version());
        identity.setId("project-information");
        identity.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(identity, Priority.ALWAYS);
        HBox.setHgrow(stateLabel, Priority.SOMETIMES);
        var header = new HBox(16, identity, stateLabel);
        header.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        header.setId("studio-header");
        header.getStyleClass().addAll("studio-information-strip", "studio-header");
        var identityTip = new Tooltip();
        identityTip.textProperty().bind(identity.textProperty());
        identity.setTooltip(identityTip);
        var stateTip = new Tooltip();
        stateTip.textProperty().bind(stateLabel.textProperty());
        stateLabel.setTooltip(stateTip);
        c.onClose(() -> {
            identityTip.hide();
            stateTip.hide();
            identityTip.textProperty().unbind();
            stateTip.textProperty().unbind();
        });
        shell.setTop(new VBox(new ExecutionBar(c, menus(c, true), play, debug, pause), header));
        viewport =
                new PlaybackViewport(
                        () -> controller, () -> project.executionSession().snapshot().state());
        var manual = new CheckBox();
        c.bindText(manual, "play.scale.manual");
        manual.setId("manual-scale");
        var slider = new Slider(25, 400, 100);
        slider.setId("game-scale");
        slider.setBlockIncrement(5);
        slider.setPrefWidth(210);
        slider.setAccessibleText(c.text("play.scale.manual"));
        slider.disableProperty().bind(manual.selectedProperty().not());
        manual.setOnAction(e -> {
            viewport.setManual(manual.isSelected());
            if (manual.isSelected())
                slider.setValue(viewport.scale() > 0 ? viewport.scale() * 100 : 100);
        });
        slider.valueProperty()
                .addListener((o, a, b) -> {
                    if (manual.isSelected()) viewport.setScale(b.doubleValue() / 100);
                });
        var localControls = new FlowPane(12, 10, manual, slider);
        localControls.setPadding(new Insets(10));
        var game =
                new BorderPane(
                        viewport,
                        localControls,
                        null,
                        new GameplayTimingBar(c, viewport.gameplayTimingProperty()),
                        null);
        game.setId("project-play");
        viewport.setMinHeight(64);
        var execution = project.executionSession();
        var cameraList = new ListView<CameraObservation.Entry>();
        cameraList.setId("play-camera-list");
        cameraList.setCellFactory(ignored ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(CameraObservation.Entry entry, boolean empty) {
                        super.updateItem(entry, empty);
                        setText(
                                empty || entry == null
                                        ? null
                                        : (entry.selected() ? "● " : "  ")
                                                + entry.object()
                                                + " — "
                                                + entry.scene()
                                                + " #"
                                                + entry.sceneInstance()
                                                + " ("
                                                + entry.priority()
                                                + ")");
                    }
                });
        var cameraTitle = new Label();
        c.bindText(cameraTitle, "play.cameras");
        var cameraPanel = new VBox(cameraTitle, cameraList);
        cameraPanel.setId("play-camera-panel");
        cameraPanel.setMinWidth(80);
        VBox.setVgrow(cameraList, Priority.ALWAYS);
        var gameArea = new SplitPane(game);
        gameArea.setId("play-camera-split");
        var showCameras = new ToggleButton();
        showCameras.setId("play-show-cameras");
        StudioIconButton.configure(showCameras, CodeIcon.CAMERA, c, "play.cameras");
        localControls.getChildren().add(showCameras);
        var cameraBusy = new AtomicBoolean();
        var cameraFailure = new AtomicBoolean();
        Runnable pollCameras =
                () -> {
                    if (!showCameras.isSelected() || c.isClosed()) return;
                    var state = execution.snapshot().state();
                    if (state != ExecutionState.RUNNING && state != ExecutionState.PAUSED) {
                        cameraList.getItems().clear();
                        cameraFailure.set(false);
                        return;
                    }
                    var source = controller;
                    if (source == null || !cameraBusy.compareAndSet(false, true)) return;
                    source.cameraObservation()
                            .whenComplete((snapshot, failure) ->
                                    Platform.runLater(() -> {
                                        cameraBusy.set(false);
                                        if (c.isClosed()
                                                || !showCameras.isSelected()
                                                || controller != source) return;
                                        if (failure != null) {
                                            if (cameraFailure.compareAndSet(false, true))
                                                execution.appendRuntimeLog(
                                                        ExecutionLogSeverity.WARN,
                                                        "Camera observation unavailable: "
                                                                + failure.getMessage());
                                        } else {
                                            cameraFailure.set(false);
                                            cameraList.getItems().setAll(snapshot.cameras());
                                        }
                                    }));
                };
        var cameraTimer =
                new javafx.animation.Timeline(
                        new javafx.animation.KeyFrame(
                                Duration.millis(500), e -> pollCameras.run()));
        cameraTimer.setCycleCount(javafx.animation.Animation.INDEFINITE);
        showCameras.setOnAction(e -> {
            if (showCameras.isSelected()) {
                gameArea.getItems().add(0, cameraPanel);
                gameArea.setDividerPositions(.25);
                pollCameras.run();
                cameraTimer.play();
            } else {
                cameraTimer.stop();
                gameArea.getItems().remove(cameraPanel);
            }
        });
        c.onClose(cameraTimer::stop);
        var gameplayLogs = new ExecutionLogConsole(c, execution, executor);
        var workspaceLogs = new ExecutionLogConsole(c, execution, executor, "code-execution-");
        var logOwner = project;
        gameplayLogs.configureProjectRoot(logOwner.projectReference().rootPath());
        workspaceLogs.configureProjectRoot(logOwner.projectReference().rootPath());
        gameplayLogs.configureColumnWidths(
                logOwner.projectLocalStudioState().logLayout().gameplay(),
                widths -> {
                    if (project != logOwner || closing || c.isClosed()) return;
                    var state = logOwner.projectLocalStudioState();
                    logOwner.replaceProjectLocalStudioState(
                            state.withLogLayout(state.logLayout().withGameplay(widths)));
                    if (codeStateSave != null) codeStateSave.playFromStart();
                });
        workspaceLogs.configureColumnWidths(
                logOwner.projectLocalStudioState().logLayout().code(),
                widths -> {
                    if (project != logOwner || closing || c.isClosed()) return;
                    var state = logOwner.projectLocalStudioState();
                    logOwner.replaceProjectLocalStudioState(
                            state.withLogLayout(state.logLayout().withCode(widths)));
                    if (codeStateSave != null) codeStateSave.playFromStart();
                });
        logs = gameplayLogs;
        codeLogs = workspaceLogs;
        c.onClose(() -> {
            if (logs == gameplayLogs) logs = null;
            if (codeLogs == workspaceLogs) codeLogs = null;
        });
        diagnostics = new RuntimeDiagnosticsPane(c);
        diagnostics.setMinHeight(Region.USE_PREF_SIZE);
        var executionDetails = new VBox(diagnostics, logs);
        VBox.setVgrow(logs, Priority.ALWAYS);
        var executionPanel = new ScrollPane(executionDetails);
        executionPanel.setFitToWidth(true);
        executionPanel.setFitToHeight(true);
        executionPanel.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        executionPanel.setMinHeight(0);
        executionPanel.setId("gameplay-execution-panel");
        var split = new SplitPane(gameArea, executionPanel);
        split.setId("gameplay-split");
        split.getStyleClass().addAll("studio-gameplay-split", "studio-workspace-split");
        split.setOrientation(javafx.geometry.Orientation.VERTICAL);
        split.setDividerPositions(.68);
        var showGameplayLogs = new ToggleButton();
        showGameplayLogs.setId("gameplay-show-logs");
        StudioIconButton.configure(showGameplayLogs, CodeIcon.LOGS, c, "code.dock.debug.logs");
        showGameplayLogs.setSelected(true);
        localControls.getChildren().add(showGameplayLogs);
        var savedDivider = new double[] {.68};
        Runnable syncGameplayLogs =
                () -> {
                    boolean show = showGameplayLogs.isSelected();
                    gameplayLogs.setVisible(show);
                    gameplayLogs.setManaged(show);
                    boolean panelNeeded = show || diagnostics.isManaged();
                    if (!panelNeeded && split.getItems().contains(executionPanel)) {
                        if (split.getDividers().size() > 0)
                            savedDivider[0] = split.getDividerPositions()[0];
                        split.getItems().remove(executionPanel);
                    } else if (panelNeeded && !split.getItems().contains(executionPanel)) {
                        split.getItems().add(executionPanel);
                        split.setDividerPositions(savedDivider[0]);
                    }
                };
        showGameplayLogs
                .selectedProperty()
                .addListener((o, previous, current) -> syncGameplayLogs.run());
        diagnostics
                .managedProperty()
                .addListener((observable, wasShown, shown) -> {
                    syncGameplayLogs.run();
                    if (shown && split.getHeight() > 0) {
                        double lowerHeight = executionDetails.minHeight(split.getWidth()) + 8;
                        double position = Math.max(.28, 1 - lowerHeight / split.getHeight());
                        split.setDividerPosition(
                                0, Math.min(split.getDividerPositions()[0], position));
                        executionPanel.setVvalue(0);
                    }
                });
        // Apply the initial ratio after the native window has received its actual size.
        var initialSplit =
                new AnimationTimer() {
                    @Override
                    public void handle(long now) {
                        if (stage.isShowing() && split.getHeight() > 0) {
                            if (!diagnostics.isManaged()) {
                                double lowerHeight =
                                        executionDetails.minHeight(split.getWidth()) + 8;
                                split.setDividerPositions(
                                        Math.max(.4, 1 - lowerHeight / split.getHeight()));
                            }
                            stop();
                        }
                    }
                };
        initialSplit.start();
        c.onClose(initialSplit::stop);
        gameplay = new Tab(c.text("gameplay.title"), split);
        gameplay.setId("gameplay-tab");
        gameplay.setClosable(false);
        var prefabs = new PrefabsTab(c, () -> resources.child(c), project, executor, this::error);
        var arenas =
                new ArenasTab(
                        c, () -> resources.child(c), project, executor, this::error, prefabs::open);
        refreshSceneDocuments = arenas::refreshInstances;
        c.onClose(() -> refreshSceneDocuments = () -> {});
        prefabs.onSourceChanged(arenas::refreshInstances);
        project.highlightContext()
                .ifPresent(sources -> {
                    var refresh = new PauseTransition(Duration.millis(250));
                    refresh.setOnFinished(event -> {
                        if (c.isClosed()) return;
                        arenas.refreshInstances();
                        prefabs.refreshBehaviours();
                        java.util.concurrent.CompletableFuture.runAsync(
                                () -> sources.captureProject(c::isClosed), executor);
                    });
                    var observation =
                            sources.observe(() ->
                                    Platform.runLater(() -> {
                                        if (!c.isClosed()) refresh.playFromStart();
                                    }));
                    java.util.concurrent.CompletableFuture.runAsync(
                            () -> sources.captureProject(c::isClosed), executor);
                    c.onClose(() -> {
                        refresh.stop();
                        try {
                            observation.close();
                        } catch (Exception failure) {
                            error(failure);
                        }
                    });
                });
        var codeWorkspace = codeWorkspace(c, project, workspaceLogs);
        var code = new Tab(c.text("code.title"), codeWorkspace);
        code.setId("code-tab");
        code.setUserData("CODE");
        code.setClosable(false);
        codeWorkspace.configureCodeActivation(() -> {
            if (code.getTabPane() != null) code.getTabPane().getSelectionModel().select(code);
        });
        arenas.onOpenBehaviourSource(codeWorkspace::openBehaviourSource);
        prefabs.onOpenBehaviourSource(codeWorkspace::openBehaviourSource);
        var filesChanged = connectProjectFiles(c, project, code, codeWorkspace);
        var solutionChanged = connectProjectSolution(c, project, code, codeWorkspace);
        connectProjectDocumentOpening(
                c,
                project,
                code,
                codeWorkspace,
                () -> {
                    filesChanged.run();
                    solutionChanged.run();
                });
        connectProjectBundledSources(c, project, code, codeWorkspace);
        var codeTitle =
                Bindings.createStringBinding(() -> c.text("code.title"), c.settingsProperty());
        code.textProperty().bind(codeTitle);
        c.onClose(() -> {
            code.textProperty().unbind();
            codeTitle.dispose();
        });
        var assets = new p.studio.ui.javafx.assets.AssetsTab(c, project, executor, this::error);
        var banks = new p.studio.ui.javafx.assets.BanksTab(c, project, executor, this::error);
        var data = new p.studio.ui.javafx.data.DataTab(c, project, executor, this::error);
        activeData = data;
        activeBanks = banks;
        assets.onOpenBank(banks::reveal);
        assets.onOpenSoundBank(banks::reveal);
        assets.onBanksChanged(banks::invalidate);
        banks.onAssetsChanged(assets::banksChanged);
        var projectTabs = new StudioTabs(gameplay, assets, banks, data, arenas, prefabs, code);
        if (shipper != null)
            projectTabs
                    .getTabs()
                    .add(
                            new p.studio.ui.javafx.ship.ShipTab(
                                    c,
                                    project,
                                    shipper,
                                    executor,
                                    () -> localSetup,
                                    original ->
                                            new ProjectLocalStudioSetup(
                                                    runtimeSettings.resolve(
                                                            original.prometeuRuntimePath()),
                                                    original.editorIndentation(),
                                                    original.agentIntegration(),
                                                    original.memcardPath())));
        projectTabs.setId("project-tabs");
        tabs = projectTabs;
        agent = agentConnections.create(ref.rootPath());
        var projectAgent = agent;
        var agentState =
                agent.observe(status ->
                        Platform.runLater(() -> {
                            if (!closed && agent == projectAgent) refresh();
                        }));
        c.onClose(() -> {
            try {
                agentState.close();
            } catch (Exception ignored) {
            }
        });
        aiWorkspace = new AiWorkspace(c, tabs, () -> resources.child(c), agent);
        var tabHost = aiWorkspace;
        // The tab skin isolates content layout. Resize its scroll page on the next pulse.
        ChangeListener<Number> codeHeightChanged =
                (observable, previous, current) -> {
                    if (code.isSelected()) {
                        Platform.runLater(() -> {
                            if (!c.isClosed() && code.isSelected()) {
                                tabHost.requestTabPageLayout();
                            }
                        });
                    }
                };
        codeWorkspace.minHeightProperty().addListener(codeHeightChanged);
        c.onClose(() -> codeWorkspace.minHeightProperty().removeListener(codeHeightChanged));
        var statusFooter = new TabStatusFooter(tabs);
        statusFooter.content(code, codeWorkspace.footerContentProperty());
        statusFooter.information(assets, assets.footerInformationProperty());
        statusFooter.information(data, data.footerInformationProperty());
        statusFooter.information(banks, banks.footerInformationProperty());
        var gameplayInfo =
                Bindings.createStringBinding(
                        () ->
                                viewport.scale() > 0
                                        ? c.text(
                                                "gameplay.footer",
                                                c.text(
                                                        "play.scale.value",
                                                        viewport.scale() * 100,
                                                        viewport.scale()))
                                        : c.text("gameplay.footer.waiting"),
                        viewport.scaleProperty(),
                        c.settingsProperty());
        statusFooter.information(gameplay, gameplayInfo);
        var aiInfo =
                Bindings.createStringBinding(
                        () -> c.text("ai.title") + " · " + aiWorkspace.connectionStatus().getText(),
                        c.settingsProperty(),
                        aiWorkspace.connectionStatus().textProperty());
        statusFooter.information(aiWorkspace.tab(), aiInfo);
        statusFooter.setMinWidth(0);
        HBox.setHgrow(statusFooter, Priority.ALWAYS);
        var footerBar = new HBox(12, statusFooter, aiWorkspace.accessButton());
        footerBar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        footerBar.setId("studio-footer-bar");
        footerBar.getStyleClass().addAll("studio-information-strip", "studio-footer");
        var stripHeight =
                Bindings.createDoubleBinding(
                        () -> Math.ceil(identity.getFont().getSize() * 1.7),
                        identity.fontProperty());
        for (var strip : new Region[] {header, footerBar}) {
            strip.minHeightProperty().bind(stripHeight);
            strip.prefHeightProperty().bind(stripHeight);
            strip.maxHeightProperty().bind(stripHeight);
        }
        c.onClose(() -> {
            statusFooter.close();
            gameplayInfo.dispose();
            aiInfo.dispose();
            for (var strip : new Region[] {header, footerBar}) {
                strip.minHeightProperty().unbind();
                strip.prefHeightProperty().unbind();
                strip.maxHeightProperty().unbind();
            }
            stripHeight.dispose();
        });
        // Keep reusable feedback in the same themed parent across project views.
        if (bottom.getChildren().size() > 1) bottom.getChildren().remove(1);
        bottom.getChildren().add(footerBar);
        c.observe(() -> {
            gameplay.setText(c.text("gameplay.title"));
            displayedState = null;
            refresh();
        });
        var workspaceScroll = new ScrollPane(aiWorkspace);
        workspaceScroll.setId("project-workspace-scroll");
        workspaceScroll.setFitToWidth(true);
        workspaceScroll.setFitToHeight(true);
        workspaceScroll.setMinSize(0, 0);
        shell.workspace().getChildren().setAll(workspaceScroll);
        refresh();
    }

    public void setEditorLanguages(p.studio.language.api.LanguageCatalog languages) {
        editorLanguages = java.util.Objects.requireNonNull(languages);
    }

    private CodeWorkspace codeWorkspace(
            AppearanceContext view, ProjectSession owner, ExecutionLogConsole logConsole) {
        var save = new PauseTransition(Duration.millis(250));
        save.setOnFinished(event -> {
            if (project == owner && !view.isClosed()) {
                background(
                        () -> {
                            owner.saveProjectLocalStudioState();
                            return null;
                        },
                        (unused, failure) -> {
                            if (failure != null && project == owner && !view.isClosed()) {
                                error(failure);
                            }
                        });
            }
        });
        var workspace =
                new CodeWorkspace(
                        view,
                        owner.projectLocalStudioState().codeLayout(),
                        layout -> {
                            if (project == owner && !closing && !view.isClosed()) {
                                var state = owner.projectLocalStudioState();
                                owner.replaceProjectLocalStudioState(state.withCodeLayout(layout));
                                save.playFromStart();
                            }
                        },
                        owner.projectLocalStudioState().codeTreeState(),
                        trees -> {
                            if (project == owner && !closing && !view.isClosed()) {
                                var state = owner.projectLocalStudioState();
                                owner.replaceProjectLocalStudioState(
                                        state.withCodeTreeState(trees));
                                save.playFromStart();
                            }
                        },
                        logConsole);
        owner.highlightContext().ifPresent(workspace::configureHighlightContext);
        if (editorLanguages != null) workspace.setLanguageCatalog(editorLanguages);
        workspace.configureDocumentationProject(owner.projectReference().rootPath().toString());
        workspace.configureEditorIndentation(owner.projectLocalStudioSetup().editorIndentation());
        workspace.configureEditorZoom(
                owner.projectLocalStudioState().codeEditorState(),
                zoom -> {
                    if (project == owner && !closing && !view.isClosed()) {
                        var state = owner.projectLocalStudioState();
                        boolean pointsChanged =
                                !state.codeEditorState().breakpoints().equals(zoom.breakpoints());
                        owner.replaceProjectLocalStudioState(state.withCodeEditorState(zoom));
                        save.playFromStart();
                        var executionState = owner.executionSession().snapshot().state();
                        if (pointsChanged
                                && controller != null
                                && controller.ownsExecution()
                                && (executionState == ExecutionState.RUNNING
                                        || executionState == ExecutionState.PAUSED
                                        || executionState == ExecutionState.PAUSING
                                        || executionState == ExecutionState.RESUMING)) {
                            var active = controller;
                            try {
                                active.updateDebugBreakpoints(zoom.breakpoints())
                                        .whenComplete((ignored, failure) -> {
                                            if (failure != null)
                                                Platform.runLater(() -> {
                                                    if (project == owner
                                                            && controller == active
                                                            && !closed) error(failure);
                                                });
                                        });
                                workspace.showBreakpointBindings(
                                        owner.executionSession().snapshot().breakpoints());
                            } catch (RuntimeException failure) {
                                error(failure);
                            }
                        }
                    }
                });
        workspace.setBreakpointMutationAllowed(() -> {
            if (project != owner || closing || view.isClosed() || agent != null && agent.busy())
                return false;
            var state = owner.executionSession().snapshot().state();
            return state != ExecutionState.PREPARING
                    && state != ExecutionState.CONNECTING
                    && state != ExecutionState.PAUSING
                    && state != ExecutionState.RESUMING
                    && state != ExecutionState.STOPPING;
        });
        activeCodeWorkspace = workspace;
        codeStateSave = save;
        view.onClose(() -> {
            save.stop();
            save.setOnFinished(null);
            if (activeCodeWorkspace == workspace) {
                activeCodeWorkspace = null;
                codeStateSave = null;
            }
        });
        return workspace;
    }

    private void connectProjectDocumentOpening(
            AppearanceContext view,
            ProjectSession owner,
            Tab code,
            CodeWorkspace workspace,
            Runnable sourcesChanged) {
        owner.sourceReader()
                .ifPresent(reader -> {
                    workspace.configureInstalledSources(reader, executor);
                    var documents = owner.documents().orElse(null);
                    var requests =
                            new SourceReadPump(view, owner, code, workspace, reader, documents);
                    activeDocumentRequests = requests;
                    view.onClose(() -> {
                        if (activeDocumentRequests == requests) activeDocumentRequests = null;
                        requests.stopRecovery();
                    });
                    if (documents != null) {
                        var documentNotice = new AtomicReference<String>();
                        workspace.configureDocumentEditing(
                                executor,
                                stage,
                                () -> resources.child(view),
                                key -> {
                                    if (key == null) {
                                        var previous = documentNotice.getAndSet(null);
                                        if (previous != null && previous.equals(notice.getText()))
                                            notice.setText("");
                                    } else {
                                        var message = view.text(key);
                                        documentNotice.set(message);
                                        notice.setText(message);
                                    }
                                });
                        workspace.configureWorkspaceEdits(documents, requests::fenceWorkspaceEdit);
                        workspace.configureDocumentDrafts(
                                documents::createDraft,
                                reference -> {
                                    requests.boundDocument(reference);
                                    sourcesChanged.run();
                                });
                        workspace.onDocumentRelocated(relocated -> {
                            requests.relocatedDocument(relocated);
                            sourcesChanged.run();
                        });
                        workspace.configureFileActions(
                                executor,
                                stage,
                                () -> resources.child(view),
                                owner.files().orElse(null),
                                documents,
                                owner.sourceCreation().orElse(null),
                                owner.projectReference().name(),
                                notice::setText,
                                result -> {
                                    if (!requests.live()) return;
                                    if (result.effect() == ProjectDocuments.FileEffect.NONE
                                            && result.status() == ProjectDocuments.SaveStatus.SAVED)
                                        requests.retryRecoveryAfterReview();
                                    if (result.effect() == ProjectDocuments.FileEffect.DELETED
                                            && result.status()
                                                    == ProjectDocuments.SaveStatus.SAVED) {
                                        requests.deletedFile(result.path(), result.sourceId());
                                    }
                                    result.relocation()
                                            .ifPresent(relocation -> {
                                                if (!workspace.relocateFile(relocation)) {
                                                    var replacement =
                                                            relocation
                                                                    .source()
                                                                    .map(source ->
                                                                            new CodeDocumentRef(
                                                                                    CodeDocumentRef
                                                                                            .Kind
                                                                                            .FILE,
                                                                                    source.path()))
                                                                    .orElse(null);
                                                    requests.relocatedDocument(
                                                            new CodeWorkspace.RelocatedDocument(
                                                                    relocation.previousSourceId(),
                                                                    relocation.previousPath(),
                                                                    null,
                                                                    replacement));
                                                }
                                            });
                                    workspace.projectFilesChanged();
                                    sourcesChanged.run();
                                    if (result.effect() == ProjectDocuments.FileEffect.CREATED
                                            && result.success()) {
                                        requests.open(
                                                new ProjectSourceReader.FileEntry(result.path()));
                                    }
                                });
                        var automation = owner.automation();
                        workspace.configureDocumentManualAuthority(
                                () -> automation.snapshot().manualAllowed());
                        var updateQueued = new AtomicBoolean();
                        var filesMayHaveChanged = new AtomicBoolean();
                        var subscription =
                                automation.subscribe(snapshot -> {
                                    if (snapshot.state()
                                            == p.studio.api.automation.ControlState
                                                    .RETURNING_CONTROL) {
                                        filesMayHaveChanged.set(true);
                                    }
                                    if (updateQueued.compareAndSet(false, true)) {
                                        Platform.runLater(() -> {
                                            updateQueued.set(false);
                                            if (project == owner && !view.isClosed() && !closing) {
                                                boolean refreshSources =
                                                        filesMayHaveChanged.getAndSet(false);
                                                boolean allowed =
                                                        automation.snapshot().manualAllowed();
                                                workspace.updateDocumentManualAccess(allowed);
                                                if (refreshSources) {
                                                    if (allowed) sourcesChanged.run();
                                                    else filesMayHaveChanged.set(true);
                                                }
                                            }
                                        });
                                    }
                                });
                        view.onClose(subscription::unsubscribe);
                    }
                    workspace.configureDocumentOpening(
                            requests::open,
                            requests::selectedDocument,
                            requests::closedDocument,
                            requests::reorderedDocuments,
                            requests::pinnedDocument,
                            code::isSelected);
                    workspace.configureDefinitionOpening(requests::openDefinition);
                    workspace.configureSymbolNavigation(stage, () -> resources.child(view));
                    workspace.configureLanguagePresentation(executor);
                    ChangeListener<Boolean> selected =
                            (observable, before, after) -> {
                                workspace.syncLanguageVisibility();
                                if (after) {
                                    requests.restore();
                                } else {
                                    workspace.cancelPendingReveal();
                                    requests.forgetFocus();
                                }
                            };
                    ChangeListener<Boolean> disabled =
                            (observable, before, after) -> {
                                if (after) {
                                    requests.cancel();
                                }
                            };
                    code.selectedProperty().addListener(selected);
                    workspace.disabledProperty().addListener(disabled);
                    view.onClose(() -> {
                        code.selectedProperty().removeListener(selected);
                        workspace.disabledProperty().removeListener(disabled);
                        requests.cancel();
                    });
                    requests.beginRecovery();
                    if (code.isSelected()) {
                        requests.restore();
                    }
                });
    }

    /** FX-thread queue. A cancelled read still owns its slot until the worker returns. */
    private final class SourceReadPump {
        private static final int WAITING_LIMIT = 8;
        private static final java.util.concurrent.atomic.AtomicLong RECOVERY_SESSIONS =
                new java.util.concurrent.atomic.AtomicLong();
        private final long recoverySession = RECOVERY_SESSIONS.incrementAndGet();
        private long recoveryDeadlineNs;
        private static final long RESTORE_INTENT = 1;
        private final AppearanceContext view;
        private final ProjectSession owner;
        private final Tab code;
        private final CodeWorkspace workspace;
        private final ProjectSourceReader reader;
        private final ProjectDocuments documents;
        private final LinkedHashMap<ProjectSourceReader.Request, Long> waiting =
                new LinkedHashMap<>();
        private final Map<String, Long> lastClose = new HashMap<>();
        private List<CodeDocumentRef> savedOrder;
        private final ProjectDocumentRecovery recovery;
        private final PauseTransition recoveryTimer = new PauseTransition(Duration.millis(250));
        private final PauseTransition recoveryLagTimer = new PauseTransition(Duration.seconds(1));
        private final Map<CodeDocumentRef, Recovered> recoveredSources = new HashMap<>();
        private ProjectDocumentRecovery.Layout restoredLayout;
        private ProjectDocumentRecovery.Capture closeCapture;
        private boolean recoveryLoading;
        private boolean retryRecoveryRequested;
        private boolean recoveryInstalling;
        private boolean recoveryWriting;
        private boolean recoveryChanged;
        private boolean recoveryDegraded;
        private boolean recoveryDelayed;
        private boolean recoveryFlushing;
        private Runnable closeAfterRecovery;

        private record Recovered(
                ProjectDocumentRecovery.Tab tab,
                ProjectDocuments.Editor editor,
                String cleanHash) {}

        private CodeDocumentsState desired;
        private Read active;
        private boolean workspaceEditApplying;
        private Runnable deferredRead;
        private Read navigationWaiting;
        private long sequence = RESTORE_INTENT;
        private long focusIntent;
        private int restoreCursor;
        private boolean restoreStarted;
        private boolean restoreMaySelect = true;
        private boolean restoreFailed;

        SourceReadPump(
                AppearanceContext view,
                ProjectSession owner,
                Tab code,
                CodeWorkspace workspace,
                ProjectSourceReader reader,
                ProjectDocuments documents) {
            this.view = view;
            this.owner = owner;
            this.code = code;
            this.workspace = workspace;
            this.reader = reader;
            this.documents = documents;
            if (documents != null)
                documents.setHandoffConversionConfirmation(workspace::confirmHandoffLineEndings);
            recovery = documents == null ? null : documents.recovery().orElse(null);
            if (recovery != null) {
                recoveryLoading = true;
                workspace.configureDocumentRecovery(recovery, this::scheduleRecovery);
                workspace.setDocumentRecoveryRestoring(true);
                recoveryTimer.setOnFinished(event -> {
                    traceRecovery("timer-fired", 0);
                    publishRecovery();
                });
                recoveryLagTimer.setOnFinished(event -> {
                    recoveryDelayed = recoveryChanged || recoveryWriting;
                    showRecoveryStatus();
                });
            }
            desired = owner.projectLocalStudioState().codeDocumentsState();
            savedOrder = desired.ordered();
        }

        void retryRecoveryAfterReview() {
            if (recovery == null) return;
            if (recoveryLoading) {
                retryRecoveryRequested = true;
                return;
            }
            if (!recoveryDegraded) return;
            recoveryLoading = true;
            workspace.setDocumentRecoveryRestoring(true);
            beginRecovery();
        }

        void beginRecovery() {
            if (recovery == null) return;
            workspace.showDocumentRecoveryStatus("code.documents.recovery.loading");
            background(
                    recovery::restore,
                    (startup, failure) -> {
                        if (!live()) return;
                        recoveryLoading = false;
                        recoveryDegraded =
                                failure != null
                                        || startup == null
                                        || startup.status().state()
                                                == ProjectDocumentRecovery.State.DEGRADED;
                        if (startup != null && startup.layout() != null) {
                            restoredLayout = startup.layout();
                            var order = new ArrayList<CodeDocumentRef>();
                            var pins = new ArrayList<CodeDocumentRef>();
                            CodeDocumentRef selected = null;
                            recoveryInstalling = true;
                            for (var tab : restoredLayout.tabs()) {
                                var editor = startup.editors().get(tab.id());
                                if (tab.source() == null) {
                                    if (editor != null)
                                        workspace.installRecoveredDocument(tab, editor);
                                } else {
                                    order.add(tab.source());
                                    if (tab.pinned()) pins.add(tab.source());
                                    if (tab.id().equals(restoredLayout.activeId()))
                                        selected = tab.source();
                                    recoveredSources.put(
                                            tab.source(),
                                            new Recovered(
                                                    tab,
                                                    editor,
                                                    startup.cleanHashes().get(tab.id())));
                                }
                            }
                            savedOrder = List.copyOf(order);
                            updateState(order, selected, pins);
                            restoreStarted = true;
                            workspace.setRestoringDocumentBindings(!savedOrder.isEmpty());
                        } else {
                            restore();
                            workspace.setDocumentRecoveryRestoring(false);
                        }
                        showRecoveryStatus();
                        startNext();
                        finishRecoveryLoading();
                        if (retryRecoveryRequested) {
                            retryRecoveryRequested = false;
                            retryRecoveryAfterReview();
                        }
                    });
        }

        void stopRecovery() {
            if (documents != null) documents.setHandoffConversionConfirmation(null);
            traceRecovery("session-stop", 0);
            recoveryTimer.stop();
            recoveryTimer.setOnFinished(null);
            recoveryLagTimer.stop();
            recoveryLagTimer.setOnFinished(null);
            closeAfterRecovery = null;
        }

        boolean awaitingRecovery() {
            return recoveryLoading || recoveryInstalling;
        }

        private void finishRecoveryLoading() {
            if (awaitingRecovery() || closeAfterRecovery == null) return;
            var close = closeAfterRecovery;
            closeAfterRecovery = null;
            close.run();
        }

        void fenceWorkspaceEdit(boolean applying) {
            traceRecovery(applying ? "edit-fence-enter" : "edit-fence-leave", 0);
            workspaceEditApplying = applying;
            if (applying) {
                recoveryTimer.stop();
                return;
            }
            var read = deferredRead;
            deferredRead = null;
            if (read != null) read.run();
            else startNext();
            scheduleRecovery();
        }

        private void traceRecovery(String phase, long generation) {
            RecoveryScheduleEvent.emit(
                    recoverySession,
                    phase,
                    generation,
                    recoveryDeadlineNs,
                    recoveryChanged,
                    recoveryWriting);
        }

        private void armRecoveryTimer() {
            recoveryDeadlineNs = System.nanoTime() + 250_000_000L;
            traceRecovery("timer-armed", 0);
            recoveryTimer.playFromStart();
        }

        private void scheduleRecovery() {
            if (recovery == null || !live() || awaitingRecovery() || recoveryFlushing) return;
            if (!recoveryChanged && !recoveryWriting) recoveryLagTimer.playFromStart();
            traceRecovery(recoveryChanged ? "change-coalesced" : "first-pending", 0);
            recoveryChanged = true;
            showRecoveryStatus();
            if (!workspaceEditApplying
                    && !recoveryWriting
                    && recoveryTimer.getStatus() != javafx.animation.Animation.Status.RUNNING) {
                armRecoveryTimer();
            }
        }

        private void showRecoveryStatus() {
            if (recovery == null) return;
            var state = recovery.status().state();
            String key;
            if (recoveryDegraded || state == ProjectDocumentRecovery.State.DEGRADED)
                key = "degraded";
            else if (awaitingRecovery()) key = "loading";
            else if (recoveryDelayed) key = "delayed";
            else if (recoveryChanged
                    || recoveryWriting
                    || state == ProjectDocumentRecovery.State.PENDING) key = "pending";
            else if (state == ProjectDocumentRecovery.State.DURABLE) key = "durable";
            else key = null;
            workspace.showDocumentRecoveryStatus(
                    key == null ? null : "code.documents.recovery." + key);
        }

        private void publishRecovery() {
            if (!live()
                    || workspaceEditApplying
                    || awaitingRecovery()
                    || recoveryFlushing
                    || !recoveryChanged) return;
            traceRecovery("layout-start", 0);
            var layout = recoveryLayout();
            traceRecovery("layout-end", 0);
            recoveryChanged = false;
            final ProjectDocumentRecovery.Capture capture;
            try {
                traceRecovery("capture-start", 0);
                capture = recovery.capture(layout);
                traceRecovery("capture-end", capture.generation());
            } catch (IllegalStateException stale) {
                traceRecovery("capture-failed", 0);
                if (!recoveryDelayed) {
                    recoveryChanged = true;
                    armRecoveryTimer();
                } else {
                    recoveryDegraded = true;
                }
                showRecoveryStatus();
                return;
            }
            recoveryWriting = true;
            showRecoveryStatus();
            traceRecovery("worker-submit", capture.generation());
            final long submittedDeadline = recoveryDeadlineNs;
            background(
                    () -> {
                        RecoveryScheduleEvent.emit(
                                recoverySession,
                                "publish-start",
                                capture.generation(),
                                submittedDeadline,
                                false,
                                true);
                        try {
                            var result = recovery.publish(capture);
                            // A completion event is not a DURABLE receipt; inspect the recovery
                            // result.
                            RecoveryScheduleEvent.emit(
                                    recoverySession,
                                    "publish-end",
                                    capture.generation(),
                                    submittedDeadline,
                                    false,
                                    true);
                            return result;
                        } catch (RuntimeException failure) {
                            RecoveryScheduleEvent.emit(
                                    recoverySession,
                                    "publish-failed",
                                    capture.generation(),
                                    submittedDeadline,
                                    false,
                                    true);
                            throw failure;
                        }
                    },
                    (result, failure) -> {
                        traceRecovery("fx-return", capture.generation());
                        if (!live()) {
                            traceRecovery("callback-discarded", capture.generation());
                            return;
                        }
                        recoveryWriting = false;
                        if (!recoveryChanged) {
                            recoveryDelayed = false;
                            recoveryLagTimer.stop();
                        }
                        recoveryDegraded =
                                failure != null
                                        || result == null
                                        || result.state() == ProjectDocumentRecovery.State.DEGRADED;
                        showRecoveryStatus();
                        if (recoveryChanged && !recoveryFlushing) armRecoveryTimer();
                    });
        }

        private ProjectDocumentRecovery.Layout recoveryLayout() {
            var shown = workspace.documentRecoveryLayout();
            // The normal source reader may be unavailable temporarily. Retain the identity
            // of any unresolved restored tab until it can be read in a later session.
            var mountedSources = new HashMap<CodeDocumentRef, ProjectDocumentRecovery.Tab>();
            var mountedIds = new HashMap<String, ProjectDocumentRecovery.Tab>();
            for (var tab : shown.tabs()) {
                mountedIds.put(tab.id(), tab);
                if (tab.source() != null) mountedSources.put(tab.source(), tab);
            }
            var following = new HashMap<String, ProjectDocumentRecovery.Tab>();
            if (restoredLayout != null && !recoveredSources.isEmpty()) {
                ProjectDocumentRecovery.Tab nextMounted = null;
                for (var tab : restoredLayout.tabs().reversed()) {
                    var mounted = mountedIds.get(tab.id());
                    if (mounted == null) mounted = mountedSources.get(tab.source());
                    if (mounted != null) nextMounted = mounted;
                    if (nextMounted != null) following.put(tab.id(), nextMounted);
                }
            }
            var ordered = new ArrayList<>(shown.tabs());
            var selected = shown.activeId();
            for (int i = 0; i < desired.ordered().size(); i++) {
                var ref = desired.ordered().get(i);
                if (mountedSources.containsKey(ref)) continue;
                var pending = recoveredSources.get(ref);
                var id =
                        UUID.nameUUIDFromBytes(
                                (ref.kind() + ":" + ref.value())
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var saved =
                        pending != null
                                ? pending.tab()
                                : new ProjectDocumentRecovery.Tab(
                                        "reference:" + id,
                                        ref,
                                        0,
                                        desired.pinned().contains(ref),
                                        0,
                                        0,
                                        0,
                                        0);
                if (restoreMaySelect && ref.equals(desired.active())) selected = saved.id();
                var next = following.get(saved.id());
                int index =
                        next != null
                                ? ordered.indexOf(next)
                                : pending == null ? Math.min(i, ordered.size()) : ordered.size();
                ordered.add(index, saved);
            }
            return new ProjectDocumentRecovery.Layout(ordered, selected);
        }

        void prepareRecoveryClose() {
            if (recovery == null) return;
            recoveryFlushing = true;
            traceRecovery("close-fence", 0);
            recoveryTimer.stop();
            if (!workspace.consumeProjectRecoveryDiscard() && !awaitingRecovery()) {
                try {
                    closeCapture = recovery.capture(recoveryLayout());
                } catch (IllegalStateException stale) {
                    recoveryDegraded = true;
                    showRecoveryStatus();
                }
            }
        }

        void cancelRecoveryClose() {
            if (recovery == null) return;
            closeCapture = null;
            recoveryFlushing = false;
            recoveryWriting = false;
            scheduleRecovery();
        }

        Throwable flushRecoveryClose() {
            if (closeCapture == null) return null;
            try {
                var result = recovery.publish(closeCapture);
                if (result.state() == ProjectDocumentRecovery.State.DEGRADED) {
                    return new IllegalStateException("Recovery checkpoint failed");
                }
                return null;
            } catch (RuntimeException failure) {
                return failure;
            }
        }

        void restore() {
            if (!restoreStarted) {
                restoreStarted = true;
                // Later admissions can change the language overlay while the active document stays
                // selected.
                workspace.setRestoringDocumentBindings(documents != null && !savedOrder.isEmpty());
                startNext();
            }
        }

        void open(ProjectSourceReader.Request request) {
            if (!live() || workspaceEditApplying || !code.isSelected()) {
                return;
            }
            restoreMaySelect = false;
            long intent = ++sequence;
            focusIntent = intent;
            if (active != null
                    && active.canCoalesce
                    && !active.cancelled.get()
                    && active.request.equals(request)) {
                active.intent = intent;
            } else if (waiting.size() < WAITING_LIMIT || waiting.containsKey(request)) {
                waiting.put(request, intent);
            } else {
                workspace.showDocumentOpenBusy();
                return;
            }
            workspace.showDocumentOpening();
            startNext();
        }

        void openDefinition(
                ProjectSourceReader.Request request,
                BooleanSupplier current,
                BooleanSupplier cancelled,
                java.util.function.Predicate<ProjectSourceReader.Snapshot> accepts,
                Consumer<DefinitionStatus> complete) {
            if (!live() || !code.isSelected() || !current.getAsBoolean()) {
                complete.accept(DefinitionStatus.STALE);
                return;
            }
            restoreMaySelect = false;
            focusIntent = ++sequence;
            navigationWaiting =
                    new Read(
                            request,
                            focusIntent,
                            new NavigationRead(current, cancelled, accepts, complete));
            startNext();
        }

        void forgetFocus() {
            focusIntent = 0;
            navigationWaiting = null;
            restoreMaySelect = false;
            if (!view.isClosed()) {
                workspace.clearDocumentOpening();
            }
        }

        void selectedDocument() {
            forgetFocus();
            updateState(desired.ordered(), workspace.liveDocumentState().active());
        }

        void reorderedDocuments() {
            forgetFocus();
            var shown = workspace.liveDocumentState();
            final var visible = new HashSet<>(shown.ordered());
            final var wanted = new HashSet<>(desired.ordered());
            final var reordered = shown.ordered().stream().filter(wanted::contains).iterator();
            final var ordered = new ArrayList<CodeDocumentRef>();
            for (var ref : desired.ordered()) {
                ordered.add(visible.contains(ref) ? reordered.next() : ref);
            }
            updateState(ordered, shown.active());
        }

        void boundDocument(CodeDocumentRef reference) {
            var shown = workspace.liveDocumentState();
            var ordered = new ArrayList<>(desired.ordered());
            if (!ordered.contains(reference)) {
                int position = shown.ordered().indexOf(reference);
                int insert = ordered.size();
                for (int i = position + 1; i < shown.ordered().size(); i++) {
                    int next = ordered.indexOf(shown.ordered().get(i));
                    if (next >= 0) {
                        insert = next;
                        break;
                    }
                }
                ordered.add(insert, reference);
            }
            var pinned = new HashSet<>(desired.pinned());
            if (shown.pinned().contains(reference)) pinned.add(reference);
            updateState(ordered, shown.active(), List.copyOf(pinned));
        }

        void relocatedDocument(CodeWorkspace.RelocatedDocument relocation) {
            var solutionIds = new HashSet<>(workspace.solutionSourceIds(relocation.previousPath()));
            java.util.function.Predicate<CodeDocumentRef> previous =
                    reference ->
                            reference != null
                                    && (reference.equals(relocation.previousReference())
                                            || switch (reference.kind()) {
                                                case FILE ->
                                                        relocation
                                                                .previousPath()
                                                                .equals(reference.value());
                                                case SOLUTION ->
                                                        solutionIds.contains(reference.value());
                                                case INSTALLED, GENERATED -> false;
                                            });
            waiting.keySet().removeIf(request -> previous.test(referenceFor(request)));
            if (active != null && previous.test(active.reference)) active.cancelled.set(true);
            lastClose.put(relocation.previousId(), ++sequence);
            forgetFocus();
            var replacement = relocation.reference();
            var ordered = new ArrayList<CodeDocumentRef>();
            for (var reference : desired.ordered()) {
                var value = previous.test(reference) ? replacement : reference;
                if (value != null && !ordered.contains(value)) ordered.add(value);
            }
            var shown = workspace.liveDocumentState();
            if (replacement != null
                    && shown.ordered().contains(replacement)
                    && !ordered.contains(replacement)) {
                ordered.add(replacement);
            }
            var pinned = new HashSet<CodeDocumentRef>();
            for (var reference : desired.pinned()) {
                var value = previous.test(reference) ? replacement : reference;
                if (value != null) pinned.add(value);
            }
            updateState(ordered, shown.active(), List.copyOf(pinned));
            trimClosedDocuments();
        }

        void pinnedDocument(CodeDocumentRef reference, boolean pinned) {
            forgetFocus();
            if (reference == null) {
                return;
            }
            var pins = new HashSet<>(desired.pinned());
            if (pinned) {
                pins.add(reference);
            } else {
                pins.remove(reference);
            }
            updateState(
                    desired.ordered(), workspace.liveDocumentState().active(), List.copyOf(pins));
        }

        void closedDocument(String id, CodeDocumentRef reference) {
            lastClose.put(id, ++sequence);
            if (active != null) {
                // A later explicit open must have fresh bytes if this read resolves to the closed
                // ID.
                active.canCoalesce = false;
            }
            forgetFocus();
            if (reference != null) {
                discardReference(reference);
            }
            trimClosedDocuments();
        }

        void deletedFile(String path, String sourceId) {
            var solutionIds = new HashSet<>(workspace.solutionSourceIds(path));
            java.util.function.Predicate<CodeDocumentRef> removed =
                    reference ->
                            reference != null
                                    && switch (reference.kind()) {
                                        case FILE -> path.equals(reference.value());
                                        case SOLUTION -> solutionIds.contains(reference.value());
                                        case INSTALLED, GENERATED -> false;
                                    };
            waiting.keySet().removeIf(request -> removed.test(referenceFor(request)));
            if (active != null && removed.test(active.reference)) {
                active.cancelled.set(true);
            }
            workspace.retireDeletedFile(path, sourceId);
            closedDocument(sourceId, null);
            updateState(
                    desired.ordered().stream().filter(removed.negate()).toList(),
                    workspace.liveDocumentState().active());
        }

        private void discardReference(CodeDocumentRef reference) {
            var ordered = new ArrayList<>(desired.ordered());
            if (ordered.remove(reference)) {
                updateState(ordered, workspace.liveDocumentState().active());
            }
        }

        void cancel() {
            if (active != null) {
                active.cancelled.set(true);
            }
            waiting.clear();
            restoreCursor = savedOrder.size();
            restoreFailed = false;
            lastClose.clear();
            forgetFocus();
            if (!view.isClosed()) {
                workspace.setRestoringDocumentBindings(false);
            }
        }

        private boolean live() {
            return !closed
                    && !closing
                    && project == owner
                    && activeCodeWorkspace == workspace
                    && !view.isClosed()
                    && !workspace.isDisabled();
        }

        private void updateState(List<CodeDocumentRef> ordered, CodeDocumentRef selected) {
            updateState(ordered, selected, desired.pinned());
        }

        private void updateState(
                List<CodeDocumentRef> ordered,
                CodeDocumentRef selected,
                List<CodeDocumentRef> pinned) {
            if (!live()) {
                return;
            }
            var next = new CodeDocumentsState(ordered, selected, pinned);
            if (!desired.equals(next)) {
                desired = next;
                var state = owner.projectLocalStudioState();
                owner.replaceProjectLocalStudioState(state.withCodeDocumentsState(next));
                codeStateSave.playFromStart();
            }
        }

        private void startNext() {
            if (active != null || !live() || recoveryLoading || workspaceEditApplying) {
                return;
            }
            final var navigation = navigationWaiting;
            navigationWaiting = null;
            if (navigation != null && navigation.navigation.current().getAsBoolean()) {
                start(navigation);
                return;
            }
            if (navigation != null && !navigation.abandoned())
                navigation.navigation.complete().accept(DefinitionStatus.STALE);
            var next = waiting.pollFirstEntry();
            if (next != null) {
                start(new Read(next.getKey(), next.getValue()));
                return;
            }
            if (!restoreStarted) {
                return;
            }
            final var installed = new HashSet<>(workspace.liveDocumentState().ordered());
            while (restoreCursor < savedOrder.size()) {
                var reference = savedOrder.get(restoreCursor++);
                if (reference.kind() != CodeDocumentRef.Kind.GENERATED
                        && desired.ordered().contains(reference)
                        && !installed.contains(reference)) {
                    start(new Read(requestFor(reference), RESTORE_INTENT));
                    return;
                }
            }
            if (restoreFailed && restoreMaySelect && code.isSelected()) {
                workspace.showDocumentRestoreFailure();
            }
            restoreFailed = false;
            workspace.setRestoringDocumentBindings(false);
            if (recoveryInstalling) {
                workspace.finishDocumentRecoveryRestore(restoredLayout, restoreMaySelect);
                recoveryInstalling = false;
                workspace.setDocumentRecoveryRestoring(false);
                scheduleRecovery();
                finishRecoveryLoading();
            }
        }

        private record Loaded(
                CodeWorkspace.PreparedSource source,
                ProjectDocuments.Prepared binding,
                ProjectSourceReader.Issue issue) {}

        private void start(Read job) {
            active = job;
            var recovered = recoveredSources.get(job.reference);
            background(
                    () -> {
                        if (job.abandoned()) {
                            throw new CancellationException();
                        }
                        var prepared = reader.readPrepared(job.request, job::abandoned);
                        if (job.abandoned()) {
                            throw new CancellationException();
                        }
                        if (prepared != null
                                && prepared.result()
                                        instanceof ProjectSourceReader.Snapshot source) {
                            var admission =
                                    recovered != null && recovered.editor() != null
                                                    || documents == null
                                            ? null
                                            : documents.prepare(
                                                    job.request, source, job::abandoned);
                            var binding =
                                    admission instanceof ProjectDocuments.Prepared preparedBinding
                                            ? preparedBinding
                                            : null;
                            if (job.navigation != null
                                    && admission instanceof ProjectDocuments.Problem
                                    && !source.equals(reader.read(job.request, job::abandoned))) {
                                return new Loaded(null, null, ProjectSourceReader.Issue.CHANGED);
                            }
                            try {
                                return new Loaded(
                                        CodeWorkspace.prepareSource(source, prepared.initial()),
                                        binding,
                                        null);
                            } catch (RuntimeException failure) {
                                if (binding != null) binding.close();
                                throw failure;
                            }
                        }
                        var issue =
                                prepared != null
                                                && prepared.result()
                                                        instanceof
                                                        ProjectSourceReader.Problem problem
                                        ? problem.issue()
                                        : ProjectSourceReader.Issue.READ_FAILED;
                        return new Loaded(null, null, issue);
                    },
                    (result, failure) -> complete(job, result));
        }

        private void complete(Read job, Loaded result) {
            complete(job, result, false);
        }

        private void complete(Read job, Loaded result, boolean validated) {
            if (active != job) {
                releaseAdmission(result);
                return;
            }
            if (workspaceEditApplying) {
                deferredRead = () -> complete(job, result);
                return;
            }
            if (!validated
                    && live()
                    && !job.abandoned()
                    && job.request instanceof ProjectSourceReader.InstalledSource installed
                    && result != null
                    && result.source() != null
                    && result.source().snapshot().revision().isPresent()) {
                var revision = result.source().snapshot().revision().orElseThrow();
                if (!reader.publishCurrentInstalled(
                        installed, revision, () -> complete(job, result, true))) {
                    releaseAdmission(result);
                    if (job.navigation != null) {
                        active = null;
                        if (!job.abandoned())
                            job.navigation.complete().accept(DefinitionStatus.STALE);
                        startNext();
                    } else start(job);
                }
                return;
            }
            try {
                active = null;
                if (live() && !job.abandoned()) {
                    boolean show = job.intent == focusIntent && code.isSelected();
                    if (job.navigation != null) {
                        if (show && job.navigation.current().getAsBoolean()) {
                            completeDefinition(job, result);
                        } else job.navigation.complete().accept(DefinitionStatus.STALE);
                        trimClosedDocuments();
                        startNext();
                        return;
                    }
                    if (result != null && result.source() != null) {
                        if (show) {
                            workspace.clearDocumentOpening();
                        }
                        var prepared = result.source();
                        if (job.intent > lastClose.getOrDefault(prepared.snapshot().id(), 0L)) {
                            if (result.binding() != null) workspace.cancelDefinitionOpening();
                            if (!install(job, prepared, result.binding(), show)) {
                                if (show) workspace.showDocumentOpenBusy();
                                else if (job.intent == RESTORE_INTENT) restoreFailed = true;
                            }
                        } else if (job.reference != null) {
                            discardReference(job.reference);
                        }
                    } else if (installRecoveredFallback(job)) {
                        if (show) workspace.clearDocumentOpening();
                    } else if (show) {
                        var issue =
                                result == null
                                        ? ProjectSourceReader.Issue.READ_FAILED
                                        : result.issue();
                        workspace.showDocumentOpenFailure(issue);
                    } else if (job.intent == RESTORE_INTENT) {
                        restoreFailed = true;
                    }
                }
                trimClosedDocuments();
                startNext();
            } finally {
                releaseAdmission(result);
            }
        }

        private void releaseAdmission(Loaded result) {
            if (result == null || result.binding() == null) return;
            background(
                    () -> {
                        result.binding().close();
                        return null;
                    },
                    (ignored, failure) -> {});
        }

        private boolean installRecoveredFallback(Read job) {
            var recovered = recoveredSources.get(job.reference);
            if (recovered == null || recovered.editor() == null) return false;
            workspace.installRecoveredDocument(recovered.tab(), recovered.editor());
            recoveredSources.remove(job.reference);
            return true;
        }

        private void completeDefinition(Read job, Loaded result) {
            final var navigation = job.navigation;
            if (result == null || result.source() == null) {
                final var issue = result == null ? null : result.issue();
                navigation
                        .complete()
                        .accept(
                                issue == ProjectSourceReader.Issue.CHANGED
                                                || issue == ProjectSourceReader.Issue.NOT_ADMITTED
                                        ? DefinitionStatus.STALE
                                        : DefinitionStatus.UNAVAILABLE);
                return;
            }
            final var source = result.source().snapshot();
            if (job.intent <= lastClose.getOrDefault(source.id(), 0L)
                    || !navigation.accepts().test(source)) {
                navigation.complete().accept(DefinitionStatus.STALE);
                return;
            }
            workspace.clearDocumentOpening();
            var installed = install(job, result.source(), result.binding(), false);
            navigation
                    .complete()
                    .accept(installed ? DefinitionStatus.FOUND : DefinitionStatus.UNAVAILABLE);
        }

        private boolean install(
                Read job,
                CodeWorkspace.PreparedSource prepared,
                ProjectDocuments.Prepared binding,
                boolean show) {
            var source = prepared.snapshot();
            var reference = job.reference;
            var preferredOrder = new ArrayList<>(desired.ordered());
            if (reference != null && !preferredOrder.contains(reference)) {
                preferredOrder.add(reference);
            }
            CodeDocumentRef retained;
            var recovered = recoveredSources.get(reference);
            try {
                retained =
                        workspace.installSourceDocument(
                                prepared,
                                reference,
                                preferredOrder,
                                reference != null && desired.pinned().contains(reference),
                                job.request,
                                recovered != null && recovered.editor() != null
                                        ? recovered::editor
                                        : binding == null ? null : () -> documents.open(binding));
                if (recovered != null) {
                    if (recovered.cleanHash() == null
                            || recovered.cleanHash().equals(source.format().sha256())) {
                        workspace.restoreDocumentView(source.id(), recovered.tab());
                    }
                    recoveredSources.remove(reference);
                }
            } catch (IllegalStateException unavailable) {
                if (controller != null
                        && controller.ownsExecution()
                        && source.origin() == ProjectSourceReader.Origin.PROJECT) {
                    retained =
                            workspace.installSourceDocument(
                                    prepared,
                                    reference,
                                    preferredOrder,
                                    reference != null && desired.pinned().contains(reference),
                                    job.request,
                                    null);
                } else {
                    return installRecoveredFallback(job);
                }
            }
            // Installation can reconcile a completed first save before its FX callback.
            // Use the resulting order and pins when merging this request's reference.
            var order = new ArrayList<>(desired.ordered());
            var pins = new ArrayList<>(desired.pinned());
            var selected = desired.active();
            if (reference != null && !order.contains(reference)) {
                order.add(reference);
            }
            boolean selectSaved =
                    job.intent == RESTORE_INTENT
                            && restoreMaySelect
                            && code.isSelected()
                            && reference != null
                            && reference.equals(selected);
            if (reference != null && !reference.equals(retained)) {
                int index = order.indexOf(reference);
                if (retained == null || order.contains(retained)) {
                    order.remove(index);
                } else {
                    order.set(index, retained);
                }
                if (reference.equals(selected)) {
                    selected = retained;
                }
                if (pins.remove(reference) && retained != null) {
                    pins.add(retained);
                }
            }
            if (show) {
                workspace.focusSourceDocument(source.id());
                selected = retained;
            } else if (selectSaved) {
                workspace.selectRestoredDocument(source.id());
            }
            updateState(order, selected, pins);
            return true;
        }

        private void trimClosedDocuments() {
            long oldest = active == null || active.cancelled.get() ? Long.MAX_VALUE : active.intent;
            if (navigationWaiting != null) {
                oldest = Math.min(oldest, navigationWaiting.intent);
            }
            if (restoreCursor < savedOrder.size()) {
                oldest = Math.min(oldest, RESTORE_INTENT);
            }
            for (long intent : waiting.values()) {
                oldest = Math.min(oldest, intent);
            }
            long firstOutstanding = oldest;
            lastClose.values().removeIf(closedAt -> closedAt < firstOutstanding);
        }

        private ProjectSourceReader.Request requestFor(CodeDocumentRef reference) {
            return switch (reference.kind()) {
                case FILE -> new ProjectSourceReader.FileEntry(reference.value());
                case SOLUTION -> new ProjectSourceReader.SolutionSource(reference.value());
                case INSTALLED -> new ProjectSourceReader.InstalledSource(reference.value());
                case GENERATED ->
                        throw new IllegalArgumentException("Generated source is execution-owned");
            };
        }

        private CodeDocumentRef referenceFor(ProjectSourceReader.Request request) {
            try {
                return switch (request) {
                    case ProjectSourceReader.FileEntry file ->
                            new CodeDocumentRef(CodeDocumentRef.Kind.FILE, file.relativePath());
                    case ProjectSourceReader.SolutionSource file ->
                            new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, file.sourceId());
                    case ProjectSourceReader.InstalledSource file ->
                            new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, file.sourceId());
                };
            } catch (IllegalArgumentException notPersistable) {
                return null;
            }
        }

        private record NavigationRead(
                BooleanSupplier current,
                BooleanSupplier cancelled,
                java.util.function.Predicate<ProjectSourceReader.Snapshot> accepts,
                Consumer<DefinitionStatus> complete) {}

        private final class Read {
            final ProjectSourceReader.Request request;
            final NavigationRead navigation;
            final CodeDocumentRef reference;
            final AtomicBoolean cancelled = new AtomicBoolean();
            boolean canCoalesce = true;
            long intent;

            Read(ProjectSourceReader.Request request, long intent) {
                this(request, intent, null);
            }

            Read(ProjectSourceReader.Request request, long intent, NavigationRead navigation) {
                this.request = request;
                this.navigation = navigation;
                this.canCoalesce = navigation == null;
                this.reference = referenceFor(request);
                this.intent = intent;
            }

            boolean abandoned() {
                return cancelled.get()
                        || navigation != null && navigation.cancelled().getAsBoolean();
            }
        }
    }

    private Runnable connectProjectFiles(
            AppearanceContext view, ProjectSession owner, Tab code, CodeWorkspace workspace) {
        class FileRequests {
            private AtomicBoolean active;
            private boolean loaded;

            void refresh() {
                if (active != null
                        || project != owner
                        || closing
                        || view.isClosed()
                        || !code.isSelected()
                        || !workspace.filesSelectedProperty().get()) {
                    return;
                }
                var cancelled = new AtomicBoolean();
                active = cancelled;
                workspace.showFilesLoading();
                background(
                        () -> {
                            var service = owner.files();
                            if (service.isEmpty()) {
                                return Optional.<List<ProjectFiles.Entry>>empty();
                            }
                            try {
                                return Optional.of(service.get().scan(cancelled::get));
                            } catch (IOException failure) {
                                throw new UncheckedIOException(failure);
                            }
                        },
                        (entries, failure) -> {
                            if (active != cancelled) {
                                return;
                            }
                            active = null;
                            if (project != owner || closing || view.isClosed()) {
                                return;
                            }
                            loaded = true;
                            if (failure != null) {
                                workspace.showFilesFailed();
                            } else if (entries.isPresent()) {
                                workspace.showFiles(entries.get());
                            } else {
                                workspace.showFilesUnavailable();
                            }
                        });
            }

            void loadFirstView() {
                if (!loaded) {
                    refresh();
                }
            }

            void cancel() {
                if (active != null) {
                    active.set(true);
                    active = null;
                    workspace.cancelFilesLoading();
                }
            }
        }

        var requests = new FileRequests();
        workspace.configureFiles(requests::refresh);
        ChangeListener<Boolean> becameVisible =
                (observable, before, after) -> {
                    if (after) {
                        requests.loadFirstView();
                    }
                };
        ChangeListener<Boolean> disabled =
                (observable, before, after) -> {
                    if (after) {
                        requests.cancel();
                    } else {
                        requests.loadFirstView();
                    }
                };
        code.selectedProperty().addListener(becameVisible);
        workspace.filesSelectedProperty().addListener(becameVisible);
        workspace.disabledProperty().addListener(disabled);
        view.onClose(() -> {
            code.selectedProperty().removeListener(becameVisible);
            workspace.filesSelectedProperty().removeListener(becameVisible);
            workspace.disabledProperty().removeListener(disabled);
            requests.cancel();
        });
        return () -> {
            requests.cancel();
            requests.loaded = false;
            requests.loadFirstView();
        };
    }

    private Runnable connectProjectSolution(
            AppearanceContext view, ProjectSession owner, Tab code, CodeWorkspace workspace) {
        final var service = owner.solution();
        if (service.isEmpty()) {
            return () -> {};
        }
        final var solution = service.orElseThrow();

        class SolutionRequests {
            private AtomicBoolean active;
            private boolean loaded;

            boolean visible() {
                return project == owner
                        && !closing
                        && !view.isClosed()
                        && !workspace.isDisabled()
                        && code.isSelected()
                        && workspace.solutionSelectedProperty().get();
            }

            void refresh() {
                if (!visible()) {
                    return;
                }
                cancel();
                final var cancelled = new AtomicBoolean();
                active = cancelled;
                workspace.showSolutionLoading();
                background(
                        () -> solution.scan(cancelled::get),
                        (snapshot, failure) -> {
                            if (active != cancelled) {
                                return;
                            }
                            active = null;
                            if (!visible()) {
                                workspace.cancelSolutionLoading();
                                return;
                            }
                            if (failure != null
                                    && ProjectOpening.unwrap(failure)
                                            instanceof java.util.concurrent.CancellationException) {
                                workspace.cancelSolutionLoading();
                                return;
                            }

                            loaded = true;
                            if (failure == null) {
                                workspace.showSolution(snapshot);
                            } else {
                                workspace.showSolutionFailed();
                            }
                        });
            }

            void syncVisibility() {
                if (!visible()) {
                    cancel();
                } else if (!loaded && active == null) {
                    refresh();
                }
            }

            void cancel() {
                if (active != null) {
                    active.set(true);
                    active = null;
                    workspace.cancelSolutionLoading();
                }
            }
        }

        final var requests = new SolutionRequests();
        workspace.configureSolution(requests::refresh);
        ChangeListener<Boolean> visibility =
                (observable, before, after) -> requests.syncVisibility();
        code.selectedProperty().addListener(visibility);
        workspace.solutionSelectedProperty().addListener(visibility);
        workspace.disabledProperty().addListener(visibility);
        view.onClose(() -> {
            code.selectedProperty().removeListener(visibility);
            workspace.solutionSelectedProperty().removeListener(visibility);
            workspace.disabledProperty().removeListener(visibility);
            requests.cancel();
        });
        requests.syncVisibility();
        return () -> {
            requests.loaded = false;
            requests.refresh();
        };
    }

    private void connectProjectBundledSources(
            AppearanceContext view, ProjectSession owner, Tab code, CodeWorkspace workspace) {
        final var reference = owner.projectReference();
        workspace.configureBundledSources(
                new ProjectBundledSources.Selection(
                        reference.languageId(), reference.stdlibVersion(), reference.target()));
        final var service = owner.bundledSources();
        if (service.isEmpty()) {
            return;
        }

        class BundledSourceRequest {
            private AtomicBoolean active;
            private boolean loaded;

            boolean visible() {
                return project == owner
                        && !closing
                        && !view.isClosed()
                        && !workspace.isDisabled()
                        && code.isSelected()
                        && workspace.dependenciesSelectedProperty().get();
            }

            void syncVisibility() {
                if (!visible()) {
                    cancel();
                    return;
                }
                if (active == null && !loaded) {
                    final var cancelled = new AtomicBoolean();
                    active = cancelled;
                    workspace.showBundledSourcesLoading();
                    background(
                            () -> service.orElseThrow().scan(cancelled::get),
                            (snapshot, failure) -> {
                                if (active != cancelled) {
                                    return;
                                }
                                active = null;
                                if (!visible()) {
                                    return;
                                }
                                if (failure != null) {
                                    workspace.showBundledSourcesUnavailable();
                                    return;
                                }
                                workspace.showBundledSources(snapshot);
                                loaded = true;
                            });
                }
            }

            void cancel() {
                if (active != null) {
                    active.set(true);
                    active = null;
                }
            }
        }

        final var request = new BundledSourceRequest();
        ChangeListener<Boolean> visibility =
                (observable, before, after) -> request.syncVisibility();
        code.selectedProperty().addListener(visibility);
        workspace.dependenciesSelectedProperty().addListener(visibility);
        workspace.disabledProperty().addListener(visibility);
        view.onClose(() -> {
            code.selectedProperty().removeListener(visibility);
            workspace.dependenciesSelectedProperty().removeListener(visibility);
            workspace.disabledProperty().removeListener(visibility);
            request.cancel();
        });
        request.syncVisibility();
    }

    private void play() {
        if (busy
                || closing
                || playConfirmationPending
                || agent != null && agent.busy()
                || controller != null && controller.ownsExecution()) return;
        if (activeCodeWorkspace == null) {
            startPlay();
            return;
        }
        var owner = project;
        playConfirmationPending = true;
        refresh();
        activeCodeWorkspace.confirmSaveBeforePlay(accepted -> {
            playConfirmationPending = false;
            if (accepted
                    && !closed
                    && project == owner
                    && !closing
                    && !projectCloseRequested
                    && !exitRequested) startPlay();
            else refresh();
        });
    }

    private void startPlay() {
        if (busy
                || closing
                || agent != null && agent.busy()
                || controller != null && controller.ownsExecution()) return;
        var original = localSetup;
        var ref = project.projectReference();
        boolean discard = ref.memcardSlots() != null && disposableSave;
        if (ref.memcardSlots() != null
                && !discard
                && (original.memcardPath() == null || original.memcardPath().isBlank())) {
            configurationNeeded(context.text("play.memcard.required"), false, true);
            return;
        }
        busy = true;
        refresh();
        notice.setText("");
        configurationAction.setVisible(false);
        configurationAction.setManaged(false);
        background(
                () ->
                        new ProjectLocalStudioSetup(
                                runtimeSettings.resolve(original.prometeuRuntimePath()),
                                original.editorIndentation(),
                                original.agentIntegration(),
                                original.memcardPath()),
                (effective, failure) -> {
                    busy = false;
                    if (failure != null) {
                        LOG.error("Failed to resolve runtime configuration", failure);
                        configurationNeeded(
                                context.text("feedback.errorLogged"),
                                original.prometeuRuntimePath() == null,
                                false);
                        refresh();
                        if (exitRequested || projectCloseRequested) requestCloseProject();
                        return;
                    }
                    if (closing || exitRequested || projectCloseRequested) {
                        requestCloseProject();
                        return;
                    }
                    safe(() -> {
                        if (controller != null) controller.close();
                        controller =
                                executions.create(
                                        ref,
                                        effective,
                                        project.executionSession(),
                                        new PlayOptions(
                                                discard,
                                                debug.isSelected(),
                                                project.projectLocalStudioState()
                                                        .codeEditorState()
                                                        .breakpoints()));
                        aiWorkspace.collapseForPlayback();
                        tabs.getSelectionModel().select(gameplay);
                        observe(controller.play().completion());
                        viewport.focusGame();
                        if (stage.isIconified()
                                || !Window.getWindows().stream()
                                        .anyMatch(w -> w.isFocused() && belongsToStudio(w)))
                            pauseForFocus();
                        refresh();
                    });
                });
    }

    private void observe(CompletionStage<?> operation) {
        ProjectSession originProject = project;
        ExecutionController originController = controller;
        long command = ++operationSequence;
        operation.whenComplete((v, f) ->
                Platform.runLater(() -> {
                    if (!closed
                            && project == originProject
                            && controller == originController
                            && command == operationSequence) {
                        if (f != null) error(f);
                        refresh();
                    }
                }));
    }

    private void pauseForFocus() {
        if (controller == null || project == null) return;
        if (viewport != null) viewport.neutralize();
        ExecutionState state = project.executionSession().snapshot().state();
        if (focusPauseArmed
                && (state == ExecutionState.PREPARING || state == ExecutionState.CONNECTING))
            return;
        if (state == ExecutionState.RUNNING
                || state == ExecutionState.PREPARING
                || state == ExecutionState.CONNECTING)
            safe(() -> {
                focusPauseArmed = true;
                observe(controller.pause().completion());
            });
    }

    private void refresh() {
        if (project == null || play == null || closed) return;
        var snapshot = project.executionSession().snapshot();
        var state = snapshot.state();
        boolean owned = controller != null && controller.ownsExecution();
        if (state != ExecutionState.PAUSED) lastAutomaticBreakpoint = null;
        else
            snapshot.breakpoints().stream()
                    .filter(b ->
                            b.status() == p.studio.api.execution.DebugBreakpointBinding.Status.HIT)
                    .findFirst()
                    .ifPresent(hit -> {
                        String identity = hit.runId() + ":" + hit.pc();
                        if (!identity.equals(lastAutomaticBreakpoint)) {
                            lastAutomaticBreakpoint = identity;
                            tabs.getTabs().stream()
                                    .filter(tab -> "code-tab".equals(tab.getId()))
                                    .findFirst()
                                    .ifPresent(tab -> tabs.getSelectionModel().select(tab));
                            if (activeCodeWorkspace != null)
                                activeCodeWorkspace.revealDebugInspection();
                        }
                    });
        if (activeCodeWorkspace != null) {
            activeCodeWorkspace.showBreakpointBindings(snapshot.breakpoints());
            activeCodeWorkspace.showCompiledDebugSources(snapshot.debugSources());
            activeCodeWorkspace.showDebugState(controller, state);
        }
        if (diagnostics != null) diagnostics.show(snapshot.diagnostics());
        play.setText(context.text(owned ? "play.stop" : "play.start"));
        play.setAccessibleText(play.getText());
        play.setDisable(
                busy
                        || closing
                        || playConfirmationPending
                        || agent != null && agent.busy()
                        || state == ExecutionState.STOPPING);
        debug.setDisable(
                busy
                        || closing
                        || playConfirmationPending
                        || owned
                        || agent != null && agent.busy());
        pause.setDisable(
                busy
                        || closing
                        || state != ExecutionState.RUNNING && state != ExecutionState.PAUSED);
        pause.setSelected(state == ExecutionState.PAUSED || state == ExecutionState.PAUSING);
        pause.setText(context.text(state == ExecutionState.PAUSED ? "play.resume" : "play.pause"));
        pause.setAccessibleText(pause.getText());
        if (closeProject != null) closeProject.setDisable(closing || busy || documentClosePending);
        if (activeCodeWorkspace != null) activeCodeWorkspace.setDisable(closing);
        if (projectSettings != null)
            projectSettings.setDisable(closing || busy || owned || agent != null && agent.busy());
        if (displayedState != state) {
            displayedState = state;
            stateLabel.setText(
                    viewContext.text("state." + state.name())
                            + (owned && disposableSave
                                    ? " · " + context.text("play.disposable.short")
                                    : ""));
            play.getTooltip().hide();
            pause.getTooltip().hide();
            if (state != ExecutionState.RUNNING && viewport != null) viewport.neutralize();
        }
    }

    private void requestExit() {
        exitRequested = true;
        exitPlatform = true;
        requestCloseProject();
    }

    public void requestCloseProject() {
        if (closed || closing || documentClosePending) return;
        projectCloseRequested = true;
        if (wizard != null) {
            wizard.requestClose()
                    .whenComplete((v, f) -> {
                        if (exitRequested) finishExit();
                    });
            return;
        }
        if (opening.busy()) {
            closing = true;
            (exitRequested ? opening.cancel() : opening.abort())
                    .whenComplete((v, f) ->
                            Platform.runLater(() -> {
                                closing = false;
                                projectCloseRequested = false;
                                hideLoading();
                                if (exitRequested) finishExit();
                                else showChooser();
                            }));
            return;
        }
        if (busy) {
            if (exitRequested) notice.setText(context.text("feedback.busy"));
            return;
        }
        if (project == null) {
            projectCloseRequested = false;
            if (exitRequested) finishExit();
            return;
        }
        if (activeDocumentRequests != null && activeDocumentRequests.awaitingRecovery()) {
            activeDocumentRequests.closeAfterRecovery = this::requestCloseProject;
            return;
        }
        if (activeBanks != null
                && activeBanks.deferCloseUntilGroupSync(success -> {
                    if (success) requestCloseProject();
                    else abandonProjectClose(null);
                })) {
            return;
        }
        if (activeData != null && !activeData.confirmLeave()) {
            abandonProjectClose(null);
            return;
        }
        if (activeBanks != null && !activeBanks.confirmDiscardForClose()) {
            abandonProjectClose(null);
            return;
        }
        prepareScenesForClose();
    }

    private void prepareScenesForClose() {
        documentClosePending = true;
        var documents = project.documents().orElse(null);
        if (documents == null) {
            documentClosePending = false;
            confirmCodeDocumentClose();
            return;
        }
        documents
                .hasUnsavedScenes()
                .whenCompleteAsync(
                        (dirty, failure) -> {
                            documentClosePending = false;
                            if (failure != null) {
                                abandonProjectClose(failure);
                            } else if (Boolean.TRUE.equals(dirty)) {
                                confirmSaveScenesForClose(documents);
                            } else {
                                prepareCleanScenesForClose();
                            }
                        },
                        Platform::runLater);
    }

    private void confirmSaveScenesForClose(ProjectDocuments documents) {
        var save =
                new ButtonType(
                        context.text("scene.close.unsaved.save"), ButtonBar.ButtonData.OK_DONE);
        var discard =
                new ButtonType(
                        context.text("scene.close.unsaved.discard"), ButtonBar.ButtonData.OTHER);
        var cancel =
                new ButtonType(context.text("settings.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", save, discard, cancel);
        dialog.initOwner(stage);
        dialog.setTitle(context.text("scene.close.unsaved.title"));
        dialog.setHeaderText(context.text("scene.close.unsaved.header"));
        dialog.getDialogPane().setId("scene-close-unsaved-dialog");
        dialog.getDialogPane().lookupButton(save).setId("scene-close-unsaved-save");
        dialog.getDialogPane().lookupButton(discard).setId("scene-close-unsaved-discard");
        dialog.getDialogPane().lookupButton(cancel).setId("scene-close-unsaved-cancel");
        var appearance = resources.child(context);
        appearance.attach(dialog.getDialogPane());
        dialog.setOnHidden(event -> {
            appearance.close();
            if (dialog.getResult() != save && dialog.getResult() != discard) {
                abandonProjectClose(null);
                return;
            }
            documentClosePending = true;
            (dialog.getResult() == save ? documents.saveScenes() : documents.discardSceneChanges())
                    .whenCompleteAsync(
                            (ignored, failure) -> {
                                documentClosePending = false;
                                if (failure != null)
                                    reviewSceneCloseFailure(
                                            failure.getCause() == null
                                                    ? failure
                                                    : failure.getCause());
                                else prepareScenesForClose();
                            },
                            Platform::runLater);
        });
        dialog.show();
    }

    private void prepareCleanScenesForClose() {
        documentClosePending = true;
        var sceneClose =
                project.documents()
                        .map(p.studio.api.session.ProjectDocuments::prepareSceneClose)
                        .orElseGet(() -> CompletableFuture.completedFuture(null));
        sceneClose.whenCompleteAsync(
                (ignored, failure) -> {
                    documentClosePending = false;
                    if (failure != null) {
                        reviewSceneCloseFailure(
                                failure.getCause() == null ? failure : failure.getCause());
                        return;
                    }
                    confirmCodeDocumentClose();
                },
                Platform::runLater);
    }

    private void reviewSceneCloseFailure(Throwable failure) {
        var documents = project.documents().orElse(null);
        if (documents == null) {
            abandonProjectClose(failure);
            return;
        }
        documentClosePending = true;
        documents
                .sceneConflicts()
                .whenCompleteAsync(
                        (conflicts, lookupFailure) -> {
                            documentClosePending = false;
                            if (lookupFailure != null || conflicts == null || conflicts.isEmpty()) {
                                abandonProjectClose(
                                        lookupFailure == null ? failure : lookupFailure);
                                return;
                            }
                            showSceneConflict(documents, conflicts.getFirst());
                        },
                        Platform::runLater);
    }

    private void showSceneConflict(
            ProjectDocuments documents, ProjectDocuments.SceneConflict conflict) {
        var keep =
                new ButtonType(
                        context.text("scene.close.conflict.keep"), ButtonBar.ButtonData.OTHER);
        var load =
                new ButtonType(
                        context.text("scene.close.conflict.load"), ButtonBar.ButtonData.OTHER);
        var cancel =
                new ButtonType(context.text("settings.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        var dialog = new Alert(Alert.AlertType.WARNING, "", keep, load, cancel);
        dialog.initOwner(stage);
        dialog.setTitle(context.text("scene.close.conflict.title"));
        dialog.setHeaderText(context.text("scene.close.conflict.header", conflict.name()));
        var local = new TextArea(sceneConflictPreview(conflict.localText()));
        var disk = new TextArea(sceneConflictPreview(conflict.externalText()));
        local.setEditable(false);
        disk.setEditable(false);
        var tabs =
                new TabPane(
                        new Tab(context.text("scene.close.conflict.local"), local),
                        new Tab(context.text("scene.close.conflict.disk"), disk));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.setPrefSize(680, 340);
        dialog.getDialogPane().setContent(tabs);
        dialog.getDialogPane().setId("scene-close-conflict-dialog");
        dialog.getDialogPane().lookupButton(keep).setId("scene-close-keep-local");
        dialog.getDialogPane().lookupButton(load).setId("scene-close-use-disk");
        var appearance = resources.child(context);
        appearance.attach(dialog.getDialogPane());
        ((Button) dialog.getDialogPane().lookupButton(keep)).setDefaultButton(false);
        ((Button) dialog.getDialogPane().lookupButton(load)).setDefaultButton(false);
        ((Button) dialog.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        documentClosePending = true;
        dialog.setOnHidden(event -> {
            appearance.close();
            documentClosePending = false;
            var decision = dialog.getResult();
            if (decision != keep && decision != load) {
                abandonProjectClose(null);
                return;
            }
            documentClosePending = true;
            documents
                    .resolveSceneConflict(
                            conflict,
                            decision == keep
                                    ? ProjectDocuments.SceneConflictChoice.KEEP_LOCAL
                                    : ProjectDocuments.SceneConflictChoice.LOAD_EXTERNAL)
                    .whenCompleteAsync(
                            (ignored, failure) -> {
                                documentClosePending = false;
                                if (failure != null) {
                                    abandonProjectClose(failure);
                                    return;
                                }
                                refreshSceneDocuments.run();
                                prepareScenesForClose();
                            },
                            Platform::runLater);
        });
        dialog.show();
    }

    private String sceneConflictPreview(String text) {
        if (text == null) return "";
        int limit = 65536;
        return text.length() <= limit
                ? text
                : text.substring(0, limit) + "\n" + context.text("scene.close.conflict.truncated");
    }

    private void confirmCodeDocumentClose() {
        if (activeCodeWorkspace == null) {
            closeProjectAfterDocuments();
            return;
        }
        documentClosePending = true;
        activeCodeWorkspace.confirmProjectDocumentClose(accepted -> {
            documentClosePending = false;
            if (accepted) {
                closeProjectAfterDocuments();
            } else {
                abandonProjectClose(null);
            }
        });
    }

    private void abandonProjectClose(Throwable failure) {
        closing = false;
        exitRequested = false;
        exitPlatform = false;
        projectCloseRequested = false;
        var attempt = exitAttempt;
        exitAttempt = null;
        if (attempt != null) {
            attempt.completeExceptionally(
                    failure == null
                            ? new CancellationException("Project close canceled")
                            : failure);
        }
        if (failure != null) {
            error(failure);
        }
        if (activeDocumentRequests != null) activeDocumentRequests.cancelRecoveryClose();
        if (project != null && activeCodeWorkspace != null && project.documents().isPresent()) {
            activeCodeWorkspace.updateDocumentManualAccess(
                    project.automation().snapshot().manualAllowed());
        }
        refresh();
    }

    private void closeProjectAfterDocuments() {
        if (settingsStage != null && settingsStage.isShowing()) settingsStage.close();
        var requests = activeDocumentRequests;
        if (requests != null) requests.prepareRecoveryClose();
        final String recoveryWarning = context.text("code.documents.recovery.degraded");
        closing = true;
        refresh();
        if (viewport != null) viewport.neutralize();
        CompletionStage<Void> stopping;
        try {
            stopping =
                    controller == null
                            ? CompletableFuture.completedFuture(null)
                            : controller.stopAsync();
        } catch (RuntimeException failure) {
            abandonProjectClose(failure);
            return;
        }
        var runtimeStopping = stopping;
        CompletionStage<Void> agentStopping =
                aiWorkspace == null
                        ? CompletableFuture.completedFuture(null)
                        : aiWorkspace.closeAgent();
        CompletableFuture.allOf(
                        runtimeStopping.toCompletableFuture(), agentStopping.toCompletableFuture())
                .whenComplete((v, f) ->
                        Platform.runLater(() -> {
                            if (f != null) {
                                abandonProjectClose(f);
                                return;
                            }
                            var oldProject = project;
                            var oldController = controller;
                            // ProjectSession.close persists the latest state on the same worker
                            // path.
                            if (codeStateSave != null) codeStateSave.stop();
                            if (projectGeometry != null) {
                                projectGeometry.close();
                                projectGeometry = null;
                            }
                            background(
                                    () -> {
                                        var recoveryIssue =
                                                requests == null
                                                        ? null
                                                        : requests.flushRecoveryClose();
                                        var closeIssue = closeOwned(oldProject, oldController);
                                        if (closeIssue != null) return closeIssue;
                                        return recoveryIssue == null
                                                ? null
                                                : new IllegalStateException(recoveryWarning);
                                    },
                                    (warning, failure) -> {
                                        if (failure != null) {
                                            abandonProjectClose(failure);
                                            return;
                                        }
                                        project = null;
                                        controller = null;
                                        agent = null;
                                        closing = false;
                                        projectCloseRequested = false;
                                        play = null;
                                        notice.setText("");
                                        activeBanks = null;
                                        activeData = null;
                                        clearDiagnostics();
                                        if (viewport != null) {
                                            viewport.close();
                                            viewport = null;
                                        }
                                        if (viewContext != null) {
                                            viewContext.close();
                                            viewContext = null;
                                        }
                                        shell.workspace().getChildren().clear();
                                        if (exitRequested) finishExit();
                                        else {
                                            showChooser();
                                            if (warning != null) error(warning);
                                        }
                                    });
                        }));
    }

    private void clearDiagnostics() {
        if (diagnostics != null) {
            diagnostics.show(List.of());
            diagnostics = null;
        }
    }

    private Throwable closeOwned(ProjectSession session, ExecutionController execution) {
        RuntimeException warning = null, failure = null;
        try {
            if (execution != null) execution.close();
        } catch (RuntimeException error) {
            failure = error;
        }
        try {
            session.close();
        } catch (RuntimeException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        if (failure != null) {
            if (warning != null) failure.addSuppressed(warning);
            throw failure;
        }
        return warning;
    }

    private void finishExit() {
        if (closed) return;
        if (projectGeometry != null) {
            projectGeometry.close();
            projectGeometry = null;
        }
        if (launcherGeometry != null) {
            launcherGeometry.close();
            launcherGeometry = null;
        }
        if (settingsStage != null && settingsStage.isShowing()) settingsStage.close();
        closed = true;
        lifecycle.stop();
        hideLoading();
        stage.hide();
        launcherStage.hide();
        var attempt = exitAttempt;
        exitAttempt = null;
        if (attempt != null) {
            shutdown.whenComplete((ignored, failure) -> {
                if (failure == null) {
                    attempt.complete(null);
                } else {
                    attempt.completeExceptionally(failure);
                }
            });
        }
        if (viewport != null) {
            viewport.close();
            viewport = null;
        }
        if (viewContext != null) viewContext.close();
        launcherContext.close();
        context.close();
        stage.setOnCloseRequest(null);
        launcherStage.setOnCloseRequest(null);
        // Preference persistence may flush pending IO; keep it off the FX thread too.
        try {
            CompletableFuture.runAsync(
                            () -> {
                                geometryWorker.shutdown();
                                try {
                                    if (!geometryWorker.awaitTermination(10, TimeUnit.SECONDS))
                                        throw new IllegalStateException(
                                                "Window state did not finish saving");
                                } catch (InterruptedException failure) {
                                    Thread.currentThread().interrupt();
                                    throw new CompletionException(failure);
                                }
                                resources.close();
                                if (geometryFailure.get() != null)
                                    throw new CompletionException(geometryFailure.get());
                            },
                            executor)
                    .whenComplete((v, f) ->
                            Platform.runLater(() -> {
                                if (f == null) shutdown.complete(null);
                                else shutdown.completeExceptionally(f);
                                if (exitPlatform) Platform.exit();
                            }));
        } catch (RuntimeException failure) {
            shutdown.completeExceptionally(failure);
            if (exitPlatform) Platform.exit();
        }
    }

    public PlaybackViewport viewport() {
        return viewport;
    }

    public ProjectSession projectSession() {
        return opening.busy() ? null : project;
    }

    public Stage launcherStage() {
        return launcherStage;
    }

    public CompletionStage<Void> closeAsync() {
        if (closed) {
            return shutdown;
        }
        if (exitAttempt != null) {
            return exitAttempt;
        }
        var attempt = new CompletableFuture<Void>();
        exitAttempt = attempt;
        exitRequested = true;
        requestCloseProject();
        return attempt;
    }

    @Override
    public void close() {
        closeAsync();
    }
}
