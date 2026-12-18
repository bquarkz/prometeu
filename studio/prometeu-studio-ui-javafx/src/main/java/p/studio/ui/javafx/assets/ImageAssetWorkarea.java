package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.FileChooser;
import p.assets.AssetNamespace;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;

final class ImageAssetWorkarea implements AssetWorkarea {
    private final AssetsTab browser;
    private final AppearanceContext context;
    private final ProjectSession project;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final ImageLibrary library;
    private final Canvas canvas = new Canvas();
    private final Rectangle selectionArea = new Rectangle();
    private Point2D selectionStart;
    private final ListView<GlyphBanks.Bank> uses;
    private final Button selectAll, selectNone, selectUsed;
    private Set<String> usedCropIds = Set.of();
    private final BorderPane pane = new BorderPane();
    private ImageLibrary.Source current;
    private Image image;
    private String selectionOwner;
    private boolean readingChoices, choicesDirty, originalAvailable;
    private long choicesVersion;
    private final Set<String> selected = new LinkedHashSet<>();
    private final AssetToolbar<GlyphBanks.Bank> tools;
    private final Button create;
    private final Button locate;
    private final Button editComposition;
    private double scale = 2;

    ImageAssetWorkarea(
            AssetsTab browser,
            AppearanceContext context,
            ProjectSession project,
            ImageLibrary library,
            Executor worker,
            Consumer<Throwable> report) {
        this.browser = browser;
        this.context = context;
        this.project = project;
        this.library = library;
        this.worker = worker;
        this.report = report;
        pane.setId("assets-image-workarea");
        pane.setMinWidth(0);
        var assetsRoot = project.projectReference().rootPath().resolve("assets");
        tools = new AssetToolbar<>(context, bank -> bank.address(assetsRoot), this::append);
        var refresh = tools.refresh;
        create = tools.create;
        refresh.setOnAction(event -> {
            if (current == null) return;
            String id = current.id();
            browser.run(
                    () -> {
                        var banks = project.glyphBanks();
                        if (banks.isEmpty()) return library.reimport(id);
                        banks.get().reimport(id);
                        return library.get(id);
                    },
                    source -> {
                        browser.invalidateBanks();
                        replace(source);
                    });
        });
        context.observe(this::updateFooter);
        var sidebar =
                new AssetUsesPane<GlyphBanks.Bank>(
                        browser,
                        context,
                        bank ->
                                bank.address(
                                        project.projectReference().rootPath().resolve("assets")),
                        browser::openBank);
        uses = sidebar.banks;
        selectionArea.setManaged(false);
        selectionArea.setMouseTransparent(true);
        selectionArea.setVisible(false);
        selectionArea.getStyleClass().add("assets-selection-area");
        var scroll = new ScrollPane(new Pane(canvas, selectionArea));
        scroll.setPannable(true);
        scroll.setMinWidth(0);
        BorderPane.setMargin(scroll, new Insets(0, 12, 0, 0));
        var content = new BorderPane(scroll);
        content.setMinWidth(0);
        content.setRight(sidebar);
        selectAll =
                tools.selectionCommand(
                        "assets-select-all", "assets.selectAll", CodeIcon.SELECT_ALL);
        selectAll.setOnAction(event -> selectCrops(crop -> true));
        selectNone =
                tools.selectionCommand(
                        "assets-select-none", "assets.selectNone", CodeIcon.SELECT_NONE);
        selectNone.setOnAction(event -> selectCrops(crop -> false));
        selectUsed =
                tools.selectionCommand(
                        "assets-select-used", "assets.selectUsed", CodeIcon.SELECT_USED);
        selectUsed.setDisable(true);
        selectUsed.setOnAction(event -> selectCrops(crop -> usedCropIds.contains(crop.id())));
        create.setOnAction(e -> {
            if (current == null || selected.isEmpty()) return;
            tools.bankName(AssetNamespace.GLYPH_BANK)
                    .ifPresent(name -> {
                        var typeDialog =
                                new Dialog<
                                        p.studio.api.assets.metadata
                                                .AssetStudioGlyphSpecialization>();
                        typeDialog.initOwner(pane.getScene().getWindow());
                        typeDialog.setTitle(context.text("banks.properties.subtype"));
                        var choice =
                                new ComboBox<
                                        p.studio.api.assets.metadata
                                                .AssetStudioGlyphSpecialization>();
                        choice.getItems()
                                .addAll(
                                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                                .SPRITES,
                                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                                .UI,
                                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                                .TILESET);
                        choice.setConverter(
                                new javafx.util.StringConverter<>() {
                                    public String toString(
                                            p.studio.api.assets.metadata
                                                            .AssetStudioGlyphSpecialization
                                                    value) {
                                        return value == null
                                                ? ""
                                                : context.text(
                                                        "banks.specialization."
                                                                + value.manifestValue());
                                    }

                                    public p.studio.api.assets.metadata
                                                    .AssetStudioGlyphSpecialization
                                            fromString(String value) {
                                        return null;
                                    }
                                });
                        var accept =
                                new ButtonType(
                                        context.text("banks.add"), ButtonBar.ButtonData.OK_DONE);
                        typeDialog
                                .getDialogPane()
                                .getButtonTypes()
                                .addAll(accept, ButtonType.CANCEL);
                        typeDialog.getDialogPane().setContent(choice);
                        typeDialog
                                .getDialogPane()
                                .lookupButton(accept)
                                .disableProperty()
                                .bind(choice.valueProperty().isNull());
                        typeDialog.setResultConverter(
                                button -> button == accept ? choice.getValue() : null);
                        var selectedType = typeDialog.showAndWait();
                        if (selectedType.isEmpty()) return;
                        var id = current.id();
                        var ids = List.copyOf(selected);
                        browser.run(
                                () ->
                                        project.glyphBanks()
                                                .orElseThrow()
                                                .create(name, id, ids, selectedType.orElseThrow()),
                                bank -> {
                                    browser.invalidateBanks();
                                    refreshBanks();
                                });
                    });
        });
        var edit = tools.sourceCommand("assets-edit-import", "assets.editImport", CodeIcon.EDIT);
        edit.setOnAction(e -> {
            if (current != null) openImport(null, current);
        });
        editComposition =
                tools.sourceCommand(
                        "assets-edit-composition", "assets.editComposition", CodeIcon.EDIT);
        editComposition.setDisable(true);
        editComposition.setOnAction(event -> {
            if (current == null || current.sequence() == null) return;
            var source = current;
            var drafts = project.imageDrafts().orElseThrow();
            browser.run(
                    () ->
                            drafts.create(
                                    source.label(),
                                    source.provenance(),
                                    source.sequence().composition()),
                    draft -> showDraft(drafts, draft));
        });
        locate = tools.sourceCommand("assets-locate-origin", "assets.locateOrigin", CodeIcon.OPEN);
        locate.setOnAction(e -> {
            if (current == null) return;
            var chooser = new FileChooser();
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG", "*.png"));
            var file = chooser.showOpenDialog(browser.getContent().getScene().getWindow());
            if (file != null) {
                var id = current.id();
                browser.run(
                        () -> {
                            library.relocate(id, file.toPath());
                            return library.get(id);
                        },
                        this::replace);
            }
        });
        pane.setCenter(content);
        pane.setTop(tools);
        canvas.setId("assets-grid");
        canvas.setOnMousePressed(event -> {
            if (event.getButton() != MouseButton.PRIMARY || current == null || browser.writing())
                return;
            selectionStart = new Point2D(event.getX(), event.getY());
            selectionArea.setVisible(false);
            event.consume();
        });
        canvas.setOnMouseDragged(event -> {
            if (selectionStart == null || !event.isPrimaryButtonDown()) return;
            double x = Math.clamp(event.getX(), 0, canvas.getWidth());
            double y = Math.clamp(event.getY(), 0, canvas.getHeight());
            if (selectionArea.isVisible() || selectionStart.distance(x, y) >= 3) {
                selectionArea.setX(Math.min(selectionStart.getX(), x));
                selectionArea.setY(Math.min(selectionStart.getY(), y));
                selectionArea.setWidth(Math.abs(x - selectionStart.getX()));
                selectionArea.setHeight(Math.abs(y - selectionStart.getY()));
                selectionArea.setVisible(true);
            }
            event.consume();
        });
        canvas.setOnMouseReleased(event -> {
            if (event.getButton() != MouseButton.PRIMARY || selectionStart == null) return;
            var start = selectionStart;
            boolean dragged = selectionArea.isVisible();
            selectionStart = null;
            selectionArea.setVisible(false);
            if (current != null && !browser.writing()) {
                double x = dragged ? event.getX() : start.getX();
                double y = dragged ? event.getY() : start.getY();
                toggleArea(start, x, y);
            }
            event.consume();
        });
    }

