package p.studio.ui.javafx.appearance;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import p.studio.api.appearance.AppearanceLibrary;

/** Stable theme identifier; installed themes inherit the matching built-in base. */
public final class Theme {
    public static final Theme DARK = new Theme("DARK", "theme.dark", null, true);
    public static final Theme LIGHT = new Theme("LIGHT", "theme.light", null, false);
    private static volatile List<Theme> installed = List.of();
    private final String id, label, customStylesheet;
    private final boolean dark;

    private Theme(String id, String label, String stylesheet, boolean dark) {
        this.id = id;
        this.label = label;
        this.customStylesheet = stylesheet;
        this.dark = dark;
    }

    public String name() {
        return id;
    }

    public String labelKey() {
        return label;
    }

    public boolean dark() {
        return dark;
    }

    public boolean isInstalled() {
        return id.startsWith("installed:");
    }

    public String stylesheet() {
        return customStylesheet == null ? baseStylesheet() : customStylesheet;
    }

    public String baseStylesheet() {
        return "/p/studio/ui/javafx/styles/" + (dark ? "dark" : "light") + ".css";
    }

    public static Theme[] values() {
        var all = new ArrayList<>(List.of(DARK, LIGHT));
        all.addAll(installed);
        return all.toArray(Theme[]::new);
    }

    public static Theme valueOf(String id) {
        for (var theme : values()) if (theme.id.equals(id)) return theme;
        if (id.startsWith("installed:")) return new Theme(id, id + " (unavailable)", null, true);
        throw new IllegalArgumentException("Unknown theme: " + id);
    }

    public static void loadInstalled(AppearanceLibrary library, Consumer<String> diagnostics) {
        try {
            var found = new ArrayList<Theme>();
            for (var item : library.installed(AppearanceLibrary.Kind.THEME)) {
                found.add(
                        new Theme(
                                "installed:" + item.id(),
                                item.name(),
                                item.themeUri(),
                                item.tone().equals("dark")));
            }
            installed = List.copyOf(found);
        } catch (IOException ex) {
            diagnostics.accept("Cannot read installed themes");
            installed = List.of();
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Theme theme && id.equals(theme.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return id;
    }
}
