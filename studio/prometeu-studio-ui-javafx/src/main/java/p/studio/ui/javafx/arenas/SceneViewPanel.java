package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import p.studio.api.project.ProjectLocalStudioState.SceneViewEntry;
import p.studio.api.project.ProjectLocalStudioState.SceneViewState;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Hosts the world view and its project-local presentation state. */
final class SceneViewPanel extends BorderPane {
    private final AppearanceContext context;
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final SceneViewCanvas canvas = new SceneViewCanvas();
    private final Label empty = new Label();
    private final ToolBar toolbar = new ToolBar();
    private SceneViewSnapshot snapshot = new SceneViewSnapshot(List.of(), List.of(), List.of());
    private SceneViewState state;
    private CompletableFuture<Void> saving = CompletableFuture.completedFuture(null);
    private List<SceneViewGeometry.Key> selection = List.of();
    private int revision;
    private java.util.Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> ancestors =
            java.util.Map.of();
    private Runnable rowsChanged = () -> {};
    private Consumer<List<SceneViewGeometry.Key>> selectionChanged = ignored -> {};
    private Consumer<Boolean> history = ignored -> {};
    private Consumer<SceneViewSnapshot> diagnostics = ignored -> {};
    private Runnable diagnosticsUpdating = () -> {};
    private Runnable diagnosticsUnavailable = () -> {};

