package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.ProjectLocalStudioState.PrefabViewEntry;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** A static authoring view of one prefab source, independent of the Scene composition. */
final class PrefabView extends BorderPane {
    private final SceneViewCanvas canvas = new SceneViewCanvas();
    private final ToolBar toolbar = new ToolBar();
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final AppearanceContext context;
    private CompletableFuture<Void> saving = CompletableFuture.completedFuture(null);
    private String id;
    private GameObject root;
    private List<SceneViewGeometry.Sprite> sprites = List.of();
    private Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> ancestors = Map.of();
    private List<SceneViewGeometry.Key> selection = List.of();
    private Consumer<List<SceneViewGeometry.Key>> selectionChanged = ignored -> {};
    private Consumer<List<AuthoringIssue>> diagnostics = ignored -> {};
    private Runnable rowsChanged = () -> {};
    private boolean framing;
    private javafx.beans.value.ChangeListener<Number> frameListener;

    PrefabView(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report) {
        this.context = context;
        this.project = project;
        this.worker = worker;
        this.report = report;
        setId("prefab-view");
        var undo = new Button();
        undo.setId("prefab-view-undo");
        StudioIconButton.configure(undo, CodeIcon.UNDO, context, "sceneView.undo");
        var redo = new Button();
        redo.setId("prefab-view-redo");
        StudioIconButton.configure(redo, CodeIcon.REDO, context, "sceneView.redo");
        toolbar.setId("prefab-view-toolbar");
        toolbar.getItems().addAll(undo, redo);
        setTop(toolbar);
        setCenter(canvas);
        undo.setOnAction(e -> history.accept(false));
        redo.setOnAction(e -> history.accept(true));
        canvas.setEditable(true);
        canvas.onSelection(value -> {
            selection = List.copyOf(value);
            selectionChanged.accept(value);
        });
        canvas.onViewport(viewport -> {
            if (id != null && !framing) {
                var old = entry();
                save(
                        new PrefabViewEntry(
                                id,
                                viewport.zoom(),
                                viewport.centerX(),
                                viewport.centerY(),
                                true,
                                old.hiddenObjects()));
            }
        });
        context.observe(() ->
                canvas.setSelectionColor(
                        javafx.scene.paint.Color.web(context.settings().sceneSelectionColor())));
        context.onClose(this::clearFrameListener);
    }

    void addAuthoringControls(javafx.scene.control.ToggleButton toggle, Button refresh) {
        toolbar.getItems().addAll(toggle, refresh);
    }

    private Consumer<Boolean> history = ignored -> {};

    void onHistory(Consumer<Boolean> action) {
        history = action;
    }

    void onSelection(Consumer<List<SceneViewGeometry.Key>> action) {
        selectionChanged = action;
    }

    void onMove(Consumer<SceneViewCanvas.Move> action) {
        canvas.onMove(action);
    }

    void onRowsChanged(Runnable action) {
        rowsChanged = action;
    }

    void onDiagnostics(Consumer<List<AuthoringIssue>> action) {
        diagnostics = action;
    }

    void clear() {
        clearFrameListener();
        id = null;
        root = null;
        sprites = List.of();
        ancestors = Map.of();
        selection = List.of();
        canvas.setSelection(List.of());
        canvas.setScene(null, Set.of(), 1, List.of());
    }

    void show(String prefabId, GameObject source, SceneViewSnapshot.PrefabProjection projection) {
        boolean changed = !prefabId.equals(id);
        id = prefabId;
        root = source;
        sprites = projection.sprites();
        var names = new HashMap<SceneViewGeometry.Key, String>();
        var positions = new HashMap<SceneViewGeometry.Key, long[]>();
        var parents = new HashMap<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>>();
        var cameras = new java.util.HashSet<SceneViewGeometry.Key>();
        SceneViewPanel.collectNames(id, root, 0, 0, names, positions, parents, Set.of());
        SceneViewPanel.collectCameras(id, root, cameras);
        ancestors = Map.copyOf(parents);
        canvas.setObjectNames(names);
        canvas.setWorldPositions(positions);
        canvas.setCameraObjects(cameras);
        canvas.setAncestors(ancestors);
        if (changed) {
            selection = List.of();
            var entry = entry();
            if (entry.framed()) {
                canvas.setViewport(
                        new SceneViewCanvas.Viewport(
                                entry.centerX(), entry.centerY(), entry.zoom()));
            } else {
                frameWhenReady(prefabId);
            }
        }
        paint();
        diagnostics.accept(projection.errors());
    }

