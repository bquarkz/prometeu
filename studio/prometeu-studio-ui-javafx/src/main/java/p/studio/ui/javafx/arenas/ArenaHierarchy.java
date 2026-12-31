package p.studio.ui.javafx.arenas;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.PseudoClass;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.*;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.Placement;
import p.studio.api.project.GameObjectDocument.InterruptedChange;
import p.studio.api.project.ScenePlayComposition;
import p.studio.api.project.ScenePlayCompositions;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class ArenaHierarchy extends TreeView<String> {
    private static final PseudoClass ARENA_ROW = PseudoClass.getPseudoClass("arena-row");
    private static final PseudoClass UNLOADED = PseudoClass.getPseudoClass("unloaded");
    private static final PseudoClass LOADED = PseudoClass.getPseudoClass("loaded");
    private final AppearanceContext context;
    private final Supplier<AppearanceContext> dialogContext;
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final GameObjectInspector inspector;
    private final SimpleBooleanProperty writing = new SimpleBooleanProperty();
    private volatile CompletableFuture<Void> pendingWrite = CompletableFuture.completedFuture(null);
    private final SimpleBooleanProperty blockingWriting = new SimpleBooleanProperty();
    private final SimpleBooleanProperty listing = new SimpleBooleanProperty();

    javafx.beans.value.ObservableBooleanValue writingProperty() {
        return blockingWriting;
    }

    java.util.concurrent.CompletionStage<Void> pendingWrite() {
        return pendingWrite;
    }

    private final SimpleBooleanProperty sceneLocked = new SimpleBooleanProperty();
    private SceneViewPanel sceneView;
    private boolean syncingViewSelection;
    private List<SceneViewGeometry.Key> pendingViewSelection = List.of();
    private AuthoringIssue pendingDiagnostic;
    private Runnable diagnosticBlocked = () -> {};
    private boolean discovered;
    private ObjectItem dragged;
    private ArenaItem draggedArena;
    private ScenePlayComposition composition = new ScenePlayComposition(List.of());
    private List<EditorScene> catalog = List.of();
    private final Map<String, Boolean> modes = new HashMap<>();

    private boolean initial(ArenaItem row) {
        return composition.scenes().stream()
                .filter(ScenePlayComposition.Row::loaded)
                .findFirst()
                .map(first -> first.name().equals(row.file.name()))
                .orElse(false);
    }

    private void inspect(ArenaItem row) {
        inspector.showArena(
                row.file.name(),
                modes.getOrDefault(row.file.name(), true),
                initial(row),
                value ->
                        write(
                                () -> {
                                    row.file.setAutoEnter(value);
                                    return value;
                                },
                                saved -> {
                                    modes.put(row.file.name(), saved);
                                    if (selected() == row) inspect(row);
                                    refresh();
                                }));
    }

    private void persist(ScenePlayComposition next, String focus) {
        write(
                () -> {
                    project.saveScenePlay(next);
                    return next;
                },
                saved -> render(saved, focus));
    }

    private void setArenaLoaded(ArenaItem row, boolean loaded) {
        if (!loaded && sceneView != null && sceneView.isActive(row.file.name())) return;
        var name = row.file.name();
        persist(composition.change(name, loaded), name);
    }

    private void render(ScenePlayComposition next, String focus) {
        composition = next;
        var rows = getRoot().getChildren();
        var previous = new HashMap<String, ArenaItem>();
        for (var item : rows) if (item instanceof ArenaItem row) previous.put(row.file.name(), row);
        var ordered = new ArrayList<TreeItem<String>>();
        for (var entry : next.scenes()) {
            var file =
                    catalog.stream()
                            .filter(a -> a.name().equals(entry.name()))
                            .findFirst()
                            .orElseThrow();
            var row = previous.get(entry.name());
            boolean opening = row != null && !row.loaded && entry.loaded();
            boolean closing = row != null && row.loaded && !entry.loaded();
            if (row == null) row = new ArenaItem(file);
            if (closing) row.history.clear();
            row.loaded = entry.loaded();
            if (!row.loaded) {
                row.revision++;
                row.requested = false;
                row.setExpanded(false);
                row.getChildren().clear();
            } else if (!row.requested && row.getChildren().isEmpty())
                row.getChildren().add(message("arenas.loading"));
            if (opening) row.setExpanded(true);
            ordered.add(row);
        }
        getSelectionModel().clearSelection();
        rows.setAll(ordered);
        for (var item : ordered)
            if (item instanceof ArenaItem arena && arena.loaded) arena.loadIfNeeded();
        if (rows.isEmpty()) rows.add(message("arenas.none"));
        if (focus != null)
            rows.stream()
                    .filter(r -> focus.equals(r.getValue()))
                    .findFirst()
                    .ifPresent(row -> {
                        select(row);
                        inspect((ArenaItem) row);
                    });
        refresh();
        if (sceneView != null) sceneView.reload();
    }

    void sceneView(SceneViewPanel view) {
        this.sceneView = view;
    }

    void sceneViewChanged() {
        var selectedOwner = owner(selected());
        sceneLocked.set(
                selectedOwner != null
                        && sceneView != null
                        && sceneView.isLocked(selectedOwner.file.name()));
        refresh();
    }

    void selectFromSceneView(List<SceneViewGeometry.Key> selection) {
        if (sceneView == null || selection.isEmpty()) {
            getSelectionModel().clearSelection();
            return;
        }
        var scene = selection.getFirst().scene();
        var row =
                getRoot().getChildren().stream()
                        .filter(item ->
                                item instanceof ArenaItem arena && arena.file.name().equals(scene))
                        .map(item -> (ArenaItem) item)
                        .findFirst()
                        .orElse(null);
        if (row == null) return;
        var items =
                selection.stream()
                        .map(key -> findObjectRow(row, key.object()))
                        .filter(Objects::nonNull)
                        .toList();
        if (items.size() != selection.size()) {
            pendingViewSelection = List.copyOf(selection);
            row.loadIfNeeded();
            return;
        }
        pendingViewSelection = List.of();
        syncingViewSelection = true;
        try {
            getSelectionModel().clearSelection();
            for (var item : items) {
                for (var parent = item.getParent(); parent != null; parent = parent.getParent())
                    parent.setExpanded(true);
                getSelectionModel().select(item);
            }
        } finally {
            syncingViewSelection = false;
        }
    }

    void selectDiagnostic(AuthoringIssue issue) {
        pendingDiagnostic = null;
        var row =
                getRoot().getChildren().stream()
                        .filter(item ->
                                item instanceof ArenaItem arena
                                        && arena.file.name().equals(issue.context()))
                        .map(item -> (ArenaItem) item)
                        .findFirst()
                        .orElse(null);
        if (row == null) {
            if (sceneView != null) sceneView.reload();
            return;
        }
        if (issue.objectId() == null) {
            select(row);
            return;
        }
        for (var candidate : row.tileBranch.getChildren()) {
            if (candidate instanceof TilemapItem tile
                    && tile.map.id().toString().equals(issue.objectId())) {
                row.setExpanded(true);
                row.tileBranch.setExpanded(true);
                select(tile);
                return;
            }
        }
        var item = findObjectRow(row, issue.objectId());
        if (item == null) {
            if (row.loaded && !row.getChildren().contains(row.branch)) {
                pendingDiagnostic = issue;
                row.loadIfNeeded();
            } else {
                select(row);
                if (sceneView != null) sceneView.reload();
            }
            return;
        }
        for (var parent = item.getParent(); parent != null; parent = parent.getParent())
            parent.setExpanded(true);
        getSelectionModel().clearSelection();
        getSelectionModel().select(item);
        scrollTo(getRow(item));
    }

    void onDiagnosticBlocked(Runnable action) {
        diagnosticBlocked = action;
    }

    private static ObjectItem findObjectRow(TreeItem<String> parent, String id) {
        for (var child : parent.getChildren()) {
            if (child instanceof ObjectItem item && item.object.id().equals(id)) return item;
            var found = findObjectRow(child, id);
            if (found != null) return found;
        }
        return null;
    }

    void moveFromSceneView(SceneViewCanvas.Move move) {
        try {
            var action = prepareMove(move);
            try {
                sceneView.acknowledgeMove(move);
            } catch (RuntimeException failure) {
                action.cancel().run();
                throw failure;
            }
            action.commit().run();
        } catch (RuntimeException failure) {
            report.accept(failure);
            if (sceneView != null) sceneView.reload();
        }
    }

    SceneViewCanvas.PreparedMove prepareMove(SceneViewCanvas.Move move) {
        if (sceneView == null || move.objects().isEmpty())
            throw new SceneViewCanvas.SceneEditRejected("Selection is unavailable");
        var name = sceneView.activeScene();
        if (name == null
                || sceneView.isLocked(name)
                || move.objects().stream().anyMatch(key -> !key.scene().equals(name)))
            throw new SceneViewCanvas.SceneEditRejected("Scene is unavailable");
        var row =
                getRoot().getChildren().stream()
                        .filter(item ->
                                item instanceof ArenaItem arena && arena.file.name().equals(name))
                        .map(item -> (ArenaItem) item)
                        .findFirst()
                        .orElseThrow(() ->
                                new SceneViewCanvas.SceneEditRejected("Scene is unavailable"));
        var selectedIds =
                move.objects().stream()
                        .map(SceneViewGeometry.Key::object)
                        .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        var before = row.projectedObjects;
        if (before == null)
            before =
                    row.branch.getChildren().stream()
                            .filter(ObjectItem.class::isInstance)
                            .map(ObjectItem.class::cast)
                            .map(item -> item.object)
                            .toList();
        var changes = new ArrayList<p.studio.api.project.GameObjectDocument.PositionChange>();
        var found = new HashSet<String>();
        for (var root : before)
            collectMoveChanges(root, selectedIds, false, List.of(), move, changes, found);
        if (!found.equals(selectedIds))
            throw new SceneViewCanvas.SceneEditRejected("Selection is unavailable");
        var requested = List.copyOf(changes);
        var positions = new HashMap<String, EditorScene.Transform>();
        requested.forEach(change -> positions.put(change.previous().id(), change.position()));
        var previous = before;
        var projected = before.stream().map(object -> projectPositions(object, positions)).toList();
        row.projectedObjects = projected;
        try {
            projected.forEach(object -> updateMovedObjects(row, object));
        } catch (RuntimeException failure) {
            row.projectedObjects = previous;
            try {
                previous.forEach(object -> updateMovedObjects(row, object));
            } catch (RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        return new SceneViewCanvas.PreparedMove(
                () -> applyMove(row, move, selectedIds, requested),
                () -> {
                    if (row.projectedObjects == projected) {
                        row.projectedObjects = previous;
                        previous.forEach(object -> updateMovedObjects(row, object));
                    }
                });
    }

    private void applyMove(
            ArenaItem row,
            SceneViewCanvas.Move move,
            Set<String> selectedIds,
            List<p.studio.api.project.GameObjectDocument.PositionChange> requested) {
        applyCanvasEdit(
                () -> {
                    if (!requested.isEmpty())
                        row.history.execute(() -> row.file.movePositions(requested));
                },
                () -> {
                    var observed =
                            new ArrayList<p.studio.api.project.GameObjectDocument.PositionChange>();
                    var found = new HashSet<String>();
                    for (var root : row.file.composition().arena().gameObjects())
                        collectMoveChanges(
                                root, selectedIds, false, List.of(), move, observed, found);
                    return found.equals(selectedIds) && observed.equals(requested);
                },
                failure ->
                        failure instanceof InterruptedChange interrupted
                                && row.file.isPositionTransition(interrupted.change(), requested)
                                && row.file.isCurrentRevision(interrupted.change().after()),
                failure ->
                        failure instanceof InterruptedChange interrupted
                                && row.file.isPositionTransition(interrupted.change(), requested)
                                && row.history.confirmApplied(interrupted.change()));
    }

    private static GameObject projectPositions(
            GameObject object, Map<String, EditorScene.Transform> positions) {
        var position = positions.get(object.id());
        var inheritance = object.positionInheritance();
        if (position != null
                && inheritance != null
                && object.prefab() != null
                && !object.prefab().root())
            inheritance = new EditorScene.PositionInheritance(inheritance.source(), true);
        var children =
                object.children().stream()
                        .map(child -> projectPositions(child, positions))
                        .toList();
        return new GameObject(
                object.id(),
                object.name(),
                position == null ? object.transform() : position,
                object.behaviours(),
                children,
                object.properties(),
                object.prefab(),
                object.declaredBehaviours(),
                object.instanceBehaviours(),
                object.references(),
                object.vectors(),
                object.issues(),
                inheritance);
    }

    private static void collectMoveChanges(
            GameObject object,
            Set<String> selected,
            boolean parentSelected,
            List<p.studio.api.project.GameObjectDocument.PositionAncestor> ancestors,
            SceneViewCanvas.Move move,
            List<p.studio.api.project.GameObjectDocument.PositionChange> changes,
            Set<String> found) {
        boolean selectedHere = selected.contains(object.id());
        if (selectedHere) {
            found.add(object.id());
            if (!parentSelected)
                changes.add(
                        new p.studio.api.project.GameObjectDocument.PositionChange(
                                object,
                                new EditorScene.Transform(
                                        Math.addExact(object.transform().x(), move.dx()),
                                        Math.addExact(object.transform().y(), move.dy())),
                                false,
                                ancestors));
        }
        var path = new ArrayList<>(ancestors);
        path.add(new p.studio.api.project.GameObjectDocument.PositionAncestor(object));
        for (var child : object.children())
            collectMoveChanges(
                    child, selected, parentSelected || selectedHere, path, move, changes, found);
    }

    private void updateMovedObjects(ArenaItem arena, GameObject object) {
        var item = findObjectRow(arena, object.id());
        if (item != null) {
            item.object = object;
            if (selected() == item) inspector.updateObjectPosition(object);
        }
        for (var child : object.children()) updateMovedObjects(arena, child);
    }

    ArenaHierarchy(
            AppearanceContext context,
            Supplier<AppearanceContext> dialogContext,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report,
            GameObjectInspector inspector,
            Consumer<EditorScene.PrefabLink> openPrefab) {
        super(new TreeItem<>());
        this.context = context;
        this.dialogContext = dialogContext;
        this.project = project;
        this.worker = worker;
        this.report = report;
        this.inspector = inspector;
        writing.addListener((observable, before, active) -> {
            if (active) pendingWrite = new CompletableFuture<>();
            else {
                pendingWrite.complete(null);
                Platform.runLater(this::refreshPendingSources);
            }
        });
        setId("arena-hierarchy");
        getStyleClass().add("arena-object-tree");
        setShowRoot(false);
        setMinSize(0, 0);
        getRoot().setExpanded(true);
        setCellFactory(tree -> new HierarchyCell());
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        getSelectionModel()
                .getSelectedItems()
                .addListener(
                        (javafx.collections.ListChangeListener<TreeItem<String>>)
                                change -> {
                                    if (syncingViewSelection || sceneView == null) return;
                                    var selected =
                                            getSelectionModel().getSelectedItems().stream()
                                                    .filter(ObjectItem.class::isInstance)
                                                    .map(ObjectItem.class::cast)
                                                    .filter(item ->
                                                            owner(item) != null
                                                                    && sceneView.isActive(
                                                                            owner(item)
                                                                                    .file
                                                                                    .name()))
                                                    .map(item ->
                                                            new SceneViewGeometry.Key(
                                                                    owner(item).file.name(),
                                                                    item.object.id()))
                                                    .toList();
                                    sceneView.select(selected);
                                });
        getSelectionModel()
                .selectedItemProperty()
                .addListener((obs, previous, selected) -> {
                    if (previous != selected) pendingDiagnostic = null;
                    var selectedOwner = owner(selected);
                    var previousOwner = owner(previous);
                    if (previous != selected
                            && previousOwner != null
                            && previousOwner.sourceRefreshPending) {
                        previousOwner.sourceRefreshPending = false;
                        Platform.runLater(this::refreshInstances);
                    }
                    if (!syncingViewSelection
                            && selected instanceof ObjectItem
                            && selectedOwner != null) {
                        syncingViewSelection = true;
                        try {
                            var unwanted =
                                    getSelectionModel().getSelectedItems().stream()
                                            .filter(item ->
                                                    !(item instanceof ObjectItem)
                                                            || owner(item) != selectedOwner)
                                            .toList();
                            for (var item : unwanted)
                                getSelectionModel().clearSelection(getRow(item));
                        } finally {
                            syncingViewSelection = false;
                        }
                    }
                    sceneLocked.set(
                            selectedOwner != null
                                    && sceneView != null
                                    && (sceneView.isLocked(selectedOwner.file.name())
                                            || selected instanceof TilemapItem
                                                    && (!sceneView.isActive(
                                                                    selectedOwner.file.name())
                                                            || !sceneView.isVisible(
                                                                    selectedOwner.file.name()))));
                    if (sceneView != null && !(selected instanceof TilemapItem))
                        sceneView.selectTilemap(null, null, false, null);
                    if (selected instanceof ObjectItem item) {
                        var parent =
                                item.getParent() instanceof ObjectItem object
                                        ? object.object.id()
                                        : null;
                        var arena = owner(item);
                        inspector.show(
                                item.object,
                                arena.getValue(),
                                parent,
                                arena.file,
                                arena.branch.getChildren().stream()
                                        .map(child -> ((ObjectItem) child).object)
                                        .toList(),
                                arena.behaviours,
                                operation ->
                                        recordedChange(
                                                arena, item.object.id(), List.of(), operation));
                    } else if (selected instanceof TilemapItem item) {
                        var arena = owner(item);
                        if (sceneView != null)
                            sceneView.selectTilemap(
                                    arena.file.name(),
                                    item.map,
                                    sceneView.isActive(arena.file.name())
                                            && sceneView.isVisible(arena.file.name())
                                            && sceneView.isTilemapsVisible(arena.file.name())
                                            && sceneView.isTilemapVisible(
                                                    arena.file.name(), item.map.id().toString())
                                            && !sceneView.isLocked(arena.file.name()),
                                    changed -> {
                                        if (!arena.maps.contains(item.map))
                                            throw new SceneViewCanvas.SceneEditRejected(
                                                    "Tilemap changed since the edit");
                                        var expected = List.copyOf(arena.maps);
                                        var next =
                                                expected.stream()
                                                        .map(map ->
                                                                map.id().equals(changed.id())
                                                                        ? changed
                                                                        : map)
                                                        .toList();
                                        recordTilePainting(arena, item, expected, next);
                                    });
                        var usedLayers = new HashSet<>(arena.reservedLayers);
                        arena.maps.stream()
                                .filter(map -> !map.id().equals(item.map.id()))
                                .forEach(map -> usedLayers.add(map.layer()));
                        inspector.showTilemap(
                                item.map,
                                usedLayers,
                                changed -> {
                                    if (!arena.maps.contains(item.map)) {
                                        report.accept(
                                                new IllegalStateException(
                                                        "Tilemap changed since the edit"));
                                        if (sceneView != null) sceneView.reload();
                                        return;
                                    }
                                    var expected = List.copyOf(arena.maps);
                                    var next =
                                            expected.stream()
                                                    .map(map ->
                                                            map.id().equals(changed.id())
                                                                    ? changed
                                                                    : map)
                                                    .toList();
                                    recordedChange(
                                            arena,
                                            item.map.id().toString(),
                                            List.of(),
                                            () -> arena.file.replaceTilemaps(expected, next));
                                });
                    } else if (selected instanceof UIItem item) {
                        var arena = owner(item);
                        inspector.showUI(
                                item.component,
                                arena.getValue(),
                                arena.uiBranch.getChildren().stream()
                                        .map(child -> ((UIItem) child).component)
                                        .toList(),
                                arena.branch.getChildren().stream()
                                        .map(child -> ((ObjectItem) child).object)
                                        .toList(),
                                arena.file::bankOptions,
                                arena.file::uiBehaviourCatalog,
                                type -> attachBehaviourUI(arena, item.component, type),
                                id -> removeBehaviourUI(arena, item.component, id),
                                (id, delta) -> moveBehaviourUI(arena, item.component, id, delta),
                                value -> saveEditedUI(arena, item.component, value));
                    } else {
                        inspector.clear();
                        if (selected instanceof ArenaItem arena) {
                            inspect(arena);
                            if (arena.loaded) arena.loadIfNeeded();
                        }
                    }
                });
        addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if ((event.getCode() == KeyCode.DELETE || event.getCode() == KeyCode.BACK_SPACE)
                            && !event.isAltDown()
                            && !event.isMetaDown()
                            && !event.isControlDown()
                            && !event.isShiftDown()) {
                        confirmDelete(selected());
                        event.consume();
                    }
                });
        disableProperty().bind(writing);
        inspector.disableProperty().bind(writing.or(sceneLocked));
        inspector.onOpenPrefab(() -> {
            if (selected() instanceof ObjectItem item && item.object.prefab() != null)
                openPrefab.accept(item.object.prefab());
        });
        context.observe(() -> {
            setAccessibleText(context.text("arenas.hierarchy"));
            refresh();
        });
    }

    MenuButton commands() {
        var menu = new MenuButton("", ArenaIcon.of("plus", context));
        menu.setId("arena-commands");
        menu.getStyleClass().add("arena-commands");
        var tooltip = new Tooltip();
        menu.setTooltip(tooltip);
        context.observe(() -> {
            var title = context.text("arenas.actions");
            menu.setAccessibleText(title);
            tooltip.setText(title);
        });
        menu.disableProperty().bind(writing.or(listing));
        menu.setOnShowing(event -> menu.getItems().setAll(actions()));
        menu.getItems().addAll(actions());
        return menu;
    }

    private List<MenuItem> actions() {
        var selected = selected();
        var arena = owner(selected);
        var actions = new ArrayList<MenuItem>();
        actions.add(
                action(
                        "newArena",
                        !listing.get(),
                        () ->
                                prompt(
                                        "newArena",
                                        name ->
                                                write(
                                                        () -> {
                                                            var file = project.createScene(name);
                                                            var next =
                                                                    composition.change(
                                                                            file.name(), true);
                                                            project.saveScenePlay(next);
                                                            return file;
                                                        },
                                                        file -> {
                                                            var files = new ArrayList<>(catalog);
                                                            files.add(file);
                                                            catalog = List.copyOf(files);
                                                            render(
                                                                    composition.change(
                                                                            file.name(), true),
                                                                    file.name());
                                                            if (selected() instanceof ArenaItem row)
                                                                row.setExpanded(true);
                                                        }))));
        var add =
                new Menu(context.text("arenas.addExisting"), ArenaIcon.of("addExisting", context));
        ArenaMenus.style(add, context);
        catalog.stream()
                .filter(file -> !composition.selection().containsKey(file.name()))
                .forEach(file -> {
                    var option = new MenuItem(file.name(), ArenaIcon.of("arena", context));
                    ArenaMenus.style(option, context);
                    option.setOnAction(
                            e -> persist(composition.change(file.name(), true), file.name()));
                    add.getItems().add(option);
                });
        add.setDisable(add.getItems().isEmpty());
        actions.add(add);
        if (arena != null
                && arena.loaded
                && (selected == arena.tileBranch || selected instanceof TilemapItem)) {
            var createMap =
                    action(
                            "newTilemap",
                            arena.maps.size() < 8
                                    && (sceneView == null || sceneView.isActive(arena.file.name())),
                            () -> createTilemap(arena));
            createMap.setGraphic(ArenaIcon.of("newObject", context));
            actions.add(createMap);
        }
        var parentId = selected instanceof ObjectItem object ? object.object.id() : null;
        if (arena != null
                && arena.loaded
                && (selected == arena.uiBranch || selected instanceof UIItem)) {
            actions.add(
                    action(
                            "newGameObjectUI",
                            true,
                            () ->
                                    editUI(
                                            arena,
                                            selected instanceof UIItem item ? item.component : null,
                                            null)));
        }
        if (selected instanceof UIItem item && arena != null) {
            actions.add(
                    action(
                            "deleteGameObjectUI",
                            true,
                            () ->
                                    confirmUIDelete(
                                            item.component.name(),
                                            () ->
                                                    saveUI(
                                                            arena,
                                                            removeUI(
                                                                    arena.ui,
                                                                    item.component.id())))));
            var siblings =
                    item.getParent() instanceof UIItem parent
                            ? parent.component.children()
                            : arena.ui;
            int index = siblings.indexOf(item.component);
            actions.add(action("moveUp", index > 0, () -> moveUI(arena, item, -1)));
            actions.add(
                    action("moveDown", index + 1 < siblings.size(), () -> moveUI(arena, item, 1)));
        }
        boolean localParent =
                (selected instanceof GameplayItem || selected instanceof ObjectItem)
                        && arena != null
                        && arena.loaded
                        && (!(selected instanceof ObjectItem item) || item.object.prefab() == null);
        actions.add(
                action(
                        "newObject",
                        localParent,
                        () ->
                                prompt(
                                        "newObject",
                                        name -> {
                                            String id = UUID.randomUUID().toString();
                                            change(
                                                    arena,
                                                    id,
                                                    () -> arena.file.add(parentId, id, name));
                                        })));
        if (selected instanceof ObjectItem item) {
            actions.add(
                    action(
                            "createPrefab",
                            canExtract(item.object),
                            () ->
                                    prompt(
                                            "createPrefab",
                                            item.object.name(),
                                            name ->
                                                    change(
                                                            arena,
                                                            item.object.id(),
                                                            () ->
                                                                    arena.file.createPrefab(
                                                                            item.object.id(),
                                                                            name)))));
        }
        actions.add(
                action(
                        "instantiatePrefab",
                        localParent,
                        () ->
                                read(
                                        arena.file::prefabs,
                                        options -> {
                                            if (selected() != selected) return;
                                            var dialog =
                                                    new ChoiceDialog<EditorScene.Prefab>(
                                                            options.isEmpty()
                                                                    ? null
                                                                    : options.getFirst(),
                                                            options);
                                            var child =
                                                    prepare(
                                                            dialog,
                                                            "instantiatePrefab",
                                                            "instantiate");
                                            dialog.getDialogPane()
                                                    .setId("instantiate-prefab-dialog");
                                            dialog.setContentText(
                                                    child.text(
                                                            options.isEmpty()
                                                                    ? "arenas.noPrefabs"
                                                                    : "arenas.prefab"));
                                            dialog.getDialogPane()
                                                    .lookupButton(ButtonType.OK)
                                                    .setDisable(options.isEmpty());
                                            dialog.setOnHidden(event -> {
                                                child.close();
                                                var prefab = dialog.getResult();
                                                if (prefab == null
                                                        || context.isClosed()
                                                        || selected() != selected) return;
                                                var id = UUID.randomUUID().toString();
                                                change(
                                                        arena,
                                                        id,
                                                        () ->
                                                                arena.file.instantiatePrefab(
                                                                        parentId, id, prefab));
                                            });
                                            dialog.show();
                                        },
                                        report)));
        if (selected instanceof ArenaItem row) {
            int index = getRoot().getChildren().indexOf(row);
            boolean canRemove =
                    (sceneView == null || !sceneView.isActive(row.file.name()))
                            && (!row.loaded
                                    || composition.scenes().stream()
                                                    .filter(ScenePlayComposition.Row::loaded)
                                                    .count()
                                            > 1);
            var name = row.file.name();
            actions.add(new SeparatorMenuItem());
            actions.add(
                    action(
                            row.loaded ? "unload" : "load",
                            canRemove,
                            () -> setArenaLoaded(row, !row.loaded)));
            actions.add(
                    action(
                            "removeFromPlay",
                            canRemove,
                            () -> persist(composition.remove(name), null)));
            actions.add(new SeparatorMenuItem());
            actions.add(
                    action(
                            "moveUp",
                            index > 0,
                            () -> persist(composition.move(index, index - 1), name)));
            actions.add(
                    action(
                            "moveDown",
                            index + 1 < composition.scenes().size(),
                            () -> persist(composition.move(index, index + 1), name)));
        }
        if (selected instanceof ObjectItem item && item.movable()) {
            var siblings = item.getParent().getChildren();
            int index = siblings.indexOf(item);
            actions.add(new SeparatorMenuItem());
            actions.add(
                    action(
                            "moveUp",
                            index > 0,
                            () -> move(item, siblings.get(index - 1), Placement.BEFORE)));
            actions.add(
                    action(
                            "moveDown",
                            index + 1 < siblings.size(),
                            () -> move(item, siblings.get(index + 1), Placement.AFTER)));
            actions.add(
                    action(
                            "promote",
                            item.getParent() instanceof ObjectItem,
                            () -> move(item, item.getParent(), Placement.AFTER)));
        }
        if (selected instanceof ObjectItem
                || selected instanceof ArenaItem
                || selected instanceof TilemapItem) {
            actions.add(new SeparatorMenuItem());
            var delete =
                    action(
                            "delete",
                            !(selected instanceof ObjectItem item) || item.movable(),
                            () -> confirmDelete(selected));
            if (selected instanceof ArenaItem item) {
                if (initial(item)
                        && composition.scenes().stream()
                                        .filter(ScenePlayComposition.Row::loaded)
                                        .count()
                                == 1) delete.setDisable(true);
                else delete.disableProperty().bind(item.empty.not());
            }
            actions.add(delete);
        }
        if (arena != null
                && sceneView != null
                && sceneView.isLocked(arena.file.name())
                && !(selected instanceof ArenaItem))
            for (int i = 2; i < actions.size(); i++) actions.get(i).setDisable(true);
        return actions;
    }

    private MenuItem action(String key, boolean enabled, Runnable run) {
        var item = ArenaMenus.action(context, key, run);
        item.setDisable(!enabled);
        return item;
    }

    private AppearanceContext prepare(Dialog<?> dialog, String titleKey, String confirmKey) {
        return ArenaMenus.prepare(
                dialog, getScene().getWindow(), dialogContext.get(), titleKey, confirmKey);
    }

    private void prompt(String key, Consumer<String> accept) {
        prompt(key, "", accept);
    }

    private void prompt(String key, String initial, Consumer<String> accept) {
        var dialog = new TextInputDialog(initial);
        var child = prepare(dialog, key, "create");
        dialog.setContentText(child.text("arenas.name"));
        dialog.getEditor().setId("arena-new-name");
        dialog.getEditor().selectAll();
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(dialog.getEditor().textProperty().map(String::isBlank));
        dialog.setOnHidden(event -> {
            child.close();
            if (!context.isClosed() && dialog.getResult() != null)
                accept.accept(dialog.getResult().strip());
        });
        dialog.show();
    }

    private void createTilemap(ArenaItem arena) {
        var selected = selected();
        var service = project.glyphBanks().orElse(null);
        if (service == null) return;
        read(
                () ->
                        service.list().stream()
                                .filter(bank ->
                                        bank.included()
                                                && bank.registered()
                                                && bank.reference().isAssetUuidReference()
                                                && bank.specialization()
                                                        == p.studio.api.assets.metadata
                                                                .AssetStudioGlyphSpecialization
                                                                .TILESET)
                                .toList(),
                banks -> {
                    if (selected() != selected) return;
                    var dialog =
                            new ChoiceDialog<p.studio.api.assets.GlyphBanks.Bank>(
                                    banks.isEmpty() ? null : banks.getFirst(), banks);
                    var child = prepare(dialog, "newTilemap", "create");
                    dialog.setContentText(
                            child.text(banks.isEmpty() ? "tilemap.noBanks" : "tilemap.chooseBank"));
                    dialog.getDialogPane().lookupButton(ButtonType.OK).setDisable(banks.isEmpty());
                    dialog.setOnHidden(event -> {
                        child.close();
                        var bank = dialog.getResult();
                        if (bank == null || context.isClosed() || selected() != selected) return;
                        prompt(
                                "newTilemap",
                                bank.name(),
                                name -> {
                                    var expected = List.copyOf(arena.maps);
                                    var used = new HashSet<Integer>();
                                    expected.forEach(map -> used.add(map.layer()));
                                    arena.reservedLayers.forEach(used::add);
                                    int layer =
                                            java.util.stream.IntStream.range(0, 8)
                                                    .filter(i -> !used.contains(i))
                                                    .findFirst()
                                                    .orElse(-1);
                                    if (layer < 0) {
                                        report.accept(
                                                new IllegalStateException(
                                                        context.text("tilemap.noLayers")));
                                        return;
                                    }
                                    var map =
                                            new p.studio.api.project.SceneTilemap(
                                                    UUID.randomUUID(),
                                                    name,
                                                    UUID.fromString(bank.reference().rawValue()),
                                                    bank.tileSize(),
                                                    layer,
                                                    0,
                                                    0,
                                                    1,
                                                    1,
                                                    List.of());
                                    var next = new ArrayList<>(expected);
                                    next.add(map);
                                    recordedChange(
                                            arena,
                                            map.id().toString(),
                                            List.of(),
                                            () -> arena.file.replaceTilemaps(expected, next));
                                });
                    });
                    dialog.show();
                },
                report);
    }

    private void confirmDelete(TreeItem<String> row) {
        var rowOwner = owner(row);
        if (rowOwner != null && sceneView != null && sceneView.isLocked(rowOwner.file.name()))
            return;
        if (row instanceof ArenaItem scene
                && sceneView != null
                && sceneView.isActive(scene.file.name())) return;
        if (row instanceof TilemapItem
                && rowOwner != null
                && sceneView != null
                && !sceneView.isActive(rowOwner.file.name())) return;
        if (row instanceof ObjectItem item && !item.movable()) return;
        if (writing.get() || listing.get()) return;
        if (!(row instanceof ObjectItem
                || row instanceof TilemapItem
                || row instanceof ArenaItem arena && arena.empty.get())) return;
        if (row instanceof ArenaItem selectedArena
                && selectedArena.loaded
                && composition.scenes().stream().filter(ScenePlayComposition.Row::loaded).count()
                        == 1) return;
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        var child = prepare(dialog, "delete", "delete");
        dialog.setContentText(
                child.text(
                        row instanceof ArenaItem
                                ? "arenas.confirmDeleteArena"
                                : "arenas.confirmDeleteObject",
                        row.getValue()));
        var pane = dialog.getDialogPane();
        pane.setId("arena-delete-dialog");
        ((Button) pane.lookupButton(ButtonType.OK)).setDefaultButton(false);
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        dialog.setOnHidden(event -> {
            child.close();
            if (context.isClosed() || dialog.getResult() != ButtonType.OK) return;
            if (row instanceof ObjectItem item) {
                var arena = owner(item);
                var parentId =
                        item.getParent() instanceof ObjectItem parent ? parent.object.id() : null;
                change(arena, parentId, () -> arena.file.remove(item.object.id()));
            } else if (row instanceof TilemapItem item) {
                var arena = owner(item);
                var expected = List.copyOf(arena.maps);
                var next =
                        expected.stream().filter(map -> !map.id().equals(item.map.id())).toList();
                recordedChange(
                        arena, null, List.of(), () -> arena.file.replaceTilemaps(expected, next));
            } else {
                var arena = (ArenaItem) row;
                write(
                        () -> {
                            if (!arena.file.deleteIfEmpty()) return false;
                            project.saveScenePlay(composition.remove(arena.file.name()));
                            return true;
                        },
                        removed -> {
                            if (!removed) {
                                arena.requested = false;
                                arena.loadIfNeeded();
                                report.accept(
                                        new IllegalStateException(context.text("arenas.notEmpty")));
                                return;
                            }
                            catalog =
                                    catalog.stream()
                                            .filter(item -> !item.name().equals(arena.file.name()))
                                            .toList();
                            render(composition.remove(arena.file.name()), null);
                        });
            }
        });
        dialog.show();
    }

    void discover() {
        if (discovered) return;
        discovered = true;
        listing.set(true);
        var rows = getRoot().getChildren();
        rows.setAll(List.of(message("arenas.loading")));
        record Discovery(
                List<EditorScene> files,
                ScenePlayComposition composition,
                Map<String, Boolean> modes) {}
        read(
                () -> {
                    var arenas = project.listScenes();
                    var modes = new HashMap<String, Boolean>();
                    for (var arena : arenas) {
                        try {
                            modes.put(arena.name(), arena.autoEnter());
                        } catch (IllegalArgumentException | java.io.UncheckedIOException invalid) {
                            // Loading the row reports the authoring error without hiding the other
                            // Arenas.
                        }
                    }
                    var next =
                            project.configuredScenePlay()
                                    .orElseGet(() -> ScenePlayCompositions.fromCatalog(arenas));
                    var known =
                            arenas.stream()
                                    .map(EditorScene::name)
                                    .collect(java.util.stream.Collectors.toSet());
                    for (var entry : next.scenes()) {
                        if (!known.contains(entry.name()))
                            throw new IllegalStateException(
                                    "Missing Scene in Play composition: " + entry.name());
                    }
                    return new Discovery(arenas, next, modes);
                },
                found -> {
                    listing.set(false);
                    catalog = found.files();
                    modes.putAll(found.modes());
                    render(found.composition(), null);
                    refresh();
                },
                failure -> {
                    listing.set(false);
                    rows.setAll(List.of(message("arenas.catalogError", failure.getMessage())));
                    discovered = false;
                });
    }

    private TreeItem<String> selected() {
        return getSelectionModel().getSelectedItem();
    }

    private ArenaItem owner(TreeItem<String> item) {
        while (item != null && !(item instanceof ArenaItem)) item = item.getParent();
        return (ArenaItem) item;
    }

    private void select(TreeItem<String> row) {
        for (var p = row.getParent(); p != null; p = p.getParent()) p.setExpanded(true);
        getSelectionModel().select(row);
        scrollTo(getRow(row));
    }

    private void move(ObjectItem source, TreeItem<String> target, Placement placement) {
        var arena = owner(source);
        var targetId = target instanceof ObjectItem object ? object.object.id() : null;
        change(
                arena,
                source.object.id(),
                () -> arena.file.move(source.object.id(), targetId, placement));
    }

    private void change(ArenaItem arena, String focusId, Supplier<List<GameObject>> operation) {
        if (sceneView != null && sceneView.isLocked(arena.file.name())) return;
        write(
                () -> {
                    operation.get();
                    return arena.file.composition();
                },
                saved -> {
                    arena.behaviours = saved.catalog();
                    arena.ui = saved.ui();
                    rebuild(arena, saved.arena().gameObjects(), focusId, true);
                    if (sceneView != null) sceneView.reload();
                });
    }

    private void recordedChange(
            ArenaItem arena,
            String focusId,
            List<SceneViewGeometry.Key> selection,
            Supplier<List<GameObject>> operation) {
        if (sceneView != null && sceneView.isLocked(arena.file.name())) return;
        write(
                () -> {
                    arena.history.execute(operation);
                    return readTree(arena.file);
                },
                tree -> {
                    var saved = tree.composition();
                    arena.maps = tree.maps();
                    arena.behaviours = saved.catalog();
                    arena.ui = saved.ui();
                    rebuild(arena, saved.arena().gameObjects(), focusId, true);
                    if (!selection.isEmpty()) selectFromSceneView(selection);
                    if (sceneView != null) sceneView.reload();
                });
    }

    private void recordTilePainting(
            ArenaItem arena,
            TilemapItem item,
            List<p.studio.api.project.SceneTilemap> expected,
            List<p.studio.api.project.SceneTilemap> next) {
        if (sceneView != null && sceneView.isLocked(arena.file.name()))
            throw new SceneViewCanvas.SceneEditRejected("Scene is locked");
        var before = item.map;
        var updated =
                next.stream()
                        .filter(map -> map.id().equals(before.id()))
                        .findFirst()
                        .orElseThrow(() ->
                                new SceneViewCanvas.SceneEditRejected("Tilemap is unavailable"));
        applyCanvasEdit(
                () -> arena.history.execute(() -> arena.file.replaceTilemaps(expected, next)),
                () -> arena.file.authoredTilemaps().equals(expected),
                failure ->
                        failure instanceof InterruptedChange interrupted
                                && arena.file.isTilemapTransition(
                                        interrupted.change(), expected, next)
                                && arena.file.isCurrentRevision(interrupted.change().after()),
                failure ->
                        failure instanceof InterruptedChange interrupted
                                && arena.file.isTilemapTransition(
                                        interrupted.change(), expected, next)
                                && arena.history.confirmApplied(interrupted.change()));
        arena.maps = next;
        item.map = updated;
        try {
            if (selected() == item) inspector.updateTilemapContents(updated);
            if (sceneView != null) sceneView.acknowledgeTilemap(arena.file.name(), before, updated);
        } catch (RuntimeException failure) {
            // The command is already queued. A projection failure must not make
            // its caller submit the same edit again.
            report.accept(failure);
            if (sceneView != null) sceneView.reload();
        }
    }

    void history(boolean redo) {
        var arena = owner(selected());
        if (arena == null && sceneView != null) {
            var name = sceneView.activeScene();
            arena =
                    getRoot().getChildren().stream()
                            .filter(item ->
                                    item instanceof ArenaItem row && row.file.name().equals(name))
                            .map(item -> (ArenaItem) item)
                            .findFirst()
                            .orElse(null);
        }
        if (arena == null || sceneView != null && sceneView.isLocked(arena.file.name())) return;
        var target = arena;
        var focus =
                selected() instanceof ObjectItem item && owner(item) == target
                        ? item.object.id()
                        : selected() instanceof TilemapItem item && owner(item) == target
                                ? item.map.id().toString()
                                : null;
        write(
                () -> {
                    if (redo) target.history.redo();
                    else target.history.undo();
                    return readTree(target.file);
                },
                tree -> {
                    var saved = tree.composition();
                    target.maps = tree.maps();
                    target.behaviours = saved.catalog();
                    target.ui = saved.ui();
                    rebuild(target, saved.arena().gameObjects(), focus, true);
                    if (sceneView != null) sceneView.reload();
                });
    }

    private void rebuild(ArenaItem arena, List<GameObject> objects, String focusId, boolean focus) {
        arena.sourceRefreshPending = false;
        arena.revision++;
        arena.requested = true;
        var expanded = new HashSet<String>();
        arena.walkVisible(arena, expanded);
        var index = new HashMap<String, ObjectItem>();
        arena.populate(objects, expanded, index);
        if (focus) {
            var tile =
                    arena.tileBranch.getChildren().stream()
                            .filter(item ->
                                    item instanceof TilemapItem map
                                            && map.map.id().toString().equals(focusId))
                            .findFirst()
                            .orElse(null);
            select(index.containsKey(focusId) ? index.get(focusId) : tile != null ? tile : arena);
        }
    }

    void refreshPendingSources() {
        if (getRoot().getChildren().stream()
                .anyMatch(item -> item instanceof ArenaItem arena && arena.sourceRefreshPending))
            refreshInstances();
    }

    void refreshInstances() {
        if (writing.get()) {
            for (var entry : getRoot().getChildren())
                if (entry instanceof ArenaItem arena && arena.loaded && arena.requested)
                    arena.sourceRefreshPending = true;
            return;
        }
        if (sceneView != null) sceneView.reload();
        for (var entry : getRoot().getChildren()) {
            if (!(entry instanceof ArenaItem arena) || !arena.loaded || !arena.requested) continue;
            int revision = ++arena.revision;
            read(
                    () -> readTree(arena.file),
                    tree -> {
                        if (revision != arena.revision) return;
                        var saved = tree.composition();
                        var row = selected();
                        if (owner(row) == arena && inspector.hasPendingEdits()) {
                            arena.sourceRefreshPending = true;
                            return;
                        }
                        arena.behaviours = saved.catalog();
                        arena.ui = saved.ui();
                        arena.maps = tree.maps();
                        arena.reservedLayers =
                                saved.tilemaps().stream()
                                        .map(EditorScene.TilemapBinding::layer)
                                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
                        boolean focused = owner(row) == arena;
                        String uiId = row instanceof UIItem item ? item.component.id() : null;
                        rebuild(
                                arena,
                                saved.arena().gameObjects(),
                                row instanceof ObjectItem item
                                        ? item.object.id()
                                        : row instanceof TilemapItem tile
                                                ? tile.map.id().toString()
                                                : null,
                                focused && uiId == null);
                        if (focused && uiId != null) {
                            var restored = findUIRow(arena.uiBranch, uiId);
                            select(restored == null ? arena : restored);
                        }
                    },
                    report);
        }
    }

    private static boolean canExtract(GameObject object) {
        return object.prefab() == null
                && object.children().stream().allMatch(ArenaHierarchy::canExtract);
    }

    private void enqueueHistory(ArenaItem arena, boolean redo) {
        var savedTree = new java.util.concurrent.atomic.AtomicReference<SceneTree>();
        var historyCompleted = new java.util.concurrent.atomic.AtomicBoolean();
        applyCanvasEdit(
                () -> {
                    if (redo) arena.history.redo();
                    else arena.history.undo();
                    historyCompleted.set(true);
                    savedTree.set(readTree(arena.file));
                },
                () -> !historyCompleted.get() && arena.history.matchesPending(redo, false),
                failure -> historyCompleted.get() || arena.history.matchesPending(redo, true),
                failure -> {
                    var captured = readTree(arena.file);
                    if (!historyCompleted.get() && !arena.history.confirmPending(redo))
                        return false;
                    historyCompleted.set(true);
                    savedTree.set(captured);
                    return true;
                },
                () -> {
                    var tree = savedTree.get();
                    arena.maps = tree.maps();
                    arena.projectedObjects = tree.composition().arena().gameObjects();
                    arena.projectedObjects.forEach(object -> updateMovedObjects(arena, object));
                    for (var child : arena.tileBranch.getChildren()) {
                        if (!(child instanceof TilemapItem item)) continue;
                        var updated =
                                arena.maps.stream()
                                        .filter(map -> map.id().equals(item.map.id()))
                                        .findFirst()
                                        .orElse(null);
                        if (updated == null) continue;
                        item.map = updated;
                        if (selected() == item) {
                            inspector.updateTilemapContents(updated);
                            if (sceneView != null) sceneView.updateTilemapContents(updated);
                        }
                    }
                });
    }

    private void applyCanvasEdit(Runnable edit) {
        applyCanvasEdit(edit, null, null, null, () -> {});
    }

    private void applyCanvasEdit(
            Runnable edit,
            java.util.function.BooleanSupplier unchanged,
            java.util.function.Predicate<RuntimeException> matches,
            java.util.function.Predicate<RuntimeException> confirm) {
        applyCanvasEdit(edit, unchanged, matches, confirm, () -> {});
    }

    private void applyCanvasEdit(
            Runnable edit,
            java.util.function.BooleanSupplier unchanged,
            java.util.function.Predicate<RuntimeException> matches,
            java.util.function.Predicate<RuntimeException> confirm,
            Runnable onSuccess) {
        if (sceneView != null) sceneView.deferProjection(true);
        try {
            try {
                edit.run();
            } catch (RuntimeException failure) {
                boolean confirmed = false;
                if (matches != null && confirm != null) {
                    try {
                        confirmed = matches.test(failure) && confirm.test(failure);
                    } catch (RuntimeException inspectionFailure) {
                        failure.addSuppressed(inspectionFailure);
                    }
                }
                if (!confirmed) {
                    report.accept(failure);
                    var rejected = new SceneViewCanvas.SceneEditRejected(failure.getMessage());
                    rejected.initCause(failure);
                    throw rejected;
                }
            }
            try {
                onSuccess.run();
            } catch (RuntimeException failure) {
                report.accept(failure);
            }
        } finally {
            if (sceneView != null) sceneView.deferProjection(false);
            refreshInstances();
        }
    }

    private <T> void write(Supplier<T> work, Consumer<T> success) {
        if (writing.get()) {
            if (sceneView != null) sceneView.reload();
            return;
        }
        writing.set(true);
        blockingWriting.set(true);
        read(
                work,
                value -> {
                    writing.set(false);
                    blockingWriting.set(false);
                    success.accept(value);
                },
                failure -> {
                    writing.set(false);
                    blockingWriting.set(false);
                    report.accept(failure);
                    refreshInstances();
                });
    }

    private record SceneTree(
            EditorScene.Composition composition, List<p.studio.api.project.SceneTilemap> maps) {}

    private static SceneTree readTree(EditorScene scene) {
        return new SceneTree(scene.composition(), scene.authoredTilemaps());
    }

    private final class ArenaItem extends TreeItem<String> {
        final EditorScene file;
        final p.studio.api.project.DocumentHistory history;
        final GameplayItem branch = new GameplayItem();
        final TreeItem<String> tileBranch = new TilemapBranchItem();
        final TreeItem<String> uiBranch = new UIBranchItem();
        List<p.studio.api.project.SceneTilemap> maps = List.of();
        List<GameObject> projectedObjects;
        Set<Integer> reservedLayers = Set.of();
        List<EditorScene.GameObjectUI> ui = List.of();
        Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> behaviours = Map.of();
        final SimpleBooleanProperty empty = new SimpleBooleanProperty();
        boolean requested;
        boolean loaded;
        boolean sourceRefreshPending;

        int revision;

        ArenaItem(EditorScene arena) {
            super(arena.name());
            file = arena;
            history = arena.history();
            getChildren().add(message("arenas.loading"));
            expandedProperty()
                    .addListener((obs, before, expanded) -> {
                        if (expanded) loadIfNeeded();
                    });
        }

        void loadIfNeeded() {
            if (!loaded || requested) return;
            requested = true;
            empty.set(false);
            int version = ++revision;
            getChildren().setAll(List.of(message("arenas.loading")));
            read(
                    () -> readTree(file),
                    tree -> {
                        if (revision == version) {
                            var composition = tree.composition();
                            maps = tree.maps();
                            reservedLayers =
                                    composition.tilemaps().stream()
                                            .map(EditorScene.TilemapBinding::layer)
                                            .collect(
                                                    java.util.stream.Collectors
                                                            .toUnmodifiableSet());
                            boolean inspecting = selected() == this;
                            ui = composition.ui();
                            behaviours = composition.catalog();
                            populate(composition.arena().gameObjects(), Set.of(), new HashMap<>());
                            if (inspecting) {
                                select(this);
                                inspect(this);
                            }
                        }
                    },
                    failure -> {
                        if (revision != version) return;
                        getChildren()
                                .setAll(List.of(message("arenas.loadError", failure.getMessage())));
                        requested = false;
                    });
        }

        void populate(
                List<GameObject> objects, Set<String> expanded, Map<String, ObjectItem> index) {
            projectedObjects = List.copyOf(objects);
            empty.set(objects.isEmpty() && ui.isEmpty() && maps.isEmpty());
            branch.getChildren()
                    .setAll(objects.stream().map(o -> new ObjectItem(o, expanded, index)).toList());
            uiBranch.getChildren().setAll(ui.stream().map(ArenaHierarchy::uiItem).toList());
            tileBranch.getChildren().setAll(maps.stream().map(TilemapItem::new).toList());
            getChildren().setAll(List.of(tileBranch, branch, uiBranch));
            branch.setExpanded(true);
            if (!pendingViewSelection.isEmpty()
                    && pendingViewSelection.getFirst().scene().equals(file.name()))
                Platform.runLater(() -> selectFromSceneView(pendingViewSelection));
            if (pendingDiagnostic != null && pendingDiagnostic.context().equals(file.name())) {
                var issue = pendingDiagnostic;
                var previous = selected();
                pendingDiagnostic = null;
                Platform.runLater(() -> {
                    if (selected() != previous) return;
                    if (inspector.hasPendingEdits()) diagnosticBlocked.run();
                    else selectDiagnostic(issue);
                });
            }
        }

        void walkVisible(TreeItem<String> parent, Set<String> expanded) {
            for (var child : parent.getChildren()) {
                if (child instanceof GameplayItem) {
                    walkVisible(child, expanded);
                }
                if (child instanceof ObjectItem item && item.isExpanded()) {
                    expanded.add(item.object.id());
                    walkVisible(item, expanded);
                }
            }
        }
    }

    private static TreeItem<String> uiItem(EditorScene.GameObjectUI component) {
        var item = new UIItem(component);
        component.children().stream().map(ArenaHierarchy::uiItem).forEach(item.getChildren()::add);
        return item;
    }

    private static final class UIItem extends TreeItem<String> {
        final EditorScene.GameObjectUI component;

        UIItem(EditorScene.GameObjectUI component) {
            super(component.name());
            this.component = component;
        }
    }

    private static final class UIBranchItem extends TreeItem<String> {
        UIBranchItem() {
            super("UI");
        }
    }

    private static List<EditorScene.GameObjectUI> removeUI(
            List<EditorScene.GameObjectUI> nodes, String id) {
        return nodes.stream()
                .filter(node -> !node.id().equals(id))
                .map(node ->
                        new EditorScene.GameObjectUI(
                                node.id(),
                                node.name(),
                                node.x(),
                                node.y(),
                                node.width(),
                                node.height(),
                                node.anchor(),
                                node.pivot(),
                                node.behaviours(),
                                removeUI(node.children(), id)))
                .toList();
    }

    private void saveUI(ArenaItem arena, List<EditorScene.GameObjectUI> updated) {
        write(
                () -> {
                    arena.file.setUI(updated);
                    return arena.file.composition();
                },
                saved -> {
                    arena.ui = saved.ui();
                    arena.behaviours = saved.catalog();
                    rebuild(arena, saved.arena().gameObjects(), null, false);
                    arena.uiBranch.setExpanded(true);
                });
    }

    private void saveEditedUI(
            ArenaItem arena, EditorScene.GameObjectUI previous, EditorScene.GameObjectUI edited) {
        write(
                () -> {
                    var composition = arena.file.composition();
                    var current = findUI(composition.ui(), previous.id());
                    if (!previous.equals(current))
                        throw new IllegalStateException("UI component changed on disk");
                    arena.file.setUI(updateUI(composition.ui(), null, previous.id(), edited));
                    return arena.file.composition();
                },
                saved -> {
                    arena.ui = saved.ui();
                    arena.behaviours = saved.catalog();
                    rebuild(arena, saved.arena().gameObjects(), null, false);
                    var row = findUIRow(arena.uiBranch, edited.id());
                    if (row != null) select(row);
                });
    }

    private static EditorScene.GameObjectUI findUI(
            List<EditorScene.GameObjectUI> items, String id) {
        for (var item : items) {
            if (item.id().equals(id)) return item;
            var found = findUI(item.children(), id);
            if (found != null) return found;
        }
        return null;
    }

    private static UIItem findUIRow(TreeItem<String> parent, String id) {
        for (var child : parent.getChildren()) {
            if (child instanceof UIItem item && item.component.id().equals(id)) return item;
            var found = findUIRow(child, id);
            if (found != null) return found;
        }
        return null;
    }

    private void confirmUIDelete(String name, Runnable remove) {
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        var child = prepare(dialog, "delete", "delete");
        dialog.setContentText(child.text("arenas.confirmDeleteObject", name));
        dialog.setOnHidden(event -> {
            child.close();
            if (!context.isClosed() && dialog.getResult() == ButtonType.OK) remove.run();
        });
        dialog.show();
    }

    private void moveUI(ArenaItem arena, UIItem item, int delta) {
        var parent = item.getParent() instanceof UIItem ui ? ui.component : null;
        var siblings = new ArrayList<>(parent == null ? arena.ui : parent.children());
        int index = siblings.indexOf(item.component);
        Collections.swap(siblings, index, index + delta);
        if (parent == null) {
            saveUI(arena, siblings);
            return;
        }
        var replacement =
                new EditorScene.GameObjectUI(
                        parent.id(),
                        parent.name(),
                        parent.x(),
                        parent.y(),
                        parent.width(),
                        parent.height(),
                        parent.anchor(),
                        parent.pivot(),
                        parent.behaviours(),
                        siblings);
        saveUI(arena, updateUI(arena.ui, null, parent.id(), replacement));
    }

    private void moveBehaviourUI(
            ArenaItem arena, EditorScene.GameObjectUI component, String id, int delta) {
        var extensions = new ArrayList<>(component.behaviours());
        int index =
                java.util.stream.IntStream.range(0, extensions.size())
                        .filter(i -> extensions.get(i).id().equals(id))
                        .findFirst()
                        .orElse(-1);
        int destination = index + delta;
        if (delta == 0 || index < 0 || destination < 0 || destination >= extensions.size()) return;
        var moved = extensions.remove(index);
        extensions.add(destination, moved);
        var replacement =
                new EditorScene.GameObjectUI(
                        component.id(),
                        component.name(),
                        component.x(),
                        component.y(),
                        component.width(),
                        component.height(),
                        component.anchor(),
                        component.pivot(),
                        extensions,
                        component.children());
        saveEditedUI(arena, component, replacement);
    }

    private void editUI(
            ArenaItem arena, EditorScene.GameObjectUI parent, EditorScene.GameObjectUI previous) {
        var dialog = new Dialog<EditorScene.GameObjectUI>();
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        var child =
                prepare(
                        dialog,
                        previous == null ? "newGameObjectUI" : "editGameObjectUI",
                        "create");
        var name = new TextField(previous == null ? "GameObjectUI" : previous.name());
        var x = new TextField(Integer.toString(previous == null ? 0 : previous.x()));
        var y = new TextField(Integer.toString(previous == null ? 0 : previous.y()));
        var width = new TextField(Integer.toString(previous == null ? 8 : previous.width()));
        var height = new TextField(Integer.toString(previous == null ? 8 : previous.height()));
        name.setId("ui-component-name");
        x.setId("ui-component-x");
        y.setId("ui-component-y");
        width.setId("ui-component-width");
        height.setId("ui-component-height");
        var anchor = new ComboBox<EditorScene.UIPoint>();
        var pivot = new ComboBox<EditorScene.UIPoint>();
        anchor.getItems().setAll(EditorScene.UIPoint.values());
        pivot.getItems().setAll(EditorScene.UIPoint.values());
        anchor.setValue(previous == null ? EditorScene.UIPoint.TOP_LEFT : previous.anchor());
        pivot.setValue(previous == null ? EditorScene.UIPoint.TOP_LEFT : previous.pivot());
        var grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        var labels = List.of("name", "x", "y", "width", "height", "anchor", "pivot");
        var controls = List.of(name, x, y, width, height, anchor, pivot);
        for (int i = 0; i < labels.size(); i++)
            grid.addRow(i, new Label(child.text("arenas.ui." + labels.get(i))), controls.get(i));
        dialog.getDialogPane().setContent(grid);
        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) return null;
            try {
                return new EditorScene.GameObjectUI(
                        previous == null ? UUID.randomUUID().toString() : previous.id(),
                        name.getText().strip(),
                        Integer.parseInt(x.getText()),
                        Integer.parseInt(y.getText()),
                        Integer.parseInt(width.getText()),
                        Integer.parseInt(height.getText()),
                        anchor.getValue(),
                        pivot.getValue(),
                        previous == null ? List.of() : previous.behaviours(),
                        previous == null ? List.of() : previous.children());
            } catch (IllegalArgumentException failure) {
                report.accept(failure);
                return null;
            }
        });
        dialog.setOnHidden(event -> {
            child.close();
            var value = dialog.getResult();
            if (value == null || context.isClosed()) return;
            var updated =
                    updateUI(
                            arena.ui,
                            parent == null ? null : parent.id(),
                            previous == null ? null : previous.id(),
                            value);
            write(
                    () -> {
                        arena.file.setUI(updated);
                        return arena.file.composition();
                    },
                    saved -> {
                        arena.ui = saved.ui();
                        arena.behaviours = saved.catalog();
                        rebuild(arena, saved.arena().gameObjects(), null, false);
                        arena.uiBranch.setExpanded(true);
                    });
        });
        dialog.show();
    }

    private static List<EditorScene.GameObjectUI> updateUI(
            List<EditorScene.GameObjectUI> nodes,
            String parent,
            String replace,
            EditorScene.GameObjectUI value) {
        if (parent == null && replace == null) {
            var roots = new ArrayList<>(nodes);
            roots.add(value);
            return List.copyOf(roots);
        }
        var result = new ArrayList<EditorScene.GameObjectUI>();
        for (var node : nodes) {
            if (node.id().equals(replace)) {
                result.add(value);
                continue;
            }
            var children = updateUI(node.children(), parent, replace, value);
            if (node.id().equals(parent)) {
                children = new ArrayList<>(children);
                children.add(value);
            }
            result.add(
                    new EditorScene.GameObjectUI(
                            node.id(),
                            node.name(),
                            node.x(),
                            node.y(),
                            node.width(),
                            node.height(),
                            node.anchor(),
                            node.pivot(),
                            node.behaviours(),
                            children));
        }
        return List.copyOf(result);
    }

    private void chooseGlyphUI(ArenaItem arena, EditorScene.GameObjectUI component) {
        read(
                arena.file::bankOptions,
                banks -> {
                    var glyphBanks =
                            banks.stream()
                                    .filter(bank -> bank.family().equals("glyph_bank"))
                                    .toList();
                    chooseUI(
                            "uiBank",
                            glyphBanks.stream().map(b -> b.address()).toList(),
                            address -> {
                                var bank =
                                        glyphBanks.stream()
                                                .filter(b -> b.address().equals(address))
                                                .findFirst()
                                                .orElseThrow();
                                var tiles =
                                        bank.members().stream()
                                                .filter(m -> m.route().equals("tile"))
                                                .toList();
                                var palettes =
                                        bank.members().stream()
                                                .filter(m -> m.route().equals("palette"))
                                                .toList();
                                chooseUI(
                                        "uiTile",
                                        tiles.stream()
                                                .map(m -> m.label() + " [" + m.id() + "]")
                                                .toList(),
                                        tile -> {
                                            var tileId =
                                                    tiles.stream()
                                                            .filter(m ->
                                                                    (m.label() + " [" + m.id()
                                                                                    + "]")
                                                                            .equals(tile))
                                                            .findFirst()
                                                            .orElseThrow()
                                                            .id();
                                            Consumer<String> apply =
                                                    palette -> {
                                                        var paletteId =
                                                                palettes.stream()
                                                                        .filter(m ->
                                                                                (m.label()
                                                                                                + " ["
                                                                                                + m
                                                                                                        .id()
                                                                                                + "]")
                                                                                        .equals(
                                                                                                palette))
                                                                        .findFirst()
                                                                        .orElseThrow()
                                                                        .id();
                                                        var extensions =
                                                                new ArrayList<>(
                                                                        component.behaviours());
                                                        extensions.add(
                                                                new EditorScene.BehaviourUI(
                                                                        UUID.randomUUID()
                                                                                .toString(),
                                                                        "GlyphUI",
                                                                        new EditorScene.GlyphUI(
                                                                                bank.id(), tileId,
                                                                                paletteId),
                                                                        Map.of(),
                                                                        Map.of()));
                                                        var replacement =
                                                                new EditorScene.GameObjectUI(
                                                                        component.id(),
                                                                        component.name(),
                                                                        component.x(),
                                                                        component.y(),
                                                                        component.width(),
                                                                        component.height(),
                                                                        component.anchor(),
                                                                        component.pivot(),
                                                                        extensions,
                                                                        component.children());
                                                        saveEditedUI(arena, component, replacement);
                                                    };
                                            if (palettes.size() == 1)
                                                apply.accept(
                                                        palettes.getFirst().label()
                                                                + " ["
                                                                + palettes.getFirst().id()
                                                                + "]");
                                            else
                                                chooseUI(
                                                        "uiPalette",
                                                        palettes.stream()
                                                                .map(m ->
                                                                        m.label() + " [" + m.id()
                                                                                + "]")
                                                                .toList(),
                                                        apply);
                                        });
                            });
                },
                report);
    }

    private void attachBehaviourUI(
            ArenaItem arena, EditorScene.GameObjectUI component, String type) {
        if ("GlyphUI".equals(type)) {
            chooseGlyphUI(arena, component);
            return;
        }
        var behaviours = new ArrayList<>(component.behaviours());
        behaviours.add(
                new EditorScene.BehaviourUI(
                        UUID.randomUUID().toString(), type, null, Map.of(), Map.of()));
        var replacement =
                new EditorScene.GameObjectUI(
                        component.id(),
                        component.name(),
                        component.x(),
                        component.y(),
                        component.width(),
                        component.height(),
                        component.anchor(),
                        component.pivot(),
                        behaviours,
                        component.children());
        saveEditedUI(arena, component, replacement);
    }

    private void removeBehaviourUI(ArenaItem arena, EditorScene.GameObjectUI component, String id) {
        var behaviours =
                component.behaviours().stream()
                        .filter(behaviour -> !behaviour.id().equals(id))
                        .toList();
        if (behaviours.size() == component.behaviours().size()) return;
        var replacement =
                new EditorScene.GameObjectUI(
                        component.id(),
                        component.name(),
                        component.x(),
                        component.y(),
                        component.width(),
                        component.height(),
                        component.anchor(),
                        component.pivot(),
                        behaviours,
                        component.children());
        saveEditedUI(arena, component, replacement);
    }

    private void chooseUI(String key, List<String> options, Consumer<String> accept) {
        var dialog =
                new ChoiceDialog<String>(options.isEmpty() ? null : options.getFirst(), options);
        dialog.getDialogPane().setId("ui-choice-" + key);
        var child = prepare(dialog, key, "create");
        dialog.setContentText(child.text("arenas." + key));
        dialog.getDialogPane().lookupButton(ButtonType.OK).setDisable(options.isEmpty());
        dialog.setOnHidden(event -> {
            child.close();
            if (!context.isClosed() && dialog.getResult() != null)
                accept.accept(dialog.getResult());
        });
        dialog.show();
    }

    private static final class TilemapBranchItem extends TreeItem<String> {
        TilemapBranchItem() {
            super("Tilemaps");
        }
    }

    private static final class TilemapItem extends TreeItem<String> {
        p.studio.api.project.SceneTilemap map;

        TilemapItem(p.studio.api.project.SceneTilemap map) {
            super(map.name());
            this.map = map;
        }
    }

    private static final class GameplayItem extends TreeItem<String> {
        GameplayItem() {
            super("Arena");
        }
    }

    private static final class ObjectItem extends TreeItem<String> {
        GameObject object;

        boolean movable() {
            return object.prefab() == null || object.prefab().root();
        }

        ObjectItem(GameObject object, Set<String> expanded, Map<String, ObjectItem> index) {
            super(object.name());
            this.object = object;
            index.put(object.id(), this);
            getChildren()
                    .setAll(
                            object.children().stream()
                                    .map(o -> new ObjectItem(o, expanded, index))
                                    .toList());
            setExpanded(expanded.contains(object.id()));
        }
    }

    private final class HierarchyCell extends TreeCell<String> {
        private final ContextMenu menu = ArenaMenus.popup();
        private final Tooltip fullName = new Tooltip();
        private final Region modeIcon = ArenaIcon.of("loadedInitial", context);
        private final StackPane marker = new StackPane(modeIcon);
        private Region viewport;
        private boolean showMarker;
        private final Button visibility = new Button();
        private final Button lockControl = new Button();
        private boolean showVisibility;
        private boolean showLock;

        HierarchyCell() {
            lockControl.setManaged(false);
            lockControl.getStyleClass().addAll("arena-scene-view-control", "arena-lock-control");
            visibility.setManaged(false);
            visibility.setFocusTraversable(true);
            visibility.getStyleClass().add("arena-visibility-control");
            marker.setManaged(false);
            marker.setMouseTransparent(true);
            marker.getStyleClass().add("arena-mode-marker");
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == 2
                        && event.isStillSincePress()
                        && getTreeItem() instanceof ArenaItem row
                        && !row.loaded) {
                    setArenaLoaded(row, true);
                    event.consume();
                }
            });
            setOnContextMenuRequested(e -> {
                if (writing.get()) return;
                if (getTreeItem() == null) getSelectionModel().clearSelection();
                else getSelectionModel().select(getTreeItem());
                menu.getItems().setAll(actions());
                menu.show(this, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            setOnDragDetected(e -> {
                if (writing.get()) return;
                var rowOwner = owner(getTreeItem());
                if (rowOwner != null
                        && sceneView != null
                        && sceneView.isLocked(rowOwner.file.name())) return;
                if (getTreeItem() instanceof ArenaItem row) draggedArena = row;
                else if (getTreeItem() instanceof ObjectItem item && item.movable()) dragged = item;
                else return;
                var board = startDragAndDrop(TransferMode.MOVE);
                var content = new ClipboardContent();
                content.putString(getTreeItem().getValue());
                board.setContent(content);
                var preview = new SnapshotParameters();
                preview.setFill(Color.TRANSPARENT);
                board.setDragView(snapshot(preview, null), e.getX(), e.getY());
                e.consume();
            });
            setOnDragOver(e -> {
                var placement = destination(e.getY());
                clearDrop();
                if (placement != null) {
                    e.acceptTransferModes(TransferMode.MOVE);
                    getStyleClass().add("drop-" + placement.name().toLowerCase(Locale.ROOT));
                }
                e.consume();
            });
            setOnDragExited(e -> clearDrop());
            setOnDragDropped(e -> {
                var placement = destination(e.getY());
                if (placement != null && draggedArena != null) {
                    int from = getRoot().getChildren().indexOf(draggedArena);
                    int target = getRoot().getChildren().indexOf(getTreeItem());
                    int to =
                            target
                                    + (placement == Placement.AFTER ? 1 : 0)
                                    - (from < target ? 1 : 0);
                    persist(composition.move(from, to), draggedArena.file.name());
                } else if (placement != null) move(dragged, getTreeItem(), placement);
                e.setDropCompleted(placement != null);
                clearDrop();
                e.consume();
            });
            setOnDragDone(e -> {
                dragged = null;
                draggedArena = null;
                clearDrop();
            });
        }

        private void clearDrop() {
            getStyleClass().removeAll("drop-before", "drop-child", "drop-after");
        }

        @Override
        protected void layoutChildren() {
            super.layoutChildren();
            if (!showMarker && !showVisibility && !showLock) return;
            if (showMarker && marker.getParent() != this) getChildren().add(marker);
            if (showMarker) {
                marker.autosize();
                marker.setLayoutY(snapPositionY((getHeight() - marker.getHeight()) / 2));
            }
            if (showVisibility && visibility.getParent() != this) getChildren().add(visibility);
            if (showVisibility) {
                visibility.autosize();
                visibility.setLayoutY(snapPositionY((getHeight() - visibility.getHeight()) / 2));
            }
            if (showLock && lockControl.getParent() != this) getChildren().add(lockControl);
            if (showLock) {
                lockControl.autosize();
                lockControl.setLayoutY(snapPositionY((getHeight() - lockControl.getHeight()) / 2));
            }
            // VirtualFlow cells can be as wide as the longest name in the tree.
            // Anchor to the clipped viewport, including its horizontal scroll offset.
            if (viewport == null) {
                for (var p = getParent(); p != null; p = p.getParent()) {
                    if (p instanceof Region region
                            && region.getStyleClass().contains("clipped-container")) {
                        viewport = region;
                        marker.layoutXProperty()
                                .bind(
                                        region.widthProperty()
                                                .subtract(region.layoutXProperty())
                                                .subtract(marker.widthProperty()));
                        visibility
                                .layoutXProperty()
                                .bind(
                                        region.widthProperty()
                                                .subtract(region.layoutXProperty())
                                                .subtract(visibility.widthProperty())
                                                .subtract(24));
                        lockControl
                                .layoutXProperty()
                                .bind(
                                        region.widthProperty()
                                                .subtract(region.layoutXProperty())
                                                .subtract(lockControl.widthProperty())
                                                .subtract(visibility.widthProperty())
                                                .subtract(24));
                        break;
                    }
                }
            }
            if (viewport == null) {
                marker.setLayoutX(getWidth() - marker.getWidth());
                visibility.setLayoutX(getWidth() - visibility.getWidth() - 24);
                lockControl.setLayoutX(
                        getWidth() - visibility.getWidth() - lockControl.getWidth() - 24);
            }
        }

        private Placement destination(double y) {
            var target = getTreeItem();
            if (draggedArena != null && target instanceof ArenaItem && target != draggedArena)
                return y < getHeight() / 2 ? Placement.BEFORE : Placement.AFTER;
            if (dragged == null
                    || !(target instanceof GameplayItem || target instanceof ObjectItem)
                    || owner(dragged) != owner(target)) return null;
            for (var p = target; p != null; p = p.getParent()) if (p == dragged) return null;
            if (target instanceof GameplayItem) return Placement.CHILD;
            if (target instanceof ObjectItem item && !item.movable()) return null;
            if (y < getHeight() * .25) return Placement.BEFORE;
            if (y > getHeight() * .75) return Placement.AFTER;
            return target instanceof ObjectItem item && item.object.prefab() != null
                    ? null
                    : Placement.CHILD;
        }

        @Override
        protected void updateItem(String text, boolean empty) {
            super.updateItem(text, empty);
            setText(empty ? null : text);
            var row = empty ? null : getTreeItem();
            pseudoClassStateChanged(ARENA_ROW, row instanceof ArenaItem);
            pseudoClassStateChanged(UNLOADED, row instanceof ArenaItem arena && !arena.loaded);
            showMarker = row instanceof ArenaItem arena && arena.loaded;
            pseudoClassStateChanged(LOADED, showMarker);
            if (!showMarker) getChildren().remove(marker);
            showVisibility = false;
            showLock = false;
            getChildren().removeAll(visibility, lockControl);
            String description = null;
            if (row instanceof ArenaItem arena) {
                var icons = new HBox();
                icons.getStyleClass().add("arena-row-icons");
                if (arena.loaded && sceneView != null) {
                    var sceneName = arena.file.name();
                    var sceneIcon = ArenaIcon.of("loaded", context);
                    sceneIcon
                            .getStyleClass()
                            .add(
                                    sceneView.isActive(sceneName)
                                            ? "arena-scene-active"
                                            : "arena-scene-inactive");
                    var active = new Button("", sceneIcon);
                    active.getStyleClass().add("arena-scene-activate");
                    active.setId("scene-active-" + sceneName);
                    active.setAccessibleText(context.text("sceneView.activate"));
                    active.setTooltip(new Tooltip(context.text("sceneView.activate")));
                    active.setOnAction(event -> {
                        if (writing.get()) return;
                        if (!sceneView.isActive(sceneName)) getSelectionModel().clearSelection();
                        sceneView.activate(sceneName);
                    });
                    showLock = true;
                    lockControl.setGraphic(
                            hierarchyIcon(sceneView.isLocked(sceneName) ? "LOCK" : "UNLOCK"));
                    lockControl.setId("scene-locked-" + sceneName);
                    lockControl.setAccessibleText(context.text("sceneView.lock"));
                    lockControl.setTooltip(new Tooltip(context.text("sceneView.lock")));
                    lockControl.setDisable(sceneView.isActive(sceneName));
                    lockControl.setOnAction(event -> {
                        if (!writing.get()) sceneView.toggleLocked(sceneName);
                    });
                    active.getStyleClass().add("arena-scene-view-control");
                    icons.getChildren().add(active);
                    configureVisibility(
                            "scene-visible-" + sceneName,
                            sceneView.isVisible(sceneName),
                            false,
                            () -> {
                                if (sceneView.isVisible(sceneName) && owner(selected()) == arena)
                                    getSelectionModel().clearSelection();
                                sceneView.toggleVisible(sceneName);
                            });
                } else
                    icons.getChildren()
                            .add(ArenaIcon.of(arena.loaded ? "loaded" : "unloaded", context));
                String state = "unloaded";
                if (arena.loaded) {
                    state =
                            initial(arena)
                                    ? "loadedInitial"
                                    : modes.getOrDefault(arena.file.name(), true)
                                            ? "loadedAuto"
                                            : "loadedManual";
                    modeIcon.getStyleClass().setAll("arena-icon", "arena-icon-" + state);
                }
                setGraphic(icons);
                description = text + " · " + context.text("arenas." + state);
            } else if (row instanceof TilemapBranchItem) {
                var arena = owner(row);
                if (sceneView != null && arena != null && arena.loaded) {
                    var name = arena.file.name();
                    configureVisibility(
                            "tilemaps-visible-" + name,
                            sceneView.isTilemapsVisible(name),
                            false,
                            () -> sceneView.toggleTilemapsVisible(name));
                }
                setGraphic(ArenaIcon.of("arena", context));
                description = text;
            } else if (row instanceof GameplayItem || row instanceof UIBranchItem) {
                setGraphic(ArenaIcon.of("arena", context));
                description = text;
            } else if (row instanceof TilemapItem item) {
                var arena = owner(row);
                if (sceneView != null && arena != null && arena.loaded) {
                    var name = arena.file.name();
                    var id = item.map.id().toString();
                    boolean local = sceneView.isTilemapVisible(name, id);
                    configureVisibility(
                            "tilemap-visible-" + name + "-" + id,
                            local,
                            local && !sceneView.isTilemapsVisible(name),
                            () -> sceneView.toggleTilemapVisible(name, id));
                }
                setGraphic(ArenaIcon.of("object", context));
                description = text;
            } else if (row instanceof UIItem) {
                setGraphic(ArenaIcon.of("object", context));
                description = text;
            } else if (row instanceof ObjectItem item) {
                var arena = owner(item);
                if (sceneView != null && arena != null && arena.loaded) {
                    String name = arena.file.name();
                    var key = new SceneViewGeometry.Key(name, item.object.id());
                    boolean local = sceneView.isObjectVisible(name, item.object.id());
                    boolean inherited = local && !sceneView.isObjectEffectivelyVisible(key);
                    configureVisibility(
                            "object-visible-" + name + "-" + item.object.id(),
                            local,
                            inherited,
                            () -> sceneView.toggleObjectVisible(name, item.object.id()));
                }
                var link = item.object.prefab();
                setGraphic(
                        ArenaIcon.of(link != null && link.root() ? "prefab" : "object", context));
                description =
                        link == null
                                ? text
                                : text
                                        + " · "
                                        + context.text("arenas.prefab")
                                        + " · "
                                        + link.asset().name();
            } else {
                setGraphic(null);
            }
            fullName.setText(description);
            setTooltip(description == null ? null : fullName);
            setAccessibleText(description);
        }

        private void configureVisibility(
                String id, boolean visible, boolean inherited, Runnable action) {
            showVisibility = true;
            visibility.setId(id);
            String label =
                    context.text(
                            inherited
                                    ? "sceneView.inheritedHidden"
                                    : visible ? "sceneView.hide" : "sceneView.show");
            visibility.setAccessibleText(label);
            visibility.setTooltip(new Tooltip(label));
            String semantic = visible && !inherited ? "EYE" : "EYE_OFF";
            visibility.setGraphic(hierarchyIcon(semantic));
            visibility.setOnAction(event -> {
                if (!writing.get()) action.run();
            });
            requestLayout();
        }

        private StackPane hierarchyIcon(String semantic) {
            var icon = new javafx.scene.shape.SVGPath();
            icon.contentProperty()
                    .bind(
                            javafx.beans.binding.Bindings.createStringBinding(
                                    () ->
                                            p.studio.ui.javafx.components.PixelIcons.path(
                                                    semantic, context.settings().iconSet()),
                                    context.settingsProperty()));
            icon.setScaleX(.85);
            icon.setScaleY(.85);
            icon.getStyleClass().add("arena-visibility-icon");
            var holder = new StackPane(icon);
            holder.setMinSize(22, 22);
            holder.setPrefSize(22, 22);
            holder.setMaxSize(22, 22);
            return holder;
        }
    }

    private TreeItem<String> message(String key, Object... args) {
        var item = new TreeItem<String>();
        item.valueProperty()
                .bind(context.settingsProperty().map(settings -> context.text(key, args)));
        return item;
    }

    private <T> void read(Supplier<T> work, Consumer<T> success, Consumer<Throwable> error) {
        CompletableFuture.supplyAsync(work, worker)
                .whenCompleteAsync(
                        (value, failure) -> {
                            if (context.isClosed()) return;
                            if (failure == null) success.accept(value);
                            else
                                error.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                        },
                        Platform::runLater);
    }
}
