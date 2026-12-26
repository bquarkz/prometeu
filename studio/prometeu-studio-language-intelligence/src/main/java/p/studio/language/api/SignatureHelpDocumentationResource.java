package p.studio.language.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** A documentation reference tied to the source of a confirmed signature. */
public record SignatureHelpDocumentationResource(
        Path sourcePath, String moduleProject, List<String> modulePath, String key) {
    public SignatureHelpDocumentationResource {
        Objects.requireNonNull(sourcePath);
        Objects.requireNonNull(moduleProject);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(key);
    }
}
