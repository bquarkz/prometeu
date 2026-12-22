package p.studio.language.api;

import java.nio.file.Path;
import java.util.Objects;

public record ReferenceLocation(Path sourceKey, int startUtf16, int endUtf16) {
    public ReferenceLocation {
        sourceKey = Objects.requireNonNull(sourceKey).toAbsolutePath().normalize();
        if (startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("invalid range");
    }
}
