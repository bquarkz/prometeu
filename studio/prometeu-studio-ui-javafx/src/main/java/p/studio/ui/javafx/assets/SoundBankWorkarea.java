package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.studio.api.assets.SoundBanks;
import p.studio.api.assets.WavLibrary;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

final class SoundBankWorkarea extends BorderPane {
    private final ListView<SoundBanks.Layer> layers = new ListView<>();
    private final WorkspaceHost preview = new WorkspaceHost("sound-layer");
    private final WavPlayer player;
    private final WavLibrary waves;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private SoundBanks.Bank bank;
    private long selection;
    private List<SoundBanks.Layer> baseline = List.of();
    private final SimpleBooleanProperty dirty = new SimpleBooleanProperty();
    private boolean moving;

    SoundBankWorkarea(
            AppearanceContext context,
            WavLibrary waves,
            Executor worker,
            Consumer<Throwable> report,
            Consumer<SoundBanks.Layer> toggleInclusion,
            Runnable saveOrder,
            Runnable cancelOrder,
            Runnable changed) {
        this.waves = waves;
        this.worker = worker;
        this.report = report;
        player = new WavPlayer(context, worker, report);
        setId("sound-bank-workarea");
        layers.setId("sound-bank-layers");
        layers.getStyleClass().add("asset-list");
        var empty = new Label();
        context.bindText(empty, "banks.sound.empty");
        layers.setPlaceholder(empty);
        layers.setCellFactory(view ->
                new ListCell<>() {
                    private final Label index = new Label(),
                            title = new Label(),
                            codec = new Label(),
                            loop = new Label();
                    private final Label address = new Label();
                    private final VBox body = new VBox(1, title, address);
                    private final Button inclusion = new Button();
                    private final HBox row = new HBox(10, index, body, codec, loop, inclusion);

                    {
                        HBox.setHgrow(body, Priority.ALWAYS);
                        body.setMinWidth(0);
                        body.setMaxWidth(Double.MAX_VALUE);
                        inclusion
                                .getStyleClass()
                                .addAll("bank-property-toggle", "sound-layer-inclusion");
                        inclusion.disableProperty().bind(dirty);
                        inclusion.setOnAction(event -> {
                            if (getItem() != null) toggleInclusion.accept(getItem());
                        });
                        row.setAlignment(Pos.CENTER_LEFT);
                        index.getStyleClass().addAll("bank-tree-chip", "bank-chip-subtype");
                        codec.getStyleClass().addAll("bank-tree-chip", "bank-chip-preload");
                        address.getStyleClass().add("sound-layer-address");
                    }

                    @Override
                    protected void updateItem(SoundBanks.Layer item, boolean empty) {
                        super.updateItem(item, empty);
                        if (empty || item == null || bank == null) {
                            setGraphic(null);
                            return;
                        }
                        index.setText(item.included() ? Integer.toString(item.index()) : "—");
                        BuildParticipation.show(inclusion, context, item.included());
                        title.setText(item.path());
                        address.setText(bank.address() + "/sound:" + item.publicName());
                        codec.setText(item.codec());
                        loop.setText(
                                item.loopStart() < 0
                                        ? ""
                                        : "↻ " + item.loopStart() + "–" + item.loopEnd());
                        setGraphic(row);
                        setAccessibleText(title.getText() + " " + address.getText());
                    }
                });
        layers.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, layer) -> {
                    if (!moving) select(layer);
                });
        // Give the stack and waveform independent space; the list virtualizes long banks.
        var layout = new VBox(8, layers, preview);
        VBox.setVgrow(layers, Priority.ALWAYS);
        VBox.setVgrow(preview, Priority.ALWAYS);
        layers.setPrefHeight(240);
        preview.setPrefHeight(160);
        layout.setPadding(new Insets(8, 0, 0, 0));
        setCenter(layout);
        var save = command(context, "save", "banks.saveAtlas", CodeIcon.SAVE, saveOrder);
        var cancel =
                command(context, "cancel", "banks.cancelAtlas", CodeIcon.CLOSE_TAB, cancelOrder);
        var up = command(context, "up", "arenas.moveUp", CodeIcon.MOVE_UP, () -> move(-1));
        var down = command(context, "down", "arenas.moveDown", CodeIcon.MOVE_DOWN, () -> move(1));
        save.disableProperty().bind(dirty.not());
        cancel.disableProperty().bind(dirty.not());
        var index = layers.getSelectionModel().selectedIndexProperty();
        up.disableProperty().bind(index.lessThanOrEqualTo(0));
        down.disableProperty()
                .bind(
                        index.lessThan(0)
                                .or(
                                        index.add(1)
                                                .greaterThanOrEqualTo(
                                                        javafx.beans.binding.Bindings.size(
                                                                layers.getItems()))));
        var commit = new HBox(save, cancel);
        var order = new HBox(up, down);
        commit.getStyleClass().add("code-toolbar-group");
        order.getStyleClass().add("code-toolbar-group");
        var toolbar = new HBox(6, commit, order);
        toolbar.getStyleClass().addAll("code-toolbar", "bank-toolbar");
        setBottom(toolbar);
        dirty.addListener((o, old, value) -> changed.run());
        context.onClose(this::clear);
    }

    private static Button command(
            AppearanceContext context, String id, String label, CodeIcon icon, Runnable action) {
        var button = new Button();
        button.setId("sound-bank-" + id);
        StudioIconButton.configure(button, icon, context, label);
        button.setOnAction(e -> action.run());
        return button;
    }

    private void move(int delta) {
        int from = layers.getSelectionModel().getSelectedIndex(), to = from + delta;
        var rows = layers.getItems();
        if (from < 0 || to < 0 || to >= rows.size()) return;
        var selected = rows.get(from);
        var adjacent = rows.get(to);
        boolean swapIndices = selected.included() && adjacent.included();
        moving = true;
        try {
            rows.set(from, swapIndices ? adjacent.withIndex(selected.index()) : adjacent);
            rows.set(to, swapIndices ? selected.withIndex(adjacent.index()) : selected);
            layers.getSelectionModel().select(to);
            layers.scrollTo(to);
        } finally {
            moving = false;
        }
        dirty.set(!baseline.equals(rows));
    }

    boolean dirty() {
        return dirty.get();
    }

    List<String> expectedOrder() {
        return baseline.stream().map(SoundBanks.Layer::id).toList();
    }

    List<String> order() {
        return layers.getItems().stream().map(SoundBanks.Layer::id).toList();
    }

    void saved() {
        baseline = List.copyOf(layers.getItems());
        dirty.set(false);
    }

    void cancel() {
        if (!dirty()) return;
        var selected = layers.getSelectionModel().getSelectedItem();
        moving = true;
        try {
            layers.getItems().setAll(baseline);
            if (selected != null)
                baseline.stream()
                        .filter(layer -> layer.id().equals(selected.id()))
                        .findFirst()
                        .ifPresent(layer -> {
                            layers.getSelectionModel().select(layer);
                            layers.scrollTo(layer);
                        });
        } finally {
            moving = false;
        }
        dirty.set(false);
    }

    void show(SoundBanks.Bank selected, List<SoundBanks.Layer> rows) {
        var previous = selected.equals(bank) ? layers.getSelectionModel().getSelectedItem() : null;
        baseline = List.copyOf(rows);
        dirty.set(false);
        bank = selected;
        layers.getItems().setAll(rows);
        if (previous != null)
            for (var layer : rows) {
                if (previous.id().equals(layer.id())) {
                    layers.getSelectionModel().select(layer);
                    return;
                }
            }
        if (!rows.isEmpty()) layers.getSelectionModel().selectFirst();
    }

    void clear() {
        bank = null;
        baseline = List.of();
        dirty.set(false);
        layers.getItems().clear();
        select(null);
    }

    private void select(SoundBanks.Layer layer) {
        long ticket = ++selection;
        player.clear();
        preview.clear();
        if (layer == null || waves == null) return;
        preview.loading();
        CompletableFuture.supplyAsync(
                        () ->
                                layer.sourceId() == null
                                        ? waves.bankLocalPreview(layer.path())
                                        : waves.preview(layer.sourceId()),
                        worker)
                .whenComplete((loaded, failure) ->
                        Platform.runLater(() -> {
                            if (ticket != selection) return;
                            if (failure != null) {
                                preview.clear();
                                report.accept(failure);
                                return;
                            }
                            player.load(
                                    loaded.waveform(),
                                    () ->
                                            layer.sourceId() == null
                                                    ? waves.bankLocalAudition(layer.path())
                                                    : waves.openAudition(layer.sourceId()));
                            preview.show(null, player);
                        }));
    }
}
