package p.studio.compiler.services;

import java.util.Objects;
import p.studio.compiler.source.Span;

public record PbsInlineHintSurface(Span anchorSpan, String label, String category) {

    public PbsInlineHintSurface {
        anchorSpan = Objects.requireNonNull(anchorSpan, "anchorSpan");
        label = Objects.requireNonNull(label, "label").trim();
        category = Objects.requireNonNull(category, "category").trim();
        if (label.isBlank()) {
            throw new IllegalArgumentException("label cannot be blank");
        }
        if (category.isBlank()) {
            throw new IllegalArgumentException("category cannot be blank");
        }
    }
}
