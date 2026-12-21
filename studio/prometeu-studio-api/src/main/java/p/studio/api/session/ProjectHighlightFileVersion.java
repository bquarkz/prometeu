package p.studio.api.session;

import java.util.Objects;
import java.util.UUID;

/** Identity and revision of one VFS entry, not the revision of its containing catalogue. */
public record ProjectHighlightFileVersion(UUID identity, long revision) {
    public ProjectHighlightFileVersion {
        Objects.requireNonNull(identity);
    }
}
