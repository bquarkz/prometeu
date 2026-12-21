package p.studio.language.api;

import java.nio.file.Path;
import java.util.Objects;

/** Path is the source key in the captured snapshot, not an instruction to open a file. */
public record DeclarationTarget(
        Path sourceKey, int startUtf16, int endUtf16, String label, DeclarationTargetKind kind) {
    public DeclarationTarget {
        sourceKey = Objects.requireNonNull(sourceKey).toAbsolutePath().normalize();
        Objects.requireNonNull(label);
        Objects.requireNonNull(kind);
        if (startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("invalid range");
    }
}
