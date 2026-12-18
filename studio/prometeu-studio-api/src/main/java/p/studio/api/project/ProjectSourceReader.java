package p.studio.api.project;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;

/** Session-owned, read-only opening of sources selected in Code. */
@FunctionalInterface
public interface ProjectSourceReader {
    /** Performs blocking I/O. Call off the UI thread and propagate cancellation. */
    Result read(Request request, BooleanSupplier cancelled);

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
            String id, String path, Origin origin, String languageId, String text, Format format)
            implements Result {
        public Snapshot {
            Objects.requireNonNull(id);
            Objects.requireNonNull(path);
            Objects.requireNonNull(origin);
            Objects.requireNonNull(languageId);
            Objects.requireNonNull(text);
            Objects.requireNonNull(format);
        }
    }

    record Problem(Issue issue) implements Result {
        public Problem {
            Objects.requireNonNull(issue);
        }
    }
}
