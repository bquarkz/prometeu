package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import p.studio.api.localization.ModuleResources.ResourceId;

public record FrontendHover(
        String displayName,
        FrontendSymbolKind kind,
        String detail,
        String origin,
        List<FrontendSignature> signatures,
        FrontendDocumentation documentation,
        ResourceId documentationResource,
        String originalName) {

    public FrontendHover(
            String displayName,
            FrontendSymbolKind kind,
            String detail,
            String origin,
            List<FrontendSignature> signatures,
            FrontendDocumentation documentation) {
        this(displayName, kind, detail, origin, signatures, documentation, null, "");
    }

    public FrontendHover(
            String displayName,
            FrontendSymbolKind kind,
            String detail,
            String origin,
            List<FrontendSignature> signatures,
            FrontendDocumentation documentation,
            ResourceId documentationResource) {
        this(
                displayName,
                kind,
                detail,
                origin,
                signatures,
                documentation,
                documentationResource,
                "");
    }

    public FrontendHover {
        displayName = requireText(displayName, "displayName");
        kind = Objects.requireNonNull(kind, "kind");
        detail = normalize(detail);
        origin = normalize(origin);
        originalName = normalize(originalName);
        signatures = signatures == null ? List.of() : List.copyOf(signatures);
        documentation = documentation == null ? FrontendDocumentation.markdown("") : documentation;
    }

    private static String normalize(final String value) {
        return value == null ? "" : value.trim();
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
