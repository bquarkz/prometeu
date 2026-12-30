package p.studio.core.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.UnaryOperator;
import p.studio.document.api.DocumentSnapshot;
import p.studio.document.api.SaveResult;
import p.studio.document.api.TextDocument;

/** Local Scene revisions and ordered background publication over one shared text authority. */
final class SceneDocumentSession implements p.studio.api.project.SceneStorage {
    private record Change(String before, String after) {}

    private final TextDocument document;
    private final Executor worker;
    private final Delete delete;
    private final Runnable reconcile;

    @FunctionalInterface
    interface Delete {
        void apply(String expected) throws IOException;
    }

    private final ObjectMapper json = new ObjectMapper();
    private final Deque<Change> undo = new ArrayDeque<>();
    private final Deque<Change> redo = new ArrayDeque<>();
    private CompletableFuture<Void> idle = CompletableFuture.completedFuture(null);
    private boolean publishing;
    private Throwable failure;
    private p.studio.api.project.DocumentHistory sharedHistory;
    private p.studio.api.project.GameObjectDocument historyOwner;

    SceneDocumentSession(TextDocument document, Executor worker) {
        this(document, worker, null, null);
    }

    SceneDocumentSession(
            TextDocument document, Executor worker, Delete delete, Runnable reconcile) {
        this.document = Objects.requireNonNull(document);
        this.worker = Objects.requireNonNull(worker);
        this.delete = delete;
        this.reconcile = reconcile;
    }

    synchronized DocumentSnapshot snapshot() {
        return document.snapshot();
    }

    void discard() throws IOException {
        document.discard();
        p.studio.api.project.DocumentHistory reset;
        synchronized (this) {
            undo.clear();
            redo.clear();
            reset = sharedHistory;
            failure = null;
            idle = CompletableFuture.completedFuture(null);
        }
        if (reset != null) reset.clear();
    }

    void resolve(long revision, p.studio.document.api.ConflictResolution action)
            throws IOException {
        if (!document.resolve(revision, action))
            throw new IOException("Scene changed while resolving its conflict");
        p.studio.api.project.DocumentHistory resetHistory = null;
        synchronized (this) {
            if (action == p.studio.document.api.ConflictResolution.LOAD_EXTERNAL) {
                undo.clear();
                redo.clear();
                resetHistory = sharedHistory;
            }
            failure = null;
            idle = CompletableFuture.completedFuture(null);
        }
        if (resetHistory != null) resetHistory.clear();
    }

    @Override
    public synchronized String read() {
        return document.snapshot().text();
    }

    @Override
    public synchronized p.studio.api.project.DocumentHistory history(
            p.studio.api.project.GameObjectDocument owner) {
        if (sharedHistory == null) {
            if (!undo.isEmpty() || !redo.isEmpty())
                throw new IllegalStateException("Scene already has a separate history");
            historyOwner = Objects.requireNonNull(owner);
            sharedHistory = new p.studio.api.project.DocumentHistory(owner);
        } else if (!historyOwner.equals(owner))
            throw new IllegalArgumentException("History belongs to another Scene");
        return sharedHistory;
    }

    @Override
    public synchronized void replace(String expected, String replacement) throws IOException {
        var current = document.snapshot();
        if (!current.text().equals(expected)) throw new IOException("Scene revision changed");
        if (current.text().equals(replacement)) return;
        replace(current, replacement);
    }

    @Override
    public void delete(String expected) throws IOException {
        if (delete == null)
            throw new UnsupportedOperationException("Scene deletion is unavailable");
        delete.apply(expected);
    }

    @Override
    public void flush() throws IOException {
        if (document.snapshot().dirty()) throw new IOException("Save the Scene before continuing");
    }

    void close() {
        document.close();
    }

    /** A gesture commits once against the current local revision; it does not wait for disk. */
    synchronized boolean edit(UnaryOperator<ObjectNode> operation) throws IOException {
        if (sharedHistory != null)
            throw new IllegalStateException("Use the Scene document's shared history");
        var before = document.snapshot();
        var parsed = json.readTree(before.text());
        if (!(parsed instanceof ObjectNode root) || !root.path("gameObjects").isArray())
            throw new IOException("Invalid Scene document");
        var changed = Objects.requireNonNull(operation.apply(root.deepCopy()));
        if (!changed.path("gameObjects").isArray()) throw new IOException("Invalid Scene document");
        if (changed.equals(root)) return false;
        var text = json.writerWithDefaultPrettyPrinter().writeValueAsString(changed);
        replace(before, text);
        undo.push(new Change(before.text(), text));
        redo.clear();
        return true;
    }

