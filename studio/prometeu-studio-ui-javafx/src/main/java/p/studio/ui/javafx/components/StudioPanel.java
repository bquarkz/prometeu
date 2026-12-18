package p.studio.ui.javafx.components;

import javafx.scene.Node;
import javafx.scene.layout.StackPane;

public final class StudioPanel extends StackPane {
    public StudioPanel(Node... contents) {
        super(contents);
        getStyleClass().add("studio-panel");
        PixelGeometry.apply(this);
    }
}
