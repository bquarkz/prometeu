package p.studio.api.project;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ViewPresentation;

/** Session-owned, read-only opening of sources selected in Code. */
@FunctionalInterface
public interface ProjectSourceReader extends AutoCloseable {
    /** Observes changes to an installed member; the callback may run on a worker. */
    default AutoCloseable observeInstalled(InstalledSource source, Runnable changed) {
        return () -> {};
    }

    /** Checks whether an installed snapshot is still the latest observed version. */
    default boolean isCurrentInstalled(InstalledSource source, SourceRevision revision) {
        return false;
    }

    /** Publishes only if the installed version is still current. */
    default boolean publishCurrentInstalled(
            InstalledSource source, SourceRevision revision, Runnable publish) {
        return false;
    }

    @Override
    default void close() {}

    /** Performs blocking I/O. Call off the UI thread and propagate cancellation. */
    Result read(Request request, BooleanSupplier cancelled);

    /** Reads installed catalogue members together on a worker. */
    default java.util.Map<String, Result> readInstalledBatch(
            java.util.Collection<String> ids, BooleanSupplier cancelled) {
        var result = new java.util.LinkedHashMap<String, Result>();
        for (var id : ids) result.put(id, read(new InstalledSource(id), cancelled));
        return java.util.Map.copyOf(result);
    }

    /** Reads locally admitted solution members without resolving dependency precedence. */
    default java.util.Map<SolutionSource, Result> readProjectMembers(
            java.util.Collection<SolutionSource> members, BooleanSupplier cancelled) {
        var result = new java.util.LinkedHashMap<SolutionSource, Result>();
        for (var member : members) result.put(member, read(member, cancelled));
        return java.util.Map.copyOf(result);
    }

    /** Resolves dependency ownership for local members whose roots overlap. */
    default Optional<java.util.Set<SolutionSource>> dependencyMembership(
            java.util.Set<SolutionSource> candidates, BooleanSupplier cancelled) {
        return Optional.empty();
    }

    /** Reads the admitted compiler dependencies together on a worker. */
    default DependencySources readDependencies(BooleanSupplier cancelled) {
        return new DependencySources(false, java.util.Map.of());
    }

    record DependencySource(
            Snapshot snapshot,
            Optional<ProjectGroupCoordinates> coordinates,
            Optional<ProjectSolution.SourceRole> role,
            Optional<java.nio.file.Path> root) {
        public DependencySource(
                Snapshot snapshot,
                Optional<ProjectGroupCoordinates> coordinates,
                Optional<ProjectSolution.SourceRole> role) {
            this(snapshot, coordinates, role, Optional.empty());
        }
    }

    record DependencySources(
            boolean complete, java.util.Map<SolutionSource, DependencySource> sources) {
        public DependencySources {
            sources = java.util.Map.copyOf(sources);
        }
    }

    /** Opens text with optional presentation prepared on the same worker. */
    default Prepared readPrepared(Request request, BooleanSupplier cancelled) {
        return new Prepared(read(request, cancelled), Optional.empty());
    }

    record Prepared(Result result, Optional<ViewPresentation> initial) {
        public Prepared {
            Objects.requireNonNull(result);
            Objects.requireNonNull(initial);
            if (result instanceof Problem && initial.isPresent()) {
                throw new IllegalArgumentException(
                        "Only a source snapshot can have initial presentation");
            }
        }
    }

    sealed interface Request permits FileEntry, SolutionSource, InstalledSource {}

    record FileEntry(String relativePath) implements Request {
        public FileEntry {
            Objects.requireNonNull(relativePath);
        }
    }

    /** The ID is opaque and must be matched against the project's admitted sources. */
    record SolutionSource(String sourceId) implements Request {
        public SolutionSource {
            Objects.requireNonNull(sourceId);
        }
    }

    /** The ID is opaque and must be matched against the session's installed catalogue. */
    record InstalledSource(String sourceId) implements Request {
        public InstalledSource {
            Objects.requireNonNull(sourceId);
        }
    }

    enum Origin {
        PROJECT,
        STUDIO_MANAGED,
        SDK,
        CORE
    }

    enum LineEndings {
        NONE,
        LF,
        CRLF,
        CR,
        MIXED
    }

    enum Issue {
        UNAVAILABLE,
        NOT_ADMITTED,
        UNSUPPORTED_TEXT,
        INVALID_UTF8,
        TOO_LARGE,
        CHANGED,
        READ_FAILED
    }

    /** Observations of the UTF-8 bytes before presentation can normalize their text. */
    record Format(
            boolean utf8Bom,
            LineEndings lineEndings,
            boolean finalTerminator,
            String sha256,
            int byteCount) {
        public Format {
            Objects.requireNonNull(lineEndings);
            Objects.requireNonNull(sha256);
        }
    }

    sealed interface Result permits Snapshot, Problem {}

    record Snapshot(
            String id,
            String path,
            Origin origin,
            String languageId,
            String text,
            Format format,
            Optional<SourceRevision> revision)
            implements Result {
        public Snapshot(
                String id,
                String path,
                Origin origin,
                String languageId,
                String text,
                Format format) {
            this(id, path, origin, languageId, text, format, Optional.empty());
        }

        public Snapshot {
            Objects.requireNonNull(id);
            Objects.requireNonNull(path);
            Objects.requireNonNull(origin);
            Objects.requireNonNull(languageId);
            Objects.requireNonNull(text);
            Objects.requireNonNull(format);
            Objects.requireNonNull(revision);
        }
    }

    record Problem(Issue issue) implements Result {
        public Problem {
            Objects.requireNonNull(issue);
        }
    }
}
