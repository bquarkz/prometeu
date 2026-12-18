package p.studio.ui.javafx.components;

import javafx.beans.binding.Bindings;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Tooltip;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;

/** Shared icon control for editor, hierarchy and workspace commands. */
public final class StudioIconButton {
    private StudioIconButton() {}

    public static void visual(ButtonBase button, CodeIcon icon, AppearanceContext appearance) {
        if (!button.getStyleClass().contains("code-icon-button"))
            button.getStyleClass().add("code-icon-button");
        button.setGraphic(icon.graphic(appearance));
    }

    public static void configure(
            ButtonBase button, CodeIcon icon, AppearanceContext appearance, String labelKey) {
        visual(button, icon, appearance);
        var label =
                Bindings.createStringBinding(
                        () -> appearance.text(labelKey), appearance.settingsProperty());
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(label);
        button.setTooltip(tooltip);
        button.accessibleTextProperty().bind(label);
        button.accessibleHelpProperty().bind(label);
    }
}
