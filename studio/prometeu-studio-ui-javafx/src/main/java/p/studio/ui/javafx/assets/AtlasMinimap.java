package p.studio.ui.javafx.assets;

import java.util.Map;
import java.util.function.BiConsumer;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import p.studio.api.assets.GlyphBanks;

/** Small read-only atlas overview with a draggable viewport. */
final class AtlasMinimap extends StackPane {
    private static final double SIZE = 144;
    private final Canvas canvas = new Canvas(SIZE, SIZE);
    private BiConsumer<Double, Double> navigate = (x, y) -> {};

    AtlasMinimap() {
        setId("banks-minimap");
        setPadding(new Insets(4));
        setMinSize(SIZE + 8, SIZE + 8);
        setPrefSize(SIZE + 8, SIZE + 8);
        setMaxSize(SIZE + 8, SIZE + 8);
        getStyleClass().add("bank-minimap");
        canvas.setId("banks-minimap-canvas");
        canvas.setCursor(Cursor.CROSSHAIR);
        getChildren().add(canvas);
        canvas.setOnMousePressed(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                navigate(e.getX(), e.getY());
                e.consume();
            }
        });
        canvas.setOnMouseDragged(e -> {
            if (e.isPrimaryButtonDown()) {
                navigate(e.getX(), e.getY());
                e.consume();
            }
        });
    }

    void onNavigate(BiConsumer<Double, Double> handler) {
        navigate = handler;
    }

    private double mapX, mapY, mapWidth = SIZE, mapHeight = SIZE;

    private void navigate(double x, double y) {
        navigate.accept(
                Math.max(0, Math.min(1, (x - mapX) / mapWidth)),
                Math.max(0, Math.min(1, (y - mapY) / mapHeight)));
    }

    void render(
            int widthPixels,
            int heightPixels,
            Map<GlyphBanks.Point, Image> images,
            double x,
            double y,
            double width,
            double height) {
        var g = canvas.getGraphicsContext2D();
        g.setImageSmoothing(false);
        double scale = Math.min(SIZE / widthPixels, SIZE / heightPixels);
        mapWidth = widthPixels * scale;
        mapHeight = heightPixels * scale;
        mapX = (SIZE - mapWidth) / 2;
        mapY = (SIZE - mapHeight) / 2;
        g.setFill(Color.web("#20242a"));
        g.fillRect(0, 0, SIZE, SIZE);
        g.setFill(Color.web("#303640"));
        g.fillRect(mapX, mapY, mapWidth, mapHeight);
        images.forEach((point, image) ->
                g.drawImage(
                        image,
                        mapX + point.x() * scale,
                        mapY + point.y() * scale,
                        image.getWidth() * scale,
                        image.getHeight() * scale));
        if (width > 0 && height > 0) {
            g.setStroke(Color.BLACK);
            g.setLineWidth(3);
            g.strokeRect(
                    mapX + x * mapWidth,
                    mapY + y * mapHeight,
                    width * mapWidth,
                    height * mapHeight);
            g.setStroke(Color.WHITE);
            g.setLineWidth(1);
            g.strokeRect(
                    mapX + x * mapWidth,
                    mapY + y * mapHeight,
                    width * mapWidth,
                    height * mapHeight);
        }
    }
}
