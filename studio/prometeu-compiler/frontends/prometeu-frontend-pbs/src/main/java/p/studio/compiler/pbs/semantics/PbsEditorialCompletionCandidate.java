package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;

public record PbsEditorialCompletionCandidate(
        String label,
        PbsEditorialSymbolKind kind,
        String detail,
        String origin,
        String documentation,
        Boolean requiresArguments,
        List<PbsEditorialSignature> signatures) {
    public PbsEditorialCompletionCandidate(
            String label,
            PbsEditorialSymbolKind kind,
            String detail,
            String origin,
            String documentation,
            Boolean requiresArguments) {
        this(label, kind, detail, origin, documentation, requiresArguments, List.of());
    }

    public PbsEditorialCompletionCandidate(
            String label,
            PbsEditorialSymbolKind kind,
            String detail,
            String origin,
            String documentation) {
        this(label, kind, detail, origin, documentation, null);
    }

    public PbsEditorialCompletionCandidate(
            final String label,
            final PbsEditorialSymbolKind kind,
            final String detail,
            final String origin) {
        this(label, kind, detail, origin, "", null);
    }

    public PbsEditorialCompletionCandidate {
        label = requireText(label, "label");
        kind = Objects.requireNonNull(kind, "kind");
        detail = normalize(detail);
        origin = normalize(origin);
        documentation = normalize(documentation);
        signatures = List.copyOf(signatures);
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