    private void append(GlyphBanks.Bank bank) {
        if (current == null || selected.isEmpty() || browser.writing()) return;
        var source = current.id();
        var crops = List.copyOf(selected);
        browser.appendToBank(
                () -> project.glyphBanks().orElseThrow().append(bank.reference(), source, crops),
                () -> {
                    browser.invalidateBanks();
                    refreshBanks();
                });
    }

    private void toggleArea(Point2D start, double x, double y) {
        double left = Math.min(start.getX(), x) / scale;
        double top = Math.min(start.getY(), y) / scale;
        // A click or a straight drag still covers the pixel under the pointer.
        double right = Math.max(Math.nextUp(left), Math.max(start.getX(), x) / scale);
        double bottom = Math.max(Math.nextUp(top), Math.max(start.getY(), y) / scale);
        boolean changed = false;
        int tile = current.tileSize();
        for (var crop : current.crops()) {
            int cx = crop.x(tile), cy = crop.y(tile);
            if (cx < right && cx + crop.w(tile) > left && cy < bottom && cy + crop.h(tile) > top) {
                if (!selected.remove(crop.id())) selected.add(crop.id());
                changed = true;
            }
        }
        if (changed) {
            draw();
            refreshBanks();
        }
    }

    @Override
    public Catalog openCatalog() {
        var index = library.openEntryIndex();
        return new Catalog(
                index.ids(), ids -> index.reader().apply(ids).stream().map(this::item).toList());
    }

