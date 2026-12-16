package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendDocumentRequest(
        Path projectRoot,
        Path documentPath,
        String documentText) {

    public FrontendDocumentRequest {
        projectRoot = normalizePath(projectRoot, "projectRoot");
        documentPath = normalizePath(documentPath, "documentPath");
        documentText = documentText == null ? "" : documentText;
    }

    private static Path normalizePath(
            final Path path,
            final String field) {
        return Objects.requireNonNull(path, field).toAbsolutePath().normalize();
    }
}
