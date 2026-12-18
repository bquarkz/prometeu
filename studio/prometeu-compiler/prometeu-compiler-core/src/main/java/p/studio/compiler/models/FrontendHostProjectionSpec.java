package p.studio.compiler.models;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public record FrontendHostProjectionSpec(
        String hostId, List<FrontendHostProjectionEntrySpec> tokenProjections) {

    public FrontendHostProjectionSpec {
        hostId = requireText(hostId, "hostId");
        tokenProjections =
                List.copyOf(Objects.requireNonNull(tokenProjections, "tokenProjections"));
        if (tokenProjections.isEmpty()) {
            throw new IllegalArgumentException("tokenProjections must not be empty");
        }
        final Map<String, FrontendHostProjectionEntrySpec> bySemanticKey = new LinkedHashMap<>();
        for (final FrontendHostProjectionEntrySpec tokenProjection : tokenProjections) {
            final FrontendHostProjectionEntrySpec previous =
                    bySemanticKey.put(tokenProjection.semanticKey(), tokenProjection);
            if (previous != null) {
                throw new IllegalArgumentException(
                        "duplicate host projection for semantic key: "
                                + tokenProjection.semanticKey());
            }
        }
    }

    public Optional<FrontendHostProjectionEntrySpec> projectionFor(final String semanticKey) {
        return tokenProjections.stream()
                .filter(tokenProjection -> tokenProjection.semanticKey().equals(semanticKey))
                .findFirst();
    }

    public FrontendHostProjectionEntrySpec requireProjection(final String semanticKey) {
        return projectionFor(semanticKey)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "missing host projection for semantic key: " + semanticKey));
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
