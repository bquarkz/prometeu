package p.studio.document.api;

import java.io.IOException;
import java.util.function.Consumer;

public interface TextDocument extends AutoCloseable {
    DocumentSnapshot snapshot();

    /** Destination whose publication must be reconciled before another copy. */
    default java.util.Optional<java.nio.file.Path> pendingCopyDestination() {
        return java.util.Optional.empty();
    }

    /** Whether a pending relocation temporarily blocks edits. */
    default boolean editingBlocked() {
        return false;
    }

    boolean replace(long expectedRevision, String text) throws IOException;

    SaveResult save(long expectedRevision, boolean allowConversion) throws IOException;

    SaveResult saveCopy(long expectedRevision, DocumentKey destination, boolean allowConversion)
            throws IOException;

    SaveResult reconcilePublication() throws IOException;

    boolean resolve(long expectedRevision, ConflictResolution resolution) throws IOException;

    void discard() throws IOException;

    default DocumentChangeObservation observeChangesWithSnapshot(
            Consumer<DocumentChange> listener) {
        return DocumentChanges.observe(this, listener);
    }

    DocumentObservation observeWithSnapshot(Consumer<DocumentSnapshot> listener);

    DocumentSubscription observe(Consumer<DocumentSnapshot> listener);

    @Override
    void close();
}
