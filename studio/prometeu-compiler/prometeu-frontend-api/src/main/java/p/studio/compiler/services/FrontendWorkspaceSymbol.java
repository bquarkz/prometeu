package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendWorkspaceSymbol(
        String name,
        FrontendSymbolKind kind,
        String detail,
        String containerName,
        Path path,
        int startOffset,
        int endOffset,
        FrontendSymbolPresentation presentation) {

    public FrontendWorkspaceSymbol(
            String name,
            FrontendSymbolKind kind,
            String detail,
            String containerName,
            Path path,
            int startOffset,
            int endOffset) {
        this(
                name,
                kind,
                detail,
                containerName,
                path,
                startOffset,
                endOffset,
                FrontendSymbolPresentation.DEFAULT);
    }

    public FrontendWorkspaceSymbol {
        Objects.requireNonNull(presentation);
        name = requireText(name, "name");
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail.trim();
        containerName = containerName == null ? "" : containerName.trim();
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