    Item item(ImageLibrary.Entry entry) {
        return new Item(this, entry.id(), entry.label());
    }

    @Override
    public BorderPane view() {
        return pane;
    }

    void importPng(java.nio.file.Path path) {
        openImport(path, null);
    }

    void reviewDrafts() {
        var drafts = project.imageDrafts().orElseThrow();
        var available = drafts.list();
        if (available.isEmpty()) {
            var alert = new Alert(Alert.AlertType.INFORMATION, context.text("assets.noDrafts"));
            alert.initOwner(browser.getContent().getScene().getWindow());
            alert.showAndWait();
            return;
        }
        record Option(p.studio.api.assets.ImageDrafts.Draft draft) {
            @Override
            public String toString() {
                return draft.name() + " · " + draft.revision() + " · " + draft.id();
            }
        }
        var choices = available.stream().map(Option::new).toList();
        var chooser = new ChoiceDialog<>(choices.getFirst(), choices);
        chooser.getDialogPane().setId("image-draft-chooser");
        chooser.initOwner(browser.getContent().getScene().getWindow());
        chooser.setTitle(context.text("assets.reviewDrafts"));
        chooser.setHeaderText(context.text("assets.chooseDraft"));
        chooser.showAndWait().ifPresent(option -> showDraft(drafts, option.draft()));
    }

