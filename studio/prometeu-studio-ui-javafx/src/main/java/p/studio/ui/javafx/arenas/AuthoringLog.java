package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import p.studio.api.project.ProjectLocalStudioState.AuthoringLogLayout;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Current authoring problems, independent of Play's event log. */
final class AuthoringLog extends BorderPane {
    private final AppearanceContext context;
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final boolean prefab;
    private final SplitPane split = new SplitPane();
    private final ListView<AuthoringIssue> list = new ListView<>();
    private final Label status = new Label();
    private final VBox panel = new VBox(status, list);
    private final Map<String, List<AuthoringIssue>> problems = new LinkedHashMap<>();
    private Consumer<AuthoringIssue> navigate = ignored -> {};
    private Consumer<AuthoringIssue> openSource = ignored -> {};
    private Runnable refresh = () -> {};
    private CompletableFuture<Void> saving = CompletableFuture.completedFuture(null);
    private AuthoringLogLayout layout;
    private boolean restoring;
    private String prefabName;
    private String statusKey = "authoring.empty";

    AuthoringLog(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report,
            boolean prefab,
            Node view) {
        this.context = context;
        this.project = project;
        this.worker = worker;
        this.report = report;
        this.prefab = prefab;
        setId(prefab ? "prefab-authoring-dock" : "scene-authoring-dock");
        var state = project.projectLocalStudioState().sceneViewState();
        layout = prefab ? state.prefabLog() : state.sceneLog();
        split.setOrientation(Orientation.VERTICAL);
        split.getStyleClass().add("studio-workspace-split");
        split.getItems().add(view);
        list.setId(prefab ? "prefab-authoring-problems" : "scene-authoring-problems");
        VBox.setVgrow(list, javafx.scene.layout.Priority.ALWAYS);
        status.setId(prefab ? "prefab-authoring-status" : "scene-authoring-status");
        list.setCellFactory(ignored ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(AuthoringIssue issue, boolean empty) {
                        super.updateItem(issue, empty);
                        if (empty || issue == null) {
                            setText(null);
                            return;
                        }
                        var location =
                                (prefab && prefabName != null ? prefabName : issue.context())
                                        + (issue.objectName() == null
                                                ? ""
                                                : " → " + issue.objectName());
                        var field =
                                issue.behaviour() == null || issue.behaviour().isEmpty()
                                        ? ""
                                        : " → "
                                                + issue.behaviour()
                                                + (issue.field() == null || issue.field().isEmpty()
                                                        ? ""
                                                        : "." + issue.field());
                        var origin =
                                "override".equals(issue.origin())
                                        ? context.text("authoring.originOverride")
                                        : "source".equals(issue.origin())
                                                ? context.text("authoring.originSource")
                                                : "";
                        setText(
                                location
                                        + field
                                        + origin
                                        + ": "
                                        + context.text("authoring." + issue.code())
                                        + (issue.detail() == null || issue.detail().isBlank()
                                                ? ""
                                                : " — " + issue.detail()));
                        setWrapText(true);
                    }
                });
        list.setOnMouseClicked(event -> {
            if (event.getClickCount() == 1 && list.getSelectionModel().getSelectedItem() != null)
                navigate.accept(list.getSelectionModel().getSelectedItem());
        });
        var source = new MenuItem();
        source.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(settings -> context.text("authoring.openSource")));
        source.setOnAction(event -> {
            var issue = list.getSelectionModel().getSelectedItem();
            if (issue != null) openSource.accept(issue);
        });
        var menu = new ContextMenu(source);
        menu.setOnShowing(event -> {
            var issue = list.getSelectionModel().getSelectedItem();
            source.setDisable(
                    issue == null || issue.prefab() == null || !"source".equals(issue.origin()));
        });
        list.setContextMenu(menu);
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER
                    && list.getSelectionModel().getSelectedItem() != null) {
                navigate.accept(list.getSelectionModel().getSelectedItem());
                event.consume();
            }
        });
        var toggle = new ToggleButton();
        toggle.setId(prefab ? "prefab-authoring-toggle" : "scene-authoring-toggle");
        StudioIconButton.configure(toggle, CodeIcon.LOGS, context, "authoring.toggle");
        toggle.setSelected(layout.visible());
        var reload = new Button();
        reload.setId(prefab ? "prefab-authoring-refresh" : "scene-authoring-refresh");
        StudioIconButton.configure(reload, CodeIcon.REFRESH_CIRCLE, context, "authoring.refresh");
        reload.setOnAction(event -> refresh.run());
        if (view instanceof SceneViewPanel scene) scene.addAuthoringControls(toggle, reload);
        else if (view instanceof PrefabView prefabView)
            prefabView.addAuthoringControls(toggle, reload);
        else setTop(new ToolBar(toggle, reload));
        setCenter(split);
        toggle.selectedProperty()
                .addListener((o, before, visible) -> {
                    if (!visible && split.getItems().contains(panel)) {
                        if (!split.getDividers().isEmpty())
                            layout = new AuthoringLogLayout(false, split.getDividerPositions()[0]);
                        split.getItems().remove(panel);
                    } else if (visible && !split.getItems().contains(panel)) {
                        layout = new AuthoringLogLayout(true, layout.divider());
                        split.getItems().add(panel);
                        restoring = true;
                        split.setDividerPositions(layout.divider());
                        restoring = false;
                    }
                    save();
                });
        if (layout.visible()) {
            split.getItems().add(panel);
            split.setDividerPositions(layout.divider());
        }
        split.addEventFilter(
                javafx.scene.input.MouseEvent.MOUSE_RELEASED,
                event -> {
                    if (restoring
                            || !split.getItems().contains(panel)
                            || split.getDividers().isEmpty()) return;
                    double divider = split.getDividerPositions()[0];
                    if (Math.abs(divider - layout.divider()) > .001) {
                        layout = new AuthoringLogLayout(true, divider);
                        save();
                    }
                });
        context.observe(() -> {
            list.refresh();
            status.setText(context.text(statusKey));
        });
        setStatus("authoring.empty");
    }

    void onNavigate(Consumer<AuthoringIssue> action) {
        navigate = action;
    }

    void onOpenSource(Consumer<AuthoringIssue> action) {
        openSource = action;
    }

    void setPrefabName(String name) {
        prefabName = name;
        list.refresh();
    }

    void onRefresh(Runnable action) {
        refresh = action;
    }

    private void setStatus(String key) {
        statusKey = key;
        status.setText(context.text(key));
    }

    void updating() {
        setStatus("authoring.updating");
    }

    void unavailable() {
        setStatus("authoring.unavailable");
    }

    void draft() {
        setStatus("authoring.pendingDraft");
    }

    void clear() {
        problems.clear();
        render(false);
    }

    void setPrefab(List<AuthoringIssue> issues) {
        problems.clear();
        if (!issues.isEmpty()) problems.put(issues.getFirst().context(), List.copyOf(issues));
        render(false);
    }

    void setScenes(SceneViewSnapshot snapshot) {
        var contexts = new java.util.HashSet<String>();
        snapshot.scenes().forEach(scene -> contexts.add(scene.document().name()));
        snapshot.errors().forEach(issue -> contexts.add(issue.context()));
        problems.keySet().removeIf(key -> !contexts.contains(key));
        for (var key : contexts) {
            if (snapshot.failures().containsKey(key)) continue;
            problems.put(
                    key,
                    snapshot.errors().stream()
                            .filter(issue -> issue.context().equals(key))
                            .toList());
        }
        render(!snapshot.failures().isEmpty());
    }

    private void render(boolean failed) {
        var all = new LinkedHashMap<String, AuthoringIssue>();
        problems.values()
                .forEach(items -> items.forEach(item -> all.putIfAbsent(item.key(), item)));
        list.getItems().setAll(new ArrayList<>(all.values()));
        setStatus(
                failed
                        ? "authoring.unavailable"
                        : all.isEmpty() ? "authoring.empty" : "authoring.active");
    }

    private void save() {
        var current = project.projectLocalStudioState();
        var scene = current.sceneViewState();
        var next =
                prefab
                        ? scene.withAuthoringLogs(scene.sceneLog(), layout)
                        : scene.withAuthoringLogs(layout, scene.prefabLog());
        project.replaceProjectLocalStudioState(current.withSceneViewState(next));
        saving =
                saving.handle((unused, failure) -> null)
                        .thenRunAsync(project::saveProjectLocalStudioState, worker)
                        .whenCompleteAsync(
                                (unused, failure) -> {
                                    if (failure != null && !context.isClosed())
                                        report.accept(
                                                failure.getCause() == null
                                                        ? failure
                                                        : failure.getCause());
                                },
                                Platform::runLater);
    }
}
