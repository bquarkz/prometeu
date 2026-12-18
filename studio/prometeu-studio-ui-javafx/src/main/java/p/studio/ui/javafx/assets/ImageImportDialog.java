package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Window;
import javafx.util.StringConverter;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.ImageCropLayout;
import p.studio.api.assets.ImageLibrary;
import p.studio.ui.javafx.components.PaletteSwatch;
import p.studio.ui.javafx.i18n.Messages;
import p.studio.ui.javafx.i18n.StudioLanguage;

/** A modal draft: closing or cancelling cannot mutate the project. */
public final class ImageImportDialog extends Dialog<ImageLibrary.Source> {
    @FunctionalInterface
    interface Text {
        String apply(String key, Object... args);
    }

    private record Area(int x, int y, int width, int height) {
        Area(ImageLibrary.Crop crop) {
            this(crop.column(), crop.row(), crop.width(), crop.height());
        }
    }

    private final ImageLibrary.Source source;
    private final Text text;
    private final Set<String> used = new HashSet<>();
    private final Map<Area, ImageLibrary.Crop> originals = new HashMap<>();
    private final List<ImageLibrary.Crop> crops = new ArrayList<>();
    private final ComboBox<String> mode = new ComboBox<>();
    private final ComboBox<Integer> sizes = new ComboBox<>();
    private final ComboBox<Integer> heights = new ComboBox<>();
    private final Button divide = new Button();
    private final Label status = new Label();
    private final ButtonType confirm;
    private final ImageCropViewport viewport;
    private ImageCropLayout layout;
    private boolean saving;

    public ImageImportDialog(Window owner, ImageLibrary.Source source) {
        this(owner, source, List.of(), defaultText());
    }

    private static Text defaultText() {
        var messages = Messages.load(ignored -> {});
        return (key, args) -> messages.text(StudioLanguage.PORTUGUESE, key, args);
    }

