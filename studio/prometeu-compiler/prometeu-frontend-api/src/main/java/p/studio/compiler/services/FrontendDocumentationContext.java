package p.studio.compiler.services;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Immutable captured resources and version-checked project reads for a frontend. */
public interface FrontendDocumentationContext {
    Path projectRoot();

    Set<Path> files();

    Set<Path> symbolicLinks();

    byte[] read(Path relativePath) throws IOException;

    List<InstalledResource> installed();

    List<PublishedIndex> published();

    record InstalledResource(
            String moduleProject, List<String> modulePath, String name, String text) {
        public InstalledResource {
            modulePath = List.copyOf(modulePath);
        }
    }

    record PublishedIndex(Path root, String text) {}
}
