package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Identity of documentation attached to a confirmed declaration. */
public record FrontendDocumentationResource(
        Path sourcePath, String moduleProject, List<String> modulePath, String key) {
    public FrontendDocumentationResource {
        Objects.requireNonNull(sourcePath);
        Objects.requireNonNull(moduleProject);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(key);
    }
}
