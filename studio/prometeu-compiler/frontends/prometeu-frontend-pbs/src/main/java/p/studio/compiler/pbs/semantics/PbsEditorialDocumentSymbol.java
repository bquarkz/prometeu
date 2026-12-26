package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;
import p.studio.compiler.source.Span;

public record PbsEditorialDocumentSymbol(
        String name,
        PbsEditorialSymbolKind kind,
        String detail,
        Span span,
        List<PbsEditorialDocumentSymbol> children,
        boolean mutable) {

    public PbsEditorialDocumentSymbol(
            String name,
            PbsEditorialSymbolKind kind,
            String detail,
            Span span,
            List<PbsEditorialDocumentSymbol> children) {
        this(name, kind, detail, span, children, false);
    }

    public PbsEditorialDocumentSymbol {
        name = Objects.requireNonNull(name, "name").trim();
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail;
        span = Objects.requireNonNull(span, "span");
        children = children == null ? List.of() : List.copyOf(children);
    }
}
