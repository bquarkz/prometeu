package p.studio.document.impl;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;
import p.studio.document.api.DraftStore;

/** Session-scoped incarnation tokens for transactional draft checkpoints. */
public final class TransactionalDraftStore implements DraftStore {
    private final TransactionalRecoveryStore store;
    private final Map<DocumentKey, UUID> tokens = new HashMap<>();

    public TransactionalDraftStore(TransactionalRecoveryStore store) {
        this.store = java.util.Objects.requireNonNull(store);
    }

    private UUID token(DocumentKey key) throws IOException {
        var token = tokens.get(key);
        if (token == null) {
            token = store.begin(key);
            tokens.put(key, token);
        }
        return token;
    }

    @Override
    public synchronized List<DocumentKey> list() throws IOException {
        return List.copyOf(store.list());
    }

    @Override
    public synchronized Optional<Draft> load(DocumentKey key) throws IOException {
        token(key);
        return store.load(key);
    }

    @Override
    public synchronized void save(DocumentKey key, Draft draft) throws IOException {
        store.save(key, token(key), draft);
    }

    @Override
    public synchronized void remove(DocumentKey key) throws IOException {
        var current = tokens.get(key);
        if (current == null) return;
        store.remove(key, current);
        tokens.remove(key);
    }

    public synchronized void move(DocumentKey source, DocumentKey destination) throws IOException {
        var current = tokens.get(source);
        if (current == null) throw new IOException("Draft has no active incarnation");
        var replacement = store.move(source, current, destination);
        tokens.remove(source);
        tokens.put(destination, replacement);
    }

    /** Moves an active draft and its layout reference in one conditional commit. */
    public synchronized void move(
            DocumentKey source, DocumentKey destination, long revision, byte[] layout)
            throws IOException {
        var current = tokens.get(source);
        if (current == null) throw new IOException("Draft has no active incarnation");
        var replacement = store.move(source, current, destination, revision, layout);
        tokens.remove(source);
        tokens.put(destination, replacement);
    }

    public synchronized void discard(byte[] layout, java.util.Set<DocumentKey> keys, long revision)
            throws IOException {
        var selected = new HashMap<DocumentKey, UUID>();
        for (var key : keys) {
            var token = tokens.get(key);
            if (token == null) throw new IOException("Draft has no active incarnation");
            selected.put(key, token);
        }
        store.discard(layout, selected, revision);
        keys.forEach(tokens::remove);
    }

    public synchronized UUID activeToken(DocumentKey key) {
        return tokens.get(key);
    }

    public synchronized UUID claim(DocumentKey key) throws IOException {
        return token(key);
    }

    public synchronized void forgetToken(DocumentKey key) {
        tokens.remove(key);
    }

    public synchronized void adoptMovedToken(
            DocumentKey source, DocumentKey destination, UUID token) {
        tokens.remove(source);
        tokens.put(destination, token);
    }

    public synchronized void withExclusive(p.studio.document.api.CheckpointPublication action)
            throws IOException {
        action.publish();
    }
}
