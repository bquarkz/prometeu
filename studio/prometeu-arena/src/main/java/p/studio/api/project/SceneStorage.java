package p.studio.api.project;

import java.io.IOException;

/** Conditional access to one Scene's current authoring contents. */
public interface SceneStorage {
    default DocumentHistory history(GameObjectDocument document) {
        return new DocumentHistory(document);
    }

    String read() throws IOException;

    /** Replace only the exact revision observed by the caller. */
    void replace(String expected, String replacement) throws IOException;

    /** Delete the document only if it still has the supplied contents. */
    default void delete(String expected) throws IOException {
        throw new UnsupportedOperationException("Scene deletion is unavailable");
    }

    /** Wait for accepted changes when coordinating with another authoring file. */
    default void flush() throws IOException {
        throw new UnsupportedOperationException("Scene publication is unavailable");
    }
}
