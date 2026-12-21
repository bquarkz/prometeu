package p.studio.document.api;

import java.io.IOException;
import java.util.Set;

/** Atomic, durable recovery layout and discard decisions. */
public interface RecoveryLayoutJournal {
    RecoveryLayout load() throws IOException;

    /** Atomically replaces the current state if the expected revision still matches. */
    RecoveryLayout commit(long expectedRevision, byte[] layout, Set<DocumentKey> discarded)
            throws IOException;
}
