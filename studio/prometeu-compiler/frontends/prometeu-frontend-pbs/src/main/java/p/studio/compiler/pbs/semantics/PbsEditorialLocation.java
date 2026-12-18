package p.studio.compiler.pbs.semantics;

import java.util.Objects;
import p.studio.compiler.source.Span;

public record PbsEditorialLocation(Span span) {
    public PbsEditorialLocation {
        Objects.requireNonNull(span, "span");
    }
}
