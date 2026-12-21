package p.studio.document.api;

import java.io.IOException;
import java.util.Optional;
import p.vfs.api.VfsEntry;

/**
 * Guarded publication. Prepare has no publication side effects and yields a durable receipt. Before
 * the irreversible step the publisher must record its latest evidence through the journal; a
 * journal failure must abort publication. CONFLICT and FAILED are permitted only when publication
 * is known not to have happened; otherwise return UNCERTAIN. Reconciliation must verify identity,
 * content and durability before APPLIED, including after a process restart.
 */
public interface DocumentPublisher {
    byte[] prepare(DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes)
            throws IOException;

    Publication publish(
            DocumentKey key,
            VfsEntry expected,
            byte[] base,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException;

    Publication reconcile(DocumentKey key, byte[] receipt) throws IOException;

    /** Prepare has no publication side effects. Copy must create the destination exclusively. */
    default byte[] prepareCopy(DocumentKey source, DocumentKey destination, byte[] bytes)
            throws IOException {
        throw new IOException("Copy publication is unavailable");
    }

    default Publication copy(
            DocumentKey source,
            DocumentKey destination,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        throw new IOException("Copy publication is unavailable");
    }

    /** Returns the verified identity of a completed copy, if still available. */
    default Optional<String> verifiedCopyIdentity(
            DocumentKey source, DocumentKey destination, byte[] receipt) throws IOException {
        return Optional.empty();
    }

    /** Releases completed-copy evidence after the document has adopted it. */
    default void forgetCopy(DocumentKey source, DocumentKey destination, byte[] receipt) {}

    default Publication reconcileCopy(DocumentKey source, DocumentKey destination, byte[] receipt)
            throws IOException {
        return new Publication(PublicationStatus.UNCERTAIN);
    }
}
