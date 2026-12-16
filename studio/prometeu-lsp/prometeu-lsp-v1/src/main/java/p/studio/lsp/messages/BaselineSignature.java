package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineSignature(
        String label,
        List<String> parameters,
        String documentation) {
    public BaselineSignature {
        label = requireText(label, "label");
        parameters = List.copyOf(Objects.requireNonNull(parameters, "parameters"));
        documentation = normalize(documentation);
    }

    private static String requireText(
            final String value,
            final String field) {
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
