package p.studio.document.api;

/** A UTF-16 replacement between two accepted document revisions, or a full reset. */
public record DocumentChange(
        DocumentKey key,
        long previousRevision,
        long revision,
        int offset,
        String removedText,
        String insertedText,
        boolean reset) {}
