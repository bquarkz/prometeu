package p.studio.ui.javafx.arenas;

import javafx.scene.layout.Region;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class ArenaIconFixture {
    private ArenaIconFixture() {}

    public static Region search(AppearanceContext context) {
        return ArenaIcon.of("search", context);
    }
}