    private void showDraft(
            p.studio.api.assets.ImageDrafts drafts, p.studio.api.assets.ImageDrafts.Draft draft) {
        var dialog = new Dialog<ButtonType>();
        dialog.getDialogPane().setId("image-draft-review");
        dialog.initOwner(browser.getContent().getScene().getWindow());
        dialog.setTitle(draft.name());
        var accept =
                new ButtonType(context.text("assets.acceptDraft"), ButtonBar.ButtonData.OK_DONE);
        var discard =
                new ButtonType(context.text("assets.discardDraft"), ButtonBar.ButtonData.OTHER);
        dialog.getDialogPane().getButtonTypes().addAll(accept, discard, ButtonType.CANCEL);
        var view = new javafx.scene.image.ImageView();
        view.setPreserveRatio(true);
        view.setSmooth(false);
        view.setFitWidth(384);
        view.setFitHeight(384);
        var caption = new Label();
        var player = new javafx.animation.PauseTransition();
        int[] index = {0};
        Runnable show =
                () -> {
                    var frame = draft.frames().get(index[0]);
                    var rendered =
                            new javafx.scene.image.WritableImage(frame.width(), frame.height());
                    for (int y = 0; y < frame.height(); y++)
                        for (int x = 0; x < frame.width(); x++)
                            rendered.getPixelWriter().setArgb(x, y, frame.argb(x, y));
                    view.setImage(rendered);
                    int duration = draft.composition().frames().get(index[0]).durationMs();
                    caption.setText(
                            (index[0] + 1)
                                    + " / "
                                    + draft.frames().size()
                                    + " · "
                                    + duration
                                    + " ms · r"
                                    + draft.revision());
                    player.setDuration(javafx.util.Duration.millis(duration));
                };
        player.setOnFinished(event -> {
            index[0] = (index[0] + 1) % draft.frames().size();
            show.run();
            player.playFromStart();
        });
        show.run();
        player.playFromStart();
        var previews = new HBox(12);
        draft.composition().frames().stream()
                .flatMap(frame -> frame.layers().stream())
                .filter(layer -> layer.sourceId() != null)
                .findFirst()
                .ifPresent(layer -> {
                    var original = layer.bitmap();
                    var rendered =
                            new javafx.scene.image.WritableImage(
                                    original.width(), original.height());
                    for (int y = 0; y < original.height(); y++)
                        for (int x = 0; x < original.width(); x++)
                            rendered.getPixelWriter().setArgb(x, y, original.argb(x, y));
                    var originalView = new javafx.scene.image.ImageView(rendered);
                    originalView.setPreserveRatio(true);
                    originalView.setSmooth(false);
                    originalView.setFitWidth(384);
                    originalView.setFitHeight(384);
                    previews.getChildren()
                            .add(
                                    new VBox(
                                            4,
                                            new Label(context.text("assets.original")),
                                            originalView));
                });
        previews.getChildren().add(new VBox(4, new Label(context.text("assets.candidate")), view));
        var frames = new ComboBox<Integer>();
        frames.setId("image-draft-frame");
        for (int i = 0; i < draft.composition().frames().size(); i++) frames.getItems().add(i);
        var layers = new ComboBox<Integer>();
        layers.setId("image-draft-layer");
        Runnable selectLayers =
                () -> {
                    layers.getItems().clear();
                    Integer selectedFrame = frames.getValue();
                    if (selectedFrame != null) {
                        for (int i = 0;
                                i < draft.composition().frames().get(selectedFrame).layers().size();
                                i++) layers.getItems().add(i);
                        if (!layers.getItems().isEmpty()) layers.getSelectionModel().selectFirst();
                    }
                };
        frames.valueProperty().addListener((observable, oldValue, newValue) -> selectLayers.run());
        frames.getSelectionModel().selectFirst();
        var positions =
                new HBox(
                        4,
                        new Label(context.text("assets.frame")),
                        frames,
                        new Label(context.text("assets.layer")),
                        layers);
        Consumer<ImageComposition> publish =
                changed -> {
                    dialog.close();
                    browser.run(
                            () -> drafts.update(draft.id(), draft.revision(), changed),
                            next -> showDraft(drafts, next));
                };
        String[] glyphs = {"←", "→", "↑", "↓"};
        int[] dx = {-1, 1, 0, 0}, dy = {0, 0, -1, 1};
        for (int direction = 0; direction < glyphs.length; direction++) {
            int moveX = dx[direction], moveY = dy[direction];
            var move = new Button(glyphs[direction]);
            move.setId("image-draft-move-" + direction);
            move.disableProperty().bind(layers.valueProperty().isNull());
            move.setOnAction(event -> {
                int frameIndex = frames.getValue(), layerIndex = layers.getValue();
                var previous = draft.composition();
                var changedFrames = new ArrayList<>(previous.frames());
                var selectedFrame = changedFrames.get(frameIndex);
                var changedLayers = new ArrayList<>(selectedFrame.layers());
                var layer = changedLayers.get(layerIndex);
                changedLayers.set(
                        layerIndex,
                        new p.studio.api.assets.ImageComposition.Layer(
                                layer.sourceId(),
                                layer.sourceRevision(),
                                Math.addExact(layer.x(), moveX),
                                Math.addExact(layer.y(), moveY),
                                layer.bitmap()));
                changedFrames.set(
                        frameIndex,
                        new p.studio.api.assets.ImageComposition.Frame(
                                selectedFrame.durationMs(), changedLayers));
                var changed =
                        new p.studio.api.assets.ImageComposition(
                                previous.width(),
                                previous.height(),
                                previous.palette(),
                                previous.transparentIndex(),
                                changedFrames);
                publish.accept(changed);
            });
            positions.getChildren().add(move);
        }
        var ordering = new HBox(4);
        var addLayer = new Button(context.text("assets.addLayer"));
        addLayer.setId("image-draft-add-layer");
        addLayer.setOnAction(event -> {
            int frameIndex = frames.getValue();
            dialog.close();
            browser.run(
                    library::entries,
                    entries -> {
                        if (entries.isEmpty()) {
                            showDraft(drafts, draft);
                            return;
                        }
                        var chooser = new ChoiceDialog<>(entries.getFirst(), entries);
                        chooser.getDialogPane().setId("image-draft-add-choice");
                        chooser.initOwner(browser.getContent().getScene().getWindow());
                        chooser.setHeaderText(context.text("assets.chooseLayer"));
                        var selected = chooser.showAndWait();
                        if (selected.isEmpty()) {
                            showDraft(drafts, draft);
                            return;
                        }
                        browser.run(
                                () -> {
                                    var source = library.get(selected.get().id());
                                    String revision = library.bitmapRevision(source.id());
                                    var previous = draft.composition();
                                    var changedFrames = new ArrayList<>(previous.frames());
                                    var frame = changedFrames.get(frameIndex);
                                    var changedLayers = new ArrayList<>(frame.layers());
                                    changedLayers.add(
                                            new ImageComposition.Layer(
                                                    source.id(), revision, 0, 0, source.bitmap()));
                                    changedFrames.set(
                                            frameIndex,
                                            new ImageComposition.Frame(
                                                    frame.durationMs(), changedLayers));
                                    return drafts.update(
                                            draft.id(),
                                            draft.revision(),
                                            new ImageComposition(
                                                    previous.width(),
                                                    previous.height(),
                                                    previous.palette(),
                                                    previous.transparentIndex(),
                                                    changedFrames));
                                },
                                next -> showDraft(drafts, next));
                    });
        });
        ordering.getChildren().add(addLayer);
        for (int delta : new int[] {-1, 1}) {
            var reorder =
                    new Button(
                            context.text(delta < 0 ? "assets.layerEarlier" : "assets.layerLater"));
            reorder.setId(delta < 0 ? "image-draft-layer-earlier" : "image-draft-layer-later");
            reorder.disableProperty().bind(layers.valueProperty().isNull());
            reorder.setOnAction(event -> {
                int f = frames.getValue(), l = layers.getValue(), target = l + delta;
                var previous = draft.composition();
                var changedFrames = new ArrayList<>(previous.frames());
                var frame = changedFrames.get(f);
                var changedLayers = new ArrayList<>(frame.layers());
                if (target < 0 || target >= changedLayers.size()) return;
                Collections.swap(changedLayers, l, target);
                changedFrames.set(f, new ImageComposition.Frame(frame.durationMs(), changedLayers));
                publish.accept(
                        new ImageComposition(
                                previous.width(),
                                previous.height(),
                                previous.palette(),
                                previous.transparentIndex(),
                                changedFrames));
            });
            ordering.getChildren().add(reorder);
        }
        var removeLayer = new Button(context.text("assets.removeLayer"));
        removeLayer.setId("image-draft-remove-layer");
        removeLayer.disableProperty().bind(layers.valueProperty().isNull());
        removeLayer.setOnAction(event -> {
            var previous = draft.composition();
            var changedFrames = new ArrayList<>(previous.frames());
            int f = frames.getValue();
            var frame = changedFrames.get(f);
            var changedLayers = new ArrayList<>(frame.layers());
            changedLayers.remove((int) layers.getValue());
            changedFrames.set(f, new ImageComposition.Frame(frame.durationMs(), changedLayers));
            publish.accept(
                    new ImageComposition(
                            previous.width(),
                            previous.height(),
                            previous.palette(),
                            previous.transparentIndex(),
                            changedFrames));
        });
        ordering.getChildren().add(removeLayer);
        var poses = new HBox(4);
        var duplicate = new Button(context.text("assets.duplicateFrame"));
        duplicate.setId("image-draft-duplicate-frame");
        duplicate.setOnAction(event -> {
            var previous = draft.composition();
            var changedFrames = new ArrayList<>(previous.frames());
            int f = frames.getValue();
            changedFrames.add(f + 1, changedFrames.get(f));
            publish.accept(
                    new ImageComposition(
                            previous.width(),
                            previous.height(),
                            previous.palette(),
                            previous.transparentIndex(),
                            changedFrames));
        });
        poses.getChildren().add(duplicate);
        var removeFrame = new Button(context.text("assets.removeFrame"));
        removeFrame.setId("image-draft-remove-frame");
        removeFrame.setDisable(draft.composition().frames().size() == 1);
        removeFrame.setOnAction(event -> {
            var previous = draft.composition();
            var changedFrames = new ArrayList<>(previous.frames());
            changedFrames.remove((int) frames.getValue());
            publish.accept(
                    new ImageComposition(
                            previous.width(),
                            previous.height(),
                            previous.palette(),
                            previous.transparentIndex(),
                            changedFrames));
        });
        poses.getChildren().add(removeFrame);
        for (int delta : new int[] {-1, 1}) {
            var reorder =
                    new Button(
                            context.text(delta < 0 ? "assets.frameEarlier" : "assets.frameLater"));
            reorder.setId(delta < 0 ? "image-draft-frame-earlier" : "image-draft-frame-later");
            reorder.setOnAction(event -> {
                var previous = draft.composition();
                var changedFrames = new ArrayList<>(previous.frames());
                int f = frames.getValue(), target = f + delta;
                if (target < 0 || target >= changedFrames.size()) return;
                Collections.swap(changedFrames, f, target);
                publish.accept(
                        new ImageComposition(
                                previous.width(),
                                previous.height(),
                                previous.palette(),
                                previous.transparentIndex(),
                                changedFrames));
            });
            poses.getChildren().add(reorder);
        }
        var duration = new Button(context.text("assets.frameDuration"));
        duration.setId("image-draft-duration");
        duration.setOnAction(event -> {
            var previous = draft.composition();
            int f = frames.getValue();
            var frame = previous.frames().get(f);
            var chooser = new TextInputDialog(Integer.toString(frame.durationMs()));
            chooser.initOwner(dialog.getDialogPane().getScene().getWindow());
            chooser.setHeaderText(context.text("assets.frameDuration"));
            chooser.showAndWait()
                    .ifPresent(value -> {
                        try {
                            int milliseconds = Integer.parseInt(value.strip());
                            if (milliseconds <= 0) throw new NumberFormatException();
                            var changedFrames = new ArrayList<>(previous.frames());
                            changedFrames.set(
                                    f, new ImageComposition.Frame(milliseconds, frame.layers()));
                            publish.accept(
                                    new ImageComposition(
                                            previous.width(),
                                            previous.height(),
                                            previous.palette(),
                                            previous.transparentIndex(),
                                            changedFrames));
                        } catch (NumberFormatException invalid) {
                            report.accept(
                                    new IllegalArgumentException(
                                            context.text("assets.invalidDuration")));
                        }
                    });
        });
        poses.getChildren().add(duration);
        dialog.getDialogPane()
                .setContent(new VBox(8, previews, caption, positions, ordering, poses));
        try {
            dialog.showAndWait()
                    .ifPresent(result -> {
                        if (result == accept)
                            browser.run(
                                    () -> drafts.confirm(draft.id(), draft.revision()),
                                    this::replace);
                        else if (result == discard)
                            browser.run(
                                    () -> {
                                        drafts.discard(draft.id(), draft.revision());
                                        return true;
                                    },
                                    ignored -> {});
                    });
        } finally {
            player.stop();
        }
    }

