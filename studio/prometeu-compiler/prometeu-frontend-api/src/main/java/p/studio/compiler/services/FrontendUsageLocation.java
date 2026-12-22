package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendUsageLocation(Path sourceKey, int startUtf16, int endUtf16) {
    public FrontendUsageLocation {
        sourceKey = Objects.requireNonNull(sourceKey).toAbsolutePath().normalize();
        if (startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("invalid range");
    }
}
