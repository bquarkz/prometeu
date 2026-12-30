package p.studio.ui.javafx.arenas;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;

/** Pixel-aligned canvas. Authoring and persistence stay outside this control. */
final class SceneViewCanvas extends Region {
    record Move(List<SceneViewGeometry.Key> objects, int dx, int dy) {}

    record Viewport(double centerX, double centerY, double zoom) {}

    private final Canvas canvas = new Canvas();
    private final Map<SceneViewGeometry.Sprite, WritableImage> images = new HashMap<>();
    private List<SceneViewGeometry.Sprite> sprites = List.of();
    private List<SceneViewGeometry.MapTile> mapTiles = List.of();
    private List<List<SceneViewGeometry.MapTile>> mapTilesByLayer =
            java.util.stream.IntStream.range(0, 8)
                    .mapToObj(ignored -> List.<SceneViewGeometry.MapTile>of())
                    .toList();
    private Set<String> tileVisibleScenes = Set.of();
    private final Map<SceneViewGeometry.TilePixels, WritableImage> tileImages = new HashMap<>();
    private Set<SceneViewGeometry.Key> selection = Set.of();
    private Set<String> visibleScenes = Set.of();
    private Map<SceneViewGeometry.Key, String> objectNames = Map.of();
    private Map<SceneViewGeometry.Key, long[]> worldPositions = Map.of();
    private Set<SceneViewGeometry.Key> cameraObjects = Set.of();
    private Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> ancestors = Map.of();
    private String activeScene;
    private double centerX, centerY, zoom = 1, inactiveOpacity = .5;
    private double anchorX, anchorY, initialCenterX, initialCenterY;
    private int dragX, dragY;
    private boolean space, panning, selecting, moving, selectionDragged;
    private boolean editable;
    private Color selectionColor = Color.GOLD;
    private int moveAxis;
    private Consumer<List<SceneViewGeometry.Key>> onSelection = ignored -> {};
    private Consumer<Move> onMove = ignored -> {};
    private Consumer<Viewport> onViewport = ignored -> {};

    private enum PendingVisual {
        NONE,
        SPRITES,
        TILE_MOVE,
        TILE_PAINT
    }

    private PendingVisual pendingVisual = PendingVisual.NONE;
    private TileTool pendingTileTool;
    private javafx.scene.image.Image pendingTileImage;
    private Set<SceneViewGeometry.Key> pendingSelection = Set.of();
    private int pendingX, pendingY;
    private boolean deferVisualCommit;
    private Runnable onVisualCommit = () -> {};

    enum TileTool {
        BRUSH,
        ERASER,
        FILL
    }

    private p.studio.api.project.SceneTilemap editingMap;
    private p.studio.api.project.SceneTilemap pendingMapUpdate;
    private p.studio.api.project.SceneTilemap.Bounds editingBounds;
    private String editingScene;
    private TileTool tileTool = TileTool.BRUSH;
    private String brushTile, brushPalette;
    private boolean brushFlipX, brushFlipY, tileGrid, tileWritable, tilePainting, tileMoving;

    static final class SceneEditRejected extends RuntimeException {
        SceneEditRejected(String message) {
            super(message);
        }
    }

    record PreparedMove(Runnable commit, Runnable cancel) {}

    private int tileMoveX, tileMoveY, tileMoveAxis;
    private javafx.scene.image.Image brushImage;
    private final Set<p.studio.api.project.SceneTilemapEdits.Position> tileGesture =
            new LinkedHashSet<>();
    private p.studio.api.project.SceneTilemapEdits.Position tileLast, tileHover;
    private Consumer<p.studio.api.project.SceneTilemap> onTileChange = ignored -> {};
    private Consumer<p.studio.api.project.SceneTilemap.Cell> onTilePick = ignored -> {};
    private long tileFillRevision;
    private Consumer<Throwable> tileError = ignored -> {};
    private javafx.scene.Cursor previousFillCursor;
    private boolean fillCursorActive;
    private p.studio.api.project.SceneTilemap cachedFillMap;
    private Set<p.studio.api.project.SceneTilemapEdits.Position> cachedFillRegion = Set.of();
    private volatile java.util.concurrent.CompletableFuture<Void> fillIdle =
            java.util.concurrent.CompletableFuture.completedFuture(null);
    private PendingClickFill pendingClickFill;

    private final class PendingClickFill {
        final p.studio.api.project.SceneTilemap map = editingMap;
        final Consumer<p.studio.api.project.SceneTilemap> changed = onTileChange;
        final String tile = brushTile, palette = brushPalette;
        final boolean flipX = brushFlipX, flipY = brushFlipY;
        final javafx.scene.Scene scene = getScene();
        final javafx.scene.Cursor previousSceneCursor = scene.getCursor();
        final java.util.concurrent.CompletableFuture<Void> completion =
                new java.util.concurrent.CompletableFuture<>();
        boolean released;
        final javafx.event.EventHandler<javafx.scene.input.InputEvent> blocker =
                event -> {
                    if (event instanceof javafx.scene.input.MouseEvent mouse
                            && mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_RELEASED
                            && mouse.getButton() == MouseButton.PRIMARY) released = true;
                    else if (event instanceof javafx.scene.input.KeyEvent key
                            && key.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED
                            && key.getCode() == KeyCode.ESCAPE
                            && !released) cancelClickFill(this);
                    event.consume();
                };
        javafx.animation.AnimationTimer timer;
    }

    java.util.concurrent.CompletionStage<Void> pendingFill() {
        return fillIdle;
    }