    private void openImport(java.nio.file.Path origin, ImageLibrary.Source existing) {
        record Edit(ImageLibrary.Source source, List<GlyphBanks.CropUse> uses) {}
        var banks = project.glyphBanks().orElse(null);
        browser.run(
                () -> {
                    var uses =
                            existing == null || banks == null
                                    ? List.<GlyphBanks.CropUse>of()
                                    : banks.cropUses(existing.id());
                    var input = origin;
                    if (existing != null) {
                        var readable = library.readableOrigin(existing);
                        if (readable.isEmpty()) return new Edit(existing, uses);
                        input = readable.get();
                    }
                    var preview =
                            library.preview(
                                    input,
                                    existing == null ? null : existing.id(),
                                    existing == null
                                            ? new ImageLibrary.Recipe("png", 1, "free", 16, 16)
                                            : existing.recipe(),
                                    existing == null ? List.of() : existing.crops());
                    return new Edit(preview, uses);
                },
                edit -> {
                    var dialog =
                            new ImageImportDialog(
                                    browser.getContent().getScene().getWindow(),
                                    edit.source(),
                                    edit.uses(),
                                    context::text);
                    dialog.onSave(
                            worker,
                            draft -> {
                                if (banks == null) library.confirm(draft);
                                else if (existing == null) banks.confirmImport(draft);
                                else banks.editImport(existing, draft);
                            },
                            report);
                    var child = context.child();
                    child.attach(dialog.getDialogPane());
                    try {
                        dialog.showAndWait()
                                .ifPresent(value -> {
                                    browser.invalidateBanks();
                                    replace(value);
                                });
                    } finally {
                        child.close();
                    }
                });
    }

