package p.studio.language.api;

import java.util.Objects;

public record DeclarationSnapshot(
        HighlightSnapshot sources, int offsetUtf16, boolean contextComplete) {
    public DeclarationSnapshot {
        Objects.requireNonNull(sources);
        if (offsetUtf16 < 0 || offsetUtf16 > sources.document().text().length())
            throw new IllegalArgumentException("offset outside document");
    }
}
