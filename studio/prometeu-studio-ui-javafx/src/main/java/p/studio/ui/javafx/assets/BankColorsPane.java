package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.Set;
import javafx.geometry.Insets;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.PaletteSwatch;

/** Fixed-height, RGB-ordered view of the distinct source colors in the atlas. */
final class BankColorsPane extends VBox {
    private static final int COLUMNS = 16, STEP = 23;
    private final Label title = new Label(), count = new Label();
    private final Canvas canvas = new Canvas(COLUMNS * STEP, 1);
    private List<Integer> sorted = List.of();

    BankColorsPane(AppearanceContext context) {
        super(8);
        setId("bank-colors-pane");
        setPadding(new Insets(10));
        setMinHeight(168);
        setPrefHeight(168);
        setMaxHeight(168);
        title.setId("bank-colors-title");
        title.getStyleClass().add("studio-title");
        count.setId("bank-colors-count");
        context.observe(() -> title.setText(context.text("banks.bankPalette")));
        var scroll = new ScrollPane(canvas);
        scroll.setId("bank-colors-scroll");
        scroll.setFitToWidth(false);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        scroll.viewportBoundsProperty()
                .addListener((o, old, bounds) -> {
                    if (bounds.getWidth() > 0) {
                        canvas.setWidth(bounds.getWidth());
                        draw();
                    }
                });
        VBox.setVgrow(scroll, javafx.scene.layout.Priority.ALWAYS);
        canvas.setId("bank-colors-grid");
        getChildren().addAll(new HBox(10, title, count), scroll);
        show(Set.of());
    }

    void show(Set<Integer> colors) {
        sorted =
                colors.stream()
                        .sorted((a, b) ->
                                Integer.compareUnsigned(
                                        Integer.rotateLeft(a, 8), Integer.rotateLeft(b, 8)))
                        .toList();
        count.setText(Integer.toString(sorted.size()));
        draw();
    }

    private void draw() {
        double columnWidth = canvas.getWidth() / COLUMNS;
        double size = Math.max(1, columnWidth - 3);
        double rowHeight = PaletteSwatch.heightFor(size) + 3;
        int rows = (sorted.size() + COLUMNS - 1) / COLUMNS;
        canvas.setHeight(Math.max(1, rows * rowHeight));
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        for (int i = 0; i < sorted.size(); i++)
            PaletteSwatch.draw(
                    g,
                    PaletteSwatch.argb(sorted.get(i)),
                    (i % COLUMNS) * columnWidth,
                    (i / COLUMNS) * rowHeight,
                    size);
    }
}