    @Override
    public void clear() {
        selectionStart = null;
        selectionArea.setVisible(false);
        current = null;
        image = null;
        refreshBanks();
    }

    private void replace(ImageLibrary.Source source) {
        browser.showConfirmed(item(source.entry()), () -> prepare(source));
    }

    @Override
    public Runnable prepare(Item item) {
        return prepare(library.get(item.id()));
    }

    Runnable prepare(ImageLibrary.Source source) {
        var rendered = new javafx.scene.image.WritableImage(source.width(), source.height());
        var writer = rendered.getPixelWriter();
        for (int y = 0; y < source.height(); y++)
            for (int x = 0; x < source.width(); x++)
                writer.setArgb(x, y, source.bitmap().argb(x, y));
        boolean found = library.readableOrigin(source).isPresent();
        return () -> {
            current = source;
            tools.refresh.setDisable(source.generated());
            locate.setDisable(source.generated());
            editComposition.setDisable(
                    source.sequence() == null || project.imageDrafts().isEmpty());
            browser.updateItem(item(source.entry()));
            if (current.id().equals(selectionOwner)) {
                selected.retainAll(
                        current.crops().stream()
                                .map(ImageLibrary.Crop::id)
                                .collect(java.util.stream.Collectors.toSet()));
            } else {
                selected.clear();
                current.crops().forEach(c -> selected.add(c.id()));
            }
            selectionOwner = current.id();
            image = rendered;
            originalAvailable = found;
            draw();
            refreshBanks();
        };
    }

