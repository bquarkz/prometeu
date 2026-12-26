package p.studio.language.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record SignatureHelpCandidate(
        String label,
        List<String> parameters,
        String documentation,
        Optional<SignatureHelpDocumentationResource> resource,
        SignatureHelpCompatibility compatibility) {
    public SignatureHelpCandidate(
            String label,
            List<String> parameters,
            String documentation,
            Optional<SignatureHelpDocumentationResource> resource) {
        this(label, parameters, documentation, resource, SignatureHelpCompatibility.UNKNOWN);
    }

    public SignatureHelpCandidate(String label, List<String> parameters, String documentation) {
        this(label, parameters, documentation, Optional.empty());
    }

    public SignatureHelpCandidate {
        Objects.requireNonNull(label);
        Objects.requireNonNull(resource);
        Objects.requireNonNull(compatibility);
        parameters = List.copyOf(parameters);
        documentation = Objects.requireNonNull(documentation);
    }
}
