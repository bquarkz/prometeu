package p.studio.document.impl;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import p.studio.document.api.*;
import p.vfs.api.VfsSubscription;

/** Owns the sole text authority for each origin and path within a session. */
public final class DefaultDocumentSession implements AutoCloseable {
    /** Returns the document's mutation stamp without acquiring its monitor. */
    public static long stateStamp(TextDocument document) {
        return ((DefaultTextDocument) document).stateStamp();
    }

    private final Map<String, DocumentOrigin> origins;
    private final DraftStore drafts;
    private final Map<DocumentKey, DefaultTextDocument> documents = new HashMap<>();
    private final Map<String, VfsSubscription> subscriptions = new HashMap<>();
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "document-reconciliation");
                thread.setDaemon(true);
                return thread;
            });
    private final Map<String, java.util.concurrent.atomic.AtomicBoolean> pending = new HashMap<>();
    private final java.util.Set<java.util.concurrent.CompletableFuture<Void>> barriers =
            new java.util.HashSet<>();
    private boolean closed;
    private boolean closing;

    public DefaultDocumentSession(Map<String, DocumentOrigin> origins, DraftStore drafts) {
        this.origins = Map.copyOf(origins);
        this.drafts = Objects.requireNonNull(drafts);
        this.origins.forEach((name, origin) -> {
            pending.put(name, new java.util.concurrent.atomic.AtomicBoolean());
            subscriptions.put(name, origin.vfs().observe(event -> signal(name)).subscription());
        });
    }

    /** Reads bytes belonging to the VFS's current observed revision, on a worker. */
    public byte[] readSource(String origin, Path path) throws IOException {
        var selected = origins.get(origin);
        if (selected == null) throw new IOException("Unknown source origin");
        return selected.vfs().read(path);
    }

    /** Returns the latest in-memory VFS publications without filesystem I/O. */
    public java.util.Map<String, p.vfs.api.VfsSnapshot> sourceSnapshots() {
        var result = new java.util.HashMap<String, p.vfs.api.VfsSnapshot>();
        origins.forEach((name, origin) -> result.put(name, origin.vfs().snapshot()));
        return java.util.Map.copyOf(result);
    }

    /** Performs a full physical scan of every source origin. */
    public void refreshSources() throws IOException {
        for (var origin : origins.values()) origin.vfs().refresh();
    }

    /** Observes source tree publications without performing filesystem I/O. */
    public AutoCloseable observeSources(
            java.util.function.BiConsumer<String, p.vfs.api.VfsEvent> changed) {
        var observations =
                origins.entrySet().stream()
                        .map(entry ->
                                entry.getValue()
                                        .vfs()
                                        .observe(event -> changed.accept(entry.getKey(), event))
                                        .subscription())
                        .toList();
        return () -> observations.forEach(VfsSubscription::close);
    }

    /** Whether a key currently has a live document authority. */
    public synchronized boolean hasOpen(DocumentKey key) {
        return documents.containsKey(key);
    }

    /** Performs I/O; call from a background thread. */
    public synchronized TextDocument open(DocumentKey key) throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        var existing = documents.get(key);
        if (existing != null) return existing;
        var origin = origins.get(key.origin());
        if (origin == null) throw new IllegalArgumentException("Unknown origin: " + key.origin());
        var doc = new DefaultTextDocument(key, origin, drafts, this::forget, this::relocate);
        documents.put(key, doc);
        signal(key.origin());
        return doc;
    }

    /** Opens for an admission, releasing a newly registered origin on cancellation or failure. */
    public synchronized TextDocument openForAdmission(
            DocumentKey key, java.util.function.BooleanSupplier cancelled) throws IOException {
        var existing = documents.get(key);
        DefaultTextDocument created = null;
        try {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            var document = open(key);
            if (existing == null) created = (DefaultTextDocument) document;
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            return document;
        } catch (IOException | RuntimeException failure) {
            if (existing == null) {
                if (created != null) created.close();
                else {
                    var origin = origins.get(key.origin());
                    if (origin != null) origin.release().accept(key.path());
                }
            }
            throw failure;
        }
    }

    /** Creates an unbound editor with a session-owned identity and no filesystem access. */
    public synchronized TextDocument newDraft(String projectOrigin) {
        if (closed || closing) throw new IllegalStateException("Session closed");
        var origin = origins.get(projectOrigin);
        if (origin == null || origin.readOnly())
            throw new IllegalArgumentException("Unknown or read-only origin: " + projectOrigin);
        var key = new DocumentKey("draft", Path.of(java.util.UUID.randomUUID().toString()));
        var document =
                new DefaultTextDocument(key, origin, drafts, this::forget, this::relocate, true);
        documents.put(key, document);
        return document;
    }

    /** Reopens an unbound draft using its stable recovery identity. Performs I/O. */
    public synchronized TextDocument openRecoveredDraft(
            DocumentKey key, String projectOrigin, long revision) throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!key.origin().equals("draft") || revision < 0)
            throw new IllegalArgumentException("Invalid draft identity");
        var existing = documents.get(key);
        if (existing != null) return existing;
        var origin = origins.get(projectOrigin);
        if (origin == null || origin.readOnly())
            throw new IllegalArgumentException("Unknown or read-only origin: " + projectOrigin);
        var recovered =
                drafts.load(key).orElseThrow(() -> new IOException("No recovery draft for " + key));
        var document =
                new DefaultTextDocument(
                        key, origin, drafts, this::forget, this::relocate, recovered, revision);
        documents.put(key, document);
        return document;
    }

    /**
     * Begins a guarded first publication. Its result remains uncertain until binding is committed.
     */
    public synchronized SaveResult publishDraft(
            TextDocument document, DocumentKey destination, long revision) throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!(document instanceof DefaultTextDocument draft)
                || documents.get(draft.key()) != draft
                || !draft.key().origin().equals("draft"))
            throw new IllegalArgumentException("Document is not an owned draft");
        var origin = origins.get(destination.origin());
        if (origin == null || origin.readOnly() || !draft.belongsTo(origin))
            throw new IllegalArgumentException("Invalid draft destination origin");
        if (documents.containsKey(destination)) return SaveResult.CONFLICT;
        return draft.publishFirst(revision, destination, false);
    }

    /** Starts an exclusive copy that will rebind an existing project editor. */
    public synchronized SaveResult publishBoundCopy(
            TextDocument document, DocumentKey destination, long revision, boolean allowConversion)
            throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!(document instanceof DefaultTextDocument owned)
                || documents.get(owned.key()) != owned
                || !owned.key().origin().equals(destination.origin())) return SaveResult.CONFLICT;
        var origin = origins.get(destination.origin());
        if (origin == null
                || origin.readOnly()
                || !owned.belongsTo(origin)
                || documents.containsKey(destination)) return SaveResult.CONFLICT;
        return owned.publishFirst(revision, destination, allowConversion);
    }

    /** Commits a verified copy and moves its live and recovery identities together. */
    public synchronized boolean bindPublishedCopy(
            TextDocument document,
            DocumentKey destination,
            long expectedRevision,
            long layoutRevision,
            byte[] layout)
            throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!(document instanceof DefaultTextDocument owned)
                || documents.get(owned.key()) != owned
                || !owned.key().origin().equals(destination.origin())
                || documents.containsKey(destination)) return false;
        var previous = owned.key();
        if (!owned.finishFirst(destination, expectedRevision, layoutRevision, layout)) return false;
        documents.remove(previous);
        documents.put(destination, owned);
        return true;
    }

    /** Reconciles an existing copy receipt without repeating publication. */
    public synchronized SaveResult reconcileBindingCopy(
            TextDocument document, DocumentKey destination) throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!(document instanceof DefaultTextDocument owned) || documents.get(owned.key()) != owned)
            throw new IllegalArgumentException("Document is not owned");
        var origin = origins.get(destination.origin());
        if (origin == null || !owned.belongsTo(origin)) return SaveResult.CONFLICT;
        return owned.reconcileBindingCopy(destination);
    }

    /** Commits a verified first publication and its layout as one recovery transition. */
    public synchronized boolean bindPublishedDraft(
            TextDocument document, DocumentKey destination, long layoutRevision, byte[] layout)
            throws IOException {
        return bindPublishedDraft(
                document, destination, document.snapshot().revision(), layoutRevision, layout);
    }

    public synchronized boolean bindPublishedDraft(
            TextDocument document,
            DocumentKey destination,
            long expectedRevision,
            long layoutRevision,
            byte[] layout)
            throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        if (!(document instanceof DefaultTextDocument draft)
                || documents.get(draft.key()) != draft
                || !draft.key().origin().equals("draft")) return false;
        var origin = origins.get(destination.origin());
        if (origin == null || !draft.belongsTo(origin) || documents.containsKey(destination))
            return false;
        var previous = draft.key();
        if (!draft.finishFirst(destination, expectedRevision, layoutRevision, layout)) return false;
        documents.remove(previous);
        documents.put(destination, draft);
        return true;
    }

    /** Opens an existing draft even when its original source cannot be read. Performs I/O. */
    public synchronized TextDocument openRecovery(DocumentKey key) throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        var existing = documents.get(key);
        if (existing != null) return existing;
        var origin = origins.get(key.origin());
        if (origin == null || origin.readOnly())
            throw new IllegalArgumentException("Unknown or read-only origin: " + key.origin());
        var draft =
                drafts.load(key).orElseThrow(() -> new IOException("No recovery draft for " + key));
        var doc = new DefaultTextDocument(key, origin, drafts, this::forget, this::relocate, draft);
        documents.put(key, doc);
        signal(key.origin());
        return doc;
    }

    private synchronized void forget(DefaultTextDocument document) {
        documents.values().removeIf(value -> value == document);
    }

    private synchronized boolean relocate(DefaultTextDocument document, Path destination) {
        var old = document.key();
        var target = new DocumentKey(old.origin(), destination);
        if (closed || documents.get(old) != document || documents.containsKey(target)) return false;
        try {
            document.relocate(target);
            documents.remove(old);
            documents.put(target, document);
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    private void signal(String origin) {
        var scheduled = pending.get(origin);
        if (scheduled == null || !scheduled.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                scheduled.set(false);
                DefaultTextDocument[] selected;
                synchronized (this) {
                    if (closed) return;
                    selected =
                            documents.entrySet().stream()
                                    .filter(e -> e.getKey().origin().equals(origin))
                                    .map(Map.Entry::getValue)
                                    .toArray(DefaultTextDocument[]::new);
                }
                for (var doc : selected) doc.reconcile();
            });
        } catch (RejectedExecutionException ignored) {
            scheduled.set(false);
        }
    }

    /** Flushes drafts and freezes exact revisions while publishing a recovery checkpoint. */
    public synchronized boolean checkpoint(
            Map<TextDocument, Long> revisions, CheckpointPublication publication)
            throws IOException {
        if (closed || closing) throw new IllegalStateException("Session closed");
        var expected = new java.util.HashMap<TextDocument, Long>(revisions);
        var selected = new java.util.ArrayList<DefaultTextDocument>();
        for (var item : revisions.entrySet()) {
            if (!(item.getKey() instanceof DefaultTextDocument document)
                    || documents.get(document.key()) != document) return false;
            selected.add(document);
        }
        for (var document : documents.values()) {
            if (expected.containsKey(document)) continue;
            var snapshot = document.snapshot();
            if (snapshot.dirty()) return false;
            expected.put(document, snapshot.revision());
            selected.add(document);
        }
        selected.sort(
                java.util.Comparator.comparing(
                        document -> document.key().origin() + "\0" + document.key().path()));
        for (var document : selected) {
            document.ensureRecoveryDraft();
            document.flushDraft();
        }
        return checkpointLocked(selected, 0, expected, publication, java.util.Set.of());
    }

    private boolean checkpointLocked(
            java.util.List<DefaultTextDocument> selected,
            int index,
            Map<TextDocument, Long> revisions,
            CheckpointPublication publication,
            java.util.Set<DefaultTextDocument> allowedRelocations)
            throws IOException {
        if (index < selected.size()) {
            synchronized (selected.get(index)) {
                return checkpointLocked(
                        selected, index + 1, revisions, publication, allowedRelocations);
            }
        }
        for (var document : selected) {
            if (!document.checkpointReady(
                    revisions.get(document), allowedRelocations.contains(document))) return false;
        }
        publication.publish();
        return true;
    }

    /** Freezes a pending relocation and other open documents while a reviewed state is adopted. */
    public synchronized boolean checkpointRelocation(
            TextDocument document, long revision, CheckpointPublication publication)
            throws IOException {
        if (closed
                || closing
                || !(document instanceof DefaultTextDocument pending)
                || documents.get(pending.key()) != pending
                || !pending.relocationPending()) return false;
        var expected = new java.util.HashMap<TextDocument, Long>();
        var selected = new java.util.ArrayList<DefaultTextDocument>();
        for (var current : documents.values()) {
            var state = current.snapshot();
            if (current != pending && state.dirty()) return false;
            expected.put(current, current == pending ? revision : state.revision());
            selected.add(current);
        }
        selected.sort(
                java.util.Comparator.comparing(
                        current -> current.key().origin() + "\0" + current.key().path()));
        for (var current : selected) current.flushDraft();
        return checkpointLocked(selected, 0, expected, publication, java.util.Set.of(pending));
    }

    /** Freezes all open documents while a set of pending resource adoptions is retried. */
    public synchronized boolean checkpointRelocations(
            Map<TextDocument, Long> revisions, CheckpointPublication publication)
            throws IOException {
        if (closed || closing) return false;
        var expected = new java.util.HashMap<TextDocument, Long>();
        var selected = new java.util.ArrayList<DefaultTextDocument>();
        var allowed = new java.util.HashSet<DefaultTextDocument>();
        for (var item : revisions.entrySet()) {
            if (!(item.getKey() instanceof DefaultTextDocument document)
                    || documents.get(document.key()) != document
                    || !document.relocationPending()) return false;
            allowed.add(document);
        }
        for (var current : documents.values()) {
            expected.put(current, revisions.getOrDefault(current, current.snapshot().revision()));
            selected.add(current);
        }
        selected.sort(
                java.util.Comparator.comparing(
                        current -> current.key().origin() + "\0" + current.key().path()));
        for (var current : selected) current.flushDraft();
        return checkpointLocked(selected, 0, expected, publication, allowed);
    }

    public synchronized void withRecoveryLock(CheckpointPublication publication)
            throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        transactional.withExclusive(publication);
    }

    public synchronized java.util.UUID claimRecoveryToken(DocumentKey key) throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        return transactional.claim(key);
    }

    public synchronized java.util.UUID recoveryToken(DocumentKey key) throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        return transactional.activeToken(key);
    }

    public synchronized void adoptRecoveryToken(
            DocumentKey source, DocumentKey destination, java.util.UUID token) throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        transactional.adoptMovedToken(source, destination, token);
    }

    public synchronized void forgetRecoveryToken(DocumentKey key) throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        transactional.forgetToken(key);
    }

    public synchronized boolean matchesRenameBaseline(
            TextDocument document, byte[] bytes, String fileKey) {
        return document instanceof DefaultTextDocument owned
                && documents.get(owned.key()) == owned
                && owned.matchesRenameBaseline(bytes, fileKey);
    }

    public synchronized ResourceDocumentAdoption prepareResourceAdoption(
            TextDocument document,
            long revision,
            String expectedDiskText,
            String editorText,
            String expectedFileKey)
            throws IOException {
        if (!(document instanceof DefaultTextDocument owned) || documents.get(owned.key()) != owned)
            throw new IOException("Document is not owned");
        return owned.prepareResourceAdoption(
                revision, expectedDiskText, editorText, expectedFileKey);
    }

    public synchronized void applyResourceAdoption(
            TextDocument document, ResourceDocumentAdoption adoption, java.util.UUID token)
            throws IOException {
        if (!(document instanceof DefaultTextDocument owned)
                || documents.get(owned.key()) != owned
                || !(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Document is not owned");
        owned.applyResourceAdoption(adoption);
        transactional.adoptMovedToken(adoption.key(), adoption.key(), token);
    }

    public synchronized void beginRelocation(TextDocument document) {
        if (!(document instanceof DefaultTextDocument owned) || documents.get(owned.key()) != owned)
            throw new IllegalArgumentException("Document is not owned");
        owned.beginRelocation();
    }

    public synchronized void cancelRelocation(TextDocument document) {
        if (document instanceof DefaultTextDocument owned && documents.get(owned.key()) == owned) {
            owned.cancelRelocation();
            signal(owned.key().origin());
        }
    }

    public synchronized boolean relocationPending(TextDocument document) {
        return document instanceof DefaultTextDocument owned
                && documents.get(owned.key()) == owned
                && owned.relocationPending();
    }

    public synchronized boolean adoptRelocation(
            TextDocument document,
            DocumentKey destination,
            java.util.UUID token,
            String expectedFileKey)
            throws IOException {
        if (!(document instanceof DefaultTextDocument owned)
                || documents.get(owned.key()) != owned
                || documents.containsKey(destination)
                || !(drafts instanceof TransactionalDraftStore transactional)) return false;
        var previous = owned.key();
        if (!owned.adoptRelocation(destination, expectedFileKey)) return false;
        transactional.adoptMovedToken(previous, destination, token);
        documents.remove(previous);
        documents.put(destination, owned);
        return true;
    }

    /** Commits layout and retirement under the caller's checkpoint barrier. */
    public synchronized void discardCheckpoint(
            byte[] layout, java.util.Set<DocumentKey> keys, long revision) throws IOException {
        if (!(drafts instanceof TransactionalDraftStore transactional))
            throw new IOException("Transactional recovery is unavailable");
        transactional.discard(layout, keys, revision);
    }

    /** Refreshes all origins and reconciles their documents on the session worker. */
    public java.util.concurrent.CompletableFuture<Void> reconcileAll() {
        return reconcileMatching(key -> true);
    }

    /** Refreshes origins while reconciling only the selected documents. */
    public java.util.concurrent.CompletableFuture<Void> reconcileMatching(
            java.util.function.Predicate<DocumentKey> include) {
        java.util.Objects.requireNonNull(include);
        var result = new java.util.concurrent.CompletableFuture<Void>();
        synchronized (this) {
            if (closed || closing) {
                result.completeExceptionally(new IllegalStateException("Session closed"));
                return result;
            }
            barriers.add(result);
            try {
                worker.execute(() -> {
                    try {
                        for (var origin : origins.entrySet()) {
                            var refreshed = origin.getValue().vfs().refresh();
                            if (refreshed.degraded())
                                throw new IOException(
                                        "Origin observation is degraded: " + origin.getKey());
                            DefaultTextDocument[] selected;
                            synchronized (this) {
                                if (closed || closing)
                                    throw new IOException("Session closed during reconciliation");
                                selected =
                                        documents.entrySet().stream()
                                                .filter(e ->
                                                        e.getKey().origin().equals(origin.getKey()))
                                                .filter(e -> include.test(e.getKey()))
                                                .map(Map.Entry::getValue)
                                                .toArray(DefaultTextDocument[]::new);
                            }
                            for (var document : selected) {
                                if (document.reconciliationBlocked())
                                    throw new IOException("Publication pending: " + document.key());
                                document.reconcile();
                                if (document.reconciliationBlocked())
                                    throw new IOException("Publication pending: " + document.key());
                                var state = document.snapshot();
                                if (state.unavailable() && !state.closed())
                                    throw new IOException("Source unavailable: " + state.key());
                                if (state.recoveryError() != null)
                                    throw new IOException(
                                            "Draft checkpoint failed: " + state.key());
                            }
                            if (origin.getValue().vfs().snapshot().degraded())
                                throw new IOException(
                                        "Origin observation degraded during reconciliation: "
                                                + origin.getKey());
                        }
                        result.complete(null);
                    } catch (IOException | RuntimeException failure) {
                        result.completeExceptionally(failure);
                    } finally {
                        synchronized (this) {
                            barriers.remove(result);
                        }
                    }
                });
            } catch (RejectedExecutionException stopped) {
                barriers.remove(result);
                result.completeExceptionally(stopped);
            }
        }
        return result;
    }

    @Override
    public void close() {
        DefaultTextDocument[] closingDocuments;
        synchronized (this) {
            if (closed || closing) return;
            closing = true;
            closingDocuments = documents.values().toArray(DefaultTextDocument[]::new);
        }
        try {
            for (var doc : closingDocuments) doc.close();
        } catch (RuntimeException failure) {
            synchronized (this) {
                closing = false;
            }
            throw failure;
        }
        synchronized (this) {
            closed = true;
            for (var barrier : barriers)
                barrier.completeExceptionally(new IllegalStateException("Session closed"));
            barriers.clear();
            subscriptions.values().forEach(VfsSubscription::close);
            documents.clear();
        }
        worker.shutdownNow();
    }
}
