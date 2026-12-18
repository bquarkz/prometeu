package p.studio.ui.javafx.components;

import javafx.scene.control.Button;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class StudioButton extends Button {
    public StudioButton(AppearanceContext context, String key, boolean primary) {
        getStyleClass().add("studio-button");
        if (primary) getStyleClass().add("primary");
        context.bindText(this, key);
        PixelGeometry.apply(this);
    }
}
