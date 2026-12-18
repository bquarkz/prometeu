package p.studio.ui.javafx.arenas;

import java.util.Locale;
import java.util.Optional;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.stage.Screen;
import javafx.stage.Window;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class SpritePivotDialog {
    record Pixel(int x, int y) {}

    private static final int MARKER_MARGIN = 10;

    static Optional<Pixel> show(
            Window owner,
            AppearanceContext context,
            Image image,
            int width,
            int height,
            int x,
            int y) {
        var dialog = new Dialog<Pixel>();
        dialog.getDialogPane().setId("sprite-pivot-dialog");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        ArenaMenus.prepare(dialog, owner, context, "spritePivotTitle", "spritePivotConfirm");
        dialog.setResizable(true);

        var zoom = new Slider(1, 16, 4);
        zoom.setId("sprite-pivot-zoom");
        zoom.setBlockIncrement(1);
        zoom.setPrefWidth(160);
        zoom.setAccessibleText(context.text("play.zoom"));
        var zoomLabel = new Label();
        zoomLabel.setId("sprite-pivot-zoom-value");
        var zoomBar = new HBox(8, new Label(context.text("play.zoom")), zoom, zoomLabel);
        zoomBar.setAlignment(Pos.CENTER_RIGHT);
        zoomBar.getStyleClass().add("code-document-toolbar");

        var checker = new Rectangle();
        checker.setId("sprite-pivot-checkerboard");
        checker.setFill(new ImagePattern(checkerPattern(), 0, 0, 16, 16, false));
        checker.relocate(MARKER_MARGIN, MARKER_MARGIN);
        var view = new Canvas();
        view.setId("sprite-pivot-image");
        view.relocate(MARKER_MARGIN, MARKER_MARGIN);
        var outerH = line(Color.BLACK, 4);
        var outerV = line(Color.BLACK, 4);
        var innerH = line(Color.WHITE, 2);
        var innerV = line(Color.WHITE, 2);
        var crosshair = new Group(outerH, outerV, innerH, innerV);
        crosshair.setMouseTransparent(true);
        crosshair.setId("sprite-pivot-marker");
        var pane = new Pane(checker, view, crosshair);
        pane.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        var centered = new StackPane(pane);
        centered.setAlignment(Pos.CENTER);
        centered.getStyleClass().add("bank-atlas-surface");
        var scroll = new ScrollPane(centered);
        scroll.setId("sprite-pivot-scroll");
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setPannable(false);
        scroll.setMinSize(0, 0);
        centered.minWidthProperty()
                .bind(
                        Bindings.createDoubleBinding(
                                () ->
                                        Math.max(
                                                pane.getPrefWidth(),
                                                scroll.getViewportBounds().getWidth()),
                                pane.prefWidthProperty(),
                                scroll.viewportBoundsProperty()));
        centered.minHeightProperty()
                .bind(
                        Bindings.createDoubleBinding(
                                () ->
                                        Math.max(
                                                pane.getPrefHeight(),
                                                scroll.getViewportBounds().getHeight()),
                                pane.prefHeightProperty(),
                                scroll.viewportBoundsProperty()));

        var selected = new Pixel[] {new Pixel(clamp(x, width), clamp(y, height))};
        var position = new Label();
        position.setId("sprite-pivot-position");
        var pointer = new Label(context.text("arenas.spritePivotPointerNone"));
        pointer.setId("sprite-pivot-pointer");
        Runnable update =
                () -> {
                    double scale = zoom.getValue();
                    double imageWidth = width * scale, imageHeight = height * scale;
                    checker.setWidth(imageWidth);
                    checker.setHeight(imageHeight);
                    if (view.getWidth() != imageWidth || view.getHeight() != imageHeight) {
                        view.setWidth(imageWidth);
                        view.setHeight(imageHeight);
                        var graphics = view.getGraphicsContext2D();
                        graphics.setImageSmoothing(false);
                        graphics.clearRect(0, 0, imageWidth, imageHeight);
                        graphics.drawImage(image, 0, 0, imageWidth, imageHeight);
                    }
                    pane.setMinSize(
                            imageWidth + 2 * MARKER_MARGIN, imageHeight + 2 * MARKER_MARGIN);
                    pane.setPrefSize(
                            imageWidth + 2 * MARKER_MARGIN, imageHeight + 2 * MARKER_MARGIN);
                    var pixel = selected[0];
                    double cx = MARKER_MARGIN + (pixel.x() + .5) * scale,
                            cy = MARKER_MARGIN + (pixel.y() + .5) * scale;
                    for (var h : new Line[] {outerH, innerH}) {
                        h.setStartX(cx - 8);
                        h.setEndX(cx + 8);
                        h.setStartY(cy);
                        h.setEndY(cy);
                    }
                    for (var v : new Line[] {outerV, innerV}) {
                        v.setStartX(cx);
                        v.setEndX(cx);
                        v.setStartY(cy - 8);
                        v.setEndY(cy + 8);
                    }
                    position.setText(
                            context.text("arenas.spritePivotPosition", pixel.x(), pixel.y()));
                    zoomLabel.setText(String.format(Locale.ROOT, "%.2f×", scale));
                };
        Runnable centerSelection =
                () ->
                        Platform.runLater(() -> {
                            double cx =
                                    pane.getLayoutX()
                                            + MARKER_MARGIN
                                            + (selected[0].x() + .5) * zoom.getValue();
                            double cy =
                                    pane.getLayoutY()
                                            + MARKER_MARGIN
                                            + (selected[0].y() + .5) * zoom.getValue();
                            double dx = centered.getWidth() - scroll.getViewportBounds().getWidth();
                            double dy =
                                    centered.getHeight() - scroll.getViewportBounds().getHeight();
                            if (dx > 0)
                                scroll.setHvalue(
                                        Math.max(
                                                0,
                                                Math.min(
                                                        1,
                                                        (cx
                                                                        - scroll.getViewportBounds()
                                                                                        .getWidth()
                                                                                / 2)
                                                                / dx)));
                            if (dy > 0)
                                scroll.setVvalue(
                                        Math.max(
                                                0,
                                                Math.min(
                                                        1,
                                                        (cy
                                                                        - scroll.getViewportBounds()
                                                                                        .getHeight()
                                                                                / 2)
                                                                / dy)));
                        });
        view.setOnMouseMoved(event ->
                pointer.setText(
                        context.text(
                                "arenas.spritePivotPointer",
                                clamp((int) (event.getX() / zoom.getValue()), width),
                                clamp((int) (event.getY() / zoom.getValue()), height))));
        view.setOnMouseExited(
                event -> pointer.setText(context.text("arenas.spritePivotPointerNone")));
        view.setOnMousePressed(event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            selected[0] = pixel(event.getX(), event.getY(), zoom.getValue(), width, height);
            update.run();
            event.consume();
        });
        view.setOnMouseDragged(event -> {
            if (!event.isPrimaryButtonDown()) return;
            selected[0] = pixel(event.getX(), event.getY(), zoom.getValue(), width, height);
            update.run();
            event.consume();
        });
        zoom.valueProperty().addListener((o, before, after) -> update.run());

        var frame = new GridPane();
        frame.setHgap(4);
        frame.setVgap(4);
        var centerColumn = new ColumnConstraints();
        centerColumn.setHgrow(Priority.ALWAYS);
        frame.getColumnConstraints()
                .addAll(new ColumnConstraints(32), centerColumn, new ColumnConstraints(32));
        var centerRow = new RowConstraints();
        centerRow.setVgrow(Priority.ALWAYS);
        frame.getRowConstraints().addAll(new RowConstraints(32), centerRow, new RowConstraints(32));
        frame.add(scroll, 0, 1, 3, 1);
        GridPane.setHgrow(scroll, Priority.ALWAYS);
        GridPane.setVgrow(scroll, Priority.ALWAYS);
        addPreset(frame, context, "topLeft", 0, 0, 0, 0, 0, selected, update, centerSelection);
        addPreset(
                frame,
                context,
                "topRight",
                width - 1,
                0,
                2,
                0,
                90,
                selected,
                update,
                centerSelection);
        addPreset(
                frame,
                context,
                "bottomLeft",
                0,
                height - 1,
                0,
                2,
                270,
                selected,
                update,
                centerSelection);
        addPreset(
                frame,
                context,
                "bottomRight",
                width - 1,
                height - 1,
                2,
                2,
                180,
                selected,
                update,
                centerSelection);
        var status = new HBox(18, position, pointer);
        status.getStyleClass().add("code-document-status");
        var box = new BorderPane(frame);
        box.setTop(zoomBar);
        box.setBottom(status);
        BorderPane.setMargin(frame, new Insets(8, 0, 0, 0));
        BorderPane.setMargin(status, new Insets(8, 0, 0, 0));
        box.setPadding(new Insets(12));
        dialog.getDialogPane().setContent(box);
        dialog.setResultConverter(button -> button == ButtonType.OK ? selected[0] : null);
        var screen =
                Screen.getScreensForRectangle(
                                owner.getX(),
                                owner.getY(),
                                Math.max(owner.getWidth(), 1),
                                Math.max(owner.getHeight(), 1))
                        .stream()
                        .findFirst()
                        .orElse(Screen.getPrimary())
                        .getVisualBounds();
        dialog.setOnShown(event -> {
            var window = dialog.getDialogPane().getScene().getWindow();
            window.setWidth(Math.min(840, screen.getWidth()));
            window.setHeight(Math.min(620, screen.getHeight()));
            Platform.runLater(() ->
                    Platform.runLater(() -> {
                        double availableWidth =
                                Math.max(
                                        1,
                                        scroll.getViewportBounds().getWidth() - 2 * MARKER_MARGIN);
                        double availableHeight =
                                Math.max(
                                        1,
                                        scroll.getViewportBounds().getHeight() - 2 * MARKER_MARGIN);
                        double fit = Math.min(availableWidth / width, availableHeight / height);
                        zoom.setValue(
                                Math.max(
                                        zoom.getMin(),
                                        Math.min(zoom.getMax(), Math.floor(fit * 4) / 4)));
                        centerSelection.run();
                    }));
        });
        update.run();
        try {
            return dialog.showAndWait();
        } finally {
            context.close();
        }
    }

    private static WritableImage checkerPattern() {
        var image = new WritableImage(16, 16);
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++)
                image.getPixelWriter()
                        .setArgb(x, y, ((x / 8 + y / 8) % 2 == 0) ? 0xffc7c7c7 : 0xff858585);
        return image;
    }

    private static Pixel pixel(double x, double y, double scale, int width, int height) {
        return new Pixel(
                clamp((int) Math.floor(x / scale), width),
                clamp((int) Math.floor(y / scale), height));
    }

    private static int clamp(int value, int size) {
        return Math.min(size - 1, Math.max(0, value));
    }

    private static Line line(Color color, double width) {
        var line = new Line();
        line.setStroke(color);
        line.setStrokeWidth(width);
        return line;
    }

    private static void addPreset(
            GridPane pane,
            AppearanceContext context,
            String corner,
            int x,
            int y,
            int column,
            int row,
            int rotation,
            Pixel[] selected,
            Runnable update,
            Runnable centerSelection) {
        var icon = new SVGPath();
        icon.setContent("M 3 12 L 3 3 L 12 3 M 3 3 L 7 7");
        icon.getStyleClass().add("sprite-pivot-corner-icon");
        icon.setRotate(rotation);
        var button = new Button("", icon);
        button.setId("sprite-pivot-" + corner);
        button.getStyleClass().add("sprite-pivot-corner");
        button.setMinSize(32, 32);
        button.setPrefSize(32, 32);
        button.setMaxSize(32, 32);
        var hint = new Tooltip();
        hint.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s -> context.text("arenas.spritePivot." + corner)));
        button.setTooltip(hint);
        button.accessibleTextProperty().bind(hint.textProperty());
        button.setOnAction(event -> {
            selected[0] = new Pixel(x, y);
            update.run();
            centerSelection.run();
        });
        pane.add(button, column, row);
    }
}
