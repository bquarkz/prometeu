package p.studio.language.api;

import java.util.Objects;

public record HighlightSpan(int startUtf16, int endUtf16, String kind) {
    public HighlightSpan {
        Objects.requireNonNull(kind);
    }
}