    SceneViewPanel(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report) {
        this.context = context;
        this.project = project;
        this.worker = worker;
        this.report = report;
        state = project.projectLocalStudioState().sceneViewState();
        setId("scene-view");
        var objects = new ToggleButton();
        objects.setId("scene-view-objects");
        context.bindText(objects, "sceneView.objects");
        objects.setSelected(true);
        objects.setDisable(true);
        var opacity = new Slider(0, 1, state.inactiveOpacity());
        opacity.setId("scene-view-inactive-opacity");
        opacity.setPrefWidth(100);
        var opacityLabel = new Label();
        context.bindText(opacityLabel, "sceneView.inactiveOpacity");
        opacityLabel.setId("scene-view-opacity-label");
        var opacityTip = new javafx.scene.control.Tooltip();
        opacityTip
                .textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s -> context.text("sceneView.inactiveOpacityHint")));
        opacity.setTooltip(opacityTip);
        opacity.accessibleTextProperty().bind(opacityTip.textProperty());
        opacity.valueProperty()
                .addListener((observable, before, value) ->
                        update(
                                new SceneViewState(
                                        state.activeScene(),
                                        state.scenes(),
                                        state.zoom(),
                                        state.centerX(),
                                        state.centerY(),
                                        value.doubleValue())));
        var undo = new javafx.scene.control.Button();
        undo.setId("scene-view-undo");
        StudioIconButton.configure(undo, CodeIcon.UNDO, context, "sceneView.undo");
        undo.setOnAction(event -> history.accept(false));
        var redo = new javafx.scene.control.Button();
        redo.setId("scene-view-redo");
        StudioIconButton.configure(redo, CodeIcon.REDO, context, "sceneView.redo");
        redo.setOnAction(event -> history.accept(true));
        var spacer = new Region();
        spacer.setMinWidth(0);
        spacer.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(spacer, Priority.ALWAYS);
        toolbar.setId("scene-view-toolbar");
        toolbar.getItems().addAll(undo, redo, spacer, objects, opacityLabel, opacity);
        setTop(toolbar);
        empty.setMouseTransparent(true);
        empty.getStyleClass().add("scene-view-empty");
        javafx.scene.layout.StackPane.setAlignment(empty, javafx.geometry.Pos.BOTTOM_LEFT);
        javafx.scene.layout.StackPane.setMargin(empty, new javafx.geometry.Insets(0, 0, 10, 40));
        setCenter(new javafx.scene.layout.StackPane(canvas, empty));
        context.observe(() -> {
            canvas.setSelectionColor(
                    javafx.scene.paint.Color.web(context.settings().sceneSelectionColor()));
            paint();
        });
        canvas.setViewport(
                new SceneViewCanvas.Viewport(state.centerX(), state.centerY(), state.zoom()));
        canvas.onViewport(viewport ->
                update(
                        new SceneViewState(
                                state.activeScene(),
                                state.scenes(),
                                viewport.zoom(),
                                viewport.centerX(),
                                viewport.centerY(),
                                state.inactiveOpacity())));
        context.onClose(() -> revision++);
    }

    void addAuthoringControls(ToggleButton toggle, javafx.scene.control.Button refresh) {
        toolbar.getItems().addAll(2, List.of(toggle, refresh));
    }

    void onRowsChanged(Runnable listener) {
        rowsChanged = listener;
    }

    void onSelection(Consumer<List<SceneViewGeometry.Key>> listener) {
        selectionChanged = listener;
        canvas.onSelection(value -> {
            selection = List.copyOf(value);
            listener.accept(value);
        });
    }

    void onMove(Consumer<SceneViewCanvas.Move> listener) {
        canvas.onMove(listener);
        canvas.setEditable(true);
    }

    void onHistory(Consumer<Boolean> listener) {
        history = listener;
    }

    void onDiagnostics(
            Consumer<SceneViewSnapshot> listener, Runnable updating, Runnable unavailable) {
        diagnostics = listener;
        diagnosticsUpdating = updating;
        diagnosticsUnavailable = unavailable;
    }

    void select(List<SceneViewGeometry.Key> selected) {
        selection = selected.stream().filter(this::isObjectEffectivelyVisible).toList();
        canvas.setSelection(selection);
    }

    String activeScene() {
        return state.activeScene();
    }

    void reload() {
        int requested = ++revision;
        diagnosticsUpdating.run();
        CompletableFuture.supplyAsync(() -> SceneViewSnapshot.load(project), worker)
                .whenCompleteAsync(
                        (loaded, failure) -> {
                            if (context.isClosed() || requested != revision) return;
                            if (failure != null) {
                                diagnosticsUnavailable.run();
                                report.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                                return;
                            }
                            snapshot = loaded;
                            var namesByObject =
                                    new java.util.HashMap<SceneViewGeometry.Key, String>();
                            var positions = new java.util.HashMap<SceneViewGeometry.Key, long[]>();
                            var cameras = new java.util.HashSet<SceneViewGeometry.Key>();
                            var ancestors =
                                    new java.util.HashMap<
                                            SceneViewGeometry.Key, Set<SceneViewGeometry.Key>>();
                            for (var scene : loaded.scenes())
                                if (scene.composition() != null)
                                    for (var root : scene.composition().arena().gameObjects()) {
                                        collectNames(
                                                scene.document().name(),
                                                root,
                                                0,
                                                0,
                                                namesByObject,
                                                positions,
                                                ancestors,
                                                Set.of());
                                        collectCameras(scene.document().name(), root, cameras);
                                    }
                            this.ancestors = java.util.Map.copyOf(ancestors);
                            canvas.setObjectNames(namesByObject);
                            canvas.setWorldPositions(positions);
                            canvas.setCameraObjects(cameras);
                            canvas.setAncestors(ancestors);
                            var names =
                                    loaded.scenes().stream()
                                            .map(scene -> scene.document().name())
                                            .toList();
                            String active =
                                    names.contains(state.activeScene())
                                            ? state.activeScene()
                                            : names.stream().findFirst().orElse(null);
                            var entries = new ArrayList<SceneViewEntry>();
                            for (String name : names) {
                                var old = entry(name);
                                entries.add(
                                        new SceneViewEntry(
                                                name,
                                                old.visible() && old.objectsVisible(),
                                                true,
                                                name.equals(active) ? false : old.locked(),
                                                old.hiddenObjects()));
                            }
                            var reconciled =
                                    new SceneViewState(
                                            active,
                                            entries,
                                            state.zoom(),
                                            state.centerX(),
                                            state.centerY(),
                                            state.inactiveOpacity());
                            if (!reconciled.equals(state)) update(reconciled);
                            else {
                                paint();
                                rowsChanged.run();
                            }
                            diagnostics.accept(loaded);
                            loaded.failures().values().forEach(report);
                        },
                        Platform::runLater);
    }

    boolean isActive(String name) {
        return name.equals(state.activeScene());
    }

    boolean isVisible(String name) {
        return entry(name).visible();
    }

    boolean isLocked(String name) {
        return entry(name).locked();
    }

    void activate(String name) {
        if (!isActive(name)) clearSelection();
        var entries =
                changed(
                        name,
                        old ->
                                new SceneViewEntry(
                                        name,
                                        old.visible(),
                                        old.objectsVisible(),
                                        false,
                                        old.hiddenObjects()));
        update(
                new SceneViewState(
                        name,
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
    }

    void toggleVisible(String name) {
        if (isActive(name) && isVisible(name)) clearSelection();
        var entries =
                changed(
                        name,
                        old ->
                                new SceneViewEntry(
                                        name,
                                        !old.visible(),
                                        old.objectsVisible(),
                                        old.locked(),
                                        old.hiddenObjects()));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
    }

    boolean isObjectVisible(String scene, String id) {
        return !entry(scene).hiddenObjects().contains(id);
    }

    boolean isObjectEffectivelyVisible(SceneViewGeometry.Key key) {
        if (!isObjectVisible(key.scene(), key.object())) return false;
        return ancestors.getOrDefault(key, Set.of()).stream()
                .allMatch(parent -> isObjectVisible(parent.scene(), parent.object()));
    }

    void toggleObjectVisible(String scene, String id) {
        var hidden = new ArrayList<>(entry(scene).hiddenObjects());
        if (!hidden.remove(id)) {
            hidden.add(id);
        }
        var entries =
                changed(
                        scene,
                        old ->
                                new SceneViewEntry(
                                        scene, old.visible(), true, old.locked(), hidden));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
        var retained = selection.stream().filter(this::isObjectEffectivelyVisible).toList();
        if (!retained.equals(selection)) {
            selection = retained;
            canvas.setSelection(retained);
            selectionChanged.accept(retained);
        }
    }

    void toggleLocked(String name) {
        if (isActive(name)) return;
        var entries =
                changed(
                        name,
                        old ->
                                new SceneViewEntry(
                                        name,
                                        old.visible(),
                                        old.objectsVisible(),
                                        !old.locked(),
                                        old.hiddenObjects()));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
    }

    private SceneViewEntry entry(String name) {
        return state.scenes().stream()
                .filter(entry -> entry.name().equals(name))
                .findFirst()
                .orElse(new SceneViewEntry(name, true, true, false));
    }

    private List<SceneViewEntry> changed(
            String name, java.util.function.UnaryOperator<SceneViewEntry> change) {
        var list = new ArrayList<>(state.scenes());
        list.removeIf(entry -> entry.name().equals(name));
        list.add(change.apply(entry(name)));
        return list;
    }

    private void update(SceneViewState next) {
        next =
                next.withPrefabViews(
                                project.projectLocalStudioState().sceneViewState().prefabViews())
                        .withAuthoringLogs(
                                project.projectLocalStudioState().sceneViewState().sceneLog(),
                                project.projectLocalStudioState().sceneViewState().prefabLog());
        state = next;
        project.replaceProjectLocalStudioState(
                project.projectLocalStudioState().withSceneViewState(next));
        saving =
                saving.handle((unused, previousFailure) -> null)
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
        paint();
        rowsChanged.run();
    }

    private void clearSelection() {
        selection = List.of();
        canvas.setSelection(List.of());
        selectionChanged.accept(List.of());
    }

    private void paint() {
        Set<String> visible =
                state.scenes().stream()
                        .filter(entry -> entry.visible() && entry.objectsVisible())
                        .map(SceneViewEntry::name)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        var sprites =
                snapshot.sprites().stream()
                        .filter(sprite -> isObjectEffectivelyVisible(sprite.key()))
                        .toList();
        canvas.setScene(state.activeScene(), visible, state.inactiveOpacity(), sprites);
        String key = null;
        if (state.activeScene() == null) key = "sceneView.noScenes";
        else if (sprites.stream().noneMatch(sprite -> visible.contains(sprite.key().scene())))
            key = isVisible(state.activeScene()) ? "sceneView.noSprites" : "sceneView.activeHidden";
        empty.setText(key == null ? "" : context.text(key));
        empty.setVisible(key != null);
    }

    static void collectNames(
            String scene,
            p.studio.api.project.EditorScene.GameObject object,
            long parentX,
            long parentY,
            java.util.Map<SceneViewGeometry.Key, String> result,
            java.util.Map<SceneViewGeometry.Key, long[]> positions,
            java.util.Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> ancestors,
            Set<SceneViewGeometry.Key> parents) {
        var key = new SceneViewGeometry.Key(scene, object.id());
        long x = parentX + object.transform().x(), y = parentY + object.transform().y();
        result.put(key, object.name());
        positions.put(key, new long[] {x, y});
        ancestors.put(key, parents);
        var next = new java.util.HashSet<>(parents);
        next.add(key);
        for (var child : object.children())
            collectNames(scene, child, x, y, result, positions, ancestors, Set.copyOf(next));
    }

    static void collectCameras(
            String scene,
            p.studio.api.project.EditorScene.GameObject object,
            Set<SceneViewGeometry.Key> result) {
        if (object.behaviours().contains("Camera2D"))
            result.add(new SceneViewGeometry.Key(scene, object.id()));
        for (var child : object.children()) collectCameras(scene, child, result);
    }
}
