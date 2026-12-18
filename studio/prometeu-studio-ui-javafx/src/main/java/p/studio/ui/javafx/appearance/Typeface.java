package p.studio.ui.javafx.appearance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Stable font identifier; built-in names remain compatible with existing preferences. */
public final class Typeface {
    public static final Typeface DEPARTURE =
            new Typeface(
                    "DEPARTURE",
                    "Departure Mono",
                    "/p/studio/ui/javafx/fonts/DepartureMono-1.500.otf");
    public static final Typeface ROBOTO =
            new Typeface(
                    "ROBOTO", "Roboto Mono", "/p/studio/ui/javafx/fonts/RobotoMono-Regular.otf");
    public static final Typeface COZETTE =
            new Typeface("COZETTE", "CozetteVector", "/p/studio/ui/javafx/fonts/CozetteVector.ttf");
    private static final List<Typeface> BUILTINS = List.of(DEPARTURE, ROBOTO, COZETTE);
    private static volatile List<Typeface> installed = List.of();
    private final String id, family, resource;

    private Typeface(String id, String family, String resource) {
        this.id = id;
        this.family = family;
        this.resource = resource;
    }

    public String name() {
        return id;
    }

    public String family() {
        return family;
    }

    public String resource() {
        return resource;
    }

    public static Typeface[] values() {
        var all = new ArrayList<>(BUILTINS);
        all.addAll(installed);
        return all.toArray(Typeface[]::new);
    }

    public static Typeface valueOf(String id) {
        for (var face : values()) if (face.id.equals(id)) return face;
        if (id.startsWith("installed:"))
            return new Typeface(id, id + " (unavailable)", DEPARTURE.resource);
        throw new IllegalArgumentException("Unknown typeface: " + id);
    }

    static void setInstalled(List<Typeface> faces) {
        installed = List.copyOf(faces);
    }

    static Typeface installed(String id, String family, String resource) {
        return new Typeface("installed:" + id, family, resource);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Typeface face && id.equals(face.id);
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
