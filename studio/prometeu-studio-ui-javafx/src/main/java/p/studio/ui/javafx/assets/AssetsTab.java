package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.assets.AssetWorkarea.Item;

public final class AssetsTab extends Tab {
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final BorderPane pane = new BorderPane();
    private final ReadOnlyStringWrapper footerInformation = new ReadOnlyStringWrapper("");
    private final HBox layout = new HBox();
    private final ListView<Item> sources = new ListView<>();
    private final WorkspaceHost workspace = new WorkspaceHost("assets");
    private final ScrollPagination<Key, Item> pages;
    private final ImageAssetWorkarea images;
    private final WavAssetWorkarea waves;
    private final List<AssetWorkarea> types;
    private final Map<Key, Integer> rows = new HashMap<>();

    private record Key(AssetWorkarea type, String id) {}

    private record Preview(Item item, Supplier<Runnable> prepare) {}

    private AssetWorkarea active;
    private Preview pending;
    private boolean indexing, indexed, reading, filling;
    private final BooleanProperty writing = new SimpleBooleanProperty();
    private Consumer<p.studio.api.assets.SoundBanks.Bank> openSoundBank = bank -> {};
    private Consumer<GlyphBanks.Bank> openBank = bank -> {};
    private Runnable banksChanged = () -> {};

