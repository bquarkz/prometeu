package p.studio.ui.javafx.appearance;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import p.studio.api.appearance.AppearanceLibrary;

/** An independently selected set of semantic icons, with built-in fallback. */
public final class IconSet {
    public static final IconSet PIXELARTICONS =
            new IconSet("PIXELARTICONS", "Pixelarticons", Map.of());
    private static volatile List<IconSet> installed = List.of();
    private final String id, label;
    private final Map<String, String> paths;

    private IconSet(String id, String label, Map<String, String> paths) {
        this.id = id;
        this.label = label;
        this.paths = Map.copyOf(paths);
    }

    public String name() {
        return id;
    }

    public String label() {
        return label;
    }

    public String path(String semanticName) {
        return paths.get(semanticName);
    }

    public static IconSet[] values() {
        var all = new ArrayList<>(List.of(PIXELARTICONS));
        all.addAll(installed);
        return all.toArray(IconSet[]::new);
    }

    public static IconSet valueOf(String id) {
        for (var set : values()) if (set.id.equals(id)) return set;
        if (id.startsWith("installed:")) return new IconSet(id, id + " (unavailable)", Map.of());
        throw new IllegalArgumentException("Unknown icon set: " + id);
    }

    public static void loadInstalled(AppearanceLibrary library, Consumer<String> diagnostics) {
        var found = new ArrayList<IconSet>();
        try {
            for (var item : library.installed(AppearanceLibrary.Kind.ICONS)) {
                found.add(new IconSet("installed:" + item.id(), item.name(), item.iconPaths()));
            }
        } catch (IOException ex) {
            diagnostics.accept("Cannot read installed icon sets");
        }
        installed = List.copyOf(found);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IconSet set && id.equals(set.id);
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
