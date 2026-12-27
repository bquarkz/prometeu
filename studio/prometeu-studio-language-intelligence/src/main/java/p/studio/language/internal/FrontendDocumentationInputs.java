package p.studio.language.internal;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import p.studio.compiler.services.FrontendDocumentationContext;
import p.studio.language.api.SignatureHelpDocumentationContext;

final class FrontendDocumentationInputs {
    private FrontendDocumentationInputs() {}

    static FrontendDocumentationContext from(SignatureHelpDocumentationContext context) {
        var project = context.project();
        return new FrontendDocumentationContext() {
            public Path projectRoot() {
                return project.map(p -> p.projectRoot()).orElse(null);
            }

            public Set<Path> files() {
                return project.map(p -> p.files()).orElse(Set.of());
            }

            public Set<Path> symbolicLinks() {
                return project.map(p -> p.symbolicLinks()).orElse(Set.of());
            }

            public byte[] read(Path path) throws IOException {
                if (project.isEmpty()) throw new IOException("Project resources unavailable");
                return project.orElseThrow().read(path);
            }

            public List<InstalledResource> installed() {
                return context.installed().stream()
                        .map(r ->
                                new InstalledResource(
                                        r.moduleProject(), r.modulePath(), r.name(), r.text()))
                        .toList();
            }

            @Override
            public Optional<SourceScope> sourceScope(Path sourcePath) {
                return Optional.ofNullable(context.sourceScopes().get(sourcePath))
                        .map(scope -> SourceScope.valueOf(scope.name()));
            }

            @Override
            public Optional<Path> dependencyRoot(Path sourcePath) {
                return Optional.ofNullable(context.dependencyRoots().get(sourcePath));
            }

            public List<PublishedIndex> published() {
                return context.published().stream()
                        .map(r -> new PublishedIndex(r.root(), r.text()))
                        .toList();
            }
        };
    }
}