    public AssetsTab(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report) {
        this.worker = worker;
        this.report = report;
        images =
                project.images()
                        .map(library ->
                                new ImageAssetWorkarea(
                                        this, context, project, library, worker, report))
                        .orElse(null);
        waves =
                project.waves()
                        .map(library ->
                                new WavAssetWorkarea(
                                        this,
                                        library,
                                        project.soundBanks().orElse(null),
                                        context,
                                        worker,
                                        report))
                        .orElse(null);
        types =
                java.util.stream.Stream.<AssetWorkarea>of(images, waves)
                        .filter(Objects::nonNull)
                        .toList();
        setId("assets-tab");
        setClosable(false);
        var importButton = new Button();
        importButton.setId("assets-import");
        if (types.isEmpty()) importButton.setDisable(true);
        else importButton.disableProperty().bind(writing);
        context.observe(() -> {
            setText(context.text("assets.title"));
            importButton.setText(context.text("assets.import"));
        });
        importButton.setOnAction(e -> {
            var chooser = new javafx.stage.FileChooser();
            chooser.setTitle(context.text("assets.import"));
            var filters = chooser.getExtensionFilters();
            if (images != null && waves != null)
                filters.add(
                        new javafx.stage.FileChooser.ExtensionFilter(
                                "PNG / WAV", "*.png", "*.PNG", "*.wav", "*.WAV"));
            if (images != null)
                filters.add(new javafx.stage.FileChooser.ExtensionFilter("PNG", "*.png", "*.PNG"));
            if (waves != null)
                filters.add(new javafx.stage.FileChooser.ExtensionFilter("WAV", "*.wav", "*.WAV"));
            chooser.setInitialDirectory(project.projectReference().rootPath().toFile());
            var file = chooser.showOpenDialog(pane.getScene().getWindow());
            if (file == null) return;
            if (waves != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".wav"))
                waves.importFile(file.toPath());
            else if (images != null) images.importPng(file.toPath());
        });
        sources.setId("assets-sources");
        sources.getStyleClass().addAll("studio-root", "asset-list");
        pages = new ScrollPagination<>("assets-list-loading", worker, report);
        sources.setCellFactory(view ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(Item item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(empty || item == null ? null : item.path());
                        if (!empty && item != null && item.path() == null)
                            pages.request(getIndex());
                    }
                });
        sources.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, previous, item) -> {
                    if (!filling)
                        select(item, item == null ? null : () -> item.type().prepare(item));
                });
        var progress = new ProgressIndicator();
        progress.setId("assets-operation-progress");
        progress.setMaxSize(20, 20);
        progress.visibleProperty().bind(writing);
        progress.managedProperty().bind(writing);
        var drafts = new Button();
        drafts.setId("assets-review-drafts");
        context.bindText(drafts, "assets.reviewDrafts");
        drafts.setDisable(images == null || project.imageDrafts().isEmpty());
        drafts.setOnAction(event -> images.reviewDrafts());
        var controls = new HBox(8, importButton, drafts, pages.indicator(), progress);
        var list = new VBox(8, controls, sources);
        VBox.setVgrow(sources, Priority.ALWAYS);
        sizeSidebar(list);
        HBox.setHgrow(workspace, Priority.ALWAYS);
        layout.setId("assets-layout");
        layout.getChildren().addAll(list, workspace);
        pane.setCenter(layout);
        pane.setPadding(new Insets(12));
        setContent(pane);
        selectedProperty()
                .addListener((o, old, selected) -> {
                    if (!selected && waves != null && active == waves) waves.stop();
                    if (selected && !indexed) openIndex();
                    if (selected && active == images && images != null) images.requestChoices();
                });
    }

    void sizeSidebar(Region sidebar) {
        var width = layout.widthProperty().multiply(.25);
        sidebar.prefWidthProperty().bind(width);
        sidebar.setMinWidth(Region.USE_PREF_SIZE);
        sidebar.setMaxWidth(Region.USE_PREF_SIZE);
    }

    private void openIndex() {
        if (indexing) return;
        indexing = true;
        submit(
                () -> {
                    var catalogs = new LinkedHashMap<AssetWorkarea, AssetWorkarea.Catalog>();
                    for (var type : types) catalogs.put(type, type.openCatalog());
                    return catalogs;
                },
                (catalogs, failure) -> {
                    indexing = false;
                    if (failure != null) {
                        report.accept(failure);
                        return;
                    }
                    indexed = true;
                    var keys = new ArrayList<Key>();
                    catalogs.forEach((type, catalog) ->
                            catalog.ids().forEach(id -> keys.add(new Key(type, id))));
                    var confirmed = List.copyOf(sources.getItems());
                    var selected = sources.getSelectionModel().getSelectedItem();
                    filling = true;
                    try {
                        rows.clear();
                        var items = new ArrayList<Item>();
                        for (var key : keys) {
                            rows.put(key, items.size());
                            items.add(new Item(key.type(), key.id(), null));
                        }
                        sources.getItems().setAll(items);
                        for (var item : confirmed) putItem(item);
                        if (selected != null)
                            sources.getSelectionModel()
                                    .select(
                                            rows.get(new Key(selected.type(), selected.id()))
                                                    .intValue());
                    } finally {
                        filling = false;
                    }
                    pages.reset(
                            keys,
                            page -> {
                                var ids = new LinkedHashMap<AssetWorkarea, List<String>>();
                                for (var key : page)
                                    ids.computeIfAbsent(key.type(), unused -> new ArrayList<>())
                                            .add(key.id());
                                var items = new ArrayList<Item>();
                                ids.forEach((type, group) ->
                                        items.addAll(catalogs.get(type).reader().apply(group)));
                                return items;
                            },
                            items -> {
                                filling = true;
                                try {
                                    for (var item : items) {
                                        int row = rows.get(new Key(item.type(), item.id()));
                                        if (sources.getItems().get(row).path() == null)
                                            sources.getItems().set(row, item);
                                    }
                                } finally {
                                    filling = false;
                                }
                            });
                    pages.request(0);
                });
    }

    private void select(Item item, Supplier<Runnable> prepare) {
        footerInformation.set("");
        if (active != null) active.clear();
        active = item == null ? null : item.type();
        pending = item == null ? null : new Preview(item, prepare);
        if (item == null) {
            workspace.clear();
            return;
        }
        workspace.loading();
        if (!reading) loadPreview();
    }

    private void loadPreview() {
        var request = pending;
        pending = null;
        reading = true;
        submit(
                request.prepare(),
                (display, failure) -> {
                    reading = false;
                    if (pending != null) {
                        loadPreview();
                        return;
                    }
                    if (active == null) return;
                    if (failure != null) {
                        workspace.clear();
                        report.accept(failure);
                        return;
                    }
                    workspace.show(null, request.item().type().view());
                    try {
                        display.run();
                    } catch (RuntimeException error) {
                        workspace.clear();
                        report.accept(error);
                    }
                });
    }

    // Confirmed imports may be outside the pages visited so far.
    void showConfirmed(Item item, Supplier<Runnable> prepare) {
        updateItem(item);
        select(item, prepare);
    }

    void updateItem(Item item) {
        filling = true;
        try {
            sources.getSelectionModel().select(putItem(item));
        } finally {
            filling = false;
        }
    }

    private int putItem(Item item) {
        var items = sources.getItems();
        int index = rows.computeIfAbsent(new Key(item.type(), item.id()), unused -> items.size());
        if (index == items.size()) items.add(item);
        else if (!items.get(index).equals(item)) items.set(index, item);
        return index;
    }

    public ReadOnlyStringProperty footerInformationProperty() {
        return footerInformation.getReadOnlyProperty();
    }

    void setFooterInformation(String information) {
        footerInformation.set(information);
    }

    public void onOpenBank(Consumer<GlyphBanks.Bank> handler) {
        openBank = handler;
    }

    public void onOpenSoundBank(Consumer<p.studio.api.assets.SoundBanks.Bank> handler) {
        openSoundBank = handler;
    }

    void openSoundBank(p.studio.api.assets.SoundBanks.Bank bank) {
        openSoundBank.accept(bank);
    }

    void openBank(GlyphBanks.Bank bank) {
        openBank.accept(bank);
    }

    public void onBanksChanged(Runnable changed) {
        banksChanged = changed;
    }

    void invalidateBanks() {
        banksChanged.run();
    }

    public void banksChanged() {
        if (images != null) images.refreshBanks();
        if (waves != null) waves.refreshBanks();
    }

    boolean writing() {
        return writing.get();
    }

    <T> void run(Supplier<T> operation, Consumer<T> done) {
        run(pane, operation, done);
    }

    void appendToBank(Runnable operation, Runnable done) {
        run(
                workspace,
                () -> {
                    operation.run();
                    return true;
                },
                ignored -> done.run());
    }

    private <T> void run(Region controls, Supplier<T> operation, Consumer<T> done) {
        if (writing()) return;
        writing.set(true);
        controls.setDisable(true);
        submit(
                operation,
                (value, failure) -> {
                    writing.set(false);
                    controls.setDisable(false);
                    if (failure != null) report.accept(failure);
                    else done.accept(value);
                    if (images != null) images.requestChoices();
                });
    }

    private <T> void submit(Supplier<T> operation, BiConsumer<T, Throwable> done) {
        try {
            CompletableFuture.supplyAsync(operation, worker)
                    .whenComplete(
                            (value, error) -> Platform.runLater(() -> done.accept(value, error)));
        } catch (RejectedExecutionException error) {
            done.accept(null, error);
        }
    }
}
