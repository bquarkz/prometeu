package p.studio.language.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Resources captured with the same revision as a signature query. */
public record SignatureHelpDocumentationContext(
        Optional<DiagnosticProjectInputs> project,
        List<InstalledResource> installed,
        List<PublishedIndex> published) {
    public SignatureHelpDocumentationContext {
        Objects.requireNonNull(project);
        installed = List.copyOf(installed);
        published = List.copyOf(published);
    }

    public record InstalledResource(
            String moduleProject, List<String> modulePath, String name, String text) {
        public InstalledResource {
            modulePath = List.copyOf(modulePath);
        }
    }

    public record PublishedIndex(Path root, String text) {}
}