    private void frameWhenReady(String prefabId) {
        Platform.runLater(() -> {
            if (!prefabId.equals(id) || entry().framed()) return;
            if (canvas.getWidth() < 100 || canvas.getHeight() < 100) {
                if (frameListener != null) return;
                frameListener =
                        (observable, before, after) -> {
                            if (!prefabId.equals(id) || context.isClosed()) {
                                clearFrameListener();
                            } else if (canvas.getWidth() >= 100 && canvas.getHeight() >= 100) {
                                clearFrameListener();
                                frameWhenReady(prefabId);
                            }
                        };
                canvas.widthProperty().addListener(frameListener);
                canvas.heightProperty().addListener(frameListener);
                return;
            }
            double left, top, right, bottom;
            if (sprites.isEmpty()) {
                left = root.transform().x();
                top = root.transform().y();
                right = left + 1;
                bottom = top + 1;
            } else {
                left = sprites.stream().mapToLong(SceneViewGeometry.Sprite::x).min().orElse(0);
                top = sprites.stream().mapToLong(SceneViewGeometry.Sprite::y).min().orElse(0);
                right = sprites.stream().mapToLong(s -> (long) s.x() + s.width()).max().orElse(1);
                bottom = sprites.stream().mapToLong(s -> (long) s.y() + s.height()).max().orElse(1);
            }
            double width = Math.max(1, canvas.getWidth() - 100),
                    height = Math.max(1, canvas.getHeight() - 80);
            double zoom =
                    Math.clamp(
                            Math.min(
                                    width / Math.max(1, right - left),
                                    height / Math.max(1, bottom - top)),
                            .05,
                            8);
            double x = (left + right) / 2, y = (top + bottom) / 2;
            framing = true;
            canvas.setViewport(new SceneViewCanvas.Viewport(x, y, zoom));
            framing = false;
            var old = entry();
            save(new PrefabViewEntry(id, zoom, x, y, true, old.hiddenObjects()));
        });
    }

    private void clearFrameListener() {
        if (frameListener == null) return;
        canvas.widthProperty().removeListener(frameListener);
        canvas.heightProperty().removeListener(frameListener);
        frameListener = null;
    }

    void select(List<SceneViewGeometry.Key> selected) {
        selection = selected.stream().filter(this::effectivelyVisible).toList();
        canvas.setSelection(selection);
    }

    boolean locallyVisible(String objectId) {
        return id == null || !entry().hiddenObjects().contains(objectId);
    }

    boolean effectivelyVisible(SceneViewGeometry.Key key) {
        return locallyVisible(key.object())
                && ancestors.getOrDefault(key, Set.of()).stream()
                        .allMatch(parent -> locallyVisible(parent.object()));
    }

    void toggleVisible(String objectId) {
        if (id == null) return;
        var old = entry();
        var hidden = new ArrayList<>(old.hiddenObjects());
        if (!hidden.remove(objectId)) hidden.add(objectId);
        save(
                new PrefabViewEntry(
                        id, old.zoom(), old.centerX(), old.centerY(), old.framed(), hidden));
        var retained = selection.stream().filter(this::effectivelyVisible).toList();
        if (!retained.equals(selection)) {
            selection = retained;
            canvas.setSelection(retained);
            selectionChanged.accept(retained);
        }
        paint();
        rowsChanged.run();
    }

    private void paint() {
        if (id == null) return;
        canvas.setScene(
                id,
                Set.of(id),
                1,
                sprites.stream().filter(s -> effectivelyVisible(s.key())).toList());
    }

    private PrefabViewEntry entry() {
        return project.projectLocalStudioState().sceneViewState().prefabViews().stream()
                .filter(value -> value.id().equals(id))
                .findFirst()
                .orElse(new PrefabViewEntry(id, 1, 0, 0, false, List.of()));
    }

    void forget(String prefabId) {
        var current = project.projectLocalStudioState();
        var scene = current.sceneViewState();
        var views =
                scene.prefabViews().stream().filter(entry -> !entry.id().equals(prefabId)).toList();
        if (views.size() == scene.prefabViews().size()) return;
        project.replaceProjectLocalStudioState(
                current.withSceneViewState(scene.withPrefabViews(views)));
        saveLocalState();
    }

    private void save(PrefabViewEntry value) {
        var current = project.projectLocalStudioState();
        var view = current.sceneViewState();
        var entries = new ArrayList<>(view.prefabViews());
        entries.removeIf(entry -> entry.id().equals(value.id()));
        entries.add(value);
        project.replaceProjectLocalStudioState(
                current.withSceneViewState(view.withPrefabViews(entries)));
        saveLocalState();
    }

    private void saveLocalState() {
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
