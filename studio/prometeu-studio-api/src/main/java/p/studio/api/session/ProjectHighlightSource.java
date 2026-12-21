package p.studio.api.session;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.SourceRevision;

/** Immutable text and module coordinates consumed by structural highlighting. */
public record ProjectHighlightSource(
        Path path,
        String text,
        String origin,
        String name,
        String languageId,
        boolean readOnly,
        String moduleProject,
        List<String> modulePath,
        ProjectHighlightSourceRole role,
        Optional<String> sourceId,
        Optional<ProjectSourceReader.Request> request,
        Optional<SourceRevision> revision,
        Optional<ProjectHighlightFileVersion> fileVersion,
        Optional<ProjectDocuments.Document> openDocument) {
    public ProjectHighlightSource(
            Path path,
            String text,
            String origin,
            String name,
            String languageId,
            boolean readOnly,
            String moduleProject,
            List<String> modulePath,
            ProjectHighlightSourceRole role,
            Optional<String> sourceId,
            Optional<ProjectSourceReader.Request> request,
            Optional<SourceRevision> revision) {
        this(
                path,
                text,
                origin,
                name,
                languageId,
                readOnly,
                moduleProject,
                modulePath,
                role,
                sourceId,
                request,
                revision,
                revision.map(r -> new ProjectHighlightFileVersion(r.identity(), r.revision())),
                Optional.empty());
    }

    public ProjectHighlightSource(
            Path path,
            String text,
            String origin,
            String name,
            String languageId,
            boolean readOnly,
            String moduleProject,
            List<String> modulePath,
            ProjectHighlightSourceRole role) {
        this(
                path,
                text,
                origin,
                name,
                languageId,
                readOnly,
                moduleProject,
                modulePath,
                role,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }

    public ProjectHighlightSource {
        path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(name);
        Objects.requireNonNull(languageId);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(role);
        Objects.requireNonNull(sourceId);
        Objects.requireNonNull(request);
        Objects.requireNonNull(revision);
        Objects.requireNonNull(fileVersion);
        Objects.requireNonNull(openDocument);
    }
}
