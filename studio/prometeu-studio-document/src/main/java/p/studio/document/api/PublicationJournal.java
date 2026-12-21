package p.studio.document.api;

import java.io.IOException;

/** Persists publication evidence before a publisher performs the irreversible step. */
@FunctionalInterface
public interface PublicationJournal {
    void record(byte[] receipt) throws IOException;
}
