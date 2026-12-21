package p.studio.api.session;

import java.util.UUID;

/** A replacement in UTF-16 offsets, associated with a document binding and revisions. */
public record ProjectTextChange(
        UUID binding,
        long previousRevision,
        long revision,
        int offset,
        String removedText,
        String insertedText,
        boolean reset) {}
