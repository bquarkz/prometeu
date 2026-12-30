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
    private boolean projectionDeferred;

    void deferProjection(boolean deferred) {
        if (deferred && !projectionDeferred) revision++;
        projectionDeferred = deferred;
    }

    private java.util.Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> ancestors =
            java.util.Map.of();

    private static final class TileState {
        String tile, palette;
        boolean flipX, flipY, grid = true;
        SceneViewCanvas.TileTool tool = SceneViewCanvas.TileTool.BRUSH;
    }

    private final java.util.Map<java.util.UUID, TileState> tileStates = new java.util.HashMap<>();
    private final java.util.Map<String, javafx.scene.image.Image> tileImages =
            new java.util.HashMap<>();
    private final javafx.scene.layout.Pane tileGridView = new javafx.scene.layout.Pane();
    private final javafx.scene.control.ScrollPane tileScroll =
            new javafx.scene.control.ScrollPane(tileGridView);
    private final List<p.studio.api.assets.GlyphBanks.Entry> tileEntries = new ArrayList<>();
    private java.util.Map<String, p.studio.api.assets.GlyphBanks.Point> tilePositions =
            java.util.Map.of();
    private final javafx.scene.control.ListView<p.studio.api.assets.GlyphBanks.Palette>
            tilePalette = new javafx.scene.control.ListView<>();
    private final javafx.scene.control.ToggleButton tileBrush =
            new javafx.scene.control.ToggleButton();
    private final javafx.scene.control.ToggleButton tileErase =
            new javafx.scene.control.ToggleButton();
    private final javafx.scene.control.ToggleButton tileFill =
            new javafx.scene.control.ToggleButton();
    private final javafx.scene.control.ToggleButton tileFlipX =
            new javafx.scene.control.ToggleButton("X");
    private final javafx.scene.control.ToggleButton tileFlipY =
            new javafx.scene.control.ToggleButton("Y");
    private final javafx.scene.control.ToggleButton tileGrid =
            new javafx.scene.control.ToggleButton();
    private final javafx.scene.layout.VBox tilePanel = new javafx.scene.layout.VBox(6);
    private final HBox tileCommands = new HBox(2);
    private p.studio.api.project.SceneTilemap selectedMap;
    private p.studio.api.assets.GlyphBanks.Bank selectedBank;
    private String selectedMapScene;
    private boolean restoringTiles;
    private int tileRevision;
    private Consumer<p.studio.api.project.SceneTilemap> mapChanged = ignored -> {};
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
        canvas.tileErrors(report);
        canvas.deferVisualCommit(() -> revision++);
        this.report = report;
        state = project.projectLocalStudioState().sceneViewState();
        setId("scene-view");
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
        var save = new javafx.scene.control.Button();
        save.setId("scene-view-save");
        StudioIconButton.configure(save, CodeIcon.SAVE, context, "sceneView.save");
        save.setOnAction(event -> saveScenes());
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
        tileCommands.setId("tilemap-commands");
        tileCommands.managedProperty().bind(tileCommands.visibleProperty());
        tileCommands.setVisible(false);
        toolbar.getItems().addAll(save, undo, redo, tileCommands, spacer, opacityLabel, opacity);
        setTop(toolbar);
        configureTilePanel();
        canvas.addEventFilter(
                javafx.scene.input.KeyEvent.KEY_PRESSED,
                event -> {
                    if (selectedMap == null
                            || event.isControlDown()
                            || event.isAltDown()
                            || event.isMetaDown()) return;
                    switch (event.getCode()) {
                        case B -> tileBrush.setSelected(true);
                        case E -> tileErase.setSelected(true);
                        case F -> tileFill.setSelected(true);
                        case X -> tileFlipX.setSelected(!tileFlipX.isSelected());
                        case Y -> tileFlipY.setSelected(!tileFlipY.isSelected());
                        default -> {
                            return;
                        }
                    }
                    event.consume();
                });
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

    void saveScenes() {
        project.documents()
                .ifPresent(documents ->
                        documents
                                .saveScenes()
                                .whenCompleteAsync(
                                        (ignored, failure) -> {
                                            if (failure != null)
                                                report.accept(
                                                        failure.getCause() == null
                                                                ? failure
                                                                : failure.getCause());
                                        },
                                        Platform::runLater));
    }

    private void configureTilePanel() {
        tilePanel.setId("tilemap-panel");
        tilePanel.setPrefWidth(200);
        tilePanel.setMinWidth(130);
        tileScroll.setId("tilemap-tiles");
        tileScroll.setFitToWidth(false);
        tilePalette.setId("tilemap-palette");
        tileBrush.setId("tilemap-brush");
        tileErase.setId("tilemap-eraser");
        tileFill.setId("tilemap-fill");
        tileGrid.setId("tilemap-grid");
        tileFlipX.setId("tilemap-flip-x");
        tileFlipY.setId("tilemap-flip-y");
        tileFlipX.setText("");
        tileFlipY.setText("");
        StudioIconButton.configure(tileBrush, CodeIcon.EDIT, context, "tilemap.brush");
        StudioIconButton.configure(tileErase, CodeIcon.TILE_ERASER, context, "tilemap.eraser");
        StudioIconButton.configure(tileFill, CodeIcon.TILE_FILL, context, "tilemap.fill");
        StudioIconButton.configure(tileGrid, CodeIcon.TILE_GRID, context, "tilemap.grid");
        StudioIconButton.configure(tileFlipX, CodeIcon.TILE_FLIP_X, context, "tilemap.flipX");
        StudioIconButton.configure(tileFlipY, CodeIcon.TILE_FLIP_Y, context, "tilemap.flipY");
        var tools = new javafx.scene.control.ToggleGroup();
        tileBrush.setToggleGroup(tools);
        tileErase.setToggleGroup(tools);
        tileFill.setToggleGroup(tools);
        tileBrush.setSelected(true);
        var divider = new javafx.scene.control.Separator(javafx.geometry.Orientation.VERTICAL);
        tileCommands
                .getChildren()
                .setAll(divider, tileBrush, tileErase, tileFill, tileFlipX, tileFlipY, tileGrid);
        var sections = new javafx.scene.control.SplitPane(tileScroll, tilePalette);
        sections.setId("tilemap-palette-sections");
        sections.setOrientation(javafx.geometry.Orientation.VERTICAL);
        sections.setDividerPositions(.7);
        tilePanel.getChildren().setAll(sections);
        javafx.scene.layout.VBox.setVgrow(sections, Priority.ALWAYS);
        tilePalette.setCellFactory(ignored ->
                new javafx.scene.control.ListCell<>() {
                    @Override
                    protected void updateItem(
                            p.studio.api.assets.GlyphBanks.Palette palette, boolean empty) {
                        super.updateItem(palette, empty);
                        if (empty || palette == null) {
                            setGraphic(null);
                            setTooltip(null);
                            setAccessibleText(null);
                            return;
                        }
                        var swatches = new javafx.scene.layout.FlowPane(2, 2);
                        swatches.setId("tilemap-palette-swatches");
                        swatches.prefWrapLengthProperty()
                                .bind(tilePalette.widthProperty().subtract(36));
                        for (long rgba : palette.colors()) {
                            var color =
                                    javafx.scene.paint.Color.rgb(
                                            (int) ((rgba >>> 24) & 255),
                                            (int) ((rgba >>> 16) & 255),
                                            (int) ((rgba >>> 8) & 255),
                                            (rgba & 255) / 255.0);
                            swatches.getChildren()
                                    .add(
                                            new p.studio.ui.javafx.components.PaletteSwatch(
                                                    color, 16));
                        }
                        setGraphic(swatches);
                        setTooltip(new javafx.scene.control.Tooltip(palette.name()));
                        setAccessibleText(palette.name());
                    }
                });
        tilePalette
                .getSelectionModel()
                .selectedItemProperty()
                .addListener((o, a, value) -> {
                    if (selectedMap == null || restoringTiles) return;
                    tileStates.get(selectedMap.id()).palette = value == null ? null : value.id();
                    loadTileImages();
                });
        tools.selectedToggleProperty()
                .addListener((o, a, value) -> {
                    if (selectedMap == null || restoringTiles) return;
                    if (value == null) {
                        tileBrush.setSelected(true);
                        return;
                    }
                    tileStates.get(selectedMap.id()).tool =
                            value == tileErase
                                    ? SceneViewCanvas.TileTool.ERASER
                                    : value == tileFill
                                            ? SceneViewCanvas.TileTool.FILL
                                            : SceneViewCanvas.TileTool.BRUSH;
                    updateTileBrush();
                });
        tileFlipX
                .selectedProperty()
                .addListener((o, a, v) -> {
                    if (selectedMap != null && !restoringTiles) {
                        tileStates.get(selectedMap.id()).flipX = v;
                        updateTileBrush();
                    }
                });
        tileFlipY
                .selectedProperty()
                .addListener((o, a, v) -> {
                    if (selectedMap != null && !restoringTiles) {
                        tileStates.get(selectedMap.id()).flipY = v;
                        updateTileBrush();
                    }
                });
        tileGrid.selectedProperty()
                .addListener((o, a, v) -> {
                    if (selectedMap != null && !restoringTiles) {
                        tileStates.get(selectedMap.id()).grid = v;
                        updateTileBrush();
                    }
                });
    }

    void selectTilemap(
            String scene,
            p.studio.api.project.SceneTilemap map,
            boolean writable,
            Consumer<p.studio.api.project.SceneTilemap> changed) {
        restoringTiles = true;
        selectedMap = map;
        selectedMapScene = scene;
        selectedBank = null;
        mapChanged = changed == null ? ignored -> {} : changed;
        tileRevision++;
        tileImages.clear();
        tileEntries.clear();
        tilePositions = java.util.Map.of();
        tileGridView.getChildren().clear();
        tilePalette.getItems().clear();
        selectedBank = null;
        tileCommands.setVisible(map != null);
        tileCommands.setDisable(!writable);
        if (map == null) {
            restoringTiles = false;
            setLeft(null);
            canvas.editTilemap(null, null, false, null, null);
            return;
        }
        selection = List.of();
        canvas.setSelection(selection);
        var state = tileStates.computeIfAbsent(map.id(), ignored -> new TileState());
        tileBrush.setSelected(state.tool == SceneViewCanvas.TileTool.BRUSH);
        tileErase.setSelected(state.tool == SceneViewCanvas.TileTool.ERASER);
        tileFill.setSelected(state.tool == SceneViewCanvas.TileTool.FILL);
        tileFlipX.setSelected(state.flipX);
        tileFlipY.setSelected(state.flipY);
        tileGrid.setSelected(state.grid);
        restoringTiles = false;
        tilePanel.setDisable(!writable);
        setLeft(tilePanel);
        // A confirmed asynchronous fill belongs to this selection even if the
        // panel later selects a different document before its calculation ends.
        var selectedMapChanged = mapChanged;
        canvas.editTilemap(scene, map, writable, selectedMapChanged, this::pickTile);
        updateTileBrush();
        int requested = tileRevision;
        CompletableFuture.supplyAsync(
                        () -> {
                            var glyphs = project.glyphBanks().orElseThrow();
                            var uuidRef =
                                    p.studio.api.assets.AssetReference.forAssetUuid(
                                            map.glyphBank().toString());
                            var bank =
                                    glyphs.list().stream()
                                            .filter(item -> item.reference().equals(uuidRef))
                                            .findFirst()
                                            .orElse(null);
                            if (bank == null) {
                                var option =
                                        project.listScenes().stream()
                                                .filter(item -> item.name().equals(scene))
                                                .findFirst()
                                                .stream()
                                                .flatMap(item -> item.bankOptions().stream())
                                                .filter(item -> item.id().equals(map.glyphBank()))
                                                .findFirst()
                                                .orElse(null);
                                bank =
                                        option == null
                                                ? null
                                                : SpriteSelectionDialog.findBank(glyphs, option);
                            }
                            if (bank == null) return null;
                            var ref = bank.reference();
                            var entries = glyphs.entries(ref);
                            return new Object[] {
                                bank,
                                entries,
                                glyphs.palettes(ref),
                                glyphs.positionsPixels(ref, entries)
                            };
                        },
                        worker)
                .whenCompleteAsync(
                        (data, failure) -> {
                            if (context.isClosed() || requested != tileRevision) return;
                            if (failure != null) {
                                report.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                                return;
                            }
                            if (data == null) return;
                            selectedBank = (p.studio.api.assets.GlyphBanks.Bank) data[0];
                            @SuppressWarnings("unchecked")
                            var entries = (List<p.studio.api.assets.GlyphBanks.Entry>) data[1];
                            @SuppressWarnings("unchecked")
                            var palettes = (List<p.studio.api.assets.GlyphBanks.Palette>) data[2];
                            @SuppressWarnings("unchecked")
                            var positions =
                                    (java.util.Map<String, p.studio.api.assets.GlyphBanks.Point>)
                                            data[3];
                            tilePositions = positions;
                            restoringTiles = true;
                            tileEntries.clear();
                            tileEntries.addAll(entries);
                            tilePalette
                                    .getItems()
                                    .setAll(palettes.stream().filter(p -> p.published()).toList());
                            tilePalette
                                    .getSelectionModel()
                                    .select(
                                            tilePalette.getItems().stream()
                                                    .filter(p -> p.id().equals(state.palette))
                                                    .findFirst()
                                                    .orElse(null));
                            restoringTiles = false;
                            loadTileImages();
                        },
                        Platform::runLater);
    }

    void updateTilemapContents(p.studio.api.project.SceneTilemap map) {
        if (selectedMap == null || !selectedMap.id().equals(map.id())) return;
        selectedMap = map;
        canvas.updateTilemapContents(map);
    }

    private void pickTile(p.studio.api.project.SceneTilemap.Cell cell) {
        if (selectedMap == null) return;
        tileBrush.setSelected(true);
        tileFlipX.setSelected(cell.flipX());
        tileFlipY.setSelected(cell.flipY());
        tilePalette
                .getSelectionModel()
                .select(
                        tilePalette.getItems().stream()
                                .filter(p -> p.id().equals(cell.palette()))
                                .findFirst()
                                .orElse(null));
        tileStates.get(selectedMap.id()).tile = cell.tile();
        refreshTileGrid();
        updateTileBrush();
    }

    private void loadTileImages() {
        tileImages.clear();
        refreshTileGrid();
        updateTileBrush();
        if (selectedMap == null || selectedBank == null || tilePalette.getItems().isEmpty()) return;
        var bank = selectedBank;
        var palette =
                (tilePalette.getSelectionModel().getSelectedItem() == null
                                ? tilePalette.getItems().getFirst()
                                : tilePalette.getSelectionModel().getSelectedItem())
                        .id();
        var entries = List.copyOf(tileEntries);
        int requested = ++tileRevision;
        CompletableFuture.supplyAsync(
                        () -> {
                            var pixels =
                                    new java.util.HashMap<
                                            String, p.studio.api.assets.GlyphBanks.Tile>();
                            var glyphs = project.glyphBanks().orElseThrow();
                            for (var entry : entries)
                                try {
                                    pixels.put(
                                            entry.id(),
                                            glyphs.publishedPixels(bank, entry.id(), palette));
                                } catch (
                                        p.studio.api.assets.GlyphBanks.PublishedResourceMissing
                                                ignored) {
                                }
                            return pixels;
                        },
                        worker)
                .whenCompleteAsync(
                        (pixels, failure) -> {
                            if (context.isClosed() || requested != tileRevision) return;
                            if (failure != null) {
                                report.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                                return;
                            }
                            pixels.forEach((id, tile) -> {
                                var image =
                                        new javafx.scene.image.WritableImage(
                                                tile.width(), tile.height());
                                image.getPixelWriter()
                                        .setPixels(
                                                0,
                                                0,
                                                tile.width(),
                                                tile.height(),
                                                javafx.scene.image.PixelFormat.getIntArgbInstance(),
                                                tile.argb(),
                                                0,
                                                tile.width());
                                tileImages.put(id, image);
                            });
                            refreshTileGrid();
                            updateTileBrush();
                        },
                        Platform::runLater);
    }

    private void refreshTileGrid() {
        tileGridView.getChildren().clear();
        if (selectedMap == null) return;
        var state = tileStates.get(selectedMap.id());
        var group = new javafx.scene.control.ToggleGroup();
        double width = 0, height = 0;
        double scale = 40.0 / selectedMap.tileSize();
        for (var entry : tileEntries) {
            var position = tilePositions.get(entry.id());
            if (position == null) continue;
            var image = new javafx.scene.image.ImageView(tileImages.get(entry.id()));
            image.setPreserveRatio(true);
            image.setFitWidth(36);
            image.setFitHeight(36);
            image.setSmooth(false);
            var button = new ToggleButton();
            button.setId("tilemap-tile-" + entry.id());
            button.setAccessibleText(entry.label());
            button.setTooltip(new javafx.scene.control.Tooltip(entry.label()));
            button.setMinSize(40, 40);
            button.setPrefSize(40, 40);
            button.setMaxSize(40, 40);
            button.relocate(position.x() * scale, position.y() * scale);
            button.setToggleGroup(group);
            button.setGraphic(image);
            button.setSelected(entry.id().equals(state.tile));
            button.setOnAction(event -> {
                if (!button.isSelected()) button.setSelected(true);
                state.tile = entry.id();
                updateTileBrush();
            });
            tileGridView.getChildren().add(button);
            width = Math.max(width, position.x() * scale + 40);
            height = Math.max(height, position.y() * scale + 40);
        }
        tileGridView.setMinSize(width, height);
        tileGridView.setPrefSize(width, height);
    }

    private void updateTileBrush() {
        if (selectedMap == null) return;
        var state = tileStates.get(selectedMap.id());
        javafx.scene.image.Image image = tileImages.get(state.tile);
        if (image != null && (state.flipX || state.flipY)) {
            int w = (int) image.getWidth(), h = (int) image.getHeight();
            var flipped = new javafx.scene.image.WritableImage(w, h);
            var reader = image.getPixelReader();
            var writer = flipped.getPixelWriter();
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    writer.setArgb(
                            x,
                            y,
                            reader.getArgb(
                                    state.flipX ? w - x - 1 : x, state.flipY ? h - y - 1 : y));
            image = flipped;
        }
        canvas.tileBrush(
                state.tool, state.tile, state.palette, state.flipX, state.flipY, state.grid, image);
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

    java.util.concurrent.CompletionStage<Void> pendingFill() {
        return canvas.pendingFill();
    }

    /**
     * Keep hit testing and rendering aligned with a committed local move while projection reloads.
     */
    void acknowledgeMove(SceneViewCanvas.Move move) {
        var selected = Set.copyOf(move.objects());
        var moved = new java.util.HashSet<SceneViewGeometry.Key>(selected);
        ancestors.forEach((key, parents) -> {
            if (parents.stream().anyMatch(selected::contains)) moved.add(key);
        });
        var sprites =
                snapshot.sprites().stream()
                        .map(sprite -> {
                            if (!moved.contains(sprite.key())) return sprite;
                            return new SceneViewGeometry.Sprite(
                                    sprite.key(),
                                    Math.addExact(sprite.x(), move.dx()),
                                    Math.addExact(sprite.y(), move.dy()),
                                    sprite.width(),
                                    sprite.height(),
                                    sprite.pixels(),
                                    sprite.layer(),
                                    sprite.priority(),
                                    sprite.emissionOrder());
                        })
                        .toList();
        snapshot =
                new SceneViewSnapshot(
                        snapshot.scenes(),
                        sprites,
                        snapshot.errors(),
                        snapshot.failures(),
                        snapshot.tilemaps());
        canvas.shiftWorldPositions(moved, move.dx(), move.dy());
        canvas.finishVisualCommit();
        paint();
    }

    /** Update the selected map projection from its accepted local revision. */
    void acknowledgeTilemap(
            String scene,
            p.studio.api.project.SceneTilemap before,
            p.studio.api.project.SceneTilemap after) {
        updateTilemapContents(after);
        record Position(int x, int y) {}
        var oldCells = new java.util.HashMap<Position, p.studio.api.project.SceneTilemap.Cell>();
        before.cells().forEach(cell -> oldCells.put(new Position(cell.x(), cell.y()), cell));
        var previous = new java.util.HashMap<Position, SceneViewGeometry.TilePixels>();
        var tiles = new java.util.ArrayList<SceneViewGeometry.MapTile>();
        for (var tile : snapshot.tilemaps()) {
            if (tile.scene().equals(scene) && tile.map().equals(before.id())) {
                previous.put(
                        new Position(
                                (int) (Math.floorDiv(tile.x(), before.tileSize()) - before.x()),
                                (int) (Math.floorDiv(tile.y(), before.tileSize()) - before.y())),
                        tile.image());
            } else tiles.add(tile);
        }
        SceneViewGeometry.TilePixels painted = null;
        for (var cell : after.cells()) {
            var position = new Position(cell.x(), cell.y());
            SceneViewGeometry.TilePixels image;
            if (cell.equals(oldCells.get(position))) image = previous.get(position);
            else {
                if (painted == null) painted = canvas.pendingTilePixels();
                if (painted == null)
                    painted =
                            new SceneViewGeometry.TilePixels(
                                    after.tileSize(),
                                    after.tileSize(),
                                    new int
                                            [Math.multiplyExact(
                                                    after.tileSize(), after.tileSize())]);
                image = painted;
            }
            if (image != null)
                tiles.add(
                        new SceneViewGeometry.MapTile(
                                scene,
                                after.id(),
                                ((long) after.x() + cell.x()) * after.tileSize(),
                                ((long) after.y() + cell.y()) * after.tileSize(),
                                after.layer(),
                                image));
        }
        snapshot =
                new SceneViewSnapshot(
                        snapshot.scenes(),
                        snapshot.sprites(),
                        snapshot.errors(),
                        snapshot.failures(),
                        tiles);
        canvas.finishVisualCommit();
        paint();
    }

    void reload() {
        if (projectionDeferred) return;
        int requested = ++revision;
        diagnosticsUpdating.run();
        CompletableFuture.supplyAsync(() -> SceneViewSnapshot.load(project), worker)
                .whenCompleteAsync(
                        (loaded, failure) -> {
                            if (context.isClosed() || requested != revision) return;
                            if (failure != null) {
                                diagnosticsUnavailable.run();
                                canvas.finishVisualCommit();
                                report.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                                return;
                            }
                            snapshot = loaded;
                            canvas.finishVisualCommit();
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
                                                old.hiddenObjects(),
                                                old.tilemapsVisible(),
                                                old.hiddenTilemaps()));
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
                                        old.hiddenObjects(),
                                        old.tilemapsVisible(),
                                        old.hiddenTilemaps()));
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
                                        old.hiddenObjects(),
                                        old.tilemapsVisible(),
                                        old.hiddenTilemaps()));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
    }

    boolean isTilemapsVisible(String scene) {
        return entry(scene).tilemapsVisible();
    }

    boolean isTilemapVisible(String scene, String id) {
        return !entry(scene).hiddenTilemaps().contains(id);
    }

    void toggleTilemapsVisible(String scene) {
        var entries =
                changed(
                        scene,
                        old ->
                                new SceneViewEntry(
                                        scene,
                                        old.visible(),
                                        old.objectsVisible(),
                                        old.locked(),
                                        old.hiddenObjects(),
                                        !old.tilemapsVisible(),
                                        old.hiddenTilemaps()));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
        if (selectedMap != null && scene.equals(selectedMapScene) && !isTilemapsVisible(scene)) {
            selectTilemap(null, null, false, null);
            selectionChanged.accept(List.of());
        }
    }

    void toggleTilemapVisible(String scene, String id) {
        var hidden = new ArrayList<>(entry(scene).hiddenTilemaps());
        if (!hidden.remove(id)) hidden.add(id);
        var entries =
                changed(
                        scene,
                        old ->
                                new SceneViewEntry(
                                        scene,
                                        old.visible(),
                                        old.objectsVisible(),
                                        old.locked(),
                                        old.hiddenObjects(),
                                        old.tilemapsVisible(),
                                        hidden));
        update(
                new SceneViewState(
                        state.activeScene(),
                        entries,
                        state.zoom(),
                        state.centerX(),
                        state.centerY(),
                        state.inactiveOpacity()));
        if (selectedMap != null
                && scene.equals(selectedMapScene)
                && selectedMap.id().toString().equals(id)
                && !isTilemapVisible(scene, id)) {
            selectTilemap(null, null, false, null);
            selectionChanged.accept(List.of());
        }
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
                                        scene,
                                        old.visible(),
                                        true,
                                        old.locked(),
                                        hidden,
                                        old.tilemapsVisible(),
                                        old.hiddenTilemaps()));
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
                                        old.hiddenObjects(),
                                        old.tilemapsVisible(),
                                        old.hiddenTilemaps()));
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
        Set<String> tileVisible =
                state.scenes().stream()
                        .filter(entry -> entry.visible() && entry.tilemapsVisible())
                        .map(SceneViewEntry::name)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        var tiles =
                snapshot.tilemaps().stream()
                        .filter(tile -> isTilemapVisible(tile.scene(), tile.map().toString()))
                        .toList();
        canvas.setScene(
                state.activeScene(), visible, state.inactiveOpacity(), sprites, tileVisible, tiles);
        String key = null;
        if (state.activeScene() == null) key = "sceneView.noScenes";
        else if (sprites.stream().noneMatch(sprite -> visible.contains(sprite.key().scene()))
                && tiles.stream().noneMatch(tile -> tileVisible.contains(tile.scene())))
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
