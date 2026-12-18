package p.studio.ui.javafx.arenas;

import java.util.Locale;
import javafx.beans.binding.Bindings;
import javafx.scene.layout.Region;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Arena glyphs use their built-in artwork unless the selected icon set supplies an override. */
final class ArenaIcon {
    private ArenaIcon() {}

    static Region of(String kind, AppearanceContext context) {
        var icon = new Region();
        icon.setMouseTransparent(true);
        icon.getStyleClass().addAll("arena-icon", "arena-icon-" + kind);
        icon.styleProperty()
                .bind(
                        Bindings.createStringBinding(
                                () -> {
                                    String active =
                                            icon.getStyleClass().stream()
                                                    .filter(name -> name.startsWith("arena-icon-"))
                                                    .findFirst()
                                                    .orElse("arena-icon-" + kind)
                                                    .substring("arena-icon-".length());
                                    String semantic =
                                            "ARENA_"
                                                    + active.replaceAll(
                                                                    "([a-z0-9])([A-Z])", "$1_$2")
                                                            .toUpperCase(Locale.ROOT);
                                    String path = context.settings().iconSet().path(semantic);
                                    return path == null
                                            ? ""
                                            : "-fx-shape: \""
                                                    + path.replaceAll("\\s+", " ")
                                                    + "\";";
                                },
                                context.settingsProperty(),
                                icon.getStyleClass()));
        return icon;
    }
}
