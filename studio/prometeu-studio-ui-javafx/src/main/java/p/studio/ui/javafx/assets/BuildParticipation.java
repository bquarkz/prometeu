package p.studio.ui.javafx.assets;

import javafx.css.PseudoClass;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Labeled;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class BuildParticipation {
    private static final PseudoClass INCLUDED = PseudoClass.getPseudoClass("included");
    private static final PseudoClass EXCLUDED = PseudoClass.getPseudoClass("excluded");

    private BuildParticipation() {}

    static void show(Labeled control, AppearanceContext context, boolean included) {
        control.setText(
                context.text(included ? "banks.build.shortIncluded" : "banks.build.shortExcluded"));
        style(control, included);
    }

    static void style(Labeled control, boolean included) {
        if (!control.getStyleClass().contains("build-participation"))
            control.getStyleClass().add("build-participation");
        control.pseudoClassStateChanged(INCLUDED, included);
        control.pseudoClassStateChanged(EXCLUDED, !included);
    }

    static void follow(CheckBox control) {
        style(control, control.isSelected());
        control.selectedProperty().addListener((o, old, selected) -> style(control, selected));
    }
}
