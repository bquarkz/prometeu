package p.studio.ui.javafx.arenas;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import p.studio.api.assets.GlyphBanks;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.assets.AtlasViewport;

/** Read-only selection policy on the same atlas viewport used by Banks. */
final class SpriteAtlas extends BorderPane {
    private final Canvas canvas = new Canvas();
    private final AtlasViewport viewport;
    private List<GlyphBanks.Entry> entries = List.of();
    private Map<String, GlyphBanks.Tile> pixels = Map.of();
    private Map<String, GlyphBanks.Point> positions = Map.of();
    private Map<String, Image> images = Map.of();
    private Set<String> published = Set.of();
    private String selected;
    private Consumer<String> onSelection = ignored -> {};
    private int width = 528, height = 528;

    SpriteAtlas(AppearanceContext context) {
        viewport = new AtlasViewport(context, canvas, new Pane(), this::draw, this::resize);
        canvas.setId("sprite-selection-atlas");
        canvas.setAccessibleText(context.text("arenas.spriteAtlasAccessible"));
        canvas.setFocusTraversable(true);
        canvas.setOnMouseClicked(event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            var point = viewport.pointAt(event.getX(), event.getY());
            String hit = null;
            if (point != null)
                for (var entry : entries) {
                    var p = positions.get(entry.id());
                    var tile = pixels.get(entry.id());
                    if (p != null
                            && tile != null
                            && published.contains(entry.id())
                            && point.x() >= p.x()
                            && point.y() >= p.y()
                            && point.x() < p.x() + tile.width()
                            && point.y() < p.y() + tile.height()) {
                        hit = entry.id();
                        break;
                    }
                }
            selected = hit;
            onSelection.accept(hit);
            draw();
        });
        setTop(viewport.controls());
        setCenter(viewport.viewport());
        setMinSize(220, 180);
        setPrefSize(560, 420);
        resize();
    }

    void onSelection(Consumer<String> listener) {
        onSelection = listener;
    }

    void show(
            List<GlyphBanks.Entry> entries,
            Map<String, GlyphBanks.Tile> pixels,
            Map<String, GlyphBanks.Point> positions,
            Set<String> published,
            String selected,
            GlyphBanks.Palette palette,
            List<GlyphBanks.Palette> palettes) {
        this.entries = entries;
        this.pixels = pixels;
        this.positions = positions;
        this.published = published;
        this.selected = selected;
        width = 528;
        height = 528;
        var mapped = new LinkedHashMap<String, Image>();
        for (var entry : entries) {
            var tile = pixels.get(entry.id());
            var point = positions.get(entry.id());
            if (tile == null || point == null) continue;
            width =
                    Math.max(
                            width,
                            point.x() + tile.width() > 528 ? point.x() + tile.width() + 64 : 528);
            height =
                    Math.max(
                            height,
                            point.y() + tile.height() > 528 ? point.y() + tile.height() + 64 : 528);
            mapped.put(
                    entry.id(), SpriteSelectionDialog.image(tile, palette, palettes, entry.id()));
        }
        images = Map.copyOf(mapped);
        viewport.setContent(!entries.isEmpty());
        resize();
    }

    private void resize() {
        viewport.setDimensions(width, height);
        draw();
    }

    private void draw() {
        viewport.layoutCanvas();
        var g = canvas.getGraphicsContext2D();
        g.setImageSmoothing(false);
        g.setFill(Color.web("#303640"));
        g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
        double zoom = viewport.zoom();
        g.save();
        g.translate(-canvas.getLayoutX(), -canvas.getLayoutY());
        var overview = new LinkedHashMap<GlyphBanks.Point, Image>();
        for (var entry : entries) {
            var point = positions.get(entry.id());
            var tile = pixels.get(entry.id());
            var image = images.get(entry.id());
            if (point == null || tile == null || image == null) continue;
            overview.put(point, image);
            double x = point.x() * zoom,
                    y = point.y() * zoom,
                    w = tile.width() * zoom,
                    h = tile.height() * zoom;
            if (x >= canvas.getLayoutX() + canvas.getWidth()
                    || x + w <= canvas.getLayoutX()
                    || y >= canvas.getLayoutY() + canvas.getHeight()
                    || y + h <= canvas.getLayoutY()) continue;
            g.drawImage(image, x, y, w, h);
            if (entry.id().equals(selected)) {
                g.setFill(Color.color(1, 0, 0, .35));
                g.fillRect(x, y, w, h);
                g.setStroke(Color.RED);
                g.setLineWidth(1);
                g.strokeRect(x, y, w, h);
            }
        }
        g.restore();
        viewport.setImages(overview);
    }
}