    ImageImportDialog(
            Window owner, ImageLibrary.Source source, List<GlyphBanks.CropUse> uses, Text text) {
        this.source = source;
        this.text = text;
        initOwner(owner);
        setTitle(text.apply("assets.import"));
        setResizable(true);
        var pane = getDialogPane();
        pane.setId("image-import-dialog");
        confirm = new ButtonType(text.apply("import.confirm"), ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(confirm, ButtonType.CANCEL);
        for (var use : uses) used.addAll(use.cropIds());
        for (var crop : source.crops()) {
            var pixels = crop.pixels(source.tileSize());
            crops.add(pixels);
            originals.put(new Area(pixels), pixels);
        }
        mode.setId("import-mode");
        mode.getItems().addAll(text.apply("import.free"), text.apply("import.grid"));
        mode.getSelectionModel()
                .select(source.recipe() != null && source.recipe().mode().equals("grid") ? 1 : 0);
        sizes.setId("import-tile-size");
        sizes.getItems()
                .setAll(
                        java.util.stream.IntStream.rangeClosed(1, Math.max(1, source.width() / 8))
                                .map(i -> i * 8)
                                .boxed()
                                .toList());
        heights.getItems()
                .setAll(
                        java.util.stream.IntStream.rangeClosed(1, Math.max(1, source.height() / 8))
                                .map(i -> i * 8)
                                .boxed()
                                .toList());
        heights.setId("import-crop-height");
        sizes.setConverter(
                new StringConverter<>() {
                    @Override
                    public String toString(Integer size) {
                        return size == null ? "" : size.toString();
                    }

                    @Override
                    public Integer fromString(String value) {
                        throw new UnsupportedOperationException();
                    }
                });
        int initialSize = source.recipe() == null ? source.tileSize() : source.recipe().cellWidth();
        sizes.setValue(
                sizes.getItems().contains(initialSize) ? initialSize : sizes.getItems().getFirst());
        int initialHeight = source.recipe() == null ? initialSize : source.recipe().cellHeight();
        heights.setValue(
                heights.getItems().contains(initialHeight)
                        ? initialHeight
                        : heights.getItems().getFirst());
        sizes.setTooltip(new Tooltip(text.apply("import.sizeKeys")));
        var zoom = new Label();
        zoom.setId("import-zoom");
        viewport =
                new ImageCropViewport(
                        source,
                        used,
                        (x, y) -> layout.check(x, y, size(), height()) == null,
                        this::place,
                        scale -> zoom.setText(scale + "×"));
        divide.setId("import-divide");
        divide.setText(text.apply("import.divide"));
        divide.managedProperty().bind(divide.visibleProperty());
        divide.setOnAction(e -> divide());
        var clear = new Button(text.apply("import.clear"));
        clear.setId("import-clear");
        clear.setOnAction(e -> {
            crops.removeIf(c -> !used.contains(c.id()));
            update();
        });
        var swatches = new FlowPane(2, 2);
        for (String rgba : source.bitmap().rgba8888().stream().limit(64).toList()) {
            var color = Color.web("#" + rgba);
            var swatch = new PaletteSwatch(color, 14);
            String label =
                    color.getOpacity() == 0
                            ? text.apply("banks.transparent") + " · #" + rgba
                            : "#" + rgba;
            Tooltip.install(swatch, new Tooltip(label));
            swatches.getChildren().add(swatch);
        }
        status.setId("import-status");
        var content =
                new VBox(
                        12,
                        new Label(source.label()),
                        new HBox(8, mode, sizes, new Label("×"), heights, divide, clear, zoom),
                        viewport,
                        swatches,
                        status);
        VBox.setVgrow(viewport, Priority.ALWAYS);
        if (!uses.isEmpty()) {
            String banks =
                    String.join(", ", uses.stream().map(GlyphBanks.CropUse::bankAddress).toList());
            var linked = new Label(text.apply("import.usedCrops", used.size(), banks));
            linked.setId("import-used-crops");
            linked.setWrapText(true);
            content.getChildren().add(linked);
        }
        pane.setContent(content);
        mode.valueProperty().addListener((o, a, b) -> update());
        sizes.valueProperty().addListener((o, a, b) -> update());
        heights.valueProperty().addListener((o, a, b) -> update());
        pane.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (saving
                            || event.isAltDown()
                            || event.isShortcutDown()
                            || event.isControlDown()) return;
                    int index =
                            switch (event.getCode()) {
                                case DIGIT1, NUMPAD1 -> 0;
                                case DIGIT2, NUMPAD2 -> 1;
                                case DIGIT3, NUMPAD3 -> 2;
                                default -> -1;
                            };
                    if (index >= 0) {
                        int value = ImageCropLayout.TILE_SIZES.get(index);
                        sizes.setValue(value);
                        heights.setValue(value);
                        event.consume();
                    }
                });
        setResultConverter(button -> button == confirm ? draft() : null);
        update();
    }

    void onSave(Executor worker, Consumer<ImageLibrary.Source> save, Consumer<Throwable> report) {
        var pane = getDialogPane();
        pane.lookupButton(confirm)
                .addEventFilter(
                        ActionEvent.ACTION,
                        event -> {
                            event.consume();
                            if (saving) return;
                            var draft = draft();
                            saving = true;
                            pane.setDisable(true);
                            status.setText(text.apply("import.saving"));
                            try {
                                CompletableFuture.runAsync(() -> save.accept(draft), worker)
                                        .whenComplete((ignored, failure) ->
                                                Platform.runLater(() -> {
                                                    saving = false;
                                                    pane.setDisable(false);
                                                    if (failure == null) {
                                                        setResult(draft);
                                                        close();
                                                    } else {
                                                        Throwable cause = failure;
                                                        while (cause instanceof CompletionException
                                                                && cause.getCause() != null)
                                                            cause = cause.getCause();
                                                        if (cause
                                                                instanceof
                                                                GlyphBanks.CropInUse conflict)
                                                            status.setText(
                                                                    text.apply(
                                                                            "import.linkChanged",
                                                                            conflict
                                                                                    .bankAddress()));
                                                        else {
                                                            status.setText(
                                                                    text.apply(
                                                                            "import.saveFailed"));
                                                            report.accept(cause);
                                                        }
                                                    }
                                                }));
                            } catch (RejectedExecutionException failure) {
                                saving = false;
                                pane.setDisable(false);
                                status.setText(text.apply("import.saveFailed"));
                                report.accept(failure);
                            }
                        });
        setOnCloseRequest(event -> {
            if (saving) event.consume();
        });
    }

    private boolean free() {
        return mode.getSelectionModel().getSelectedIndex() == 0;
    }

    private int size() {
        return sizes.getValue();
    }

    private int height() {
        return heights.getValue();
    }

    private void place(int x, int y) {
        var problem = layout.check(x, y, size(), height());
        if (problem != null) {
            showProblem(problem);
            return;
        }
        crops.add(cropFor(new Area(x, y, size(), height()), originals));
        update();
    }

    private void divide() {
        int size = size(), height = height();
        if (source.width() % size != 0 || source.height() % height != 0) {
            showProblem(ImageCropLayout.Problem.GRID);
            return;
        }
        var previous = new HashMap<>(originals);
        for (var crop : crops) {
            if (used.contains(crop.id())
                    && (crop.width() != size
                            || crop.height() != height
                            || crop.column() % size != 0
                            || crop.row() % height != 0)) {
                status.setText(text.apply("import.usedGrid"));
                return;
            }
            previous.put(new Area(crop), crop);
        }
        crops.clear();
        for (int y = 0; y < source.height(); y += height)
            for (int x = 0; x < source.width(); x += size)
                crops.add(cropFor(new Area(x, y, size, height), previous));
        update();
    }

    private ImageLibrary.Crop cropFor(Area area, Map<Area, ImageLibrary.Crop> known) {
        var crop = known.get(area);
        return crop != null
                ? crop
                : new ImageLibrary.Crop(
                        UUID.randomUUID().toString(),
                        area.x(),
                        area.y(),
                        area.width(),
                        area.height());
    }

    private void update() {
        layout = new ImageCropLayout(source.width(), source.height());
        ImageCropLayout.Problem issue = null;
        for (var crop : crops) {
            var problem = layout.add(crop);
            if (issue == null) issue = problem;
        }
        if (!free() && issue == null)
            issue =
                    ImageCropLayout.checkGrid(
                            source.width(), source.height(), size(), height(), crops);
        divide.setVisible(!free());
        viewport.show(crops, size(), height(), free());
        getDialogPane().lookupButton(confirm).setDisable(issue != null);
        if (issue != null) showProblem(issue);
        else
            status.setText(
                    crops.size()
                            + " "
                            + text.apply("import.crops")
                            + " · "
                            + source.bitmap().rgba8888().size()
                            + " "
                            + text.apply("import.colors"));
    }

    private void showProblem(ImageCropLayout.Problem issue) {
        status.setText(
                text.apply(
                        switch (issue) {
                            case SIZE -> "import.invalidSize";
                            case OUTSIDE -> "import.outside";
                            case OVERLAP -> "import.overlap";
                            case GRID -> "import.invalidGrid";
                        }));
    }

    private ImageLibrary.Source draft() {
        return new ImageLibrary.Source(
                source.id(),
                source.path(),
                source.width(),
                source.height(),
                size(),
                crops,
                new ImageLibrary.Recipe("png", 1, free() ? "free" : "grid", size(), height()),
                source.bitmap(),
                source.displayName(),
                source.provenance(),
                source.sequence());
    }
}
