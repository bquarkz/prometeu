package p.studio.compiler.pbs.semantics;

import p.studio.compiler.source.Span;

import java.util.Objects;

public record PbsEditorialLocation(Span span) {
    public PbsEditorialLocation {
        Objects.requireNonNull(span, "span");
    }
}
