package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeType;
import p.studio.api.assets.ImageLibrary;

/** Scroll a logical image surface. The backing canvas is only as large as the visible viewport. */
final class ImageCropViewport extends ScrollPane {
    private final WritableImage image;
    private final Pane surface = new Pane();
    private final Canvas canvas = new Canvas();
    private final Rectangle brush = new Rectangle();
    private final IntConsumer zoomChanged;
    private final BiPredicate<Integer, Integer> available;
    private List<ImageLibrary.Crop> crops = List.of();
    private final Set<String> used;
    private int zoom, cropWidth, cropHeight;
    private boolean free, panning, pointing;
    private double mouseX, mouseY, panX, panY, panLeft, panTop;

    ImageCropViewport(
            ImageLibrary.Source source,
            Set<String> used,
            BiPredicate<Integer, Integer> available,
            BiConsumer<Integer, Integer> place,
            IntConsumer zoomChanged) {
        this.used = used;
        this.available = available;
        this.zoomChanged = zoomChanged;
        image = new WritableImage(source.width(), source.height());
        var writer = image.getPixelWriter();
        for (int y = 0; y < source.height(); y++)
            for (int x = 0; x < source.width(); x++)
                writer.setArgb(x, y, source.bitmap().argb(x, y));

        canvas.setId("import-preview");
        canvas.setManaged(false);
        brush.setId("import-brush");
        brush.setManaged(false);
        brush.setMouseTransparent(true);
        brush.setStrokeType(StrokeType.INSIDE);
        brush.setStrokeWidth(2);
        brush.setVisible(false);
        surface.getChildren().addAll(canvas, brush);
        setContent(surface);
        setId("import-viewport");
        setPrefViewportWidth(800);
        setPrefViewportHeight(520);
        viewportBoundsProperty().addListener((o, a, b) -> draw());
        hvalueProperty().addListener((o, a, b) -> draw());
        vvalueProperty().addListener((o, a, b) -> draw());
        setZoom(Math.clamp((int) Math.min(800.0 / source.width(), 520.0 / source.height()), 1, 4));
        canvas.setOnMouseMoved(this::point);
        canvas.setOnMouseExited(e -> {
            pointing = false;
            brush.setVisible(false);
        });
        canvas.setOnMouseClicked(e -> {
            if (free && e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                point(e);
                if (brush.isVisible()) place.accept(brushX(), brushY());
            }
        });
        addEventFilter(
                ScrollEvent.SCROLL,
                e -> {
                    if (e.getDeltaY() == 0) return;
                    Point2D cursor = canvas.sceneToLocal(e.getSceneX(), e.getSceneY());
                    mouseX = cursor.getX();
                    mouseY = cursor.getY();
                    double x = (canvas.getLayoutX() + mouseX) / zoom,
                            y = (canvas.getLayoutY() + mouseY) / zoom;
                    int next = Math.clamp(zoom + (e.getDeltaY() > 0 ? 1 : -1), 1, 16);
                    if (next != zoom) {
                        setZoom(next);
                        scrollToPixel(x * zoom - mouseX, y * zoom - mouseY);
                    }
                    e.consume();
                });
        canvas.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.MIDDLE) return;
            panning = true;
            panX = e.getScreenX();
            panY = e.getScreenY();
            panLeft = canvas.getLayoutX();
            panTop = canvas.getLayoutY();
            canvas.setCursor(Cursor.CLOSED_HAND);
            brush.setVisible(false);
            e.consume();
        });
        canvas.setOnMouseDragged(e -> {
            if (!panning) return;
            scrollToPixel(panLeft + panX - e.getScreenX(), panTop + panY - e.getScreenY());
            e.consume();
        });
        canvas.setOnMouseReleased(e -> {
            if (e.getButton() == MouseButton.MIDDLE) {
                panning = false;
                canvas.setCursor(Cursor.DEFAULT);
                point(e);
                e.consume();
            }
        });
    }

    private void setZoom(int next) {
        zoom = next;
        surface.setPrefSize(image.getWidth() * zoom, image.getHeight() * zoom);
        surface.setMinSize(USE_PREF_SIZE, USE_PREF_SIZE);
        zoomChanged.accept(zoom);
        draw();
    }

    private void scrollToPixel(double left, double top) {
        double w = surface.getPrefWidth() - getViewportBounds().getWidth();
        double h = surface.getPrefHeight() - getViewportBounds().getHeight();
        setHvalue(w <= 0 ? 0 : Math.clamp(left / w, 0, 1));
        setVvalue(h <= 0 ? 0 : Math.clamp(top / h, 0, 1));
    }

    void show(List<ImageLibrary.Crop> crops, int cropWidth, int cropHeight, boolean free) {
        this.crops = crops;
        this.cropWidth = cropWidth;
        this.cropHeight = cropHeight;
        this.free = free;
        draw();
    }

    private void point(MouseEvent e) {
        mouseX = e.getX();
        mouseY = e.getY();
        pointing = true;
        updateBrush();
    }

    private int brushX() {
        return Math.clamp(
                (int) ((canvas.getLayoutX() + mouseX) / zoom) - cropWidth / 2,
                0,
                (int) image.getWidth() - cropWidth);
    }

    private int brushY() {
        return Math.clamp(
                (int) ((canvas.getLayoutY() + mouseY) / zoom) - cropHeight / 2,
                0,
                (int) image.getHeight() - cropHeight);
    }

    private void updateBrush() {
        brush.setVisible(
                pointing
                        && free
                        && !panning
                        && cropWidth <= image.getWidth()
                        && cropHeight <= image.getHeight());
        if (!brush.isVisible()) return;
        int x = brushX(), y = brushY();
        var color = available.test(x, y) ? Color.LIMEGREEN : Color.RED;
        brush.setWidth(cropWidth * zoom);
        brush.setHeight(cropHeight * zoom);
        brush.relocate(x * zoom, y * zoom);
        brush.setStroke(color);
        brush.setFill(color.deriveColor(0, 1, 1, .2));
    }

    private void draw() {
        double w = Math.min(image.getWidth() * zoom, Math.ceil(getViewportBounds().getWidth()));
        double h = Math.min(image.getHeight() * zoom, Math.ceil(getViewportBounds().getHeight()));
        if (w <= 0 || h <= 0) return;
        double left = Math.round(getHvalue() * (image.getWidth() * zoom - w));
        double top = Math.round(getVvalue() * (image.getHeight() * zoom - h));
        canvas.relocate(left, top);
        canvas.setWidth(w);
        canvas.setHeight(h);
        var g = canvas.getGraphicsContext2D();
        g.save();
        g.translate(-left, -top);
        for (int y = (int) top / 12; y * 12 < top + h; y++)
            for (int x = (int) left / 12; x * 12 < left + w; x++) {
                g.setFill((x + y) % 2 == 0 ? Color.LIGHTGRAY : Color.WHITE);
                g.fillRect(x * 12, y * 12, 12, 12);
            }
        g.setImageSmoothing(false);
        g.drawImage(image, 0, 0, image.getWidth() * zoom, image.getHeight() * zoom);
        g.setLineWidth(2);
        for (var c : crops) {
            double x = c.column() * zoom,
                    y = c.row() * zoom,
                    cw = c.width() * zoom,
                    ch = c.height() * zoom;
            if (x + cw < left || y + ch < top || x > left + w || y > top + h) continue;
            g.setStroke(used.contains(c.id()) ? Color.ORANGE : Color.CYAN);
            g.strokeRect(x + 1, y + 1, cw - 2, ch - 2);
        }
        g.restore();
        updateBrush();
    }
}
