package p.studio.document.impl;

import java.util.*;
import p.studio.document.api.*;
import p.vfs.api.*;

final class MemoryDrafts implements DraftStore {
    final Map<DocumentKey, Draft> drafts = new HashMap<>();

    public Optional<Draft> load(DocumentKey key) {
        return Optional.ofNullable(drafts.get(key));
    }

    public void save(DocumentKey key, Draft draft) {
        drafts.put(key, draft);
    }

    public void remove(DocumentKey key) {
        drafts.remove(key);
    }
}
