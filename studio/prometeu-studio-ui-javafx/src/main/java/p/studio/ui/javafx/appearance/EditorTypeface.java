package p.studio.ui.javafx.appearance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Stable font identifier for source text and line numbers. */
public final class EditorTypeface {
    public static final EditorTypeface PIXEL_OPERATOR =
            new EditorTypeface(
                    "PIXEL_OPERATOR",
                    "Pixel Operator Mono",
                    "/p/studio/ui/javafx/fonts/PixelOperatorMono.ttf");
    public static final EditorTypeface COZETTE = shared(Typeface.COZETTE);
    public static final EditorTypeface DEPARTURE = shared(Typeface.DEPARTURE);
    public static final EditorTypeface ROBOTO = shared(Typeface.ROBOTO);
    public static final EditorTypeface JETBRAINS =
            new EditorTypeface(
                    "JETBRAINS",
                    "JetBrains Mono",
                    "/p/studio/ui/javafx/fonts/JetBrainsMono-Regular.ttf");
    private static final List<EditorTypeface> BUILTINS =
            List.of(PIXEL_OPERATOR, COZETTE, DEPARTURE, ROBOTO, JETBRAINS);
    private static volatile List<EditorTypeface> installed = List.of();
    private final String id, family, resource;

    private EditorTypeface(String id, String family, String resource) {
        this.id = id;
        this.family = family;
        this.resource = resource;
    }

    private static EditorTypeface shared(Typeface face) {
        return new EditorTypeface(face.name(), face.family(), face.resource());
    }

    public String name() {
        return id;
    }

    public String family() {
        return family;
    }

    String resource() {
        return resource;
    }

    public static EditorTypeface[] values() {
        var all = new ArrayList<>(BUILTINS);
        all.addAll(installed);
        return all.toArray(EditorTypeface[]::new);
    }

    public static EditorTypeface valueOf(String id) {
        for (var face : values()) if (face.id.equals(id)) return face;
        if (id.startsWith("installed:"))
            return new EditorTypeface(id, id + " (unavailable)", PIXEL_OPERATOR.resource);
        throw new IllegalArgumentException("Unknown editor typeface: " + id);
    }

    static void setInstalled(List<Typeface> faces) {
        installed = faces.stream().map(EditorTypeface::shared).toList();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EditorTypeface face && id.equals(face.id);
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
