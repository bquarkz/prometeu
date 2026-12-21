package p.studio.compiler.services;

import java.util.Objects;

/** Half-open UTF-16 offsets into the analyzed document. */
public record FrontendHighlightSpan(int startUtf16, int endUtf16, String kind) {
    public FrontendHighlightSpan {
        if (startUtf16 < 0 || endUtf16 <= startUtf16)
            throw new IllegalArgumentException("Invalid highlight span");
        Objects.requireNonNull(kind);
    }
}
