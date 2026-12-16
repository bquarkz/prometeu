package p.studio.compiler.pbs.semantics;

import p.studio.compiler.source.Span;

import java.util.List;
import java.util.Objects;

public record PbsEditorialDocumentSymbol(
        String name,
        PbsEditorialSymbolKind kind,
        String detail,
        Span span,
        List<PbsEditorialDocumentSymbol> children) {

    public PbsEditorialDocumentSymbol {
        name = Objects.requireNonNull(name, "name").trim();
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail;
        span = Objects.requireNonNull(span, "span");
        children = children == null ? List.of() : List.copyOf(children);
    }
}
