package p.studio.ui.javafx.components;

import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;

/** Decorative nine-cell Studio mark, rendered as vectors at the active output scale. */
public final class StudioIcon extends Region {
    public StudioIcon() {
        getStyleClass().add("studio-icon");
        setMouseTransparent(true);
        setMinSize(24, 24);
        setPrefSize(24, 24);
        setMaxSize(24, 24);
        for (int i = 0; i < 9; i++)
            if (i != 4) {
                Rectangle pixel = new Rectangle((i % 3) * 8, (i / 3) * 8, 6, 6);
                pixel.getStyleClass().add("studio-icon-pixel");
                getChildren().add(pixel);
            }
    }
}
