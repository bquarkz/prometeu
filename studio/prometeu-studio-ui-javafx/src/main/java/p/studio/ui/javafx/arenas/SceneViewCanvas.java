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

    SceneViewCanvas() {
        getChildren().add(canvas);
        setFocusTraversable(true);
        setMinSize(64, 64);
        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());
        widthProperty().addListener((o, a, b) -> draw());
        heightProperty().addListener((o, a, b) -> draw());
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
                        space = false;
                        panning = false;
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
            if (moving && (dragX != 0 || dragY != 0))
                onMove.accept(new Move(List.copyOf(selection), dragX, dragY));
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
            if (!editable || event.getX() < 30 || event.getY() < 20) return;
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

    void onViewport(Consumer<Viewport> listener) {
        onViewport = listener;
    }

    void setObjectNames(Map<SceneViewGeometry.Key, String> value) {
        objectNames = Map.copyOf(value);
    }

    void setWorldPositions(Map<SceneViewGeometry.Key, long[]> value) {
        worldPositions = Map.copyOf(value);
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
        for (var sprite : sprites) {
            if (!visibleScenes.contains(sprite.key().scene())) continue;
            boolean isSelected =
                    moving
                            && (selection.contains(sprite.key())
                                    || ancestors.getOrDefault(sprite.key(), Set.of()).stream()
                                            .anyMatch(selection::contains));
            g.setGlobalAlpha(sprite.key().scene().equals(activeScene) ? 1 : inactiveOpacity);
            g.drawImage(
                    images.get(sprite),
                    screenX((double) sprite.x() + (isSelected ? dragX : 0)),
                    screenY((double) sprite.y() + (isSelected ? dragY : 0)),
                    sprite.width() * zoom,
                    sprite.height() * zoom);
        }
        g.setGlobalAlpha(1);
        g.setStroke(selectionColor);
        g.setLineWidth(1);
        for (var key : selection) {
            if (!cameraObjects.contains(key) || !visibleScenes.contains(key.scene())) continue;
            var point = worldPositions.get(key);
            if (point == null) continue;
            int dx = moving ? dragX : 0, dy = moving ? dragY : 0;
            g.strokeRect(screenX(point[0] + dx), screenY(point[1] + dy), 640 * zoom, 360 * zoom);
        }
        var box = selectionBounds();
        if (box != null) {
            int dx = moving ? dragX : 0, dy = moving ? dragY : 0;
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
