package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import p.studio.api.project.DocumentHistory;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.Prefab;
import p.studio.api.project.EditorScene.PrefabLink;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class PrefabsTab extends Tab {
    private final AppearanceContext context;
    private final Supplier<AppearanceContext> dialogs;
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final TreeView<GameObject> tree = new TreeView<>();
    private final PrefabCatalogue catalogue;
    private final GameObjectInspector inspector;
    private final PrefabView view;
    private final AuthoringLog authoring;
    private final java.util.Map<UUID, DocumentHistory> histories = new HashMap<>();
    private boolean syncingSelection;
    private Runnable sourceChanged = () -> {};
    private Prefab current;
    private GameObjectDocument document;
    private java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> behaviours =
            java.util.Map.of();
    private int loadRevision;
    private int catalogueRevision;
    private boolean writing;
    private Prefab pendingAsset;
    private String pendingNode;
    private boolean sourceRefreshPending;

    public PrefabsTab(
            AppearanceContext context,
            Supplier<AppearanceContext> dialogs,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report) {
        this.context = context;
        this.dialogs = dialogs;
        this.project = project;
        this.worker = worker;
        this.report = report;
        setId("prefabs-tab");
        setClosable(false);
        context.observe(() -> setText(context.text("prefabs.title")));
        inspector = new GameObjectInspector(context, dialogs, worker, report, true);
        inspector.onDraftCleared(() -> {
            if (sourceRefreshPending) refreshBehaviours();
        });
        project.glyphBanks().ifPresent(inspector::glyphBanks);
        view = new PrefabView(context, project, worker, report);
        authoring = new AuthoringLog(context, project, worker, report, true, view);
        view.onDiagnostics(authoring::setPrefab);
        authoring.onRefresh(() -> {
            if (document == null && current != null) open(current, null);
            else refreshCurrent();
        });
        authoring.onNavigate(issue -> {
            if (inspector.hasPendingEdits()) {
                authoring.draft();
                return;
            }
            if (current == null
                    || !current.id().toString().equals(issue.context())
                    || tree.getRoot() == null) return;
            var item =
                    issue.objectId() == null
                            ? tree.getRoot()
                            : find(tree.getRoot(), issue.objectId());
            if (item == null) {
                item = tree.getRoot();
                refreshCurrent();
            }
            for (var parent = item.getParent(); parent != null; parent = parent.getParent())
                parent.setExpanded(true);
            tree.getSelectionModel().clearSelection();
            tree.getSelectionModel().select(item);
            tree.scrollTo(tree.getRow(item));
        });
        view.onMove(this::moveFromView);
        view.onSelection(this::selectFromView);
        view.onHistory(this::history);
        view.onRowsChanged(tree::refresh);
        catalogue =
                new PrefabCatalogue(
                        context, this::create, this::remove, asset -> open(asset, null));
        tree.setId("prefab-source-tree");
        tree.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        tree.getStyleClass().add("arena-object-tree");
        tree.setMinSize(0, 0);
        tree.accessibleTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.hierarchy")));
        tree.setCellFactory(ignored -> new PrefabCell());
        tree.addEventFilter(
                javafx.scene.input.KeyEvent.KEY_PRESSED,
                event -> {
                    if ((event.getCode() == javafx.scene.input.KeyCode.DELETE
                                    || event.getCode() == javafx.scene.input.KeyCode.BACK_SPACE)
                            && !event.isAltDown()
                            && !event.isMetaDown()
                            && !event.isControlDown()
                            && !event.isShiftDown()) {
                        deleteObject();
                        event.consume();
                    }
                });
        tree.getSelectionModel()
                .getSelectedItems()
                .addListener(
                        (javafx.collections.ListChangeListener<TreeItem<GameObject>>)
                                change -> {
                                    if (syncingSelection || current == null) return;
                                    var keys =
                                            tree.getSelectionModel().getSelectedItems().stream()
                                                    .map(item ->
                                                            new SceneViewGeometry.Key(
                                                                    current.id().toString(),
                                                                    item.getValue().id()))
                                                    .toList();
                                    view.select(keys);
                                });
        tree.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, node) -> {
                    if (old != node && sourceRefreshPending) {
                        sourceRefreshPending = false;
                        Platform.runLater(this::refreshCurrent);
                    }
                    if (node == null || current == null) {
                        inspector.clear();
                        return;
                    }
                    var object = node.getValue();
                    inspector.show(
                            object,
                            current.name(),
                            node.getParent() == null ? null : node.getParent().getValue().id(),
                            document,
                            List.of(tree.getRoot().getValue()),
                            behaviours,
                            operation -> edit(object.id(), operation));
                });
        var navigation =
                new SplitPane(
                        ArenasTab.panel(context, "arenas.hierarchy", tree, commands()), catalogue);
        navigation.getStyleClass().add("studio-workspace-split");
        navigation.setOrientation(Orientation.VERTICAL);
        navigation.setDividerPositions(.56);
        var split =
                new ProjectSplit(
                        context,
                        project,
                        worker,
                        report,
                        ProjectLocalStudioState::prefabLayout,
                        ProjectLocalStudioState::withPrefabLayout,
                        authoring,
                        navigation,
                        ArenasTab.panel(context, "arenas.inspector", inspector, null));
        split.setId("prefab-workspace");
        split.addEventFilter(
                javafx.scene.input.KeyEvent.KEY_PRESSED,
                event -> {
                    if (!event.isShortcutDown() || event.getTarget() instanceof TextInputControl)
                        return;
                    if (event.getCode() == javafx.scene.input.KeyCode.Z) {
                        history(event.isShiftDown());
                        event.consume();
                    } else if (event.getCode() == javafx.scene.input.KeyCode.Y) {
                        history(true);
                        event.consume();
                    }
                });
        setContent(split);
        selectedProperty()
                .addListener((o, old, selected) -> {
                    if (selected) {
                        split.restore();
                        refreshCatalogue();
                    }
                });
    }

    public void onSourceChanged(Runnable changed) {
        sourceChanged = changed;
    }

    public void refreshBehaviours() {
        if (writing || inspector.hasPendingEdits()) {
            sourceRefreshPending = true;
            return;
        }
        sourceRefreshPending = false;
        refreshCurrent();
    }

    public void onOpenBehaviourSource(java.util.function.BiConsumer<String, String> open) {
        inspector.onOpenBehaviourSource(open);
    }

    public void open(PrefabLink link) {
        getTabPane().getSelectionModel().select(this);
        open(link.asset(), link.sourceId());
    }

    private void refreshCatalogue() {
        int revision = ++catalogueRevision;
        read(
                () -> project.prefabs().list(),
                assets -> {
                    if (revision != catalogueRevision) return;
                    catalogue.update(assets, current);
                    if (current != null && assets.contains(current)) {
                        refreshCurrent();
                        return;
                    }
                    if (assets.isEmpty()) clear();
                    else open(assets.getFirst(), null);
                });
    }

    private void refreshCurrent() {
        if (writing || document == null || current == null) return;
        var target = document;
        var asset = current;
        int revision = ++loadRevision;
        authoring.updating();
        readPrefab(
                revision,
                () -> readUpdated(target, asset),
                updated -> {
                    if (updated.failure() != null) {
                        reportReadFailure(updated.failure());
                        return;
                    }
                    var selected = selectedIds();
                    if (inspector.hasPendingEdits()) {
                        sourceRefreshPending = true;
                        return;
                    }
                    behaviours = updated.behaviours();
                    view.show(asset.id().toString(), updated.root(), updated.projection());
                    populate(updated.root(), selected);
                });
    }

    private void open(Prefab asset, String nodeId) {
        if (writing) {
            pendingAsset = asset;
            pendingNode = nodeId;
            return;
        }
        int revision = ++loadRevision;
        current = asset;
        authoring.setPrefabName(asset.name());
        document = null;
        catalogue.select(asset, true);
        tree.setRoot(null);
        inspector.clear();
        view.clear();
        authoring.clear();
        authoring.updating();
        record LoadedPrefab(
                GameObjectDocument document,
                GameObject root,
                SceneViewSnapshot.PrefabProjection projection,
                java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema>
                        behaviours) {}
        readPrefab(
                revision,
                () -> {
                    var target = project.prefabs().open(asset);
                    var root = readRoot(target);
                    var catalog = target.behaviourCatalog();
                    var projection =
                            SceneViewSnapshot.prefab(
                                    asset.id().toString(),
                                    root,
                                    target.bankOptions(),
                                    project.glyphBanks().orElse(null),
                                    catalog);
                    return new LoadedPrefab(target, root, projection, catalog);
                },
                loaded -> {
                    if (revision != loadRevision) return;
                    document = loaded.document();
                    behaviours = loaded.behaviours();
                    histories.computeIfAbsent(asset.id(), ignored -> new DocumentHistory(document));
                    view.show(asset.id().toString(), loaded.root(), loaded.projection());
                    populate(loaded.root(), nodeId);
                });
    }

    private void clear() {
        loadRevision++;
        current = null;
        authoring.setPrefabName(null);
        document = null;
        tree.setRoot(null);
        inspector.clear();
        view.clear();
        authoring.clear();
        catalogue.select(null, false);
    }

    private void populate(GameObject root, String focusId) {
        populate(root, focusId == null ? List.of() : List.of(focusId));
    }

    private void edit(String id, Supplier<List<GameObject>> operation) {
        edit(List.of(id), operation);
    }

    private MenuButton commands() {
        var menu = new MenuButton("", ArenaIcon.of("plus", context));
        menu.setId("prefab-commands");
        menu.getStyleClass().add("arena-commands");
        var tooltip = new Tooltip();
        menu.setTooltip(tooltip);
        context.observe(() -> {
            var title = context.text("arenas.actions");
            menu.setAccessibleText(title);
            tooltip.setText(title);
        });
        menu.setOnShowing(event -> menu.getItems().setAll(actions()));
        menu.getItems().setAll(actions());
        return menu;
    }

    private List<MenuItem> actions() {
        var item = ArenaMenus.action(context, "newObject", this::addObject);
        boolean single =
                !writing
                        && document != null
                        && tree.getSelectionModel().getSelectedItems().size() == 1;
        item.setDisable(!single);
        var delete = ArenaMenus.action(context, "delete", this::deleteObject);
        delete.setDisable(!single || tree.getSelectionModel().getSelectedItem() == tree.getRoot());
        return List.of(item, new SeparatorMenuItem(), delete);
    }

    private void deleteObject() {
        var selected = tree.getSelectionModel().getSelectedItem();
        var target = document;
        var asset = current;
        if (writing
                || target == null
                || asset == null
                || selected == null
                || selected.getParent() == null
                || tree.getSelectionModel().getSelectedItems().size() != 1) return;
        var object = selected.getValue();
        var parentId = selected.getParent().getValue().id();
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        var child =
                ArenaMenus.prepare(
                        dialog,
                        getTabPane().getScene().getWindow(),
                        dialogs.get(),
                        "delete",
                        "delete");
        dialog.setContentText(child.text("arenas.confirmDeleteObject", object.name()));
        var pane = dialog.getDialogPane();
        pane.setId("arena-delete-dialog");
        ((Button) pane.lookupButton(ButtonType.OK)).setDefaultButton(false);
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        dialog.setOnHidden(event -> {
            child.close();
            if (context.isClosed()
                    || dialog.getResult() != ButtonType.OK
                    || document != target
                    || !asset.equals(current)) return;
            edit(parentId, () -> target.remove(object.id()));
        });
        dialog.show();
    }

    private void addObject() {
        var selected = tree.getSelectionModel().getSelectedItem();
        var target = document;
        var asset = current;
        if (writing || selected == null || target == null || asset == null) return;
        var parentId = selected.getValue().id();
        var dialog = new TextInputDialog();
        var child =
                ArenaMenus.prepare(
                        dialog,
                        getTabPane().getScene().getWindow(),
                        dialogs.get(),
                        "newObject",
                        "create");
        dialog.setContentText(child.text("arenas.name"));
        dialog.getEditor().setId("arena-new-name");
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(dialog.getEditor().textProperty().map(String::isBlank));
        dialog.setOnHidden(event -> {
            child.close();
            if (context.isClosed()
                    || dialog.getResult() == null
                    || document != target
                    || !asset.equals(current)) return;
            var id = UUID.randomUUID().toString();
            var name = dialog.getResult().strip();
            edit(id, () -> target.add(parentId, id, name));
        });
        dialog.show();
    }

    private record UpdatedPrefab(
            GameObject root,
            SceneViewSnapshot.PrefabProjection projection,
            java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> behaviours,
            RuntimeException failure) {}

    private static final class SourceProblem extends RuntimeException {
        final String code;

        SourceProblem(String code, RuntimeException cause) {
            super(cause);
            this.code = code;
        }
    }

    private static GameObject readRoot(GameObjectDocument target) {
        try {
            var roots = target.load();
            if (roots.size() != 1)
                throw new GameObjectDocument.InvalidDocument("Expected exactly one prefab root");
            return roots.getFirst();
        } catch (RuntimeException failure) {
            var code = AuthoringIssue.documentFailure(failure);
            if (code != null) throw new SourceProblem(code, failure);
            throw failure;
        }
    }

    private void reportReadFailure(Throwable failure) {
        var code =
                failure instanceof SourceProblem problem
                        ? problem.code
                        : AuthoringIssue.documentFailure(failure);
        if (code != null && current != null) {
            authoring.setPrefab(
                    List.of(
                            new AuthoringIssue(
                                    current.id().toString(),
                                    null,
                                    null,
                                    code,
                                    null,
                                    null,
                                    null,
                                    "")));
        } else {
            authoring.unavailable();
            report.accept(failure);
        }
    }

    private UpdatedPrefab readUpdated(GameObjectDocument target, Prefab asset) {
        try {
            var root = readRoot(target);
            var catalog = target.behaviourCatalog();
            return new UpdatedPrefab(
                    root,
                    SceneViewSnapshot.prefab(
                            asset.id().toString(),
                            root,
                            target.bankOptions(),
                            project.glyphBanks().orElse(null),
                            catalog),
                    catalog,
                    null);
        } catch (RuntimeException failure) {
            return new UpdatedPrefab(null, null, null, failure);
        }
    }

    private void applyUpdated(
            int revision, Prefab asset, List<String> selected, UpdatedPrefab updated) {
        // The source write already succeeded, even if reloading its resources subsequently fails.
        sourceChanged.run();
        if (revision != loadRevision) return;
        if (updated.failure() != null) {
            reportReadFailure(updated.failure());
            return;
        }
        behaviours = updated.behaviours();
        view.show(asset.id().toString(), updated.root(), updated.projection());
        populate(updated.root(), selected);
    }

    private void edit(List<String> selected, Supplier<List<GameObject>> operation) {
        var target = document;
        var asset = current;
        if (target == null || asset == null) return;
        int revision = ++loadRevision;
        authoring.updating();
        var history = histories.get(asset.id());
        write(
                () -> {
                    history.execute(operation);
                    return readUpdated(target, asset);
                },
                updated -> applyUpdated(revision, asset, selected, updated));
    }

    private void history(boolean redo) {
        if (writing || document == null || current == null) return;
        var target = document;
        var asset = current;
        var history = histories.get(asset.id());
        var selected = selectedIds();
        int revision = ++loadRevision;
        authoring.updating();
        write(
                () -> {
                    if (redo) history.redo();
                    else history.undo();
                    return readUpdated(target, asset);
                },
                updated -> applyUpdated(revision, asset, selected, updated));
    }

    private List<String> selectedIds() {
        return tree.getSelectionModel().getSelectedItems().stream()
                .map(item -> item.getValue().id())
                .toList();
    }

    private void moveFromView(SceneViewCanvas.Move move) {
        if (writing || current == null || document == null || tree.getRoot() == null) return;
        var ids = new HashSet<String>();
        for (var key : move.objects())
            if (key.scene().equals(current.id().toString())) ids.add(key.object());
        var changes = new ArrayList<GameObjectDocument.PositionChange>();
        try {
            for (var key : move.objects()) {
                if (!key.scene().equals(current.id().toString())) continue;
                var item = find(tree.getRoot(), key.object());
                if (item == null) continue;
                var parents = new ArrayList<GameObjectDocument.PositionAncestor>();
                boolean parentSelected = false;
                for (var parent = item.getParent(); parent != null; parent = parent.getParent()) {
                    if (ids.contains(parent.getValue().id())) parentSelected = true;
                    parents.addFirst(new GameObjectDocument.PositionAncestor(parent.getValue()));
                }
                if (parentSelected) continue;
                var object = item.getValue();
                var next =
                        new EditorScene.Transform(
                                Math.addExact(object.transform().x(), move.dx()),
                                Math.addExact(object.transform().y(), move.dy()));
                changes.add(new GameObjectDocument.PositionChange(object, next, false, parents));
            }
        } catch (RuntimeException failure) {
            report.accept(failure);
            return;
        }
        if (!changes.isEmpty()) {
            var target = document;
            edit(
                    move.objects().stream().map(SceneViewGeometry.Key::object).toList(),
                    () -> target.movePositions(changes));
        }
    }

    private void selectFromView(List<SceneViewGeometry.Key> keys) {
        if (current == null || tree.getRoot() == null) return;
        syncingSelection = true;
        try {
            tree.getSelectionModel().clearSelection();
            for (var key : keys) {
                if (!key.scene().equals(current.id().toString())) continue;
                var item = find(tree.getRoot(), key.object());
                if (item != null) tree.getSelectionModel().select(item);
            }
        } finally {
            syncingSelection = false;
        }
    }

    private void populate(GameObject root, List<String> focusIds) {
        syncingSelection = true;
        try {
            var item = branch(root);
            tree.setRoot(item);
            for (String id : focusIds) {
                var selected = find(item, id);
                if (selected != null) tree.getSelectionModel().select(selected);
            }
            if (tree.getSelectionModel().isEmpty()) tree.getSelectionModel().select(item);
        } finally {
            syncingSelection = false;
        }
        view.select(
                tree.getSelectionModel().getSelectedItems().stream()
                        .map(item ->
                                new SceneViewGeometry.Key(
                                        current.id().toString(), item.getValue().id()))
                        .toList());
    }

    private void create() {
        var dialog = new TextInputDialog();
        var child =
                ArenaMenus.prepare(
                        dialog,
                        getTabPane().getScene().getWindow(),
                        dialogs.get(),
                        "createPrefab",
                        "create");
        dialog.setContentText(child.text("arenas.name"));
        dialog.getDialogPane().setId("prefab-create-dialog");
        dialog.getEditor().setId("prefab-new-name");
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(dialog.getEditor().textProperty().map(String::isBlank));
        dialog.setOnHidden(event -> {
            child.close();
            var name = dialog.getResult();
            if (!context.isClosed() && name != null)
                write(
                        () -> project.prefabs().create(name),
                        asset -> {
                            open(asset, null);
                            refreshCatalogue();
                        });
        });
        dialog.show();
    }

    private void remove(Prefab asset) {
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        var child =
                ArenaMenus.prepare(
                        dialog,
                        getTabPane().getScene().getWindow(),
                        dialogs.get(),
                        "delete",
                        "delete");
        dialog.setContentText(child.text("prefabs.confirmDelete", asset.name()));
        var pane = dialog.getDialogPane();
        pane.setId("prefab-delete-dialog");
        ((Button) pane.lookupButton(ButtonType.OK)).setDefaultButton(false);
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        dialog.setOnHidden(event -> {
            child.close();
            if (context.isClosed() || dialog.getResult() != ButtonType.OK) return;
            write(
                    () -> project.prefabs().remove(asset),
                    references -> {
                        if (!references.isEmpty()) {
                            report.accept(
                                    new IllegalStateException(
                                            context.text(
                                                    "prefabs.inUse",
                                                    asset.name(),
                                                    String.join(", ", references))));
                            return;
                        }
                        histories.remove(asset.id());
                        view.forget(asset.id().toString());
                        if (asset.equals(current)) clear();
                        refreshCatalogue();
                    });
        });
        dialog.show();
    }

    private <T> void write(Supplier<T> operation, Consumer<T> success) {
        if (writing) return;
        writing = true;
        getContent().setDisable(true);
        CompletableFuture.supplyAsync(operation, worker)
                .whenCompleteAsync(
                        (value, error) -> {
                            if (context.isClosed()) return;
                            writing = false;
                            getContent().setDisable(false);
                            if (error == null) success.accept(value);
                            else {
                                authoring.unavailable();
                                report.accept(error.getCause() == null ? error : error.getCause());
                            }
                            if (pendingAsset != null) {
                                var asset = pendingAsset;
                                var node = pendingNode;
                                pendingAsset = null;
                                pendingNode = null;
                                open(asset, node);
                            }
                            if (sourceRefreshPending) refreshBehaviours();
                        },
                        Platform::runLater);
    }

    private <T> void readPrefab(int revision, Supplier<T> operation, Consumer<T> success) {
        CompletableFuture.supplyAsync(operation, worker)
                .whenCompleteAsync(
                        (value, error) -> {
                            if (context.isClosed() || revision != loadRevision) return;
                            if (error == null) success.accept(value);
                            else {
                                reportReadFailure(
                                        error.getCause() == null ? error : error.getCause());
                            }
                        },
                        Platform::runLater);
    }

    private <T> void read(Supplier<T> operation, Consumer<T> success) {
        CompletableFuture.supplyAsync(operation, worker)
                .whenCompleteAsync(
                        (value, error) -> {
                            if (context.isClosed()) return;
                            if (error == null) success.accept(value);
                            else report.accept(error.getCause());
                        },
                        Platform::runLater);
    }

    private final class PrefabCell extends TreeCell<GameObject> {
        private final Button eye = new Button();
        private javafx.scene.layout.Region viewport;
        private boolean visible;

        PrefabCell() {
            eye.setManaged(false);
            eye.getStyleClass().add("arena-visibility-control");
            setOnContextMenuRequested(event -> {
                if (getTreeItem() == null) tree.getSelectionModel().clearSelection();
                else tree.getSelectionModel().clearAndSelect(tree.getRow(getTreeItem()));
                var menu = ArenaMenus.popup();
                menu.getItems().setAll(actions());
                menu.show(this, event.getScreenX(), event.getScreenY());
                event.consume();
            });
        }

        @Override
        protected void updateItem(GameObject object, boolean empty) {
            super.updateItem(object, empty);
            visible = !empty && object != null && current != null;
            if (!visible) {
                setText(null);
                setGraphic(null);
                getChildren().remove(eye);
                return;
            }
            setText(object.name());
            setGraphic(
                    ArenaIcon.of(getTreeItem() == tree.getRoot() ? "prefab" : "object", context));
            var key = new SceneViewGeometry.Key(current.id().toString(), object.id());
            boolean local = view.locallyVisible(object.id());
            boolean inherited = local && !view.effectivelyVisible(key);
            String text =
                    context.text(
                            inherited
                                    ? "sceneView.inheritedHidden"
                                    : local ? "sceneView.hide" : "sceneView.show");
            eye.setId("prefab-object-visible-" + object.id());
            eye.setAccessibleText(text);
            eye.setTooltip(new Tooltip(text));
            var glyph = new javafx.scene.shape.SVGPath();
            String semantic = local && !inherited ? "EYE" : "EYE_OFF";
            glyph.contentProperty()
                    .bind(
                            javafx.beans.binding.Bindings.createStringBinding(
                                    () ->
                                            p.studio.ui.javafx.components.PixelIcons.path(
                                                    semantic, context.settings().iconSet()),
                                    context.settingsProperty()));
            glyph.setScaleX(.85);
            glyph.setScaleY(.85);
            glyph.getStyleClass().add("arena-visibility-icon");
            var holder = new javafx.scene.layout.StackPane(glyph);
            holder.setMinSize(22, 22);
            holder.setPrefSize(22, 22);
            holder.setMaxSize(22, 22);
            eye.setGraphic(holder);
            eye.setOnAction(event -> view.toggleVisible(object.id()));
            requestLayout();
        }

        @Override
        protected void layoutChildren() {
            super.layoutChildren();
            if (!visible) return;
            if (eye.getParent() != this) getChildren().add(eye);
            eye.autosize();
            eye.setLayoutY(snapPositionY((getHeight() - eye.getHeight()) / 2));
            if (viewport == null) {
                for (var parent = getParent(); parent != null; parent = parent.getParent()) {
                    if (parent instanceof javafx.scene.layout.Region region
                            && region.getStyleClass().contains("clipped-container")) {
                        viewport = region;
                        eye.layoutXProperty()
                                .bind(
                                        region.widthProperty()
                                                .subtract(region.layoutXProperty())
                                                .subtract(eye.widthProperty()));
                        break;
                    }
                }
            }
            if (viewport == null) eye.setLayoutX(getWidth() - eye.getWidth());
        }
    }

    private static TreeItem<GameObject> branch(GameObject object) {
        var item = new TreeItem<>(object);
        item.getChildren().setAll(object.children().stream().map(PrefabsTab::branch).toList());
        item.setExpanded(true);
        return item;
    }

    private static TreeItem<GameObject> find(TreeItem<GameObject> item, String id) {
        if (item.getValue().id().equals(id)) return item;
        for (var child : item.getChildren()) {
            var match = find(child, id);
            if (match != null) return match;
        }
        return null;
    }
}
