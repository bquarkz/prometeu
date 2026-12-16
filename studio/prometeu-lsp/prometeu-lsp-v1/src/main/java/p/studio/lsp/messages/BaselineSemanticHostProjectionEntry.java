package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineSemanticHostProjectionEntry(
        String semanticKey,
        String hostTokenType,
        List<String> hostTokenModifiers,
        String fallbackTokenType,
        List<String> fallbackTokenModifiers) {

    public BaselineSemanticHostProjectionEntry {
        semanticKey = requireText(semanticKey, "semanticKey");
        hostTokenType = requireText(hostTokenType, "hostTokenType");
        hostTokenModifiers = normalizeList(hostTokenModifiers, "hostTokenModifiers");
        fallbackTokenType = requireText(fallbackTokenType, "fallbackTokenType");
        fallbackTokenModifiers = normalizeList(fallbackTokenModifiers, "fallbackTokenModifiers");
    }

    private static List<String> normalizeList(
            final List<String> values,
            final String field) {
        return List.copyOf(Objects.requireNonNull(values, field).stream()
                .map(value -> requireText(value, field + " entry"))
                .toList());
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
