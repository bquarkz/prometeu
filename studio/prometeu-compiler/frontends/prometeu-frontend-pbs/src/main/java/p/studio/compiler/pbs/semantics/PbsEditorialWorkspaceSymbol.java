package p.studio.compiler.pbs.semantics;

import p.studio.compiler.source.Span;

import java.util.Objects;

public record PbsEditorialWorkspaceSymbol(
        String name,
        PbsEditorialSymbolKind kind,
        String detail,
        String containerName,
        Span span) {

    public PbsEditorialWorkspaceSymbol {
        name = Objects.requireNonNull(name, "name").trim();
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail;
        containerName = containerName == null ? "" : containerName.trim();
        span = Objects.requireNonNull(span, "span");
    }
}
