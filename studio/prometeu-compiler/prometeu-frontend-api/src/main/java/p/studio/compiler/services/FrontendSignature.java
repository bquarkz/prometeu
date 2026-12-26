package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record FrontendSignature(
        String label,
        List<String> parameterLabels,
        String documentation,
        Optional<FrontendDocumentationResource> resource,
        FrontendSignatureCompatibility compatibility) {
    public FrontendSignature(
            String label,
            List<String> parameterLabels,
            String documentation,
            Optional<FrontendDocumentationResource> resource) {
        this(
                label,
                parameterLabels,
                documentation,
                resource,
                FrontendSignatureCompatibility.UNKNOWN);
    }

    public FrontendSignature(String label, List<String> parameterLabels, String documentation) {
        this(label, parameterLabels, documentation, Optional.empty());
    }

    public FrontendSignature {
        Objects.requireNonNull(resource);
        Objects.requireNonNull(compatibility);
        label = requireText(label, "label");
        parameterLabels =
                parameterLabels == null
                        ? List.of()
                        : parameterLabels.stream()
                                .map(parameterLabel ->
                                        requireText(parameterLabel, "parameterLabel"))
                                .toList();
        documentation = documentation == null ? "" : documentation.trim();
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