    private void selectCrops(Predicate<ImageLibrary.Crop> include) {
        if (current == null || browser.writing()) return;
        selected.clear();
        for (var crop : current.crops()) if (include.test(crop)) selected.add(crop.id());
        draw();
        refreshBanks();
    }

    private void draw() {
        if (current == null || image == null) return;
        selectAll.setDisable(selected.size() == current.crops().size());
        selectNone.setDisable(selected.isEmpty());
        scale = Math.min(4, Math.max(1, 768.0 / current.width()));
        canvas.setWidth(current.width() * scale);
        canvas.setHeight(current.height() * scale);
        var g = canvas.getGraphicsContext2D();
        g.setImageSmoothing(false);
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        g.drawImage(image, 0, 0, canvas.getWidth(), canvas.getHeight());
        for (var crop : current.crops()) {
            if (selected.contains(crop.id())) {
                g.setLineDashes();
                g.setStroke(Color.CYAN);
                g.setLineWidth(3);
            } else {
                g.setLineDashes(4, 4);
                g.setStroke(Color.LIGHTGRAY);
                g.setLineWidth(1);
            }
            int tile = current.tileSize();
            g.strokeRect(
                    crop.x(tile) * scale + 1,
                    crop.y(tile) * scale + 1,
                    crop.w(tile) * scale - 2,
                    crop.h(tile) * scale - 2);
        }
        updateFooter();
    }

