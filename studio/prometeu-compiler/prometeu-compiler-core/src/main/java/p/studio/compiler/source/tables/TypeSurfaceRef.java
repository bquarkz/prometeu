package p.studio.compiler.source.tables;

import java.util.Objects;

public record TypeSurfaceRef(
        String surface) {
    public TypeSurfaceRef {
        surface = Objects.requireNonNull(surface, "surface");
        if (surface.isBlank()) {
            throw new IllegalArgumentException("surface must not be blank");
        }
    }
}
