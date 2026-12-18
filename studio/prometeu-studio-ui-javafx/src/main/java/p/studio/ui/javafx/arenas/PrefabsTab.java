package p.studio.ui.javafx.arenas;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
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
    private Runnable sourceChanged = () -> {};
    private Prefab current;
    private GameObjectDocument document;
    private java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> behaviours =
            java.util.Map.of();
    private int loadRevision;
    private int catalogueRevision;
    private boolean writing;
    private PrefabLink pendingOpen;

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
        project.glyphBanks().ifPresent(inspector::glyphBanks);
        catalogue =
                new PrefabCatalogue(
                        context, this::create, this::remove, asset -> open(asset, null));
        tree.setId("prefab-source-tree");
        tree.getStyleClass().add("arena-object-tree");
        tree.setMinSize(0, 0);
        tree.accessibleTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.hierarchy")));
        tree.setCellFactory(view ->
                new TreeCell<>() {
                    @Override
                    protected void updateItem(GameObject object, boolean empty) {
                        super.updateItem(object, empty);
                        setText(empty || object == null ? null : object.name());
                        setGraphic(
                                empty || object == null
                                        ? null
                                        : ArenaIcon.of(
                                                getTreeItem() == tree.getRoot()
                                                        ? "prefab"
                                                        : "object",
                                                context));
                    }
                });
        tree.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, node) -> {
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
                new SplitPane(ArenasTab.panel(context, "arenas.hierarchy", tree, null), catalogue);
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
                        ArenasTab.workArea("prefab-work-area"),
                        navigation,
                        ArenasTab.panel(context, "arenas.inspector", inspector, null));
        split.setId("prefab-workspace");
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

    public void onOpenBehaviourSource(java.util.function.BiConsumer<String, String> open) {
        inspector.onOpenBehaviourSource(open);
    }

    public void open(PrefabLink link) {
        getTabPane().getSelectionModel().select(this);
        if (writing) pendingOpen = link;
        else open(link.asset(), link.sourceId());
    }

    private void refreshCatalogue() {
        int revision = ++catalogueRevision;
        read(
                () -> project.prefabs().list(),
                assets -> {
                    if (revision != catalogueRevision) return;
                    catalogue.update(assets, current);
                    if (current != null && assets.contains(current)) return;
                    if (assets.isEmpty()) clear();
                    else open(assets.getFirst(), null);
                });
    }

    private void open(Prefab asset, String nodeId) {
        int revision = ++loadRevision;
        current = asset;
        document = null;
        catalogue.select(asset, true);
        tree.setRoot(null);
        inspector.clear();
        record LoadedPrefab(
                GameObjectDocument document,
                GameObject root,
                java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema>
                        behaviours) {}
        read(
                () -> {
                    var target = project.prefabs().open(asset);
                    return new LoadedPrefab(
                            target, target.load().getFirst(), target.behaviourCatalog());
                },
                loaded -> {
                    if (revision != loadRevision) return;
                    document = loaded.document();
                    behaviours = loaded.behaviours();
                    populate(loaded.root(), nodeId);
                });
    }

    private void clear() {
        loadRevision++;
        current = null;
        document = null;
        tree.setRoot(null);
        inspector.clear();
        catalogue.select(null, false);
    }

    private void populate(GameObject root, String focusId) {
        var item = branch(root);
        tree.setRoot(item);
        var selected = find(item, focusId);
        tree.getSelectionModel().select(selected == null ? item : selected);
    }

    private void edit(String id, Supplier<List<GameObject>> operation) {
        int revision = loadRevision;
        var target = document;
        record EditedPrefab(
                List<GameObject> roots,
                java.util.Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema>
                        behaviours) {}
        write(
                () -> new EditedPrefab(operation.get(), target.behaviourCatalog()),
                edited -> {
                    sourceChanged.run();
                    if (revision == loadRevision) {
                        behaviours = edited.behaviours();
                        populate(edited.roots().getFirst(), id);
                    }
                });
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
                            else report.accept(error.getCause());
                            if (pendingOpen != null) {
                                var link = pendingOpen;
                                pendingOpen = null;
                                open(link.asset(), link.sourceId());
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