    private void updateFooter() {
        if (current == null) return;
        String details =
                context.text(
                        "assets.details",
                        current.label(),
                        current.width(),
                        current.height(),
                        current.tileSize(),
                        current.crops().size(),
                        selected.size());
        String origin =
                context.text(
                        current.generated()
                                ? "assets.generated"
                                : originalAvailable
                                        ? "assets.originalAvailable"
                                        : "assets.originalMissing");
        browser.setFooterInformation(details + " · " + origin);
    }

    void refreshBanks() {
        choicesVersion++;
        choicesDirty = true;
        create.setDisable(true);
        tools.clearDestinations();
        selectUsed.setDisable(true);
        if (current == null) {
            uses.getItems().clear();
            usedCropIds = Set.of();
        }
        requestChoices();
    }

    void requestChoices() {
        var banks = project.glyphBanks().orElse(null);
        if (!browser.isSelected()
                || browser.writing()
                || readingChoices
                || !choicesDirty
                || banks == null
                || current == null
                || image == null) return;
        var source = current;
        var ids = List.copyOf(selected);
        long version = choicesVersion;
        readingChoices = true;
        choicesDirty = false;
        try {
            CompletableFuture.supplyAsync(() -> banks.choices(source, ids), worker)
                    .whenComplete((choices, failure) ->
                            Platform.runLater(() -> {
                                readingChoices = false;
                                if (version == choicesVersion) {
                                    if (failure != null) report.accept(failure);
                                    else showChoices(choices);
                                }
                                if (choicesDirty) requestChoices();
                            }));
        } catch (RuntimeException failure) {
            readingChoices = false;
            report.accept(failure);
        }
    }

    private void showChoices(GlyphBanks.Choices choices) {
        var assetsRoot = project.projectReference().rootPath().resolve("assets");
        tools.showDestinations(
                choices.destinations(),
                bank ->
                        bank.address(assetsRoot)
                                + (choices.unmeasuredDestinations().contains(bank.reference())
                                        ? " · " + context.text("assets.capacityOnAdd")
                                        : ""));
        create.setDisable(!choices.canCreate());
        usedCropIds = choices.usedCropIds();
        selectUsed.setDisable(usedCropIds.isEmpty() || usedCropIds.equals(selected));
        var banks =
                choices.uses().stream()
                        .sorted(Comparator.comparing(GlyphBanks.Bank::root))
                        .toList();
        if (!uses.getItems().equals(banks)) uses.getItems().setAll(banks);
    }
}
