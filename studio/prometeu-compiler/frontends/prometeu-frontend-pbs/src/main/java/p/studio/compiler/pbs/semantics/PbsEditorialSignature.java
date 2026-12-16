package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;

public record PbsEditorialSignature(
        String callableName,
        String label,
        List<String> parameterLabels,
        String returnLabel) {
    public PbsEditorialSignature {
        callableName = requireText(callableName, "callableName");
        label = requireText(label, "label");
        parameterLabels = List.copyOf(Objects.requireNonNull(parameterLabels, "parameterLabels"));
        returnLabel = requireText(returnLabel, "returnLabel");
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
