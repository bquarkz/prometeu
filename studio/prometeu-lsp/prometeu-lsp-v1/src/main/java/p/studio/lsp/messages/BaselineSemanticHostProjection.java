package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineSemanticHostProjection(
        String hostId,
        List<BaselineSemanticHostProjectionEntry> tokenProjections) {

    public BaselineSemanticHostProjection {
        hostId = requireText(hostId, "hostId");
        tokenProjections = List.copyOf(Objects.requireNonNull(tokenProjections, "tokenProjections"));
        if (tokenProjections.isEmpty()) {
            throw new IllegalArgumentException("tokenProjections must not be empty");
        }
    }

    private static String requireText(
            final String value,
            final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
