package p.studio.ui.javafx.components;

import javafx.scene.control.Label;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class StudioText extends Label {
    public StudioText(AppearanceContext context, String key) {
        getStyleClass().add("studio-text");
        context.bindText(this, key);
        setWrapText(true);
    }

    public StudioText title() {
        getStyleClass().add("studio-title");
        return this;
    }
}