    synchronized boolean undo() throws IOException {
        if (sharedHistory != null)
            throw new IllegalStateException("Use the Scene document's shared history");
        if (undo.isEmpty()) return false;
        var change = undo.peek();
        var current = document.snapshot();
        if (!current.text().equals(change.after()))
            throw new IOException("Scene changed since the edit");
        replace(current, change.before());
        undo.pop();
        redo.push(change);
        return true;
    }

    synchronized boolean redo() throws IOException {
        if (sharedHistory != null)
            throw new IllegalStateException("Use the Scene document's shared history");
        if (redo.isEmpty()) return false;
        var change = redo.peek();
        var current = document.snapshot();
        if (!current.text().equals(change.before()))
            throw new IOException("Scene changed since undo");
        replace(current, change.after());
        redo.pop();
        undo.push(change);
        return true;
    }

    private void replace(DocumentSnapshot before, String text) throws IOException {
        if (!document.replace(before.revision(), text))
            throw new IOException("Scene revision changed");
    }

    /** Completes only when all edits accepted before the document becomes clean are published. */
    synchronized CompletableFuture<Void> whenPublished() {
        var current = document.snapshot();
        if (failure != null
                && !current.dirty()
                && !current.conflict()
                && !current.uncertain()
                && !current.unavailable()
                && !current.closed()
                && current.recoveryError() == null) {
            failure = null;
            idle = CompletableFuture.completedFuture(null);
        }
        if (current.dirty() && !publishing && failure == null) schedule();
        return idle;
    }

    private void schedule() {
        if (publishing || failure != null) return;
        publishing = true;
        idle = new CompletableFuture<>();
        try {
            worker.execute(this::publish);
        } catch (RuntimeException error) {
            publishing = false;
            failure = error;
            idle.completeExceptionally(error);
        }
    }

    private void publish() {
        boolean retriedUnavailable = false;
        while (true) {
            DocumentSnapshot before;
            synchronized (this) {
                before = document.snapshot();
                if (!before.dirty()) {
                    publishing = false;
                    idle.complete(null);
                    return;
                }
            }
            try {
                var result = document.save(before.revision(), true);
                var observed = document.snapshot();
                if ((result == SaveResult.UNAVAILABLE
                                || result == SaveResult.CONFLICT
                                        && observed.unavailable()
                                        && !observed.conflict())
                        && reconcile != null
                        && !retriedUnavailable) {
                    retriedUnavailable = true;
                    for (int attempt = 0; attempt < 4; attempt++) {
                        try {
                            reconcile.run();
                        } catch (RuntimeException unavailable) {
                            /* retry observation */
                        }
                        var refreshed = document.snapshot();
                        if (!refreshed.unavailable()
                                && !refreshed.closed()
                                && !refreshed.conflict()
                                && !refreshed.uncertain()) {
                            result = SaveResult.CLEAN;
                            break;
                        }
                        if (refreshed.closed() || refreshed.conflict() || refreshed.uncertain())
                            break;
                        java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L);
                    }
                    if (result == SaveResult.CLEAN) continue;
                }
                synchronized (this) {
                    var now = document.snapshot();
                    if (result == SaveResult.CONFLICT
                            && now.revision() != before.revision()
                            && !now.conflict()
                            && !now.uncertain()) continue;
                    if (result != SaveResult.SAVED && result != SaveResult.CLEAN) {
                        fail(
                                new IOException(
                                        "Scene publication failed: "
                                                + result
                                                + " (unavailable="
                                                + now.unavailable()
                                                + ", closed="
                                                + now.closed()
                                                + ", conflict="
                                                + now.conflict()
                                                + ", uncertain="
                                                + now.uncertain()
                                                + ")"));
                        return;
                    }
                    retriedUnavailable = false;
                }
            } catch (IOException | RuntimeException error) {
                synchronized (this) {
                    fail(error);
                }
                return;
            }
        }
    }

    private void fail(Throwable error) {
        publishing = false;
        failure = error;
        idle.completeExceptionally(error);
    }
}
