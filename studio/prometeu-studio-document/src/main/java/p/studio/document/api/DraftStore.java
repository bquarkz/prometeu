package p.studio.document.api;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Persists drafts independently of the session lifecycle. */
public interface DraftStore {
    default List<DocumentKey> list() throws IOException {
        throw new UnsupportedOperationException("Draft enumeration is unavailable");
    }

    Optional<Draft> load(DocumentKey key) throws IOException;

    void save(DocumentKey key, Draft draft) throws IOException;

    void remove(DocumentKey key) throws IOException;
}
