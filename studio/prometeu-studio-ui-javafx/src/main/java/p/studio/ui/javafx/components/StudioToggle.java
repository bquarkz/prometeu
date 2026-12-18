package p.studio.ui.javafx.components;

import javafx.scene.control.ToggleButton;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class StudioToggle extends ToggleButton {
    public StudioToggle(AppearanceContext context, String key) {
        getStyleClass().add("studio-toggle");
        context.bindText(this, key);
        PixelGeometry.apply(this);
    }
}
