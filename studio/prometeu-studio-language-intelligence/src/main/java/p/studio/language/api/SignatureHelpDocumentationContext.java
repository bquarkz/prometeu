package p.studio.language.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Resources captured with the same revision as a documentation query. */
public record SignatureHelpDocumentationContext(
        Optional<DiagnosticProjectInputs> project,
        List<InstalledResource> installed,
        List<PublishedIndex> published,
        Map<Path, SourceScope> sourceScopes,
        Map<Path, Path> dependencyRoots) {
    public SignatureHelpDocumentationContext(
            Optional<DiagnosticProjectInputs> project,
            List<InstalledResource> installed,
            List<PublishedIndex> published,
            Map<Path, SourceScope> sourceScopes) {
        this(project, installed, published, sourceScopes, Map.of());
    }

    public SignatureHelpDocumentationContext(
            Optional<DiagnosticProjectInputs> project,
            List<InstalledResource> installed,
            List<PublishedIndex> published) {
        this(project, installed, published, Map.of());
    }

    public enum SourceScope {
        PROJECT,
        DEPENDENCIES,
        SDK
    }

    public SignatureHelpDocumentationContext {
        Objects.requireNonNull(project);
        installed = List.copyOf(installed);
        published = List.copyOf(published);
        sourceScopes = Map.copyOf(sourceScopes);
        dependencyRoots = Map.copyOf(dependencyRoots);
    }

    public record InstalledResource(
            String moduleProject, List<String> modulePath, String name, String text) {
        public InstalledResource {
            modulePath = List.copyOf(modulePath);
        }
    }

    public record PublishedIndex(Path root, String text) {}
}
