package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;
import p.studio.compiler.source.Span;

public record PbsEditorialResolvedSymbol(
        String displayName,
        PbsEditorialSymbolKind kind,
        String detail,
        String origin,
        List<PbsEditorialSignature> signatures,
        String documentation,
        String documentationCode,
        Span declarationSpan) {
    public PbsEditorialResolvedSymbol(
            String displayName,
            PbsEditorialSymbolKind kind,
            String detail,
            String origin,
            List<PbsEditorialSignature> signatures,
            String documentation) {
        this(displayName, kind, detail, origin, signatures, documentation, "", null);
    }

    public PbsEditorialResolvedSymbol {
        displayName = requireText(displayName, "displayName");
        kind = Objects.requireNonNull(kind, "kind");
        detail = normalize(detail);
        origin = normalize(origin);
        signatures = List.copyOf(Objects.requireNonNull(signatures, "signatures"));
        documentation = normalize(documentation);
        documentationCode = normalize(documentationCode);
    }

    private static String requireText(final String value, final String field) {
        final String candidate = normalize(value);
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }

    private static String normalize(final String value) {
        return value == null ? "" : value.trim();
    }
}
