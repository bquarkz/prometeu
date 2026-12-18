package p.studio.compiler.source.diagnostics;

import java.util.Objects;
import lombok.Getter;
import p.studio.compiler.source.Span;

@Getter
public class RelatedSpan {
    private final String message;
    private final Span span;
    private final String relation;
    private final String role;

    public RelatedSpan(String message, Span span) {
        this(message, span, "unspecified", "context");
    }

    public RelatedSpan(String message, Span span, String relation, String role) {
        this.message = message;
        this.span = span;
        this.relation = Objects.requireNonNull(relation);
        if (!"context".equals(role))
            throw new IllegalArgumentException("related locations are context only");
        this.role = role;
    }
}
