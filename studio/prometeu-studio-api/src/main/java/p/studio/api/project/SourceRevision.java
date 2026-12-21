package p.studio.api.project;

import java.util.Objects;
import java.util.UUID;

/** Identity and revision of an installed source as observed by its session. */
public record SourceRevision(UUID identity, long revision) {
    public SourceRevision {
        Objects.requireNonNull(identity);
    }
}
