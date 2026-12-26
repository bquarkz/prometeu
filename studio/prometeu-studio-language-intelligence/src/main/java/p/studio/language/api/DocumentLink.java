package p.studio.language.api;

import java.util.Objects;

public record DocumentLink(int startUtf16, int endUtf16, DeclarationTarget target) {
    public DocumentLink {
        if (startUtf16 < 0 || endUtf16 <= startUtf16)
            throw new IllegalArgumentException("invalid range");
        Objects.requireNonNull(target);
    }
}