    private final javafx.animation.PauseTransition tileFillDebounce =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(60));

    SceneViewCanvas() {
        getChildren().add(canvas);
        setFocusTraversable(true);
        setMinSize(64, 64);
        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());
        widthProperty().addListener((o, a, b) -> draw());
        heightProperty().addListener((o, a, b) -> draw());
        tileFillDebounce.setOnFinished(event -> {
            if (editingMap != null
                    && tileWritable
                    && !tilePainting
                    && tileTool == TileTool.FILL
                    && brushTile != null
                    && brushPalette != null
                    && tileHover != null
                    && !fillOutside(tileHover)) requestFill(tileHover);
            else restoreFillCursor();
        });
        setOnMouseMoved(event -> {
            if (editingMap != null && tileWritable) {
                var previous = tileHover;
                tileHover = tilePosition(event.getX(), event.getY());
                if (!java.util.Objects.equals(previous, tileHover)
                        && !tilePainting
                        && pendingVisual == PendingVisual.NONE
                        && tileTool == TileTool.FILL) {
                    tileFillRevision++;
                    tileGesture.clear();
                    if (cachedFillMap == editingMap && cachedFillRegion.contains(tileHover)) {
                        tileFillDebounce.stop();
                        restoreFillCursor();
                        tileGesture.addAll(cachedFillRegion);
                    } else {
                        showFillCursor();
                        tileFillDebounce.playFromStart();
                    }
                }
                draw();
            }
        });
        setOnMouseExited(event -> {
            tileHover = null;
            tileFillDebounce.stop();
            restoreFillCursor();
            if (!tilePainting && pendingVisual != PendingVisual.TILE_PAINT) {
                tileFillRevision++;
                tileGesture.clear();
            }
            draw();
        });
        setOnScroll(event -> {
            double previous = zoom;
            zoom = Math.clamp(zoom * Math.pow(1.0015, event.getDeltaY()), .05, 64);
            centerX += (event.getX() - getWidth() / 2) * (1 / previous - 1 / zoom);
            centerY += (event.getY() - getHeight() / 2) * (1 / previous - 1 / zoom);
            draw();
            onViewport.accept(new Viewport(centerX, centerY, zoom));
            event.consume();
        });
        setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.SPACE) {
                space = true;
                event.consume();
            }
            if (event.getCode() == KeyCode.ESCAPE && (tilePainting || tileMoving)) {
                tilePainting = false;
                tileMoving = false;
                tileFillRevision++;
                tileGesture.clear();
                tileMoveX = 0;
                tileMoveY = 0;
                draw();
                event.consume();
                return;
            }
            if (event.getCode() == KeyCode.ESCAPE && (moving || selecting)) {
                moving = false;
                selecting = false;
                dragX = 0;
                dragY = 0;
                draw();
                event.consume();
            }
        });
        setOnKeyReleased(event -> {
            if (event.getCode() == KeyCode.SPACE) space = false;
        });
        focusedProperty()
                .addListener((o, before, focused) -> {
                    if (!focused) {
                        if (pendingClickFill != null) {
                            if (!pendingClickFill.released) cancelClickFill(pendingClickFill);
                            else return;
                        }
                        tileFillDebounce.stop();
                        restoreFillCursor();
                        space = false;
                        panning = false;
                        tilePainting = false;
                        tileMoving = false;
                        tileFillRevision++;
                        if (pendingVisual != PendingVisual.TILE_PAINT) tileGesture.clear();
                        tileMoveX = 0;
                        tileMoveY = 0;
                        moving = false;
                        selecting = false;
                        dragX = 0;
                        dragY = 0;
                        draw();
                    }
                });
        setOnMousePressed(event -> {
            requestFocus();
            anchorX = event.getX();
            anchorY = event.getY();
            if (event.getButton() == MouseButton.MIDDLE
                    || event.getButton() == MouseButton.PRIMARY && space) {
                panning = true;
                initialCenterX = centerX;
                initialCenterY = centerY;
            } else if (editingMap != null && tileWritable && editable) {
                if (event.getX() < 30 || event.getY() < 20) return;
                var cell = tilePosition(event.getX(), event.getY());
                if (event.getButton() == MouseButton.SECONDARY) {
                    if (cell != null)
                        editingMap.cells().stream()
                                .filter(item -> item.x() == cell.x() && item.y() == cell.y())
                                .findFirst()
                                .ifPresent(onTilePick);
                    event.consume();
                    return;
                }
                if (event.getButton() != MouseButton.PRIMARY || cell == null) return;
                double originX = screenX(((long) editingMap.x()) * editingMap.tileSize());
                double originY = screenY(((long) editingMap.y()) * editingMap.tileSize());
                double dx = event.getX() - originX, dy = event.getY() - originY;
                if (Math.abs(dx) <= 6 && Math.abs(dy) <= 6) {
                    tileMoving = true;
                    tileMoveAxis = 0;
                } else if (dx > 6 && dx < 30 && Math.abs(dy) <= 6) {
                    tileMoving = true;
                    tileMoveAxis = 1;
                } else if (dy > 6 && dy < 30 && Math.abs(dx) <= 6) {
                    tileMoving = true;
                    tileMoveAxis = 2;
                } else if (tileTool == TileTool.ERASER
                        || brushTile != null && brushPalette != null) {
                    if (tileTool == TileTool.FILL && fillOutside(cell)) {
                        draw();
                        event.consume();
                        return;
                    }
                    tilePainting = true;
                    tileGesture.clear();
                    tileLast = cell;
                    if (tileTool == TileTool.FILL) {
                        tileFillDebounce.stop();
                        if (getScene() != null
                                && (cachedFillMap != editingMap
                                        || !cachedFillRegion.contains(cell)))
                            requestClickFill(cell);
                        else requestFill(cell);
                    } else tileGesture.add(cell);
                }
                draw();
                event.consume();
                return;
            } else if (event.getButton() == MouseButton.PRIMARY && editable) {
                if (event.getX() < 30 || event.getY() < 20) return;
                var box = selectionBounds();
                if (box != null) {
                    double sx = screenX(box.left()), sy = screenY(box.top());
                    double dx = event.getX() - sx, dy = event.getY() - sy;
                    if (Math.abs(dx) <= 6 && Math.abs(dy) <= 6) {
                        moving = true;
                        moveAxis = 0;
                        draw();
                        return;
                    }
                    if (dx > 6 && dx < 30 && Math.abs(dy) <= 6) {
                        moving = true;
                        moveAxis = 1;
                        draw();
                        return;
                    }
                    if (dy > 6 && dy < 30 && Math.abs(dx) <= 6) {
                        moving = true;
                        moveAxis = 2;
                        draw();
                        return;
                    }
                }
                var candidates =
                        SceneViewGeometry.at(
                                selectableSprites(),
                                activeScene,
                                worldX(event.getX()),
                                worldY(event.getY()));
                if (!candidates.isEmpty()) {
                    var key = candidates.getFirst().key();
                    if (!selection.contains(key)) {
                        var next = new LinkedHashSet<SceneViewGeometry.Key>();
                        if (event.isShiftDown() || event.isControlDown()) next.addAll(selection);
                        next.add(key);
                        selection =
                                java.util.Collections.unmodifiableSet(new LinkedHashSet<>(next));
                        onSelection.accept(List.copyOf(next));
                    }
                    moving = true;
                    moveAxis = 0;
                } else {
                    selecting = true;
                    selectionDragged = false;
                    dragX = (int) anchorX;
                    dragY = (int) anchorY;
                }
            }
            draw();
        });
        setOnMouseDragged(event -> {
            if (panning) {
                centerX = initialCenterX - (event.getX() - anchorX) / zoom;
                centerY = initialCenterY - (event.getY() - anchorY) / zoom;
            } else if (tileMoving) {
                tileMoveX =
                        (int) Math.round((event.getX() - anchorX) / zoom / editingMap.tileSize());
                tileMoveY =
                        (int) Math.round((event.getY() - anchorY) / zoom / editingMap.tileSize());
                if (tileMoveAxis == 1) tileMoveY = 0;
                if (tileMoveAxis == 2) tileMoveX = 0;
            } else if (tilePainting && tileTool != TileTool.FILL) {
                var cell = tilePosition(event.getX(), event.getY());
                if (cell != null && tileLast != null) {
                    try {
                        tileGesture.addAll(
                                p.studio.api.project.SceneTilemapEdits.line(
                                        tileLast, cell, tileBudget()));
                        tileLast = cell;
                    } catch (IllegalArgumentException tooLarge) {
                        tilePainting = false;
                        tileGesture.clear();
                    }
                }
            } else if (moving) {
                dragX = (int) Math.round((event.getX() - anchorX) / zoom);
                dragY = (int) Math.round((event.getY() - anchorY) / zoom);
                if (moveAxis == 1) dragY = 0;
                if (moveAxis == 2) dragX = 0;
            } else if (selecting) {
                selectionDragged |= Math.hypot(event.getX() - anchorX, event.getY() - anchorY) >= 3;
                dragX = (int) event.getX();
                dragY = (int) event.getY();
            }
            draw();
        });
        setOnMouseReleased(event -> {
            if (panning) onViewport.accept(new Viewport(centerX, centerY, zoom));
            if (tileMoving && (tileMoveX != 0 || tileMoveY != 0)) {
                try {
                    var map = editingMap;
                    beginVisualCommit(PendingVisual.TILE_MOVE, tileMoveX, tileMoveY);
                    onTileChange.accept(
                            new p.studio.api.project.SceneTilemap(
                                    map.id(),
                                    map.name(),
                                    map.glyphBank(),
                                    map.tileSize(),
                                    map.layer(),
                                    Math.addExact(map.x(), tileMoveX),
                                    Math.addExact(map.y(), tileMoveY),
                                    map.parallaxX(),
                                    map.parallaxY(),
                                    map.cells()));
                } catch (SceneEditRejected failure) {
                    finishVisualCommit();
                    tileError.accept(failure);
                } catch (ArithmeticException ignored) {
                }
            }
            if (tilePainting && !tileGesture.isEmpty()) commitTileGesture();
            tilePainting = false;
            tileMoving = false;
            if (pendingVisual != PendingVisual.TILE_PAINT) tileGesture.clear();
            tileMoveX = 0;
            tileMoveY = 0;
            if (moving && (dragX != 0 || dragY != 0)) {
                var move = new Move(List.copyOf(selection), dragX, dragY);
                beginVisualCommit(PendingVisual.SPRITES, dragX, dragY);
                onMove.accept(move);
            }
            if (selecting && selectionDragged) {
                long left = Math.min(worldX(anchorX), worldX(event.getX()));
                long top = Math.min(worldY(anchorY), worldY(event.getY()));
                long right = Math.max(worldX(anchorX), worldX(event.getX())) + 1;
                long bottom = Math.max(worldY(anchorY), worldY(event.getY())) + 1;
                var next = new LinkedHashSet<SceneViewGeometry.Key>();
                if (event.isShiftDown() || event.isControlDown()) next.addAll(selection);
                next.addAll(
                        SceneViewGeometry.in(
                                selectableSprites(),
                                activeScene,
                                new SceneViewGeometry.Bounds(left, top, right, bottom),
                                event.isAltDown()));
                selection = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(next));
                onSelection.accept(List.copyOf(next));
            } else if (selecting && !event.isShiftDown() && !event.isControlDown()) {
                selection = Set.of();
                onSelection.accept(List.of());
            }
            moving = false;
            panning = false;
            selecting = false;
            dragX = 0;
            dragY = 0;
            draw();
        });
        setOnContextMenuRequested(event -> {
            if (editingMap != null || !editable || event.getX() < 30 || event.getY() < 20) return;
            var candidates =
                    SceneViewGeometry.at(
                            selectableSprites(),
                            activeScene,
                            worldX(event.getX()),
                            worldY(event.getY()));
            if (candidates.isEmpty()) return;
            var menu = new ContextMenu();
            for (var candidate : candidates) {
                var item =
                        new MenuItem(
                                objectNames.getOrDefault(
                                        candidate.key(), candidate.key().object()));
                item.setOnAction(action -> {
                    selection = Set.of(candidate.key());
                    onSelection.accept(List.of(candidate.key()));
                    draw();
                });
                menu.getItems().add(item);
            }
            menu.show(this, event.getScreenX(), event.getScreenY());
            event.consume();
        });
    }

    void onSelection(Consumer<List<SceneViewGeometry.Key>> listener) {
        onSelection = listener;
    }

    void onMove(Consumer<Move> listener) {
        onMove = listener;
    }

    void deferVisualCommit(Runnable started) {
        deferVisualCommit = true;
        onVisualCommit = started;
    }

    private void beginVisualCommit(PendingVisual kind, int x, int y) {
        if (!deferVisualCommit) return;
        pendingVisual = kind;
        if (kind == PendingVisual.TILE_PAINT) {
            pendingTileTool = tileTool;
            pendingTileImage = brushImage;
        }
        pendingSelection = kind == PendingVisual.SPRITES ? Set.copyOf(selection) : Set.of();
        pendingX = x;
        pendingY = y;
        onVisualCommit.run();
    }

    void finishVisualCommit() {
        pendingVisual = PendingVisual.NONE;
        pendingTileTool = null;
        pendingTileImage = null;
        pendingSelection = Set.of();
        pendingX = 0;
        pendingY = 0;
        tileGesture.clear();
        if (pendingMapUpdate != null) {
            editingMap = pendingMapUpdate;
            editingBounds = editingMap.bounds().orElse(null);
            pendingMapUpdate = null;
        }
        draw();
    }

    void onViewport(Consumer<Viewport> listener) {
        onViewport = listener;
    }

    void setObjectNames(Map<SceneViewGeometry.Key, String> value) {
        objectNames = Map.copyOf(value);
    }

    void setWorldPositions(Map<SceneViewGeometry.Key, long[]> value) {
        worldPositions = Map.copyOf(value);
    }

    void shiftWorldPositions(Set<SceneViewGeometry.Key> moved, int dx, int dy) {
        var updated = new HashMap<SceneViewGeometry.Key, long[]>();
        worldPositions.forEach((key, position) ->
                updated.put(
                        key,
                        moved.contains(key)
                                ? new long[] {position[0] + dx, position[1] + dy}
                                : position));
        worldPositions = Map.copyOf(updated);
    }

    SceneViewGeometry.TilePixels pendingTilePixels() {
        if (pendingVisual != PendingVisual.TILE_PAINT || pendingTileImage == null) return null;
        int width = (int) pendingTileImage.getWidth(), height = (int) pendingTileImage.getHeight();
        var reader = pendingTileImage.getPixelReader();
        if (reader == null || width <= 0 || height <= 0) return null;
        var pixels = new int[Math.multiplyExact(width, height)];
        reader.getPixels(0, 0, width, height, PixelFormat.getIntArgbInstance(), pixels, 0, width);
        return new SceneViewGeometry.TilePixels(width, height, pixels);
    }

    void setAncestors(Map<SceneViewGeometry.Key, Set<SceneViewGeometry.Key>> value) {
        ancestors = Map.copyOf(value);
    }

    void setViewport(Viewport value) {
        centerX = value.centerX();
        centerY = value.centerY();
        zoom = value.zoom();
        draw();
    }

    void setEditable(boolean value) {
        editable = value;
    }

    void setSelectionColor(Color value) {
        selectionColor = value;
        draw();
    }

    void setSelection(List<SceneViewGeometry.Key> value) {
        selection = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(value));
        draw();
    }

    void setScene(
            String active,
            Set<String> visible,
            double opacity,
            List<SceneViewGeometry.Sprite> items) {
        setScene(active, visible, opacity, items, Set.of(), List.of());
    }

    void setScene(
            String active,
            Set<String> visible,
            double opacity,
            List<SceneViewGeometry.Sprite> items,
            Set<String> tileVisible,
            List<SceneViewGeometry.MapTile> tiles) {
        tileVisibleScenes = Set.copyOf(tileVisible);
        mapTiles =
                tiles.stream()
                        .sorted(
                                java.util.Comparator.comparingInt(SceneViewGeometry.MapTile::layer)
                                        .thenComparingInt(
                                                tile -> tile.scene().equals(active) ? 1 : 0))
                        .toList();
        mapTilesByLayer =
                java.util.stream.IntStream.range(0, 8)
                        .mapToObj(layer ->
                                mapTiles.stream().filter(tile -> tile.layer() == layer).toList())
                        .toList();
        tileImages
                .keySet()
                .retainAll(
                        mapTiles.stream()
                                .map(SceneViewGeometry.MapTile::image)
                                .collect(java.util.stream.Collectors.toSet()));
        for (var tile : mapTiles)
            tileImages.computeIfAbsent(
                    tile.image(),
                    image -> {
                        var result = new WritableImage(image.width(), image.height());
                        result.getPixelWriter()
                                .setPixels(
                                        0,
                                        0,
                                        image.width(),
                                        image.height(),
                                        PixelFormat.getIntArgbInstance(),
                                        image.pixels(),
                                        0,
                                        image.width());
                        return result;
                    });
        if (!java.util.Objects.equals(activeScene, active)
                || active == null
                || !visible.contains(active)) {
            moving = false;
            selecting = false;
            dragX = 0;
            dragY = 0;
        }
        activeScene = active;
        visibleScenes = Set.copyOf(visible);
        inactiveOpacity = Math.clamp(opacity, 0, 1);
        var ordered = SceneViewGeometry.ordered(items);
        if (!sprites.equals(ordered)) {
            moving = false;
            selecting = false;
            dragX = 0;
            dragY = 0;
            sprites = ordered;
            images.clear();
            for (var item : sprites) {
                var image = new WritableImage(item.width(), item.height());
                image.getPixelWriter()
                        .setPixels(
                                0,
                                0,
                                item.width(),
                                item.height(),
                                PixelFormat.getIntArgbInstance(),
                                item.pixels(),
                                0,
                                item.width());
                images.put(item, image);
            }
        }
        draw();
    }

    void editTilemap(
            String scene,
            p.studio.api.project.SceneTilemap map,
            boolean writable,
            Consumer<p.studio.api.project.SceneTilemap> changed,
            Consumer<p.studio.api.project.SceneTilemap.Cell> picked) {
        tileFillDebounce.stop();
        restoreFillCursor();
        // A released fill is already a confirmed edit. Changing selection must not
        // invalidate its asynchronous result or complete its publication barrier.
        tileFillRevision++;
        editingScene = scene;
        editingMap = map;
        pendingMapUpdate = null;
        editingBounds = map == null ? null : map.bounds().orElse(null);
        tileWritable = writable;
        onTileChange = changed == null ? ignored -> {} : changed;
        onTilePick = picked == null ? ignored -> {} : picked;
        tilePainting = false;
        tileMoving = false;
        tileGesture.clear();
        tileHover = null;
        tileMoveX = 0;
        tileMoveY = 0;
        draw();
    }

    void updateTilemapContents(p.studio.api.project.SceneTilemap map) {
        if (editingMap == null || !editingMap.id().equals(map.id())) return;
        if (pendingVisual != PendingVisual.NONE) {
            pendingMapUpdate = map;
            return;
        }
        editingMap = map;
        editingBounds = map.bounds().orElse(null);
        draw();
    }

    void tileBrush(
            TileTool tool,
            String tile,
            String palette,
            boolean flipX,
            boolean flipY,
            boolean grid,
            javafx.scene.image.Image image) {
        if (tileTool != tool && !tilePainting) {
            tileFillDebounce.stop();
            restoreFillCursor();
            tileFillRevision++;
            if (pendingVisual != PendingVisual.TILE_PAINT) tileGesture.clear();
        }
        tileTool = tool;
        brushTile = tile;
        brushPalette = palette;
        brushFlipX = flipX;
        brushFlipY = flipY;
        tileGrid = grid;
        brushImage = image;
        if (tool == TileTool.FILL
                && editingMap != null
                && tileWritable
                && tileHover != null
                && tile != null
                && palette != null
                && !fillOutside(tileHover)
                && (cachedFillMap != editingMap || !cachedFillRegion.contains(tileHover))) {
            showFillCursor();
            tileFillDebounce.playFromStart();
        }
        draw();
    }

    void tileErrors(Consumer<Throwable> errors) {
        tileError = java.util.Objects.requireNonNull(errors);
    }

    private void commitTileGesture() {
        if (editingMap == null || tileGesture.isEmpty()) return;
        var updated =
                p.studio.api.project.SceneTilemapEdits.apply(
                        editingMap,
                        tileGesture,
                        tileTool == TileTool.ERASER ? null : brushTile,
                        tileTool == TileTool.ERASER ? null : brushPalette,
                        brushFlipX,
                        brushFlipY);
        if (!updated.equals(editingMap)) {
            beginVisualCommit(PendingVisual.TILE_PAINT, 0, 0);
            try {
                onTileChange.accept(updated);
            } catch (SceneEditRejected failure) {
                finishVisualCommit();
                tileError.accept(failure);
            }
        }
    }

    private void requestClickFill(p.studio.api.project.SceneTilemapEdits.Position cell) {
        var pending = new PendingClickFill();
        pendingClickFill = pending;
        fillIdle = pending.completion;
        showFillCursor();
        pending.scene.setCursor(javafx.scene.Cursor.WAIT);
        pending.scene.addEventFilter(javafx.scene.input.InputEvent.ANY, pending.blocker);
        pending.timer =
                new javafx.animation.AnimationTimer() {
                    private boolean cursorPulse;

                    @Override
                    public void handle(long now) {
                        if (!cursorPulse) {
                            cursorPulse = true;
                            return;
                        }
                        stop();
                        finishClickFill(pending, cell);
                    }
                };
        pending.timer.start();
    }

    private void finishClickFill(
            PendingClickFill pending, p.studio.api.project.SceneTilemapEdits.Position cell) {
        if (pendingClickFill != pending) return;
        Throwable error = null;
        try {
            var region =
                    p.studio.api.project.SceneTilemapEdits.fillRegion(
                            pending.map, cell, tileBudget());
            cachedFillMap = pending.map;
            cachedFillRegion = region;
            if (pending.released) {
                var updated =
                        p.studio.api.project.SceneTilemapEdits.apply(
                                pending.map,
                                region,
                                pending.tile,
                                pending.palette,
                                pending.flipX,
                                pending.flipY);
                if (!updated.equals(pending.map)) {
                    if (editingMap == pending.map) {
                        tileGesture.clear();
                        tileGesture.addAll(region);
                        beginVisualCommit(PendingVisual.TILE_PAINT, 0, 0);
                    }
                    pending.changed.accept(updated);
                }
                tilePainting = false;
                if (pendingVisual != PendingVisual.TILE_PAINT) tileGesture.clear();
            } else if (editingMap == pending.map) {
                tileGesture.clear();
                tileGesture.addAll(region);
            }
        } catch (RuntimeException failure) {
            error = failure;
            tilePainting = false;
            finishVisualCommit();
            tileError.accept(failure);
        } finally {
            clearClickFill(pending);
            draw();
            if (error == null) pending.completion.complete(null);
            else pending.completion.completeExceptionally(error);
            if (fillIdle == pending.completion)
                fillIdle = java.util.concurrent.CompletableFuture.completedFuture(null);
        }
    }

    private void cancelClickFill(PendingClickFill pending) {
        if (pendingClickFill != pending) return;
        tilePainting = false;
        tileGesture.clear();
        clearClickFill(pending);
        draw();
        pending.completion.complete(null);
    }

    private void clearClickFill(PendingClickFill pending) {
        pending.timer.stop();
        pending.scene.removeEventFilter(javafx.scene.input.InputEvent.ANY, pending.blocker);
        if (pending.scene.getCursor() == javafx.scene.Cursor.WAIT)
            pending.scene.setCursor(pending.previousSceneCursor);
        restoreFillCursor();
        pendingClickFill = null;
    }

    private void requestFill(p.studio.api.project.SceneTilemapEdits.Position cell) {
        ++tileFillRevision;
        tileGesture.clear();
        try {
            if (editingMap != cachedFillMap || !cachedFillRegion.contains(cell)) {
                showFillCursor();
                cachedFillRegion =
                        p.studio.api.project.SceneTilemapEdits.fillRegion(
                                editingMap, cell, tileBudget());
                cachedFillMap = editingMap;
            }
            tileGesture.addAll(cachedFillRegion);
        } catch (RuntimeException failure) {
            tilePainting = false;
            tileError.accept(failure);
        } finally {
            restoreFillCursor();
        }
        draw();
    }

    private void showFillCursor() {
        if (fillCursorActive) return;
        previousFillCursor = getCursor();
        fillCursorActive = true;
        setCursor(javafx.scene.Cursor.WAIT);
    }

    private void restoreFillCursor() {
        if (!fillCursorActive) return;
        setCursor(previousFillCursor);
        previousFillCursor = null;
        fillCursorActive = false;
    }

    private static int tileBudget() {
        return (int)
                Math.min(Integer.MAX_VALUE, Math.max(1L, Runtime.getRuntime().maxMemory() / 2048L));
    }

    private p.studio.api.project.SceneTilemapEdits.Position tilePosition(double x, double y) {
        long col = Math.floorDiv(worldX(x), editingMap.tileSize()) - editingMap.x();
        long row = Math.floorDiv(worldY(y), editingMap.tileSize()) - editingMap.y();
        if (col < Integer.MIN_VALUE
                || col > Integer.MAX_VALUE
                || row < Integer.MIN_VALUE
                || row > Integer.MAX_VALUE) return null;
        return new p.studio.api.project.SceneTilemapEdits.Position((int) col, (int) row);
    }

    private long worldX(double x) {
        return (long) Math.floor((x - getWidth() / 2) / zoom + centerX);
    }

    private long worldY(double y) {
        return (long) Math.floor((y - getHeight() / 2) / zoom + centerY);
    }

    private double screenX(double x) {
        return (x - centerX) * zoom + getWidth() / 2;
    }

    private double screenY(double y) {
        return (y - centerY) * zoom + getHeight() / 2;
    }

    private List<SceneViewGeometry.Sprite> selectableSprites() {
        return sprites.stream()
                .filter(sprite -> visibleScenes.contains(sprite.key().scene()))
                .toList();
    }

    void setCameraObjects(Set<SceneViewGeometry.Key> cameras) {
        cameraObjects = Set.copyOf(cameras);
        draw();
    }

    private SceneViewGeometry.Bounds selectionBounds() {
        long left = Long.MAX_VALUE,
                top = Long.MAX_VALUE,
                right = Long.MIN_VALUE,
                bottom = Long.MIN_VALUE;
        for (var key : selection) {
            if (!key.scene().equals(activeScene) || !visibleScenes.contains(key.scene())) continue;
            var sprite =
                    sprites.stream()
                            .filter(item -> item.key().equals(key))
                            .findFirst()
                            .orElse(null);
            if (sprite != null) {
                left = Math.min(left, sprite.x());
                top = Math.min(top, sprite.y());
                right = Math.max(right, (long) sprite.x() + sprite.width());
                bottom = Math.max(bottom, (long) sprite.y() + sprite.height());
            } else {
                var point = worldPositions.get(key);
                if (point == null) continue;
                left = Math.min(left, point[0]);
                top = Math.min(top, point[1]);
                right = Math.max(right, point[0]);
                bottom = Math.max(bottom, point[1]);
            }
        }
        return left == Long.MAX_VALUE
                ? null
                : new SceneViewGeometry.Bounds(left, top, right, bottom);
    }

    private void draw() {
        var g = canvas.getGraphicsContext2D();
        g.setGlobalAlpha(1);
        g.setFill(Color.web("#202327"));
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setImageSmoothing(false);
        for (int layer = 0; layer < 8; layer++) {
            for (var sprite : sprites) {
                if (sprite.layer() != layer || !visibleScenes.contains(sprite.key().scene()))
                    continue;
                var movingSelection =
                        pendingVisual == PendingVisual.SPRITES ? pendingSelection : selection;
                boolean isSelected =
                        (moving || pendingVisual == PendingVisual.SPRITES)
                                && (movingSelection.contains(sprite.key())
                                        || ancestors.getOrDefault(sprite.key(), Set.of()).stream()
                                                .anyMatch(movingSelection::contains));
                g.setGlobalAlpha(sprite.key().scene().equals(activeScene) ? 1 : inactiveOpacity);
                g.drawImage(
                        images.get(sprite),
                        screenX(
                                (double) sprite.x()
                                        + (isSelected ? (moving ? dragX : pendingX) : 0)),
                        screenY(
                                (double) sprite.y()
                                        + (isSelected ? (moving ? dragY : pendingY) : 0)),
                        sprite.width() * zoom,
                        sprite.height() * zoom);
            }
            for (var tile : mapTilesByLayer.get(layer)) {
                if (!tileVisibleScenes.contains(tile.scene())) continue;
                boolean current =
                        editingMap != null
                                && editingMap.id().equals(tile.map())
                                && tile.scene().equals(editingScene);
                if (current
                        && (tilePainting || pendingVisual == PendingVisual.TILE_PAINT)
                        && tileGesture.contains(
                                new p.studio.api.project.SceneTilemapEdits.Position(
                                        (int) Math.floorDiv(tile.x(), editingMap.tileSize())
                                                - editingMap.x(),
                                        (int) Math.floorDiv(tile.y(), editingMap.tileSize())
                                                - editingMap.y()))) continue;
                double left =
                        screenX(
                                tile.x()
                                        + (current
                                                        && (tileMoving
                                                                || pendingVisual
                                                                        == PendingVisual.TILE_MOVE)
                                                ? (long) (tileMoving ? tileMoveX : pendingX)
                                                        * editingMap.tileSize()
                                                : 0));
                double top =
                        screenY(
                                tile.y()
                                        + (current
                                                        && (tileMoving
                                                                || pendingVisual
                                                                        == PendingVisual.TILE_MOVE)
                                                ? (long) (tileMoving ? tileMoveY : pendingY)
                                                        * editingMap.tileSize()
                                                : 0));
                double width = tile.image().width() * zoom, height = tile.image().height() * zoom;
                if (left + width <= 0
                        || top + height <= 0
                        || left >= getWidth()
                        || top >= getHeight()) continue;
                g.setGlobalAlpha(tile.scene().equals(activeScene) ? 1 : inactiveOpacity);
                g.drawImage(tileImages.get(tile.image()), left, top, width, height);
            }
        }
        g.setGlobalAlpha(1);
        if (editingMap != null && tileWritable && tileVisibleScenes.contains(editingScene)) {
            int size = editingMap.tileSize();
            if (tileGrid) {
                double step = size * zoom;
                int multiple = Math.max(1, (int) Math.ceil(8 / step));
                double screenStep = step * multiple;
                double ox = screenX(((long) editingMap.x()) * size);
                double oy = screenY(((long) editingMap.y()) * size);
                double startX = ox - Math.floor(ox / screenStep) * screenStep;
                double startY = oy - Math.floor(oy / screenStep) * screenStep;
                g.setStroke(Color.rgb(255, 255, 255, .18));
                g.setLineWidth(1);
                for (double x = startX; x < getWidth(); x += screenStep)
                    g.strokeLine(x, 20, x, getHeight());
                for (double y = startY; y < getHeight(); y += screenStep)
                    g.strokeLine(30, y, getWidth(), y);
            }
            var preview = new LinkedHashSet<>(tileGesture);
            if (!tilePainting
                    && pendingVisual == PendingVisual.NONE
                    && tileTool != TileTool.FILL
                    && tileHover != null) preview.add(tileHover);
            g.setGlobalAlpha(.65);
            var previewTool =
                    pendingVisual == PendingVisual.TILE_PAINT && !tilePainting
                            ? pendingTileTool
                            : tileTool;
            var previewImage =
                    pendingVisual == PendingVisual.TILE_PAINT && !tilePainting
                            ? pendingTileImage
                            : brushImage;
            for (var cell : preview) {
                double x = screenX(((long) editingMap.x() + cell.x()) * size);
                double y = screenY(((long) editingMap.y() + cell.y()) * size);
                if (previewTool != TileTool.ERASER && previewImage != null)
                    g.drawImage(previewImage, x, y, size * zoom, size * zoom);
                else {
                    g.setStroke(Color.WHITE);
                    g.strokeRect(x, y, size * zoom, size * zoom);
                }
            }
            g.setGlobalAlpha(1);
            if (!tilePainting
                    && tileTool == TileTool.FILL
                    && tileHover != null
                    && fillOutside(tileHover)) {
                double left = screenX(((long) editingMap.x() + tileHover.x()) * size);
                double top = screenY(((long) editingMap.y() + tileHover.y()) * size);
                double side = size * zoom;
                g.setStroke(Color.RED);
                g.setLineWidth(2);
                g.strokeRect(left, top, side, side);
                g.strokeLine(left, top, left + side, top + side);
                g.strokeLine(left + side, top, left, top + side);
            }
            double x =
                    screenX(
                            ((long) editingMap.x()
                                            + (pendingVisual == PendingVisual.TILE_MOVE
                                                    ? pendingX
                                                    : tileMoveX))
                                    * size);
            double y =
                    screenY(
                            ((long) editingMap.y()
                                            + (pendingVisual == PendingVisual.TILE_MOVE
                                                    ? pendingY
                                                    : tileMoveY))
                                    * size);
            g.setLineWidth(2);
            g.setStroke(Color.RED);
            g.strokeLine(x, y, x + 24, y);
            g.setFill(Color.RED);
            g.fillPolygon(new double[] {x + 29, x + 21, x + 21}, new double[] {y, y - 4, y + 4}, 3);
            g.setStroke(Color.LIMEGREEN);
            g.strokeLine(x, y, x, y + 24);
            g.setFill(Color.LIMEGREEN);
            g.fillPolygon(new double[] {x, x - 4, x + 4}, new double[] {y + 29, y + 21, y + 21}, 3);
            g.setFill(Color.WHITE);
            g.fillRect(x - 3, y - 3, 6, 6);
        }
        g.setGlobalAlpha(1);
        g.setStroke(selectionColor);
        g.setLineWidth(1);
        for (var key : selection) {
            if (!cameraObjects.contains(key) || !visibleScenes.contains(key.scene())) continue;
            var point = worldPositions.get(key);
            if (point == null) continue;
            int dx = moving ? dragX : pendingVisual == PendingVisual.SPRITES ? pendingX : 0,
                    dy = moving ? dragY : pendingVisual == PendingVisual.SPRITES ? pendingY : 0;
            g.strokeRect(screenX(point[0] + dx), screenY(point[1] + dy), 640 * zoom, 360 * zoom);
        }
        var box = selectionBounds();
        if (box != null) {
            int dx = moving ? dragX : pendingVisual == PendingVisual.SPRITES ? pendingX : 0,
                    dy = moving ? dragY : pendingVisual == PendingVisual.SPRITES ? pendingY : 0;
            g.setStroke(selectionColor);
            g.setLineWidth(1);
            double sx = screenX(box.left() + dx), sy = screenY(box.top() + dy);
            g.strokeRect(
                    sx, sy, (box.right() - box.left()) * zoom, (box.bottom() - box.top()) * zoom);
            g.setStroke(Color.RED);
            g.setLineWidth(2);
            g.strokeLine(sx, sy, sx + 24, sy);
            g.strokeLine(sx + 24, sy, sx + 19, sy - 4);
            g.strokeLine(sx + 24, sy, sx + 19, sy + 4);
            g.setStroke(Color.LIMEGREEN);
            g.strokeLine(sx, sy, sx, sy + 24);
            g.strokeLine(sx, sy + 24, sx - 4, sy + 19);
            g.strokeLine(sx, sy + 24, sx + 4, sy + 19);
        }
        if (selecting) {
            g.setStroke(Color.WHITE);
            g.strokeRect(
                    Math.min(anchorX, dragX),
                    Math.min(anchorY, dragY),
                    Math.abs(dragX - anchorX),
                    Math.abs(dragY - anchorY));
        }
        drawRulers();
    }

    boolean fillOutside(p.studio.api.project.SceneTilemapEdits.Position cell) {
        if (editingMap == null) return true;
        var bounds = editingBounds;
        return bounds == null
                || cell.x() < bounds.minX()
                || cell.x() > bounds.maxX()
                || cell.y() < bounds.minY()
                || cell.y() > bounds.maxY();
    }

    private void drawRulers() {
        var g = canvas.getGraphicsContext2D();
        g.setFill(Color.web("#30343a"));
        g.fillRect(0, 0, getWidth(), 20);
        g.fillRect(0, 0, 30, getHeight());
        g.setStroke(Color.LIGHTGRAY);
        g.setFill(Color.LIGHTGRAY);
        g.setLineWidth(1);
        long step = 8;
        while (step * zoom < 36 && step < (1L << 32)) step *= 2;
        g.save();
        g.beginPath();
        g.rect(30, 0, Math.max(0, getWidth() - 30), 20);
        g.clip();
        long x0 = Math.floorDiv(worldX(30), step) * step;
        for (long x = x0; screenX(x) < getWidth(); x += step) {
            double sx = screenX(x);
            if (sx < 30) continue;
            g.strokeLine(sx, 15, sx, 20);
            g.fillText(Long.toString(x), sx + 2, 12);
        }
        if (zoom >= 4) {
            long firstX = worldX(30), lastX = worldX(getWidth());
            for (long x = firstX; x <= lastX; x++) g.fillRect(screenX(x), 18, 1, 1);
        }
        g.restore();
        g.save();
        g.beginPath();
        g.rect(0, 20, 30, Math.max(0, getHeight() - 20));
        g.clip();
        long y0 = Math.floorDiv(worldY(20), step) * step;
        for (long y = y0; screenY(y) < getHeight(); y += step) {
            double sy = screenY(y);
            if (sy < 20) continue;
            g.strokeLine(25, sy, 30, sy);
            g.fillText(Long.toString(y), 1, sy - 2);
        }
        if (zoom >= 4) {
            long firstY = worldY(20), lastY = worldY(getHeight());
            for (long y = firstY; y <= lastY; y++) g.fillRect(28, screenY(y), 1, 1);
        }
        g.restore();
    }
}
